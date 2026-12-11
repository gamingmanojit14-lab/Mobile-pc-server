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
import com.example.ui.components.StudioExpandableSection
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
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Overview & Quick Switcher
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.45f)) {
            StudioSectionHeader(
                title = "Choose How LoopCast Runs",
                subtitle = "Your videos, playlists & stream keys stay safe across all 3 modes",
                trailing = {
                    Icon(Icons.Default.Shield, contentDescription = "Safe Environment Switching", tint = ElectricCyan)
                }
            )
            ModeSwitcherBar(
                currentMode = settings.operatingMode,
                onSelectMode = { viewModel.requestOperatingModeChange(it) }
            )
            Text(
                "Switch anytime between Termux, your phone's Built-in Engine, or your PC Server without losing saved media or settings.",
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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Terminal, contentDescription = null, tint = SignalAmber)
                    Column {
                        Text("Android + Termux", style = MaterialTheme.typography.titleMedium)
                        Text("Your original Termux engine", style = MaterialTheme.typography.labelSmall, color = SignalAmber)
                    }
                }
                StatusLedBadge(
                    label = when {
                        isTermuxActive && termuxStatus.isFullyReady -> "Active & ready"
                        isTermuxActive -> "Active"
                        termuxStatus.isFullyReady -> "Ready"
                        else -> "Setup needed"
                    },
                    color = if (termuxStatus.isFullyReady) StudioEmerald else SignalAmber
                )
            }
            Text(
                "Keeps your existing Termux Python, yt-dlp, FFmpeg, and RUN_COMMAND setup untouched.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { viewModel.requestOperatingModeChange(OperatingMode.MOBILE_ONLY) },
                    enabled = !isTermuxActive,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SignalAmber),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("env_select_termux")
                ) {
                    Text(if (isTermuxActive) "Currently Active" else "Use Termux")
                }
                OutlinedButton(
                    onClick = { viewModel.runTermuxDiagnostics() },
                    enabled = !isRunningDiag,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(48.dp).testTag("env_verify_termux")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Check Termux", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Check")
                }
            }
        }

        // MODE 2: Android Built-in Engine
        val isBuiltInActive = settings.operatingMode == OperatingMode.BUILT_IN_ANDROID
        StudioPanelCard(
            accentBorder = if (isBuiltInActive) StudioEmerald else StudioEmerald.copy(alpha = 0.35f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Memory, contentDescription = null, tint = StudioEmerald)
                    Column {
                        Text("Built-in Phone Engine", style = MaterialTheme.typography.titleMedium)
                        Text("All-in-one on your phone — no Termux needed", style = MaterialTheme.typography.labelSmall, color = StudioEmerald)
                    }
                }
                StatusLedBadge(
                    label = when {
                        isBuiltInActive && builtInStatus.isReady -> "Active & ready"
                        isBuiltInActive -> "Active"
                        builtInStatus.isReady -> "Ready (${builtInStatus.passedCheckCount}/${builtInStatus.totalCheckCount})"
                        else -> "Needs setup"
                    },
                    color = if (builtInStatus.isReady) StudioEmerald else SignalAmber
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { viewModel.requestOperatingModeChange(OperatingMode.BUILT_IN_ANDROID) },
                    enabled = !isBuiltInActive,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = StudioEmerald),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("env_select_builtin")
                ) {
                    Text(if (isBuiltInActive) "Currently Active" else "Use Phone Engine")
                }
                OutlinedButton(
                    onClick = { viewModel.initializeOrVerifyBuiltInEngine() },
                    enabled = !isRunningDiag,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(48.dp).testTag("env_init_builtin")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Verify Built-in Engine", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Verify")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { viewModel.updateBuiltInRuntime() },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(46.dp).testTag("env_update_builtin")
                ) {
                    Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Update Built-in Runtime", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Update")
                }
                OutlinedButton(
                    onClick = { viewModel.repairBuiltInRuntime() },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(46.dp).testTag("env_repair_builtin")
                ) {
                    Icon(Icons.Default.Build, contentDescription = "Repair Built-in Workspace", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Repair")
                }
            }

            val biProfile = settings.builtInProfile
            StudioExpandableSection(
                title = "Phone Engine Details & Quality",
                subtitle = "${builtInStatus.availableEncoders.size} hardware encoders • Preferred ${biProfile.preferredResolution}",
                initiallyExpanded = false,
                accentColor = StudioEmerald
            ) {
                Text(
                    "Architecture: ${builtInStatus.cpuAbi.ifBlank { "Device native" }} • Pipeline: ${builtInStatus.ffmpegPipelineVersion}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                if (builtInStatus.checks.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        builtInStatus.checks.forEach { chk ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Prepare automatically at launch", style = MaterialTheme.typography.bodySmall)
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
                    Text("Use phone hardware acceleration", style = MaterialTheme.typography.bodySmall)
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
                            label = { Text(res) }
                        )
                    }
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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Computer, contentDescription = null, tint = ElectricCyan)
                    Column {
                        Text("PC Companion Server", style = MaterialTheme.typography.titleMedium)
                        Text("Use your computer's power & GPU", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                    }
                }
                StatusLedBadge(
                    label = when {
                        isPcActive && pcStatus.connected -> pcStatus.hostname
                        pcStatus.connected -> "Connected"
                        isPcActive -> "Waiting for PC"
                        else -> "Optional"
                    },
                    color = if (pcStatus.connected) StudioEmerald else if (isPcActive) SignalAmber else ElectricCyan
                )
            }

            Button(
                onClick = { viewModel.requestOperatingModeChange(OperatingMode.MOBILE_PLUS_PC) },
                enabled = !isPcActive,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("env_select_pc")
            ) {
                Text(if (isPcActive) "Currently Active" else "Use PC Server")
            }

            // PC Installer Portal
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                border = BorderStroke(0.75.dp, if (installerStatus.running) StudioEmerald.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Send Installer to Your PC", style = MaterialTheme.typography.titleSmall)
                        StatusLedBadge(
                            label = if (installerStatus.running) "Sharing" else "Off",
                            color = if (installerStatus.running) StudioEmerald else SignalAmber
                        )
                    }
                    Text(
                        "Share the LoopCast PC server bundle directly to your Windows, Mac, or Linux computer over Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (installerStatus.running) {
                        Text(
                            "Open on PC: ${installerStatus.baseUrl}\nPIN: ${installerStatus.sessionPin}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Medium),
                            color = ElectricCyan
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { clipboard.setText(AnnotatedString(installerStatus.baseUrl)) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Copy Link")
                            }
                            Button(
                                onClick = { viewModel.stopPcInstallerServer() },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                                modifier = Modifier.weight(1f).testTag("env_stop_installer_server")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop Installer Server", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.startPcInstallerServer() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(46.dp).testTag("env_start_installer_server")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Start PC Installer Server", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share PC Installer Link")
                        }
                    }
                }
            }

            val pcProfile = settings.pcServerProfile
            StudioExpandableSection(
                title = "PC Connection & Transfer Preferences",
                subtitle = "Security approval, HTTPS encryption & file transfer method",
                initiallyExpanded = false,
                accentColor = ElectricCyan
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Ask for approval on PC before pairing", style = MaterialTheme.typography.bodySmall)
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
                    Text("Encrypt connection with HTTPS / TLS", style = MaterialTheme.typography.bodySmall)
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
        }
        Spacer(Modifier.height(12.dp))
    }
}
