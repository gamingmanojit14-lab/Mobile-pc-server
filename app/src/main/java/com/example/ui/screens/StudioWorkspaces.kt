package com.example.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.StudioSubToolBar
import com.example.ui.components.SubToolTab
import com.example.ui.viewmodel.StudioViewModel

/**
 * Self-contained Live Streaming workspace.
 * Keeps Broadcast (Setup + Live Control Room), Cameras & Studio, Playlists, and Schedule
 * directly underneath one sidebar topic so streaming tools never mix with other sections.
 */
@Composable
fun StreamingWorkspaceScreen(
    viewModel: StudioViewModel,
    requestedSubTab: String? = null,
    onSubTabConsumed: () -> Unit = {}
) {
    val mobileTel by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTel by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTel by viewModel.pcTelemetry.collectAsStateWithLifecycle()
    val composerMetrics by viewModel.ecosystem.composerMetrics.collectAsStateWithLifecycle()

    val isLive = mobileTel.isLive || builtInTel.isLive || pcTel.isLive || composerMetrics.isLiveBroadcasting
    var activeTab by rememberSaveable { mutableStateOf("broadcast") }

    LaunchedEffect(requestedSubTab) {
        if (!requestedSubTab.isNullOrBlank()) {
            activeTab = requestedSubTab
            onSubTabConsumed()
        }
    }

    val tabs = listOf(
        SubToolTab(
            id = "broadcast",
            label = if (isLive) "On Air" else "Go Live",
            icon = Icons.Default.LiveTv,
            badgeText = if (isLive) "LIVE" else null,
            isLiveAccent = isLive
        ),
        SubToolTab(
            id = "cameras",
            label = "Cameras & Studio",
            icon = Icons.Default.Cameraswitch
        ),
        SubToolTab(
            id = "playlists",
            label = "Playlists",
            icon = Icons.Default.PlaylistPlay
        ),
        SubToolTab(
            id = "schedule",
            label = "Schedule",
            icon = Icons.Default.ListAlt
        )
    )

    Column(modifier = Modifier.fillMaxSize()) {
        StudioSubToolBar(
            tabs = tabs,
            selectedId = activeTab,
            onSelect = { activeTab = it }
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                "cameras" -> BroadcastStudioScreen(viewModel = viewModel)
                "playlists" -> PlaylistLibraryScreen(viewModel = viewModel)
                "schedule" -> TaskManagerScreen(viewModel = viewModel)
                else -> LiveStreamingScreen(
                    viewModel = viewModel,
                    onSwitchSubTab = { target -> activeTab = target }
                )
            }
        }
    }
}

/**
 * Self-contained Video Downloader workspace.
 * Combines Download and Personal Media Library right underneath one topic.
 */
@Composable
fun DownloaderWorkspaceScreen(
    viewModel: StudioViewModel,
    requestedSubTab: String? = null,
    onSubTabConsumed: () -> Unit = {}
) {
    val downloads by viewModel.downloadHistory.collectAsStateWithLifecycle()
    val vaultCount by viewModel.vaultCount.collectAsStateWithLifecycle()
    val hiddenCount by viewModel.hiddenCount.collectAsStateWithLifecycle()
    val pendingVaultMoveId by viewModel.pendingVaultMoveDownloadId.collectAsStateWithLifecycle()
    val activeDownloads = downloads.count { it.status.uppercase() in listOf("DOWNLOADING", "QUEUED", "STARTING") }
    val protectedTotal = vaultCount + hiddenCount
    var activeTab by rememberSaveable { mutableStateOf("download") }

    LaunchedEffect(requestedSubTab) {
        if (!requestedSubTab.isNullOrBlank()) {
            activeTab = requestedSubTab
            onSubTabConsumed()
        }
    }

    val tabs = listOf(
        SubToolTab(
            id = "download",
            label = "Download",
            icon = Icons.Default.Download,
            badgeText = if (activeDownloads > 0) activeDownloads.toString() else null
        ),
        SubToolTab(
            id = "library",
            label = "My Library",
            icon = Icons.Default.VideoLibrary,
            badgeText = if (downloads.isNotEmpty()) downloads.size.toString() else null
        ),
        SubToolTab(
            id = "vault",
            label = "Secret Vault",
            icon = Icons.Default.Lock,
            badgeText = if (protectedTotal > 0) protectedTotal.toString() else null
        )
    )

    Column(modifier = Modifier.fillMaxSize()) {
        StudioSubToolBar(
            tabs = tabs,
            selectedId = activeTab,
            onSelect = { activeTab = it }
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                "library" -> PersonalMediaLibraryScreen(
                    viewModel = viewModel,
                    onOpenDownloader = { activeTab = "download" },
                    onOpenVault = { activeTab = "vault" }
                )
                "vault" -> SecretVaultScreen(
                    viewModel = viewModel,
                    onOpenLibrary = { activeTab = "library" }
                )
                else -> DownloaderScreen(
                    viewModel = viewModel,
                    onOpenMediaLibrary = { activeTab = "library" }
                )
            }
        }
    }

    if (pendingVaultMoveId != null) {
        com.example.ui.components.VaultSetupDialog(
            title = "Lock This Video in Secret Vault",
            subtitle = "Create a PIN, Password, or Pattern first. The video will move straight into your Secret Vault.",
            onDismiss = { viewModel.dismissPendingVaultMove() },
            onSave = { type, secret ->
                val result = viewModel.completePendingVaultSetupAndMove(type, secret)
                if (result is com.example.security.VaultAuthResult.Success) {
                    activeTab = "vault"
                }
                result
            }
        )
    }
}

/**
 * Self-contained Media Tools workspace (Converter + Local Recorder).
 */
@Composable
fun MediaToolsWorkspaceScreen(
    viewModel: StudioViewModel,
    requestedSubTab: String? = null,
    onSubTabConsumed: () -> Unit = {}
) {
    var activeTab by rememberSaveable { mutableStateOf("converter") }

    LaunchedEffect(requestedSubTab) {
        if (!requestedSubTab.isNullOrBlank()) {
            activeTab = requestedSubTab
            onSubTabConsumed()
        }
    }

    val tabs = listOf(
        SubToolTab(
            id = "converter",
            label = "Video Converter",
            icon = Icons.Default.Transform
        ),
        SubToolTab(
            id = "recorder",
            label = "Recorder",
            icon = Icons.Default.FiberManualRecord
        )
    )

    Column(modifier = Modifier.fillMaxSize()) {
        StudioSubToolBar(
            tabs = tabs,
            selectedId = activeTab,
            onSelect = { activeTab = it }
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                "recorder" -> RecordingScreen(viewModel = viewModel)
                else -> ConverterScreen(viewModel = viewModel)
            }
        }
    }
}

/**
 * Self-contained Engine & PC workspace (Processing Modes, Remote PC pairing, Diagnostics).
 */
@Composable
fun EngineWorkspaceScreen(
    viewModel: StudioViewModel,
    requestedSubTab: String? = null,
    onSubTabConsumed: () -> Unit = {}
) {
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable { mutableStateOf("modes") }

    LaunchedEffect(requestedSubTab) {
        if (!requestedSubTab.isNullOrBlank()) {
            activeTab = requestedSubTab
            onSubTabConsumed()
        }
    }

    val tabs = listOf(
        SubToolTab(
            id = "modes",
            label = "Processing Modes",
            icon = Icons.Default.Memory
        ),
        SubToolTab(
            id = "remote_pc",
            label = "Remote PC",
            icon = Icons.Default.Computer,
            badgeText = if (pcStatus.connected) "ON" else null
        ),
        SubToolTab(
            id = "diagnostics",
            label = "Diagnostics",
            icon = Icons.Default.Build
        )
    )

    Column(modifier = Modifier.fillMaxSize()) {
        StudioSubToolBar(
            tabs = tabs,
            selectedId = activeTab,
            onSelect = { activeTab = it }
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                "remote_pc" -> RemotePcScreen(viewModel = viewModel)
                "diagnostics" -> EngineManagerScreen(viewModel = viewModel)
                else -> ProcessingEnvironmentScreen(viewModel = viewModel)
            }
        }
    }
}

/**
 * Self-contained Settings & Logs workspace (Preferences + Activity History).
 */
@Composable
fun SettingsWorkspaceScreen(
    viewModel: StudioViewModel,
    requestedSubTab: String? = null,
    onSubTabConsumed: () -> Unit = {},
    onOpenSetupWizard: () -> Unit
) {
    var activeTab by rememberSaveable { mutableStateOf("preferences") }

    LaunchedEffect(requestedSubTab) {
        if (!requestedSubTab.isNullOrBlank()) {
            activeTab = requestedSubTab
            onSubTabConsumed()
        }
    }

    val tabs = listOf(
        SubToolTab(
            id = "preferences",
            label = "Preferences",
            icon = Icons.Default.Settings
        ),
        SubToolTab(
            id = "history",
            label = "History & Logs",
            icon = Icons.Default.History
        )
    )

    Column(modifier = Modifier.fillMaxSize()) {
        StudioSubToolBar(
            tabs = tabs,
            selectedId = activeTab,
            onSelect = { activeTab = it }
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                "history" -> HistoryScreen(viewModel = viewModel)
                else -> SettingsScreen(
                    viewModel = viewModel,
                    onOpenSetupWizard = onOpenSetupWizard
                )
            }
        }
    }
}
