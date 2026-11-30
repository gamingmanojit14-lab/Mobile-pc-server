package com.example.ui.screens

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.OperatingMode
import com.example.ui.components.AudioVuMeterBar
import com.example.ui.components.ModeSwitcherBar
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioDestination
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.TelemetryMetricTile
import com.example.ui.components.formatDuration
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    viewModel: StudioViewModel,
    onNavigate: (StudioDestination) -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val termuxStatus by viewModel.termuxStatus.collectAsStateWithLifecycle()
    val builtInStatus by viewModel.builtInStatus.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()
    val mobileHealth by viewModel.mobileHealth.collectAsStateWithLifecycle()
    val builtInHealth by viewModel.builtInHealth.collectAsStateWithLifecycle()
    val pcHealth by viewModel.pcHealth.collectAsStateWithLifecycle()
    val audioMixer by viewModel.audioMixer.collectAsStateWithLifecycle()
    val localTasks by viewModel.localTasks.collectAsStateWithLifecycle()
    val remoteTasks by viewModel.remoteTasks.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadHistory.collectAsStateWithLifecycle()
    val recentLogs by viewModel.recentLogs.collectAsStateWithLifecycle()

    val isPcMode = settings.operatingMode == OperatingMode.MOBILE_PLUS_PC
    val isBuiltInMode = settings.operatingMode == OperatingMode.BUILT_IN_ANDROID
    val telemetry = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileTelemetry
        OperatingMode.BUILT_IN_ANDROID -> builtInTelemetry
        OperatingMode.MOBILE_PLUS_PC -> pcTelemetry
    }
    val health = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileHealth
        OperatingMode.BUILT_IN_ANDROID -> builtInHealth
        OperatingMode.MOBILE_PLUS_PC -> pcHealth
    }
    val engineReady = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> termuxStatus.isReadyForStreaming
        OperatingMode.BUILT_IN_ANDROID -> builtInStatus.isReady
        OperatingMode.MOBILE_PLUS_PC -> pcStatus.connected && pcStatus.authenticated
    }

    val activeTaskCount = localTasks.count { it.status in listOf("QUEUED", "STARTING", "RUNNING", "RECOVERING") } +
        remoteTasks.count { it.status.uppercase() in listOf("QUEUED", "STARTING", "RUNNING") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Mode Switcher & Engine Header
        ModeSwitcherBar(
            currentMode = settings.operatingMode,
            onSelectMode = { viewModel.setOperatingMode(it) }
        )

        // Hero Broadcast Status Card
        StudioPanelCard(
            accentBorder = when {
                telemetry.isLive -> BroadcastCrimson
                engineReady -> StudioEmerald.copy(alpha = 0.6f)
                else -> SignalAmber.copy(alpha = 0.6f)
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusLedBadge(
                    label = if (telemetry.isLive) "ON AIR • LIVE" else telemetry.connectionStatus.uppercase(),
                    color = if (telemetry.isLive) BroadcastCrimson else if (engineReady) StudioEmerald else SignalAmber
                )
                StatusLedBadge(
                    label = when (settings.operatingMode) {
                        OperatingMode.MOBILE_PLUS_PC ->
                            if (pcStatus.connected) "PC: ${pcStatus.hostname}" else "PC OFFLINE"
                        OperatingMode.BUILT_IN_ANDROID ->
                            if (builtInStatus.isReady) "BUILT-IN READY" else "BUILT-IN INIT"
                        OperatingMode.MOBILE_ONLY ->
                            if (termuxStatus.isReadyForStreaming) "TERMUX READY" else "TERMUX SETUP"
                    },
                    color = if (engineReady) ElectricCyan else SignalAmber
                )
            }

            Text(
                text = telemetry.currentMediaName,
                style = MaterialTheme.typography.headlineSmall
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Duration", formatDuration(telemetry.durationSeconds), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile(
                    "Loop",
                    if (telemetry.totalLoops == 0) "#${telemetry.currentLoopIteration} / INF" else "#${telemetry.currentLoopIteration}/${telemetry.totalLoops}",
                    SignalAmber,
                    Modifier.weight(1f)
                )
                TelemetryMetricTile("Encoder", telemetry.activeEncoder, StudioEmerald, Modifier.weight(1f))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Output FPS", String.format(Locale.US, "%.1f", telemetry.outputFps), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("Bitrate", String.format(Locale.US, "%.0f kbps", telemetry.currentBitrateKbps), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("Drops", telemetry.droppedFrames.toString(), if (telemetry.droppedFrames > 0) BroadcastCrimson else StudioEmerald, Modifier.weight(1f))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (telemetry.isLive) {
                    Button(
                        onClick = { viewModel.stopLiveStream() },
                        colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("dashboard_stop_stream")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop stream")
                        Spacer(Modifier.width(6.dp))
                        Text("Stop Live Stream")
                    }
                } else {
                    Button(
                        onClick = { onNavigate(StudioDestination.LIVE_STREAMING) },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("dashboard_open_stream")
                    ) {
                        Icon(Icons.Default.LiveTv, contentDescription = "Open Live Stream")
                        Spacer(Modifier.width(6.dp))
                        Text("Configure & Go Live")
                    }
                }
                OutlinedButton(
                    onClick = {
                        when (settings.operatingMode) {
                            OperatingMode.MOBILE_PLUS_PC -> viewModel.refreshPcServerInfo()
                            OperatingMode.BUILT_IN_ANDROID -> viewModel.initializeOrVerifyBuiltInEngine()
                            OperatingMode.MOBILE_ONLY -> viewModel.runTermuxDiagnostics()
                        }
                    },
                    modifier = Modifier.height(48.dp).testTag("dashboard_refresh_engine")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Engine Telemetry")
                }
            }
        }

        // Real System Hardware Telemetry
        StudioPanelCard {
            StudioSectionHeader(
                title = if (isPcMode) "PC Server Resources" else "Android Device Resources",
                subtitle = if (isPcMode) pcStatus.gpuInfo else "Real OS hardware & MediaCodec metrics"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile(
                    "CPU",
                    health.cpuUsagePercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "N/A",
                    ElectricCyan,
                    Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    "RAM",
                    if (health.ramTotalMb > 0) "${health.ramUsedMb}/${health.ramTotalMb}MB" else "—",
                    ElectricCyan,
                    Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    "Storage Free",
                    String.format(Locale.US, "%.1f GB", health.storageFreeGb),
                    if (health.storageFreeGb < 2f) BroadcastCrimson else StudioEmerald,
                    Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (isPcMode) {
                    TelemetryMetricTile(
                        "GPU",
                        health.gpuUsagePercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "N/A",
                        StudioEmerald,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "VRAM",
                        if (health.vramTotalMb != null) "${health.vramUsedMb ?: 0}/${health.vramTotalMb}MB" else "N/A",
                        SignalAmber,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "GPU Temp",
                        health.gpuTemperatureCelsius?.let { String.format(Locale.US, "%.0f°C", it) } ?: "N/A",
                        SignalAmber,
                        Modifier.weight(1f)
                    )
                } else {
                    TelemetryMetricTile(
                        "Battery",
                        health.batteryPercent?.let { "$it%" } ?: "N/A",
                        if ((health.batteryPercent ?: 100) < 20) BroadcastCrimson else StudioEmerald,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "Thermal",
                        health.temperatureCelsius?.let { String.format(Locale.US, "%.1f°C", it) } ?: "N/A",
                        if ((health.temperatureCelsius ?: 0f) > 42f) BroadcastCrimson else SignalAmber,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "Encoders",
                        "${health.availableEncoders.size} Ready",
                        ElectricCyan,
                        Modifier.weight(1f)
                    )
                }
            }
        }

        // Audio & Activity Overview
        StudioPanelCard {
            StudioSectionHeader(
                title = "Audio & Active Jobs",
                subtitle = "Routing: ${audioMixer.routingMode.label} • Mic: ${if (audioMixer.micEnabled) "LIVE" else "OFF"}"
            )
            AudioVuMeterBar(levelDb = audioMixer.micLevelDb, clipping = audioMixer.micClipping)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Active Tasks", activeTaskCount.toString(), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("Downloads", downloads.size.toString(), StudioEmerald, Modifier.weight(1f))
                TelemetryMetricTile("Video Vol", "${(audioMixer.videoVolume * 100).toInt()}%", SignalAmber, Modifier.weight(1f))
            }
        }

        // Quick Studio Navigation Shortcuts
        StudioPanelCard {
            StudioSectionHeader(title = "Studio Modules")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AssistChip(
                    onClick = { onNavigate(StudioDestination.LIVE_STUDIO) },
                    label = { Text("Multi-Cam Live Studio") },
                    leadingIcon = { Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = { onNavigate(StudioDestination.PLAYLIST) },
                    label = { Text("Playlists & Transfer") },
                    leadingIcon = { Icon(Icons.Default.PlaylistPlay, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = { onNavigate(StudioDestination.AUDIO_MIXER) },
                    label = { Text("Audio Mixer") },
                    leadingIcon = { Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = { onNavigate(StudioDestination.DOWNLOADER) },
                    label = { Text("yt-dlp Downloader") },
                    leadingIcon = { Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = { onNavigate(StudioDestination.REMOTE_PC) },
                    label = { Text("Remote PC") },
                    leadingIcon = { Icon(Icons.Default.Computer, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = { onNavigate(StudioDestination.PROCESSING_ENV) },
                    label = { Text("Manage Environments") },
                    leadingIcon = { Icon(Icons.Default.Memory, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                AssistChip(
                    onClick = { onNavigate(StudioDestination.ENGINE_MANAGER) },
                    label = { Text("Engine Diagnostics") },
                    leadingIcon = { Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
            }
        }

        // Recent Real Engine Event Logs
        StudioPanelCard {
            StudioSectionHeader(
                title = "Engine Event Feed",
                trailing = {
                    OutlinedButton(onClick = { onNavigate(StudioDestination.HISTORY) }) {
                        Text("All Logs")
                    }
                }
            )
            if (recentLogs.isEmpty()) {
                Text(
                    "No engine events recorded yet. Verify Termux, initialize Built-in Engine, or pair your PC Server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                recentLogs.take(5).forEach { log ->
                    val color = when (log.level) {
                        "ERROR" -> BroadcastCrimson
                        "WARN" -> SignalAmber
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = "[${formatTimestamp(log.timestampMs)}] [${log.source}] ${log.message}",
                        style = MaterialTheme.typography.labelSmall,
                        color = color
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
