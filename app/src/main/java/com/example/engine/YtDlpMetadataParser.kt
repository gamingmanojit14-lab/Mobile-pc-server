package com.example.engine

import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.model.SubtitleTrackInfo
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import okio.Buffer
import java.io.EOFException
import kotlin.math.roundToInt
import kotlin.math.roundToLong

sealed class YtDlpParseResult {
    data class Success(val probeInfo: MediaProbeInfo) : YtDlpParseResult()
    data class Failure(
        val userMessage: String,
        val technicalDetails: String,
        val troubleshooting: String
    ) : YtDlpParseResult()
}

/**
 * Production RFC-8259 streaming JSON parser for `yt-dlp --dump-single-json` output.
 *
 * Guarantees:
 * - Never parses truncated or partial JSON strings.
 * - Never uses regex or unsafe substring slicing to extract JSON.
 * - Streams arbitrarily large YouTube metadata payloads (including multi-megabyte
 *   `subtitles` and `automatic_captions` objects with signed URLs) cleanly while
 *   discarding signed caption URLs during parsing.
 * - Handles Unicode, escaped characters, null/missing/optional fields, and varying
 *   YouTube/extractor schemas gracefully.
 * - Produces clean, human-readable UI errors that never expose raw JSON or signed URLs.
 */
object YtDlpMetadataParser {

    private const val MAX_DESCRIPTION_LENGTH = 4_000
    private const val MAX_UI_ERROR_LENGTH = 220

    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val SIGNED_PARAM_REGEX = Regex(
        """(?i)(signature|sig|lsig|expire|ei|ip|key|sparams|xtags|timedtext)[^,\s"'\]]*"""
    )

    fun parse(
        rawStdout: String,
        requestUrl: String,
        stdoutTruncated: Boolean = false,
        stdoutOriginalLength: Int? = null
    ): YtDlpParseResult {
        if (stdoutTruncated) {
            val receivedLen = rawStdout.length
            val originalDesc = stdoutOriginalLength?.let { "$it chars" } ?: "unknown size"
            return YtDlpParseResult.Failure(
                userMessage = "Video metadata was truncated before LoopCast received it because the response exceeded Termux's IPC size limit.",
                technicalDetails = "Termux truncated yt-dlp stdout (received=$receivedLen chars, original=$originalDesc).",
                troubleshooting = "Ensure Python is installed in Termux (pkg install -y python) so LoopCast can parse full yt-dlp metadata inside Termux without Binder truncation."
            )
        }

        val cleaned = rawStdout.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return YtDlpParseResult.Failure(
                userMessage = "yt-dlp returned empty metadata for this URL.",
                technicalDetails = "Empty stdout from yt-dlp --dump-single-json for URL host.",
                troubleshooting = "Verify the video URL is public/accessible and update yt-dlp in Termux."
            )
        }

        if (!cleaned.startsWith("{")) {
            return YtDlpParseResult.Failure(
                userMessage = "yt-dlp returned unexpected output instead of valid video metadata.",
                technicalDetails = "Non-JSON stdout (length=${cleaned.length}, firstChar='${cleaned.first()}').",
                troubleshooting = "Check Engine Logs and update yt-dlp (pip install -U yt-dlp)."
            )
        }

        return try {
            val buffer = Buffer().writeUtf8(cleaned)
            val reader = JsonReader.of(buffer).apply {
                isLenient = false
            }

            if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
                return YtDlpParseResult.Failure(
                    userMessage = "yt-dlp metadata was not a valid JSON object.",
                    technicalDetails = "Root JSON token was ${reader.peek()} (length=${cleaned.length}).",
                    troubleshooting = "Ensure yt-dlp is up to date and retry extracting video info."
                )
            }

            val parsedObject = readVideoObject(reader)

            // Strictly validate that the entire JSON payload is complete with no trailing garbage
            if (reader.peek() != JsonReader.Token.END_DOCUMENT) {
                return YtDlpParseResult.Failure(
                    userMessage = "yt-dlp returned multiple or malformed metadata records.",
                    technicalDetails = "Unexpected trailing token ${reader.peek()} after root JSON object (length=${cleaned.length}).",
                    troubleshooting = "Ensure single-video mode (--dump-single-json --no-playlist) is used and update yt-dlp."
                )
            }

            val resolved = if (parsedObject.formats.isEmpty() && parsedObject.firstEntry != null) {
                parsedObject.firstEntry
            } else {
                parsedObject
            }

            val probeInfo = buildMediaProbeInfo(resolved, requestUrl)
            YtDlpParseResult.Success(probeInfo)
        } catch (eof: EOFException) {
            YtDlpParseResult.Failure(
                userMessage = "Video metadata arrived incomplete and could not be parsed.",
                technicalDetails = "Unexpected EOF parsing yt-dlp JSON (length=${cleaned.length}): ${eof.message}",
                troubleshooting = "Large videos with extensive captions require Python in Termux (pkg install -y python) to prevent IPC truncation."
            )
        } catch (enc: JsonEncodingException) {
            YtDlpParseResult.Failure(
                userMessage = "Video metadata was malformed or incomplete.",
                technicalDetails = "JsonEncodingException (length=${cleaned.length}): ${enc.message}",
                troubleshooting = "Update yt-dlp (pip install -U yt-dlp) and ensure Python is installed in Termux."
            )
        } catch (data: JsonDataException) {
            YtDlpParseResult.Failure(
                userMessage = "Video metadata contained an unexpected structure.",
                technicalDetails = "JsonDataException (length=${cleaned.length}): ${data.message}",
                troubleshooting = "Update yt-dlp to the latest version and retry."
            )
        } catch (t: Throwable) {
            YtDlpParseResult.Failure(
                userMessage = "Unable to read video metadata from yt-dlp.",
                technicalDetails = "${t::class.java.simpleName} (length=${cleaned.length}): ${t.message}",
                troubleshooting = "Check Engine Logs for technical details and verify yt-dlp is up to date."
            )
        }
    }

    /**
     * Produces a clean, readable user-facing error message from yt-dlp stderr or exception text.
     * Strictly strips signed URLs, query secrets, and raw JSON payloads so they never reach the UI.
     */
    fun sanitizeErrorForUi(rawError: String?, fallback: String): String {
        if (rawError.isNullOrBlank()) return fallback
        val lines = rawError
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        // Prefer explicit BRIDGE_ERROR: or yt-dlp ERROR: lines; never hide behind "Traceback (most recent call last):"
        val bridgeErr = lines.lastOrNull { it.startsWith("BRIDGE_ERROR:", ignoreCase = true) }
        val ytdlpErr = lines.lastOrNull { it.startsWith("ERROR:", ignoreCase = true) }
        val excType = lines.firstOrNull { it.startsWith("ExceptionType:") }?.substringAfter("ExceptionType:")?.trim()
        val excMsg = lines.firstOrNull { it.startsWith("ExceptionMessage:") }?.substringAfter("ExceptionMessage:")?.trim()
        val meaningfulFallback = lines.lastOrNull { line ->
            !line.startsWith("{") &&
                !line.startsWith("[") &&
                !line.startsWith("\"") &&
                !line.startsWith("Traceback (most recent call last)", ignoreCase = true) &&
                !line.startsWith("CompleteTraceback:", ignoreCase = true) &&
                !line.startsWith("File \"") &&
                !line.startsWith("BRIDGE_WARN:", ignoreCase = true) &&
                !line.all { c -> c == '^' || c == '~' || c == ' ' }
        }
        val formattedExc = if (!excType.isNullOrBlank() && !excMsg.isNullOrBlank()) "$excType: $excMsg" else null
        val prioritized = bridgeErr
            ?: ytdlpErr
            ?: formattedExc
            ?: meaningfulFallback
            ?: return fallback

        val withoutPrefix = prioritized
            .replace(Regex("""^(BRIDGE_ERROR|ERROR):\s*(\[[^\]]+\]\s*)?""", RegexOption.IGNORE_CASE), "")
            .trim()

        val lowered = withoutPrefix.lowercase()
        when {
            lowered.contains("private video") ->
                return "This video is private and cannot be accessed without authorization."
            lowered.contains("video unavailable") || lowered.contains("this video is not available") ->
                return "This video is unavailable or has been removed."
            lowered.contains("sign in to confirm your age") || lowered.contains("age-restricted") ->
                return "This video is age-restricted and requires sign-in on the source platform."
            lowered.contains("drm") || lowered.contains("protected") ->
                return "This content is DRM-protected and cannot be downloaded."
            lowered.contains("unsupported url") ->
                return "This URL is not supported by yt-dlp."
            (lowered.contains("unable to download webpage") || lowered.contains("getaddrinfo failed")) &&
                !lowered.contains("127.0.0.1") ->
                return "Network error while contacting the media source. Check your internet connection and retry."
        }

        // Reject lines that look like raw JSON fragments or huge signed URL dumps
        if (withoutPrefix.contains("\":") || withoutPrefix.contains("{\"") || withoutPrefix.contains("api/timedtext")) {
            return fallback
        }

        val scrubbed = withoutPrefix
            .replace(URL_REGEX, "[url]")
            .replace(SIGNED_PARAM_REGEX, "[redacted]")
            .replace(Regex("""\s+"""), " ")
            .trim()

        if (scrubbed.isBlank() || scrubbed == "[url]" || scrubbed == "[redacted]") {
            return fallback
        }

        return if (scrubbed.length > MAX_UI_ERROR_LENGTH) {
            scrubbed.take(MAX_UI_ERROR_LENGTH - 1).trimEnd() + "…"
        } else {
            scrubbed
        }
    }

    private data class RawVideoRecord(
        val videoId: String? = null,
        val title: String? = null,
        val thumbnail: String? = null,
        val fallbackThumbnail: String? = null,
        val durationSeconds: Long? = null,
        val description: String? = null,
        val channel: String? = null,
        val uploader: String? = null,
        val channelId: String? = null,
        val extractor: String? = null,
        val formats: List<MediaFormatOption> = emptyList(),
        val subtitles: List<SubtitleTrackInfo> = emptyList(),
        val automaticCaptions: List<SubtitleTrackInfo> = emptyList(),
        val firstEntry: RawVideoRecord? = null
    )

    private fun readVideoObject(reader: JsonReader, allowEntries: Boolean = true): RawVideoRecord {
        var videoId: String? = null
        var title: String? = null
        var thumbnail: String? = null
        var fallbackThumbnail: String? = null
        var durationSeconds: Long? = null
        var description: String? = null
        var channel: String? = null
        var uploader: String? = null
        var channelId: String? = null
        var extractor: String? = null
        var formats: List<MediaFormatOption> = emptyList()
        var subtitles: List<SubtitleTrackInfo> = emptyList()
        var automaticCaptions: List<SubtitleTrackInfo> = emptyList()
        var firstEntry: RawVideoRecord? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id", "video_id" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank()) videoId = v
                }
                "title", "fulltitle" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank() && title == null) title = v
                }
                "thumbnail" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank()) thumbnail = v
                }
                "thumbnails" -> {
                    fallbackThumbnail = readBestThumbnailUrl(reader) ?: fallbackThumbnail
                }
                "duration" -> {
                    durationSeconds = readDurationSeconds(reader) ?: durationSeconds
                }
                "description" -> {
                    val v = readScalarAsString(reader)
                    if (v != null) {
                        description = if (v.length > MAX_DESCRIPTION_LENGTH) {
                            v.take(MAX_DESCRIPTION_LENGTH).trimEnd() + "…"
                        } else {
                            v
                        }
                    }
                }
                "channel" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank()) channel = v
                }
                "uploader" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank()) uploader = v
                }
                "channel_id", "uploader_id" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank() && channelId == null) channelId = v
                }
                "extractor", "extractor_key" -> {
                    val v = readScalarAsString(reader)
                    if (!v.isNullOrBlank() && extractor == null) extractor = v
                }
                "formats" -> {
                    formats = readFormatsArray(reader)
                }
                "subtitles" -> {
                    subtitles = readCaptionsObject(reader, isAutomatic = false)
                }
                "automatic_captions" -> {
                    automaticCaptions = readCaptionsObject(reader, isAutomatic = true)
                }
                "entries" -> {
                    if (allowEntries && reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            if (firstEntry == null && reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
                                firstEntry = readVideoObject(reader, allowEntries = false)
                            } else {
                                reader.skipValue()
                            }
                        }
                        reader.endArray()
                    } else {
                        reader.skipValue()
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        return RawVideoRecord(
            videoId = videoId,
            title = title,
            thumbnail = thumbnail,
            fallbackThumbnail = fallbackThumbnail,
            durationSeconds = durationSeconds,
            description = description,
            channel = channel,
            uploader = uploader,
            channelId = channelId,
            extractor = extractor,
            formats = formats,
            subtitles = subtitles,
            automaticCaptions = automaticCaptions,
            firstEntry = firstEntry
        )
    }

    private fun readBestThumbnailUrl(reader: JsonReader): String? {
        if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
            reader.skipValue()
            return null
        }
        var bestUrl: String? = null
        var bestScore = -1
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var url: String? = null
            var width = 0
            var height = 0
            var preference = 0
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "url" -> url = readScalarAsString(reader)
                    "width" -> width = readIntOrNull(reader) ?: 0
                    "height" -> height = readIntOrNull(reader) ?: 0
                    "preference" -> preference = readIntOrNull(reader) ?: 0
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (!url.isNullOrBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
                val score = (width * height).coerceAtLeast(0) + (preference * 100)
                if (bestUrl == null || score >= bestScore) {
                    bestUrl = url
                    bestScore = score
                }
            }
        }
        reader.endArray()
        return bestUrl
    }

    private fun readFormatsArray(reader: JsonReader): List<MediaFormatOption> {
        if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) {
            reader.skipValue()
            return emptyList()
        }
        val parsed = mutableListOf<MediaFormatOption>()
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            readSingleFormat(reader)?.let { parsed += it }
        }
        reader.endArray()
        return sortAndFilterFormats(parsed)
    }

    private fun readSingleFormat(reader: JsonReader): MediaFormatOption? {
        var formatId: String? = null
        var ext: String? = null
        var resolution: String? = null
        var width: Int? = null
        var height: Int? = null
        var fps: Int? = null
        var vcodec: String? = null
        var acodec: String? = null
        var filesize: Long? = null
        var filesizeApprox: Long? = null
        var tbr: Int? = null
        var abr: Int? = null
        var vbr: Int? = null
        var language: String? = null
        var formatNote: String? = null
        var audioChannels: Int? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "format_id" -> formatId = readScalarAsString(reader)
                "ext" -> ext = readScalarAsString(reader)
                "resolution" -> resolution = readScalarAsString(reader)
                "width" -> width = readIntOrNull(reader)?.takeIf { it > 0 }
                "height" -> height = readIntOrNull(reader)?.takeIf { it > 0 }
                "fps" -> fps = readDoubleOrNull(reader)?.roundToInt()?.takeIf { it > 0 }
                "vcodec" -> vcodec = readScalarAsString(reader)
                "acodec" -> acodec = readScalarAsString(reader)
                "filesize" -> filesize = readLongOrNull(reader)?.takeIf { it > 0L }
                "filesize_approx" -> filesizeApprox = readLongOrNull(reader)?.takeIf { it > 0L }
                "tbr" -> tbr = readDoubleOrNull(reader)?.roundToInt()?.takeIf { it > 0 }
                "abr" -> abr = readDoubleOrNull(reader)?.roundToInt()?.takeIf { it > 0 }
                "vbr" -> vbr = readDoubleOrNull(reader)?.roundToInt()?.takeIf { it > 0 }
                "language" -> language = readScalarAsString(reader)?.takeIf { it.isNotBlank() }
                "format_note" -> formatNote = readScalarAsString(reader)?.takeIf { it.isNotBlank() }
                "audio_channels" -> audioChannels = readIntOrNull(reader)?.takeIf { it > 0 }
                // Explicitly skip massive/sensitive fields such as signed URLs, manifests, fragments, http_headers
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        val id = formatId?.trim().orEmpty()
        if (id.isEmpty()) return null

        val cleanExt = ext?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: "mp4"
        val cleanVcodec = vcodec?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) } ?: "none"
        val cleanAcodec = acodec?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) } ?: "none"

        val hasVideo = !cleanVcodec.equals("none", ignoreCase = true) || (height != null && height > 0)
        val hasAudio = !cleanAcodec.equals("none", ignoreCase = true) ||
            (abr != null && abr > 0 && !hasVideo)

        // Skip storyboard / image-only / non-media formats (e.g., YouTube sb0..sb3 mhtml storyboards)
        if (cleanExt == "mhtml" || formatNote.equals("storyboard", ignoreCase = true)) {
            return null
        }
        if (!hasVideo && !hasAudio) {
            return null
        }

        val isAudioOnly = !hasVideo && hasAudio
        val isVideoOnly = hasVideo && !hasAudio

        val resolvedResolution = when {
            isAudioOnly -> "audio only"
            width != null && height != null -> "${width}x${height}"
            !resolution.isNullOrBlank() && !resolution.equals("audio only", ignoreCase = true) -> resolution.trim()
            height != null -> "${height}p"
            else -> "unknown"
        }

        val effectiveFilesize = filesize ?: filesizeApprox
        val effectiveBitrate = when {
            isAudioOnly -> abr ?: tbr
            else -> tbr ?: vbr ?: abr
        }

        return MediaFormatOption(
            formatId = id,
            ext = cleanExt,
            resolution = resolvedResolution,
            fps = fps,
            vcodec = cleanVcodec,
            acodec = cleanAcodec,
            filesizeBytes = effectiveFilesize,
            isAudioOnly = isAudioOnly,
            width = width,
            height = height,
            bitrateKbps = effectiveBitrate,
            language = language,
            formatNote = formatNote,
            audioChannels = audioChannels,
            isVideoOnly = isVideoOnly
        )
    }

    /**
     * Reads `subtitles` or `automatic_captions` cleanly in BOTH:
     * 1) Full yt-dlp JSON schema: { "en": [ { "ext": "vtt", "url": "https://...", "name": "English" }, ... ] }
     * 2) Compact Termux schema:   { "en": { "name": "English", "exts": ["vtt", "srt"] } }
     * Signed URLs are completely skipped and never stored.
     */
    private fun readCaptionsObject(reader: JsonReader, isAutomatic: Boolean): List<SubtitleTrackInfo> {
        if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
            reader.skipValue()
            return emptyList()
        }
        val tracks = mutableListOf<SubtitleTrackInfo>()
        reader.beginObject()
        while (reader.hasNext()) {
            val langCode = reader.nextName().trim()
            when (reader.peek()) {
                JsonReader.Token.BEGIN_ARRAY -> {
                    var trackName: String? = null
                    val exts = LinkedHashSet<String>()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "ext" -> readScalarAsString(reader)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { exts.add(it) }
                                    "name" -> {
                                        val n = readScalarAsString(reader)?.trim()
                                        if (!n.isNullOrBlank() && trackName == null) trackName = n
                                    }
                                    // Skip signed timedtext `url`, `impersonate`, `http_headers`, etc.
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endArray()
                    if (langCode.isNotEmpty()) {
                        tracks += SubtitleTrackInfo(
                            languageCode = langCode,
                            name = trackName ?: langCode,
                            extensions = exts.toList(),
                            isAutomatic = isAutomatic
                        )
                    }
                }
                JsonReader.Token.BEGIN_OBJECT -> {
                    var trackName: String? = null
                    val exts = LinkedHashSet<String>()
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "name" -> trackName = readScalarAsString(reader)?.trim()?.takeIf { it.isNotEmpty() }
                            "exts", "extensions" -> {
                                if (reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
                                    reader.beginArray()
                                    while (reader.hasNext()) {
                                        readScalarAsString(reader)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { exts.add(it) }
                                    }
                                    reader.endArray()
                                } else {
                                    reader.skipValue()
                                }
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                    if (langCode.isNotEmpty()) {
                        tracks += SubtitleTrackInfo(
                            languageCode = langCode,
                            name = trackName ?: langCode,
                            extensions = exts.toList(),
                            isAutomatic = isAutomatic
                        )
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return tracks.sortedBy { it.languageCode.lowercase() }
    }

    private fun sortAndFilterFormats(formats: List<MediaFormatOption>): List<MediaFormatOption> {
        val videoFormats = formats
            .filter { !it.isAudioOnly }
            .sortedWith(
                compareByDescending<MediaFormatOption> { it.height ?: extractHeightFromResolution(it.resolution) ?: 0 }
                    .thenByDescending { it.fps ?: 0 }
                    .thenByDescending { if (!it.isVideoOnly) 1 else 0 }
                    .thenByDescending { if (it.ext == "mp4") 1 else 0 }
                    .thenByDescending { it.bitrateKbps ?: 0 }
                    .thenByDescending { it.filesizeBytes ?: 0L }
            )

        val audioFormats = formats
            .filter { it.isAudioOnly }
            .sortedWith(
                compareBy<MediaFormatOption> { it.language?.lowercase() ?: "zzz" }
                    .thenByDescending { it.bitrateKbps ?: 0 }
                    .thenByDescending { if (it.ext == "m4a") 1 else 0 }
                    .thenByDescending { it.filesizeBytes ?: 0L }
            )

        return videoFormats + audioFormats
    }

    private fun extractHeightFromResolution(res: String): Int? {
        val cleaned = res.lowercase().trim()
        val xIdx = cleaned.indexOf('x')
        if (xIdx > 0 && xIdx < cleaned.length - 1) {
            return cleaned.substring(xIdx + 1).takeWhile { it.isDigit() }.toIntOrNull()
        }
        if (cleaned.endsWith("p")) {
            return cleaned.dropLast(1).toIntOrNull()
        }
        return null
    }

    private fun buildMediaProbeInfo(record: RawVideoRecord, requestUrl: String): MediaProbeInfo {
        val channelName = record.channel?.takeIf { it.isNotBlank() }
            ?: record.uploader?.takeIf { it.isNotBlank() }
            ?: record.channelId?.takeIf { it.isNotBlank() }
            ?: "Unknown"
        val uploader = record.uploader?.takeIf { it.isNotBlank() } ?: channelName
        val title = record.title?.takeIf { it.isNotBlank() } ?: "Untitled Media"
        val thumbnail = record.thumbnail?.takeIf { it.isNotBlank() } ?: record.fallbackThumbnail
        val extractor = record.extractor?.takeIf { it.isNotBlank() } ?: "yt-dlp"

        return MediaProbeInfo(
            url = requestUrl,
            title = title,
            uploader = uploader,
            durationSeconds = (record.durationSeconds ?: 0L).coerceAtLeast(0L),
            thumbnailUrl = thumbnail,
            extractor = extractor,
            formats = record.formats,
            videoId = record.videoId.orEmpty(),
            description = record.description.orEmpty(),
            channelName = channelName,
            subtitles = record.subtitles,
            automaticCaptions = record.automaticCaptions
        )
    }

    private fun readScalarAsString(reader: JsonReader): String? {
        return when (reader.peek()) {
            JsonReader.Token.STRING -> reader.nextString()
            JsonReader.Token.NUMBER -> reader.nextString()
            JsonReader.Token.BOOLEAN -> reader.nextBoolean().toString()
            JsonReader.Token.NULL -> {
                reader.nextNull<Unit>()
                null
            }
            else -> {
                reader.skipValue()
                null
            }
        }
    }

    private fun readLongOrNull(reader: JsonReader): Long? {
        return when (reader.peek()) {
            JsonReader.Token.NUMBER -> {
                val raw = reader.nextString()
                raw.toLongOrNull() ?: raw.toDoubleOrNull()?.roundToLong()
            }
            JsonReader.Token.STRING -> {
                val raw = reader.nextString().trim()
                raw.toLongOrNull() ?: raw.toDoubleOrNull()?.roundToLong()
            }
            JsonReader.Token.NULL -> {
                reader.nextNull<Unit>()
                null
            }
            else -> {
                reader.skipValue()
                null
            }
        }
    }

    private fun readIntOrNull(reader: JsonReader): Int? {
        return readLongOrNull(reader)?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
    }

    private fun readDoubleOrNull(reader: JsonReader): Double? {
        return when (reader.peek()) {
            JsonReader.Token.NUMBER -> reader.nextDouble()
            JsonReader.Token.STRING -> reader.nextString().trim().toDoubleOrNull()
            JsonReader.Token.NULL -> {
                reader.nextNull<Unit>()
                null
            }
            else -> {
                reader.skipValue()
                null
            }
        }
    }

    private fun readDurationSeconds(reader: JsonReader): Long? {
        return readDoubleOrNull(reader)?.takeIf { it.isFinite() && it >= 0.0 }?.roundToLong()
    }
}
