package com.example.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.TermuxConstants
import com.example.engine.TermuxPermissionManager
import com.example.engine.TermuxPermissionState
import com.example.model.DiagnosticCheckState
import com.example.model.TermuxDiagnosticItem
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StatusBlue
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

/**
 * Shared production Mobile Processing Engine (Termux) verification and permission panel.
 * Used by both SetupWizardScreen (Step 3) and EngineManagerScreen to guarantee consistent,
 * real 10-point verification, explicit consent, and automatic ON_RESUME permission refresh.
 */
@Composable
fun TermuxVerificationPanel(
    viewModel: StudioViewModel,
    showFullScriptPreview: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val termuxStatus by viewModel.termuxStatus.collectAsStateWithLifecycle()
    val isDiagnosing by viewModel.isRunningDiagnostics.collectAsStateWithLifecycle()

    var copiedNotice by remember { mutableStateOf<String?>(null) }

    val shouldShowRationale: () -> Boolean = remember(activity) {
        {
            activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                TermuxConstants.PERMISSION_RUN_COMMAND
            )
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onTermuxPermissionRequestResult(
            granted = granted,
            shouldShowRationale = shouldShowRationale()
        )
    }

    // Automatically recheck permission status whenever user returns from Android Settings or Termux
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshTermuxStatusOnResume(
                    shouldShowRationale = shouldShowRationale(),
                    autoVerifyIfNewlyGranted = true
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val overallState = when {
        isDiagnosing || termuxStatus.isVerifying -> DiagnosticCheckState.IN_PROGRESS
        termuxStatus.isFullyReady -> DiagnosticCheckState.VERIFIED
        termuxStatus.permissionState == TermuxPermissionState.NOT_DECLARED_IN_APK -> DiagnosticCheckState.FAILED
        !termuxStatus.termuxInstalled || !termuxStatus.termuxCompatible -> DiagnosticCheckState.FAILED
        !termuxStatus.runCommandPermissionGranted || !settings.termuxExternalExecutionConsent -> DiagnosticCheckState.ACTION_REQUIRED
        termuxStatus.checks.any { it.state == DiagnosticCheckState.FAILED } -> DiagnosticCheckState.FAILED
        else -> DiagnosticCheckState.ACTION_REQUIRED
    }
    val overallColor = diagnosticColorFor(overallState)

    val displayedChecks = remember(termuxStatus, isDiagnosing) {
        if (termuxStatus.checks.isNotEmpty()) {
            termuxStatus.checks
        } else {
            viewModel.termuxBridge.buildQuickPermissionRefreshStatus(
                previous = termuxStatus,
                userConsentGranted = settings.termuxExternalExecutionConsent,
                hasRequestedOnce = settings.termuxPermissionRequestedOnce,
                shouldShowRationale = shouldShowRationale()
            ).checks
        }
    }

    StudioPanelCard(
        modifier = modifier,
        accentBorder = overallColor.copy(alpha = 0.65f)
    ) {
        // Header + Verify Now button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Real Termux Verification", style = MaterialTheme.typography.titleMedium)
                StatusLedBadge(
                    label = when (overallState) {
                        DiagnosticCheckState.VERIFIED -> "VERIFIED (${termuxStatus.passedCheckCount}/${termuxStatus.totalCheckCount})"
                        DiagnosticCheckState.IN_PROGRESS -> "VERIFYING..."
                        DiagnosticCheckState.ACTION_REQUIRED -> "ACTION REQUIRED (${termuxStatus.passedCheckCount}/${termuxStatus.totalCheckCount})"
                        DiagnosticCheckState.FAILED -> "MISSING / FAILED (${termuxStatus.passedCheckCount}/${termuxStatus.totalCheckCount})"
                    },
                    color = overallColor
                )
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { viewModel.runTermuxDiagnostics(shouldShowRationale = shouldShowRationale()) },
                enabled = !isDiagnosing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isDiagnosing) StatusBlue else ElectricCyan
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("wizard_recheck_termux")
            ) {
                if (isDiagnosing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Verifying")
                } else {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "Verify Termux Now",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Verify Now")
                }
            }
        }

        // Developer configuration error banner (NEVER loops broken permission dialog)
        if (termuxStatus.permissionState == TermuxPermissionState.NOT_DECLARED_IN_APK) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = BroadcastCrimson.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, BroadcastCrimson),
                modifier = Modifier.fillMaxWidth().testTag("termux_dev_config_error")
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Developer Configuration Error",
                        style = MaterialTheme.typography.titleSmall,
                        color = BroadcastCrimson
                    )
                    Text(
                        "The installed APK does not declare com.termux.permission.RUN_COMMAND in its merged AndroidManifest.xml. Rebuild and reinstall the APK before requesting permission.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // Explicit User Consent Gate (Security Requirement #9)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (settings.termuxExternalExecutionConsent) {
                StudioEmerald.copy(alpha = 0.08f)
            } else {
                SignalAmber.copy(alpha = 0.10f)
            },
            border = BorderStroke(
                1.dp,
                if (settings.termuxExternalExecutionConsent) StudioEmerald.copy(alpha = 0.5f) else SignalAmber.copy(alpha = 0.6f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = "External execution consent",
                        tint = if (settings.termuxExternalExecutionConsent) StudioEmerald else SignalAmber,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Authorize Termux Command Execution",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "Required consent: allows LoopCast to run approved FFmpeg, Python, and yt-dlp commands inside your Termux environment.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = settings.termuxExternalExecutionConsent,
                    onCheckedChange = { consented ->
                        viewModel.setTermuxExternalExecutionConsent(
                            granted = consented,
                            shouldShowRationale = shouldShowRationale()
                        )
                    },
                    modifier = Modifier.testTag("termux_consent_switch")
                )
            }
        }

        // All 10 Real Verification Rows
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            displayedChecks.forEach { item ->
                DiagnosticCheckRow(item = item)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

        // Summary & primary recovery guidance
        Text(
            text = termuxStatus.diagnosticMessage,
            style = MaterialTheme.typography.bodySmall,
            color = overallColor
        )
        if (!termuxStatus.primaryRecoveryInstruction.isNullOrBlank() && !termuxStatus.isFullyReady) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Recovery: ${termuxStatus.primaryRecoveryInstruction}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        // Permission Action Controls
        val canUsePermissionActions = termuxStatus.permissionState != TermuxPermissionState.NOT_DECLARED_IN_APK
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    when (termuxStatus.permissionState) {
                        TermuxPermissionState.NOT_GRANTED_CAN_REQUEST -> {
                            permissionLauncher.launch(TermuxConstants.PERMISSION_RUN_COMMAND)
                        }
                        TermuxPermissionState.DENIED_OPEN_SETTINGS -> {
                            runCatching {
                                context.startActivity(TermuxPermissionManager.buildAppPermissionSettingsIntent(context))
                            }
                        }
                        TermuxPermissionState.TERMUX_NOT_INSTALLED,
                        TermuxPermissionState.TERMUX_INCOMPATIBLE -> {
                            runCatching {
                                context.startActivity(TermuxPermissionManager.buildFdroidTermuxIntent())
                            }
                        }
                        TermuxPermissionState.GRANTED -> {
                            runCatching {
                                context.startActivity(TermuxPermissionManager.buildAppPermissionSettingsIntent(context))
                            }
                        }
                        TermuxPermissionState.NOT_DECLARED_IN_APK -> Unit
                    }
                },
                enabled = canUsePermissionActions,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("termux_grant_permission_button")
            ) {
                Text(
                    when (termuxStatus.permissionState) {
                        TermuxPermissionState.GRANTED -> "Permission Settings"
                        TermuxPermissionState.DENIED_OPEN_SETTINGS -> "Grant in Settings"
                        TermuxPermissionState.TERMUX_NOT_INSTALLED -> "Install Termux"
                        TermuxPermissionState.TERMUX_INCOMPATIBLE -> "Update Termux"
                        TermuxPermissionState.NOT_DECLARED_IN_APK -> "Manifest Error"
                        TermuxPermissionState.NOT_GRANTED_CAN_REQUEST -> "Grant Permission"
                    }
                )
            }

            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(TermuxPermissionManager.buildAppPermissionSettingsIntent(context))
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("termux_open_app_settings_button")
            ) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = "Open Android App Info Settings",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("App Settings")
            }
        }

        // External apps (~/.termux/termux.properties) honest guidance & copy actions
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "~/.termux/termux.properties (Manual Termux Step)",
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricCyan
                )
                Text(
                    "Android isolates Termux's private files, so LoopCast cannot edit ~/.termux/termux.properties automatically. Paste the command below inside Termux to enable 'allow-external-apps = true' without duplicate lines, then return here and tap Verify Now.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(viewModel.termuxBridge.getExternalAppsFixCommand()))
                            copiedNotice = "Copied allow-external-apps command (idempotent, no duplicates)."
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("termux_copy_external_apps_cmd")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy external-apps command", modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy External-Apps")
                    }
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(viewModel.termuxBridge.getBootstrapScript()))
                            copiedNotice = "Copied full Termux setup script (directories, external-apps, FFmpeg, Python, yt-dlp)."
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("termux_copy_bootstrap_script")
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = "Copy full setup script", modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Full Setup")
                    }
                }
                if (copiedNotice != null) {
                    Text(
                        text = copiedNotice!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioEmerald
                    )
                }
                if (showFullScriptPreview) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = viewModel.termuxBridge.getBootstrapScript(),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // Open Termux / F-Droid link
        OutlinedButton(
            onClick = {
                runCatching {
                    val intent = if (termuxStatus.termuxInstalled && termuxStatus.termuxCompatible) {
                        TermuxPermissionManager.buildOpenTermuxOrInstallIntent(context)
                    } else {
                        TermuxPermissionManager.buildFdroidTermuxIntent()
                    }
                    context.startActivity(intent)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("termux_launch_or_install_button")
        ) {
            Icon(
                if (termuxStatus.termuxInstalled && termuxStatus.termuxCompatible) Icons.Default.Terminal else Icons.Default.OpenInNew,
                contentDescription = "Open Termux or F-Droid",
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                when {
                    !termuxStatus.termuxInstalled -> "Install Official Termux (F-Droid)"
                    !termuxStatus.termuxCompatible -> "Replace Incompatible Termux (F-Droid)"
                    else -> "Open Termux App"
                }
            )
        }
    }
}

@Composable
private fun DiagnosticCheckRow(item: TermuxDiagnosticItem) {
    val color = diagnosticColorFor(item.state)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("termux_check_${item.id}"),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (item.state) {
                    DiagnosticCheckState.IN_PROGRESS -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = StatusBlue
                        )
                    }
                    DiagnosticCheckState.VERIFIED -> {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Verified",
                            tint = StudioEmerald,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DiagnosticCheckState.ACTION_REQUIRED -> {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = "Action required",
                            tint = SignalAmber,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DiagnosticCheckState.FAILED -> {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Missing or failed",
                            tint = BroadcastCrimson,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = color.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, color.copy(alpha = 0.55f))
            ) {
                Text(
                    text = item.state.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        Text(
            text = item.detail,
            style = MaterialTheme.typography.labelSmall,
            color = if (item.state == DiagnosticCheckState.VERIFIED) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 26.dp)
        )
        if (!item.recoveryAction.isNullOrBlank() && item.state != DiagnosticCheckState.VERIFIED && item.state != DiagnosticCheckState.IN_PROGRESS) {
            Text(
                text = "Fix: ${item.recoveryAction}",
                style = MaterialTheme.typography.labelSmall,
                color = if (item.state == DiagnosticCheckState.FAILED) BroadcastCrimson else SignalAmber,
                modifier = Modifier.padding(start = 26.dp)
            )
        }
    }
}

fun diagnosticColorFor(state: DiagnosticCheckState): Color = when (state) {
    DiagnosticCheckState.VERIFIED -> StudioEmerald
    DiagnosticCheckState.FAILED -> BroadcastCrimson
    DiagnosticCheckState.ACTION_REQUIRED -> SignalAmber
    DiagnosticCheckState.IN_PROGRESS -> StatusBlue
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
