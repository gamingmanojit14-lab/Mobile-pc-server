package com.example.ecosystem

import com.example.model.OperatingMode

enum class InputSourceType(val label: String, val isCamera: Boolean, val isAudio: Boolean) {
    INTERNAL_CAMERA("Internal Camera", true, false),
    USB_CAMERA("USB External Camera (UVC)", true, false),
    WIRELESS_CAMERA("Wireless Mobile Camera", true, true),
    GAME_SCREEN_CAPTURE("Game / Screen Capture", true, false),
    MEDIA_VIDEO_AUDIO("Main Video Audio", false, true),
    GAME_SYSTEM_AUDIO("Game / System Audio", false, true),
    BUILT_IN_MIC("Built-in Microphone", false, true),
    USB_MIC("USB Microphone", false, true),
    BLUETOOTH_MIC("Bluetooth Microphone", false, true),
    EXTERNAL_AUDIO("External Audio Input", false, true)
}

enum class InputConnectionStatus(val label: String) {
    AVAILABLE("Available"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    ACTIVE_IN_PROGRAM("Program (Live)"),
    PREVIEWING("Preview"),
    PENDING_APPROVAL("Pending Approval"),
    REJECTED("Rejected"),
    DISCONNECTED("Disconnected"),
    UNSUPPORTED("Unsupported"),
    PERMISSION_REQUIRED("Permission Required"),
    ERROR("Error")
}

data class VideoCapability(
    val supportedResolutions: List<String> = emptyList(),
    val maxFps: Int = 30,
    val supportsPreview: Boolean = true,
    val supportsLiveComposition: Boolean = true,
    val hardwareCodecAvailable: Boolean = true
)

data class AudioCapability(
    val sampleRates: List<Int> = listOf(48000),
    val channelCount: Int = 1,
    val formatLabel: String = "PCM 16-bit",
    val supportsNoiseSuppression: Boolean = false
)

data class InputSource(
    val sourceId: String,
    val name: String,
    val type: InputSourceType,
    val ownerMode: OperatingMode,
    val connectionStatus: InputConnectionStatus = InputConnectionStatus.AVAILABLE,
    val videoCapability: VideoCapability? = null,
    val audioCapability: AudioCapability? = null,
    val resolution: String = "—",
    val fps: Int = 0,
    val audioFormat: String = "—",
    val audioChannels: Int = 0,
    val processingStatus: String = "Idle",
    val errorStatus: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

enum class CameraRole(val label: String) {
    PROGRAM("PROGRAM"),
    PREVIEW("PREVIEW"),
    STANDBY("STANDBY")
}

data class CameraChannelState(
    val channelId: String,
    val sourceId: String,
    val label: String,
    val sourceType: InputSourceType,
    val role: CameraRole = CameraRole.STANDBY,
    val status: InputConnectionStatus = InputConnectionStatus.AVAILABLE,
    val lensFacing: String = "Back",
    val resolution: String = "1280x720",
    val fps: Int = 30,
    val isReceivingFrames: Boolean = false,
    val isMirror: Boolean = false,
    val lastFrameAtMs: Long = 0L,
    val usbVendorProduct: String? = null,
    val lastError: String? = null
)

enum class ProAudioChannelType(
    val label: String,
    val isMicrophone: Boolean
) {
    MAIN_VIDEO_AUDIO("Main Video Audio", false),
    GAME_SYSTEM_AUDIO("Game / System Audio", false),
    WIRELESS_CAMERA_AUDIO("Wireless Camera Audio", false),
    BUILT_IN_MIC("Built-in Mic", true),
    USB_MIC("USB Mic", true),
    BLUETOOTH_MIC("Bluetooth Mic", true),
    EXTERNAL_AUDIO_INPUT("External Audio Input", true),
    USB_CAMERA_AUDIO("USB Camera Audio", true)
}

data class ProAudioChannelState(
    val channelId: String,
    val type: ProAudioChannelType,
    val label: String,
    val enabled: Boolean = false,
    val muted: Boolean = false,
    val volume: Float = 1.0f,
    val gainDb: Float = 0f,
    val routeToBroadcast: Boolean = true,
    val routeToMonitor: Boolean = false,
    val routeToRecording: Boolean = true,
    val levelDb: Float = -60f,
    val peakDb: Float = -60f,
    val clipping: Boolean = false,
    val noiseSuppressionApplied: Boolean = false,
    val available: Boolean = true,
    val statusNote: String = "Ready"
)

enum class NoiseSuppressionLevel(val label: String, val gateDb: Float, val hpfHz: Float, val compressionRatio: Float) {
    LOW("Low (-50 dB Gate)", -50f, 80f, 2.0f),
    MODERATE("Moderate (-42 dB Gate)", -42f, 95f, 3.0f),
    HIGH("High (-36 dB Gate)", -36f, 110f, 4.0f),
    STUDIO_MAX("Studio Broadcast (-32 dB)", -32f, 120f, 4.5f)
}

data class MicDspConfig(
    val noiseSuppressionEnabled: Boolean = true,
    val level: NoiseSuppressionLevel = NoiseSuppressionLevel.MODERATE,
    val hardwareNsAvailable: Boolean = false,
    val hardwareNsActive: Boolean = false,
    val hardwareAecActive: Boolean = false,
    val hardwareAgcActive: Boolean = false,
    val noiseGateEnabled: Boolean = true,
    val noiseGateThresholdDb: Float = -42f,
    val compressorEnabled: Boolean = true,
    val compressorRatio: Float = 3.0f,
    val limiterEnabled: Boolean = true,
    val limiterCeilingDb: Float = -1.0f,
    val voiceClarityHighPassEnabled: Boolean = true,
    val highPassCutoffHz: Float = 95f,
    val audioDuckingEnabled: Boolean = false,
    val duckingReductionDb: Float = -10f
)

enum class HeadphoneOutputType(val label: String) {
    NONE("No Headphones Connected"),
    WIRED_AUX("3.5mm Wired Headphones"),
    USB_C_AUDIO("USB-C Wired Headphones"),
    BLUETOOTH_AUDIO("Bluetooth Headphones")
}

data class HeadphoneMonitorStatus(
    val connected: Boolean = false,
    val outputType: HeadphoneOutputType = HeadphoneOutputType.NONE,
    val deviceName: String = "None",
    val monitoringEnabled: Boolean = false,
    val monitoringActuallyActive: Boolean = false,
    val blockedReason: String? = "Connect 3.5mm AUX, USB-C, or Bluetooth headphones to enable monitoring.",
    val monitorVolume: Float = 0.8f,
    val broadcastAudioUnaffected: Boolean = true
)

enum class FacecamPosition(val label: String) {
    TOP_LEFT("Top Left"),
    TOP_RIGHT("Top Right"),
    BOTTOM_LEFT("Bottom Left"),
    BOTTOM_RIGHT("Bottom Right")
}

data class GamingCaptureConfig(
    val enabled: Boolean = false,
    val active: Boolean = false,
    val consentGranted: Boolean = false,
    val statusText: String = "Idle",
    val systemAudioSupported: Boolean = false,
    val systemAudioEnabled: Boolean = true,
    val systemAudioBlockedReason: String? = null,
    val gameAudioVolume: Float = 1.0f,
    val micVolume: Float = 0.9f,
    val facecamEnabled: Boolean = false,
    val facecamCameraChannelId: String? = null,
    val facecamPosition: FacecamPosition = FacecamPosition.BOTTOM_RIGHT,
    val facecamSizePercent: Int = 24,
    val facecamBorderColorHex: String = "#00D4FF",
    val facecamBorderWidthDp: Int = 3,
    val captureResolution: String = "1280x720",
    val captureFps: Int = 30
)

enum class SceneLayoutType(val label: String) {
    SINGLE_FULL("Single Full Camera"),
    PIP("Picture-in-Picture (PiP)"),
    SIDE_BY_SIDE("Dual Side-by-Side"),
    GAME_WITH_FACECAM("Game + Facecam Overlay")
}

enum class SceneTransitionMode(val label: String) {
    CUT("Instant Cut"),
    FADE("Smooth Fade"),
    DISSOLVE("Cross Dissolve")
}

data class ScenePreset(
    val sceneId: String,
    val name: String,
    val layoutType: SceneLayoutType = SceneLayoutType.SINGLE_FULL,
    val primarySourceId: String? = null,
    val secondarySourceId: String? = null,
    val transitionMode: SceneTransitionMode = SceneTransitionMode.CUT,
    val transitionDurationMs: Int = 450
)

enum class WirelessApprovalState {
    PENDING_APPROVAL,
    APPROVED,
    REJECTED,
    DISCONNECTED
}

data class WirelessCameraJoinRequest(
    val requestId: String,
    val deviceName: String,
    val cameraFacing: String,
    val requestedResolution: String,
    val micEnabled: Boolean,
    val remoteAddress: String,
    val state: WirelessApprovalState = WirelessApprovalState.PENDING_APPROVAL,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class WirelessCameraSession(
    val clientId: String,
    val channelId: String,
    val deviceName: String,
    val cameraFacing: String,
    val resolution: String,
    val micEnabled: Boolean,
    val remoteAddress: String,
    val framesReceived: Long = 0L,
    val audioFramesReceived: Long = 0L,
    val connectedAtMs: Long = System.currentTimeMillis(),
    val lastFrameAtMs: Long = 0L,
    val active: Boolean = true
)

data class WirelessCameraServerStatus(
    val running: Boolean = false,
    val tlsEnabled: Boolean = true,
    val hostMode: OperatingMode = OperatingMode.BUILT_IN_ANDROID,
    val bindIp: String = "",
    val port: Int = 8792,
    val pin: String = "",
    val joinUrl: String = "",
    val qrUri: String = "",
    val connectedCount: Int = 0,
    val pendingCount: Int = 0,
    val lastError: String? = null
)

data class UsbAttachedDeviceInfo(
    val deviceId: Int,
    val deviceName: String,
    val productName: String,
    val vendorId: Int,
    val productId: Int,
    val hasVideoClass: Boolean,
    val hasAudioClass: Boolean,
    val permissionGranted: Boolean,
    val halCameraId: String? = null,
    val audioInputDeviceId: Int? = null,
    val compatible: Boolean = false,
    val compatibilityMessage: String = ""
)

data class DeviceCapabilityProfile(
    val operatingMode: OperatingMode = OperatingMode.BUILT_IN_ANDROID,
    val maxConcurrentCameras: Int = 1,
    val maxConcurrentAudioChannels: Int = 4,
    val cpuCores: Int = 4,
    val ramTotalMb: Long = 4096L,
    val hardwareEncoders: List<String> = emptyList(),
    val supportsAudioPlaybackCapture: Boolean = false,
    val supportsUvcUsbHost: Boolean = false,
    val supportsConcurrentCamera2: Boolean = false,
    val recommendedVideoResolution: String = "1280x720",
    val notes: String = ""
)

data class LiveComposerMetrics(
    val isLiveBroadcasting: Boolean = false,
    val isRecordingLocally: Boolean = false,
    val activeMode: OperatingMode = OperatingMode.BUILT_IN_ANDROID,
    val activeProgramLabel: String = "No active camera",
    val activePreviewLabel: String = "None",
    val activeSceneName: String = "Main Camera",
    val encodedVideoFrames: Long = 0L,
    val encodedAudioFrames: Long = 0L,
    val activeEncoderName: String = "Idle",
    val recordingFilePath: String? = null,
    val reconnectAttempts: Int = 0,
    val lastError: String? = null
)
