package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.PcDiscoveryClient
import com.example.model.PairApprovalState
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.TelemetryMetricTile
import com.example.ui.components.formatBytes
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskManagerScreen(viewModel: StudioViewModel) {
    val localTasks by viewModel.localTasks.collectAsStateWithLifecycle()
    val remoteTasks by viewModel.remoteTasks.collectAsStateWithLifecycle()
    val schedules by viewModel.schedules.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val profiles by viewModel.streamProfiles.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showCreateSchedule by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Active & Tasks (${localTasks.size + remoteTasks.size})") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Scheduler (${schedules.size})") })
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (selectedTab == 0) {
                StudioPanelCard {
                    StudioSectionHeader(
                        title = "PC Server Owned Tasks",
                        subtitle = "Persistent tasks owned by PC Server (survive phone disconnect)",
                        trailing = {
                            OutlinedButton(onClick = { viewModel.refreshPcServerInfo() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh PC tasks", modifier = Modifier.size(16.dp))
                            }
                        }
                    )
                    if (remoteTasks.isEmpty()) {
                        Text("No remote PC tasks reported.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        remoteTasks.forEach { task ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(task.summary, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "ID: ${task.taskId} • ${task.taskType} • PC ENGINE",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ElectricCyan
                                            )
                                        }
                                        StatusLedBadge(
                                            label = task.status,
                                            color = when (task.status.uppercase()) {
                                                "RUNNING" -> StudioEmerald
                                                "FAILED" -> BroadcastCrimson
                                                else -> SignalAmber
                                            }
                                        )
                                        if (task.status.uppercase() in listOf("QUEUED", "STARTING", "RUNNING")) {
                                            IconButton(onClick = { viewModel.cancelStudioTask(task.taskId, "MOBILE_PLUS_PC") }) {
                                                Icon(Icons.Default.Cancel, contentDescription = "Cancel PC task", tint = BroadcastCrimson)
                                            }
                                        }
                                    }
                                    if (task.progress in 0.01f..0.99f) {
                                        LinearProgressIndicator(progress = { task.progress }, modifier = Modifier.fillMaxWidth())
                                    }
                                    if (!task.error.isNullOrBlank()) {
                                        Text(task.error, style = MaterialTheme.typography.labelSmall, color = BroadcastCrimson)
                                    }
                                }
                            }
                        }
                    }
                }

                StudioPanelCard {
                    StudioSectionHeader(
                        title = "Android Controller & Mobile Tasks",
                        subtitle = "Persisted in Room Database",
                        trailing = {
                            TextButton(onClick = { viewModel.clearFinishedTasks() }) { Text("Clear Done") }
                        }
                    )
                    if (localTasks.isEmpty()) {
                        Text("No tasks recorded yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        localTasks.take(25).forEach { task ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(task.title, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "${task.taskId} • ${task.engineDevice} • ${task.taskType} • ${formatTimestamp(task.lastUpdateMs)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        StatusLedBadge(
                                            label = task.status,
                                            color = when (task.status) {
                                                "RUNNING", "COMPLETED" -> StudioEmerald
                                                "FAILED" -> BroadcastCrimson
                                                else -> SignalAmber
                                            }
                                        )
                                        if (task.status in listOf("QUEUED", "STARTING", "RUNNING", "RECOVERING")) {
                                            IconButton(onClick = { viewModel.cancelStudioTask(task.taskId, task.engineDevice) }) {
                                                Icon(Icons.Default.Cancel, contentDescription = "Cancel task", tint = BroadcastCrimson)
                                            }
                                        }
                                    }
                                    if (!task.errorDetails.isNullOrBlank()) {
                                        Text(task.errorDetails, style = MaterialTheme.typography.labelSmall, color = BroadcastCrimson)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Smart Streaming Scheduler Tab
                StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
                    StudioSectionHeader(
                        title = "Smart Streaming Scheduler",
                        subtitle = "Active target: ${settings.operatingMode.label}",
                        trailing = {
                            Button(
                                onClick = { showCreateSchedule = true },
                                modifier = Modifier.testTag("add_schedule_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Add schedule", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Schedule")
                            }
                        }
                    )
                    Text(
                        "Platform note: PC Mode schedules run natively on the PC Server even when your phone sleeps. Android Termux and Built-in Engine schedules use WorkManager + Foreground Service.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (schedules.isEmpty()) {
                    StudioPanelCard {
                        Text("No scheduled broadcasts or recordings configured yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    schedules.forEach { sched ->
                        StudioPanelCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(sched.title, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${sched.actionType} • ${sched.targetEngine} • ${sched.durationMinutes}m • ${sched.recurrence}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ElectricCyan
                                    )
                                }
                                Switch(checked = sched.enabled, onCheckedChange = { viewModel.toggleSchedule(sched) })
                                IconButton(onClick = { viewModel.deleteSchedule(sched) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete schedule", tint = BroadcastCrimson)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showCreateSchedule) {
        var title by remember { mutableStateOf("Scheduled Broadcast") }
        var actionType by remember { mutableStateOf("STREAM_START") }
        var delayMinutes by remember { mutableStateOf("15") }
        var durationMinutes by remember { mutableStateOf("60") }
        var recurrence by remember { mutableStateOf("ONCE") }
        var recordStream by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showCreateSchedule = false },
            title = { Text("New Scheduled Job") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Schedule Name") }, singleLine = true)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("STREAM_START", "PLAYLIST_START", "RECORDING_START", "STREAM_STOP").forEach { act ->
                            FilterChip(selected = actionType == act, onClick = { actionType = act }, label = { Text(act) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = delayMinutes, onValueChange = { delayMinutes = it.filter(Char::isDigit) }, label = { Text("Start in (min)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = durationMinutes, onValueChange = { durationMinutes = it.filter(Char::isDigit) }, label = { Text("Duration (min)") }, modifier = Modifier.weight(1f))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ONCE", "DAILY", "WEEKLY").forEach { rec ->
                            FilterChip(selected = recurrence == rec, onClick = { recurrence = rec }, label = { Text(rec) })
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Record Stream", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = recordStream, onCheckedChange = { recordStream = it })
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createSchedule(
                        title = title,
                        actionType = actionType,
                        playlistId = playlists.firstOrNull()?.id,
                        profileId = profiles.firstOrNull()?.id,
                        delayMinutesFromNow = delayMinutes.toIntOrNull() ?: 15,
                        durationMinutes = durationMinutes.toIntOrNull() ?: 60,
                        recurrence = recurrence,
                        recordStream = recordStream
                    )
                    showCreateSchedule = false
                }) { Text("Save Schedule") }
            },
            dismissButton = { TextButton(onClick = { showCreateSchedule = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun RemotePcScreen(viewModel: StudioViewModel) {
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val installerStatus by viewModel.pcInstallerStatus.collectAsStateWithLifecycle()
    val pairingApprovalState by viewModel.pcPairingApprovalState.collectAsStateWithLifecycle()
    val pairingApprovalMessage by viewModel.pcPairingApprovalMessage.collectAsStateWithLifecycle()
    val discovered by viewModel.discoveredPcs.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanningPcs.collectAsStateWithLifecycle()
    val pairedPcs by viewModel.pairedPcs.collectAsStateWithLifecycle()
    val pcMedia by viewModel.pcMediaFiles.collectAsStateWithLifecycle()
    val pcLogs by viewModel.pcLogs.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var ipInput by remember { mutableStateOf("192.168.1.") }
    var portInput by remember { mutableStateOf("8765") }
    var pairingCode by remember { mutableStateOf("") }
    var qrPayload by remember { mutableStateOf("") }
    var useTls by remember { mutableStateOf(false) }
    var confirmStopServer by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Live PC Connection & Hardware Overview
        StudioPanelCard(accentBorder = if (pcStatus.connected) StudioEmerald else ElectricCyan.copy(alpha = 0.4f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        if (pcStatus.connected) pcStatus.hostname else "Remote PC Server",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        if (pcStatus.connected) "${pcStatus.ipAddress}:${pcStatus.port} • ${pcStatus.serverState}"
                        else "Not connected — pair a LoopCast PC Server on local Wi-Fi",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (pcStatus.connected) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusLedBadge(
                    label = if (pcStatus.connected) "AUTHENTICATED" else "OFFLINE",
                    color = if (pcStatus.connected) StudioEmerald else SignalAmber
                )
            }

            if (pcStatus.connected) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    TelemetryMetricTile("FFmpeg", pcStatus.ffmpegVersion.take(14), ElectricCyan, Modifier.weight(1f))
                    TelemetryMetricTile("yt-dlp", pcStatus.ytdlpVersion.take(14), ElectricCyan, Modifier.weight(1f))
                    TelemetryMetricTile("Active Jobs", pcStatus.activeJobCount.toString(), StudioEmerald, Modifier.weight(1f))
                }
                Text("CPU: ${pcStatus.cpuInfo}", style = MaterialTheme.typography.bodySmall)
                Text("GPU: ${pcStatus.gpuInfo}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Verified Encoders: ${pcStatus.availableEncoders.joinToString(", ").ifEmpty { "libx264 (CPU)" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                Text("PC Media Folder: ${pcStatus.mediaDirectory}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { viewModel.refreshPcServerInfo() }, modifier = Modifier.weight(1f).height(48.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh PC", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sync")
                    }
                    OutlinedButton(onClick = { viewModel.disconnectPcKeepRunning() }, modifier = Modifier.weight(1f).height(48.dp)) {
                        Icon(Icons.Default.LinkOff, contentDescription = "Disconnect", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { viewModel.restartRemotePcServer() }, modifier = Modifier.weight(1f).height(48.dp)) {
                        Icon(Icons.Default.RestartAlt, contentDescription = "Restart Server", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restart PC Server")
                    }
                    Button(
                        onClick = { confirmStopServer = true },
                        colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Default.PowerSettingsNew, contentDescription = "Stop Server", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop Server")
                    }
                }
            }
        }

        // Discovery, QR & Manual Pairing
        StudioPanelCard {
            StudioSectionHeader(
                title = "Discover & Pair PC Server",
                subtitle = "Authenticated local Wi-Fi pairing (never exposes public interfaces)",
                trailing = {
                    OutlinedButton(
                        onClick = { viewModel.scanForPcServers() },
                        enabled = !isScanning,
                        modifier = Modifier.testTag("remote_pc_scan_button")
                    ) {
                        Icon(Icons.Default.Router, contentDescription = "Discover LAN PC", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isScanning) "Scanning" else "Discover")
                    }
                }
            )

            discovered.forEach { srv ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ElectricCyan.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            ipInput = srv.ipAddress
                            portInput = srv.port.toString()
                            useTls = srv.useTls
                        }
                ) {
                    Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${srv.hostname} (${srv.discoveredVia})", style = MaterialTheme.typography.titleSmall)
                        Text("${srv.ipAddress}:${srv.port}", style = MaterialTheme.typography.labelMedium, color = ElectricCyan)
                    }
                }
            }

            OutlinedTextField(
                value = qrPayload,
                onValueChange = {
                    qrPayload = it
                    PcDiscoveryClient.parsePairingQrPayload(it)?.let { p ->
                        ipInput = p.ipAddress
                        portInput = p.port.toString()
                        pairingCode = p.pairingCode
                        useTls = p.useTls
                    }
                },
                label = { Text("QR Pairing Payload (from PC Dashboard)") },
                placeholder = { Text("loopcast://pair?ip=192.168.1.50&port=8765&code=123456") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = ipInput, onValueChange = { ipInput = it }, label = { Text("LAN IP Address") }, singleLine = true, modifier = Modifier.weight(1.6f))
                OutlinedTextField(value = portInput, onValueChange = { portInput = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.weight(0.9f))
            }
            OutlinedTextField(
                value = pairingCode,
                onValueChange = { pairingCode = it },
                label = { Text("6-Digit Pairing Code") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Use TLS (HTTPS / WSS)", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = useTls, onCheckedChange = { useTls = it })
            }
            Button(
                onClick = {
                    viewModel.pairAndConnectPc(ipInput.trim(), portInput.toIntOrNull() ?: 8765, useTls, pairingCode.trim())
                },
                enabled = !isBusy && ipInput.isNotBlank() && pairingCode.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("remote_pc_pair_button")
            ) {
                Text(
                    when {
                        pairingApprovalState == PairApprovalState.PENDING_APPROVAL -> "Waiting PC Approval..."
                        isBusy -> "Pairing..."
                        else -> "Pair & Connect PC"
                    }
                )
            }
            pairingApprovalMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (pairingApprovalState == PairApprovalState.REJECTED) BroadcastCrimson else SignalAmber
                )
            }
        }

        // LAN PC Installer HTTP Delivery Portal
        StudioPanelCard(accentBorder = if (installerStatus.running) StudioEmerald.copy(alpha = 0.6f) else null) {
            StudioSectionHeader(
                title = "PC Installer LAN HTTP Portal",
                subtitle = "Deliver pc-server installer directly from Android over LAN",
                trailing = {
                    StatusLedBadge(
                        label = if (installerStatus.running) "SERVING" else "OFFLINE",
                        color = if (installerStatus.running) StudioEmerald else SignalAmber
                    )
                }
            )
            if (installerStatus.running) {
                Text(
                    "URL: ${installerStatus.baseUrl}\nPIN: ${installerStatus.sessionPin} • Downloads served: ${installerStatus.activeDownloadsServed}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = ElectricCyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(installerStatus.baseUrl)) },
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) { Text("Copy Portal URL") }
                    Button(
                        onClick = { viewModel.stopPcInstallerServer() },
                        colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                        modifier = Modifier.weight(1f).height(44.dp).testTag("remote_pc_stop_installer")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop Installer Portal", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop Portal")
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { viewModel.startPcInstallerServer() },
                    modifier = Modifier.fillMaxWidth().height(46.dp).testTag("remote_pc_start_installer")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Start Installer Portal", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Start PC Installer HTTP Portal")
                }
            }
        }

        // Saved Trusted PC Devices
        StudioPanelCard {
            StudioSectionHeader(title = "Saved Trusted PCs (${pairedPcs.size})", subtitle = "Auth tokens stored encrypted in AndroidKeyStore")
            if (pairedPcs.isEmpty()) {
                Text("No paired PCs saved yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                pairedPcs.forEach { pc ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(pc.hostname, style = MaterialTheme.typography.titleSmall)
                                Text("${pc.ipAddress}:${pc.port} • ${pc.gpuInfo}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedButton(onClick = { viewModel.connectSavedPc(pc) }) { Text("Connect") }
                            IconButton(onClick = { viewModel.revokeAndRemovePc(pc) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Revoke & remove PC", tint = BroadcastCrimson)
                            }
                        }
                    }
                }
            }
        }

        // PC Media Folder Browser & Logs
        if (pcStatus.connected) {
            StudioPanelCard {
                StudioSectionHeader(title = "PC Media Folder (${pcMedia.size})")
                if (pcMedia.isEmpty()) {
                    Text("PC media folder is empty. Upload videos from Playlists -> PC Transfer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    pcMedia.take(15).forEach { file ->
                        Text(
                            "• ${file.relativePath} (${formatBytes(file.sizeBytes)})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            StudioPanelCard {
                StudioSectionHeader(title = "PC Server Logs (${pcLogs.size})")
                if (pcLogs.isEmpty()) {
                    Text("Tap Sync above to fetch live PC Server logs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    pcLogs.takeLast(15).reversed().forEach { line ->
                        Text(
                            "[${line.level}] [${line.source}] ${line.message}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (line.level == "ERROR") BroadcastCrimson else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (confirmStopServer) {
        AlertDialog(
            onDismissRequest = { confirmStopServer = false },
            title = { Text("Authorize PC Server Shutdown?") },
            text = { Text("Stopping the remote PC Server will terminate active PC streaming and download processes. Continue?") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmStopServer = false
                        viewModel.stopRemotePcServer()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson)
                ) { Text("Stop PC Server") }
            },
            dismissButton = { TextButton(onClick = { confirmStopServer = false }) { Text("Cancel") } }
        )
    }
}
