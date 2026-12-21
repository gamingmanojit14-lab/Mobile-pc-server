package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.TermuxBridge
import com.example.model.EncoderPreference
import com.example.model.MicSource
import com.example.model.OperatingMode
import com.example.model.StreamPlatform
import com.example.model.TransferMethod
import com.example.ui.components.DownloadedMediaCard
import com.example.ui.components.ModeSwitcherBar
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.TermuxVerificationPanel
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun EngineManagerScreen(viewModel: StudioViewModel) {
    val context = LocalContext.current
    val builtInStatus by viewModel.builtInStatus.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        TermuxVerificationPanel(
            viewModel = viewModel,
            showFullScriptPreview = true
        )

        OutlinedButton(
            onClick = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("engine_battery_optimization_button")
        ) {
            Icon(Icons.Default.BatteryChargingFull, contentDescription = "Battery Optimization", modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Battery Optimization Settings (Recommended for Termux)")
        }

        StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "Android Built-in Engine",
                subtitle = "${builtInStatus.ffmpegPipelineVersion} • ${builtInStatus.cpuAbi.ifBlank { "Device ABI" }}",
                trailing = {
                    Icon(Icons.Default.Memory, contentDescription = null, tint = StudioEmerald)
                }
            )
            StatusLedBadge(
                label = if (builtInStatus.isReady) "READY (${builtInStatus.passedCheckCount}/${builtInStatus.totalCheckCount})" else "INIT NEEDED",
                color = if (builtInStatus.isReady) StudioEmerald else SignalAmber
            )
            Text(
                builtInStatus.diagnosticMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { viewModel.initializeOrVerifyBuiltInEngine() },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).height(44.dp).testTag("engine_builtin_verify")
                ) {
                    Text("Verify")
                }
                OutlinedButton(
                    onClick = { viewModel.updateBuiltInRuntime() },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).height(44.dp).testTag("engine_builtin_update")
                ) {
                    Text("Update")
                }
                OutlinedButton(
                    onClick = { viewModel.repairBuiltInRuntime() },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).height(44.dp).testTag("engine_builtin_repair")
                ) {
                    Text("Repair")
                }
            }
        }

        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "PC Processing Server Engine",
                subtitle = "Windows 10/11 • Linux • macOS FastAPI + FFmpeg + yt-dlp"
            )
            StatusLedBadge(
                label = if (pcStatus.connected) "CONNECTED: ${pcStatus.hostname}" else "NOT CONNECTED",
                color = if (pcStatus.connected) StudioEmerald else SignalAmber
            )
            Text(
                "Start the temporary LAN PC Installer Portal in Environments / Remote PC or run `python run_server.py` on your desktop computer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
fun HistoryScreen(viewModel: StudioViewModel) {
    val logs by viewModel.recentLogs.collectAsStateWithLifecycle()
    val tasks by viewModel.localTasks.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadHistory.collectAsStateWithLifecycle()
    val recordings by viewModel.recordingHistory.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Logs (${logs.size})") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Tasks (${tasks.size})") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Media (${downloads.size + recordings.size})") })
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (selectedTab) {
                0 -> {
                    StudioPanelCard {
                        StudioSectionHeader(
                            title = "Studio Engine Logs",
                            subtitle = "Stream keys and auth tokens are never written to logs",
                            trailing = {
                                OutlinedButton(onClick = { viewModel.clearLogs() }) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Clear")
                                }
                            }
                        )
                        if (logs.isEmpty()) {
                            Text("No logs captured yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            logs.forEach { log ->
                                val c = when (log.level) {
                                    "ERROR" -> BroadcastCrimson
                                    "WARN" -> SignalAmber
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(
                                    "[${formatTimestamp(log.timestampMs)}] [${log.level}] [${log.source}] ${log.message}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c
                                )
                            }
                        }
                    }
                }

                1 -> {
                    if (tasks.isEmpty()) {
                        StudioPanelCard { Text("No task history yet.", style = MaterialTheme.typography.bodySmall) }
                    } else {
                        tasks.forEach { t ->
                            StudioPanelCard {
                                Text(t.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${t.taskType} • ${t.engineDevice} • ${t.status} • ${formatTimestamp(t.startTimeMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricCyan
                                )
                                if (!t.errorDetails.isNullOrBlank()) {
                                    Text(t.errorDetails, style = MaterialTheme.typography.labelSmall, color = BroadcastCrimson)
                                }
                            }
                        }
                    }
                }

                else -> {
                    StudioPanelCard {
                        StudioSectionHeader(
                            title = "Downloads (${downloads.size})",
                            subtitle = "Tap any completed item to open in LoopCast Player"
                        )
                        if (downloads.isEmpty()) {
                            Text("No downloads recorded.", style = MaterialTheme.typography.bodySmall)
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                downloads.forEach { d ->
                                    DownloadedMediaCard(
                                        entry = d,
                                        onPlay = { viewModel.openInAppPlayer(it) },
                                        onExportToSaf = { id, uri -> viewModel.exportDownloadedMediaToSaf(id, uri) },
                                        onExportToGallery = { id -> viewModel.exportDownloadedMediaToGallery(id) },
                                        onRename = { id, newTitle -> viewModel.renameDownloadedMedia(id, newTitle) },
                                        onDelete = { id -> viewModel.deleteDownloadedMedia(id) },
                                        onMoveToVault = { id -> viewModel.requestMoveToVault(id) }
                                    )
                                }
                            }
                        }
                    }
                    StudioPanelCard {
                        StudioSectionHeader(title = "Recordings (${recordings.size})")
                        if (recordings.isEmpty()) Text("No recordings saved.", style = MaterialTheme.typography.bodySmall)
                        recordings.forEach { r ->
                            Text("• ${r.fileName} [${r.format.uppercase()}] (${r.engineDevice})", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: StudioViewModel,
    onOpenSetupWizard: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let { viewModel.exportConfigToUri(it) } }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { viewModel.importConfigFromUri(it) } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. General Settings
        StudioPanelCard {
            StudioSectionHeader(title = "General", subtitle = "Theme, default mode, and notifications")
            ModeSwitcherBar(
                currentMode = settings.operatingMode,
                onSelectMode = { viewModel.setOperatingMode(it) }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Dark Broadcast Studio Theme", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = settings.darkTheme, onCheckedChange = { d -> viewModel.updateSettings { it.copy(darkTheme = d) } })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Foreground & Recovery Notifications", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = settings.notificationsEnabled, onCheckedChange = { n -> viewModel.updateSettings { it.copy(notificationsEnabled = n) } })
            }
            OutlinedButton(
                onClick = onOpenSetupWizard,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_rerun_wizard")
            ) {
                Text("Re-Run First-Time Setup Wizard")
            }
        }

        // 2. Streaming Defaults
        StudioPanelCard {
            StudioSectionHeader(title = "Streaming Defaults")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("1920x1080", "1280x720", "854x480").forEach { res ->
                    FilterChip(
                        selected = settings.defaultResolution == res,
                        onClick = { viewModel.updateSettings { it.copy(defaultResolution = res) } },
                        label = { Text(res) }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(24, 30, 60).forEach { fps ->
                    FilterChip(
                        selected = settings.defaultFps == fps,
                        onClick = { viewModel.updateSettings { it.copy(defaultFps = fps) } },
                        label = { Text("$fps FPS") }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EncoderPreference.entries.forEach { enc ->
                    FilterChip(
                        selected = settings.defaultEncoder == enc,
                        onClick = { viewModel.updateSettings { it.copy(defaultEncoder = enc) } },
                        label = { Text(enc.label) }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StreamPlatform.entries.forEach { plat ->
                    FilterChip(
                        selected = settings.defaultPlatform == plat,
                        onClick = { viewModel.updateSettings { it.copy(defaultPlatform = plat) } },
                        label = { Text(plat.label) }
                    )
                }
            }
        }

        // 3. Audio Defaults
        StudioPanelCard {
            StudioSectionHeader(title = "Audio Defaults")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MicSource.entries.forEach { src ->
                    FilterChip(
                        selected = settings.defaultMicSource == src,
                        onClick = { viewModel.updateSettings { it.copy(defaultMicSource = src) } },
                        label = { Text(src.label) }
                    )
                }
            }
            Text("Default Video Volume: ${(settings.defaultVideoVolume * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
            Slider(
                value = settings.defaultVideoVolume,
                onValueChange = { v -> viewModel.updateSettings { it.copy(defaultVideoVolume = v) } },
                valueRange = 0f..2f
            )
            Text("Default Mic Volume: ${(settings.defaultMicVolume * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
            Slider(
                value = settings.defaultMicVolume,
                onValueChange = { v -> viewModel.updateSettings { it.copy(defaultMicVolume = v) } },
                valueRange = 0f..2f
            )
        }

        // 4. Isolated Runtime Profiles (Termux / Built-in / PC Server)
        StudioPanelCard {
            StudioSectionHeader(
                title = "Termux Workspace (Mode 1 Protected)",
                subtitle = "Preserved independently of Built-in Engine & PC Server"
            )
            OutlinedTextField(
                value = settings.termuxWorkDir,
                onValueChange = { dir -> viewModel.updateSettings { it.copy(termuxWorkDir = dir) } },
                label = { Text("Termux Workspace Path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("Concurrent Download Limit: ${settings.concurrentDownloads}", style = MaterialTheme.typography.labelSmall)
            Slider(
                value = settings.concurrentDownloads.toFloat(),
                onValueChange = { c -> viewModel.updateSettings { it.copy(concurrentDownloads = c.toInt().coerceIn(1, 5)) } },
                valueRange = 1f..5f
            )
        }

        StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.35f)) {
            StudioSectionHeader(
                title = "Built-in Engine Profile (Mode 2)",
                subtitle = "Isolated app-private runtime preferences"
            )
            val bi = settings.builtInProfile
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-Initialize on Mode Activation", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = bi.autoInitOnFirstLaunch,
                    onCheckedChange = { v -> viewModel.updateBuiltInProfile { it.copy(autoInitOnFirstLaunch = v) } }
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Hardware Video Acceleration", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = bi.hardwareAccelEnabled,
                    onCheckedChange = { v -> viewModel.updateBuiltInProfile { it.copy(hardwareAccelEnabled = v) } }
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("2160p", "1080p", "720p", "480p").forEach { res ->
                    FilterChip(
                        selected = bi.preferredResolution == res,
                        onClick = { viewModel.updateBuiltInProfile { it.copy(preferredResolution = res) } },
                        label = { Text(res) }
                    )
                }
            }
        }

        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.35f)) {
            StudioSectionHeader(
                title = "PC Server Profile (Mode 3)",
                subtitle = "Connection security & LAN transfer defaults"
            )
            val pcProf = settings.pcServerProfile
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Require PC-Side Connection Approval", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = pcProf.requirePcApproval,
                    onCheckedChange = { v -> viewModel.updatePcServerProfile { it.copy(requirePcApproval = v) } }
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Prefer TLS (HTTPS / WSS)", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = pcProf.useTls,
                    onCheckedChange = { v -> viewModel.updatePcServerProfile { it.copy(useTls = v) } }
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TransferMethod.entries.forEach { method ->
                    FilterChip(
                        selected = pcProf.preferredTransferMethod == method,
                        onClick = { viewModel.updatePcServerProfile { it.copy(preferredTransferMethod = method) } },
                        label = { Text(method.label.substringBefore(" (")) }
                    )
                }
            }
        }

        // 5. Automatic Error Recovery Policy
        StudioPanelCard {
            StudioSectionHeader(
                title = "Automatic Error Recovery",
                subtitle = "Bounded exponential backoff prevents uncontrolled restart loops"
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Enable Safe Auto-Recovery", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = settings.recoveryPolicy.enabled,
                    onCheckedChange = { en -> viewModel.updateSettings { it.copy(recoveryPolicy = it.recoveryPolicy.copy(enabled = en)) } }
                )
            }
            Text(
                "Max Retries: ${settings.recoveryPolicy.maxRetries} • Initial Backoff: ${settings.recoveryPolicy.initialBackoffSec}s",
                style = MaterialTheme.typography.labelSmall,
                color = ElectricCyan
            )
            Slider(
                value = settings.recoveryPolicy.maxRetries.toFloat(),
                onValueChange = { r -> viewModel.updateSettings { it.copy(recoveryPolicy = it.recoveryPolicy.copy(maxRetries = r.toInt().coerceIn(1, 6))) } },
                valueRange = 1f..6f
            )
        }

        // 6. Portable Configuration Export / Import
        StudioPanelCard {
            StudioSectionHeader(
                title = "Portable Configuration Backup",
                subtitle = "Export/import profiles, playlists & presets as JSON (secrets safely excluded)"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { exportLauncher.launch("loopcast_studio_config.json") },
                    modifier = Modifier.weight(1f).height(48.dp).testTag("settings_export_config")
                ) {
                    Icon(Icons.Default.FileUpload, contentDescription = "Export JSON", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export JSON")
                }
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                    modifier = Modifier.weight(1f).height(48.dp).testTag("settings_import_config")
                ) {
                    Icon(Icons.Default.FileDownload, contentDescription = "Import JSON", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import JSON")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
