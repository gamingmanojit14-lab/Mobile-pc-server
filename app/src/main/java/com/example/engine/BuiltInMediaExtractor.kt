package com.example.engine

import com.example.model.DownloadMode
import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.model.ResolvedDownloadPlan
import com.example.security.InputValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class ResolvedStreamTarget(
    val url: String,
    val userAgent: String = DEFAULT_UA
) {
    companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}

data class ResolvedDownloadStreams(
    val primary: ResolvedStreamTarget,
    val secondaryAudio: ResolvedStreamTarget? = null,
    val effectivePlan: ResolvedDownloadPlan
)

/**
 * Pure Android OkHttp-based media probe, YouTube InnerTube extractor, HLS playlist parser,
 * and HTML5/OpenGraph/JSON-LD stream resolver for Mode 2 (Android Built-in Engine).
 * Never depends on Termux or external executables.
 */
class BuiltInMediaExtractor {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val resolvedStreams = ConcurrentHashMap<String, ResolvedStreamTarget>()

    fun resolveDirectStreamUrl(formatId: String, fallbackPageUrl: String): String {
        val target = resolveSingleFormatId(formatId)
        if (target != null) return target.url
        if (formatId.startsWith("http://") || formatId.startsWith("https://")) return formatId
        return fallbackPageUrl
    }

    private fun resolveSingleFormatId(selector: String): ResolvedStreamTarget? {
        if (selector.isBlank()) return null
        resolvedStreams[selector]?.let { return it }
        val firstAlt = selector.substringBefore('/').trim()
        val firstPart = firstAlt.substringBefore('+').trim()
        return resolvedStreams[firstAlt] ?: resolvedStreams[firstPart]
    }

    /**
     * Resolves concrete primary (and optional separate audio) stream URLs for a download plan.
     * Supports pre-probed format selectors (`vid+aud/...`), single format IDs, direct URLs,
     * AND un-probed Quick/Batch selectors (`bestvideo+bestaudio/best`, `bestaudio/best`, etc.).
     */
    suspend fun resolvePlanStreams(plan: ResolvedDownloadPlan): EngineResult<ResolvedDownloadStreams> {
        // 1. Check if format selector already maps directly (from prior probeUrl)
        val firstBranch = plan.ytDlpFormatSelector.substringBefore('/').trim()
        if (firstBranch.contains('+')) {
            val vidId = firstBranch.substringBefore('+').trim()
            val audId = firstBranch.substringAfter('+').trim()
            val vidTarget = resolvedStreams[vidId]
            val audTarget = resolvedStreams[audId]
            if (vidTarget != null && audTarget != null) {
                return EngineResult.Success(
                    ResolvedDownloadStreams(
                        primary = vidTarget,
                        secondaryAudio = audTarget,
                        effectivePlan = plan
                    )
                )
            }
        }
        resolveSingleFormatId(plan.ytDlpFormatSelector)?.let { direct ->
            return EngineResult.Success(
                ResolvedDownloadStreams(primary = direct, effectivePlan = plan)
            )
        }
        if (plan.ytDlpFormatSelector.startsWith("http://") || plan.ytDlpFormatSelector.startsWith("https://")) {
            return EngineResult.Success(
                ResolvedDownloadStreams(
                    primary = ResolvedStreamTarget(plan.ytDlpFormatSelector),
                    effectivePlan = plan
                )
            )
        }

        // 2. Otherwise (Quick Download / Batch Download without prior probe), probe URL dynamically now
        return when (val probeRes = probeUrl(plan.url)) {
            is EngineResult.Failure -> probeRes
            is EngineResult.Success -> {
                val info = probeRes.data
                val autoPlan = when (plan.mode) {
                    DownloadMode.AUDIO_ONLY -> {
                        val audioOpt = DownloadQualityResolver.resolveAudioQualities(info).firstOrNull()
                        DownloadQualityResolver.buildDownloadPlan(
                            probe = info,
                            mode = DownloadMode.AUDIO_ONLY,
                            selectedResolution = null,
                            selectedAudio = audioOpt,
                            audioOutputFormat = plan.extractAudioFormat ?: com.example.model.AudioOutputFormat.M4A
                        )
                    }
                    DownloadMode.VIDEO_ONLY -> {
                        val resOpt = DownloadQualityResolver.resolveResolutions(info, DownloadMode.VIDEO_ONLY).firstOrNull()
                        DownloadQualityResolver.buildDownloadPlan(info, DownloadMode.VIDEO_ONLY, resOpt, null)
                    }
                    DownloadMode.VIDEO_AUDIO -> {
                        val resolutions = DownloadQualityResolver.resolveResolutions(info, DownloadMode.VIDEO_AUDIO)
                        val preferred = resolutions.firstOrNull { (it.height in 720..1080) } ?: resolutions.firstOrNull()
                        DownloadQualityResolver.buildDownloadPlan(info, DownloadMode.VIDEO_AUDIO, preferred, null)
                    }
                }
                val resolvedBranch = autoPlan.ytDlpFormatSelector.substringBefore('/').trim()
                if (resolvedBranch.contains('+')) {
                    val v = resolvedStreams[resolvedBranch.substringBefore('+').trim()]
                    val a = resolvedStreams[resolvedBranch.substringAfter('+').trim()]
                    if (v != null && a != null) {
                        return EngineResult.Success(
                            ResolvedDownloadStreams(primary = v, secondaryAudio = a, effectivePlan = autoPlan)
                        )
                    }
                }
                val single = resolveSingleFormatId(autoPlan.ytDlpFormatSelector)
                    ?: info.formats.firstNotNullOfOrNull { resolvedStreams[it.formatId] }
                if (single != null) {
                    EngineResult.Success(
                        ResolvedDownloadStreams(primary = single, effectivePlan = autoPlan)
                    )
                } else {
                    EngineResult.Failure("No downloadable media stream found for ${plan.url}.")
                }
            }
        }
    }

    suspend fun probeUrl(rawUrl: String): EngineResult<MediaProbeInfo> = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!InputValidator.isValidDownloadUrl(url)) {
            return@withContext EngineResult.Failure("Enter a valid http:// or https:// media URL.")
        }

        // Dedicated YouTube / Shorts / Music / Live extractor via InnerTube + Watch JSON fallback
        extractYouTubeVideoId(url)?.let { ytId ->
            val ytResult = probeYouTube(ytId, url)
            if (ytResult is EngineResult.Success) return@withContext ytResult
        }

        runCatching {
            val probeReq = Request.Builder()
                .url(url)
                .header("User-Agent", ResolvedStreamTarget.DEFAULT_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()

            client.newCall(probeReq).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return@withContext EngineResult.Failure(
                        "HTTP ${resp.code} returned from server while inspecting URL."
                    )
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                val contentLength = parseTotalSize(resp.header("Content-Range"), resp.header("Content-Length"))
                val finalUrl = resp.request.url.toString()

                // Case 1: HLS playlist (.m3u8)
                if (isHlsPlaylist(contentType, finalUrl)) {
                    val playlistText = resp.body?.string().orEmpty().take(512_000)
                    return@withContext buildHlsProbeInfo(url, finalUrl, playlistText)
                }

                // Case 2: Direct media file (MP4, M4A, MP3, WebM, etc.) — inspect headers only, don't buffer whole video
                if (isDirectMediaContentType(contentType, finalUrl)) {
                    val ext = inferExtension(contentType, finalUrl)
                    val isAudioOnly = contentType.startsWith("audio/") ||
                        ext in setOf("mp3", "m4a", "opus", "ogg", "aac", "wav", "flac")
                    val fmtId = "builtin_direct_${url.hashCode().toUInt()}"
                    resolvedStreams[fmtId] = ResolvedStreamTarget(finalUrl)
                    val fileNameTitle = deriveTitleFromUrl(finalUrl)
                    val fmt = MediaFormatOption(
                        formatId = fmtId,
                        ext = ext,
                        resolution = if (isAudioOnly) "audio only" else "1080p",
                        fps = if (isAudioOnly) null else 30,
                        vcodec = if (isAudioOnly) "none" else "avc1",
                        acodec = if (ext == "mp3") "mp3" else if (ext == "opus") "opus" else "mp4a.40.2",
                        filesizeBytes = contentLength,
                        isAudioOnly = isAudioOnly,
                        width = if (isAudioOnly) null else 1920,
                        height = if (isAudioOnly) null else 1080,
                        bitrateKbps = null,
                        formatNote = "Direct stream",
                        isVideoOnly = false
                    )
                    return@withContext EngineResult.Success(
                        MediaProbeInfo(
                            url = url,
                            title = fileNameTitle,
                            uploader = URI(finalUrl).host ?: "Direct HTTP",
                            durationSeconds = 0L,
                            thumbnailUrl = null,
                            extractor = "LoopCast Built-in HTTP",
                            formats = listOf(fmt),
                            videoId = url.hashCode().toString()
                        )
                    )
                }

                // Case 3: HTML5 / OpenGraph / JSON-LD / Social embedded media metadata extraction
                val body = resp.body?.string().orEmpty().take(2_000_000)
                val pageTitle = extractHtmlTitle(body) ?: deriveTitleFromUrl(finalUrl)
                val thumb = extractMetaContent(body, "og:image")
                val uploader = extractMetaContent(body, "og:site_name") ?: (URI(finalUrl).host ?: "Web Source")
                val durationSec = extractMetaContent(body, "video:duration")?.toLongOrNull() ?: 0L

                val candidates = linkedSetOf<String>()
                listOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream").forEach { key ->
                    extractMetaContent(body, key)?.let { if (it.startsWith("http")) candidates.add(unescapeUrl(it)) }
                }
                extractVideoTagUrls(body, finalUrl).forEach { candidates.add(it) }
                extractJsonLdVideoUrls(body).forEach { candidates.add(it) }
                extractEmbeddedMediaJsonUrls(body).forEach { candidates.add(it) }

                val playableCandidates = candidates.filter { cand ->
                    val lc = cand.lowercase(Locale.US)
                    cand.startsWith("http") &&
                        !lc.endsWith(".html") &&
                        !lc.endsWith(".php") &&
                        !lc.endsWith(".js") &&
                        !lc.endsWith(".css") &&
                        !lc.endsWith(".jpg") &&
                        !lc.endsWith(".png") &&
                        !lc.endsWith(".webp")
                }

                if (playableCandidates.isEmpty()) {
                    return@withContext EngineResult.Failure(
                        reason = "No downloadable video or audio streams could be extracted from this page in Built-in Android mode.",
                        troubleshooting = "Verify the URL is public and playable, or switch to Android + Termux (yt-dlp) or Android + PC Server for restricted platforms."
                    )
                }

                val formats = playableCandidates.take(12).mapIndexed { idx, streamUrl ->
                    val ext = inferExtension("", streamUrl)
                    val isAudio = ext in setOf("mp3", "m4a", "opus", "ogg", "aac", "wav")
                    val height = inferHeightFromUrl(streamUrl)
                    val fmtId = "builtin_${streamUrl.hashCode().toUInt()}_$idx"
                    resolvedStreams[fmtId] = ResolvedStreamTarget(streamUrl)
                    val sizeBytes = if (streamUrl.contains(".m3u8", ignoreCase = true)) null else headContentLength(streamUrl)
                    MediaFormatOption(
                        formatId = fmtId,
                        ext = if (ext == "m3u8") "mp4" else ext,
                        resolution = if (isAudio) "audio only" else "${height}p",
                        fps = if (isAudio) null else 30,
                        vcodec = if (isAudio) "none" else "avc1",
                        acodec = if (ext == "mp3") "mp3" else "mp4a.40.2",
                        filesizeBytes = sizeBytes,
                        isAudioOnly = isAudio,
                        width = if (isAudio) null else (height * 16 / 9),
                        height = if (isAudio) null else height,
                        bitrateKbps = null,
                        formatNote = if (streamUrl.contains(".m3u8", ignoreCase = true)) "HLS stream" else "Extracted stream #${idx + 1}",
                        isVideoOnly = false
                    )
                }

                EngineResult.Success(
                    MediaProbeInfo(
                        url = url,
                        title = pageTitle,
                        uploader = uploader,
                        durationSeconds = durationSec,
                        thumbnailUrl = thumb,
                        extractor = "LoopCast Built-in Extractor",
                        formats = formats,
                        videoId = url.hashCode().toString()
                    )
                )
            }
        }.getOrElse { err ->
            EngineResult.Failure(
                reason = "Built-in extractor could not inspect URL: ${err.message ?: "Network error"}",
                troubleshooting = "Verify Wi-Fi/internet access or switch to Android + Termux / PC Server for complex sites."
            )
        }
    }

    private fun probeYouTube(videoId: String, originalUrl: String): EngineResult<MediaProbeInfo> {
        val clients = listOf(
            YouTubeInnerTubeClient(
                name = "ANDROID_VR",
                version = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 14; Quest 3 Build/UP1A.231005.007) gzip",
                osName = "Android",
                osVersion = "14",
                androidSdkVersion = 34,
                deviceMake = "Oculus",
                deviceModel = "Quest 3"
            ),
            YouTubeInnerTubeClient(
                name = "IOS",
                version = "20.03.02",
                userAgent = "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2 like Mac OS X)",
                osName = "iPhone",
                osVersion = "18.2.0.22C152",
                androidSdkVersion = null,
                deviceMake = "Apple",
                deviceModel = "iPhone16,2"
            ),
            YouTubeInnerTubeClient(
                name = "ANDROID",
                version = "20.03.35",
                userAgent = "com.google.android.youtube/20.03.35 (Linux; U; Android 14; en_US; Pixel 8) gzip",
                osName = "Android",
                osVersion = "14",
                androidSdkVersion = 34,
                deviceMake = "Google",
                deviceModel = "Pixel 8"
            )
        )

        var lastReason = "YouTube stream extraction failed."
        for (cfg in clients) {
            val parsed = runCatching { fetchYouTubeInnerTube(videoId, cfg) }.getOrNull()
            if (parsed != null) {
                val probe = parseYouTubePlayerJson(parsed, videoId, originalUrl, cfg.userAgent)
                if (probe != null && probe.formats.isNotEmpty()) {
                    return EngineResult.Success(probe)
                }
                val reason = parsed.optJSONObject("playabilityStatus")?.optString("reason")
                if (!reason.isNullOrBlank()) lastReason = reason
            }
        }

        // Watch HTML fallback for ytInitialPlayerResponse
        val htmlPlayer = runCatching { fetchYouTubeWatchPlayerJson(videoId) }.getOrNull()
        if (htmlPlayer != null) {
            val probe = parseYouTubePlayerJson(htmlPlayer, videoId, originalUrl, ResolvedStreamTarget.DEFAULT_UA)
            if (probe != null && probe.formats.isNotEmpty()) {
                return EngineResult.Success(probe)
            }
        }

        return EngineResult.Failure(
            reason = lastReason,
            troubleshooting = "If YouTube restricts direct mobile client streams for this video, try Android + Termux or Android + PC Server."
        )
    }

    private fun fetchYouTubeInnerTube(videoId: String, cfg: YouTubeInnerTubeClient): JSONObject? {
        val clientObj = JSONObject().apply {
            put("clientName", cfg.name)
            put("clientVersion", cfg.version)
            put("hl", "en")
            put("gl", "US")
            put("osName", cfg.osName)
            put("osVersion", cfg.osVersion)
            put("deviceMake", cfg.deviceMake)
            put("deviceModel", cfg.deviceModel)
            cfg.androidSdkVersion?.let { put("androidSdkVersion", it) }
        }
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", clientObj))
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }.toString()

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("User-Agent", cfg.userAgent)
            .header("Origin", "https://www.youtube.com")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val text = resp.body?.string().orEmpty()
            if (text.isBlank()) null else JSONObject(text)
        }
    }

    private fun fetchYouTubeWatchPlayerJson(videoId: String): JSONObject? {
        val req = Request.Builder()
            .url("https://www.youtube.com/watch?v=$videoId&hl=en&bpctr=9999999999&has_verified=1")
            .header("User-Agent", ResolvedStreamTarget.DEFAULT_UA)
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()
        val html = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val marker = "var ytInitialPlayerResponse = "
        val altMarker = "ytInitialPlayerResponse = "
        val idx = html.indexOf(marker).takeIf { it >= 0 }?.let { it + marker.length }
            ?: html.indexOf(altMarker).takeIf { it >= 0 }?.let { it + altMarker.length }
            ?: return null
        val jsonSlice = extractBalancedJsonObject(html, idx) ?: return null
        return JSONObject(jsonSlice)
    }

    internal fun parseYouTubePlayerJson(
        root: JSONObject,
        videoId: String,
        originalUrl: String,
        clientUserAgent: String
    ): MediaProbeInfo? {
        val status = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if (status.equals("ERROR", ignoreCase = true) || status.equals("UNPLAYABLE", ignoreCase = true)) {
            if (!root.has("streamingData")) return null
        }
        val streamingData = root.optJSONObject("streamingData") ?: return null
        val details = root.optJSONObject("videoDetails") ?: JSONObject()
        val title = details.optString("title").ifBlank { "YouTube Video ($videoId)" }
        val author = details.optString("author").ifBlank { "YouTube" }
        val durationSec = details.optString("lengthSeconds").toLongOrNull() ?: 0L
        val description = details.optString("shortDescription")
        val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbUrl = thumbs?.let { arr ->
            if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url") else null
        }

        val parsedFormats = mutableListOf<MediaFormatOption>()
        fun collectArray(arr: JSONArray?, isAdaptive: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val directUrl = obj.optString("url").takeIf { it.startsWith("http") } ?: continue
                val itag = obj.optInt("itag", i)
                val mime = obj.optString("mimeType")
                val baseMime = mime.substringBefore(';').lowercase(Locale.US)
                val codecs = Regex("""codecs="([^"]+)"""").find(mime)?.groupValues?.getOrNull(1).orEmpty()
                val isAudio = baseMime.startsWith("audio/")
                val ext = when {
                    baseMime.contains("mp4") -> if (isAudio) "m4a" else "mp4"
                    baseMime.contains("webm") -> "webm"
                    else -> if (isAudio) "m4a" else "mp4"
                }
                val width = obj.optInt("width", 0).takeIf { it > 0 }
                val height = obj.optInt("height", 0).takeIf { it > 0 }
                val fps = obj.optInt("fps", 0).takeIf { it > 0 }
                val bitrateBps = obj.optLong("averageBitrate", 0L).takeIf { it > 0L }
                    ?: obj.optLong("bitrate", 0L).takeIf { it > 0L }
                val bitrateKbps = bitrateBps?.let { (it / 1000L).toInt().coerceAtLeast(1) }
                val sizeBytes = obj.optString("contentLength").toLongOrNull()?.takeIf { it > 0L }
                val audioChannels = obj.optInt("audioChannels", 0).takeIf { it > 0 }
                val qualityLabel = obj.optString("qualityLabel").takeIf { it.isNotBlank() }
                val vcodec = if (isAudio) "none" else codecs.substringBefore(',').trim().ifBlank { "avc1" }
                val acodec = when {
                    isAudio -> codecs.trim().ifBlank { if (ext == "m4a") "mp4a.40.2" else "opus" }
                    isAdaptive -> "none"
                    else -> codecs.substringAfter(',', "mp4a.40.2").trim().ifBlank { "mp4a.40.2" }
                }

                val fmtId = "yt_${videoId}_$itag"
                resolvedStreams[fmtId] = ResolvedStreamTarget(directUrl, clientUserAgent)

                parsedFormats += MediaFormatOption(
                    formatId = fmtId,
                    ext = ext,
                    resolution = when {
                        isAudio -> "audio only"
                        width != null && height != null -> "${width}x${height}"
                        height != null -> "${height}p"
                        else -> qualityLabel ?: "720p"
                    },
                    fps = fps,
                    vcodec = vcodec,
                    acodec = acodec,
                    filesizeBytes = sizeBytes,
                    isAudioOnly = isAudio,
                    width = width,
                    height = height,
                    bitrateKbps = bitrateKbps,
                    formatNote = qualityLabel ?: if (isAudio) "YouTube Audio" else "YouTube Stream",
                    isVideoOnly = !isAudio && isAdaptive,
                    audioChannels = audioChannels
                )
            }
        }

        collectArray(streamingData.optJSONArray("formats"), isAdaptive = false)
        collectArray(streamingData.optJSONArray("adaptiveFormats"), isAdaptive = true)

        if (parsedFormats.isEmpty()) {
            val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.startsWith("http") }
            if (hlsUrl != null) {
                val fmtId = "yt_${videoId}_hls"
                resolvedStreams[fmtId] = ResolvedStreamTarget(hlsUrl, clientUserAgent)
                parsedFormats += MediaFormatOption(
                    formatId = fmtId,
                    ext = "mp4",
                    resolution = "1080p",
                    fps = 30,
                    vcodec = "avc1",
                    acodec = "mp4a.40.2",
                    filesizeBytes = null,
                    isAudioOnly = false,
                    width = 1920,
                    height = 1080,
                    bitrateKbps = null,
                    formatNote = "YouTube HLS",
                    isVideoOnly = false
                )
            }
        }

        if (parsedFormats.isEmpty()) return null
        return MediaProbeInfo(
            url = originalUrl,
            title = title,
            uploader = author,
            channelName = author,
            durationSeconds = durationSec,
            description = description,
            thumbnailUrl = thumbUrl,
            extractor = "YouTube (Built-in Android)",
            formats = parsedFormats,
            videoId = videoId
        )
    }

    private fun buildHlsProbeInfo(
        originalUrl: String,
        finalUrl: String,
        playlistText: String
    ): EngineResult<MediaProbeInfo> {
        val baseUri = URI(finalUrl)
        val lines = playlistText.lines()
        val formats = mutableListOf<MediaFormatOption>()
        var pendingHeight = 720
        var pendingWidth = 1280
        var pendingBandwidthKbps: Int? = null
        var pendingIsStreamInf = false

        lines.forEachIndexed { idx, rawLine ->
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                pendingIsStreamInf = true
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""").find(line)
                pendingWidth = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1280
                pendingHeight = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 720
                val bw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
                pendingBandwidthKbps = bw?.let { (it / 1000L).toInt().coerceAtLeast(1) }
            } else if (pendingIsStreamInf && line.isNotBlank() && !line.startsWith("#")) {
                val variantUrl = runCatching { baseUri.resolve(line).toString() }.getOrDefault(line)
                val fmtId = "builtin_hls_${variantUrl.hashCode().toUInt()}_$idx"
                resolvedStreams[fmtId] = ResolvedStreamTarget(variantUrl)
                formats += MediaFormatOption(
                    formatId = fmtId,
                    ext = "mp4",
                    resolution = "${pendingWidth}x${pendingHeight}",
                    fps = 30,
                    vcodec = "avc1",
                    acodec = "mp4a.40.2",
                    filesizeBytes = null,
                    isAudioOnly = false,
                    width = pendingWidth,
                    height = pendingHeight,
                    bitrateKbps = pendingBandwidthKbps,
                    formatNote = "HLS ${pendingHeight}p",
                    isVideoOnly = false
                )
                pendingIsStreamInf = false
            }
        }

        if (formats.isEmpty()) {
            // Single-variant media playlist
            val fmtId = "builtin_hls_${finalUrl.hashCode().toUInt()}"
            resolvedStreams[fmtId] = ResolvedStreamTarget(finalUrl)
            formats += MediaFormatOption(
                formatId = fmtId,
                ext = "mp4",
                resolution = "720p",
                fps = 30,
                vcodec = "avc1",
                acodec = "mp4a.40.2",
                filesizeBytes = null,
                isAudioOnly = false,
                width = 1280,
                height = 720,
                bitrateKbps = null,
                formatNote = "HLS Media Playlist",
                isVideoOnly = false
            )
        }

        return EngineResult.Success(
            MediaProbeInfo(
                url = originalUrl,
                title = deriveTitleFromUrl(finalUrl),
                uploader = baseUri.host ?: "HLS Stream",
                durationSeconds = 0L,
                thumbnailUrl = null,
                extractor = "LoopCast Built-in HLS",
                formats = formats,
                videoId = originalUrl.hashCode().toString()
            )
        )
    }

    private fun headContentLength(streamUrl: String): Long? {
        return runCatching {
            val req = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", ResolvedStreamTarget.DEFAULT_UA)
                .head()
                .build()
            client.newCall(req).execute().use { resp ->
                resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
            }
        }.getOrNull()
    }

    private fun parseTotalSize(contentRange: String?, contentLength: String?): Long? {
        if (!contentRange.isNullOrBlank()) {
            val totalStr = contentRange.substringAfter('/', "").trim()
            totalStr.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        return contentLength?.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun isHlsPlaylist(contentType: String, url: String): Boolean {
        val path = url.substringBefore('?').lowercase(Locale.US)
        return path.endsWith(".m3u8") || contentType.contains("mpegurl")
    }

    private fun isDirectMediaContentType(contentType: String, url: String): Boolean {
        if (contentType.startsWith("video/") || contentType.startsWith("audio/")) return true
        val path = url.substringBefore('?').lowercase(Locale.US)
        return path.endsWith(".mp4") || path.endsWith(".m4a") || path.endsWith(".webm") ||
            path.endsWith(".mp3") || path.endsWith(".opus") || path.endsWith(".wav") ||
            path.endsWith(".mov") || path.endsWith(".mkv")
    }

    private fun inferExtension(contentType: String, url: String): String {
        val path = url.substringBefore('?').lowercase(Locale.US)
        return when {
            path.endsWith(".m3u8") -> "m3u8"
            path.endsWith(".mp4") || contentType.contains("mp4") -> "mp4"
            path.endsWith(".m4a") -> "m4a"
            path.endsWith(".mp3") || contentType.contains("mpeg") -> "mp3"
            path.endsWith(".webm") || contentType.contains("webm") -> "webm"
            path.endsWith(".opus") || contentType.contains("opus") -> "opus"
            path.endsWith(".ogg") || contentType.contains("ogg") -> "ogg"
            path.endsWith(".wav") -> "wav"
            path.endsWith(".mkv") -> "mkv"
            else -> "mp4"
        }
    }

    private fun inferHeightFromUrl(url: String): Int {
        val match = Regex("(\\d{3,4})p").find(url)
        val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return parsed?.coerceIn(144, 4320) ?: 720
    }

    private fun deriveTitleFromUrl(url: String): String {
        val rawName = runCatching {
            val path = URI(url).path.orEmpty().trimEnd('/')
            URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
        }.getOrDefault("")
        return rawName.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
            .ifBlank { "LoopCast Media" }
    }

    private fun extractHtmlTitle(html: String): String? {
        extractMetaContent(html, "og:title")?.let { return it }
        val match = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)
        return match?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractMetaContent(html: String, propertyName: String): String? {
        val escaped = Regex.escape(propertyName)
        val p1 = Regex("""<meta[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val p2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$escaped["']""", RegexOption.IGNORE_CASE)
        return (p1.find(html) ?: p2.find(html))?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractVideoTagUrls(html: String, baseUrl: String): List<String> {
        val urls = mutableListOf<String>()
        val tagRegex = Regex("""<(?:video|source)[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        tagRegex.findAll(html).forEach { match ->
            val src = unescapeUrl(match.groupValues[1].trim())
            runCatching {
                val resolved = URI(baseUrl).resolve(src).toString()
                if (resolved.startsWith("http://") || resolved.startsWith("https://")) {
                    urls += resolved
                }
            }
        }
        return urls
    }

    private fun extractJsonLdVideoUrls(html: String): List<String> {
        val urls = mutableListOf<String>()
        val regex = Regex(
            """<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        regex.findAll(html).forEach { match ->
            val jsonText = match.groupValues[1].trim()
            val urlMatch = Regex(""""contentUrl"\s*:\s*"([^"]+)"""").find(jsonText)
            urlMatch?.groupValues?.getOrNull(1)?.let { raw ->
                val clean = unescapeUrl(raw)
                if (clean.startsWith("http")) urls += clean
            }
        }
        return urls
    }

    private fun extractEmbeddedMediaJsonUrls(html: String): List<String> {
        val urls = mutableListOf<String>()
        val jsonKeyRegex = Regex(
            """"(?:playable_url_quality_hd|playable_url|video_url|playbackUrl|hd_src|sd_src|hls_url|m3u8_url|mp4_url|fallback_url)"\s*:\s*"(https?:[^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        jsonKeyRegex.findAll(html).take(12).forEach { match ->
            urls += unescapeUrl(match.groupValues[1])
        }
        val directRegex = Regex("""https?://[^\s"'<>\\]+\.(?:mp4|m4a|webm|mp3|m3u8)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
        directRegex.findAll(html).take(10).forEach { match ->
            urls += unescapeUrl(match.value)
        }
        return urls
    }

    private fun unescapeUrl(raw: String): String =
        raw.replace("\\u0026", "&")
            .replace("\\u002F", "/")
            .replace("\\u003D", "=")
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .trim()

    private fun extractBalancedJsonObject(text: String, startOffset: Int): String? {
        val openIdx = text.indexOf('{', startOffset).takeIf { it >= 0 } ?: return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openIdx until text.length) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(openIdx, i + 1)
                    }
                }
            }
        }
        return null
    }

    private data class YouTubeInnerTubeClient(
        val name: String,
        val version: String,
        val userAgent: String,
        val osName: String,
        val osVersion: String,
        val androidSdkVersion: Int?,
        val deviceMake: String,
        val deviceModel: String
    )

    companion object {
        private val YT_ID_PATTERNS = listOf(
            Regex("""(?:youtube\.com|music\.youtube\.com)/watch\?[^#]*v=([A-Za-z0-9_-]{11})"""),
            Regex("""youtu\.be/([A-Za-z0-9_-]{11})"""),
            Regex("""youtube\.com/(?:shorts|live|embed|v)/([A-Za-z0-9_-]{11})""")
        )

        fun extractYouTubeVideoId(url: String): String? {
            for (p in YT_ID_PATTERNS) {
                val m = p.find(url)
                if (m != null) return m.groupValues[1]
            }
            return null
        }
    }
}
