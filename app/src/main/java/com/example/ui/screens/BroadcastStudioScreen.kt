package com.example.ui.screens

import android.Manifest
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecosystem.FacecamPosition
import com.example.ecosystem.SceneLayoutType
import com.example.ecosystem.SceneTransitionMode
import com.example.model.OperatingMode
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.TelemetryMetricTile
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BroadcastStudioScreen(viewModel: StudioViewModel) {
    val ecosystem = viewModel.ecosystem
    val scope = rememberCoroutineScope()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val profiles by viewModel.streamProfiles.collectAsStateWithLifecycle()
    val capability by ecosystem.capabilityProfile.collectAsStateWithLifecycle()
    val channels by ecosystem.cameraChannels.collectAsStateWithLifecycle()
    val programId by ecosystem.programChannelId.collectAsStateWithLifecycle()
    val previewId by ecosystem.previewChannelId.collectAsStateWithLifecycle()
    val programBmp by ecosystem.latestProgramBitmap.collectAsStateWithLifecycle()
    val previewBmp by ecosystem.latestPreviewBitmap.collectAsStateWithLifecycle()
    val composerBmp by ecosystem.liveComposer.latestProgramComposite.collectAsStateWithLifecycle()
    val camPermGranted by ecosystem.cameraPermissionGranted.collectAsStateWithLifecycle()
    val scenes by ecosystem.scenes.collectAsStateWithLifecycle()
    val activeSceneId by ecosystem.activeSceneId.collectAsStateWithLifecycle()
    val gamingCfg by ecosystem.gamingConfig.collectAsStateWithLifecycle()
    val usbDevices by ecosystem.usbDevices.collectAsStateWithLifecycle()
    val usbHostSupported by ecosystem.usbHostSupported.collectAsStateWithLifecycle()
    val localWirelessStatus by ecosystem.wirelessServerStatus.collectAsStateWithLifecycle()
    val localPendingWireless by ecosystem.wirelessPendingRequests.collectAsStateWithLifecycle()
    val pcWirelessStatus by ecosystem.pcWirelessStatus.collectAsStateWithLifecycle()
    val pcPendingWireless by ecosystem.pcPendingWirelessRequests.collectAsStateWithLifecycle()
    val activeWirelessSessions by ecosystem.wirelessActiveSessions.collectAsStateWithLifecycle()
    val composerMetrics by ecosystem.composerMetrics.collectAsStateWithLifecycle()
    val audioMixer by viewModel.audioMixer.collectAsStateWithLifecycle()

    val isPcRemoteMode = settings.operatingMode == OperatingMode.MOBILE_PLUS_PC
    val wirelessStatus = if (isPcRemoteMode) pcWirelessStatus else localWirelessStatus
    val pendingWireless = if (isPcRemoteMode) pcPendingWireless else localPendingWireless

    val defaultProfile = profiles.firstOrNull()
    var rtmpUrl by remember(defaultProfile?.id) {
        mutableStateOf(defaultProfile?.serverUrl ?: "rtmps://live-api-s.facebook.com:443/rtmp/")
    }
    var streamKey by remember(defaultProfile?.id) {
        mutableStateOf(defaultProfile?.let { viewModel.repository.decryptStreamKey(it) } ?: "")
    }
    var recordLocally by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        ecosystem.onCameraPermissionResult(granted)
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ecosystem.startGamingCapture(
                scope = scope,
                resultCode = result.resultCode,
                data = result.data,
                includeMicServiceType = audioMixer.micPermissionGranted && audioMixer.micEnabled
            )
        }
    }

    val programChannel = channels.firstOrNull { it.channelId == programId }
    val previewChannel = channels.firstOrNull { it.channelId == previewId }
    val activeScene = scenes.firstOrNull { it.sceneId == activeSceneId } ?: scenes.first()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Strict Mode Role Banner
        StudioPanelCard(
            accentBorder = when (settings.operatingMode) {
                OperatingMode.BUILT_IN_ANDROID -> StudioEmerald
                OperatingMode.MOBILE_ONLY -> SignalAmber
                OperatingMode.MOBILE_PLUS_PC -> ElectricCyan
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (settings.operatingMode) {
                            OperatingMode.BUILT_IN_ANDROID -> "Only Mobile Mode • Built-in Broadcast Hub"
                            OperatingMode.MOBILE_ONLY -> "Termux Mode • Hybrid Broadcast Controller"
                            OperatingMode.MOBILE_PLUS_PC -> "Only PC Mode • Android Remote Controller"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        capability.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusLedBadge(
                    label = if (isPcRemoteMode) "REMOTE UI" else "LOCAL HUB",
                    color = if (isPcRemoteMode) ElectricCyan else StudioEmerald
                )
            }
        }

        // Program & Preview Dual Monitor Deck
        ProgramPreviewMonitorDeck(
            isPcRemoteMode = isPcRemoteMode,
            isLiveBroadcasting = composerMetrics.isLiveBroadcasting,
            programChannel = programChannel,
            previewChannel = previewChannel,
            programBitmap = composerBmp ?: programBmp,
            previewBitmap = previewBmp,
            cameraPermissionGranted = camPermGranted,
            onBindCameraX = { owner, pv, cid -> ecosystem.bindLocalCameraPreview(owner, pv, cid) },
            onRequestCameraPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
            onSwapPreviewToProgram = { ecosystem.swapPreviewToProgram(scope) }
        )

        // Multi-Camera Live Control Bar (RTMP + Local MP4 Recording)
        if (!isPcRemoteMode) {
            StudioPanelCard {
                StudioSectionHeader(
                    title = "Live Broadcast Output",
                    subtitle = "Persistent RTMP/RTMPS connection — camera switches stay live"
                )
                OutlinedTextField(
                    value = rtmpUrl,
                    onValueChange = { rtmpUrl = it },
                    label = { Text("RTMP / RTMPS Server URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = streamKey,
                    onValueChange = { streamKey = it },
                    label = { Text("Stream Key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Simultaneous Local MP4 Recording", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = recordLocally, onCheckedChange = { recordLocally = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            if (composerMetrics.isLiveBroadcasting) {
                                ecosystem.stopLiveStudioBroadcast()
                            } else {
                                ecosystem.startLiveStudioBroadcast(
                                    scope = scope,
                                    serverUrl = rtmpUrl,
                                    streamKey = streamKey,
                                    resolution = capability.recommendedVideoResolution,
                                    fps = 30,
                                    videoBitrateKbps = 3500,
                                    audioBitrateKbps = 128,
                                    recordLocally = recordLocally
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (composerMetrics.isLiveBroadcasting) BroadcastCrimson else StudioEmerald
                        ),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("studio_go_live_button")
                    ) {
                        Icon(if (composerMetrics.isLiveBroadcasting) Icons.Default.Stop else Icons.Default.LiveTv, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (composerMetrics.isLiveBroadcasting) "Stop Live Studio" else "Go Live (Multi-Cam)")
                    }
                }
                if (composerMetrics.isLiveBroadcasting) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        TelemetryMetricTile("Video Frames", composerMetrics.encodedVideoFrames.toString(), ElectricCyan, Modifier.weight(1f))
                        TelemetryMetricTile("Audio Frames", composerMetrics.encodedAudioFrames.toString(), StudioEmerald, Modifier.weight(1f))
                        TelemetryMetricTile("Rec", if (composerMetrics.isRecordingLocally) "MP4 ON" else "OFF", SignalAmber, Modifier.weight(1f))
                    }
                }
                if (!composerMetrics.lastError.isNullOrBlank()) {
                    Text(composerMetrics.lastError!!, style = MaterialTheme.typography.bodySmall, color = BroadcastCrimson)
                }
            }
        }

        // Dynamic Multi-Camera Source Switcher
        MultiCameraChannelStrip(
            channels = channels,
            maxConcurrentCameras = capability.maxConcurrentCameras,
            onSwitchProgram = { cid -> ecosystem.switchProgramCamera(cid, scope) },
            onSetPreview = { cid -> ecosystem.setPreviewCamera(cid) },
            onRescanCameras = {
                if (isPcRemoteMode) {
                    viewModel.refreshPcServerInfo()
                } else {
                    ecosystem.refreshLocalCapabilitiesAndDevices(settings.operatingMode)
                }
            }
        )

        // Scenes & Smooth Transitions
        StudioPanelCard {
            StudioSectionHeader(
                title = "Scene Layouts & Transitions",
                subtitle = "Single Full, PiP, Side-by-Side, and Gaming + Facecam"
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                scenes.forEach { sc ->
                    FilterChip(
                        selected = sc.sceneId == activeScene.sceneId,
                        onClick = { ecosystem.selectScene(sc.sceneId, scope) },
                        label = { Text(sc.name) }
                    )
                }
            }
            Text("Layout", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SceneLayoutType.entries.forEach { layout ->
                    FilterChip(
                        selected = activeScene.layoutType == layout,
                        onClick = { ecosystem.updateActiveSceneLayout(layout, activeScene.transitionMode, scope) },
                        label = { Text(layout.label) }
                    )
                }
            }
            Text("Transition", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SceneTransitionMode.entries.forEach { mode ->
                    FilterChip(
                        selected = activeScene.transitionMode == mode,
                        onClick = { ecosystem.updateActiveSceneLayout(activeScene.layoutType, mode, scope) },
                        label = { Text(mode.label) }
                    )
                }
            }
        }

        // Mobile Gaming & Screen Capture + Facecam Overlay
        if (!isPcRemoteMode) {
            StudioPanelCard(accentBorder = if (gamingCfg.active) StudioEmerald else null) {
                StudioSectionHeader(
                    title = "Gaming Screen + Facecam Overlay",
                    subtitle = gamingCfg.statusText,
                    trailing = {
                        StatusLedBadge(
                            label = if (gamingCfg.active) "CAPTURING" else "READY",
                            color = if (gamingCfg.active) StudioEmerald else SignalAmber
                        )
                    }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Capture Internal Game Audio", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            gamingCfg.systemAudioBlockedReason ?: "Android 10+ AudioPlaybackCapture (Unprocessed — No NS)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gamingCfg.systemAudioBlockedReason != null) SignalAmber else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = gamingCfg.systemAudioEnabled,
                        enabled = gamingCfg.systemAudioSupported && !gamingCfg.active,
                        onCheckedChange = { enabled -> ecosystem.updateGamingConfig { it.copy(systemAudioEnabled = enabled) } }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Enable Facecam PiP Overlay", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = gamingCfg.facecamEnabled,
                        onCheckedChange = { enabled -> ecosystem.updateGamingConfig { it.copy(facecamEnabled = enabled) } }
                    )
                }
                if (gamingCfg.facecamEnabled) {
                    Text("Facecam Corner Position", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FacecamPosition.entries.forEach { pos ->
                            FilterChip(
                                selected = gamingCfg.facecamPosition == pos,
                                onClick = { ecosystem.updateGamingConfig { it.copy(facecamPosition = pos) } },
                                label = { Text(pos.label) }
                            )
                        }
                    }
                    Text("Facecam Size: ${gamingCfg.facecamSizePercent}%", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = gamingCfg.facecamSizePercent.toFloat(),
                        onValueChange = { pct -> ecosystem.updateGamingConfig { it.copy(facecamSizePercent = pct.toInt()) } },
                        valueRange = 15f..38f
                    )
                }
                Button(
                    onClick = {
                        if (gamingCfg.active) {
                            ecosystem.stopGamingCapture()
                        } else {
                            ecosystem.createGamingCaptureIntent()?.let { intent ->
                                mediaProjectionLauncher.launch(intent)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (gamingCfg.active) BroadcastCrimson else ElectricCyan
                    ),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("studio_gaming_capture_button")
                ) {
                    Icon(if (gamingCfg.active) Icons.Default.Stop else Icons.Default.SportsEsports, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (gamingCfg.active) "Stop Game Screen Capture" else "Start Game Screen Capture")
                }
            }
        }

        // Wireless Mobile Camera Hub
        WirelessCameraHubPanel(
            isPcRemoteMode = isPcRemoteMode,
            serverStatus = wirelessStatus,
            pendingRequests = pendingWireless,
            activeSessions = activeWirelessSessions,
            onStartServer = { ecosystem.startWirelessCameraServer(scope) },
            onStopServer = { ecosystem.stopWirelessCameraServer() },
            onApproveRequest = { reqId -> ecosystem.approveWirelessJoin(reqId, scope) },
            onRejectRequest = { reqId -> ecosystem.rejectWirelessJoin(reqId, scope) },
            onDisconnectClient = { cid -> ecosystem.disconnectWirelessClient(cid) }
        )

        // USB External Camera & Audio Inspector
        UsbDeviceInspectorPanel(
            isPcRemoteMode = isPcRemoteMode,
            usbHostSupported = usbHostSupported,
            usbDevices = usbDevices,
            onRescanUsb = { ecosystem.rescanUsbDevices() },
            onRequestUsbPermission = { devId -> ecosystem.requestUsbPermission(devId) }
        )

        // Dynamic Hardware & Capability Metrics
        StudioPanelCard {
            StudioSectionHeader(
                title = "Dynamic Capacity & Hardware",
                subtitle = "Computed automatically from real device / PC resources"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Max Cams", capability.maxConcurrentCameras.toString(), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("Audio Ch", capability.maxConcurrentAudioChannels.toString(), StudioEmerald, Modifier.weight(1f))
                TelemetryMetricTile("Rec Res", capability.recommendedVideoResolution, SignalAmber, Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
