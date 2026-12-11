package com.example.ecosystem

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.example.engine.EngineResult
import com.example.engine.PcApiClient
import com.example.engine.RemotePcEngine
import com.example.model.AudioMixerState
import com.example.model.MicSource
import com.example.model.OperatingMode
import com.example.model.PcServerStatus
import com.example.model.SystemHealthMetrics
import com.example.model.WatermarkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Central LoopCast Ecosystem Coordinator uniting all input/output managers across all 3 modes:
 * - BUILT_IN_ANDROID (Only Mobile Mode): full local processing hub on Android.
 * - MOBILE_ONLY (Termux Mode): preserves Termux RUN_COMMAND integration + compatible local capture.
 * - MOBILE_PLUS_PC (Only PC Mode): PC Server is the SOLE media processing hub; Android acts strictly
 *   as Remote Control & Monitor Dashboard (local Android cameras/RTMP/wireless servers stay stopped).
 */
class StudioEcosystemManager(
    private val context: Context,
    private val pcApiClient: PcApiClient,
    private val onStatusBanner: (message: String, isError: Boolean) -> Unit
) {
    val eventBus = EcosystemEventBus()
    val inputRegistry = UnifiedInputRegistry(eventBus)
    val capabilityDetector = CapabilityDetector(context)
    val audioDspProcessor = AudioDspProcessor()
    val headphoneMonitor = HeadphoneMonitorEngine(context, eventBus)

    private var currentMode: OperatingMode = OperatingMode.MOBILE_ONLY
    private var activeWatermarkProvider: () -> WatermarkConfig = { WatermarkConfig() }
    private var activeRemotePcEngine: RemotePcEngine? = null

    val cameraManager: AndroidCameraManager = AndroidCameraManager(
        context = context,
        inputRegistry = inputRegistry,
        eventBus = eventBus,
        onProgramFrame = null
    )

    val usbManager = UsbDeviceManager(
        context = context,
        inputRegistry = inputRegistry,
        eventBus = eventBus,
        onChannelDiscovered = { ch -> cameraManager.upsertExternalChannel(ch) },
        onChannelRemoved = { chId -> cameraManager.removeChannel(chId) }
    )

    val proAudioMixer = ProAudioMixerEngine(
        context = context,
        inputRegistry = inputRegistry,
        eventBus = eventBus,
        dspProcessor = audioDspProcessor,
        headphoneMonitor = headphoneMonitor,
        pcApiClient = pcApiClient,
        onBroadcastMixedAudio = { pcm ->
            liveComposer.submitMixedBroadcastAudio(pcm)
        }
    )

    val wirelessCameraServer = WirelessCameraServer(
        inputRegistry = inputRegistry,
        eventBus = eventBus,
        onVideoFrame = { channelId, bmp ->
            val existing = cameraManager.channels.value.any { it.channelId == channelId }
            if (!existing) {
                cameraManager.upsertExternalChannel(
                    CameraChannelState(
                        channelId = channelId,
                        sourceId = channelId,
                        label = "Wireless Camera",
                        sourceType = InputSourceType.WIRELESS_CAMERA,
                        status = InputConnectionStatus.CONNECTED,
                        lensFacing = "LAN",
                        resolution = "${bmp.width}x${bmp.height}",
                        fps = 24,
                        isReceivingFrames = true
                    )
                )
            }
            cameraManager.ingestExternalFrame(channelId, bmp)
        },
        onAudioPcm = { _, pcm ->
            if (currentMode != OperatingMode.MOBILE_PLUS_PC) {
                proAudioMixer.setChannelAvailable(
                    ProAudioChannelType.WIRELESS_CAMERA_AUDIO.name,
                    available = true,
                    enabled = true,
                    note = "Receiving Wireless Cam Audio"
                )
                proAudioMixer.mixPcmFrame(
                    mapOf(ProAudioChannelType.WIRELESS_CAMERA_AUDIO.name to pcm)
                )
            }
        }
    )

    val gamingCapture = GamingCaptureManager(
        context = context,
        inputRegistry = inputRegistry,
        eventBus = eventBus,
        onScreenFrame = { chId, bmp ->
            cameraManager.ingestExternalFrame(chId, bmp)
        },
        onGameAudioPcm = { pcm ->
            if (currentMode != OperatingMode.MOBILE_PLUS_PC) {
                proAudioMixer.mixPcmFrame(
                    mapOf(ProAudioChannelType.GAME_SYSTEM_AUDIO.name to pcm)
                )
            }
        },
        onChannelRegistered = { ch -> cameraManager.upsertExternalChannel(ch) },
        onChannelRemoved = { chId -> cameraManager.removeChannel(chId) }
    )

    val liveComposer = BuiltInLiveBroadcastComposer(
        context = context,
        eventBus = eventBus,
        cameraManager = cameraManager
    )

    private val _operatingMode = MutableStateFlow(OperatingMode.MOBILE_ONLY)
    val operatingMode: StateFlow<OperatingMode> = _operatingMode.asStateFlow()

    private val _capabilityProfile = MutableStateFlow(capabilityDetector.inspectForMode(OperatingMode.MOBILE_ONLY))
    val capabilityProfile: StateFlow<DeviceCapabilityProfile> = _capabilityProfile.asStateFlow()

    private val _scenes = MutableStateFlow(defaultScenes())
    val scenes: StateFlow<List<ScenePreset>> = _scenes.asStateFlow()

    private val _activeSceneId = MutableStateFlow("scene_main_full")
    val activeSceneId: StateFlow<String> = _activeSceneId.asStateFlow()

    private val _pcProgramPreviewBitmap = MutableStateFlow<Bitmap?>(null)
    val pcProgramPreviewBitmap: StateFlow<Bitmap?> = _pcProgramPreviewBitmap.asStateFlow()

    private val _pcWirelessStatus = MutableStateFlow(WirelessCameraServerStatus(hostMode = OperatingMode.MOBILE_PLUS_PC))
    val pcWirelessStatus: StateFlow<WirelessCameraServerStatus> = _pcWirelessStatus.asStateFlow()

    private val _pcPendingWirelessRequests = MutableStateFlow<List<WirelessCameraJoinRequest>>(emptyList())
    val pcPendingWirelessRequests: StateFlow<List<WirelessCameraJoinRequest>> = _pcPendingWirelessRequests.asStateFlow()

    val registeredSources: StateFlow<Map<String, InputSource>> = inputRegistry.sources
    val cameraChannels: StateFlow<List<CameraChannelState>> = cameraManager.channels
    val programChannelId: StateFlow<String?> = cameraManager.programChannelId
    val previewChannelId: StateFlow<String?> = cameraManager.previewChannelId
    val cameraPermissionGranted: StateFlow<Boolean> = cameraManager.cameraPermissionGranted
    val latestProgramBitmap: StateFlow<Bitmap?> = cameraManager.latestProgramBitmap
    val latestPreviewBitmap: StateFlow<Bitmap?> = cameraManager.latestPreviewBitmap
    val usbDevices: StateFlow<List<UsbAttachedDeviceInfo>> = usbManager.usbDevices
    val usbHostSupported: StateFlow<Boolean> = usbManager.usbHostSupported
    val wirelessServerStatus: StateFlow<WirelessCameraServerStatus> = wirelessCameraServer.status
    val wirelessPendingRequests: StateFlow<List<WirelessCameraJoinRequest>> = wirelessCameraServer.pendingRequests
    val wirelessActiveSessions: StateFlow<List<WirelessCameraSession>> = wirelessCameraServer.activeSessions
    val proAudioChannels: StateFlow<List<ProAudioChannelState>> = proAudioMixer.channels
    val micDspConfig: StateFlow<MicDspConfig> = proAudioMixer.micDspConfig
    val headphoneStatus: StateFlow<HeadphoneMonitorStatus> = headphoneMonitor.status
    val gamingConfig: StateFlow<GamingCaptureConfig> = gamingCapture.config
    val composerMetrics: StateFlow<LiveComposerMetrics> = liveComposer.metrics

    fun initialize(watermarkProvider: () -> WatermarkConfig, remotePcEngine: RemotePcEngine?) {
        activeWatermarkProvider = watermarkProvider
        activeRemotePcEngine = remotePcEngine
        headphoneMonitor.startWatching()
        usbManager.registerReceiver()
    }

    fun isPcRemoteControllerOnly(): Boolean = currentMode == OperatingMode.MOBILE_PLUS_PC

    fun onModeChanged(
        mode: OperatingMode,
        scope: CoroutineScope,
        pcStatus: PcServerStatus = PcServerStatus(),
        pcHealth: SystemHealthMetrics = SystemHealthMetrics(deviceType = OperatingMode.MOBILE_PLUS_PC),
        remotePcEngine: RemotePcEngine? = activeRemotePcEngine
    ) {
        currentMode = mode
        _operatingMode.value = mode
        activeRemotePcEngine = remotePcEngine

        if (mode == OperatingMode.MOBILE_PLUS_PC) {
            // Strict Only PC Mode Rule: stop Android local media servers/capture/encoders; PC is the SOLE processing hub.
            liveComposer.stop()
            wirelessCameraServer.stop()
            gamingCapture.stopCapture(mode)
            cameraManager.shutdown()
            inputRegistry.clearAllForOwner(OperatingMode.BUILT_IN_ANDROID)
            inputRegistry.clearAllForOwner(OperatingMode.MOBILE_ONLY)
            _capabilityProfile.value = capabilityDetector.inspectForMode(mode, pcStatus, pcHealth)
            eventBus.emit(
                EcosystemEvent.ModeTransitioned(
                    mode,
                    "Only PC Mode: PC Server processes all cameras, scenes, audio & encoding; Android acts strictly as Remote Control & Monitor."
                )
            )
            scope.launch(Dispatchers.IO) {
                refreshPcBroadcastHubState()
            }
        } else {
            refreshLocalCapabilitiesAndDevices(mode)
            val desc = if (mode == OperatingMode.BUILT_IN_ANDROID) {
                "Only Mobile Mode: Android runs local CameraX, USB, Wireless Hub, Audio Mixer & Live RTMP Composer."
            } else {
                "Termux Mode: Existing Termux engine preserved with compatible Android local capture."
            }
            eventBus.emit(EcosystemEvent.ModeTransitioned(mode, desc))
        }
    }

    fun refreshLocalCapabilitiesAndDevices(mode: OperatingMode = currentMode) {
        if (mode == OperatingMode.MOBILE_PLUS_PC) return
        val profile = capabilityDetector.inspectForMode(mode)
        _capabilityProfile.value = profile
        cameraManager.inspectHardwareCameras(mode, profile.maxConcurrentCameras)
        usbManager.scanAttachedDevices(mode)
        proAudioMixer.syncAvailableInputsForMode(mode)
        headphoneMonitor.refreshConnectedHeadphones()
    }

    suspend fun refreshPcBroadcastHubState(remotePc: RemotePcEngine? = activeRemotePcEngine) {
        val pc = remotePc ?: return
        val hub = pc.fetchBroadcastHubState()
        if (hub is EngineResult.Success) {
            val dto = hub.data
            _capabilityProfile.value = capabilityDetector.inspectForMode(
                OperatingMode.MOBILE_PLUS_PC,
                pc.pcStatus.value,
                pc.systemHealth.value
            ).copy(maxConcurrentCameras = dto.maxConcurrentCameras)

            inputRegistry.clearAllForOwner(OperatingMode.MOBILE_PLUS_PC)
            dto.cameras.forEach { cam ->
                inputRegistry.registerOrUpdate(
                    InputSource(
                        sourceId = cam.channelId,
                        name = cam.label,
                        type = runCatching { InputSourceType.valueOf(cam.sourceType) }.getOrDefault(InputSourceType.WIRELESS_CAMERA),
                        ownerMode = OperatingMode.MOBILE_PLUS_PC,
                        connectionStatus = runCatching { InputConnectionStatus.valueOf(cam.status) }.getOrDefault(InputConnectionStatus.AVAILABLE),
                        resolution = cam.resolution,
                        fps = cam.fps,
                        processingStatus = "PC Hub"
                    )
                )
            }
            // Mirror PC cameras into cameraChannels for unified UI monitor
            dto.cameras.forEach { cam ->
                cameraManager.upsertExternalChannel(
                    CameraChannelState(
                        channelId = cam.channelId,
                        sourceId = cam.channelId,
                        label = cam.label,
                        sourceType = runCatching { InputSourceType.valueOf(cam.sourceType) }.getOrDefault(InputSourceType.WIRELESS_CAMERA),
                        role = when (cam.channelId) {
                            dto.programChannelId -> CameraRole.PROGRAM
                            dto.previewChannelId -> CameraRole.PREVIEW
                            else -> CameraRole.STANDBY
                        },
                        status = runCatching { InputConnectionStatus.valueOf(cam.status) }.getOrDefault(InputConnectionStatus.AVAILABLE),
                        lensFacing = "PC",
                        resolution = cam.resolution,
                        fps = cam.fps,
                        isReceivingFrames = cam.isReceivingFrames,
                        lastError = cam.error
                    )
                )
            }
            _pcWirelessStatus.value = WirelessCameraServerStatus(
                running = true,
                tlsEnabled = pc.pcStatus.value.useTls,
                hostMode = OperatingMode.MOBILE_PLUS_PC,
                bindIp = pc.pcStatus.value.ipAddress,
                port = pc.pcStatus.value.port,
                pin = dto.wirelessPin,
                joinUrl = dto.wirelessJoinUrl,
                qrUri = "loopcast://pc-cam-join?url=${android.net.Uri.encode(dto.wirelessJoinUrl)}&pin=${dto.wirelessPin}",
                pendingCount = dto.pendingWirelessRequests.size,
                connectedCount = dto.cameras.count { it.sourceType == "WIRELESS_CAMERA" }
            )
            _pcPendingWirelessRequests.value = dto.pendingWirelessRequests.map { req ->
                WirelessCameraJoinRequest(
                    requestId = req.requestId,
                    deviceName = req.deviceName,
                    cameraFacing = req.cameraFacing,
                    requestedResolution = req.resolution,
                    micEnabled = req.micEnabled,
                    remoteAddress = req.remoteAddress,
                    state = WirelessApprovalState.PENDING_APPROVAL
                )
            }
        }
    }

    fun onCameraPermissionResult(granted: Boolean) {
        cameraManager.refreshPermission()
        if (currentMode != OperatingMode.MOBILE_PLUS_PC) {
            refreshLocalCapabilitiesAndDevices(currentMode)
        }
        onStatusBanner(
            if (granted) "Camera permission granted. Multi-camera channels inspected." else "Camera permission denied.",
            !granted
        )
    }

    fun bindLocalCameraPreview(lifecycleOwner: LifecycleOwner, previewView: PreviewView, channelId: String) {
        if (isPcRemoteControllerOnly()) return
        cameraManager.bindLivePreviewAndCapture(lifecycleOwner, previewView, channelId)
    }

    fun switchProgramCamera(channelId: String, scope: CoroutineScope) {
        if (isPcRemoteControllerOnly()) {
            scope.launch(Dispatchers.IO) {
                val res = activeRemotePcEngine?.switchPcProgramCamera(channelId)
                if (res is EngineResult.Success) refreshPcBroadcastHubState()
                else if (res is EngineResult.Failure) onStatusBanner(res.reason, true)
            }
            return
        }
        cameraManager.switchProgramCamera(channelId)
    }

    fun setPreviewCamera(channelId: String) {
        cameraManager.setPreviewCamera(channelId)
    }

    fun swapPreviewToProgram(scope: CoroutineScope) {
        val nextProg = previewChannelId.value ?: return
        switchProgramCamera(nextProg, scope)
    }

    fun selectScene(sceneId: String, scope: CoroutineScope) {
        val scene = _scenes.value.firstOrNull { it.sceneId == sceneId } ?: return
        _activeSceneId.value = sceneId
        if (isPcRemoteControllerOnly()) {
            scope.launch(Dispatchers.IO) {
                activeRemotePcEngine?.selectPcScene(scene.layoutType.name, scene.transitionMode.name)
            }
        } else {
            liveComposer.triggerSceneTransition(scene)
        }
        eventBus.log("SceneComposer", "INFO", "Active scene switched to '${scene.name}' (${scene.transitionMode.label})")
    }

    fun updateActiveSceneLayout(layout: SceneLayoutType, transition: SceneTransitionMode, scope: CoroutineScope) {
        val curId = _activeSceneId.value
        _scenes.update { list ->
            list.map {
                if (it.sceneId == curId) it.copy(layoutType = layout, transitionMode = transition) else it
            }
        }
        val updated = _scenes.value.firstOrNull { it.sceneId == curId } ?: return
        if (isPcRemoteControllerOnly()) {
            scope.launch(Dispatchers.IO) {
                activeRemotePcEngine?.selectPcScene(updated.layoutType.name, updated.transitionMode.name)
            }
        } else {
            liveComposer.triggerSceneTransition(updated)
        }
    }

    fun startWirelessCameraServer(scope: CoroutineScope, useTls: Boolean = false) {
        if (isPcRemoteControllerOnly()) {
            onStatusBanner("In Only PC Mode, wireless cameras pair directly with the PC Server.", false)
            return
        }
        val st = wirelessCameraServer.start(scope, currentMode, useTls = useTls)
        if (st.running) {
            onStatusBanner("Wireless Camera HTTP Server live at ${st.joinUrl} (PIN: ${st.pin})", false)
        } else {
            onStatusBanner(st.lastError ?: "Failed to start wireless camera server.", true)
        }
    }

    fun stopWirelessCameraServer() {
        wirelessCameraServer.stop()
        onStatusBanner("Wireless Camera Server stopped.", false)
    }

    fun approveWirelessJoin(requestId: String, scope: CoroutineScope) {
        if (isPcRemoteControllerOnly()) {
            scope.launch(Dispatchers.IO) {
                activeRemotePcEngine?.approvePcWirelessCamera(requestId)
                refreshPcBroadcastHubState()
            }
            return
        }
        wirelessCameraServer.approveJoinRequest(requestId)
    }

    fun rejectWirelessJoin(requestId: String, scope: CoroutineScope) {
        if (isPcRemoteControllerOnly()) {
            scope.launch(Dispatchers.IO) {
                activeRemotePcEngine?.rejectPcWirelessCamera(requestId)
                refreshPcBroadcastHubState()
            }
            return
        }
        wirelessCameraServer.rejectJoinRequest(requestId)
    }

    fun disconnectWirelessClient(clientId: String) {
        wirelessCameraServer.disconnectClient(clientId)
    }

    fun requestUsbPermission(deviceId: Int) {
        if (isPcRemoteControllerOnly()) {
            onStatusBanner("In Only PC Mode, attach USB cameras/mics directly to your PC.", false)
            return
        }
        usbManager.requestPermissionForDevice(deviceId)
    }

    fun rescanUsbDevices() {
        usbManager.scanAttachedDevices(currentMode)
    }

    fun createGamingCaptureIntent(): Intent? = gamingCapture.createScreenCaptureIntent()

    fun startGamingCapture(
        scope: CoroutineScope,
        resultCode: Int,
        data: Intent?,
        includeMicServiceType: Boolean
    ): Boolean {
        val ok = gamingCapture.startCapture(scope, resultCode, data, currentMode, includeMicServiceType)
        if (ok) {
            // Automatically switch Program or Scene to Game + Facecam if desired
            cameraManager.switchProgramCamera(GamingCaptureManager.CHANNEL_ID)
            onStatusBanner("Gaming screen capture started.", false)
        } else {
            onStatusBanner(gamingCapture.config.value.statusText, true)
        }
        return ok
    }

    fun stopGamingCapture() {
        gamingCapture.stopCapture(currentMode)
        onStatusBanner("Gaming screen capture stopped.", false)
    }

    fun updateGamingConfig(transform: (GamingCaptureConfig) -> GamingCaptureConfig) {
        gamingCapture.updateConfig(transform)
    }

    fun toggleHeadphoneMonitoring(enabled: Boolean) {
        val res = headphoneMonitor.setMonitoringEnabled(enabled)
        if (enabled && !res.monitoringActuallyActive && !res.blockedReason.isNullOrBlank()) {
            onStatusBanner(res.blockedReason, true)
        }
    }

    fun updateProChannel(channelId: String, scope: CoroutineScope, transform: (ProAudioChannelState) -> ProAudioChannelState) {
        proAudioMixer.updateChannel(channelId, transform)
        if (isPcRemoteControllerOnly()) {
            val ch = proAudioMixer.channels.value.firstOrNull { it.channelId == channelId } ?: return
            scope.launch(Dispatchers.IO) {
                activeRemotePcEngine?.updatePcBroadcastAudioChannel(ch)
            }
        }
    }

    fun updateMicDsp(scope: CoroutineScope, transform: (MicDspConfig) -> MicDspConfig) {
        proAudioMixer.updateMicDspConfig(transform)
        if (isPcRemoteControllerOnly()) {
            val cfg = proAudioMixer.micDspConfig.value
            scope.launch(Dispatchers.IO) {
                activeRemotePcEngine?.updatePcMicDsp(cfg)
            }
        }
    }

    fun startLiveStudioBroadcast(
        scope: CoroutineScope,
        serverUrl: String,
        streamKey: String,
        resolution: String,
        fps: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        recordLocally: Boolean
    ) {
        if (isPcRemoteControllerOnly()) {
            onStatusBanner("Use Live Stream or PC Broadcast controls in Only PC Mode; PC Server encodes & publishes.", false)
            return
        }
        scope.launch {
            val res = liveComposer.startLiveStudioBroadcast(
                scope = scope,
                mode = currentMode,
                serverUrl = serverUrl,
                streamKey = streamKey,
                resolution = resolution,
                fps = fps,
                videoBitrateKbps = videoBitrateKbps,
                audioBitrateKbps = audioBitrateKbps,
                recordLocally = recordLocally,
                sceneProvider = {
                    _scenes.value.firstOrNull { it.sceneId == _activeSceneId.value } ?: _scenes.value.first()
                },
                gamingConfigProvider = { gamingCapture.config.value },
                watermarkProvider = activeWatermarkProvider
            )
            when (res) {
                is EngineResult.Success -> onStatusBanner(res.message, false)
                is EngineResult.Failure -> onStatusBanner(res.reason, true)
            }
        }
    }

    fun stopLiveStudioBroadcast() {
        liveComposer.stop()
        onStatusBanner("Live Studio broadcast stopped.", false)
    }

    fun toggleUnifiedMic(
        scope: CoroutineScope,
        audioMixer: AudioMixerState,
        onTelemetry: (levelDb: Float, clipping: Boolean, pcConnected: Boolean) -> Unit
    ): Boolean {
        if (proAudioMixer.isMicCapturing) {
            proAudioMixer.stopMicCapture()
            return false
        }
        val streamToPc = isPcRemoteControllerOnly() && audioMixer.transmitPhoneMicToPc
        return proAudioMixer.startMicCapture(
            scope = scope,
            micSource = audioMixer.micSource,
            streamToPc = streamToPc,
            onTelemetry = onTelemetry
        )
    }

    fun shutdown() {
        liveComposer.stop()
        wirelessCameraServer.stop()
        gamingCapture.stopCapture(currentMode)
        proAudioMixer.stopMicCapture()
        headphoneMonitor.stopWatching()
        usbManager.unregisterReceiver()
        cameraManager.shutdown()
    }

    companion object {
        fun defaultScenes(): List<ScenePreset> = listOf(
            ScenePreset(
                sceneId = "scene_main_full",
                name = "Main Camera Full",
                layoutType = SceneLayoutType.SINGLE_FULL,
                transitionMode = SceneTransitionMode.CUT
            ),
            ScenePreset(
                sceneId = "scene_dual_pip",
                name = "Dual Camera PiP",
                layoutType = SceneLayoutType.PIP,
                transitionMode = SceneTransitionMode.FADE
            ),
            ScenePreset(
                sceneId = "scene_side_by_side",
                name = "Side-by-Side Podcast",
                layoutType = SceneLayoutType.SIDE_BY_SIDE,
                transitionMode = SceneTransitionMode.DISSOLVE
            ),
            ScenePreset(
                sceneId = "scene_gaming_facecam",
                name = "Gaming + Facecam",
                layoutType = SceneLayoutType.GAME_WITH_FACECAM,
                transitionMode = SceneTransitionMode.FADE
            )
        )
    }
}
