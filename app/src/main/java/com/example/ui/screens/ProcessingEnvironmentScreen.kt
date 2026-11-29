package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.DiagnosticCheckState
import com.example.model.OperatingMode
import com.example.model.TransferMethod
import com.example.ui.components.ModeSwitcherBar
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProcessingEnvironmentScreen(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val termuxStatus by viewModel.termuxStatus.collectAsStateWithLifecycle()
    val builtInStatus by viewModel.builtInStatus.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val installerStatus by viewModel.pcInstallerStatus.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val isRunningDiag by viewModel.isRunningDiagnostics.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Strict Isolation Overview & Quick Switcher
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "Processing Environments",
                subtitle = "Strict Isolation • Shared Media Library & History",
                trailing = {
                    Icon(Icons.Default.Shield, contentDescription = "Isolated Runtimes", tint = ElectricCyan)
                }
            )
            ModeSwitcherBar(
                currentMode = settings.operatingMode,
                onSelectMode = { viewModel.requestOperatingModeChange(it) }
            )
            Text(
                "Each runtime maintains separate credentials, binaries, and configuration profiles. Switching modes warns before stopping active tasks and never alters your download history or Termux files.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // MODE 1: Android + Termux (Protected Legacy Mode)
        val isTermuxActive = settings.operatingMode == OperatingMode.MOBILE_ONLY
        StudioPanelCard(
            accentBorder = if (isTermuxActive) SignalAmber else null
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Terminal, contentDescription = null, tint = SignalAmber)
                    Column {
                        Text("1. Android + Termux (Existing)", style = MaterialTheme.typography.titleMedium)
                        Text("Protected Legacy Configuration", style = MaterialTheme.typography.labelSmall, color = SignalAmber)
                    }
                }
                StatusLedBadge(
                    label = when {
                        isTermuxActive && termuxStatus.isFullyReady -> "ACTIVE • READY"
                        isTermuxActive -> "ACTIVE"
                        termuxStatus.isFullyReady -> "READY"
                        else -> "SETUP"
                    },
                    color = if (termuxStatus.isFullyReady) StudioEmerald else SignalAmber
                )
            }
            Text(
                "Preserves existing RUN_COMMAND bridge, Termux Python runtime, yt-dlp, FFmpeg, and workspace: ${settings.termuxWorkDir}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { viewModel.requestOperatingModeChange(OperatingMode.MOBILE_ONLY) },
                    enabled = !isTermuxActive,
                    colors = ButtonDefaults.buttonColors(containerColor = SignalAmber),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("env_select_termux")
                ) {
                    Text(if (isTermuxActive) "Active Mode" else "Activate Termux")
                }
                OutlinedButton(
                    onClick = { viewModel.runTermuxDiagnostics() },
                    enabled = !isRunningDiag,
                    modifier = Modifier.height(48.dp).testTag("env_verify_termux")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Verify Termux", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Verify")
                }
            }
        }

        // MODE 2: Android Built-in Engine (Isolated App-Private Runtime)
        val isBuiltInActive = settings.operatingMode == OperatingMode.BUILT_IN_ANDROID
        StudioPanelCard(
            accentBorder = if (isBuiltInActive) StudioEmerald else StudioEmerald.copy(alpha = 0.35f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Memory, contentDescription = null, tint = StudioEmerald)
                    Column {
                        Text("2. Android Built-in Engine", style = MaterialTheme.typography.titleMedium)
                        Text("No Termux Required • App-Private Runtime", style = MaterialTheme.typography.labelSmall, color = StudioEmerald)
                    }
                }
                StatusLedBadge(
                    label = when {
                        isBuiltInActive && builtInStatus.isReady -> "ACTIVE • READY"
                        isBuiltInActive -> "ACTIVE"
                        builtInStatus.isReady -> "READY (${builtInStatus.passedCheckCount}/${builtInStatus.totalCheckCount})"
                        else -> "INIT NEEDED"
                    },
                    color = if (builtInStatus.isReady) StudioEmerald else SignalAmber
                )
            }

            Text(
                "Pipeline: ${builtInStatus.ffmpegPipelineVersion} • ABI: ${builtInStatus.cpuAbi.ifBlank { "Device ABI" }} • Encoders: ${builtInStatus.availableEncoders.size} ready",
                style = MaterialTheme.typography.labelSmall,
                color = ElectricCyan
            )
            if (builtInStatus.runtimeDirPath.isNotBlank()) {
                Text(
                    "Isolated Workspace: ${builtInStatus.runtimeDirPath}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (builtInStatus.checks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    builtInStatus.checks.forEach { chk ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (chk.state == DiagnosticCheckState.VERIFIED) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                contentDescription = chk.state.label,
                                tint = if (chk.state == DiagnosticCheckState.VERIFIED) StudioEmerald else BroadcastCrimson,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "${chk.title}: ${chk.detail}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { viewModel.requestOperatingModeChange(OperatingMode.BUILT_IN_ANDROID) },
                    enabled = !isBuiltInActive,
                    colors = ButtonDefaults.buttonColors(containerColor = StudioEmerald),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("env_select_builtin")
                ) {
                    Text(if (isBuiltInActive) "Active Mode" else "Activate Built-in")
                }
                OutlinedButton(
                    onClick = { viewModel.initializeOrVerifyBuiltInEngine() },
                    enabled = !isRunningDiag,
                    modifier = Modifier.height(48.dp).testTag("env_init_builtin")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Initialize & Verify Built-in", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Verify")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { viewModel.updateBuiltInRuntime() },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).height(44.dp).testTag("env_update_builtin")
                ) {
                    Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Update Built-in Runtime", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Update Runtime")
                }
                OutlinedButton(
                    onClick = { viewModel.repairBuiltInRuntime() },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f).height(44.dp).testTag("env_repair_builtin")
                ) {
                    Icon(Icons.Default.Build, contentDescription = "Repair Built-in Workspace", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Repair")
                }
            }

            // Isolated Built-in Engine Profile Controls
            val biProfile = settings.builtInProfile
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Auto-Initialize Built-in Runtime", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = biProfile.autoInitOnFirstLaunch,
                    onCheckedChange = { enabled -> viewModel.updateBuiltInProfile { it.copy(autoInitOnFirstLaunch = enabled) } }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("MediaCodec Hardware Acceleration", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = biProfile.hardwareAccelEnabled,
                    onCheckedChange = { hw -> viewModel.updateBuiltInProfile { it.copy(hardwareAccelEnabled = hw) } }
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("2160p", "1080p", "720p", "480p").forEach { res ->
                    FilterChip(
                        selected = biProfile.preferredResolution == res,
                        onClick = { viewModel.updateBuiltInProfile { it.copy(preferredResolution = res) } },
                        label = { Text("Pref: $res") }
                    )
                }
            }
        }

        // MODE 3: Android + PC Professional Server
        val isPcActive = settings.operatingMode == OperatingMode.MOBILE_PLUS_PC
        StudioPanelCard(
            accentBorder = if (isPcActive) ElectricCyan else ElectricCyan.copy(alpha = 0.35f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Computer, contentDescription = null, tint = ElectricCyan)
                    Column {
                        Text("3. Android + PC Server", style = MaterialTheme.typography.titleMedium)
                        Text("Optional Desktop Offload • LAN Sync", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                    }
                }
                StatusLedBadge(
                    label = when {
                        isPcActive && pcStatus.connected -> "ACTIVE • ${pcStatus.hostname}"
                        pcStatus.connected -> "CONNECTED"
                        isPcActive -> "ACTIVE • OFFLINE"
                        else -> "OPTIONAL"
                    },
                    color = if (pcStatus.connected) StudioEmerald else if (isPcActive) SignalAmber else ElectricCyan
                )
            }

            Button(
                onClick = { viewModel.requestOperatingModeChange(OperatingMode.MOBILE_PLUS_PC) },
                enabled = !isPcActive,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("env_select_pc")
            ) {
                Text(if (isPcActive) "Active Mode" else "Activate PC Server Mode")
            }

            // PC Installer Temporary LAN HTTP Server
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, if (installerStatus.running) StudioEmerald.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Temporary LAN PC Installer Server", style = MaterialTheme.typography.titleSmall)
                        StatusLedBadge(
                            label = if (installerStatus.running) "SERVING" else "STOPPED",
                            color = if (installerStatus.running) StudioEmerald else SignalAmber
                        )
                    }
                    Text(
                        "Delivers bundled `loopcast-pc-server.zip` and Windows/Linux/macOS install scripts directly from your phone over LAN with a 6-digit PIN.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (installerStatus.running) {
                        Text(
                            "Portal URL: ${installerStatus.baseUrl}\nSession PIN: ${installerStatus.sessionPin} • Downloads served: ${installerStatus.activeDownloadsServed}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Medium),
                            color = ElectricCyan
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { clipboard.setText(AnnotatedString(installerStatus.baseUrl)) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Copy URL")
                            }
                            Button(
                                onClick = { viewModel.stopPcInstallerServer() },
                                colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                                modifier = Modifier.weight(1f).testTag("env_stop_installer_server")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop Installer Server", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop Portal")
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.startPcInstallerServer() },
                            modifier = Modifier.fillMaxWidth().height(44.dp).testTag("env_start_installer_server")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Start PC Installer Server", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Start PC Installer HTTP Portal")
                        }
                    }
                }
            }

            // Isolated PC Server Profile Config
            val pcProfile = settings.pcServerProfile
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Require Explicit PC-Side Approval", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = pcProfile.requirePcApproval,
                    onCheckedChange = { req -> viewModel.updatePcServerProfile { it.copy(requirePcApproval = req) } }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Prefer HTTPS / WSS TLS", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = pcProfile.useTls,
                    onCheckedChange = { tls -> viewModel.updatePcServerProfile { it.copy(useTls = tls) } }
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TransferMethod.entries.forEach { method ->
                    FilterChip(
                        selected = pcProfile.preferredTransferMethod == method,
                        onClick = { viewModel.updatePcServerProfile { it.copy(preferredTransferMethod = method) } },
                        label = { Text(method.label.substringBefore(" (")) }
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
