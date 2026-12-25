package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.ConversionPresetEntity
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.LogEntryEntity
import com.example.data.local.LoopCastDatabase
import com.example.data.local.MediaItemEntity
import com.example.data.local.PairedPcEntity
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistEntryEntity
import com.example.data.local.RecordingHistoryEntity
import com.example.data.local.ScheduleEntity
import com.example.data.local.StreamProfileEntity
import com.example.data.local.StudioTaskEntity
import com.example.data.prefs.BuiltInEngineConfig
import com.example.data.prefs.PcServerProfileConfig
import com.example.data.prefs.StudioPreferences
import com.example.data.prefs.StudioSettings
import com.example.data.repository.StudioRepository
import com.example.ecosystem.EcosystemEvent
import com.example.ecosystem.StudioEcosystemManager
import com.example.engine.BuiltInAndroidEngine
import com.example.engine.EngineResult
import com.example.engine.LanMediaServer
import com.example.engine.MicAudioStreamer
import com.example.engine.MobileTermuxEngine
import com.example.engine.PcApiClient
import com.example.engine.PcDiscoveryClient
import com.example.engine.PcInstallerHttpServer
import com.example.engine.ProcessingEngine
import com.example.engine.RemotePcEngine
import com.example.engine.TermuxBridge
import com.example.model.ActiveDownloadProgress
import com.example.model.AudioMixerState
import com.example.model.AudioOutputFormat
import com.example.model.AudioRoutingMode
import com.example.model.BuiltInEngineStatus
import com.example.model.DiscoveredPcServer
import com.example.model.DownloadMode
import com.example.model.EncoderPreference
import com.example.model.LibraryStorageStats
import com.example.model.LoopMode
import com.example.model.MediaExportResult
import com.example.model.MediaProbeInfo
import com.example.model.MicSource
import com.example.model.ModeSwitchGuardState
import com.example.model.OperatingMode
import com.example.model.PairApprovalState
import com.example.model.PcInstallerServerStatus
import com.example.model.PcMediaFileDto
import com.example.model.PcServerStatus
import com.example.model.PlaylistSyncDto
import com.example.model.PlaylistSyncItemDto
import com.example.model.RemoteTaskDto
import com.example.model.ResolvedDownloadPlan
import com.example.model.ScheduleSyncDto
import com.example.model.ServerLogLineDto
import com.example.model.StreamRequest
import com.example.model.StreamTelemetry
import com.example.model.SystemHealthMetrics
import com.example.model.TaskStatus
import com.example.model.TaskType
import com.example.model.TermuxEnvironmentStatus
import com.example.model.TransferJobState
import com.example.model.TransferMethod
import com.example.model.TransitionType
import com.example.model.WatermarkConfig
import com.example.security.InputValidator
import com.example.security.MediaVaultState
import com.example.security.SecretVaultManager
import com.example.security.VaultAuthResult
import com.example.security.VaultLockType
import com.example.security.VaultSecuritySnapshot
import com.example.service.ScheduledTaskWorker
import com.example.service.StudioForegroundService
import com.example.storage.MediaExportManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class StudioBannerMessage(
    val text: String,
    val isError: Boolean = false,
    val troubleshooting: String? = null
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val database = LoopCastDatabase.getInstance(appContext)
    private val preferences = StudioPreferences(appContext)
    val repository = StudioRepository(appContext, database, preferences)

    // Reactive persistent state from Room & DataStore
    val settings: StateFlow<StudioSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, StudioSettings())

    val termuxBridge = TermuxBridge(
        context = appContext,
        consentProvider = { settings.value.termuxExternalExecutionConsent }
    )
    val mobileEngine = MobileTermuxEngine(appContext, termuxBridge)
    val builtInEngine = BuiltInAndroidEngine(appContext)
    val pcDiscoveryClient = PcDiscoveryClient(appContext)
    val pcApiClient = PcApiClient(appContext)
    val remotePcEngine = RemotePcEngine(pcApiClient)
    val lanMediaServer = LanMediaServer(appContext)
    val pcInstallerServer = PcInstallerHttpServer(appContext)
    val micAudioStreamer = MicAudioStreamer(appContext, pcApiClient)
    val ecosystem: StudioEcosystemManager by lazy {
        StudioEcosystemManager(
            context = appContext,
            pcApiClient = pcApiClient,
            onStatusBanner = { msg, isErr -> showBanner(msg, isError = isErr) }
        )
    }

    val streamProfiles: StateFlow<List<StreamProfileEntity>> = repository.streamProfiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mediaItems: StateFlow<List<MediaItemEntity>> = repository.mediaItems
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<PlaylistEntity>> = repository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlistEntries: StateFlow<List<PlaylistEntryEntity>> = repository.playlistEntries
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localTasks: StateFlow<List<StudioTaskEntity>> = repository.allTasks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pairedPcs: StateFlow<List<PairedPcEntity>> = repository.pairedPcs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val schedules: StateFlow<List<ScheduleEntity>> = repository.schedules
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val secretVaultManager = SecretVaultManager(appContext)
    val vaultSecurityState: StateFlow<VaultSecuritySnapshot> = secretVaultManager.state

    val downloadHistory: StateFlow<List<DownloadHistoryEntity>> = repository.downloadHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val personalMediaLibrary: StateFlow<List<DownloadHistoryEntity>> = repository.personalMediaLibrary
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Only emit vault/hidden entries while the matching lock is explicitly unlocked in memory.
    val vaultItems: StateFlow<List<DownloadHistoryEntity>> = combine(
        repository.vaultItems,
        secretVaultManager.state
    ) { items, sec ->
        if (sec.isVaultUnlocked) items else emptyList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val hiddenItems: StateFlow<List<DownloadHistoryEntity>> = combine(
        repository.hiddenItems,
        secretVaultManager.state
    ) { items, sec ->
        if (sec.isVaultUnlocked && sec.isHiddenUnlocked) items else emptyList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultCount: StateFlow<Int> = repository.vaultCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val hiddenCount: StateFlow<Int> = repository.hiddenCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val conversionPresets: StateFlow<List<ConversionPresetEntity>> = repository.conversionPresets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recordingHistory: StateFlow<List<RecordingHistoryEntity>> = repository.recordingHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentLogs: StateFlow<List<LogEntryEntity>> = repository.recentLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Live Engine States
    val termuxStatus: StateFlow<TermuxEnvironmentStatus> = mobileEngine.termuxStatus
    val builtInStatus: StateFlow<BuiltInEngineStatus> = builtInEngine.status
    val pcStatus: StateFlow<PcServerStatus> = remotePcEngine.pcStatus
    val pcInstallerStatus: StateFlow<PcInstallerServerStatus> = pcInstallerServer.status
    val pcPairingApprovalState: StateFlow<PairApprovalState?> = remotePcEngine.pairingApprovalState
    val pcPairingApprovalMessage: StateFlow<String?> = remotePcEngine.pairingApprovalMessage
    val discoveredPcs: StateFlow<List<DiscoveredPcServer>> = pcDiscoveryClient.discoveredServers
    val isScanningPcs: StateFlow<Boolean> = pcDiscoveryClient.isScanning
    val remoteTasks: StateFlow<List<RemoteTaskDto>> = remotePcEngine.remoteTasks
    val pcMediaFiles: StateFlow<List<PcMediaFileDto>> = remotePcEngine.pcMediaFiles
    val pcLogs: StateFlow<List<ServerLogLineDto>> = remotePcEngine.pcLogs

    val mobileTelemetry: StateFlow<StreamTelemetry> = mobileEngine.telemetry
    val builtInTelemetry: StateFlow<StreamTelemetry> = builtInEngine.telemetry
    val pcTelemetry: StateFlow<StreamTelemetry> = remotePcEngine.telemetry
    val mobileHealth: StateFlow<SystemHealthMetrics> = mobileEngine.systemHealth
    val builtInHealth: StateFlow<SystemHealthMetrics> = builtInEngine.systemHealth
    val pcHealth: StateFlow<SystemHealthMetrics> = remotePcEngine.systemHealth

    // Interactive Studio Controls State
    private val _audioMixer = MutableStateFlow(AudioMixerState())
    val audioMixer: StateFlow<AudioMixerState> = _audioMixer.asStateFlow()

    private val _watermark = MutableStateFlow(WatermarkConfig())
    val watermark: StateFlow<WatermarkConfig> = _watermark.asStateFlow()

    private val _probedDownload = MutableStateFlow<MediaProbeInfo?>(null)
    val probedDownload: StateFlow<MediaProbeInfo?> = _probedDownload.asStateFlow()

    private val _isProbingUrl = MutableStateFlow(false)
    val isProbingUrl: StateFlow<Boolean> = _isProbingUrl.asStateFlow()

    private val _transferQueue = MutableStateFlow<List<TransferJobState>>(emptyList())
    val transferQueue: StateFlow<List<TransferJobState>> = _transferQueue.asStateFlow()

    private val _lanServerUrl = MutableStateFlow<String?>(null)
    val lanServerUrl: StateFlow<String?> = _lanServerUrl.asStateFlow()

    private val _bannerMessage = MutableStateFlow<StudioBannerMessage?>(null)
    val bannerMessage: StateFlow<StudioBannerMessage?> = _bannerMessage.asStateFlow()

    private val _isRunningDiagnostics = MutableStateFlow(false)
    val isRunningDiagnostics: StateFlow<Boolean> = _isRunningDiagnostics.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _activeDownloads = MutableStateFlow<Map<String, ActiveDownloadProgress>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, ActiveDownloadProgress>> = _activeDownloads.asStateFlow()

    private val _libraryStorageStats = MutableStateFlow(mobileEngine.storageManager.getStorageStats())
    val libraryStorageStats: StateFlow<LibraryStorageStats> = _libraryStorageStats.asStateFlow()

    private val _activePlayerDownloadId = MutableStateFlow<String?>(null)
    val activePlayerDownloadId: StateFlow<String?> = _activePlayerDownloadId.asStateFlow()

    private val _activePlayerEntry = MutableStateFlow<DownloadHistoryEntity?>(null)
    val activePlayerEntry: StateFlow<DownloadHistoryEntity?> = _activePlayerEntry.asStateFlow()

    private val _pendingVaultMoveDownloadId = MutableStateFlow<String?>(null)
    val pendingVaultMoveDownloadId: StateFlow<String?> = _pendingVaultMoveDownloadId.asStateFlow()

    private val _pendingDuplicatePlan = MutableStateFlow<Pair<ResolvedDownloadPlan, DownloadHistoryEntity>?>(null)
    val pendingDuplicatePlan: StateFlow<Pair<ResolvedDownloadPlan, DownloadHistoryEntity>?> = _pendingDuplicatePlan.asStateFlow()

    private val _pendingModeSwitch = MutableStateFlow<ModeSwitchGuardState?>(null)
    val pendingModeSwitch: StateFlow<ModeSwitchGuardState?> = _pendingModeSwitch.asStateFlow()

    private val cancelledTransfers = mutableSetOf<String>()
    private var streamLifecycleJob: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch {
            repository.ensureDefaultConversionPresets()
            mobileEngine.refreshHealth()
            auditPersonalMediaLibrary(silent = true)
            val persisted = repository.settings.first()
            mobileEngine.refreshPermissionSnapshot(
                userConsentGranted = persisted.termuxExternalExecutionConsent,
                hasRequestedOnce = persisted.termuxPermissionRequestedOnce,
                shouldShowRationale = false
            )
            if (persisted.operatingMode == OperatingMode.BUILT_IN_ANDROID && persisted.builtInProfile.autoInitOnFirstLaunch) {
                builtInEngine.ensureInitialized()
            } else {
                builtInEngine.refreshHealth()
            }
            _audioMixer.update {
                it.copy(micPermissionGranted = micAudioStreamer.hasRecordAudioPermission())
            }
            ecosystem.initialize(watermarkProvider = { _watermark.value }, remotePcEngine = remotePcEngine)
            ecosystem.onModeChanged(
                mode = persisted.operatingMode,
                scope = viewModelScope,
                pcStatus = remotePcEngine.pcStatus.value,
                pcHealth = remotePcEngine.systemHealth.value,
                remotePcEngine = remotePcEngine
            )
        }
        viewModelScope.launch {
            ecosystem.eventBus.events.collect { evt ->
                if (evt is EcosystemEvent.PipelineLog) {
                    repository.log(evt.source, evt.level, evt.message)
                }
            }
        }
        viewModelScope.launch {
            mobileEngine.engineLogs.collect { log ->
                repository.log(log.source, log.level, log.message)
            }
        }
        viewModelScope.launch {
            builtInEngine.engineLogs.collect { log ->
                repository.log(log.source, log.level, log.message)
            }
        }
        viewModelScope.launch {
            remotePcEngine.engineLogs.collect { log ->
                repository.log(log.source, log.level, log.message)
            }
        }
        viewModelScope.launch {
            while (true) {
                mobileEngine.refreshHealth()
                if (settings.value.operatingMode == OperatingMode.BUILT_IN_ANDROID) {
                    builtInEngine.refreshHealth()
                }
                delay(8000L)
            }
        }
    }

    fun activeEngine(): ProcessingEngine = when (settings.value.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileEngine
        OperatingMode.BUILT_IN_ANDROID -> builtInEngine
        OperatingMode.MOBILE_PLUS_PC -> remotePcEngine
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    private fun showBanner(text: String, isError: Boolean = false, troubleshooting: String? = null) {
        _bannerMessage.value = StudioBannerMessage(text, isError, troubleshooting)
    }

    // --- Setup Wizard, Pre-Switch Guard & Isolated 3-Mode Switching ---

    fun collectActiveTasksForCurrentMode(): List<String> {
        val currentMode = settings.value.operatingMode
        val items = mutableListOf<String>()
        val activeIds = mutableSetOf<String>()

        _activeDownloads.value.values.forEach { dl ->
            activeIds += dl.taskId
            items += "Download: ${dl.title} (${dl.stage})"
        }
        _transferQueue.value
            .filter { it.status == TaskStatus.RUNNING || it.status == TaskStatus.STARTING || it.status == TaskStatus.QUEUED }
            .forEach { xfer ->
                activeIds += xfer.transferId
                items += "Transfer: ${xfer.fileName}"
            }

        val currentTel = activeEngine().telemetry.value
        if (currentTel.isLive) items += "Live Stream: ${currentTel.currentMediaName}"
        if (currentTel.isRecording) items += "Recording active"

        localTasks.value
            .filter { t ->
                !activeIds.contains(t.taskId) &&
                    t.engineDevice == currentMode.name &&
                    !runCatching { TaskStatus.valueOf(t.status).isTerminal }.getOrDefault(true)
            }
            .forEach { t ->
                items += "${t.taskType}: ${t.title}"
            }
        return items
    }

    fun requestOperatingModeChange(targetMode: OperatingMode) {
        if (targetMode == settings.value.operatingMode) return
        val active = collectActiveTasksForCurrentMode()
        if (active.isNotEmpty()) {
            _pendingModeSwitch.value = ModeSwitchGuardState(
                targetMode = targetMode,
                activeTasksSummary = active
            )
        } else {
            viewModelScope.launch {
                applyOperatingModeChange(targetMode)
            }
        }
    }

    fun confirmOperatingModeChange(stopActiveTasksFirst: Boolean) {
        val pending = _pendingModeSwitch.value ?: return
        _pendingModeSwitch.value = null
        viewModelScope.launch {
            if (stopActiveTasksFirst) {
                val engine = activeEngine()
                val dlIds = _activeDownloads.value.keys.toList()
                dlIds.forEach { id ->
                    if (settings.value.operatingMode == OperatingMode.MOBILE_ONLY) {
                        mobileEngine.downloadBridgeServer.requestCancel(id)
                    }
                    engine.cancelTask(id)
                    repository.updateTaskState(id, TaskStatus.CANCELLED.name, 0f, "Cancelled before mode switch")
                }
                _activeDownloads.value = emptyMap()
                _transferQueue.value
                    .filter { it.status == TaskStatus.RUNNING || it.status == TaskStatus.STARTING || it.status == TaskStatus.QUEUED }
                    .forEach { cancelledTransfers.add(it.transferId) }
                if (engine.telemetry.value.isLive) {
                    engine.stopStream()
                }
                if (engine.telemetry.value.isRecording) {
                    engine.stopRecording()
                }
                StudioForegroundService.stop(appContext)
            }
            applyOperatingModeChange(pending.targetMode)
        }
    }

    fun dismissPendingModeSwitch() {
        _pendingModeSwitch.value = null
    }

    fun setOperatingMode(mode: OperatingMode) {
        requestOperatingModeChange(mode)
    }

    private suspend fun applyOperatingModeChange(mode: OperatingMode) {
        // Strictly preserve existing Termux configuration, download history, media files, and per-mode profiles.
        repository.updateSettings { it.copy(operatingMode = mode) }
        repository.log("Studio", "INFO", "Switched active engine mode to ${mode.label} (existing profiles & media preserved)")
        when (mode) {
            OperatingMode.MOBILE_ONLY -> mobileEngine.refreshHealth()
            OperatingMode.BUILT_IN_ANDROID -> {
                if (settings.value.builtInProfile.autoInitOnFirstLaunch) {
                    builtInEngine.ensureInitialized()
                } else {
                    builtInEngine.refreshHealth()
                }
            }
            OperatingMode.MOBILE_PLUS_PC -> autoReconnectSavedPc()
        }
        ecosystem.onModeChanged(
            mode = mode,
            scope = viewModelScope,
            pcStatus = remotePcEngine.pcStatus.value,
            pcHealth = remotePcEngine.systemHealth.value,
            remotePcEngine = remotePcEngine
        )
        showBanner("Switched processing mode to ${mode.label}.")
    }

    fun completeSetupWizard(selectedMode: OperatingMode) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(setupCompleted = true, operatingMode = selectedMode) }
            repository.log("Setup", "INFO", "Setup wizard finished in ${selectedMode.label}.")
            when (selectedMode) {
                OperatingMode.MOBILE_ONLY -> mobileEngine.refreshHealth()
                OperatingMode.BUILT_IN_ANDROID -> builtInEngine.ensureInitialized()
                OperatingMode.MOBILE_PLUS_PC -> autoReconnectSavedPc()
            }
            ecosystem.onModeChanged(
                mode = selectedMode,
                scope = viewModelScope,
                pcStatus = remotePcEngine.pcStatus.value,
                pcHealth = remotePcEngine.systemHealth.value,
                remotePcEngine = remotePcEngine
            )
        }
    }

    // --- Mode 2 (Built-in Engine) Actions & Isolated Config ---

    fun initializeOrVerifyBuiltInEngine() {
        viewModelScope.launch {
            _isRunningDiagnostics.value = true
            when (val res = builtInEngine.ensureInitialized()) {
                is EngineResult.Success -> showBanner(res.data.diagnosticMessage, isError = !res.data.isReady)
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
            _isRunningDiagnostics.value = false
        }
    }

    fun updateBuiltInRuntime() {
        viewModelScope.launch {
            _isBusy.value = true
            when (val res = builtInEngine.updateYtDlp()) {
                is EngineResult.Success -> showBanner(res.data)
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
            _isBusy.value = false
        }
    }

    fun repairBuiltInRuntime() {
        viewModelScope.launch {
            _isBusy.value = true
            when (val res = builtInEngine.repairOrResetRuntime()) {
                is EngineResult.Success -> showBanner("Built-in Engine workspace repaired (${res.data.passedCheckCount}/${res.data.totalCheckCount} checks verified).")
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
            _isBusy.value = false
        }
    }

    fun updateBuiltInProfile(transform: (BuiltInEngineConfig) -> BuiltInEngineConfig) {
        viewModelScope.launch {
            preferences.updateBuiltInProfile(transform)
        }
    }

    fun updatePcServerProfile(transform: (PcServerProfileConfig) -> PcServerProfileConfig) {
        viewModelScope.launch {
            preferences.updatePcServerProfile(transform)
        }
    }

    fun startPcInstallerServer() {
        viewModelScope.launch {
            val status = pcInstallerServer.start(viewModelScope)
            if (status.running) {
                repository.log("PCInstaller", "INFO", "Started LAN PC Installer HTTP Server at ${status.baseUrl}")
                showBanner("PC Installer Portal active at http://${status.bindIp}:${status.port} (PIN: ${status.sessionPin}).")
            } else {
                showBanner(status.lastError ?: "Could not start PC Installer HTTP server.", isError = true)
            }
        }
    }

    fun stopPcInstallerServer() {
        pcInstallerServer.stop()
        showBanner("Stopped PC Installer HTTP server.")
    }

    fun setTermuxExternalExecutionConsent(granted: Boolean, shouldShowRationale: Boolean = false) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(termuxExternalExecutionConsent = granted) }
            repository.log(
                "TermuxSecurity",
                "INFO",
                if (granted) "User authorized LoopCast Termux RUN_COMMAND execution." else "User revoked LoopCast Termux RUN_COMMAND execution consent."
            )
            mobileEngine.refreshPermissionSnapshot(
                userConsentGranted = granted,
                hasRequestedOnce = settings.value.termuxPermissionRequestedOnce,
                shouldShowRationale = shouldShowRationale
            )
            if (granted && termuxBridge.hasRunCommandPermission()) {
                runTermuxDiagnostics(shouldShowRationale = shouldShowRationale, explicitConsentOverride = true)
            }
        }
    }

    fun onTermuxPermissionRequestResult(granted: Boolean, shouldShowRationale: Boolean) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(termuxPermissionRequestedOnce = true) }
            val consent = settings.value.termuxExternalExecutionConsent
            val updated = mobileEngine.refreshPermissionSnapshot(
                userConsentGranted = consent,
                hasRequestedOnce = true,
                shouldShowRationale = shouldShowRationale
            )
            if (granted) {
                repository.log("TermuxPerm", "INFO", "RUN_COMMAND permission granted by user.")
                if (consent) {
                    runTermuxDiagnostics(shouldShowRationale = shouldShowRationale)
                } else {
                    showBanner("RUN_COMMAND permission granted. Enable external execution consent and tap Verify Now.")
                }
            } else {
                repository.log("TermuxPerm", "WARN", "RUN_COMMAND permission denied by user.")
                showBanner(
                    text = updated.diagnosticMessage,
                    isError = true,
                    troubleshooting = updated.primaryRecoveryInstruction
                )
            }
        }
    }

    fun refreshTermuxStatusOnResume(shouldShowRationale: Boolean = false, autoVerifyIfNewlyGranted: Boolean = true) {
        viewModelScope.launch {
            val prev = termuxStatus.value
            val currentSettings = repository.settings.first()
            val updated = mobileEngine.refreshPermissionSnapshot(
                userConsentGranted = currentSettings.termuxExternalExecutionConsent,
                hasRequestedOnce = currentSettings.termuxPermissionRequestedOnce,
                shouldShowRationale = shouldShowRationale
            )
            val newlyGranted = !prev.runCommandPermissionGranted && updated.runCommandPermissionGranted
            if (autoVerifyIfNewlyGranted && newlyGranted && currentSettings.termuxExternalExecutionConsent) {
                runTermuxDiagnostics(shouldShowRationale = shouldShowRationale)
            }
        }
    }

    fun runTermuxDiagnostics(
        shouldShowRationale: Boolean = false,
        explicitConsentOverride: Boolean? = null
    ) {
        viewModelScope.launch {
            if (_isRunningDiagnostics.value) return@launch
            _isRunningDiagnostics.value = true
            val currentSettings = repository.settings.first()
            val consent = explicitConsentOverride ?: currentSettings.termuxExternalExecutionConsent
            val status = mobileEngine.runDiagnostics(
                userConsentGranted = consent,
                hasRequestedOnce = currentSettings.termuxPermissionRequestedOnce,
                shouldShowRationale = shouldShowRationale
            )
            _isRunningDiagnostics.value = false
            showBanner(
                text = status.diagnosticMessage,
                isError = !status.isFullyReady,
                troubleshooting = status.primaryRecoveryInstruction
            )
        }
    }

    // --- Remote PC Discovery, Pairing & Management ---

    fun scanForPcServers() {
        viewModelScope.launch {
            pcDiscoveryClient.startMdnsDiscovery()
            val found = pcDiscoveryClient.scanLanBroadcast()
            if (found.isEmpty()) {
                showBanner(
                    "No LoopCast PC Server replied on local Wi-Fi. Ensure the PC Server is running on the same network or enter its IP manually.",
                    isError = false
                )
            } else {
                showBanner("Discovered ${found.size} LoopCast PC Server(s) on local Wi-Fi.")
            }
        }
    }

    fun pairAndConnectPc(host: String, port: Int, useTls: Boolean, pairingCode: String) {
        viewModelScope.launch {
            _isBusy.value = true
            val deviceId = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
                ?: UUID.randomUUID().toString()
            when (val pairRes = remotePcEngine.pairWithPc(host, port, useTls, pairingCode, deviceId)) {
                is EngineResult.Success -> {
                    val paired = pairRes.data
                    val connectRes = remotePcEngine.connectToPc(host, port, useTls, paired.token, viewModelScope)
                    val health = remotePcEngine.pcStatus.value
                    repository.savePairedPc(
                        pcId = paired.pcId,
                        hostname = paired.hostname,
                        ipAddress = host,
                        port = port,
                        useTls = useTls,
                        rawToken = paired.token,
                        cpuInfo = health.cpuInfo,
                        gpuInfo = health.gpuInfo,
                        ffmpegVersion = health.ffmpegVersion,
                        ytdlpVersion = health.ytdlpVersion
                    )
                    if (connectRes is EngineResult.Success) {
                        remotePcEngine.fetchPcMediaFiles()
                        syncPcMediaIntoLibrary()
                        showBanner("Paired & connected to ${paired.hostname} ($host:$port).")
                    } else if (connectRes is EngineResult.Failure) {
                        showBanner(connectRes.reason, isError = true, troubleshooting = connectRes.troubleshooting)
                    }
                }
                is EngineResult.Failure -> {
                    showBanner(pairRes.reason, isError = true, troubleshooting = pairRes.troubleshooting)
                }
            }
            _isBusy.value = false
        }
    }

    fun connectSavedPc(pc: PairedPcEntity) {
        viewModelScope.launch {
            _isBusy.value = true
            val token = repository.decryptPcToken(pc)
            if (token.isBlank()) {
                showBanner("Saved authentication token could not be decrypted. Please re-pair.", isError = true)
                _isBusy.value = false
                return@launch
            }
            when (val res = remotePcEngine.connectToPc(pc.ipAddress, pc.port, pc.useTls, token, viewModelScope)) {
                is EngineResult.Success -> {
                    repository.updateSettings { it.copy(activePcId = pc.pcId) }
                    remotePcEngine.fetchPcMediaFiles()
                    syncPcMediaIntoLibrary()
                    showBanner("Connected to ${res.data.hostname}. Restored live server state.")
                }
                is EngineResult.Failure -> {
                    showBanner(res.reason, isError = true, troubleshooting = res.troubleshooting)
                }
            }
            _isBusy.value = false
        }
    }

    private suspend fun autoReconnectSavedPc() {
        val activeId = settings.value.activePcId
        val pc = if (activeId.isNotBlank()) repository.getPairedPc(activeId) else pairedPcs.value.firstOrNull()
        if (pc != null && !remotePcEngine.pcStatus.value.connected) {
            val token = repository.decryptPcToken(pc)
            if (token.isNotBlank()) {
                remotePcEngine.connectToPc(pc.ipAddress, pc.port, pc.useTls, token, viewModelScope)
            }
        }
    }

    fun disconnectPcKeepRunning() {
        remotePcEngine.disconnectKeepPcJobsRunning()
        showBanner("Disconnected controller. Active PC Server jobs continue running independently.")
    }

    fun revokeAndRemovePc(pc: PairedPcEntity) {
        viewModelScope.launch {
            if (remotePcEngine.pcStatus.value.connected && remotePcEngine.pcStatus.value.ipAddress == pc.ipAddress) {
                remotePcEngine.revokeCurrentToken()
            }
            repository.deletePairedPc(pc.pcId)
            showBanner("Revoked and removed paired PC ${pc.hostname}.")
        }
    }

    fun refreshPcServerInfo() {
        viewModelScope.launch {
            when (val res = remotePcEngine.refreshHealth()) {
                is EngineResult.Success -> {
                    remotePcEngine.restoreRemoteState()
                    remotePcEngine.fetchPcMediaFiles()
                    syncPcMediaIntoLibrary()
                    remotePcEngine.fetchRemoteLogs()
                    showBanner("Synced PC Server health, media library, tasks, and logs.")
                }
                is EngineResult.Failure -> showBanner(res.reason, isError = true, troubleshooting = res.troubleshooting)
            }
        }
    }

    fun restartRemotePcServer() {
        viewModelScope.launch {
            when (val res = remotePcEngine.requestServerRestart()) {
                is EngineResult.Success -> showBanner(res.data)
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
        }
    }

    fun stopRemotePcServer() {
        viewModelScope.launch {
            when (val res = remotePcEngine.requestServerStop()) {
                is EngineResult.Success -> showBanner(res.data)
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
        }
    }

    private suspend fun syncPcMediaIntoLibrary() {
        remotePcEngine.pcMediaFiles.value.forEach { file ->
            repository.registerPcMediaFile(
                relativePath = file.relativePath,
                name = file.name,
                sizeBytes = file.sizeBytes,
                sha256 = file.sha256
            )
        }
    }

    // --- Live Streaming & Automatic Error Recovery ---

    fun saveStreamProfile(
        id: Long = 0,
        name: String,
        platform: String,
        serverUrl: String,
        rawStreamKey: String,
        resolution: String,
        fps: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        encoderPreference: String
    ) {
        if (!InputValidator.isValidRtmpUrl(serverUrl)) {
            showBanner("Invalid RTMP/RTMPS URL. Example: rtmps://live-api-s.facebook.com:443/rtmp/", isError = true)
            return
        }
        viewModelScope.launch {
            repository.saveStreamProfile(
                id, name, platform, serverUrl, rawStreamKey,
                resolution, fps, videoBitrateKbps, audioBitrateKbps, encoderPreference
            )
            repository.log("Profiles", "INFO", "Saved encrypted stream profile '$name' ($platform).")
            showBanner("Saved streaming profile '$name' (key encrypted via AndroidKeyStore).")
        }
    }

    fun deleteStreamProfile(id: Long) {
        viewModelScope.launch {
            repository.deleteStreamProfile(id)
            showBanner("Deleted stream profile.")
        }
    }

    fun startLiveStream(
        profile: StreamProfileEntity,
        selectedMediaUuids: List<String>,
        loopMode: LoopMode,
        loopCount: Int,
        transitionType: TransitionType,
        transitionDurationSec: Float,
        recordSimultaneously: Boolean,
        recordingFormat: String
    ) {
        streamLifecycleJob?.cancel()
        streamLifecycleJob = viewModelScope.launch {
            launchLiveStreamInternal(
                profile = profile,
                selectedMediaUuids = selectedMediaUuids,
                loopMode = loopMode,
                loopCount = loopCount,
                transitionType = transitionType,
                transitionDurationSec = transitionDurationSec,
                recordSimultaneously = recordSimultaneously,
                recordingFormat = recordingFormat
            )
        }
    }

    fun restartLiveStream(
        profile: StreamProfileEntity,
        selectedMediaUuids: List<String>,
        loopMode: LoopMode,
        loopCount: Int,
        transitionType: TransitionType,
        transitionDurationSec: Float,
        recordSimultaneously: Boolean,
        recordingFormat: String
    ) {
        streamLifecycleJob?.cancel()
        streamLifecycleJob = viewModelScope.launch {
            val mode = settings.value.operatingMode
            val previousTaskId = activeEngine().telemetry.value.activeTaskId
            activeEngine().stopStream()
            if (!previousTaskId.isNullOrBlank()) {
                repository.updateTaskState(previousTaskId, TaskStatus.CANCELLED.name, 1f, null)
            }
            if (mode == OperatingMode.MOBILE_ONLY || mode == OperatingMode.BUILT_IN_ANDROID) {
                StudioForegroundService.stop(appContext)
            }
            delay(350L)
            launchLiveStreamInternal(
                profile = profile,
                selectedMediaUuids = selectedMediaUuids,
                loopMode = loopMode,
                loopCount = loopCount,
                transitionType = transitionType,
                transitionDurationSec = transitionDurationSec,
                recordSimultaneously = recordSimultaneously,
                recordingFormat = recordingFormat
            )
        }
    }

    private suspend fun launchLiveStreamInternal(
        profile: StreamProfileEntity,
        selectedMediaUuids: List<String>,
        loopMode: LoopMode,
        loopCount: Int,
        transitionType: TransitionType,
        transitionDurationSec: Float,
        recordSimultaneously: Boolean,
        recordingFormat: String
    ) {
        val mode = settings.value.operatingMode
        val streamKey = repository.decryptStreamKey(profile)
        if (streamKey.isBlank()) {
            showBanner("Stream key is empty for '${profile.name}'. Edit the profile and add your stream key.", isError = true)
            return
        }
        if (selectedMediaUuids.isEmpty()) {
            showBanner("Select at least one video or playlist before starting a live stream.", isError = true)
            return
        }

        val allMedia = mediaItems.value.associateBy { it.mediaUuid }
        val resolvedPaths = mutableListOf<String>()
        val missingNames = mutableListOf<String>()

        for (uuid in selectedMediaUuids) {
            val item = allMedia[uuid] ?: continue
            if (mode == OperatingMode.MOBILE_PLUS_PC) {
                val pcPath = item.pcRelativePath
                if (!pcPath.isNullOrBlank() && item.isAvailableOnPc) {
                    resolvedPaths += pcPath
                } else if (item.localContentUri != null && settings.value.defaultTransferMethod != TransferMethod.UPLOAD_TO_PC) {
                    ensureLanServerStarted()
                    val lanUrl = lanMediaServer.registerMedia(item.mediaUuid, Uri.parse(item.localContentUri))
                    if (lanUrl != null) resolvedPaths += lanUrl else missingNames += item.displayName
                } else {
                    missingNames += item.displayName
                }
            } else {
                val staged = stageMobileUriForTermux(item)
                if (staged != null) resolvedPaths += staged else missingNames += item.displayName
            }
        }

        if (missingNames.isNotEmpty() || resolvedPaths.isEmpty()) {
            val hint = if (mode == OperatingMode.MOBILE_PLUS_PC) {
                "Upload these files to the PC in Playlists -> Transfer, or switch Transfer Method to Direct LAN Media Access."
            } else {
                "Re-pick missing local files in Playlists & Media Library."
            }
            showBanner(
                "Unavailable media on ${mode.label}: ${missingNames.joinToString(", ")}",
                isError = true,
                troubleshooting = hint
            )
            return
        }

        val taskId = "stream_${UUID.randomUUID().toString().take(8)}"
        val recPath = if (recordSimultaneously) {
            when (mode) {
                OperatingMode.MOBILE_ONLY ->
                    "${settings.value.termuxWorkDir.trimEnd('/')}/recordings/rec_${System.currentTimeMillis()}.$recordingFormat"
                OperatingMode.BUILT_IN_ANDROID ->
                    File(builtInEngine.recordingsDir, "rec_${System.currentTimeMillis()}.$recordingFormat").absolutePath
                OperatingMode.MOBILE_PLUS_PC ->
                    "recordings/rec_${System.currentTimeMillis()}.$recordingFormat"
            }
        } else null

        val request = StreamRequest(
            taskId = taskId,
            profileId = profile.id,
            platformName = profile.platform,
            serverUrl = profile.serverUrl,
            streamKey = streamKey,
            mediaPaths = resolvedPaths,
            resolution = profile.resolution,
            fps = profile.fps,
            videoBitrateKbps = profile.videoBitrateKbps,
            audioBitrateKbps = profile.audioBitrateKbps,
            encoderPreference = runCatching { EncoderPreference.valueOf(profile.encoderPreference) }
                .getOrDefault(EncoderPreference.AUTOMATIC),
            loopMode = loopMode,
            loopCount = loopCount,
            transitionType = transitionType,
            transitionDurationSec = transitionDurationSec,
            audioMixer = _audioMixer.value,
            watermark = _watermark.value,
            recordSimultaneously = recordSimultaneously,
            recordingFormat = recordingFormat,
            recordingOutputPath = recPath
        )

        repository.upsertTask(
            StudioTaskEntity(
                taskId = taskId,
                engineDevice = mode.name,
                taskType = TaskType.STREAM.name,
                status = TaskStatus.STARTING.name,
                title = "${profile.name} (${loopMode.label})",
                outputPath = recPath
            )
        )

        val isLocalMobileMode = mode == OperatingMode.MOBILE_ONLY || mode == OperatingMode.BUILT_IN_ANDROID
        if (isLocalMobileMode) {
            StudioForegroundService.start(
                appContext,
                title = "LoopCast Live: ${profile.name}",
                body = "${mode.label} • ${profile.resolution} @ ${profile.fps}fps",
                includeMic = _audioMixer.value.micEnabled
            )
        }

        val policy = settings.value.recoveryPolicy
        var attempt = 0
        var finalResult: EngineResult<String> = EngineResult.Failure("Not started")
        try {
            while (attempt <= (if (policy.enabled) policy.maxRetries else 0)) {
                finalResult = activeEngine().startStream(request)
                if (finalResult is EngineResult.Success) break
                val failure = finalResult as EngineResult.Failure
                if (!isRetryableStreamFailure(failure.reason)) break
                attempt++
                if (!policy.enabled || attempt > policy.maxRetries) break
                val backoffSec = (policy.initialBackoffSec * (1 shl (attempt - 1))).coerceAtMost(policy.maxBackoffSec)
                repository.updateTaskState(taskId, TaskStatus.RECOVERING.name, 0f, "Retry $attempt/${policy.maxRetries} in ${backoffSec}s")
                repository.log("Recovery", "WARN", "Transient stream error; safe retry $attempt/${policy.maxRetries} in ${backoffSec}s.")
                delay(backoffSec * 1000L)
            }
        } catch (ce: CancellationException) {
            repository.updateTaskState(taskId, TaskStatus.CANCELLED.name, 0f, "Cancelled before live start")
            if (isLocalMobileMode) StudioForegroundService.stop(appContext)
            throw ce
        }

        when (val res = finalResult) {
            is EngineResult.Success -> {
                repository.updateTaskState(taskId, TaskStatus.RUNNING.name, 0f, null)
                showBanner(res.message)
            }
            is EngineResult.Failure -> {
                repository.updateTaskState(taskId, TaskStatus.FAILED.name, 0f, res.reason)
                if (isLocalMobileMode) StudioForegroundService.stop(appContext)
                showBanner(res.reason, isError = true, troubleshooting = res.troubleshooting)
            }
        }
    }

    private fun isRetryableStreamFailure(reason: String): Boolean {
        val lower = reason.lowercase()
        val nonRetryable = lower.contains("invalid") ||
            lower.contains("not connected") ||
            lower.contains("not ready") ||
            lower.contains("consent") ||
            lower.contains("permission") ||
            lower.contains("blocked unsafe") ||
            lower.contains("not found") ||
            lower.contains("rejected") ||
            lower.contains("badname") ||
            lower.contains("empty") ||
            lower.contains("unsupported")
        return !nonRetryable
    }

    fun stopLiveStream() {
        streamLifecycleJob?.cancel()
        streamLifecycleJob = null
        viewModelScope.launch {
            val mode = settings.value.operatingMode
            val currentTaskId = activeEngine().telemetry.value.activeTaskId
            val res = activeEngine().stopStream()
            if (mode == OperatingMode.MOBILE_ONLY || mode == OperatingMode.BUILT_IN_ANDROID) {
                StudioForegroundService.stop(appContext)
            }
            if (!currentTaskId.isNullOrBlank()) {
                repository.updateTaskState(currentTaskId, TaskStatus.CANCELLED.name, 1f, null)
            }
            when (res) {
                is EngineResult.Success -> showBanner(res.message.ifBlank { "Stream stopped." })
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
        }
    }

    private suspend fun stageMobileUriForTermux(item: MediaItemEntity): String? = withContext(Dispatchers.IO) {
        val uriStr = item.localContentUri?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
        val uri = Uri.parse(uriStr)
        when (uri.scheme?.lowercase()) {
            "content" -> {
                val readable = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { true } ?: false
                }.getOrDefault(false)
                if (readable) uriStr else null
            }
            "file", null -> {
                val path = if (uri.scheme == "file") uri.path else uriStr
                val file = path?.let(::File)
                if (file != null && file.exists() && file.isFile && file.canRead() && file.length() > 0L) {
                    file.absolutePath
                } else {
                    null
                }
            }
            else -> null
        }
    }

    // --- Media Library, Playlists & Mobile-to-PC Transfer ---

    fun importMediaUris(uris: List<Uri>) {
        viewModelScope.launch {
            var count = 0
            uris.forEach { uri ->
                runCatching {
                    repository.importLocalMediaFromUri(uri)
                    count++
                }
            }
            showBanner("Imported $count video file(s) into Unified Media Library.")
        }
    }

    fun verifyMediaLibrary() {
        viewModelScope.launch {
            val missing = repository.verifyLocalMediaFiles()
            if (remotePcEngine.pcStatus.value.connected) {
                remotePcEngine.fetchPcMediaFiles()
                syncPcMediaIntoLibrary()
            }
            showBanner(
                if (missing == 0) "All media files verified accessible."
                else "Validation found $missing inaccessible local file(s). Re-select them via SAF.",
                isError = missing > 0
            )
        }
    }

    fun deleteMediaItem(uuid: String) {
        viewModelScope.launch { repository.deleteMediaItem(uuid) }
    }

    fun createPlaylist(name: String, loopMode: LoopMode) {
        viewModelScope.launch {
            repository.createPlaylist(name, loopMode.name)
            showBanner("Created playlist '$name'.")
        }
    }

    fun updatePlaylist(playlist: PlaylistEntity) {
        viewModelScope.launch { repository.updatePlaylist(playlist) }
    }

    fun duplicatePlaylist(id: Long) {
        viewModelScope.launch {
            repository.duplicatePlaylist(id)
            showBanner("Duplicated playlist.")
        }
    }

    fun deletePlaylist(id: Long) {
        viewModelScope.launch { repository.deletePlaylist(id) }
    }

    fun addMediaToPlaylist(playlistId: Long, mediaUuid: String) {
        viewModelScope.launch { repository.addMediaToPlaylist(playlistId, mediaUuid) }
    }

    fun togglePlaylistEntry(entry: PlaylistEntryEntity) {
        viewModelScope.launch { repository.togglePlaylistEntry(entry) }
    }

    fun removePlaylistEntry(entryId: Long) {
        viewModelScope.launch { repository.removePlaylistEntry(entryId) }
    }

    fun movePlaylistEntry(playlistId: Long, entryId: Long, moveUp: Boolean) {
        viewModelScope.launch { repository.movePlaylistEntry(playlistId, entryId, moveUp) }
    }

    fun toggleLanMediaServer() {
        if (lanMediaServer.isRunning) {
            lanMediaServer.stop()
            _lanServerUrl.value = null
            showBanner("Stopped Direct LAN Media Server.")
        } else {
            ensureLanServerStarted()
        }
    }

    private fun ensureLanServerStarted() {
        if (lanMediaServer.isRunning) {
            _lanServerUrl.value = "http://${lanMediaServer.bindIp}:${lanMediaServer.port}"
            return
        }
        val url = lanMediaServer.start(viewModelScope)
        _lanServerUrl.value = url
        if (url != null) {
            showBanner("Direct LAN Media Server active at $url (token authenticated, byte-range enabled).")
        } else {
            showBanner("Could not bind LAN Media Server. Connect to a local Wi-Fi network.", isError = true)
        }
    }

    fun transferMediaToPc(
        item: MediaItemEntity,
        method: TransferMethod = settings.value.defaultTransferMethod,
        destinationFolder: String = "uploads"
    ) {
        viewModelScope.launch {
            if (!remotePcEngine.pcStatus.value.connected) {
                showBanner("Connect to a paired PC Server before transferring media.", isError = true)
                return@launch
            }
            val uriStr = item.localContentUri
            if (uriStr.isNullOrBlank()) {
                showBanner("File '${item.displayName}' has no local phone URI to transfer.", isError = true)
                return@launch
            }
            val effectiveMethod = when (method) {
                TransferMethod.HYBRID ->
                    if (item.sizeBytes > 25L * 1024L * 1024L || item.durationMs > 120_000L) TransferMethod.UPLOAD_TO_PC
                    else TransferMethod.DIRECT_LAN
                else -> method
            }

            if (effectiveMethod == TransferMethod.DIRECT_LAN) {
                ensureLanServerStarted()
                val lanUrl = lanMediaServer.registerMedia(item.mediaUuid, Uri.parse(uriStr))
                if (lanUrl != null) {
                    showBanner("Registered '${item.displayName}' for Direct LAN streaming ($lanUrl).")
                }
                return@launch
            }

            val transferId = "xfer_${UUID.randomUUID().toString().take(8)}"
            val initialJob = TransferJobState(
                transferId = transferId,
                mediaUuid = item.mediaUuid,
                fileName = item.displayName,
                method = TransferMethod.UPLOAD_TO_PC,
                totalBytes = item.sizeBytes,
                transferredBytes = 0L,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                status = TaskStatus.RUNNING,
                destinationFolder = destinationFolder
            )
            _transferQueue.update { listOf(initialJob) + it }
            repository.upsertTask(
                StudioTaskEntity(
                    taskId = transferId,
                    engineDevice = OperatingMode.MOBILE_PLUS_PC.name,
                    taskType = TaskType.TRANSFER.name,
                    status = TaskStatus.RUNNING.name,
                    title = "Upload ${item.displayName} -> PC/$destinationFolder"
                )
            )

            val res = pcApiClient.uploadMediaFile(
                contentUri = Uri.parse(uriStr),
                fileName = item.displayName,
                destinationFolder = destinationFolder,
                totalBytes = item.sizeBytes,
                isCancelled = { cancelledTransfers.contains(transferId) },
                onProgress = { sent, speed, eta ->
                    _transferQueue.update { queue ->
                        queue.map { j ->
                            if (j.transferId == transferId) {
                                j.copy(transferredBytes = sent, speedBytesPerSec = speed, etaSeconds = eta)
                            } else j
                        }
                    }
                }
            )

            when (res) {
                is EngineResult.Success -> {
                    val verified = res.data
                    repository.updateMediaPcPath(item.mediaUuid, verified.relativePath, verified.sha256)
                    _transferQueue.update { queue ->
                        queue.map { j ->
                            if (j.transferId == transferId) {
                                j.copy(
                                    transferredBytes = verified.sizeBytes,
                                    totalBytes = verified.sizeBytes,
                                    status = TaskStatus.COMPLETED,
                                    sha256 = verified.sha256
                                )
                            } else j
                        }
                    }
                    repository.updateTaskState(transferId, TaskStatus.COMPLETED.name, 1f, null)
                    remotePcEngine.fetchPcMediaFiles()
                    showBanner("Uploaded & SHA-256 verified '${item.displayName}' on PC (${verified.relativePath}).")
                }
                is EngineResult.Failure -> {
                    val cancelled = cancelledTransfers.remove(transferId)
                    val status = if (cancelled) TaskStatus.CANCELLED else TaskStatus.FAILED
                    _transferQueue.update { queue ->
                        queue.map { j ->
                            if (j.transferId == transferId) j.copy(status = status, error = res.reason) else j
                        }
                    }
                    repository.updateTaskState(transferId, status.name, 0f, res.reason)
                    showBanner(res.reason, isError = !cancelled)
                }
            }
        }
    }

    fun cancelTransfer(transferId: String) {
        cancelledTransfers.add(transferId)
    }

    fun syncPlaylistToPc(playlist: PlaylistEntity) {
        viewModelScope.launch {
            if (!remotePcEngine.pcStatus.value.connected) {
                showBanner("Connect to a paired PC Server before synchronizing playlists.", isError = true)
                return@launch
            }
            val entries = playlistEntries.value.filter { it.playlistId == playlist.id }.sortedBy { it.orderIndex }
            val mediaMap = mediaItems.value.associateBy { it.mediaUuid }
            val syncItems = entries.mapNotNull { entry ->
                val media = mediaMap[entry.mediaUuid] ?: return@mapNotNull null
                val lanUrl = if (media.pcRelativePath == null && media.localContentUri != null && lanMediaServer.isRunning) {
                    lanMediaServer.registerMedia(media.mediaUuid, Uri.parse(media.localContentUri))
                } else null
                PlaylistSyncItemDto(
                    mediaUuid = media.mediaUuid,
                    displayName = media.displayName,
                    pcRelativePath = media.pcRelativePath,
                    lanUrl = lanUrl,
                    orderIndex = entry.orderIndex,
                    enabled = entry.enabled
                )
            }
            val missing = syncItems.filter { it.enabled && it.pcRelativePath.isNullOrBlank() && it.lanUrl.isNullOrBlank() }
            if (missing.isNotEmpty()) {
                showBanner(
                    "Cannot sync playlist: ${missing.size} file(s) not on PC yet (${missing.joinToString { it.displayName }}). Upload them or enable Direct LAN Server.",
                    isError = true
                )
                return@launch
            }
            val dto = PlaylistSyncDto(
                playlistId = playlist.id,
                name = playlist.name,
                loopMode = playlist.loopMode,
                loopCount = playlist.loopCount,
                transitionType = playlist.transitionType,
                transitionDurationSec = playlist.transitionDurationSec,
                videoVolume = playlist.videoVolume,
                micVolume = playlist.micVolume,
                items = syncItems
            )
            when (val res = remotePcEngine.syncPlaylist(dto)) {
                is EngineResult.Success -> {
                    repository.updatePlaylist(playlist.copy(syncedWithPc = true))
                    showBanner("Synchronized playlist '${playlist.name}' (${syncItems.size} items) to PC Server.")
                }
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
        }
    }

    // --- Audio Mixer & Real Microphone Capture ---

    fun updateAudioMixerState(transform: (AudioMixerState) -> AudioMixerState) {
        val next = transform(_audioMixer.value)
        _audioMixer.value = next
        viewModelScope.launch {
            activeEngine().updateAudioMixer(next)
        }
    }

    fun setAudioRoutingMode(mode: AudioRoutingMode) {
        updateAudioMixerState { current ->
            when (mode) {
                AudioRoutingMode.VIDEO_ONLY -> current.copy(routingMode = mode, videoAudioEnabled = true, videoMuted = false, micEnabled = false)
                AudioRoutingMode.MIC_ONLY -> current.copy(routingMode = mode, videoAudioEnabled = false, micEnabled = true, micMuted = false)
                AudioRoutingMode.BOTH -> current.copy(routingMode = mode, videoAudioEnabled = true, videoMuted = false, micEnabled = true, micMuted = false)
                AudioRoutingMode.MUTED -> current.copy(routingMode = mode, videoMuted = true, micMuted = true)
            }
        }
    }

    fun onMicPermissionResult(granted: Boolean) {
        _audioMixer.update { it.copy(micPermissionGranted = granted) }
        if (!granted) {
            showBanner("Microphone permission denied. Audio capture and phone-to-PC mic transport require RECORD_AUDIO.", isError = true)
        }
    }

    fun toggleLiveMicCapture() {
        val state = _audioMixer.value
        val wasCapturing = ecosystem.proAudioMixer.isMicCapturing || micAudioStreamer.isCapturing
        if (wasCapturing) {
            if (ecosystem.proAudioMixer.isMicCapturing) {
                ecosystem.proAudioMixer.stopMicCapture()
            }
            micAudioStreamer.stopCapture()
            _audioMixer.update {
                it.copy(micEnabled = false, micLevelDb = -60f, micClipping = false, micTransportConnected = false)
            }
            showBanner("Microphone capture stopped.")
            return
        }
        val streamToPc = settings.value.operatingMode == OperatingMode.MOBILE_PLUS_PC &&
            state.transmitPhoneMicToPc &&
            remotePcEngine.pcStatus.value.connected

        val started = ecosystem.toggleUnifiedMic(
            scope = viewModelScope,
            audioMixer = state.copy(transmitPhoneMicToPc = streamToPc)
        ) { levelDb, clipping, pcConnected ->
            _audioMixer.update {
                it.copy(
                    micEnabled = true,
                    micLevelDb = levelDb,
                    micClipping = clipping,
                    micTransportConnected = pcConnected
                )
            }
        }
        if (started) {
            showBanner(
                if (streamToPc) "Android mic active with voice DSP & streaming PCM to PC Server."
                else "Android microphone active with DSP noise suppression & real-time VU metering."
            )
        } else {
            showBanner("Could not start microphone capture. Grant RECORD_AUDIO permission.", isError = true)
        }
    }

    fun updateWatermark(transform: (WatermarkConfig) -> WatermarkConfig) {
        _watermark.update(transform)
    }

    // --- Advanced Downloader (yt-dlp) ---

    fun probeDownloadUrl(url: String) {
        viewModelScope.launch {
            if (!InputValidator.isValidDownloadUrl(url)) {
                showBanner("Enter a valid http:// or https:// media URL.", isError = true)
                return@launch
            }
            _isProbingUrl.value = true
            _probedDownload.value = null
            try {
                when (val res = activeEngine().probeDownloadUrl(url.trim())) {
                    is EngineResult.Success -> {
                        _probedDownload.value = res.data
                        showBanner("Extracted ${res.data.formats.size} format(s) for '${res.data.title}'.")
                    }
                    is EngineResult.Failure -> {
                        showBanner(res.reason, isError = true, troubleshooting = res.troubleshooting)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = "Metadata probe failed (${t::class.java.simpleName}): ${t.message ?: "Unexpected error"}"
                runCatching { repository.log("Downloader", "ERROR", "$msg\n${t.stackTraceToString()}") }
                showBanner(msg, isError = true)
            } finally {
                _isProbingUrl.value = false
            }
        }
    }

    fun startDownloadTask(
        url: String,
        title: String,
        formatId: String,
        audioOnly: Boolean,
        extractMp3: Boolean,
        remuxMp4: Boolean,
        downloadMode: DownloadMode? = null
    ) {
        val mode = downloadMode ?: if (audioOnly) DownloadMode.AUDIO_ONLY else DownloadMode.VIDEO_AUDIO
        val isAudio = mode == DownloadMode.AUDIO_ONLY
        val isVideoOnly = mode == DownloadMode.VIDEO_ONLY
        val audioFmt = if (isAudio) {
            if (extractMp3) AudioOutputFormat.MP3 else AudioOutputFormat.M4A
        } else null
        val selector = when {
            formatId.isNotBlank() -> formatId
            isAudio -> "bestaudio/best"
            isVideoOnly -> "bestvideo[ext=mp4]/bestvideo/best"
            else -> "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
        }
        val plan = ResolvedDownloadPlan(
            url = url.trim(),
            videoId = "",
            title = title.ifBlank { url.trim() },
            channelName = "",
            thumbnailUrl = null,
            durationSeconds = 0L,
            mode = mode,
            resolutionLabel = when {
                isAudio -> audioFmt?.label ?: "Audio"
                isVideoOnly -> "Best Video Only"
                else -> "Best Available"
            },
            ytDlpFormatSelector = selector,
            targetExtension = when {
                isAudio -> audioFmt?.extension ?: "m4a"
                isVideoOnly -> "mp4"
                remuxMp4 -> "mp4"
                else -> "mkv"
            },
            mergeOutputFormat = if (!isAudio && !isVideoOnly && remuxMp4) "mp4" else null,
            extractAudioFormat = audioFmt,
            requiresFfmpeg = (!isAudio && !isVideoOnly && remuxMp4) || (isAudio && extractMp3),
            expectedSizeBytes = null
        )
        requestAdvancedDownload(plan, allowDuplicate = true)
    }

    fun requestAdvancedDownload(
        plan: ResolvedDownloadPlan,
        allowDuplicate: Boolean = false
    ) {
        viewModelScope.launch {
            if (!InputValidator.isValidDownloadUrl(plan.url)) {
                showBanner("Enter a valid http:// or https:// media URL.", isError = true)
                return@launch
            }
            if (!allowDuplicate) {
                val existing = repository.findCompletedDuplicate(
                    videoId = plan.videoId,
                    url = plan.url,
                    downloadMode = plan.mode.name,
                    resolution = plan.resolutionLabel,
                    formatExt = plan.targetExtension
                )
                val existsOnDisk = if (existing != null && existing.outputPath.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        runCatching { File(existing.outputPath).exists() }.getOrDefault(false)
                    }
                } else {
                    false
                }
                if (existing != null && existsOnDisk) {
                    _pendingDuplicatePlan.value = plan to existing
                    return@launch
                }
            }
            executeAdvancedDownload(plan)
        }
    }

    fun confirmDuplicateDownload() {
        val pending = _pendingDuplicatePlan.value ?: return
        _pendingDuplicatePlan.value = null
        viewModelScope.launch {
            executeAdvancedDownload(pending.first)
        }
    }

    fun dismissDuplicateDownload() {
        _pendingDuplicatePlan.value = null
    }

    private suspend fun executeAdvancedDownload(plan: ResolvedDownloadPlan) {
        val opMode = settings.value.operatingMode
        val taskId = "dl_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        val isAudioOnly = plan.mode == DownloadMode.AUDIO_ONLY

        val initialProgress = ActiveDownloadProgress(
            taskId = taskId,
            title = plan.title,
            url = plan.url,
            mode = plan.mode,
            resolutionLabel = plan.resolutionLabel,
            stage = "Preparing download",
            progressPercent = 0f,
            downloadedBytes = 0L,
            totalBytes = plan.expectedSizeBytes ?: 0L
        )
        _activeDownloads.update { it + (taskId to initialProgress) }

        try {
            repository.upsertTask(
                StudioTaskEntity(
                    taskId = taskId,
                    engineDevice = opMode.name,
                    taskType = TaskType.DOWNLOAD.name,
                    status = TaskStatus.RUNNING.name,
                    title = "${plan.title} (${plan.resolutionLabel})"
                )
            )
            repository.saveDownloadHistory(
                DownloadHistoryEntity(
                    downloadId = taskId,
                    url = plan.url,
                    title = plan.title,
                    formatId = plan.ytDlpFormatSelector,
                    audioOnly = isAudioOnly,
                    outputPath = "",
                    engineDevice = opMode.name,
                    status = TaskStatus.RUNNING.name,
                    fileSizeBytes = plan.expectedSizeBytes ?: 0L,
                    errorMessage = null,
                    createdAt = now,
                    videoId = plan.videoId,
                    channelName = plan.channelName,
                    thumbnailUrl = plan.thumbnailUrl,
                    downloadMode = plan.mode.name,
                    resolution = plan.resolutionLabel,
                    formatExt = plan.targetExtension,
                    durationSeconds = plan.durationSeconds,
                    lastPlaybackPositionMs = 0L,
                    sha256Checksum = null,
                    isVerifiedPlayable = false
                )
            )

            val isLocalMobileMode = opMode == OperatingMode.MOBILE_ONLY || opMode == OperatingMode.BUILT_IN_ANDROID
            if (isLocalMobileMode) {
                StudioForegroundService.start(
                    appContext,
                    title = "LoopCast Download: ${plan.title.take(36)}",
                    body = "${plan.mode.shortLabel} • ${plan.resolutionLabel} • ${opMode.shortLabel}",
                    includeMic = false,
                    dataSyncOnly = true
                )
            }

            val result = try {
                activeEngine().startAdvancedDownload(
                    taskId = taskId,
                    plan = plan,
                    onProgress = { progress ->
                        _activeDownloads.update { map ->
                            if (map.containsKey(taskId)) map + (taskId to progress) else map
                        }
                    }
                )
            } finally {
                _activeDownloads.update { it - taskId }
                if (isLocalMobileMode &&
                    _activeDownloads.value.isEmpty() &&
                    !mobileTelemetry.value.isLive &&
                    !mobileTelemetry.value.isRecording &&
                    !builtInTelemetry.value.isLive &&
                    !builtInTelemetry.value.isRecording
                ) {
                    StudioForegroundService.stop(appContext)
                }
            }
            refreshLibraryStorageStats()

            when (result) {
                is EngineResult.Success -> {
                    val done = result.data
                    val finalStatus = when {
                        isLocalMobileMode && done.isVerifiedPlayable -> TaskStatus.COMPLETED.name
                        opMode == OperatingMode.MOBILE_PLUS_PC -> TaskStatus.COMPLETED.name
                        else -> TaskStatus.FAILED.name
                    }
                    repository.updateTaskState(
                        taskId,
                        finalStatus,
                        if (finalStatus == TaskStatus.COMPLETED.name) 1f else 0.1f,
                        null
                    )
                    val historyEntry = DownloadHistoryEntity(
                        downloadId = taskId,
                        url = plan.url,
                        title = plan.title,
                        formatId = plan.ytDlpFormatSelector,
                        audioOnly = isAudioOnly,
                        outputPath = done.localFilePath,
                        engineDevice = opMode.name,
                        status = finalStatus,
                        fileSizeBytes = done.fileSizeBytes,
                        errorMessage = null,
                        createdAt = now,
                        videoId = plan.videoId,
                        channelName = plan.channelName,
                        thumbnailUrl = plan.thumbnailUrl,
                        downloadMode = plan.mode.name,
                        resolution = done.resolutionLabel,
                        formatExt = done.formatExt,
                        durationSeconds = done.durationSeconds,
                        lastPlaybackPositionMs = 0L,
                        sha256Checksum = done.sha256Checksum,
                        isVerifiedPlayable = done.isVerifiedPlayable
                    )
                    repository.saveDownloadHistory(historyEntry)
                    if (finalStatus == TaskStatus.COMPLETED.name && isLocalMobileMode) {
                        runCatching { repository.registerDownloadedMediaItem(historyEntry) }
                    }
                    showBanner(result.message.ifBlank { "Saved '${plan.title}' to LoopCast Personal Media Library." })
                }
                is EngineResult.Failure -> {
                    val cancelled = result.reason.contains("cancelled", ignoreCase = true)
                    val finalStatus = if (cancelled) TaskStatus.CANCELLED.name else TaskStatus.FAILED.name
                    repository.updateTaskState(taskId, finalStatus, 0f, result.reason)
                    repository.saveDownloadHistory(
                        DownloadHistoryEntity(
                            downloadId = taskId,
                            url = plan.url,
                            title = plan.title,
                            formatId = plan.ytDlpFormatSelector,
                            audioOnly = isAudioOnly,
                            outputPath = "",
                            engineDevice = opMode.name,
                            status = finalStatus,
                            fileSizeBytes = 0L,
                            errorMessage = result.reason,
                            createdAt = now,
                            videoId = plan.videoId,
                            channelName = plan.channelName,
                            thumbnailUrl = plan.thumbnailUrl,
                            downloadMode = plan.mode.name,
                            resolution = plan.resolutionLabel,
                            formatExt = plan.targetExtension,
                            durationSeconds = plan.durationSeconds,
                            lastPlaybackPositionMs = 0L,
                            sha256Checksum = null,
                            isVerifiedPlayable = false
                        )
                    )
                    showBanner(result.reason, isError = !cancelled, troubleshooting = result.troubleshooting)
                }
            }
        } catch (ce: CancellationException) {
            _activeDownloads.update { it - taskId }
            throw ce
        } catch (t: Throwable) {
            _activeDownloads.update { it - taskId }
            val errMsg = "Download failed (${t::class.java.simpleName}): ${t.message ?: "Unexpected error"}"
            runCatching {
                repository.log("Downloader", "ERROR", "$errMsg\n${t.stackTraceToString()}")
                repository.updateTaskState(taskId, TaskStatus.FAILED.name, 0f, errMsg)
                repository.saveDownloadHistory(
                    DownloadHistoryEntity(
                        downloadId = taskId,
                        url = plan.url,
                        title = plan.title,
                        formatId = plan.ytDlpFormatSelector,
                        audioOnly = isAudioOnly,
                        outputPath = "",
                        engineDevice = opMode.name,
                        status = TaskStatus.FAILED.name,
                        fileSizeBytes = 0L,
                        errorMessage = errMsg,
                        createdAt = now,
                        videoId = plan.videoId,
                        channelName = plan.channelName,
                        thumbnailUrl = plan.thumbnailUrl,
                        downloadMode = plan.mode.name,
                        resolution = plan.resolutionLabel,
                        formatExt = plan.targetExtension,
                        durationSeconds = plan.durationSeconds,
                        lastPlaybackPositionMs = 0L,
                        sha256Checksum = null,
                        isVerifiedPlayable = false
                    )
                )
            }
            showBanner(
                text = errMsg,
                isError = true,
                troubleshooting = when (settings.value.operatingMode) {
                    OperatingMode.MOBILE_ONLY -> "Open Engine Logs for details and verify Termux configuration."
                    OperatingMode.BUILT_IN_ANDROID -> "Open Environments -> Built-in Engine and tap Verify or Repair."
                    OperatingMode.MOBILE_PLUS_PC -> "Open Remote PC / Engine Logs and verify PC Server connection."
                }
            )
        }
    }

    fun cancelActiveDownload(taskId: String) {
        viewModelScope.launch {
            if (settings.value.operatingMode == OperatingMode.MOBILE_ONLY) {
                mobileEngine.downloadBridgeServer.requestCancel(taskId)
            }
            activeEngine().cancelTask(taskId)
            _activeDownloads.update { map ->
                val cur = map[taskId] ?: return@update map
                map + (taskId to cur.copy(stage = "Cancelling...", isCancellable = false))
            }
            showBanner("Cancelling download...")
        }
    }

    // --- Personal Media Library, Built-In Player & Explicit Exports ---

    fun refreshLibraryStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _libraryStorageStats.value = mobileEngine.storageManager.getStorageStats()
        }
    }

    fun auditPersonalMediaLibrary(silent: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val all = repository.getAllDownloadsSnapshot()
            val actions = mobileEngine.storageManager.auditEntries(all)
            actions.forEach { act ->
                repository.updateDownloadVerification(
                    downloadId = act.downloadId,
                    status = act.newStatus,
                    errorMessage = act.errorMessage,
                    verified = act.verifiedPlayable
                )
            }
            all.filter { it.status == "COMPLETED" && it.isVerifiedPlayable && !it.audioOnly && it.vaultState == MediaVaultState.NONE.storageKey }
                .forEach { entry -> runCatching { repository.registerDownloadedMediaItem(entry) } }
            _libraryStorageStats.value = mobileEngine.storageManager.getStorageStats()
            if (!silent) {
                val issues = actions.count { it.newStatus != "COMPLETED" }
                showBanner(
                    text = if (issues == 0) {
                        "All Personal Media Library files verified intact and playable."
                    } else {
                        "Integrity scan updated $issues item(s) (missing, interrupted, or corrupted)."
                    },
                    isError = issues > 0
                )
            }
        }
    }

    fun cleanTemporaryDownloadCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val reclaimed = mobileEngine.storageManager.cleanTemporaryStaging()
            _libraryStorageStats.value = mobileEngine.storageManager.getStorageStats()
            val mb = reclaimed / (1024.0 * 1024.0)
            showBanner(
                String.format(
                    java.util.Locale.US,
                    "Cleared %.1f MB of temporary staging files. Completed downloads remain safely preserved.",
                    mb
                )
            )
        }
    }

    fun openInAppPlayer(entry: DownloadHistoryEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val latest = repository.getDownloadById(entry.downloadId) ?: entry
            if (!isEntryAuthorizedForSession(latest)) {
                showBanner("Unlock the Secret Vault to open this protected video.", isError = true)
                return@launch
            }
            val file = File(latest.outputPath)
            if (latest.outputPath.isBlank() || !file.exists() || !file.isFile) {
                repository.updateDownloadVerification(
                    downloadId = latest.downloadId,
                    status = "MISSING_FILE",
                    errorMessage = "Media file is missing from LoopCast library.",
                    verified = false
                )
                showBanner("Cannot play '${latest.title}': file is missing from LoopCast storage.", isError = true)
                return@launch
            }
            val check = mobileEngine.storageManager.verifyMediaFile(
                file = file,
                expectedSha256 = latest.sha256Checksum,
                extensionHint = latest.formatExt
            )
            if (!check.isValid) {
                repository.updateDownloadVerification(
                    downloadId = latest.downloadId,
                    status = "CORRUPTED",
                    errorMessage = check.failureReason ?: "Corrupted media file.",
                    verified = false
                )
                showBanner("Cannot play '${latest.title}': ${check.failureReason ?: "file is corrupted."}", isError = true)
                return@launch
            }
            _activePlayerEntry.value = latest
            _activePlayerDownloadId.value = latest.downloadId
        }
    }

    fun closeInAppPlayer() {
        _activePlayerDownloadId.value = null
        _activePlayerEntry.value = null
    }

    fun savePlaybackPosition(downloadId: String, positionMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateDownloadPlaybackPosition(downloadId, positionMs)
        }
    }

    fun renameDownloadedMedia(downloadId: String, newTitle: String) {
        val cleaned = newTitle.trim()
        if (cleaned.isBlank()) {
            showBanner("Title cannot be empty.", isError = true)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val entry = repository.getDownloadById(downloadId)
            if (entry == null) {
                showBanner("Media item not found.", isError = true)
                return@launch
            }
            if (!isEntryAuthorizedForSession(entry)) {
                showBanner("Unlock the Secret Vault before renaming protected media.", isError = true)
                return@launch
            }
            val newPath = if (mobileEngine.storageManager.isManagedLibraryFile(entry.outputPath)) {
                val renamed = mobileEngine.storageManager.renameLibraryFile(entry.outputPath, cleaned)
                renamed.getOrElse { ex ->
                    showBanner("Rename failed: ${ex.message}", isError = true)
                    return@launch
                }.absolutePath
            } else {
                entry.outputPath
            }
            repository.renameDownloadEntry(downloadId, cleaned, newPath)
            if (_activePlayerEntry.value?.downloadId == downloadId) {
                _activePlayerEntry.value = entry.copy(title = cleaned, outputPath = newPath)
            }
            showBanner("Renamed to '$cleaned'.")
        }
    }

    fun deleteDownloadedMedia(downloadId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entry = repository.getDownloadById(downloadId)
            if (entry != null && !isEntryAuthorizedForSession(entry)) {
                showBanner("Unlock the Secret Vault before deleting protected media.", isError = true)
                return@launch
            }
            if (entry != null && mobileEngine.storageManager.isManagedLibraryFile(entry.outputPath)) {
                mobileEngine.storageManager.deleteLibraryFile(entry.outputPath)
            }
            repository.deleteDownloadHistory(downloadId)
            runCatching { repository.deleteMediaItem("dl_$downloadId") }
            if (_activePlayerDownloadId.value == downloadId) {
                _activePlayerDownloadId.value = null
                _activePlayerEntry.value = null
            }
            _libraryStorageStats.value = mobileEngine.storageManager.getStorageStats()
            showBanner("Deleted '${entry?.title ?: "media"}' from LoopCast Personal Media Library.")
        }
    }

    fun exportDownloadedMediaToSaf(downloadId: String, destinationUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val entry = repository.getDownloadById(downloadId)
            if (entry == null || entry.outputPath.isBlank()) {
                showBanner("Media item not found for export.", isError = true)
                return@launch
            }
            if (!isEntryAuthorizedForSession(entry)) {
                showBanner("Unlock the Secret Vault before exporting protected media.", isError = true)
                return@launch
            }
            when (val res = MediaExportManager.exportToSafUri(appContext, File(entry.outputPath), destinationUri)) {
                is MediaExportResult.Success -> {
                    repository.log("MediaExport", "INFO", "${res.destinationLabel} (${res.bytesCopied} bytes)")
                    showBanner("${res.destinationLabel}. Original copy kept in LoopCast Library.")
                }
                is MediaExportResult.Failure -> {
                    repository.log("MediaExport", "ERROR", res.reason)
                    showBanner(res.reason, isError = true)
                }
            }
        }
    }

    fun exportDownloadedMediaToGallery(downloadId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entry = repository.getDownloadById(downloadId)
            if (entry == null || entry.outputPath.isBlank()) {
                showBanner("Media item not found for Gallery export.", isError = true)
                return@launch
            }
            if (!isEntryAuthorizedForSession(entry)) {
                showBanner("Unlock the Secret Vault before exporting protected media.", isError = true)
                return@launch
            }
            val isAudio = entry.audioOnly || entry.downloadMode == DownloadMode.AUDIO_ONLY.name
            val res = MediaExportManager.exportToGallery(
                context = appContext,
                sourceFile = File(entry.outputPath),
                displayTitle = entry.title,
                extension = entry.formatExt,
                isAudioOnly = isAudio
            )
            when (res) {
                is MediaExportResult.Success -> {
                    repository.log("MediaExport", "INFO", "${res.destinationLabel} (${res.bytesCopied} bytes)")
                    showBanner("${res.destinationLabel}. Original copy kept in LoopCast Library.")
                }
                is MediaExportResult.Failure -> {
                    repository.log("MediaExport", "ERROR", res.reason)
                    showBanner(res.reason, isError = true)
                }
            }
        }
    }

    // --- Secret Vault & Inner Pattern-Protected Hidden Section ---

    private fun isEntryAuthorizedForSession(entry: DownloadHistoryEntity): Boolean {
        val sec = secretVaultManager.state.value
        return when (MediaVaultState.fromStorage(entry.vaultState)) {
            MediaVaultState.NONE -> true
            MediaVaultState.VAULT -> sec.isVaultUnlocked
            MediaVaultState.HIDDEN -> sec.isVaultUnlocked && sec.isHiddenUnlocked
        }
    }

    fun requestMoveToVault(downloadId: String) {
        if (!secretVaultManager.state.value.isVaultConfigured) {
            _pendingVaultMoveDownloadId.value = downloadId
            return
        }
        moveMediaToVault(downloadId)
    }

    fun dismissPendingVaultMove() {
        _pendingVaultMoveDownloadId.value = null
    }

    fun completePendingVaultSetupAndMove(type: VaultLockType, rawSecret: String): VaultAuthResult {
        val result = secretVaultManager.setupOrUpdateVaultLock(type, rawSecret, unlockImmediately = true)
        if (result is VaultAuthResult.Success) {
            val pendingId = _pendingVaultMoveDownloadId.value
            _pendingVaultMoveDownloadId.value = null
            if (!pendingId.isNullOrBlank()) {
                moveMediaToVault(pendingId)
            } else {
                showBanner("Secret Vault lock configured (${type.label}).")
            }
        }
        return result
    }

    fun setupOrUpdateVaultLock(type: VaultLockType, rawSecret: String): VaultAuthResult {
        val result = secretVaultManager.setupOrUpdateVaultLock(type, rawSecret, unlockImmediately = true)
        if (result is VaultAuthResult.Success) {
            showBanner("Secret Vault lock updated to ${type.label}.")
        }
        return result
    }

    fun unlockVault(rawSecret: String, inputType: VaultLockType? = null): VaultAuthResult =
        secretVaultManager.unlockVault(rawSecret, inputType)

    fun saveFaceIdTemplate(template: com.example.security.FaceIdTemplate) {
        secretVaultManager.saveFaceIdTemplate(template)
        showBanner("Custom Face ID saved for Secret Vault recovery.")
    }

    fun removeFaceIdTemplate() {
        secretVaultManager.removeFaceIdTemplate()
        showBanner("Custom Face ID removed.")
    }

    fun unlockVaultByFaceId(): VaultAuthResult {
        val result = secretVaultManager.unlockVaultByFaceId()
        if (result is VaultAuthResult.Success) {
            showBanner("Face ID verified. Secret Vault unlocked.")
        }
        return result
    }

    fun lockVault() {
        secretVaultManager.lockAll()
        val currentPlaying = _activePlayerEntry.value
        if (currentPlaying != null && MediaVaultState.fromStorage(currentPlaying.vaultState) != MediaVaultState.NONE) {
            closeInAppPlayer()
        }
    }

    fun setupOrUpdateHiddenLock(type: VaultLockType, rawSecret: String): VaultAuthResult {
        val result = secretVaultManager.setupOrUpdateHiddenLock(type, rawSecret, unlockImmediately = true)
        if (result is VaultAuthResult.Success) {
            showBanner("Hidden Section lock saved (${type.label}). Enter it at the Vault lock screen to reveal hidden videos.")
        }
        return result
    }

    fun setupOrUpdateHiddenPattern(rawPattern: String): VaultAuthResult =
        setupOrUpdateHiddenLock(VaultLockType.PATTERN, rawPattern)

    fun unlockHiddenSection(rawPattern: String): VaultAuthResult =
        secretVaultManager.unlockHiddenSection(rawPattern)

    fun lockHiddenSection() {
        secretVaultManager.lockHiddenSection()
        val currentPlaying = _activePlayerEntry.value
        if (currentPlaying != null && MediaVaultState.fromStorage(currentPlaying.vaultState) == MediaVaultState.HIDDEN) {
            closeInAppPlayer()
        }
    }

    fun moveMediaToVault(downloadId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!secretVaultManager.state.value.isVaultConfigured) {
                _pendingVaultMoveDownloadId.value = downloadId
                return@launch
            }
            val entry = repository.getDownloadById(downloadId)
            if (entry == null) {
                showBanner("Video not found.", isError = true)
                return@launch
            }
            val moved = mobileEngine.storageManager.moveToVaultDirectory(entry.outputPath, entry.title)
            val newPath = moved.getOrElse { ex ->
                showBanner("Could not move to Secret Vault: ${ex.message}", isError = true)
                return@launch
            }.absolutePath
            repository.updateDownloadVaultLocation(downloadId, MediaVaultState.VAULT.storageKey, newPath)
            runCatching { repository.deleteMediaItem("dl_$downloadId") }
            if (_activePlayerDownloadId.value == downloadId && !secretVaultManager.state.value.isVaultUnlocked) {
                closeInAppPlayer()
            } else if (_activePlayerEntry.value?.downloadId == downloadId) {
                _activePlayerEntry.value = entry.copy(outputPath = newPath, vaultState = MediaVaultState.VAULT.storageKey)
            }
            _libraryStorageStats.value = mobileEngine.storageManager.getStorageStats()
            showBanner("'${entry.title}' moved to Secret Vault and protected.")
        }
    }

    fun moveVaultMediaToHidden(downloadId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!secretVaultManager.state.value.isVaultUnlocked) {
                showBanner("Unlock the Secret Vault first.", isError = true)
                return@launch
            }
            if (!secretVaultManager.state.value.isHiddenConfigured) {
                showBanner("Set a pattern lock for the Hidden Section first.", isError = true)
                return@launch
            }
            val entry = repository.getDownloadById(downloadId)
            if (entry == null) {
                showBanner("Video not found.", isError = true)
                return@launch
            }
            val moved = mobileEngine.storageManager.moveToHiddenDirectory(entry.outputPath, entry.title)
            val newPath = moved.getOrElse { ex ->
                showBanner("Could not hide video: ${ex.message}", isError = true)
                return@launch
            }.absolutePath
            repository.updateDownloadVaultLocation(downloadId, MediaVaultState.HIDDEN.storageKey, newPath)
            if (_activePlayerDownloadId.value == downloadId && !secretVaultManager.state.value.isHiddenUnlocked) {
                closeInAppPlayer()
            } else if (_activePlayerEntry.value?.downloadId == downloadId) {
                _activePlayerEntry.value = entry.copy(outputPath = newPath, vaultState = MediaVaultState.HIDDEN.storageKey)
            }
            showBanner("'${entry.title}' moved inside the Hidden Section.")
        }
    }

    fun moveHiddenMediaToVault(downloadId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val sec = secretVaultManager.state.value
            if (!sec.isVaultUnlocked || !sec.isHiddenUnlocked) {
                showBanner("Unlock the Hidden Section first.", isError = true)
                return@launch
            }
            val entry = repository.getDownloadById(downloadId)
            if (entry == null) {
                showBanner("Video not found.", isError = true)
                return@launch
            }
            val moved = mobileEngine.storageManager.moveToVaultDirectory(entry.outputPath, entry.title)
            val newPath = moved.getOrElse { ex ->
                showBanner("Could not move back to Vault: ${ex.message}", isError = true)
                return@launch
            }.absolutePath
            repository.updateDownloadVaultLocation(downloadId, MediaVaultState.VAULT.storageKey, newPath)
            if (_activePlayerEntry.value?.downloadId == downloadId) {
                _activePlayerEntry.value = entry.copy(outputPath = newPath, vaultState = MediaVaultState.VAULT.storageKey)
            }
            showBanner("'${entry.title}' moved back to Secret Vault.")
        }
    }

    fun restoreMediaFromVaultToLibrary(downloadId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entry = repository.getDownloadById(downloadId)
            if (entry == null) {
                showBanner("Video not found.", isError = true)
                return@launch
            }
            if (!isEntryAuthorizedForSession(entry)) {
                showBanner("Unlock the Secret Vault before restoring protected media.", isError = true)
                return@launch
            }
            val moved = mobileEngine.storageManager.restoreToLibraryDirectory(entry.outputPath, entry.title)
            val newPath = moved.getOrElse { ex ->
                showBanner("Could not restore video: ${ex.message}", isError = true)
                return@launch
            }.absolutePath
            repository.updateDownloadVaultLocation(downloadId, MediaVaultState.NONE.storageKey, newPath)
            val restored = entry.copy(outputPath = newPath, vaultState = MediaVaultState.NONE.storageKey)
            if (!restored.audioOnly) {
                runCatching { repository.registerDownloadedMediaItem(restored) }
            }
            if (_activePlayerEntry.value?.downloadId == downloadId) {
                _activePlayerEntry.value = restored
            }
            _libraryStorageStats.value = mobileEngine.storageManager.getStorageStats()
            showBanner("'${entry.title}' restored to My Library.")
        }
    }

    fun updateYtDlpEngine() {
        viewModelScope.launch {
            _isBusy.value = true
            when (val res = activeEngine().updateYtDlp()) {
                is EngineResult.Success -> showBanner(res.message.ifBlank { "yt-dlp updated." })
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
            _isBusy.value = false
        }
    }

    // --- Batch Video Converter & Stream Recording ---

    fun startBatchConversion(
        mediaList: List<MediaItemEntity>,
        outputFormat: String,
        resolution: String,
        bitrateKbps: Int,
        codec: String,
        extractAudioOnly: Boolean
    ) {
        viewModelScope.launch {
            val mode = settings.value.operatingMode
            if (mediaList.isEmpty()) {
                showBanner("Select one or more videos to convert.", isError = true)
                return@launch
            }
            for (item in mediaList) {
                val inputPath = if (mode == OperatingMode.MOBILE_PLUS_PC) {
                    item.pcRelativePath
                } else {
                    stageMobileUriForTermux(item)
                }
                if (inputPath.isNullOrBlank()) {
                    showBanner("Skipping '${item.displayName}': unavailable on ${mode.label}.", isError = true)
                    continue
                }
                val taskId = "conv_${UUID.randomUUID().toString().take(8)}"
                val baseName = item.displayName.substringBeforeLast(".")
                val outPath = when (mode) {
                    OperatingMode.MOBILE_ONLY ->
                        "${settings.value.termuxWorkDir.trimEnd('/')}/converted/${baseName}_conv.$outputFormat"
                    OperatingMode.BUILT_IN_ANDROID ->
                        File(builtInEngine.convertedDir, "${baseName}_conv.$outputFormat").absolutePath
                    OperatingMode.MOBILE_PLUS_PC ->
                        "converted/${baseName}_conv.$outputFormat"
                }

                repository.upsertTask(
                    StudioTaskEntity(
                        taskId = taskId,
                        engineDevice = mode.name,
                        taskType = TaskType.CONVERSION.name,
                        status = TaskStatus.RUNNING.name,
                        title = "Convert ${item.displayName} -> .$outputFormat",
                        outputPath = outPath
                    )
                )

                when (val res = activeEngine().startConversion(
                    taskId, inputPath, outPath, outputFormat, resolution, bitrateKbps, codec, extractAudioOnly
                )) {
                    is EngineResult.Success -> {
                        val st = if (mode == OperatingMode.MOBILE_PLUS_PC) TaskStatus.RUNNING else TaskStatus.COMPLETED
                        repository.updateTaskState(taskId, st.name, if (st == TaskStatus.COMPLETED) 1f else 0.1f, null)
                        showBanner(res.message)
                    }
                    is EngineResult.Failure -> {
                        repository.updateTaskState(taskId, TaskStatus.FAILED.name, 0f, res.reason)
                        showBanner(res.reason, isError = true)
                    }
                }
            }
        }
    }

    fun saveConversionPreset(name: String, format: String, resolution: String, bitrateKbps: Int, codec: String, audioOnly: Boolean) {
        viewModelScope.launch {
            repository.saveConversionPreset(
                ConversionPresetEntity(
                    name = name.trim().ifEmpty { "$resolution $format" },
                    outputFormat = format,
                    resolution = resolution,
                    bitrateKbps = bitrateKbps,
                    codec = codec,
                    extractAudioOnly = audioOnly
                )
            )
            showBanner("Saved conversion preset '$name'.")
        }
    }

    fun deleteConversionPreset(id: Long) {
        viewModelScope.launch { repository.deleteConversionPreset(id) }
    }

    fun startStandaloneRecording(mediaItem: MediaItemEntity?, format: String) {
        viewModelScope.launch {
            val mode = settings.value.operatingMode
            val inputPath = when {
                mediaItem == null -> ""
                mode == OperatingMode.MOBILE_PLUS_PC -> mediaItem.pcRelativePath.orEmpty()
                else -> stageMobileUriForTermux(mediaItem).orEmpty()
            }
            if (inputPath.isBlank()) {
                showBanner("Select a media source available on ${mode.label} to record.", isError = true)
                return@launch
            }
            val taskId = "rec_${UUID.randomUUID().toString().take(8)}"
            val fileName = "loopcast_rec_${System.currentTimeMillis()}.$format"
            val outputPath = when (mode) {
                OperatingMode.MOBILE_ONLY ->
                    "${settings.value.termuxWorkDir.trimEnd('/')}/recordings/$fileName"
                OperatingMode.BUILT_IN_ANDROID ->
                    File(builtInEngine.recordingsDir, fileName).absolutePath
                OperatingMode.MOBILE_PLUS_PC ->
                    "recordings/$fileName"
            }

            repository.upsertTask(
                StudioTaskEntity(
                    taskId = taskId,
                    engineDevice = mode.name,
                    taskType = TaskType.RECORDING.name,
                    status = TaskStatus.RUNNING.name,
                    title = "Recording $fileName",
                    outputPath = outputPath
                )
            )
            when (val res = activeEngine().startRecording(taskId, inputPath, outputPath, format)) {
                is EngineResult.Success -> {
                    repository.saveRecordingHistory(
                        RecordingHistoryEntity(
                            recordingId = taskId,
                            fileName = fileName,
                            outputPath = outputPath,
                            format = format,
                            engineDevice = mode.name,
                            durationSeconds = 0L,
                            fileSizeBytes = 0L
                        )
                    )
                    showBanner(res.message)
                }
                is EngineResult.Failure -> {
                    repository.updateTaskState(taskId, TaskStatus.FAILED.name, 0f, res.reason)
                    showBanner(res.reason, isError = true)
                }
            }
        }
    }

    fun stopStandaloneRecording() {
        viewModelScope.launch {
            when (val res = activeEngine().stopRecording()) {
                is EngineResult.Success -> showBanner(res.message.ifBlank { "Recording stopped." })
                is EngineResult.Failure -> showBanner(res.reason, isError = true)
            }
        }
    }

    // --- Task Manager & Smart Scheduler ---

    fun cancelStudioTask(taskId: String, engineDevice: String) {
        viewModelScope.launch {
            val engine = when (engineDevice) {
                OperatingMode.MOBILE_PLUS_PC.name -> remotePcEngine
                OperatingMode.BUILT_IN_ANDROID.name -> builtInEngine
                else -> mobileEngine
            }
            engine.cancelTask(taskId)
            repository.updateTaskState(taskId, TaskStatus.CANCELLED.name, 0f, "Cancelled by user")
            showBanner("Cancel signal sent for task $taskId.")
        }
    }

    fun clearFinishedTasks() {
        viewModelScope.launch { repository.clearFinishedTasks() }
    }

    fun createSchedule(
        title: String,
        actionType: String,
        playlistId: Long?,
        profileId: Long?,
        delayMinutesFromNow: Int,
        durationMinutes: Int,
        recurrence: String,
        recordStream: Boolean
    ) {
        viewModelScope.launch {
            val mode = settings.value.operatingMode
            val triggerMs = System.currentTimeMillis() + (delayMinutesFromNow.coerceAtLeast(1) * 60_000L)
            val id = repository.saveSchedule(
                ScheduleEntity(
                    title = title.trim().ifEmpty { "Scheduled Stream" },
                    targetEngine = mode.name,
                    actionType = actionType,
                    playlistId = playlistId,
                    profileId = profileId,
                    startTimeEpochMs = triggerMs,
                    durationMinutes = durationMinutes,
                    recurrence = recurrence,
                    recordStream = recordStream,
                    enabled = true
                )
            )
            if (mode == OperatingMode.MOBILE_ONLY || mode == OperatingMode.BUILT_IN_ANDROID) {
                ScheduledTaskWorker.enqueueSchedule(appContext, id, title, actionType, triggerMs)
                showBanner("Scheduled mobile WorkManager job '$title' in $delayMinutesFromNow min.")
            } else {
                val res = remotePcEngine.syncSchedule(
                    ScheduleSyncDto(
                        scheduleId = id,
                        actionType = actionType,
                        playlistId = playlistId,
                        startEpochMs = triggerMs,
                        durationMinutes = durationMinutes,
                        recurrence = recurrence,
                        enabled = true,
                        recordStream = recordStream
                    )
                )
                when (res) {
                    is EngineResult.Success -> showBanner("Synced schedule '$title' to PC Server scheduler.")
                    is EngineResult.Failure -> showBanner("Saved locally; PC sync failed: ${res.reason}", isError = true)
                }
            }
        }
    }

    fun toggleSchedule(schedule: ScheduleEntity) {
        viewModelScope.launch {
            val next = !schedule.enabled
            repository.setScheduleEnabled(schedule.id, next)
            if (schedule.targetEngine == OperatingMode.MOBILE_ONLY.name ||
                schedule.targetEngine == OperatingMode.BUILT_IN_ANDROID.name
            ) {
                if (next) ScheduledTaskWorker.enqueueSchedule(appContext, schedule.id, schedule.title, schedule.actionType, schedule.startTimeEpochMs)
                else ScheduledTaskWorker.cancelSchedule(appContext, schedule.id)
            }
        }
    }

    fun deleteSchedule(schedule: ScheduleEntity) {
        viewModelScope.launch {
            ScheduledTaskWorker.cancelSchedule(appContext, schedule.id)
            repository.deleteSchedule(schedule.id)
        }
    }

    // --- Settings, Logs & Portable Config Export/Import ---

    fun updateSettings(transform: (StudioSettings) -> StudioSettings) {
        viewModelScope.launch { repository.updateSettings(transform) }
    }

    fun clearLogs() {
        viewModelScope.launch { repository.clearLogs() }
    }

    fun exportConfigToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val json = repository.exportPortableConfigJson()
                appContext.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                showBanner("Exported portable LoopCast configuration JSON (stream keys safely excluded).")
            }.onFailure {
                showBanner("Export failed: ${it.message}", isError = true)
            }
        }
    }

    fun importConfigFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val text = appContext.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Cannot read selected file.")
                val count = repository.importPortableConfigJson(text)
                showBanner("Imported $count portable configuration item(s).")
            }.onFailure {
                showBanner("Import failed: ${it.message}", isError = true)
            }
        }
    }

    override fun onCleared() {
        ecosystem.shutdown()
        micAudioStreamer.stopCapture()
        lanMediaServer.stop()
        pcInstallerServer.stop()
        mobileEngine.downloadBridgeServer.stop()
        pcDiscoveryClient.stopMdnsDiscovery()
        // Notice: We intentionally do NOT send stop commands to the PC Server on Android close!
        super.onCleared()
    }
}
