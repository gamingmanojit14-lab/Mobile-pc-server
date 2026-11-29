package com.example.model

enum class OperatingMode(val label: String, val shortLabel: String) {
    MOBILE_ONLY("Android + Termux", "TERMUX"),
    BUILT_IN_ANDROID("Android Built-in Engine", "BUILT-IN"),
    MOBILE_PLUS_PC("Android + PC Server", "PC ENGINE")
}

enum class LoopMode(val label: String, val description: String) {
    INFINITE("Infinite Loop", "Continuously loops media on one persistent RTMP connection"),
    SINGLE_VIDEO("Single Video Loop", "Loops a single selected video continuously"),
    PLAYLIST_LOOP("Playlist Loop", "Cycles Video 1 -> Video 2 -> ... -> Video 1 indefinitely"),
    SEQUENTIAL("Sequential Playback", "Plays all enabled playlist items once in order"),
    CUSTOM_PLAYLIST("Custom Playlist Loop", "Loops enabled items in user-defined playback order"),
    LIMITED_COUNT("Limited Loop Count", "Repeats the media or playlist an exact number of times"),
    SCHEDULED_PLAYLIST("Scheduled Playlist Loop", "Runs playlist loop within a scheduled time window")
}

enum class TransitionType(val label: String) {
    DIRECT_CUT("Direct Cut"),
    FADE("Fade"),
    CROSSFADE("Crossfade")
}

enum class EncoderPreference(val label: String) {
    AUTOMATIC("Automatic"),
    HARDWARE("Hardware Encoding"),
    SOFTWARE("Software Encoding (CPU)")
}

enum class TransferMethod(val label: String, val description: String) {
    UPLOAD_TO_PC("Upload to PC (Recommended)", "Copies video to PC media folder for rock-solid continuous streaming"),
    DIRECT_LAN("Direct LAN Media Access", "PC streams directly from phone over authenticated HTTP byte-range endpoint"),
    HYBRID("Hybrid Mode", "Automatically uploads long/large files and streams quick clips over LAN")
}

enum class StreamPlatform(val label: String, val defaultServerUrl: String) {
    FACEBOOK_LIVE("Facebook Live", "rtmps://live-api-s.facebook.com:443/rtmp/"),
    CUSTOM_RTMP("Custom RTMP", "rtmp://"),
    CUSTOM_RTMPS("Custom RTMPS", "rtmps://")
}

enum class AudioRoutingMode(val label: String) {
    VIDEO_ONLY("Video Audio Only"),
    MIC_ONLY("Microphone Only"),
    BOTH("Video + Microphone"),
    MUTED("Both Muted")
}

enum class MicSource(val label: String) {
    ANDROID_PHONE("Android Phone Mic"),
    PC_MICROPHONE("PC Microphone"),
    EXTERNAL_MIC("External USB / Headset Mic")
}

enum class WatermarkPosition(val label: String, val ffmpegOverlayExpr: String, val ffmpegTextX: String, val ffmpegTextY: String) {
    TOP_LEFT("Top Left", "24:24", "24", "24"),
    TOP_RIGHT("Top Right", "W-w-24:24", "w-tw-24", "24"),
    BOTTOM_LEFT("Bottom Left", "24:H-h-24", "24", "h-th-24"),
    BOTTOM_RIGHT("Bottom Right", "W-w-24:H-h-24", "w-tw-24", "h-th-24"),
    CENTER("Center", "(W-w)/2:(H-h)/2", "(w-tw)/2", "(h-th)/2")
}

enum class TaskType(val label: String) {
    STREAM("Live Stream"),
    RECORDING("Recording"),
    DOWNLOAD("yt-dlp Download"),
    CONVERSION("Batch Convert"),
    TRANSFER("LAN Transfer"),
    SCHEDULED("Scheduled Job")
}

enum class TaskStatus(val label: String, val isTerminal: Boolean) {
    QUEUED("Queued", false),
    STARTING("Starting", false),
    RUNNING("Running", false),
    PAUSED("Paused", false),
    RECOVERING("Recovering", false),
    COMPLETED("Completed", true),
    FAILED("Failed", true),
    CANCELLED("Cancelled", true)
}

enum class EngineConnectionState(val label: String) {
    DISCONNECTED("Disconnected"),
    CHECKING("Checking Engine"),
    READY("Engine Ready"),
    CONNECTED("Connected"),
    AUTH_REQUIRED("Pairing Required"),
    ERROR("Engine Error")
}

data class AudioMixerState(
    val routingMode: AudioRoutingMode = AudioRoutingMode.VIDEO_ONLY,
    val videoAudioEnabled: Boolean = true,
    val videoMuted: Boolean = false,
    val videoVolume: Float = 1.0f,
    val videoGainDb: Float = 0f,
    val videoMonitorEnabled: Boolean = false,
    val micEnabled: Boolean = false,
    val micMuted: Boolean = false,
    val micVolume: Float = 0.85f,
    val micGainDb: Float = 0f,
    val micSource: MicSource = MicSource.ANDROID_PHONE,
    val transmitPhoneMicToPc: Boolean = false,
    val micTransportConnected: Boolean = false,
    val micPermissionGranted: Boolean = false,
    val videoLevelDb: Float = -60f,
    val micLevelDb: Float = -60f,
    val micClipping: Boolean = false,
    val videoClipping: Boolean = false
)

data class WatermarkConfig(
    val enabled: Boolean = false,
    val logoPathOrUri: String = "",
    val text: String = "",
    val position: WatermarkPosition = WatermarkPosition.TOP_RIGHT,
    val sizePercent: Int = 12,
    val opacity: Float = 0.8f,
    val durationSeconds: Int = 0 // 0 = entire stream
)

data class StreamRequest(
    val taskId: String,
    val profileId: Long,
    val platformName: String,
    val serverUrl: String,
    val streamKey: String,
    val mediaPaths: List<String>,
    val resolution: String,
    val fps: Int,
    val videoBitrateKbps: Int,
    val audioBitrateKbps: Int,
    val encoderPreference: EncoderPreference,
    val loopMode: LoopMode,
    val loopCount: Int,
    val transitionType: TransitionType,
    val transitionDurationSec: Float,
    val audioMixer: AudioMixerState,
    val watermark: WatermarkConfig,
    val recordSimultaneously: Boolean,
    val recordingFormat: String,
    val recordingOutputPath: String?
)

data class StreamTelemetry(
    val isLive: Boolean = false,
    val isPaused: Boolean = false,
    val isRecording: Boolean = false,
    val activeTaskId: String? = null,
    val engineDevice: OperatingMode = OperatingMode.MOBILE_ONLY,
    val connectionStatus: String = "Idle",
    val currentMediaName: String = "No media loaded",
    val currentLoopIteration: Int = 0,
    val totalLoops: Int = 0, // 0 = infinite
    val durationSeconds: Long = 0L,
    val outputResolution: String = "—",
    val outputFps: Float = 0f,
    val currentBitrateKbps: Float = 0f,
    val networkThroughputKbps: Float = 0f,
    val droppedFrames: Long = 0L,
    val encodingSpeed: String = "0.0x",
    val activeEncoder: String = "None",
    val recordingDurationSeconds: Long = 0L,
    val recordingFileSizeBytes: Long = 0L,
    val lastError: String? = null
)

data class SystemHealthMetrics(
    val deviceType: OperatingMode = OperatingMode.MOBILE_ONLY,
    val cpuUsagePercent: Float? = null,
    val gpuUsagePercent: Float? = null,
    val ramUsedMb: Long = 0L,
    val ramTotalMb: Long = 0L,
    val vramUsedMb: Long? = null,
    val vramTotalMb: Long? = null,
    val storageFreeGb: Float = 0f,
    val storageTotalGb: Float = 0f,
    val temperatureCelsius: Float? = null,
    val gpuTemperatureCelsius: Float? = null,
    val batteryPercent: Int? = null,
    val networkThroughputKbps: Float? = null,
    val gpuName: String? = null,
    val availableEncoders: List<String> = emptyList(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

enum class DiagnosticCheckState(val label: String) {
    VERIFIED("Verified"),
    FAILED("Failed"),
    ACTION_REQUIRED("Action Required"),
    IN_PROGRESS("Verifying")
}

enum class TermuxErrorCode(val title: String) {
    NONE("Verified"),
    TERMUX_NOT_INSTALLED("Termux Not Installed"),
    TERMUX_INCOMPATIBLE("Unsupported Termux Version"),
    PERMISSION_NOT_DECLARED_IN_APK("Developer Configuration Error"),
    RUN_COMMAND_PERMISSION_MISSING("RUN_COMMAND Permission Missing"),
    USER_CONSENT_REQUIRED("External Execution Consent Required"),
    EXTERNAL_APPS_DISABLED("External Apps Disabled in Termux"),
    TERMUX_SERVICE_UNAVAILABLE("Termux Service Unavailable"),
    COMMAND_TIMEOUT("Termux Command Timeout"),
    FFMPEG_MISSING("FFmpeg Missing"),
    PYTHON_MISSING("Python Missing"),
    YT_DLP_MISSING("yt-dlp Missing"),
    STORAGE_PROBLEM("LoopCast Storage / Directory Error"),
    COMMAND_EXECUTION_FAILED("Command Execution Failure")
}

data class TermuxDiagnosticItem(
    val id: String,
    val title: String,
    val state: DiagnosticCheckState,
    val detail: String,
    val recoveryAction: String? = null,
    val errorCode: TermuxErrorCode = TermuxErrorCode.NONE
)

data class TermuxEnvironmentStatus(
    val termuxInstalled: Boolean = false,
    val termuxVersionName: String? = null,
    val termuxCompatible: Boolean = false,
    val permissionDeclaredInApk: Boolean = true,
    val permissionDefinedByTermux: Boolean = false,
    val runCommandPermissionGranted: Boolean = false,
    val permissionState: com.example.engine.TermuxPermissionState =
        com.example.engine.TermuxPermissionState.TERMUX_NOT_INSTALLED,
    val userConsentGranted: Boolean = false,
    val externalAppsEnabled: Boolean = false,
    val externalAppsDetail: String = "Not verified yet",
    val ffmpegAvailable: Boolean = false,
    val ffmpegVersion: String? = null,
    val ytdlpAvailable: Boolean = false,
    val ytdlpVersion: String? = null,
    val pythonAvailable: Boolean = false,
    val pythonVersion: String? = null,
    val directoriesVerified: Boolean = false,
    val verifiedDirectories: Map<String, Boolean> = emptyMap(),
    val storageReadWriteVerified: Boolean = false,
    val sharedStorageLinked: Boolean = false,
    val communicationVerified: Boolean = false,
    val commandExecutionVerified: Boolean = false,
    val lastExecutionSummary: String = "No command executed yet",
    val detectedEncoders: List<String> = emptyList(),
    val checks: List<TermuxDiagnosticItem> = emptyList(),
    val primaryErrorCode: TermuxErrorCode? = null,
    val primaryRecoveryInstruction: String? = null,
    val isVerifying: Boolean = false,
    val lastCheckedAt: Long = 0L,
    val diagnosticMessage: String = "Not yet verified. Tap Verify Now to run real Termux checks."
) {
    val passedCheckCount: Int
        get() = checks.count { it.state == DiagnosticCheckState.VERIFIED }

    val totalCheckCount: Int
        get() = if (checks.isNotEmpty()) checks.size else 10

    val isReadyForStreaming: Boolean
        get() = termuxInstalled &&
            termuxCompatible &&
            permissionDeclaredInApk &&
            runCommandPermissionGranted &&
            userConsentGranted &&
            externalAppsEnabled &&
            communicationVerified &&
            ffmpegAvailable &&
            directoriesVerified &&
            storageReadWriteVerified

    val isFullyReady: Boolean
        get() = isReadyForStreaming && pythonAvailable && ytdlpAvailable && commandExecutionVerified
}

data class DiscoveredPcServer(
    val hostname: String,
    val ipAddress: String,
    val port: Int,
    val useTls: Boolean = false,
    val discoveredVia: String = "LAN"
)

data class PcServerStatus(
    val connected: Boolean = false,
    val authenticated: Boolean = false,
    val hostname: String = "",
    val ipAddress: String = "",
    val port: Int = 8765,
    val useTls: Boolean = false,
    val serverState: String = "Disconnected",
    val ffmpegVersion: String = "Unknown",
    val ytdlpVersion: String = "Unknown",
    val cpuInfo: String = "Unknown",
    val gpuInfo: String = "Unknown",
    val availableEncoders: List<String> = emptyList(),
    val activeJobCount: Int = 0,
    val mediaDirectory: String = "",
    val lastError: String? = null
)

data class SubtitleTrackInfo(
    val languageCode: String,
    val name: String,
    val extensions: List<String> = emptyList(),
    val isAutomatic: Boolean = false
)

data class MediaFormatOption(
    val formatId: String,
    val ext: String,
    val resolution: String,
    val fps: Int?,
    val vcodec: String,
    val acodec: String,
    val filesizeBytes: Long?,
    val isAudioOnly: Boolean,
    val width: Int? = null,
    val height: Int? = null,
    val bitrateKbps: Int? = null,
    val language: String? = null,
    val formatNote: String? = null,
    val audioChannels: Int? = null,
    val isVideoOnly: Boolean = vcodec != "none" && acodec == "none"
) {
    val displayResolutionLabel: String
        get() = when {
            isAudioOnly -> {
                val lang = language?.takeIf { it.isNotBlank() }?.uppercase()
                val note = formatNote?.takeIf { it.isNotBlank() && !it.equals("Default", ignoreCase = true) }
                val rate = bitrateKbps?.takeIf { it > 0 }?.let { "${it}kbps" }
                listOfNotNull("Audio", lang, note, rate).joinToString(" • ")
            }
            height != null && height > 0 -> {
                val fpsSuffix = if (fps != null && fps > 30) "${fps}fps" else ""
                "${height}p${if (fpsSuffix.isNotEmpty()) " $fpsSuffix" else ""}"
            }
            resolution.isNotBlank() && !resolution.equals("unknown", ignoreCase = true) -> resolution
            else -> "Video"
        }
}

data class MediaProbeInfo(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    val extractor: String,
    val formats: List<MediaFormatOption>,
    val videoId: String = "",
    val description: String = "",
    val channelName: String = uploader,
    val subtitles: List<SubtitleTrackInfo> = emptyList(),
    val automaticCaptions: List<SubtitleTrackInfo> = emptyList()
) {
    val videoFormats: List<MediaFormatOption>
        get() = formats.filter { !it.isAudioOnly }

    val audioFormats: List<MediaFormatOption>
        get() = formats.filter { it.isAudioOnly }

    val availableResolutions: List<String>
        get() = videoFormats
            .mapNotNull { fmt ->
                when {
                    fmt.height != null && fmt.height > 0 -> "${fmt.height}p"
                    fmt.resolution.isNotBlank() && !fmt.resolution.equals("unknown", ignoreCase = true) -> fmt.resolution
                    else -> null
                }
            }
            .distinct()
}

data class TransferJobState(
    val transferId: String,
    val mediaUuid: String,
    val fileName: String,
    val method: TransferMethod,
    val totalBytes: Long,
    val transferredBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val status: TaskStatus,
    val sha256: String? = null,
    val destinationFolder: String = "uploads",
    val error: String? = null
) {
    val progress: Float
        get() = if (totalBytes > 0L) (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class RecoveryPolicy(
    val enabled: Boolean = true,
    val maxRetries: Int = 3,
    val initialBackoffSec: Int = 5,
    val maxBackoffSec: Int = 60
)

data class StudioEngineLog(
    val timestampMs: Long = System.currentTimeMillis(),
    val source: String,
    val level: String,
    val message: String
)

enum class DownloadMode(val label: String, val shortLabel: String, val description: String) {
    VIDEO_AUDIO(
        label = "Download Video + Audio",
        shortLabel = "Video + Audio",
        description = "Best compatible audio paired with selected video (prefers MP4; merges via FFmpeg only when needed)"
    ),
    VIDEO_ONLY(
        label = "Download Video Without Audio",
        shortLabel = "Video Only",
        description = "Downloads selected video stream only with original quality and container — no audio track"
    ),
    AUDIO_ONLY(
        label = "Download Audio Only",
        shortLabel = "Audio Only",
        description = "Extracts audio track in M4A, MP3, or OPUS using FFmpeg conversion only when required"
    )
}

enum class AudioOutputFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
    val description: String
) {
    M4A("M4A", "m4a", "audio/mp4", "Native AAC/M4A (fast, no re-encode when source is M4A)"),
    MP3("MP3", "mp3", "audio/mpeg", "Universal MP3 (FFmpeg conversion via libmp3lame)"),
    OPUS("OPUS", "opus", "audio/opus", "High-efficiency OPUS (native WebM/Opus or FFmpeg)")
}

data class ResolutionOption(
    val height: Int,
    val width: Int?,
    val label: String,
    val badge: String?,
    val fps: Int?,
    val primaryFormatId: String,
    val candidateFormatIds: List<String>,
    val containerExt: String,
    val vcodec: String,
    val acodec: String,
    val isProgressive: Boolean,
    val requiresSeparateAudioMerge: Boolean,
    val pairedAudioFormatId: String?,
    val estimatedSizeBytes: Long?,
    val isExactSize: Boolean
)

data class AudioQualityOption(
    val formatId: String,
    val label: String,
    val bitrateKbps: Int,
    val ext: String,
    val acodec: String,
    val language: String?,
    val channels: Int?,
    val estimatedSizeBytes: Long?,
    val isExactSize: Boolean
)

data class ResolvedDownloadPlan(
    val url: String,
    val videoId: String,
    val title: String,
    val channelName: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    val mode: DownloadMode,
    val resolutionLabel: String,
    val ytDlpFormatSelector: String,
    val targetExtension: String,
    val mergeOutputFormat: String?,
    val extractAudioFormat: AudioOutputFormat?,
    val requiresFfmpeg: Boolean,
    val expectedSizeBytes: Long?
)

data class ActiveDownloadProgress(
    val taskId: String,
    val title: String,
    val url: String,
    val mode: DownloadMode,
    val resolutionLabel: String,
    val stage: String = "Preparing",
    val progressPercent: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val isCancellable: Boolean = true
)

data class LibraryStorageStats(
    val libraryDirectoryPath: String,
    val completedFileCount: Int = 0,
    val libraryUsedBytes: Long = 0L,
    val tempStagingBytes: Long = 0L,
    val deviceAvailableBytes: Long = 0L,
    val deviceTotalBytes: Long = 0L
)

sealed class MediaExportResult {
    data class Success(val destinationLabel: String, val bytesCopied: Long) : MediaExportResult()
    data class Failure(val reason: String) : MediaExportResult()
}

enum class PairApprovalState(val label: String) {
    APPROVED("Approved"),
    PENDING_APPROVAL("Pending PC Approval"),
    REJECTED("Rejected on PC"),
    EXPIRED("Expired")
}

data class BuiltInEngineStatus(
    val initialized: Boolean = false,
    val storageVerified: Boolean = false,
    val extractorReady: Boolean = false,
    val mediaCodecReady: Boolean = false,
    val muxerReady: Boolean = false,
    val ffmpegPipelineVersion: String = "Media3 1.6.1 + MediaCodec",
    val extractorVersion: String = "LoopCast Internal Extractor 1.0",
    val cpuAbi: String = "",
    val availableEncoders: List<String> = emptyList(),
    val runtimeDirPath: String = "",
    val checks: List<TermuxDiagnosticItem> = emptyList(),
    val lastUpdatedAt: Long = 0L,
    val diagnosticMessage: String = "Built-in Android Engine initializing...",
    val isVerifying: Boolean = false
) {
    val passedCheckCount: Int
        get() = checks.count { it.state == DiagnosticCheckState.VERIFIED }

    val totalCheckCount: Int
        get() = if (checks.isNotEmpty()) checks.size else 5

    val isReady: Boolean
        get() = initialized && storageVerified && extractorReady && mediaCodecReady && muxerReady
}

data class ModeSwitchGuardState(
    val targetMode: OperatingMode,
    val activeTasksSummary: List<String>
)

data class PcInstallerServerStatus(
    val running: Boolean = false,
    val bindIp: String = "",
    val port: Int = 8788,
    val baseUrl: String = "",
    val downloadZipUrl: String = "",
    val linuxInstallUrl: String = "",
    val windowsInstallUrl: String = "",
    val sessionPin: String = "",
    val activeDownloadsServed: Int = 0,
    val lastError: String? = null
)

data class RemoteDownloadEvent(
    val taskId: String,
    val status: String,
    val stage: String,
    val progressPercent: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val relativePath: String? = null,
    val error: String? = null
)


