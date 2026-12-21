package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.DownloadHistoryEntity
import com.example.model.DownloadMode
import com.example.security.VaultAuthResult
import com.example.security.VaultLockType
import com.example.ui.components.CooldownTickerBanner
import com.example.ui.components.DeleteMediaConfirmDialog
import com.example.ui.components.HiddenPatternSetupDialog
import com.example.ui.components.PasswordLockInput
import com.example.ui.components.PatternLockPad
import com.example.ui.components.PinLockPad
import com.example.ui.components.RenameMediaDialog
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.VaultSetupDialog
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import java.io.File

@Composable
fun SecretVaultScreen(
    viewModel: StudioViewModel,
    onOpenLibrary: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val sec by viewModel.vaultSecurityState.collectAsStateWithLifecycle()
    val vaultItems by viewModel.vaultItems.collectAsStateWithLifecycle()
    val hiddenItems by viewModel.hiddenItems.collectAsStateWithLifecycle()
    val libraryItems by viewModel.personalMediaLibrary.collectAsStateWithLifecycle()
    val vaultCount by viewModel.vaultCount.collectAsStateWithLifecycle()
    val hiddenCount by viewModel.hiddenCount.collectAsStateWithLifecycle()
    val activePlayerId by viewModel.activePlayerDownloadId.collectAsStateWithLifecycle()

    var showVaultSetupDialog by remember { mutableStateOf(false) }
    var showChangeVaultVerify by remember { mutableStateOf(false) }
    var showHiddenSetupDialog by remember { mutableStateOf(false) }
    var showChangeHiddenVerify by remember { mutableStateOf(false) }
    var showHiddenUnlockPad by remember { mutableStateOf(false) }
    var showAddFromLibraryDialog by remember { mutableStateOf(false) }
    var showAddToHiddenDialog by remember { mutableStateOf(false) }
    var pendingHideDownloadId by remember { mutableStateOf<String?>(null) }

    // Protect vault content from screenshots and Recents preview thumbnails
    DisposableEffect(context) {
        val activity = context.findHostActivity()
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    // Auto-lock the vault whenever the app moves to background (unless player is open)
    DisposableEffect(lifecycleOwner, activePlayerId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activePlayerId == null) {
                viewModel.lockVault()
                showHiddenUnlockPad = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        when {
            !sec.isVaultConfigured -> {
                VaultEmptyOnboardingCard(
                    onSetupClick = { showVaultSetupDialog = true }
                )
            }

            !sec.isVaultUnlocked -> {
                VaultUnlockGateCard(
                    lockType = sec.vaultLockType ?: VaultLockType.PIN,
                    totalProtectedCount = vaultCount + hiddenCount,
                    lockoutUntilMs = sec.vaultLockoutUntilMs,
                    onUnlock = { raw -> viewModel.unlockVault(raw) },
                    onCooldownExpired = { viewModel.secretVaultManager.refreshState() }
                )
            }

            else -> {
                // --- UNLOCKED SECRET VAULT ---
                StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.5f)) {
                    StudioSectionHeader(
                        title = "Secret Vault",
                        subtitle = "Protected by ${sec.vaultLockType?.label ?: "Lock"} • Hidden from Gallery & My Library",
                        trailing = {
                            StatusLedBadge(
                                label = "UNLOCKED",
                                color = StudioEmerald
                            )
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showAddFromLibraryDialog = true },
                            enabled = libraryItems.isNotEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("vault_add_from_library_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Move Video")
                        }

                        OutlinedButton(
                            onClick = { showChangeVaultVerify = true },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("vault_change_lock_button")
                        ) {
                            Icon(Icons.Default.LockReset, contentDescription = "Change Lock", modifier = Modifier.size(18.dp))
                        }

                        OutlinedButton(
                            onClick = {
                                showHiddenUnlockPad = false
                                viewModel.lockVault()
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BroadcastCrimson),
                            border = BorderStroke(1.dp, BroadcastCrimson.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("vault_lock_now_button")
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = "Lock Vault", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Lock")
                        }
                    }
                }

                // Protected Videos List inside Secret Vault
                StudioPanelCard {
                    StudioSectionHeader(
                        title = "Vault Videos (${vaultItems.size})",
                        subtitle = "Tap Play, or move any video deeper into the Pattern-locked Hidden Section"
                    )
                    if (vaultItems.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = ElectricCyan.copy(alpha = 0.7f),
                                modifier = Modifier.size(34.dp)
                            )
                            Text(
                                text = "No videos in your Secret Vault yet.",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Tap Move Video above, or open the 3-dot menu on any video in My Library to lock it here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            if (libraryItems.isEmpty()) {
                                TextButton(onClick = onOpenLibrary) {
                                    Text("Go to My Library")
                                }
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            vaultItems.forEach { entry ->
                                VaultMediaItemCard(
                                    entry = entry,
                                    isInHiddenSection = false,
                                    onPlay = { viewModel.openInAppPlayer(it) },
                                    onMoveToHidden = { id ->
                                        if (sec.isHiddenConfigured) {
                                            viewModel.moveVaultMediaToHidden(id)
                                        } else {
                                            pendingHideDownloadId = id
                                            showHiddenSetupDialog = true
                                        }
                                    },
                                    onMoveBackToVault = {},
                                    onRestoreToLibrary = { id -> viewModel.restoreMediaFromVaultToLibrary(id) },
                                    onRename = { id, newTitle -> viewModel.renameDownloadedMedia(id, newTitle) },
                                    onDelete = { id -> viewModel.deleteDownloadedMedia(id) }
                                )
                            }
                        }
                    }
                }

                // --- INNER PATTERN-LOCKED HIDDEN SECTION ---
                HiddenSectionCard(
                    isConfigured = sec.isHiddenConfigured,
                    isUnlocked = sec.isHiddenUnlocked,
                    hiddenCount = hiddenCount,
                    hiddenItems = hiddenItems,
                    lockoutUntilMs = sec.hiddenLockoutUntilMs,
                    showUnlockPad = showHiddenUnlockPad,
                    hasVaultItemsToAdd = vaultItems.isNotEmpty(),
                    onToggleUnlockPad = { showHiddenUnlockPad = !showHiddenUnlockPad },
                    onSetupPattern = { showHiddenSetupDialog = true },
                    onChangePattern = { showChangeHiddenVerify = true },
                    onUnlockPattern = { pattern ->
                        val res = viewModel.unlockHiddenSection(pattern)
                        if (res is VaultAuthResult.Success) {
                            showHiddenUnlockPad = false
                        }
                        res
                    },
                    onLockHidden = {
                        showHiddenUnlockPad = false
                        viewModel.lockHiddenSection()
                    },
                    onAddFromVault = { showAddToHiddenDialog = true },
                    onPlay = { viewModel.openInAppPlayer(it) },
                    onMoveBackToVault = { id -> viewModel.moveHiddenMediaToVault(id) },
                    onRestoreToLibrary = { id -> viewModel.restoreMediaFromVaultToLibrary(id) },
                    onRename = { id, newTitle -> viewModel.renameDownloadedMedia(id, newTitle) },
                    onDelete = { id -> viewModel.deleteDownloadedMedia(id) },
                    onCooldownExpired = { viewModel.secretVaultManager.refreshState() }
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    // Set up Secret Vault Lock Dialog
    if (showVaultSetupDialog) {
        VaultSetupDialog(
            title = if (sec.isVaultConfigured) "Change Secret Vault Lock" else "Set Up Secret Vault",
            subtitle = "Choose PIN, Password, or Pattern to protect your private videos.",
            initialType = sec.vaultLockType ?: VaultLockType.PIN,
            onDismiss = { showVaultSetupDialog = false },
            onSave = { type, secret -> viewModel.setupOrUpdateVaultLock(type, secret) }
        )
    }

    // Verify current Vault lock before changing it
    if (showChangeVaultVerify) {
        VerifyCredentialDialog(
            title = "Verify Current Vault Lock",
            lockType = sec.vaultLockType ?: VaultLockType.PIN,
            onDismiss = { showChangeVaultVerify = false },
            onVerify = { raw -> viewModel.secretVaultManager.verifyCurrentVaultCredential(raw) },
            onVerified = {
                showChangeVaultVerify = false
                showVaultSetupDialog = true
            }
        )
    }

    // Set up / Change Inner Hidden Section Pattern Lock Dialog
    if (showHiddenSetupDialog) {
        HiddenPatternSetupDialog(
            title = if (sec.isHiddenConfigured) "Change Hidden Pattern" else "Set Hidden Section Pattern",
            subtitle = "This extra pattern locks the Hidden Section inside your Secret Vault.",
            onDismiss = {
                showHiddenSetupDialog = false
                pendingHideDownloadId = null
            },
            onSave = { pattern ->
                val result = viewModel.setupOrUpdateHiddenPattern(pattern)
                if (result is VaultAuthResult.Success) {
                    pendingHideDownloadId?.let { id ->
                        viewModel.moveVaultMediaToHidden(id)
                        pendingHideDownloadId = null
                    }
                }
                result
            }
        )
    }

    // Verify current Hidden Pattern before changing it
    if (showChangeHiddenVerify) {
        VerifyCredentialDialog(
            title = "Verify Current Hidden Pattern",
            lockType = VaultLockType.PATTERN,
            accentColor = SignalAmber,
            onDismiss = { showChangeHiddenVerify = false },
            onVerify = { raw -> viewModel.secretVaultManager.verifyCurrentHiddenPattern(raw) },
            onVerified = {
                showChangeHiddenVerify = false
                showHiddenSetupDialog = true
            }
        )
    }

    // Quick picker to move videos from My Library into Secret Vault
    if (showAddFromLibraryDialog) {
        PickMediaToMoveDialog(
            title = "Move Video to Secret Vault",
            emptyText = "No unlocked videos available in My Library.",
            items = libraryItems,
            actionLabel = "Lock",
            accentColor = ElectricCyan,
            onDismiss = { showAddFromLibraryDialog = false },
            onPick = { entry ->
                viewModel.moveMediaToVault(entry.downloadId)
                showAddFromLibraryDialog = false
            }
        )
    }

    // Quick picker to move videos from Vault into Hidden Section
    if (showAddToHiddenDialog) {
        PickMediaToMoveDialog(
            title = "Move Video to Hidden Section",
            emptyText = "No videos in Secret Vault to hide.",
            items = vaultItems,
            actionLabel = "Hide",
            accentColor = SignalAmber,
            onDismiss = { showAddToHiddenDialog = false },
            onPick = { entry ->
                viewModel.moveVaultMediaToHidden(entry.downloadId)
                showAddToHiddenDialog = false
            }
        )
    }
}

@Composable
private fun VaultEmptyOnboardingCard(
    onSetupClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_onboarding_card"),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.35f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            ElectricCyan.copy(alpha = 0.12f),
                            Color.Transparent
                        )
                    )
                )
                .padding(24.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = ElectricCyan.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                    modifier = Modifier.size(68.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = "Secret Vault",
                            tint = ElectricCyan,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                Text(
                    text = "Secret Vault",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "Keep private downloaded videos behind a PIN, Password, or Pattern lock. Inside the vault, you can also lock an extra Pattern-protected Hidden Section.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onSetupClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("vault_setup_button")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Set Up Secret Vault")
                }
            }
        }
    }
}

@Composable
private fun VaultUnlockGateCard(
    lockType: VaultLockType,
    totalProtectedCount: Int,
    lockoutUntilMs: Long,
    onUnlock: (String) -> VaultAuthResult,
    onCooldownExpired: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    val now = System.currentTimeMillis()
    val isLockedOut = lockoutUntilMs > now

    fun attemptUnlock(raw: String) {
        when (val res = onUnlock(raw)) {
            is VaultAuthResult.Success -> {
                pinInput = ""
                passwordInput = ""
                errorMsg = null
                isError = false
            }
            is VaultAuthResult.WrongCredential -> {
                pinInput = ""
                passwordInput = ""
                isError = true
                errorMsg = "Wrong ${lockType.label.lowercase()}. ${res.remainingAttemptsBeforeCooldown} tries left."
            }
            is VaultAuthResult.LockedOut -> {
                pinInput = ""
                passwordInput = ""
                isError = true
                errorMsg = null
            }
            is VaultAuthResult.ValidationError -> {
                isError = true
                errorMsg = res.message
            }
            is VaultAuthResult.NotConfigured -> {}
        }
    }

    StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.4f)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = ElectricCyan.copy(alpha = 0.14f),
                modifier = Modifier.size(58.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Vault Locked",
                        tint = ElectricCyan,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Text(
                text = "Secret Vault is Locked",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
            )
            StatusLedBadge(
                label = if (totalProtectedCount > 0) "$totalProtectedCount PROTECTED" else lockType.label.uppercase(),
                color = ElectricCyan
            )

            if (isLockedOut) {
                CooldownTickerBanner(
                    lockoutUntilMs = lockoutUntilMs,
                    onExpired = onCooldownExpired
                )
            }

            if (!errorMsg.isNullOrBlank()) {
                Text(
                    text = errorMsg!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = BroadcastCrimson,
                    textAlign = TextAlign.Center
                )
            }

            when (lockType) {
                VaultLockType.PIN -> PinLockPad(
                    pin = pinInput,
                    onPinChange = {
                        pinInput = it
                        isError = false
                        errorMsg = null
                    },
                    onSubmit = { attemptUnlock(it) },
                    enabled = !isLockedOut,
                    isError = isError
                )
                VaultLockType.PASSWORD -> PasswordLockInput(
                    password = passwordInput,
                    onPasswordChange = {
                        passwordInput = it
                        isError = false
                        errorMsg = null
                    },
                    onSubmit = { attemptUnlock(it) },
                    enabled = !isLockedOut,
                    isError = isError
                )
                VaultLockType.PATTERN -> {
                    Text(
                        text = "Draw your vault pattern to unlock",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    PatternLockPad(
                        enabled = !isLockedOut,
                        isError = isError,
                        onPatternComplete = { attemptUnlock(it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HiddenSectionCard(
    isConfigured: Boolean,
    isUnlocked: Boolean,
    hiddenCount: Int,
    hiddenItems: List<DownloadHistoryEntity>,
    lockoutUntilMs: Long,
    showUnlockPad: Boolean,
    hasVaultItemsToAdd: Boolean,
    onToggleUnlockPad: () -> Unit,
    onSetupPattern: () -> Unit,
    onChangePattern: () -> Unit,
    onUnlockPattern: (String) -> VaultAuthResult,
    onLockHidden: () -> Unit,
    onAddFromVault: () -> Unit,
    onPlay: (DownloadHistoryEntity) -> Unit,
    onMoveBackToVault: (String) -> Unit,
    onRestoreToLibrary: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onCooldownExpired: () -> Unit
) {
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    val isLockedOut = lockoutUntilMs > System.currentTimeMillis()

    StudioPanelCard(
        accentBorder = if (isUnlocked) SignalAmber.copy(alpha = 0.75f) else SignalAmber.copy(alpha = 0.38f)
    ) {
        StudioSectionHeader(
            title = "Hidden Section",
            subtitle = when {
                !isConfigured -> "Add a second Pattern Lock for extra-private videos"
                isUnlocked -> "$hiddenCount video(s) unlocked inside Hidden Section"
                else -> "$hiddenCount video(s) hidden • Pattern protected"
            },
            trailing = {
                StatusLedBadge(
                    label = when {
                        !isConfigured -> "SET PATTERN"
                        isUnlocked -> "OPEN"
                        else -> "LOCKED"
                    },
                    color = if (isUnlocked) StudioEmerald else SignalAmber
                )
            }
        )

        when {
            !isConfigured -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        tint = SignalAmber,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "Create a separate 3×3 Pattern Lock inside your Secret Vault to hide selected videos out of sight.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    onClick = onSetupPattern,
                    colors = ButtonDefaults.buttonColors(containerColor = SignalAmber, contentColor = Color(0xFF1F1402)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("hidden_setup_pattern_button")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Set Hidden Pattern")
                }
            }

            !isUnlocked -> {
                Button(
                    onClick = onToggleUnlockPad,
                    colors = ButtonDefaults.buttonColors(containerColor = SignalAmber, contentColor = Color(0xFF1F1402)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("hidden_toggle_unlock_button")
                ) {
                    Icon(
                        imageVector = if (showUnlockPad) Icons.Default.VisibilityOff else Icons.Default.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (showUnlockPad) "Hide Pattern Pad" else "Unlock Hidden Section")
                }

                AnimatedVisibility(
                    visible = showUnlockPad,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isLockedOut) {
                            CooldownTickerBanner(
                                lockoutUntilMs = lockoutUntilMs,
                                onExpired = onCooldownExpired
                            )
                        }
                        Text(
                            text = "Draw your Hidden Section pattern",
                            style = MaterialTheme.typography.bodySmall,
                            color = SignalAmber
                        )
                        PatternLockPad(
                            accentColor = SignalAmber,
                            enabled = !isLockedOut,
                            isError = isError,
                            onPatternComplete = { raw ->
                                when (val res = onUnlockPattern(raw)) {
                                    is VaultAuthResult.Success -> {
                                        isError = false
                                        errorMsg = null
                                    }
                                    is VaultAuthResult.WrongCredential -> {
                                        isError = true
                                        errorMsg = "Wrong pattern. ${res.remainingAttemptsBeforeCooldown} tries left."
                                    }
                                    is VaultAuthResult.LockedOut -> {
                                        isError = true
                                        errorMsg = null
                                    }
                                    is VaultAuthResult.ValidationError -> {
                                        isError = true
                                        errorMsg = res.message
                                    }
                                    is VaultAuthResult.NotConfigured -> {}
                                }
                            }
                        )
                        if (!errorMsg.isNullOrBlank()) {
                            Text(
                                text = errorMsg!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = BroadcastCrimson,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onAddFromVault,
                        enabled = hasVaultItemsToAdd,
                        colors = ButtonDefaults.buttonColors(containerColor = SignalAmber, contentColor = Color(0xFF1F1402)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("hidden_add_from_vault_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Hide Video")
                    }
                    OutlinedButton(
                        onClick = onChangePattern,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("hidden_change_pattern_button")
                    ) {
                        Icon(Icons.Default.LockReset, contentDescription = "Change Pattern", modifier = Modifier.size(18.dp))
                    }
                    OutlinedButton(
                        onClick = onLockHidden,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BroadcastCrimson),
                        border = BorderStroke(1.dp, BroadcastCrimson.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("hidden_lock_now_button")
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = "Lock Hidden Section", modifier = Modifier.size(18.dp))
                    }
                }

                if (hiddenItems.isEmpty()) {
                    Text(
                        text = "No videos hidden here yet. Tap Hide Video above or use the menu on any Vault video.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        hiddenItems.forEach { entry ->
                            VaultMediaItemCard(
                                entry = entry,
                                isInHiddenSection = true,
                                onPlay = onPlay,
                                onMoveToHidden = {},
                                onMoveBackToVault = onMoveBackToVault,
                                onRestoreToLibrary = onRestoreToLibrary,
                                onRename = onRename,
                                onDelete = onDelete
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultMediaItemCard(
    entry: DownloadHistoryEntity,
    isInHiddenSection: Boolean,
    onPlay: (DownloadHistoryEntity) -> Unit,
    onMoveToHidden: (String) -> Unit,
    onMoveBackToVault: (String) -> Unit,
    onRestoreToLibrary: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit
) {
    val isAudio = entry.audioOnly || entry.downloadMode == DownloadMode.AUDIO_ONLY.name
    val isPlayable = entry.outputPath.isNotBlank() && runCatching { File(entry.outputPath).exists() }.getOrDefault(false)
    val accent = if (isInHiddenSection) SignalAmber else ElectricCyan

    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = isPlayable) { onPlay(entry) }
            .testTag("vault_media_card_${entry.downloadId}"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 88.dp, height = 56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0E1522)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!entry.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = entry.thumbnailUrl,
                            contentDescription = "Thumbnail for ${entry.title}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        Icon(
                            imageVector = if (isAudio) Icons.Default.AudioFile else Icons.Default.VideoFile,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    if (entry.durationSeconds > 0L) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp),
                            shape = RoundedCornerShape(4.dp),
                            color = Color.Black.copy(alpha = 0.78f)
                        ) {
                            Text(
                                text = formatDuration(entry.durationSeconds),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildList {
                        if (entry.resolution.isNotBlank()) add(entry.resolution)
                        if (entry.formatExt.isNotBlank()) add(entry.formatExt.uppercase())
                        if (entry.fileSizeBytes > 0L) add(formatBytes(entry.fileSizeBytes))
                    }.joinToString(" • ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = accent
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onPlay(entry) },
                        enabled = isPlayable,
                        modifier = Modifier
                            .height(44.dp)
                            .testTag("vault_play_${entry.downloadId}")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play")
                    }

                    if (!isInHiddenSection) {
                        OutlinedButton(
                            onClick = { onMoveToHidden(entry.downloadId) },
                            modifier = Modifier
                                .height(44.dp)
                                .testTag("vault_hide_${entry.downloadId}")
                        ) {
                            Icon(Icons.Default.VisibilityOff, contentDescription = null, tint = SignalAmber, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Hide")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onMoveBackToVault(entry.downloadId) },
                            modifier = Modifier
                                .height(44.dp)
                                .testTag("hidden_unhide_${entry.downloadId}")
                        ) {
                            Icon(Icons.Default.Visibility, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("To Vault")
                        }
                    }
                }

                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.testTag("vault_more_${entry.downloadId}")
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Restore to My Library") },
                            leadingIcon = { Icon(Icons.Default.Restore, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onRestoreToLibrary(entry.downloadId)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                showRename = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = BroadcastCrimson) },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = BroadcastCrimson) },
                            onClick = {
                                showMenu = false
                                showDelete = true
                            }
                        )
                    }
                }
            }
        }
    }

    if (showRename) {
        RenameMediaDialog(
            currentTitle = entry.title,
            onDismiss = { showRename = false },
            onConfirm = { newTitle ->
                showRename = false
                onRename(entry.downloadId, newTitle)
            }
        )
    }

    if (showDelete) {
        DeleteMediaConfirmDialog(
            title = entry.title,
            onDismiss = { showDelete = false },
            onConfirm = {
                showDelete = false
                onDelete(entry.downloadId)
            }
        )
    }
}

@Composable
private fun VerifyCredentialDialog(
    title: String,
    lockType: VaultLockType,
    accentColor: Color = ElectricCyan,
    onDismiss: () -> Unit,
    onVerify: (String) -> VaultAuthResult,
    onVerified: () -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var pwd by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    fun submit(raw: String) {
        when (val res = onVerify(raw)) {
            is VaultAuthResult.Success -> onVerified()
            is VaultAuthResult.WrongCredential -> {
                isError = true
                errorMsg = "Incorrect ${lockType.label.lowercase()}."
                pin = ""
                pwd = ""
            }
            is VaultAuthResult.LockedOut -> {
                isError = true
                errorMsg = "Wait ${res.remainingSeconds}s and try again."
            }
            else -> {
                isError = true
                errorMsg = "Verification failed."
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (lockType) {
                    VaultLockType.PIN -> PinLockPad(
                        pin = pin,
                        onPinChange = { pin = it; isError = false; errorMsg = null },
                        onSubmit = { submit(it) },
                        isError = isError,
                        accentColor = accentColor,
                        submitLabel = "Verify"
                    )
                    VaultLockType.PASSWORD -> PasswordLockInput(
                        password = pwd,
                        onPasswordChange = { pwd = it; isError = false; errorMsg = null },
                        onSubmit = { submit(it) },
                        isError = isError,
                        accentColor = accentColor,
                        submitLabel = "Verify"
                    )
                    VaultLockType.PATTERN -> PatternLockPad(
                        accentColor = accentColor,
                        isError = isError,
                        onPatternComplete = { submit(it) }
                    )
                }
                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = BroadcastCrimson,
                        textAlign = TextAlign.Center
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun PickMediaToMoveDialog(
    title: String,
    emptyText: String,
    items: List<DownloadHistoryEntity>,
    actionLabel: String,
    accentColor: Color,
    onDismiss: () -> Unit,
    onPick: (DownloadHistoryEntity) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (items.isEmpty()) {
                Text(emptyText, style = MaterialTheme.typography.bodySmall)
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(items, key = { it.downloadId }) { entry ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onPick(entry) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.3f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VideoFile,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatBytes(entry.fileSizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = actionLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = accentColor
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
