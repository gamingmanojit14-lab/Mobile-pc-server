package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.OperatingMode
import com.example.ui.components.AudioVuMeterBar
import com.example.ui.components.ModeSwitcherBar
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioDestination
import com.example.ui.components.StudioExpandableSection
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

@Composable
fun DashboardScreen(
    viewModel: StudioViewModel,
    onNavigate: (StudioDestination, String?) -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val termuxStatus by viewModel.termuxStatus.collectAsStateWithLifecycle()
    val builtInStatus by viewModel.builtInStatus.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()
    val composerMetrics by viewModel.ecosystem.composerMetrics.collectAsStateWithLifecycle()
    val mobileHealth by viewModel.mobileHealth.collectAsStateWithLifecycle()
    val builtInHealth by viewModel.builtInHealth.collectAsStateWithLifecycle()
    val pcHealth by viewModel.pcHealth.collectAsStateWithLifecycle()
    val audioMixer by viewModel.audioMixer.collectAsStateWithLifecycle()
    val localTasks by viewModel.localTasks.collectAsStateWithLifecycle()
    val remoteTasks by viewModel.remoteTasks.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadHistory.collectAsStateWithLifecycle()
    val recentLogs by viewModel.recentLogs.collectAsStateWithLifecycle()

    val isPcMode = settings.operatingMode == OperatingMode.MOBILE_PLUS_PC
    val telemetry = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileTelemetry
        OperatingMode.BUILT_IN_ANDROID -> builtInTelemetry
        OperatingMode.MOBILE_PLUS_PC -> pcTelemetry
    }
    val isLiveNow = telemetry.isLive || composerMetrics.isLiveBroadcasting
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

    val heroGreeting = when {
        isLiveNow -> "You're live on air"
        isPcMode && !pcStatus.connected -> "Connect your PC when you're ready"
        engineReady -> "Your studio is ready"
        else -> "Let's finish getting set up"
    }

    val heroSubtitle = when (settings.operatingMode) {
        OperatingMode.MOBILE_PLUS_PC ->
            if (pcStatus.connected) "Streaming & encoding runs on ${pcStatus.hostname}"
            else "Pair your desktop server or switch to a mobile mode anytime"
        OperatingMode.BUILT_IN_ANDROID ->
            if (builtInStatus.isReady) "Built-in phone engine ready — no extra apps needed"
            else "Tap refresh to finish preparing your phone's built-in engine"
        OperatingMode.MOBILE_ONLY ->
            if (termuxStatus.isReadyForStreaming) "Termux workspace connected & ready"
            else "Check Termux setup when you're ready to run commands"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Simple 3-Mode Selector
        ModeSwitcherBar(
            currentMode = settings.operatingMode,
            onSelectMode = { viewModel.setOperatingMode(it) }
        )

        // Hero Studio Overview Card
        StudioPanelCard(
            accentBorder = when {
                isLiveNow -> BroadcastCrimson
                engineReady -> StudioEmerald
                else -> SignalAmber
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusLedBadge(
                    label = if (isLiveNow) "Live now" else if (engineReady) "Ready" else "Setup needed",
                    color = if (isLiveNow) BroadcastCrimson else if (engineReady) StudioEmerald else SignalAmber
                )
                StatusLedBadge(
                    label = when (settings.operatingMode) {
                        OperatingMode.MOBILE_PLUS_PC -> if (pcStatus.connected) pcStatus.hostname else "PC offline"
                        OperatingMode.BUILT_IN_ANDROID -> "Built-in phone"
                        OperatingMode.MOBILE_ONLY -> "Termux"
                    },
                    color = if (engineReady) ElectricCyan else SignalAmber
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (isLiveNow) {
                        if (composerMetrics.isLiveBroadcasting) "Live Camera Broadcast" else telemetry.currentMediaName
                    } else heroGreeting,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = heroSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile(
                    label = "Time",
                    value = formatDuration(telemetry.durationSeconds),
                    accent = ElectricCyan,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Loop",
                    value = if (telemetry.totalLoops == 0) "#${telemetry.currentLoopIteration} • Auto" else "${telemetry.currentLoopIteration}/${telemetry.totalLoops}",
                    accent = SignalAmber,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Quality",
                    value = if (telemetry.outputFps > 0f) "${telemetry.outputFps.toInt()} fps" else telemetry.outputResolution,
                    accent = StudioEmerald,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (isLiveNow) {
                    Button(
                        onClick = { onNavigate(StudioDestination.LIVE_STREAMING, "broadcast") },
                        colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1.3f).height(50.dp).testTag("dashboard_open_live_room")
                    ) {
                        Icon(Icons.Default.LiveTv, contentDescription = "Open Live Control Room")
                        Spacer(Modifier.width(8.dp))
                        Text("Live Control Room")
                    }
                    OutlinedButton(
                        onClick = {
                            if (telemetry.isLive) viewModel.stopLiveStream()
                            if (composerMetrics.isLiveBroadcasting) viewModel.ecosystem.stopLiveStudioBroadcast()
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(50.dp).testTag("dashboard_stop_stream")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "End Live Stream", tint = BroadcastCrimson)
                    }
                } else {
                    Button(
                        onClick = { onNavigate(StudioDestination.LIVE_STREAMING, "broadcast") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(50.dp).testTag("dashboard_open_stream")
                    ) {
                        Icon(Icons.Default.LiveTv, contentDescription = "Open Live Stream Setup")
                        Spacer(Modifier.width(8.dp))
                        Text("Setup & Go Live")
                    }
                    OutlinedButton(
                        onClick = {
                            when (settings.operatingMode) {
                                OperatingMode.MOBILE_PLUS_PC -> viewModel.refreshPcServerInfo()
                                OperatingMode.BUILT_IN_ANDROID -> viewModel.initializeOrVerifyBuiltInEngine()
                                OperatingMode.MOBILE_ONLY -> viewModel.runTermuxDiagnostics()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(50.dp).testTag("dashboard_refresh_engine")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Check Studio Health")
                    }
                }
            }
        }

        // Clean Non-Overlapping Workspaces Grid
        StudioPanelCard {
            StudioSectionHeader(
                title = "Studio Workspaces",
                subtitle = "Every tool lives in its own focused home"
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    StudioQuickTile(
                        title = "Live Streaming",
                        subtitle = if (isLiveNow) "Control room live" else "Setup & playlists",
                        icon = Icons.Default.LiveTv,
                        accent = BroadcastCrimson,
                        onClick = { onNavigate(StudioDestination.LIVE_STREAMING, "broadcast") },
                        modifier = Modifier.weight(1f)
                    )
                    StudioQuickTile(
                        title = "Cameras & Studio",
                        subtitle = "Multi-cam & scenes",
                        icon = Icons.Default.Cameraswitch,
                        accent = ElectricCyan,
                        onClick = { onNavigate(StudioDestination.LIVE_STREAMING, "cameras") },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    StudioQuickTile(
                        title = "Audio & Mic",
                        subtitle = if (audioMixer.micEnabled) "Mic live" else "Voice & clarity",
                        icon = Icons.Default.GraphicEq,
                        accent = StudioEmerald,
                        onClick = { onNavigate(StudioDestination.AUDIO_MIXER, null) },
                        modifier = Modifier.weight(1f)
                    )
                    StudioQuickTile(
                        title = "Downloader",
                        subtitle = "${downloads.size} saved videos",
                        icon = Icons.Default.Download,
                        accent = ElectricCyan,
                        onClick = { onNavigate(StudioDestination.DOWNLOADER, "download") },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    StudioQuickTile(
                        title = "Media Tools",
                        subtitle = "Convert & record",
                        icon = Icons.Default.Transform,
                        accent = SignalAmber,
                        onClick = { onNavigate(StudioDestination.CONVERTER, "converter") },
                        modifier = Modifier.weight(1f)
                    )
                    StudioQuickTile(
                        title = "Engine & PC",
                        subtitle = if (pcStatus.connected) pcStatus.hostname else "Phone, Termux & PC",
                        icon = Icons.Default.Memory,
                        accent = StudioEmerald,
                        onClick = { onNavigate(StudioDestination.PROCESSING_ENV, "modes") },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Calm Sound & Jobs Summary
        StudioPanelCard {
            StudioSectionHeader(
                title = "Sound & Queue",
                subtitle = "${audioMixer.routingMode.label} • ${if (audioMixer.micEnabled) "Microphone is live" else "Microphone on standby"}",
                trailing = {
                    TextButton(onClick = { onNavigate(StudioDestination.AUDIO_MIXER, null) }) {
                        Text("Adjust")
                    }
                }
            )
            AudioVuMeterBar(levelDb = audioMixer.micLevelDb, clipping = audioMixer.micClipping)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Running jobs", activeTaskCount.toString(), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("Saved media", downloads.size.toString(), StudioEmerald, Modifier.weight(1f))
                TelemetryMetricTile("Video sound", "${(audioMixer.videoVolume * 100).toInt()}%", SignalAmber, Modifier.weight(1f))
            }
        }

        // Progressive Disclosure for Hardware & Technical Diagnostics
        StudioExpandableSection(
            title = if (isPcMode) "PC Health & Performance" else "Device Health & Performance",
            subtitle = "CPU, memory, storage & live encoder stats",
            initiallyExpanded = false,
            accentColor = ElectricCyan,
            trailingBadge = health.cpuUsagePercent?.let { String.format(Locale.US, "%.0f%% CPU", it) }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile(
                    "CPU load",
                    health.cpuUsagePercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—",
                    ElectricCyan,
                    Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    "Memory",
                    if (health.ramTotalMb > 0) "${health.ramUsedMb}/${health.ramTotalMb} MB" else "—",
                    ElectricCyan,
                    Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    "Free space",
                    String.format(Locale.US, "%.1f GB", health.storageFreeGb),
                    if (health.storageFreeGb < 2f) BroadcastCrimson else StudioEmerald,
                    Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (isPcMode) {
                    TelemetryMetricTile(
                        "GPU load",
                        health.gpuUsagePercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—",
                        StudioEmerald,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "VRAM",
                        if (health.vramTotalMb != null) "${health.vramUsedMb ?: 0}/${health.vramTotalMb} MB" else "—",
                        SignalAmber,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "GPU temp",
                        health.gpuTemperatureCelsius?.let { String.format(Locale.US, "%.0f°C", it) } ?: "—",
                        SignalAmber,
                        Modifier.weight(1f)
                    )
                } else {
                    TelemetryMetricTile(
                        "Battery",
                        health.batteryPercent?.let { "$it%" } ?: "—",
                        if ((health.batteryPercent ?: 100) < 20) BroadcastCrimson else StudioEmerald,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "Temp",
                        health.temperatureCelsius?.let { String.format(Locale.US, "%.1f°C", it) } ?: "—",
                        if ((health.temperatureCelsius ?: 0f) > 42f) BroadcastCrimson else SignalAmber,
                        Modifier.weight(1f)
                    )
                    TelemetryMetricTile(
                        "Encoders",
                        "${health.availableEncoders.size} ready",
                        ElectricCyan,
                        Modifier.weight(1f)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Active encoder", telemetry.activeEncoder, StudioEmerald, Modifier.weight(1f))
                TelemetryMetricTile(
                    "Stream speed",
                    if (telemetry.currentBitrateKbps > 0f) String.format(Locale.US, "%.0f kbps", telemetry.currentBitrateKbps) else "Idle",
                    ElectricCyan,
                    Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    "Dropped frames",
                    telemetry.droppedFrames.toString(),
                    if (telemetry.droppedFrames > 0) BroadcastCrimson else StudioEmerald,
                    Modifier.weight(1f)
                )
            }
            OutlinedButton(
                onClick = { onNavigate(StudioDestination.PROCESSING_ENV, "diagnostics") },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Open Detailed Diagnostics")
            }
        }

        // Friendly Recent Activity Timeline
        StudioPanelCard {
            StudioSectionHeader(
                title = "Recent Activity",
                trailing = {
                    TextButton(onClick = { onNavigate(StudioDestination.SETTINGS, "history") }) {
                        Text("See all")
                    }
                }
            )
            if (recentLogs.isEmpty()) {
                Text(
                    "Everything is quiet so far. Setup a live stream, download a video, or adjust your sound to begin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recentLogs.take(4).forEach { log ->
                        val dotColor = when (log.level) {
                            "ERROR" -> BroadcastCrimson
                            "WARN" -> SignalAmber
                            else -> StudioEmerald
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = log.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${log.source} • ${formatTimestamp(log.timestampMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun StudioQuickTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
