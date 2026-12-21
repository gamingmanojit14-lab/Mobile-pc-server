package com.example

import android.Manifest
import android.graphics.Rect as AndroidRect
import android.os.Build
import android.os.Bundle
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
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
import com.example.ui.components.WorkspaceGroup
import com.example.ui.screens.AudioMixerScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.DownloaderWorkspaceScreen
import com.example.ui.screens.EngineWorkspaceScreen
import com.example.ui.screens.MediaToolsWorkspaceScreen
import com.example.ui.screens.SettingsWorkspaceScreen
import com.example.ui.screens.SetupWizardScreen
import com.example.ui.screens.StreamingWorkspaceScreen
import com.example.ui.screens.VideoPlayerScreen
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.LoopCastStudioTheme
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    internal var activeFloatingActionMode: ActionMode? = null
        private set

    internal fun clearTrackedFloatingActionMode(mode: ActionMode? = null) {
        if (mode == null || mode === activeFloatingActionMode) {
            activeFloatingActionMode = null
        }
    }

    internal fun finishActiveFloatingActionModeIfNeeded(): Boolean {
        val mode = activeFloatingActionMode ?: return false
        activeFloatingActionMode = null
        runCatching { mode.finish() }
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: StudioViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            LoopCastStudioTheme(darkTheme = settings.darkTheme) {
                LoopCastStudioRoot(
                    viewModel = viewModel,
                    trackFloatingModeViaActivity = true,
                    activeFloatingModeProvider = { activeFloatingActionMode },
                    onClearTrackedFloatingMode = ::clearTrackedFloatingActionMode
                )
            }
        }
    }

    override fun onActionModeStarted(mode: ActionMode?) {
        super.onActionModeStarted(mode)
        if (mode?.type == ActionMode.TYPE_FLOATING) {
            val previous = activeFloatingActionMode
            if (previous != null && previous !== mode) {
                activeFloatingActionMode = null
                runCatching { previous.finish() }
            }
            activeFloatingActionMode = mode
        }
    }

    override fun onActionModeFinished(mode: ActionMode?) {
        super.onActionModeFinished(mode)
        if (mode != null && mode === activeFloatingActionMode) {
            activeFloatingActionMode = null
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            finishActiveFloatingActionModeIfNeeded()
        }
        super.onWindowFocusChanged(hasFocus)
    }

    override fun onPause() {
        finishActiveFloatingActionModeIfNeeded()
        super.onPause()
    }

    override fun onStop() {
        finishActiveFloatingActionModeIfNeeded()
        super.onStop()
    }

    override fun onDestroy() {
        finishActiveFloatingActionModeIfNeeded()
        super.onDestroy()
    }
}

/**
 * Guards floating text selection ActionMode lifecycle against DecorView's
 * "Destroying unexpected ActionMode instance of TYPE_FLOATING ... Expected null"
 * error when Compose disposes or hides a toolbar whose ActionMode was already cleared.
 */
internal class SafeFloatingTextToolbar(
    private val view: View,
    private val trackViaActivity: Boolean = false,
    private val activeFloatingModeProvider: () -> ActionMode?,
    private val onClearTrackedFloatingMode: (ActionMode?) -> Unit
) : TextToolbar {
    private companion object {
        const val MENU_ID_COPY = 0
        const val MENU_ID_PASTE = 1
        const val MENU_ID_CUT = 2
        const val MENU_ID_SELECT_ALL = 3
    }

    override var status: TextToolbarStatus = TextToolbarStatus.Hidden
        private set

    private var actionMode: ActionMode? = null
    private var rect: Rect = Rect.Zero
    private var onCopyRequested: (() -> Unit)? = null
    private var onPasteRequested: (() -> Unit)? = null
    private var onCutRequested: (() -> Unit)? = null
    private var onSelectAllRequested: (() -> Unit)? = null

    private val callback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            if (menu == null) return false
            populateMenu(menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
            if (menu == null) return false
            menu.clear()
            populateMenu(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
            val action = when (item?.itemId) {
                MENU_ID_COPY -> onCopyRequested
                MENU_ID_PASTE -> onPasteRequested
                MENU_ID_CUT -> onCutRequested
                MENU_ID_SELECT_ALL -> onSelectAllRequested
                else -> null
            } ?: return false
            action.invoke()
            hide()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode?) {
            if (actionMode === mode) {
                actionMode = null
            }
            status = TextToolbarStatus.Hidden
            onClearTrackedFloatingMode(mode)
        }

        override fun onGetContentRect(mode: ActionMode?, view: View?, outRect: AndroidRect?) {
            outRect?.set(
                rect.left.toInt(),
                rect.top.toInt(),
                rect.right.toInt(),
                rect.bottom.toInt()
            )
        }
    }

    private fun populateMenu(menu: Menu) {
        if (onCopyRequested != null) {
            menu.add(Menu.NONE, MENU_ID_COPY, 0, android.R.string.copy)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        if (onPasteRequested != null) {
            menu.add(Menu.NONE, MENU_ID_PASTE, 1, android.R.string.paste)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        if (onCutRequested != null) {
            menu.add(Menu.NONE, MENU_ID_CUT, 2, android.R.string.cut)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        if (onSelectAllRequested != null) {
            menu.add(Menu.NONE, MENU_ID_SELECT_ALL, 3, android.R.string.selectAll)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
    }

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?
    ) {
        this.rect = rect
        this.onCopyRequested = onCopyRequested
        this.onPasteRequested = onPasteRequested
        this.onCutRequested = onCutRequested
        this.onSelectAllRequested = onSelectAllRequested

        if (trackViaActivity) {
            val tracked = activeFloatingModeProvider()
            if (actionMode != null && actionMode !== tracked) {
                actionMode = null
            }
        }

        val current = actionMode
        if (current == null) {
            status = TextToolbarStatus.Shown
            val started = runCatching {
                view.startActionMode(callback, ActionMode.TYPE_FLOATING)
            }.getOrNull()
            actionMode = started
            if (started == null) {
                status = TextToolbarStatus.Hidden
            }
        } else {
            status = TextToolbarStatus.Shown
            runCatching {
                current.invalidate()
                current.invalidateContentRect()
            }
        }
    }

    override fun hide() {
        status = TextToolbarStatus.Hidden
        val current = actionMode ?: return
        actionMode = null
        if (trackViaActivity) {
            val tracked = activeFloatingModeProvider()
            // Only invoke finish() if DecorView still considers this floating ActionMode active.
            if (tracked === current) {
                onClearTrackedFloatingMode(current)
                runCatching { current.finish() }
            }
        } else {
            onClearTrackedFloatingMode(current)
            runCatching { current.finish() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoopCastStudioRoot(
    viewModel: StudioViewModel,
    trackFloatingModeViaActivity: Boolean = false,
    activeFloatingModeProvider: () -> ActionMode? = { null },
    onClearTrackedFloatingMode: (ActionMode?) -> Unit = {}
) {
    val hostView = LocalView.current
    val safeTextToolbar = remember(hostView, trackFloatingModeViaActivity) {
        SafeFloatingTextToolbar(
            view = hostView,
            trackViaActivity = trackFloatingModeViaActivity,
            activeFloatingModeProvider = activeFloatingModeProvider,
            onClearTrackedFloatingMode = onClearTrackedFloatingMode
        )
    }

    CompositionLocalProvider(LocalTextToolbar provides safeTextToolbar) {
        LoopCastStudioRootContent(
            viewModel = viewModel,
            safeTextToolbar = safeTextToolbar
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoopCastStudioRootContent(
    viewModel: StudioViewModel,
    safeTextToolbar: SafeFloatingTextToolbar
) {
    val focusManager = LocalFocusManager.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val banner by viewModel.bannerMessage.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()
    val composerMetrics by viewModel.ecosystem.composerMetrics.collectAsStateWithLifecycle()
    val pendingModeSwitch by viewModel.pendingModeSwitch.collectAsStateWithLifecycle()
    val activePlayerDownloadId by viewModel.activePlayerDownloadId.collectAsStateWithLifecycle()
    val activePlayerEntryState by viewModel.activePlayerEntry.collectAsStateWithLifecycle()
    val downloadHistory by viewModel.downloadHistory.collectAsStateWithLifecycle()

    var forceShowWizard by remember { mutableStateOf(false) }

    LaunchedEffect(
        settings.setupCompleted,
        forceShowWizard,
        activePlayerDownloadId,
        pendingModeSwitch != null
    ) {
        safeTextToolbar.hide()
        if (activePlayerDownloadId != null || pendingModeSwitch != null) {
            focusManager.clearFocus(force = true)
        }
    }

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

    val activePlayerEntry = activePlayerEntryState ?: activePlayerDownloadId?.let { id ->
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
    var requestedSubTab by remember { mutableStateOf<Pair<StudioDestination, String>?>(null) }

    LaunchedEffect(
        currentRoute,
        settings.setupCompleted,
        forceShowWizard,
        activePlayerDownloadId,
        drawerState.isOpen,
        pendingModeSwitch != null
    ) {
        safeTextToolbar.hide()
        if (drawerState.isOpen || pendingModeSwitch != null || activePlayerDownloadId != null) {
            focusManager.clearFocus(force = true)
        }
    }

    val isLive = mobileTelemetry.isLive || builtInTelemetry.isLive || pcTelemetry.isLive || composerMetrics.isLiveBroadcasting
    val modeBadgeColor = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> SignalAmber
        OperatingMode.BUILT_IN_ANDROID -> StudioEmerald
        OperatingMode.MOBILE_PLUS_PC -> ElectricCyan
    }
    val navigateTo: (StudioDestination, String?) -> Unit = { dest, subTab ->
        if (subTab != null) {
            requestedSubTab = dest to subTab
        }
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
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("LoopCast Studio", style = MaterialTheme.typography.headlineSmall)
                        StatusLedBadge(
                            label = settings.operatingMode.label,
                            color = modeBadgeColor
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    WorkspaceGroup.entries.forEachIndexed { groupIdx, group ->
                        val items = StudioDestination.entries.filter { it.group == group }
                        if (groupIdx > 0) {
                            Spacer(Modifier.height(6.dp))
                        }
                        Text(
                            text = group.title.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp)
                        )
                        items.forEach { dest ->
                            NavigationDrawerItem(
                                label = {
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(dest.label, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = dest.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                selected = currentRoute == dest.route,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    navigateTo(dest, null)
                                },
                                icon = { Icon(dest.icon, contentDescription = dest.label) },
                                badge = if (dest == StudioDestination.LIVE_STREAMING && isLive) {
                                    { StatusLedBadge(label = "LIVE", color = BroadcastCrimson) }
                                } else null,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .testTag("drawer_nav_${dest.route}")
                            )
                        }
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
                                Text(
                                    text = currentDest.label,
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isLive) {
                                    StatusLedBadge(
                                        label = "LIVE",
                                        color = BroadcastCrimson,
                                        modifier = Modifier
                                            .clickable { navigateTo(StudioDestination.LIVE_STREAMING, "broadcast") }
                                            .testTag("topbar_live_badge")
                                    )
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
                                modifier = Modifier
                                    .padding(end = 12.dp)
                                    .clickable { navigateTo(StudioDestination.PROCESSING_ENV, "modes") }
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
                                    onClick = { navigateTo(dest, null) },
                                    icon = { Icon(dest.icon, contentDescription = dest.label) },
                                    label = { Text(dest.shortLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                                        onClick = { navigateTo(dest, null) },
                                        icon = { Icon(dest.icon, contentDescription = dest.label) },
                                        label = { Text(dest.shortLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) }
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
                                    StreamingWorkspaceScreen(
                                        viewModel = viewModel,
                                        requestedSubTab = requestedSubTab?.takeIf { it.first == StudioDestination.LIVE_STREAMING }?.second,
                                        onSubTabConsumed = { requestedSubTab = null }
                                    )
                                }
                                composable(StudioDestination.AUDIO_MIXER.route) {
                                    AudioMixerScreen(viewModel = viewModel)
                                }
                                composable(StudioDestination.DOWNLOADER.route) {
                                    DownloaderWorkspaceScreen(
                                        viewModel = viewModel,
                                        requestedSubTab = requestedSubTab?.takeIf { it.first == StudioDestination.DOWNLOADER }?.second,
                                        onSubTabConsumed = { requestedSubTab = null }
                                    )
                                }
                                composable(StudioDestination.CONVERTER.route) {
                                    MediaToolsWorkspaceScreen(
                                        viewModel = viewModel,
                                        requestedSubTab = requestedSubTab?.takeIf { it.first == StudioDestination.CONVERTER }?.second,
                                        onSubTabConsumed = { requestedSubTab = null }
                                    )
                                }
                                composable(StudioDestination.PROCESSING_ENV.route) {
                                    EngineWorkspaceScreen(
                                        viewModel = viewModel,
                                        requestedSubTab = requestedSubTab?.takeIf { it.first == StudioDestination.PROCESSING_ENV }?.second,
                                        onSubTabConsumed = { requestedSubTab = null }
                                    )
                                }
                                composable(StudioDestination.SETTINGS.route) {
                                    SettingsWorkspaceScreen(
                                        viewModel = viewModel,
                                        requestedSubTab = requestedSubTab?.takeIf { it.first == StudioDestination.SETTINGS }?.second,
                                        onSubTabConsumed = { requestedSubTab = null },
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
