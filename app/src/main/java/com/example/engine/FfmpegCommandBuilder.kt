package com.example.engine

import com.example.model.AudioRoutingMode
import com.example.model.EncoderPreference
import com.example.model.LoopMode
import com.example.model.StreamRequest
import com.example.model.TransitionType
import com.example.security.InputValidator
import kotlin.math.pow

data class ParsedFfmpegProgress(
    val frame: Long = 0L,
    val fps: Float = 0f,
    val bitrateKbps: Float = 0f,
    val speed: String = "0.0x",
    val droppedFrames: Long = 0L,
    val outTimeSeconds: Long = 0L
)

/**
 * Injection-safe FFmpeg and yt-dlp command argument builder.
 * Always builds explicit argv lists (never shell command strings) and sanitizes all parameters.
 */
object FfmpegCommandBuilder {

    fun selectVideoEncoder(
        preference: EncoderPreference,
        availableEncoders: List<String>
    ): String {
        val hwPriority = listOf(
            "h264_nvenc",
            "h264_qsv",
            "h264_amf",
            "h264_videotoolbox",
            "h264_vaapi",
            "h264_mediacodec"
        )
        val detectedHw = hwPriority.firstOrNull { availableEncoders.contains(it) }
        return when (preference) {
            EncoderPreference.SOFTWARE -> "libx264"
            EncoderPreference.HARDWARE -> detectedHw ?: "libx264"
            EncoderPreference.AUTOMATIC -> detectedHw ?: "libx264"
        }
    }

    /**
     * Builds an FFmpeg argv list that maintains ONE continuous RTMP/RTMPS output connection
     * across infinite or limited single-video and playlist loops, with optional audio mixing,
     * watermark overlay, and shared-pipeline simultaneous recording (-f tee).
     */
    fun buildStreamArgs(
        request: StreamRequest,
        concatListPath: String?,
        micPipePath: String?,
        resolvedEncoder: String
    ): List<String> {
        require(InputValidator.isValidRtmpUrl(request.serverUrl)) {
            "Invalid RTMP/RTMPS server URL"
        }
        require(request.mediaPaths.isNotEmpty()) {
            "At least one media input is required"
        }

        val (width, height) = parseResolution(request.resolution)
        val safeFps = request.fps.coerceIn(15, 60)
        val safeVideoBitrate = request.videoBitrateKbps.coerceIn(300, 25000)
        val safeAudioBitrate = request.audioBitrateKbps.coerceIn(64, 320)
        val encoder = if (InputValidator.isAllowedCodec(resolvedEncoder)) resolvedEncoder else "libx264"

        val args = mutableListOf(
            "ffmpeg",
            "-hide_banner",
            "-loglevel", "warning",
            "-stats",
            "-re"
        )

        val loopCountArg = when (request.loopMode) {
            LoopMode.INFINITE,
            LoopMode.SINGLE_VIDEO,
            LoopMode.PLAYLIST_LOOP,
            LoopMode.CUSTOM_PLAYLIST,
            LoopMode.SCHEDULED_PLAYLIST -> "-1"
            LoopMode.SEQUENTIAL -> "0"
            LoopMode.LIMITED_COUNT -> (request.loopCount.coerceAtLeast(1) - 1).toString()
        }

        val isMultiInput = request.mediaPaths.size > 1 && !concatListPath.isNullOrBlank()
        if (loopCountArg != "0") {
            args += listOf("-fflags", "+genpts")
        }
        if (isMultiInput) {
            args += listOf(
                "-f", "concat",
                "-safe", "0",
                "-stream_loop", loopCountArg,
                "-i", concatListPath!!
            )
        } else {
            args += listOf(
                "-stream_loop", loopCountArg,
                "-i", request.mediaPaths.first()
            )
        }

        var nextInputIndex = 1
        val micInputIndex: Int? = if (
            request.audioMixer.micEnabled &&
            !request.audioMixer.micMuted &&
            request.audioMixer.routingMode != AudioRoutingMode.VIDEO_ONLY &&
            request.audioMixer.routingMode != AudioRoutingMode.MUTED &&
            !micPipePath.isNullOrBlank()
        ) {
            args += listOf(
                "-f", "s16le",
                "-ar", "48000",
                "-ac", "1",
                "-i", micPipePath
            )
            nextInputIndex++
        } else {
            null
        }

        val logoInputIndex: Int? = if (
            request.watermark.enabled &&
            request.watermark.logoPathOrUri.isNotBlank() &&
            !request.watermark.logoPathOrUri.startsWith("content://")
        ) {
            args += listOf("-i", request.watermark.logoPathOrUri)
            nextInputIndex++
        } else {
            null
        }

        // Video normalization + transition + watermark filter chain
        val filterChains = mutableListOf<String>()
        var currentVideoPad = "0:v"
        val normFilter = buildString {
            append("[$currentVideoPad]scale=$width:$height:force_original_aspect_ratio=decrease,")
            append("pad=$width:$height:(ow-iw)/2:(oh-ih)/2:color=black,")
            append("fps=$safeFps,format=yuv420p")
            if (request.transitionType == TransitionType.FADE || request.transitionType == TransitionType.CROSSFADE) {
                val dur = request.transitionDurationSec.coerceIn(0.3f, 5.0f)
                append(",fade=t=in:st=0:d=$dur")
            }
            append("[vnorm]")
        }
        filterChains += normFilter
        currentVideoPad = "vnorm"

        if (logoInputIndex != null) {
            val logoWidth = (width * request.watermark.sizePercent.coerceIn(5, 45)) / 100
            val alpha = request.watermark.opacity.coerceIn(0.1f, 1.0f)
            val enableClause = if (request.watermark.durationSeconds > 0) {
                ":enable='between(t,0,${request.watermark.durationSeconds})'"
            } else ""
            filterChains += "[$logoInputIndex:v]scale=$logoWidth:-1,format=rgba,colorchannelmixer=aa=$alpha[wmlogo]"
            filterChains += "[$currentVideoPad][wmlogo]overlay=${request.watermark.position.ffmpegOverlayExpr}$enableClause[vlogo]"
            currentVideoPad = "vlogo"
        }

        if (request.watermark.enabled && request.watermark.text.isNotBlank()) {
            val safeText = InputValidator.sanitizeWatermarkText(request.watermark.text)
            if (safeText.isNotEmpty()) {
                val alpha = request.watermark.opacity.coerceIn(0.1f, 1.0f)
                val fontSize = (height * request.watermark.sizePercent.coerceIn(3, 18)) / 200
                val enableClause = if (request.watermark.durationSeconds > 0) {
                    ":enable='between(t,0,${request.watermark.durationSeconds})'"
                } else ""
                filterChains += "[$currentVideoPad]drawtext=text='$safeText':fontcolor=white@$alpha:fontsize=$fontSize:x=${request.watermark.position.ffmpegTextX}:y=${request.watermark.position.ffmpegTextY}:box=1:boxcolor=black@0.45:boxborderw=8$enableClause[vtext]"
                currentVideoPad = "vtext"
            }
        }

        // Audio mixer filter chain
        val audioPad = buildAudioFilterChain(request, micInputIndex, filterChains)

        args += listOf("-filter_complex", filterChains.joinToString(";"))
        args += listOf("-map", "[$currentVideoPad]", "-map", "[$audioPad]")

        // Video encoding configuration
        args += listOf(
            "-c:v", encoder,
            "-b:v", "${safeVideoBitrate}k",
            "-maxrate", "${(safeVideoBitrate * 1.15f).toInt()}k",
            "-bufsize", "${safeVideoBitrate * 2}k",
            "-g", (safeFps * 2).toString(),
            "-keyint_min", (safeFps * 2).toString()
        )
        if (encoder == "libx264") {
            args += listOf("-preset", "veryfast", "-tune", "zerolatency", "-pix_fmt", "yuv420p")
        } else if (encoder.contains("nvenc")) {
            args += listOf("-preset", "p4", "-rc", "cbr")
        }

        // Audio encoding configuration
        args += listOf(
            "-c:a", "aac",
            "-b:a", "${safeAudioBitrate}k",
            "-ar", "48000",
            "-ac", "2"
        )
        val usingNullAudio = !request.audioMixer.let { m ->
            (m.videoAudioEnabled && !m.videoMuted && (m.routingMode == AudioRoutingMode.VIDEO_ONLY || m.routingMode == AudioRoutingMode.BOTH)) ||
                micInputIndex != null
        }
        if (usingNullAudio) {
            args += "-shortest"
        }

        val fullRtmpTarget = combineRtmpTarget(request.serverUrl, request.streamKey)
        if (request.recordSimultaneously && !request.recordingOutputPath.isNullOrBlank()) {
            // Shared encoded output pipeline via tee muxer (zero duplicate encoding)
            val recFmt = if (InputValidator.isAllowedFormat(request.recordingFormat)) request.recordingFormat else "mp4"
            args += listOf(
                "-flags", "+global_header",
                "-f", "tee",
                "[f=flv:onfail=ignore]$fullRtmpTarget|[f=$recFmt]${request.recordingOutputPath}"
            )
        } else {
            args += listOf(
                "-f", "flv",
                "-flvflags", "no_duration_filesize",
                fullRtmpTarget
            )
        }

        return args
    }

    private fun buildAudioFilterChain(
        request: StreamRequest,
        micInputIndex: Int?,
        filterChains: MutableList<String>
    ): String {
        val mixer = request.audioMixer
        val useVideoAudio = mixer.videoAudioEnabled &&
            !mixer.videoMuted &&
            (mixer.routingMode == AudioRoutingMode.VIDEO_ONLY || mixer.routingMode == AudioRoutingMode.BOTH)
        val useMicAudio = micInputIndex != null

        val videoGainMultiplier = mixer.videoVolume.coerceIn(0f, 2f) * dbToLinear(mixer.videoGainDb)
        val micGainMultiplier = mixer.micVolume.coerceIn(0f, 2f) * dbToLinear(mixer.micGainDb)

        return when {
            useVideoAudio && useMicAudio -> {
                filterChains += "[0:a]volume=$videoGainMultiplier,aresample=async=1:first_pts=0[va]"
                filterChains += "[$micInputIndex:a]volume=$micGainMultiplier,aresample=48000[ma]"
                filterChains += "[va][ma]amix=inputs=2:duration=first:dropout_transition=2,alimiter=limit=0.95[aout]"
                "aout"
            }
            useVideoAudio -> {
                filterChains += "[0:a]volume=$videoGainMultiplier,aresample=async=1:first_pts=0[aout]"
                "aout"
            }
            useMicAudio -> {
                filterChains += "[$micInputIndex:a]volume=$micGainMultiplier,aresample=48000[aout]"
                "aout"
            }
            else -> {
                // Silent stereo track so RTMP ingest servers always receive a valid audio stream
                filterChains += "anullsrc=channel_layout=stereo:sample_rate=48000[aout]"
                "aout"
            }
        }
    }

    fun buildConversionArgs(
        inputPath: String,
        outputPath: String,
        outputFormat: String,
        resolution: String,
        bitrateKbps: Int,
        codec: String,
        extractAudioOnly: Boolean
    ): List<String> {
        val safeCodec = if (InputValidator.isAllowedCodec(codec)) codec else if (extractAudioOnly) "libmp3lame" else "libx264"
        val args = mutableListOf(
            "ffmpeg",
            "-hide_banner",
            "-y",
            "-i", inputPath
        )
        if (extractAudioOnly) {
            args += listOf(
                "-vn",
                "-c:a", safeCodec,
                "-b:a", "${bitrateKbps.coerceIn(64, 320)}k",
                outputPath
            )
        } else {
            if (InputValidator.isValidResolution(resolution)) {
                val (w, h) = parseResolution(resolution)
                args += listOf("-vf", "scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2")
            }
            args += listOf(
                "-c:v", safeCodec,
                "-b:v", "${bitrateKbps.coerceIn(300, 25000)}k",
                "-c:a", "aac",
                "-b:a", "128k",
                outputPath
            )
        }
        return args
    }

    fun buildYtDlpDownloadArgs(
        url: String,
        formatId: String,
        audioOnly: Boolean,
        extractMp3: Boolean,
        remuxMp4: Boolean,
        outputTemplate: String
    ): List<String> {
        require(InputValidator.isValidDownloadUrl(url)) { "Invalid download URL" }
        val args = mutableListOf(
            "yt-dlp",
            "--newline",
            "--no-playlist",
            "--continue",
            "-o", outputTemplate
        )
        if (audioOnly) {
            args += listOf("-f", formatId.ifBlank { "bestaudio/best" })
            if (extractMp3) {
                args += listOf("-x", "--audio-format", "mp3", "--audio-quality", "0")
            }
        } else {
            args += listOf("-f", formatId.ifBlank { "bestvideo+bestaudio/best" })
            if (remuxMp4) {
                args += listOf("--merge-output-format", "mp4")
            }
        }
        args += "--"
        args += url
        return args
    }

    /**
     * Builds injection-safe yt-dlp arguments for the 3-mode Advanced Downloader:
     * - VIDEO_AUDIO: uses exact format selector + `--merge-output-format` ONLY when separate streams require merging.
     * - VIDEO_ONLY: downloads selected video stream only, never merges or extracts audio.
     * - AUDIO_ONLY: extracts/converts via real FFmpeg (`-x --audio-format`) ONLY when format conversion is needed.
     */
    fun buildAdvancedYtDlpDownloadArgs(
        plan: com.example.model.ResolvedDownloadPlan,
        outputTemplate: String
    ): List<String> {
        require(InputValidator.isValidDownloadUrl(plan.url)) { "Invalid download URL" }
        require(plan.ytDlpFormatSelector.isNotBlank()) { "Format selector must not be blank" }

        val args = mutableListOf(
            "yt-dlp",
            "--newline",
            "--no-playlist",
            "--continue",
            "--no-mtime",
            "-o", outputTemplate,
            "-f", plan.ytDlpFormatSelector
        )

        when (plan.mode) {
            com.example.model.DownloadMode.VIDEO_AUDIO -> {
                val mergeFmt = plan.mergeOutputFormat?.trim()?.lowercase()
                if (!mergeFmt.isNullOrBlank() && InputValidator.isAllowedFormat(mergeFmt)) {
                    args += listOf("--merge-output-format", mergeFmt)
                }
            }
            com.example.model.DownloadMode.VIDEO_ONLY -> {
                // Intentionally no audio merge or extraction flags; preserves native video container & quality.
            }
            com.example.model.DownloadMode.AUDIO_ONLY -> {
                val targetAudio = plan.extractAudioFormat
                if (targetAudio != null) {
                    args += listOf("-x", "--audio-format", targetAudio.extension, "--audio-quality", "0")
                }
            }
        }

        args += "--"
        args += plan.url
        return args
    }

    fun buildConcatManifest(mediaPaths: List<String>): String = buildString {
        appendLine("ffconcat version 1.0")
        mediaPaths.forEach { path ->
            val escaped = path.replace("'", "'\\''")
            appendLine("file '$escaped'")
        }
    }

    fun parseProgressLine(line: String): ParsedFfmpegProgress? {
        if (!line.contains("frame=") && !line.contains("time=")) return null
        val frame = Regex("frame=\\s*(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val fps = Regex("fps=\\s*([\\d.]+)").find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        val bitrate = Regex("bitrate=\\s*([\\d.]+)kbits/s").find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        val speed = Regex("speed=\\s*([\\d.]+x)").find(line)?.groupValues?.get(1) ?: "0.0x"
        val dropped = Regex("drop=\\s*(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val timeMatch = Regex("time=(\\d+):(\\d+):(\\d+)").find(line)
        val seconds = if (timeMatch != null) {
            val h = timeMatch.groupValues[1].toLongOrNull() ?: 0L
            val m = timeMatch.groupValues[2].toLongOrNull() ?: 0L
            val s = timeMatch.groupValues[3].toLongOrNull() ?: 0L
            h * 3600 + m * 60 + s
        } else 0L
        return ParsedFfmpegProgress(
            frame = frame,
            fps = fps,
            bitrateKbps = bitrate,
            speed = speed,
            droppedFrames = dropped,
            outTimeSeconds = seconds
        )
    }

    private fun parseResolution(resolution: String): Pair<Int, Int> {
        val parts = resolution.lowercase().split("x")
        val w = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(320, 3840) ?: 1280
        val h = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(240, 2160) ?: 720
        return w to h
    }

    private fun dbToLinear(db: Float): Float = 10.0.pow(db.coerceIn(-24f, 18f) / 20.0).toFloat()

    private fun combineRtmpTarget(serverUrl: String, streamKey: String): String {
        val base = serverUrl.trim().trimEnd('/')
        val key = streamKey.trim().trimStart('/')
        return when {
            key.isEmpty() -> base
            base.endsWith("/$key") -> base
            else -> "$base/$key"
        }
    }
}
