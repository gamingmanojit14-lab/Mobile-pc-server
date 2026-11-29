package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.model.OperatingMode
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioBannerHost
import com.example.ui.components.StudioDestination
import com.example.ui.screens.AudioMixerScreen
import com.example.ui.screens.ConverterScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.DownloaderScreen
import com.example.ui.screens.EngineManagerScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.LiveStreamingScreen
import com.example.ui.screens.PersonalMediaLibraryScreen
import com.example.ui.screens.PlaylistLibraryScreen
import com.example.ui.screens.ProcessingEnvironmentScreen
import com.example.ui.screens.RecordingScreen
import com.example.ui.screens.RemotePcScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SetupWizardScreen
import com.example.ui.screens.TaskManagerScreen
import com.example.ui.screens.VideoPlayerScreen
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.LoopCastStudioTheme
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: StudioViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            LoopCastStudioTheme(darkTheme = settings.darkTheme) {
                LoopCastStudioRoot(viewModel = viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoopCastStudioRoot(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val banner by viewModel.bannerMessage.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()
    val pendingModeSwitch by viewModel.pendingModeSwitch.collectAsStateWithLifecycle()
    val activePlayerDownloadId by viewModel.activePlayerDownloadId.collectAsStateWithLifecycle()
    val downloadHistory by viewModel.downloadHistory.collectAsStateWithLifecycle()

    var forceShowWizard by remember { mutableStateOf(false) }

    // Request Android 13+ notification permission gracefully for foreground streaming indicator
    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* handled gracefully */ }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshTermuxStatusOnResume(autoVerifyIfNewlyGranted = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(settings.setupCompleted) {
        if (settings.setupCompleted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    if (!settings.setupCompleted || forceShowWizard) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { innerPadding ->
            Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                StudioBannerHost(banner = banner, onDismiss = { viewModel.clearBanner() })
                SetupWizardScreen(
                    viewModel = viewModel,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        LaunchedEffect(settings.setupCompleted) {
            if (settings.setupCompleted) forceShowWizard = false
        }
        return
    }

    val activePlayerEntry = activePlayerDownloadId?.let { id ->
        downloadHistory.firstOrNull { it.downloadId == id }
    }
    if (activePlayerEntry != null) {
        Box(modifier = Modifier.fillMaxSize()) {
            VideoPlayerScreen(
                entry = activePlayerEntry,
                viewModel = viewModel,
                onClose = { viewModel.closeInAppPlayer() }
            )
            StudioBannerHost(
                banner = banner,
                onDismiss = { viewModel.clearBanner() },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp)
            )
        }
        return
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: StudioDestination.DASHBOARD.route
    val currentDest = StudioDestination.entries.firstOrNull { it.route == currentRoute } ?: StudioDestination.DASHBOARD
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val isLive = mobileTelemetry.isLive || builtInTelemetry.isLive || pcTelemetry.isLive
    val modeBadgeColor = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> SignalAmber
        OperatingMode.BUILT_IN_ANDROID -> StudioEmerald
        OperatingMode.MOBILE_PLUS_PC -> ElectricCyan
    }
    val navigateTo: (StudioDestination) -> Unit = { dest ->
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                        Text("LoopCast Studio", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(4.dp))
                        StatusLedBadge(
                            label = settings.operatingMode.label,
                            color = modeBadgeColor
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    StudioDestination.entries.forEach { dest ->
                        NavigationDrawerItem(
                            label = { Text(dest.label) },
                            selected = currentRoute == dest.route,
                            onClick = {
                                scope.launch { drawerState.close() }
                                navigateTo(dest)
                            },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 2.dp)
                                .testTag("drawer_nav_${dest.route}")
                        )
                    }
                }
            }
        }
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isExpanded = maxWidth >= 840.dp

            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    TopAppBar(
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(currentDest.label, style = MaterialTheme.typography.titleLarge)
                                if (isLive) {
                                    StatusLedBadge(label = "LIVE", color = BroadcastCrimson)
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier.testTag("studio_menu_button")
                            ) {
                                Icon(Icons.Default.Menu, contentDescription = "Open Studio Navigation Drawer")
                            }
                        },
                        actions = {
                            StatusLedBadge(
                                label = settings.operatingMode.shortLabel,
                                color = modeBadgeColor,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    )
                },
                bottomBar = {
                    if (!isExpanded) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            StudioDestination.entries.filter { it.showInBottomBar }.forEach { dest ->
                                NavigationBarItem(
                                    selected = currentRoute == dest.route,
                                    onClick = { navigateTo(dest) },
                                    icon = { Icon(dest.icon, contentDescription = dest.label) },
                                    label = { Text(dest.label, maxLines = 1) },
                                    modifier = Modifier.testTag("bottom_nav_${dest.route}")
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    if (isExpanded) {
                        NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StudioDestination.entries.forEach { dest ->
                                    NavigationRailItem(
                                        selected = currentRoute == dest.route,
                                        onClick = { navigateTo(dest) },
                                        icon = { Icon(dest.icon, contentDescription = dest.label) },
                                        label = { Text(dest.label, maxLines = 1) }
                                    )
                                }
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        StudioBannerHost(banner = banner, onDismiss = { viewModel.clearBanner() })
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            NavHost(
                                navController = navController,
                                startDestination = StudioDestination.DASHBOARD.route
                            ) {
                                composable(StudioDestination.DASHBOARD.route) {
                                    DashboardScreen(viewModel = viewModel, onNavigate = navigateTo)
                                }
                                composable(StudioDestination.LIVE_STREAMING.route) {
                                    LiveStreamingScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.PLAYLIST.route) {
                                    PlaylistLibraryScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.DOWNLOADER.route) {
                                    DownloaderScreen(
                                        viewModel = viewModel,
                                        onOpenMediaLibrary = { navigateTo(StudioDestination.MEDIA_LIBRARY) }
                                    )
                                }
                                composable(StudioDestination.MEDIA_LIBRARY.route) {
                                    PersonalMediaLibraryScreen(
                                        viewModel = viewModel,
                                        onOpenDownloader = { navigateTo(StudioDestination.DOWNLOADER) }
                                    )
                                }
                                composable(StudioDestination.AUDIO_MIXER.route) {
                                    AudioMixerScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.CONVERTER.route) {
                                    ConverterScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.RECORDING.route) {
                                    RecordingScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.TASK_MANAGER.route) {
                                    TaskManagerScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.REMOTE_PC.route) {
                                    RemotePcScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.PROCESSING_ENV.route) {
                                    ProcessingEnvironmentScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.ENGINE_MANAGER.route) {
                                    EngineManagerScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.HISTORY.route) {
                                    HistoryScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.SETTINGS.route) {
                                    SettingsScreen(
                                        viewModel = viewModel,
                                        onOpenSetupWizard = { forceShowWizard = true }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingModeSwitch?.let { guard ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingModeSwitch() },
            title = { Text("Active Tasks Running") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Switching to ${guard.targetMode.label} while tasks are running may interrupt processing. Existing media files and download history are always preserved.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    guard.activeTasksSummary.take(6).forEach { summary ->
                        Text(
                            "• $summary",
                            style = MaterialTheme.typography.labelSmall,
                            color = SignalAmber
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.confirmOperatingModeChange(stopActiveTasksFirst = false) },
                        modifier = Modifier.testTag("mode_switch_keep_confirm")
                    ) {
                        Text("Switch Anyway")
                    }
                    Button(
                        onClick = { viewModel.confirmOperatingModeChange(stopActiveTasksFirst = true) },
                        colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                        modifier = Modifier.testTag("mode_switch_stop_confirm")
                    ) {
                        Text("Stop & Switch")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissPendingModeSwitch() },
                    modifier = Modifier.testTag("mode_switch_cancel")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
