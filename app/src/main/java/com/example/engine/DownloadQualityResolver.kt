package com.example.engine

import com.example.model.AudioOutputFormat
import com.example.model.AudioQualityOption
import com.example.model.DownloadMode
import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.model.ResolutionOption
import com.example.model.ResolvedDownloadPlan
import kotlin.math.roundToLong

/**
 * Intelligent resolution and audio quality resolver for yt-dlp metadata.
 *
 * Rules enforced:
 * - Resolutions are identified strictly by actual video HEIGHT (e.g., 1920x1080 -> 1080p, NEVER 1920p).
 * - Only actually available resolutions from the extracted metadata are returned.
 * - Sorted strictly highest to lowest and deduplicated per height.
 * - Original yt-dlp format IDs are preserved internally for exact execution.
 * - Estimates file size from bitrate + duration when yt-dlp omits exact filesize.
 * - Accurately indicates when separate video + audio streams require FFmpeg merging.
 */
object DownloadQualityResolver {

    private val RESOLUTION_REGEX = Regex("^(\\d{2,5})x(\\d{2,5})$", RegexOption.IGNORE_CASE)
    private val HEIGHT_P_REGEX = Regex("(\\d{3,4})p", RegexOption.IGNORE_CASE)

    /**
     * Resolves clean, deduplicated video resolutions sorted highest-to-lowest for VIDEO_AUDIO or VIDEO_ONLY.
     * Returns an empty list for AUDIO_ONLY mode (where the video resolution selector must be hidden).
     */
    fun resolveResolutions(
        probe: MediaProbeInfo,
        mode: DownloadMode
    ): List<ResolutionOption> {
        if (mode == DownloadMode.AUDIO_ONLY) return emptyList()

        val videoCandidates = probe.formats.filter { fmt ->
            !fmt.isAudioOnly && hasUsableVideoStream(fmt)
        }
        if (videoCandidates.isEmpty()) return emptyList()

        val audioCandidates = probe.formats.filter { it.isAudioOnly && it.formatId.isNotBlank() }

        // Group strictly by actual video height
        val groupedByHeight = linkedMapOf<Int, MutableList<MediaFormatOption>>()
        for (fmt in videoCandidates) {
            val actualHeight = extractActualHeight(fmt) ?: continue
            if (actualHeight < 72) continue
            groupedByHeight.getOrPut(actualHeight) { mutableListOf() }.add(fmt)
        }

        return groupedByHeight.entries
            .sortedByDescending { it.key }
            .map { (height, group) ->
                val chosen = selectBestVideoFormatInGroup(group, mode)
                val isProgressive = !chosen.isVideoOnly &&
                    chosen.acodec.isNotBlank() &&
                    !chosen.acodec.equals("none", ignoreCase = true)

                val pairedAudio = if (mode == DownloadMode.VIDEO_AUDIO && !isProgressive) {
                    selectBestCompatibleAudio(audioCandidates, chosen.ext)
                } else {
                    null
                }

                val requiresMerge = mode == DownloadMode.VIDEO_AUDIO && !isProgressive
                val videoSize = resolveSizeBytes(chosen, probe.durationSeconds)
                val audioSize = if (requiresMerge && pairedAudio != null) {
                    resolveSizeBytes(pairedAudio, probe.durationSeconds)
                } else null

                val combinedSize: Long?
                val isExact: Boolean
                if (requiresMerge) {
                    combinedSize = when {
                        videoSize.first != null && audioSize?.first != null -> videoSize.first!! + audioSize.first!!
                        videoSize.first != null -> videoSize.first
                        else -> null
                    }
                    isExact = videoSize.second && (audioSize?.second ?: false)
                } else {
                    combinedSize = videoSize.first
                    isExact = videoSize.second
                }

                val actualWidth = extractActualWidth(chosen)
                val (label, badge) = formatResolutionLabel(height)

                ResolutionOption(
                    height = height,
                    width = actualWidth,
                    label = label,
                    badge = badge,
                    fps = chosen.fps?.takeIf { it > 0 },
                    primaryFormatId = chosen.formatId,
                    candidateFormatIds = group.map { it.formatId }.distinct(),
                    containerExt = chosen.ext.lowercase().ifBlank { "mp4" },
                    vcodec = chosen.vcodec,
                    acodec = if (requiresMerge) pairedAudio?.acodec ?: "bestaudio" else chosen.acodec,
                    isProgressive = isProgressive,
                    requiresSeparateAudioMerge = requiresMerge,
                    pairedAudioFormatId = pairedAudio?.formatId,
                    estimatedSizeBytes = combinedSize,
                    isExactSize = isExact
                )
            }
    }

    /**
     * Resolves clean audio quality options sorted highest-bitrate to lowest for AUDIO_ONLY mode.
     * Supports videos with multiple audio tracks/languages.
     */
    fun resolveAudioQualities(probe: MediaProbeInfo): List<AudioQualityOption> {
        val audioFormats = probe.formats
            .filter { it.isAudioOnly && it.formatId.isNotBlank() }

        val sourceList = if (audioFormats.isNotEmpty()) {
            audioFormats
        } else {
            // Fallback for single-stream progressive videos with embedded audio
            probe.formats.filter {
                it.formatId.isNotBlank() &&
                    it.acodec.isNotBlank() &&
                    !it.acodec.equals("none", ignoreCase = true)
            }
        }

        val mapped = sourceList.map { fmt ->
            val bitrate = fmt.bitrateKbps?.takeIf { it > 0 } ?: inferBitrateFromSize(fmt, probe.durationSeconds)
            val (sizeBytes, exact) = resolveSizeBytes(fmt, probe.durationSeconds)
            val codecLabel = simplifyAudioCodec(fmt.acodec, fmt.ext)
            val lang = fmt.language?.trim()?.takeIf { it.isNotBlank() }
            val note = fmt.formatNote?.trim()?.takeIf {
                it.isNotBlank() &&
                    !it.equals("Default", ignoreCase = true) &&
                    !it.equals("audio only", ignoreCase = true)
            }
            val label = buildString {
                if (bitrate > 0) append("${bitrate} kbps") else append("Best Audio")
                append(" • $codecLabel")
                if (!lang.isNullOrBlank()) append(" • ${lang.uppercase()}")
                if (!note.isNullOrBlank() && !note.contains(lang.orEmpty(), ignoreCase = true)) {
                    append(" ($note)")
                }
            }
            AudioQualityOption(
                formatId = fmt.formatId,
                label = label,
                bitrateKbps = bitrate,
                ext = fmt.ext.lowercase().ifBlank { "m4a" },
                acodec = fmt.acodec,
                language = lang,
                channels = fmt.audioChannels,
                estimatedSizeBytes = sizeBytes,
                isExactSize = exact
            )
        }

        // Deduplicate near-identical tracks (same rounded bitrate bucket, codec, and language) keeping highest bitrate
        val seenKeys = mutableSetOf<String>()
        return mapped
            .sortedWith(
                compareByDescending<AudioQualityOption> { it.bitrateKbps }
                    .thenByDescending { it.ext == "m4a" || it.ext == "webm" }
                    .thenByDescending { it.estimatedSizeBytes ?: 0L }
            )
            .filter { opt ->
                val key = "${opt.bitrateKbps}_${simplifyAudioCodec(opt.acodec, opt.ext)}_${opt.language.orEmpty().lowercase()}"
                seenKeys.add(key)
            }
    }

    /**
     * Builds the exact real yt-dlp download execution plan for the selected mode and quality.
     */
    fun buildDownloadPlan(
        probe: MediaProbeInfo,
        mode: DownloadMode,
        selectedResolution: ResolutionOption?,
        selectedAudio: AudioQualityOption?,
        audioOutputFormat: AudioOutputFormat = AudioOutputFormat.M4A
    ): ResolvedDownloadPlan {
        val safeTitle = probe.title.ifBlank { "LoopCast Media" }
        val safeChannel = probe.channelName.ifBlank { probe.uploader }

        return when (mode) {
            DownloadMode.VIDEO_AUDIO -> {
                val res = selectedResolution ?: resolveResolutions(probe, DownloadMode.VIDEO_AUDIO).firstOrNull()
                if (res != null) {
                    if (res.isProgressive && !res.requiresSeparateAudioMerge) {
                        ResolvedDownloadPlan(
                            url = probe.url,
                            videoId = probe.videoId,
                            title = safeTitle,
                            channelName = safeChannel,
                            thumbnailUrl = probe.thumbnailUrl,
                            durationSeconds = probe.durationSeconds,
                            mode = mode,
                            resolutionLabel = res.label,
                            ytDlpFormatSelector = res.primaryFormatId,
                            targetExtension = res.containerExt,
                            mergeOutputFormat = null,
                            extractAudioFormat = null,
                            requiresFfmpeg = false,
                            expectedSizeBytes = res.estimatedSizeBytes
                        )
                    } else {
                        val audioSelector = res.pairedAudioFormatId ?: "bestaudio[ext=m4a]/bestaudio"
                        val selector = "${res.primaryFormatId}+$audioSelector/${res.primaryFormatId}+bestaudio/best[height<=${res.height}]"
                        // Prefer MP4 container when compatible (H.264/HEVC/AV1 + AAC/M4A), otherwise allow MP4/MKV cleanly
                        val preferMp4 = isMp4CompatibleVideo(res.vcodec, res.containerExt)
                        val mergeFmt = if (preferMp4) "mp4" else "mkv"
                        ResolvedDownloadPlan(
                            url = probe.url,
                            videoId = probe.videoId,
                            title = safeTitle,
                            channelName = safeChannel,
                            thumbnailUrl = probe.thumbnailUrl,
                            durationSeconds = probe.durationSeconds,
                            mode = mode,
                            resolutionLabel = res.label,
                            ytDlpFormatSelector = selector,
                            targetExtension = mergeFmt,
                            mergeOutputFormat = mergeFmt,
                            extractAudioFormat = null,
                            requiresFfmpeg = true,
                            expectedSizeBytes = res.estimatedSizeBytes
                        )
                    }
                } else {
                    ResolvedDownloadPlan(
                        url = probe.url,
                        videoId = probe.videoId,
                        title = safeTitle,
                        channelName = safeChannel,
                        thumbnailUrl = probe.thumbnailUrl,
                        durationSeconds = probe.durationSeconds,
                        mode = mode,
                        resolutionLabel = "Best Available",
                        ytDlpFormatSelector = "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best",
                        targetExtension = "mp4",
                        mergeOutputFormat = "mp4",
                        extractAudioFormat = null,
                        requiresFfmpeg = true,
                        expectedSizeBytes = null
                    )
                }
            }

            DownloadMode.VIDEO_ONLY -> {
                val res = selectedResolution ?: resolveResolutions(probe, DownloadMode.VIDEO_ONLY).firstOrNull()
                if (res != null) {
                    // Never download or merge audio in VIDEO_ONLY mode; preserve original video quality and container
                    ResolvedDownloadPlan(
                        url = probe.url,
                        videoId = probe.videoId,
                        title = safeTitle,
                        channelName = safeChannel,
                        thumbnailUrl = probe.thumbnailUrl,
                        durationSeconds = probe.durationSeconds,
                        mode = mode,
                        resolutionLabel = res.label,
                        ytDlpFormatSelector = res.primaryFormatId,
                        targetExtension = res.containerExt,
                        mergeOutputFormat = null,
                        extractAudioFormat = null,
                        requiresFfmpeg = false,
                        expectedSizeBytes = res.estimatedSizeBytes
                    )
                } else {
                    ResolvedDownloadPlan(
                        url = probe.url,
                        videoId = probe.videoId,
                        title = safeTitle,
                        channelName = safeChannel,
                        thumbnailUrl = probe.thumbnailUrl,
                        durationSeconds = probe.durationSeconds,
                        mode = mode,
                        resolutionLabel = "Best Video Only",
                        ytDlpFormatSelector = "bestvideo",
                        targetExtension = "mp4",
                        mergeOutputFormat = null,
                        extractAudioFormat = null,
                        requiresFfmpeg = false,
                        expectedSizeBytes = null
                    )
                }
            }

            DownloadMode.AUDIO_ONLY -> {
                val audio = selectedAudio ?: resolveAudioQualities(probe).firstOrNull()
                val selector = audio?.formatId?.ifBlank { null } ?: when (audioOutputFormat) {
                    AudioOutputFormat.M4A -> "bestaudio[ext=m4a]/bestaudio/best"
                    AudioOutputFormat.OPUS -> "bestaudio[acodec^=opus]/bestaudio/best"
                    AudioOutputFormat.MP3 -> "bestaudio/best"
                }

                // Only invoke FFmpeg conversion when target format differs from native audio stream
                val sourceExt = audio?.ext?.lowercase().orEmpty()
                val sourceCodec = audio?.acodec?.lowercase().orEmpty()
                val alreadyNativeTarget = when (audioOutputFormat) {
                    AudioOutputFormat.M4A -> sourceExt == "m4a" && (sourceCodec.contains("mp4a") || sourceCodec.contains("aac") || sourceCodec == "none")
                    AudioOutputFormat.OPUS -> sourceExt == "opus"
                    AudioOutputFormat.MP3 -> sourceExt == "mp3"
                }
                val needsConversion = !alreadyNativeTarget
                val qualityLabel = if (audio != null && audio.bitrateKbps > 0) {
                    "${audioOutputFormat.label} • ${audio.bitrateKbps} kbps"
                } else {
                    "${audioOutputFormat.label} Audio"
                }

                ResolvedDownloadPlan(
                    url = probe.url,
                    videoId = probe.videoId,
                    title = safeTitle,
                    channelName = safeChannel,
                    thumbnailUrl = probe.thumbnailUrl,
                    durationSeconds = probe.durationSeconds,
                    mode = mode,
                    resolutionLabel = qualityLabel,
                    ytDlpFormatSelector = selector,
                    targetExtension = audioOutputFormat.extension,
                    mergeOutputFormat = null,
                    extractAudioFormat = if (needsConversion) audioOutputFormat else null,
                    requiresFfmpeg = needsConversion,
                    expectedSizeBytes = audio?.estimatedSizeBytes
                )
            }
        }
    }

    /**
     * Extracts actual video HEIGHT from yt-dlp metadata.
     * Strictly uses height (second number in WxH, e.g., 1920x1080 -> 1080), NEVER width.
     */
    fun extractActualHeight(fmt: MediaFormatOption): Int? {
        if (fmt.height != null && fmt.height > 0) return fmt.height
        val resMatch = RESOLUTION_REGEX.matchEntire(fmt.resolution.trim())
        if (resMatch != null) {
            return resMatch.groupValues[2].toIntOrNull()?.takeIf { it > 0 }
        }
        val pMatch = HEIGHT_P_REGEX.find(fmt.resolution) ?: fmt.formatNote?.let { HEIGHT_P_REGEX.find(it) }
        if (pMatch != null) {
            return pMatch.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        }
        return null
    }

    fun extractActualWidth(fmt: MediaFormatOption): Int? {
        if (fmt.width != null && fmt.width > 0) return fmt.width
        val resMatch = RESOLUTION_REGEX.matchEntire(fmt.resolution.trim())
        if (resMatch != null) {
            return resMatch.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        }
        return null
    }

    fun formatResolutionLabel(height: Int): Pair<String, String?> = when {
        height >= 8640 -> "16K (${height}p)" to "16K"
        height >= 4320 -> "8K (${height}p)" to "8K"
        height >= 2160 -> "4K (${height}p)" to "4K UHD"
        height >= 1440 -> "2K / QHD (${height}p)" to "2K QHD"
        height == 1080 -> "1080p Full HD" to "Full HD"
        height == 720 -> "720p HD" to "HD"
        height == 480 -> "480p SD" to "SD"
        height == 360 -> "360p" to null
        height == 240 -> "240p" to null
        height == 144 -> "144p" to null
        else -> "${height}p" to when {
            height > 1440 -> "UHD"
            height > 1080 -> "QHD"
            height > 720 -> "HD+"
            else -> null
        }
    }

    private fun hasUsableVideoStream(fmt: MediaFormatOption): Boolean {
        if (fmt.formatId.isBlank()) return false
        val vc = fmt.vcodec.lowercase()
        val hasVcodec = vc.isNotBlank() && vc != "none"
        val hasHeight = extractActualHeight(fmt) != null
        return hasVcodec || hasHeight
    }

    private fun selectBestVideoFormatInGroup(
        group: List<MediaFormatOption>,
        mode: DownloadMode
    ): MediaFormatOption {
        return group.maxWithOrNull(
            compareBy<MediaFormatOption> { fmt ->
                // In VIDEO_ONLY mode, strongly prefer true video-only streams (no audio payload wasted)
                if (mode == DownloadMode.VIDEO_ONLY) {
                    if (fmt.isVideoOnly) 2 else 0
                } else {
                    // In VIDEO_AUDIO mode, progressive MP4 avoids FFmpeg merge if at matching quality;
                    // otherwise prefer MP4 container with H.264/avc1 for universal ExoPlayer compatibility
                    val progressive = !fmt.isVideoOnly && !fmt.acodec.equals("none", ignoreCase = true)
                    if (progressive && fmt.ext.equals("mp4", ignoreCase = true)) 3
                    else if (progressive) 2
                    else 1
                }
            }.thenBy { fmt ->
                // Prefer MP4 + H.264/HEVC for hardware decoding on Android ExoPlayer
                val extScore = when (fmt.ext.lowercase()) {
                    "mp4" -> 3
                    "webm" -> 2
                    else -> 1
                }
                val codecScore = when {
                    fmt.vcodec.startsWith("avc", ignoreCase = true) || fmt.vcodec.contains("264") -> 3
                    fmt.vcodec.startsWith("vp9", ignoreCase = true) || fmt.vcodec.startsWith("hev", ignoreCase = true) || fmt.vcodec.startsWith("hvc", ignoreCase = true) -> 2
                    else -> 1
                }
                extScore * 10 + codecScore
            }.thenBy { it.fps ?: 0 }
                .thenBy { it.bitrateKbps ?: 0 }
                .thenBy { it.filesizeBytes ?: 0L }
        ) ?: group.first()
    }

    private fun selectBestCompatibleAudio(
        audioCandidates: List<MediaFormatOption>,
        videoExt: String
    ): MediaFormatOption? {
        if (audioCandidates.isEmpty()) return null
        val preferM4a = videoExt.equals("mp4", ignoreCase = true)
        return audioCandidates.maxWithOrNull(
            compareBy<MediaFormatOption> { fmt ->
                if (preferM4a) {
                    when {
                        fmt.ext.equals("m4a", ignoreCase = true) -> 3
                        fmt.acodec.startsWith("mp4a", ignoreCase = true) -> 2
                        else -> 1
                    }
                } else {
                    when {
                        fmt.ext.equals("webm", ignoreCase = true) || fmt.acodec.startsWith("opus", ignoreCase = true) -> 3
                        fmt.ext.equals("m4a", ignoreCase = true) -> 2
                        else -> 1
                    }
                }
            }.thenBy { it.bitrateKbps ?: 0 }
                .thenBy { it.filesizeBytes ?: 0L }
        )
    }

    private fun resolveSizeBytes(fmt: MediaFormatOption, durationSeconds: Long): Pair<Long?, Boolean> {
        val exact = fmt.filesizeBytes?.takeIf { it > 0L }
        if (exact != null) return exact to true
        val kbps = fmt.bitrateKbps?.takeIf { it > 0 }
        if (kbps != null && durationSeconds > 0L) {
            val estimated = ((kbps.toDouble() * 1000.0 / 8.0) * durationSeconds.toDouble()).roundToLong()
            if (estimated > 0L) return estimated to false
        }
        return null to false
    }

    private fun inferBitrateFromSize(fmt: MediaFormatOption, durationSeconds: Long): Int {
        val bytes = fmt.filesizeBytes?.takeIf { it > 0L } ?: return 0
        if (durationSeconds <= 0L) return 0
        return (((bytes * 8.0) / durationSeconds) / 1000.0).roundToLong().toInt().coerceAtLeast(1)
    }

    private fun isMp4CompatibleVideo(vcodec: String, ext: String): Boolean {
        val vc = vcodec.lowercase()
        return ext.equals("mp4", ignoreCase = true) ||
            vc.startsWith("avc") ||
            vc.contains("264") ||
            vc.startsWith("hev") ||
            vc.startsWith("hvc") ||
            vc.startsWith("av01")
    }

    private fun simplifyAudioCodec(acodec: String, ext: String): String {
        val lc = acodec.lowercase()
        return when {
            lc.startsWith("mp4a") || lc.contains("aac") -> "AAC"
            lc.contains("opus") -> "OPUS"
            lc.contains("vorbis") -> "VORBIS"
            lc.contains("mp3") -> "MP3"
            lc.contains("flac") -> "FLAC"
            lc.isNotBlank() && lc != "none" -> lc.substringBefore(".").uppercase()
            else -> ext.uppercase().ifBlank { "AUDIO" }
        }
    }
}
