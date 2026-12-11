package com.example.ui.screens

import android.Manifest
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.camera.view.PreviewView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.StreamProfileEntity
import com.example.ecosystem.FacecamPosition
import com.example.ecosystem.InputSourceType
import com.example.ecosystem.NoiseSuppressionLevel
import com.example.ecosystem.SceneLayoutType
import com.example.ecosystem.SceneTransitionMode
import com.example.model.AudioRoutingMode
import com.example.model.LoopMode
import com.example.model.OperatingMode
import com.example.model.StreamTelemetry
import com.example.model.TransitionType
import com.example.model.WatermarkPosition
import com.example.ui.components.AudioVuMeterBar
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioSubToolBar
import com.example.ui.components.SubToolTab
import com.example.ui.components.TelemetryMetricTile
import com.example.ui.components.formatDuration
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import java.util.Locale

enum class BroadcastSourceKind(val label: String, val subtitle: String) {
    PLAYLIST_VIDEO("Video / Playlist", "Loop saved videos or playlists smoothly"),
    CAMERA_STUDIO("Live Camera / Screen", "Stream live cameras, wireless phones, or gameplay")
}

/**
 * Dedicated Stage 2 On-Air Control Room shown automatically as soon as the user goes live.
 * Keeps every live-adjustable variable (Camera/Scene/Overlay, Sound/Mic/DSP, Stream Quality/Reconnect)
 * immediately reachable without leaving or accidentally stopping the broadcast.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveControlRoomPanel(
    viewModel: StudioViewModel,
    sourceKind: BroadcastSourceKind,
    activeProfile: StreamProfileEntity?,
    telemetry: StreamTelemetry,
    previewBitmap: Bitmap?,
    loopMode: LoopMode,
    onLoopModeChange: (LoopMode) -> Unit,
    transitionType: TransitionType,
    onTransitionTypeChange: (TransitionType) -> Unit,
    recordSimultaneously: Boolean,
    onRecordSimultaneouslyChange: (Boolean) -> Unit,
    onApplyLiveQualityChange: (resolution: String, fps: Int, videoBitrateKbps: Int) -> Unit,
    onRestartStream: () -> Unit,
    onEndBroadcast: () -> Unit,
    onBackToSetup: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val ecosystem = viewModel.ecosystem
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val watermark by viewModel.watermark.collectAsStateWithLifecycle()
    val audioMixer by viewModel.audioMixer.collectAsStateWithLifecycle()
    val channels by ecosystem.cameraChannels.collectAsStateWithLifecycle()
    val programId by ecosystem.programChannelId.collectAsStateWithLifecycle()
    val scenes by ecosystem.scenes.collectAsStateWithLifecycle()
    val activeSceneId by ecosystem.activeSceneId.collectAsStateWithLifecycle()
    val gamingCfg by ecosystem.gamingConfig.collectAsStateWithLifecycle()
    val composerMetrics by ecosystem.composerMetrics.collectAsStateWithLifecycle()
    val composerBmp by ecosystem.liveComposer.latestProgramComposite.collectAsStateWithLifecycle()
    val programBmp by ecosystem.latestProgramBitmap.collectAsStateWithLifecycle()
    val micDsp by ecosystem.micDspConfig.collectAsStateWithLifecycle()
    val headphoneStatus by ecosystem.headphoneStatus.collectAsStateWithLifecycle()
    val camPermGranted by ecosystem.cameraPermissionGranted.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    val isCameraLive = sourceKind == BroadcastSourceKind.CAMERA_STUDIO || composerMetrics.isLiveBroadcasting
    val isLiveNow = telemetry.isLive || composerMetrics.isLiveBroadcasting
    val activeScene = scenes.firstOrNull { it.sceneId == activeSceneId } ?: scenes.first()
    val programChannel = channels.firstOrNull { it.channelId == programId }
    val programIsInternal = isCameraLive &&
        settings.operatingMode != OperatingMode.MOBILE_PLUS_PC &&
        programChannel != null &&
        (programChannel.sourceType == InputSourceType.INTERNAL_CAMERA ||
            programChannel.channelId.startsWith("cam_usb_hal_"))

    var activeDeck by rememberSaveable { mutableStateOf("video") }
    var showEndDialog by remember { mutableStateOf(false) }

    // Live quality editor state (pre-filled from active profile or current telemetry)
    var editResolution by remember(activeProfile?.id) {
        mutableStateOf(activeProfile?.resolution ?: telemetry.outputResolution.ifBlank { "1280x720" })
    }
    var editFps by remember(activeProfile?.id) {
        mutableIntStateOf(activeProfile?.fps ?: 30)
    }
    var editBitrate by remember(activeProfile?.id) {
        mutableFloatStateOf((activeProfile?.videoBitrateKbps ?: 3500).toFloat())
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onMicPermissionResult(granted)
        if (granted) viewModel.toggleLiveMicCapture()
    }

    val liveFrameBitmap = if (isCameraLive) (composerBmp ?: programBmp) else previewBitmap

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Live On-Air Monitor Card
        StudioPanelCard(accentBorder = if (isLiveNow) BroadcastCrimson else SignalAmber) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = activeProfile?.name ?: "Live Broadcast",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = if (isLiveNow) {
                            "${settings.operatingMode.shortLabel} • Changes below apply live"
                        } else {
                            "Connecting to broadcast server..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusLedBadge(
                    label = if (isLiveNow) "LIVE • ${formatDuration(telemetry.durationSeconds)}" else "Connecting",
                    color = if (isLiveNow) BroadcastCrimson else SignalAmber
                )
            }

            // 16:9 Live Preview Frame + Watermark Overlay Preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF070A10)),
                contentAlignment = Alignment.Center
            ) {
                if (programIsInternal && camPermGranted) {
                    val boundId = programChannel!!.channelId
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                        },
                        update = { pv ->
                            ecosystem.bindLocalCameraPreview(lifecycleOwner, pv, boundId)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                if (liveFrameBitmap != null && (!programIsInternal || composerMetrics.isLiveBroadcasting)) {
                    Image(
                        bitmap = liveFrameBitmap.asImageBitmap(),
                        contentDescription = "Live broadcast preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (!programIsInternal || !camPermGranted) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = null,
                            tint = BroadcastCrimson,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = if (isCameraLive) "Broadcasting live camera signal" else telemetry.currentMediaName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Live watermark preview in chosen corner
                if (watermark.enabled && watermark.text.isNotBlank()) {
                    val wmAlign = when (watermark.position) {
                        WatermarkPosition.TOP_LEFT -> Alignment.TopStart
                        WatermarkPosition.TOP_RIGHT -> Alignment.TopEnd
                        WatermarkPosition.BOTTOM_LEFT -> Alignment.BottomStart
                        WatermarkPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
                        WatermarkPosition.CENTER -> Alignment.Center
                    }
                    Text(
                        text = watermark.text,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = watermark.opacity.coerceIn(0.2f, 1f)),
                        modifier = Modifier
                            .align(wmAlign)
                            .padding(10.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                // Quick live mic pill on top-left corner of viewfinder
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = Color.Black.copy(alpha = 0.65f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (audioMixer.micMuted || !audioMixer.micEnabled) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = null,
                            tint = if (audioMixer.micMuted || !audioMixer.micEnabled) SignalAmber else StudioEmerald,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (audioMixer.micMuted) "Mic muted" else if (audioMixer.micEnabled) "Mic live" else "Mic standby",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White
                        )
                    }
                }
            }

            // Clean Live Stats Row
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile(
                    label = "Quality",
                    value = if (isCameraLive) "${composerMetrics.encodedVideoFrames} fr" else telemetry.outputResolution,
                    accent = ElectricCyan,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "FPS",
                    value = if (telemetry.outputFps > 0f) "${telemetry.outputFps.toInt()}" else "$editFps",
                    accent = StudioEmerald,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Speed",
                    value = if (telemetry.currentBitrateKbps > 0f) String.format(Locale.US, "%.0fk", telemetry.currentBitrateKbps) else "${editBitrate.toInt()}k",
                    accent = SignalAmber,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Drops",
                    value = telemetry.droppedFrames.toString(),
                    accent = if (telemetry.droppedFrames > 0) BroadcastCrimson else StudioEmerald,
                    modifier = Modifier.weight(1f)
                )
            }

            // Primary On-Air Action Bar
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        if (!audioMixer.micPermissionGranted) {
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (!audioMixer.micEnabled) {
                            viewModel.toggleLiveMicCapture()
                        } else {
                            viewModel.updateAudioMixerState { it.copy(micMuted = !it.micMuted) }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("live_quick_mic_button")
                ) {
                    Icon(
                        imageVector = if (audioMixer.micMuted || !audioMixer.micEnabled) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = "Toggle Microphone",
                        tint = if (audioMixer.micMuted) SignalAmber else StudioEmerald
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            !audioMixer.micEnabled -> "Turn Mic On"
                            audioMixer.micMuted -> "Unmute Mic"
                            else -> "Mute Mic"
                        }
                    )
                }

                Button(
                    onClick = { showEndDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("stream_stop_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "End Live Stream")
                    Spacer(Modifier.width(6.dp))
                    Text("End Live")
                }
            }
        }

        // Live-Adjustable Variables Deck Switcher
        StudioSubToolBar(
            tabs = listOf(
                SubToolTab("video", "Video & Overlay", Icons.Default.Cameraswitch),
                SubToolTab("audio", "Live Sound", Icons.Default.GraphicEq),
                SubToolTab("stream", "Quality & Stream", Icons.Default.Tune)
            ),
            selectedId = activeDeck,
            onSelect = { activeDeck = it },
            modifier = Modifier.clip(RoundedCornerShape(16.dp))
        )

        when (activeDeck) {
            "video" -> {
                if (isCameraLive) {
                    // Instant Camera & Scene Switching without dropping the broadcast
                    StudioPanelCard {
                        StudioSectionHeader(
                            title = "Switch Camera Live",
                            subtitle = "Tap any angle to put it on air seamlessly",
                            trailing = {
                                OutlinedButton(
                                    onClick = { ecosystem.swapPreviewToProgram(scope) },
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("Swap Next")
                                }
                            }
                        )
                        if (channels.isEmpty()) {
                            Text(
                                "No cameras detected yet. Open Cameras & Studio above to connect a phone or USB camera.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                channels.forEach { ch ->
                                    FilterChip(
                                        selected = ch.channelId == programId,
                                        onClick = { ecosystem.switchProgramCamera(ch.channelId, scope) },
                                        label = { Text(ch.label) }
                                    )
                                }
                            }
                        }

                        Text("Scene Layout", style = MaterialTheme.typography.labelLarge)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SceneLayoutType.entries.forEach { layout ->
                                FilterChip(
                                    selected = activeScene.layoutType == layout,
                                    onClick = { ecosystem.updateActiveSceneLayout(layout, activeScene.transitionMode, scope) },
                                    label = { Text(layout.label) }
                                )
                            }
                        }

                        Text("Switch Effect", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SceneTransitionMode.entries.forEach { tr ->
                                FilterChip(
                                    selected = activeScene.transitionMode == tr,
                                    onClick = { ecosystem.updateActiveSceneLayout(activeScene.layoutType, tr, scope) },
                                    label = { Text(tr.label) }
                                )
                            }
                        }

                        if (activeScene.layoutType == SceneLayoutType.GAME_WITH_FACECAM || activeScene.layoutType == SceneLayoutType.PIP) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Show corner facecam", style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = gamingCfg.facecamEnabled,
                                    onCheckedChange = { enabled ->
                                        ecosystem.updateGamingConfig { it.copy(facecamEnabled = enabled) }
                                    }
                                )
                            }
                            if (gamingCfg.facecamEnabled) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FacecamPosition.entries.forEach { pos ->
                                        FilterChip(
                                            selected = gamingCfg.facecamPosition == pos,
                                            onClick = { ecosystem.updateGamingConfig { it.copy(facecamPosition = pos) } },
                                            label = { Text(pos.label) }
                                        )
                                    }
                                }
                                Text("Facecam size (${gamingCfg.facecamSizePercent}%)", style = MaterialTheme.typography.labelSmall)
                                Slider(
                                    value = gamingCfg.facecamSizePercent.toFloat(),
                                    onValueChange = { pct -> ecosystem.updateGamingConfig { it.copy(facecamSizePercent = pct.toInt()) } },
                                    valueRange = 15f..38f
                                )
                            }
                        }
                    }
                } else {
                    // Video / Playlist Live Adjustments
                    StudioPanelCard {
                        StudioSectionHeader(
                            title = "Live Playback & Loop",
                            subtitle = "Adjust loop mode or transition style for your broadcast"
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LoopMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = loopMode == mode,
                                    onClick = { onLoopModeChange(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                        Text("Clip Transition", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TransitionType.entries.forEach { tr ->
                                FilterChip(
                                    selected = transitionType == tr,
                                    onClick = { onTransitionTypeChange(tr) },
                                    label = { Text(tr.label) }
                                )
                            }
                        }
                    }
                }

                // Live Text & Channel Overlay Controls (Editable while on air!)
                StudioPanelCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("On-Screen Overlay / Watermark", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (watermark.enabled) "Visible on your live stream" else "Turn on to show your channel name live",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = watermark.enabled,
                            onCheckedChange = { enabled -> viewModel.updateWatermark { it.copy(enabled = enabled) } }
                        )
                    }
                    if (watermark.enabled) {
                        OutlinedTextField(
                            value = watermark.text,
                            onValueChange = { txt -> viewModel.updateWatermark { it.copy(text = txt) } },
                            label = { Text("Live overlay text") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkPosition.entries.forEach { pos ->
                                FilterChip(
                                    selected = watermark.position == pos,
                                    onClick = { viewModel.updateWatermark { it.copy(position = pos) } },
                                    label = { Text(pos.label) }
                                )
                            }
                        }
                        Text(
                            "Visibility ${(watermark.opacity * 100).toInt()}% • Size ${watermark.sizePercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = watermark.opacity,
                            onValueChange = { op -> viewModel.updateWatermark { it.copy(opacity = op) } },
                            valueRange = 0.2f..1.0f
                        )
                    }
                }
            }

            "audio" -> {
                // Live Real-Time Audio Mixer Controls
                StudioPanelCard {
                    StudioSectionHeader(
                        title = "Live Sound Balance",
                        subtitle = "Changes happen immediately while viewers are watching"
                    )
                    AudioVuMeterBar(levelDb = audioMixer.micLevelDb, clipping = audioMixer.micClipping)

                    Text("What viewers hear", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AudioRoutingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = audioMixer.routingMode == mode,
                                onClick = { viewModel.setAudioRoutingMode(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }

                    // Video / Game Volume Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Video / Game volume (${(audioMixer.videoVolume * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        TextButton(onClick = {
                            viewModel.updateAudioMixerState { it.copy(videoMuted = !it.videoMuted) }
                        }) {
                            Text(if (audioMixer.videoMuted) "Unmute" else "Mute")
                        }
                    }
                    Slider(
                        value = audioMixer.videoVolume,
                        onValueChange = { v -> viewModel.updateAudioMixerState { it.copy(videoVolume = v) } },
                        valueRange = 0f..1.5f
                    )

                    // Microphone Volume Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Microphone volume (${(audioMixer.micVolume * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        TextButton(onClick = {
                            viewModel.updateAudioMixerState { it.copy(micMuted = !it.micMuted) }
                        }) {
                            Text(if (audioMixer.micMuted) "Unmute" else "Mute")
                        }
                    }
                    Slider(
                        value = audioMixer.micVolume,
                        onValueChange = { v -> viewModel.updateAudioMixerState { it.copy(micVolume = v) } },
                        valueRange = 0f..1.5f
                    )

                    // Voice Clarity & Auto-Ducking live controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Voice noise reduction", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Cleans background room noise on your mic only",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = micDsp.noiseSuppressionEnabled,
                            onCheckedChange = { on ->
                                ecosystem.updateMicDsp(scope) { it.copy(noiseSuppressionEnabled = on) }
                            }
                        )
                    }
                    if (micDsp.noiseSuppressionEnabled) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NoiseSuppressionLevel.entries.forEach { lvl ->
                                val friendlyLabel = when (lvl) {
                                    NoiseSuppressionLevel.LOW -> "Gentle"
                                    NoiseSuppressionLevel.MODERATE -> "Balanced"
                                    NoiseSuppressionLevel.HIGH -> "Clear"
                                    NoiseSuppressionLevel.STUDIO_MAX -> "Studio Quiet"
                                }
                                FilterChip(
                                    selected = micDsp.level == lvl,
                                    onClick = { ecosystem.proAudioMixer.setNoiseSuppressionLevel(lvl) },
                                    label = { Text(friendlyLabel) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-lower video when speaking", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Smoothly dips game/video audio while you talk",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = micDsp.audioDuckingEnabled,
                            onCheckedChange = { on ->
                                ecosystem.updateMicDsp(scope) { it.copy(audioDuckingEnabled = on) }
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Default.Headphones,
                                contentDescription = null,
                                tint = if (headphoneStatus.connected) StudioEmerald else SignalAmber
                            )
                            Column {
                                Text("Headphone monitoring", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (headphoneStatus.connected) headphoneStatus.deviceName else "Plug in headphones to listen safely",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = headphoneStatus.monitoringEnabled,
                            enabled = headphoneStatus.connected,
                            onCheckedChange = { on -> ecosystem.toggleHeadphoneMonitoring(on) }
                        )
                    }
                }
            }

            "stream" -> {
                // Live Stream Quality, Bitrate, Recording & Reconnect Controls
                StudioPanelCard {
                    StudioSectionHeader(
                        title = "Stream Quality & Bitrate",
                        subtitle = "Lower bitrate if your connection slows down, then apply cleanly"
                    )
                    Text("Resolution", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("1920x1080" to "1080p Full HD", "1280x720" to "720p HD", "854x480" to "480p Saver").forEach { (res, label) ->
                            FilterChip(
                                selected = editResolution == res,
                                onClick = { editResolution = res },
                                label = { Text(label) }
                            )
                        }
                    }

                    Text("Frame Rate", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(24, 30, 60).forEach { fps ->
                            FilterChip(
                                selected = editFps == fps,
                                onClick = { editFps = fps },
                                label = { Text("$fps fps") }
                            )
                        }
                    }

                    Text(
                        "Video Bitrate: ${editBitrate.toInt()} kbps",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = editBitrate,
                        onValueChange = { editBitrate = it },
                        valueRange = 1000f..6500f
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Save local MP4 copy", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Applied on reconnect / restart",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = recordSimultaneously,
                            onCheckedChange = onRecordSimultaneouslyChange
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                onApplyLiveQualityChange(editResolution, editFps, editBitrate.toInt())
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1.3f).height(48.dp).testTag("live_apply_quality_button")
                        ) {
                            Text("Apply & Reconnect")
                        }
                        OutlinedButton(
                            onClick = onRestartStream,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(0.9f).height(48.dp).testTag("stream_restart_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reconnect")
                            Spacer(Modifier.width(4.dp))
                            Text("Reconnect")
                        }
                    }
                }

                if (!isLiveNow) {
                    OutlinedButton(
                        onClick = onBackToSetup,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Return to Stream Setup")
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showEndDialog) {
        AlertDialog(
            onDismissRequest = { showEndDialog = false },
            title = { Text("End Live Broadcast?") },
            text = {
                Text(
                    "Your viewers will see the stream finish cleanly. Any saved local recording will be finalized automatically.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEndDialog = false
                        onEndBroadcast()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson)
                ) {
                    Text("End Broadcast")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEndDialog = false }) {
                    Text("Stay Live")
                }
            }
        )
    }
}
