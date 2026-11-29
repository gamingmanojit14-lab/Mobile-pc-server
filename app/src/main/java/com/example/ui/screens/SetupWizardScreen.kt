package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.PcDiscoveryClient
import com.example.model.DiagnosticCheckState
import com.example.model.OperatingMode
import com.example.model.PairApprovalState
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.TermuxVerificationPanel
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun SetupWizardScreen(
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier
) {
    val termuxStatus by viewModel.termuxStatus.collectAsStateWithLifecycle()
    val builtInStatus by viewModel.builtInStatus.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val installerStatus by viewModel.pcInstallerStatus.collectAsStateWithLifecycle()
    val pairingApprovalState by viewModel.pcPairingApprovalState.collectAsStateWithLifecycle()
    val pairingApprovalMessage by viewModel.pcPairingApprovalMessage.collectAsStateWithLifecycle()
    val discoveredPcs by viewModel.discoveredPcs.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanningPcs.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()

    var step by remember { mutableIntStateOf(0) }
    var selectedMode by remember { mutableStateOf(OperatingMode.MOBILE_ONLY) }

    var pcIp by remember { mutableStateOf("192.168.1.") }
    var pcPort by remember { mutableStateOf("8765") }
    var pairingCode by remember { mutableStateOf("") }
    var qrInput by remember { mutableStateOf("") }
    var useTls by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0A101D), MaterialTheme.colorScheme.background)
                )
            ),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Step indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SETUP WIZARD • STEP ${step + 1} / 4",
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricCyan
                )
                StatusLedBadge(
                    label = selectedMode.shortLabel,
                    color = when (selectedMode) {
                        OperatingMode.MOBILE_ONLY -> SignalAmber
                        OperatingMode.BUILT_IN_ANDROID -> StudioEmerald
                        OperatingMode.MOBILE_PLUS_PC -> ElectricCyan
                    }
                )
            }

            when (step) {
                0 -> {
                    // Screen 1: Welcome
                    Spacer(Modifier.height(12.dp))
                    StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
                        StatusLedBadge(label = "THREE-MODE BROADCAST ENGINE", color = BroadcastCrimson)
                        Text(
                            text = "LoopCast Studio",
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Professional Streaming & Media Processing Platform.",
                            style = MaterialTheme.typography.titleMedium,
                            color = ElectricCyan
                        )
                        Text(
                            text = "Run continuous RTMP/RTMPS video loops, playlist automation, independent video + microphone mixing, stream recording, batch conversion, and downloads via Termux, our self-contained Built-in Android Engine, or your local PC Server.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { step = 1 },
                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("wizard_welcome_continue")
                        ) {
                            Text("Begin Configuration")
                        }
                    }
                }

                1 -> {
                    // Screen 2: Select Operating Mode
                    Text(
                        text = "Select Operating Mode",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "You can start with only your smartphone and connect a computer later in Settings without losing playlists or profiles.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    ModeChoiceCard(
                        title = "Option A: Android + Termux (Existing)",
                        description = "Use the established Termux workstation for streaming, conversion, and yt-dlp downloads.",
                        detail = "Powered by Termux RUN_COMMAND + FFmpeg + Python + yt-dlp.",
                        icon = Icons.Default.PhoneAndroid,
                        accent = SignalAmber,
                        selected = selectedMode == OperatingMode.MOBILE_ONLY,
                        testTag = "wizard_mode_mobile",
                        onClick = { selectedMode = OperatingMode.MOBILE_ONLY }
                    )

                    ModeChoiceCard(
                        title = "Option B: Android Built-in Engine",
                        description = "Zero-Termux self-contained Android processing environment in app-private storage.",
                        detail = "Auto-initialized Media3 / MediaCodec + internal downloader pipeline.",
                        icon = Icons.Default.Memory,
                        accent = StudioEmerald,
                        selected = selectedMode == OperatingMode.BUILT_IN_ANDROID,
                        testTag = "wizard_mode_builtin",
                        onClick = { selectedMode = OperatingMode.BUILT_IN_ANDROID }
                    )

                    ModeChoiceCard(
                        title = "Option C: Android + PC Server",
                        description = "Connect your computer via LAN installer + 6-digit approval to use desktop CPU/GPU.",
                        detail = "Supports NVENC / QSV / AMF, PC-side approval, and live progress sync.",
                        icon = Icons.Default.Computer,
                        accent = ElectricCyan,
                        selected = selectedMode == OperatingMode.MOBILE_PLUS_PC,
                        testTag = "wizard_mode_pc",
                        onClick = { selectedMode = OperatingMode.MOBILE_PLUS_PC }
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { step = 0 },
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) { Text("Back") }
                        Button(
                            onClick = {
                                step = 2
                                when (selectedMode) {
                                    OperatingMode.MOBILE_ONLY ->
                                        viewModel.refreshTermuxStatusOnResume(autoVerifyIfNewlyGranted = false)
                                    OperatingMode.BUILT_IN_ANDROID ->
                                        viewModel.initializeOrVerifyBuiltInEngine()
                                    OperatingMode.MOBILE_PLUS_PC ->
                                        viewModel.scanForPcServers()
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("wizard_mode_next")
                        ) { Text("Configure Engine") }
                    }
                }

                2 -> {
                    // Screen 3: Engine Setup (Real Checks)
                    if (selectedMode == OperatingMode.MOBILE_ONLY) {
                        Text("Mobile Processing Engine Setup", style = MaterialTheme.typography.headlineMedium)
                        TermuxVerificationPanel(
                            viewModel = viewModel,
                            showFullScriptPreview = false
                        )
                    } else if (selectedMode == OperatingMode.BUILT_IN_ANDROID) {
                        Text("Android Built-in Engine Setup", style = MaterialTheme.typography.headlineMedium)
                        StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.6f)) {
                            StatusLedBadge(
                                label = if (builtInStatus.isReady) "VERIFIED READY (${builtInStatus.passedCheckCount}/${builtInStatus.totalCheckCount})" else "INITIALIZING",
                                color = if (builtInStatus.isReady) StudioEmerald else SignalAmber
                            )
                            Text(
                                builtInStatus.diagnosticMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Pipeline: ${builtInStatus.ffmpegPipelineVersion} • ABI: ${builtInStatus.cpuAbi.ifBlank { "Detecting..." }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan
                            )
                            builtInStatus.checks.forEach { chk ->
                                CheckRow(
                                    label = chk.title,
                                    passed = chk.state == DiagnosticCheckState.VERIFIED,
                                    detail = chk.detail.take(28)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = { viewModel.initializeOrVerifyBuiltInEngine() },
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("wizard_builtin_init")
                                ) {
                                    Text("Initialize & Verify")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.repairBuiltInRuntime() },
                                    modifier = Modifier.height(48.dp).testTag("wizard_builtin_repair")
                                ) {
                                    Text("Repair")
                                }
                            }
                        }
                    } else {
                        Text("PC Processing Server Setup", style = MaterialTheme.typography.headlineMedium)
                        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.45f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("1. Install PC Server from Phone (Optional)", style = MaterialTheme.typography.titleSmall)
                                StatusLedBadge(
                                    label = if (installerStatus.running) "PORTAL ON" else "OFF",
                                    color = if (installerStatus.running) StudioEmerald else SignalAmber
                                )
                            }
                            if (installerStatus.running) {
                                Text(
                                    "Open on PC: ${installerStatus.baseUrl} • PIN: ${installerStatus.sessionPin}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = ElectricCyan
                                )
                                OutlinedButton(
                                    onClick = { viewModel.stopPcInstallerServer() },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Stop LAN Installer Portal") }
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.startPcInstallerServer() },
                                    modifier = Modifier.fillMaxWidth().testTag("wizard_start_pc_installer")
                                ) { Text("Start LAN PC Installer Portal") }
                            }
                        }
                        StudioPanelCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Local Wi-Fi Discovery", style = MaterialTheme.typography.titleMedium)
                                OutlinedButton(
                                    onClick = { viewModel.scanForPcServers() },
                                    enabled = !isScanning,
                                    modifier = Modifier.testTag("wizard_scan_pc")
                                ) {
                                    Icon(Icons.Default.Router, contentDescription = "Scan LAN", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isScanning) "Scanning..." else "Scan LAN")
                                }
                            }
                            if (discoveredPcs.isEmpty()) {
                                Text(
                                    "No LoopCast PC Server auto-discovered yet. Start `run_server.py` on your PC or enter the IP/QR payload below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                discoveredPcs.forEach { srv ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                pcIp = srv.ipAddress
                                                pcPort = srv.port.toString()
                                                useTls = srv.useTls
                                            },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(srv.hostname, style = MaterialTheme.typography.titleSmall)
                                            Text("${srv.ipAddress}:${srv.port}", style = MaterialTheme.typography.labelMedium, color = ElectricCyan)
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = qrInput,
                                onValueChange = {
                                    qrInput = it
                                    PcDiscoveryClient.parsePairingQrPayload(it)?.let { parsed ->
                                        pcIp = parsed.ipAddress
                                        pcPort = parsed.port.toString()
                                        pairingCode = parsed.pairingCode
                                        useTls = parsed.useTls
                                    }
                                },
                                label = { Text("Paste QR Pairing URI (optional)") },
                                placeholder = { Text("loopcast://pair?ip=192.168.1.50&port=8765&code=123456") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = pcIp,
                                    onValueChange = { pcIp = it },
                                    label = { Text("PC LAN IP") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1.6f)
                                )
                                OutlinedTextField(
                                    value = pcPort,
                                    onValueChange = { pcPort = it.filter(Char::isDigit) },
                                    label = { Text("Port") },
                                    singleLine = true,
                                    modifier = Modifier.weight(0.9f)
                                )
                            }

                            OutlinedTextField(
                                value = pairingCode,
                                onValueChange = { pairingCode = it },
                                label = { Text("6-Digit Pairing Code (from PC Dashboard)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Use HTTPS / WSS (TLS)", style = MaterialTheme.typography.bodyMedium)
                                Switch(checked = useTls, onCheckedChange = { useTls = it })
                            }

                            Button(
                                onClick = {
                                    viewModel.pairAndConnectPc(
                                        host = pcIp.trim(),
                                        port = pcPort.toIntOrNull() ?: 8765,
                                        useTls = useTls,
                                        pairingCode = pairingCode.trim()
                                    )
                                },
                                enabled = !isBusy && pcIp.isNotBlank() && pairingCode.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("wizard_pair_pc_button")
                            ) {
                                Text(
                                    when {
                                        pairingApprovalState == PairApprovalState.PENDING_APPROVAL -> "Waiting PC Approval..."
                                        isBusy -> "Authenticating..."
                                        else -> "Pair & Verify PC Server"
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

                            CheckRow("PC Server Reachable", pcStatus.connected, pcStatus.serverState)
                            CheckRow("Authenticated Session", pcStatus.authenticated, if (pcStatus.authenticated) pcStatus.hostname else "Not paired")
                            CheckRow("PC FFmpeg & Encoders", pcStatus.availableEncoders.isNotEmpty(), pcStatus.availableEncoders.joinToString(", ").ifEmpty { "Pending check" })
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { step = 1 }, modifier = Modifier.weight(1f).height(48.dp)) { Text("Back") }
                        Button(
                            onClick = { step = 3 },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("wizard_view_results")
                        ) { Text("Review Results") }
                    }
                }

                else -> {
                    // Screen 4: Actual Configuration Results (Never falsely claims success!)
                    val checksPassed = when (selectedMode) {
                        OperatingMode.MOBILE_ONLY -> termuxStatus.isFullyReady
                        OperatingMode.BUILT_IN_ANDROID -> builtInStatus.isReady
                        OperatingMode.MOBILE_PLUS_PC -> pcStatus.connected && pcStatus.authenticated
                    }
                    val hasHardFailure = when (selectedMode) {
                        OperatingMode.MOBILE_ONLY -> termuxStatus.checks.any { it.state == DiagnosticCheckState.FAILED }
                        OperatingMode.BUILT_IN_ANDROID -> builtInStatus.checks.any { it.state == DiagnosticCheckState.FAILED }
                        OperatingMode.MOBILE_PLUS_PC -> false
                    }
                    val accentColor = when {
                        checksPassed -> StudioEmerald
                        hasHardFailure -> BroadcastCrimson
                        else -> SignalAmber
                    }

                    Text("Configuration Summary", style = MaterialTheme.typography.headlineMedium)
                    StudioPanelCard(
                        accentBorder = accentColor
                    ) {
                        StatusLedBadge(
                            label = when {
                                selectedMode == OperatingMode.MOBILE_ONLY && checksPassed ->
                                    "VERIFIED READY (${termuxStatus.passedCheckCount}/${termuxStatus.totalCheckCount})"
                                selectedMode == OperatingMode.BUILT_IN_ANDROID && checksPassed ->
                                    "VERIFIED READY (${builtInStatus.passedCheckCount}/${builtInStatus.totalCheckCount})"
                                checksPassed -> "VERIFIED READY"
                                selectedMode == OperatingMode.MOBILE_ONLY && termuxStatus.isReadyForStreaming ->
                                    "PARTIAL SETUP (${termuxStatus.passedCheckCount}/${termuxStatus.totalCheckCount})"
                                hasHardFailure -> "VERIFICATION FAILED"
                                else -> "SETUP INCOMPLETE"
                            },
                            color = accentColor
                        )
                        Text(
                            text = when {
                                checksPassed ->
                                    "${selectedMode.label} passed all real verification checks and is ready for live streaming and media processing."
                                selectedMode == OperatingMode.MOBILE_ONLY ->
                                    "Termux Processing Engine verification has NOT completed all required checks (${termuxStatus.passedCheckCount}/${termuxStatus.totalCheckCount} verified). Resolve any issues before running Termux tasks."
                                selectedMode == OperatingMode.BUILT_IN_ANDROID ->
                                    "Built-in Android Engine checks have not all passed yet (${builtInStatus.passedCheckCount}/${builtInStatus.totalCheckCount}). Tap Re-Check to initialize or repair."
                                else ->
                                    "Required PC Server checks have not all passed yet. You can enter LoopCast Studio now and pair your computer inside Remote PC."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        when (selectedMode) {
                            OperatingMode.MOBILE_ONLY -> {
                                val unresolved = termuxStatus.checks.filter { it.state != DiagnosticCheckState.VERIFIED }
                                if (unresolved.isEmpty() && termuxStatus.isFullyReady) {
                                    Text(
                                        text = "Termux ${termuxStatus.termuxVersionName ?: ""} • FFmpeg: ${termuxStatus.ffmpegVersion ?: "OK"} • Python: ${termuxStatus.pythonVersion ?: "OK"} • yt-dlp: ${termuxStatus.ytdlpVersion ?: "OK"}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = StudioEmerald
                                    )
                                } else if (unresolved.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        unresolved.forEach { issue ->
                                            Text(
                                                text = "• ${issue.title}: ${issue.detail}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (issue.state == DiagnosticCheckState.FAILED) BroadcastCrimson else SignalAmber
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        text = "No verification run has been completed yet. Tap Re-Check and press Verify Now.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SignalAmber
                                    )
                                }
                            }
                            OperatingMode.BUILT_IN_ANDROID -> {
                                Text(
                                    text = "${builtInStatus.ffmpegPipelineVersion} • ABI: ${builtInStatus.cpuAbi} • Encoders: ${builtInStatus.availableEncoders.size} ready",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (checksPassed) StudioEmerald else SignalAmber
                                )
                            }
                            OperatingMode.MOBILE_PLUS_PC -> {
                                Text(
                                    text = "PC Server: ${if (pcStatus.connected) "${pcStatus.hostname} (${pcStatus.ipAddress}:${pcStatus.port})" else "Not Connected"} • GPU: ${pcStatus.gpuInfo}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { step = 2 }, modifier = Modifier.weight(1f).height(48.dp)) {
                                Text("Re-Check")
                            }
                            Button(
                                onClick = { viewModel.completeSetupWizard(selectedMode) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (checksPassed) StudioEmerald else ElectricCyan
                                ),
                                modifier = Modifier.weight(1.2f).height(48.dp).testTag("wizard_finish_button")
                            ) {
                                Text(if (checksPassed) "Launch Studio" else "Enter Studio (Incomplete)")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeChoiceCard(
    title: String,
    description: String,
    detail: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) accent else MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(30.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(detail, style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily), color = accent)
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, passed: Boolean, detail: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = if (passed) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                contentDescription = if (passed) "Passed" else "Pending",
                tint = if (passed) StudioEmerald else BroadcastCrimson,
                modifier = Modifier.size(18.dp)
            )
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = if (passed) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
