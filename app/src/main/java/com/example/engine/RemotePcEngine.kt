package com.example.engine

import android.os.Build
import com.example.ecosystem.MicDspConfig
import com.example.ecosystem.ProAudioChannelState
import com.example.model.AudioMixUpdateDto
import com.example.model.AudioMixerState
import com.example.model.AudioRoutingMode
import com.example.model.ConvertRequestDto
import com.example.model.DownloadProbeRequestDto
import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.model.OperatingMode
import com.example.model.PairApprovalState
import com.example.model.PairRequestDto
import com.example.model.PairResponseDto
import com.example.model.PcAudioChannelUpdateDto
import com.example.model.PcBroadcastHubStateDto
import com.example.model.PcMediaFileDto
import com.example.model.PcMicDspUpdateDto
import com.example.model.PcServerStatus
import com.example.model.PlaylistSyncDto
import com.example.model.RemoteDownloadEvent
import com.example.model.RemoteTaskDto
import com.example.model.ScheduleSyncDto
import com.example.model.ServerLogLineDto
import com.example.model.StartDownloadRequestDto
import com.example.model.StartStreamRequestDto
import com.example.model.StreamRequest
import com.example.model.StreamTelemetry
import com.example.model.StudioEngineLog
import com.example.model.SystemHealthMetrics
import com.example.security.InputValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/**
 * Remote PC Processing Engine communicating over authenticated LAN HTTP/HTTPS + WebSocket.
 * Preserves full PC independence: disconnecting or closing the Android app never stops active PC jobs,
 * and reconnecting restores live server telemetry and persistent tasks from the PC server.
 */
class RemotePcEngine(
    val apiClient: PcApiClient
) : ProcessingEngine {

    override val mode: OperatingMode = OperatingMode.MOBILE_PLUS_PC

    private val _telemetry = MutableStateFlow(StreamTelemetry(engineDevice = OperatingMode.MOBILE_PLUS_PC))
    override val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _systemHealth = MutableStateFlow(SystemHealthMetrics(deviceType = OperatingMode.MOBILE_PLUS_PC))
    override val systemHealth: StateFlow<SystemHealthMetrics> = _systemHealth.asStateFlow()

    private val _pcStatus = MutableStateFlow(PcServerStatus())
    val pcStatus: StateFlow<PcServerStatus> = _pcStatus.asStateFlow()

    private val _remoteTasks = MutableStateFlow<List<RemoteTaskDto>>(emptyList())
    val remoteTasks: StateFlow<List<RemoteTaskDto>> = _remoteTasks.asStateFlow()

    private val _pcMediaFiles = MutableStateFlow<List<PcMediaFileDto>>(emptyList())
    val pcMediaFiles: StateFlow<List<PcMediaFileDto>> = _pcMediaFiles.asStateFlow()

    private val _pcLogs = MutableStateFlow<List<ServerLogLineDto>>(emptyList())
    val pcLogs: StateFlow<List<ServerLogLineDto>> = _pcLogs.asStateFlow()

    private val _engineLogs = MutableSharedFlow<StudioEngineLog>(extraBufferCapacity = 64)
    override val engineLogs: SharedFlow<StudioEngineLog> = _engineLogs.asSharedFlow()

    private val _downloadEvents = MutableSharedFlow<RemoteDownloadEvent>(extraBufferCapacity = 64)
    val downloadEvents: SharedFlow<RemoteDownloadEvent> = _downloadEvents.asSharedFlow()

    private val _pairingApprovalState = MutableStateFlow<PairApprovalState?>(null)
    val pairingApprovalState: StateFlow<PairApprovalState?> = _pairingApprovalState.asStateFlow()

    private val _pairingApprovalMessage = MutableStateFlow<String?>(null)
    val pairingApprovalMessage: StateFlow<String?> = _pairingApprovalMessage.asStateFlow()

    private var eventsSocket: WebSocket? = null
    private var monitorJob: Job? = null

    suspend fun pairWithPc(
        host: String,
        port: Int,
        useTls: Boolean,
        pairingCode: String,
        deviceId: String
    ): EngineResult<PairResponseDto> {
        if (!InputValidator.isPrivateLanHost(host)) {
            return EngineResult.Failure("Host must be a local LAN IP address (e.g. 192.168.x.x or 10.x.x.x).")
        }
        if (!InputValidator.isValidPort(port)) {
            return EngineResult.Failure("Invalid port number ($port). Use 1024-65535.")
        }
        _pairingApprovalState.value = null
        _pairingApprovalMessage.value = null
        apiClient.configure(PcEndpointConfig(host = host, port = port, useTls = useTls, authToken = ""))
        val api = apiClient.getApi() ?: return EngineResult.Failure("Could not initialize PC client.")
        return runCatching {
            val response = api.pairDevice(
                PairRequestDto(
                    pairingCode = pairingCode.trim(),
                    deviceName = "${Build.MANUFACTURER} ${Build.MODEL}",
                    deviceId = deviceId
                )
            )
            if (response.isSuccessful && response.body() != null) {
                val paired = response.body()!!
                if (paired.status.equals("PENDING_APPROVAL", ignoreCase = true) && !paired.requestId.isNullOrBlank()) {
                    _pairingApprovalState.value = PairApprovalState.PENDING_APPROVAL
                    _pairingApprovalMessage.value = paired.message
                        ?: "Approve this mobile connection on the PC Server dashboard."
                    emitLog("RemotePC", "INFO", "Waiting for PC-side connection approval (${paired.hostname})...")
                    val approved = pollForPcApproval(api, host, port, useTls, paired)
                    return@runCatching approved
                }

                apiClient.configure(
                    PcEndpointConfig(host = host, port = port, useTls = useTls, authToken = paired.token)
                )
                _pairingApprovalState.value = PairApprovalState.APPROVED
                _pairingApprovalMessage.value = "Paired with ${paired.hostname}"
                emitLog("RemotePC", "INFO", "Paired with ${paired.hostname} ($host:$port)")
                EngineResult.Success(paired, "Paired with ${paired.hostname}")
            } else {
                _pairingApprovalState.value = PairApprovalState.REJECTED
                val err = "Pairing rejected (HTTP ${response.code()}): verify the 6-digit pairing code shown on the PC Server."
                _pairingApprovalMessage.value = err
                emitLog("RemotePC", "ERROR", err)
                EngineResult.Failure(err)
            }
        }.getOrElse { ex ->
            if (ex is CancellationException) throw ex
            _pairingApprovalState.value = null
            val msg = "Cannot reach PC Server at $host:$port (${ex.message}). Ensure both devices share the same Wi-Fi network."
            emitLog("RemotePC", "ERROR", msg)
            EngineResult.Failure(msg)
        }
    }

    private suspend fun pollForPcApproval(
        api: LoopCastPcApiService,
        host: String,
        port: Int,
        useTls: Boolean,
        initial: PairResponseDto,
        maxWaitMs: Long = 90_000L,
        pollIntervalMs: Long = 1_500L
    ): EngineResult<PairResponseDto> {
        val requestId = initial.requestId.orEmpty()
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            delay(pollIntervalMs)
            val statusResp = api.getPairApprovalStatus(requestId)
            if (!statusResp.isSuccessful || statusResp.body() == null) {
                continue
            }
            val body = statusResp.body()!!
            when (body.status.uppercase()) {
                "APPROVED" -> {
                    val token = body.token.orEmpty()
                    if (token.isBlank()) {
                        return EngineResult.Failure("PC approved connection but returned no authentication token.")
                    }
                    val completed = PairResponseDto(
                        token = token,
                        pcId = body.pcId ?: initial.pcId,
                        hostname = body.hostname ?: initial.hostname,
                        port = body.port ?: initial.port,
                        status = "APPROVED",
                        requestId = requestId,
                        message = body.message
                    )
                    apiClient.configure(PcEndpointConfig(host = host, port = port, useTls = useTls, authToken = token))
                    _pairingApprovalState.value = PairApprovalState.APPROVED
                    _pairingApprovalMessage.value = body.message ?: "Approved by ${completed.hostname}"
                    emitLog("RemotePC", "INFO", "PC approved pairing with ${completed.hostname}")
                    return EngineResult.Success(completed, "Approved & paired with ${completed.hostname}")
                }
                "REJECTED" -> {
                    _pairingApprovalState.value = PairApprovalState.REJECTED
                    val msg = body.message ?: "Connection request rejected on PC Server."
                    _pairingApprovalMessage.value = msg
                    emitLog("RemotePC", "WARN", msg)
                    return EngineResult.Failure(msg)
                }
                "EXPIRED" -> {
                    _pairingApprovalState.value = PairApprovalState.EXPIRED
                    val msg = body.message ?: "Pairing approval timed out on PC Server."
                    _pairingApprovalMessage.value = msg
                    emitLog("RemotePC", "WARN", msg)
                    return EngineResult.Failure(msg)
                }
                else -> {
                    _pairingApprovalMessage.value = body.message ?: _pairingApprovalMessage.value
                }
            }
        }
        _pairingApprovalState.value = PairApprovalState.EXPIRED
        return EngineResult.Failure("Timed out waiting for PC-side approval on ${initial.hostname}.")
    }

    suspend fun connectToPc(
        host: String,
        port: Int,
        useTls: Boolean,
        authToken: String,
        scope: CoroutineScope
    ): EngineResult<PcServerStatus> {
        if (!InputValidator.isPrivateLanHost(host) || !InputValidator.isValidPort(port)) {
            return EngineResult.Failure("Invalid local PC address or port.")
        }
        apiClient.configure(PcEndpointConfig(host, port, useTls, authToken))
        val healthRes = refreshHealth()
        if (healthRes is EngineResult.Failure) {
            return EngineResult.Failure(healthRes.reason, healthRes.troubleshooting)
        }
        restoreRemoteState()
        openLiveWebSocket(scope)
        startHealthPolling(scope)
        return EngineResult.Success(_pcStatus.value, "Connected to ${_pcStatus.value.hostname}")
    }

    /**
     * Disconnects the Android controller cleanly without terminating any active PC jobs.
     */
    fun disconnectKeepPcJobsRunning() {
        monitorJob?.cancel()
        monitorJob = null
        runCatching { eventsSocket?.close(1000, "Controller disconnected") }
        eventsSocket = null
        apiClient.clear()
        _pcStatus.value = _pcStatus.value.copy(
            connected = false,
            serverState = "Disconnected (PC jobs continue independently)"
        )
        emitLog("RemotePC", "INFO", "Disconnected from PC controller. Running PC tasks remain active on server.")
    }

    private fun openLiveWebSocket(scope: CoroutineScope) {
        runCatching { eventsSocket?.close(1000, "Reconnecting") }
        eventsSocket = apiClient.openEventsWebSocket(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                emitLog("RemotePC", "INFO", "Live WebSocket telemetry channel established.")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleWsEvent(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _pcStatus.value = _pcStatus.value.copy(
                    connected = false,
                    serverState = "Reconnecting...",
                    lastError = t.message
                )
                emitLog("RemotePC", "WARN", "WebSocket interrupted (${t.message}). PC jobs remain active; retrying...")
                scope.launch(Dispatchers.IO) {
                    delay(4000L)
                    if (apiClient.getConfig() != null) {
                        val check = refreshHealth()
                        if (check is EngineResult.Success) {
                            restoreRemoteState()
                            openLiveWebSocket(scope)
                        }
                    }
                }
            }
        })
    }

    private fun startHealthPolling(scope: CoroutineScope) {
        monitorJob?.cancel()
        monitorJob = scope.launch(Dispatchers.IO) {
            while (isActive && apiClient.getConfig() != null) {
                delay(5000L)
                refreshHealth()
                restoreRemoteState()
            }
        }
    }

    fun handleWsEvent(raw: String) {
        runCatching {
            val json = JSONObject(raw)
            when (json.optString("type")) {
                "stream_telemetry" -> {
                    val data = json.optJSONObject("data") ?: return
                    _telemetry.value = _telemetry.value.copy(
                        isLive = data.optBoolean("is_live", false),
                        isRecording = data.optBoolean("is_recording", false),
                        activeTaskId = data.optString("task_id").takeIf { it.isNotBlank() },
                        connectionStatus = data.optString("status", "Idle"),
                        currentMediaName = data.optString("current_media", "No media"),
                        currentLoopIteration = data.optInt("loop_iteration", 0),
                        durationSeconds = data.optLong("duration_sec", 0L),
                        outputResolution = data.optString("resolution", "—"),
                        outputFps = data.optDouble("fps", 0.0).toFloat(),
                        currentBitrateKbps = data.optDouble("bitrate_kbps", 0.0).toFloat(),
                        droppedFrames = data.optLong("dropped_frames", 0L),
                        encodingSpeed = data.optString("speed", "0.0x"),
                        activeEncoder = data.optString("encoder", "None"),
                        recordingFileSizeBytes = data.optLong("recording_bytes", 0L),
                        lastError = data.optString("error").takeIf { it.isNotBlank() }
                    )
                }
                "download_progress" -> {
                    val data = json.optJSONObject("data") ?: return
                    parseRemoteDownloadEvent(data)?.let { _downloadEvents.tryEmit(it) }
                }
                "log" -> {
                    emitLog(
                        source = "PC:${json.optString("source", "Server")}",
                        level = json.optString("level", "INFO"),
                        message = json.optString("message", "")
                    )
                }
            }
        }
    }

    suspend fun restoreRemoteState() {
        val api = apiClient.getApi() ?: return
        runCatching {
            val streamResp = api.getStreamStatus()
            if (streamResp.isSuccessful && streamResp.body() != null) {
                val s = streamResp.body()!!
                _telemetry.value = _telemetry.value.copy(
                    isLive = s.isLive,
                    isRecording = s.isRecording,
                    activeTaskId = s.taskId,
                    connectionStatus = s.status,
                    currentMediaName = s.currentMedia,
                    currentLoopIteration = s.loopIteration,
                    durationSeconds = s.durationSec,
                    outputResolution = s.resolution,
                    outputFps = s.fps,
                    currentBitrateKbps = s.bitrateKbps,
                    droppedFrames = s.droppedFrames,
                    encodingSpeed = s.speed,
                    activeEncoder = s.encoder,
                    recordingFileSizeBytes = s.recordingBytes,
                    lastError = s.error
                )
            }
            val tasksResp = api.getTasks()
            if (tasksResp.isSuccessful && tasksResp.body() != null) {
                _remoteTasks.value = tasksResp.body()!!
            }
        }
    }

    override suspend fun refreshHealth(): EngineResult<SystemHealthMetrics> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("No PC server configured.")
        val cfg = apiClient.getConfig() ?: return EngineResult.Failure("No PC server configured.")
        return runCatching {
            val resp = api.getHealth()
            if (resp.code() == 401 || resp.code() == 403) {
                _pcStatus.value = _pcStatus.value.copy(
                    connected = false,
                    authenticated = false,
                    serverState = "Authentication Failed"
                )
                return EngineResult.Failure("Authentication rejected by PC Server. Re-pair this device.")
            }
            if (!resp.isSuccessful || resp.body() == null) {
                return EngineResult.Failure("PC Server returned HTTP ${resp.code()}.")
            }
            val h = resp.body()!!
            _pcStatus.value = PcServerStatus(
                connected = true,
                authenticated = true,
                hostname = h.hostname,
                ipAddress = h.ipAddress.ifBlank { cfg.host },
                port = h.port,
                useTls = cfg.useTls,
                serverState = h.status,
                ffmpegVersion = h.ffmpegVersion,
                ytdlpVersion = h.ytdlpVersion,
                cpuInfo = h.cpuInfo,
                gpuInfo = h.gpuInfo,
                availableEncoders = h.availableEncoders,
                activeJobCount = h.activeJobs,
                mediaDirectory = h.mediaDir,
                lastError = null
            )
            val metrics = SystemHealthMetrics(
                deviceType = OperatingMode.MOBILE_PLUS_PC,
                cpuUsagePercent = h.cpuPercent,
                gpuUsagePercent = h.gpuPercent,
                ramUsedMb = h.ramUsedMb,
                ramTotalMb = h.ramTotalMb,
                vramUsedMb = h.vramUsedMb,
                vramTotalMb = h.vramTotalMb,
                storageFreeGb = h.storageFreeGb,
                storageTotalGb = h.storageTotalGb,
                gpuTemperatureCelsius = h.gpuTempC,
                networkThroughputKbps = h.netKbps,
                gpuName = h.gpuInfo,
                availableEncoders = h.availableEncoders,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            _systemHealth.value = metrics
            EngineResult.Success(metrics)
        }.getOrElse { ex ->
            _pcStatus.value = _pcStatus.value.copy(
                connected = false,
                serverState = "Unreachable",
                lastError = ex.message
            )
            EngineResult.Failure(
                reason = "Cannot connect to PC Server at ${cfg.host}:${cfg.port} (${ex.message}).",
                troubleshooting = "Verify LoopCast PC Server is running and firewall permits port ${cfg.port} on local Wi-Fi."
            )
        }
    }

    override suspend fun startStream(request: StreamRequest): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        val useVideoAudio = request.audioMixer.videoAudioEnabled &&
            !request.audioMixer.videoMuted &&
            (request.audioMixer.routingMode == AudioRoutingMode.VIDEO_ONLY || request.audioMixer.routingMode == AudioRoutingMode.BOTH)
        val useMic = request.audioMixer.micEnabled &&
            !request.audioMixer.micMuted &&
            (request.audioMixer.routingMode == AudioRoutingMode.MIC_ONLY || request.audioMixer.routingMode == AudioRoutingMode.BOTH)

        val dto = StartStreamRequestDto(
            taskId = request.taskId,
            platform = request.platformName,
            serverUrl = request.serverUrl,
            streamKey = request.streamKey,
            mediaSources = request.mediaPaths,
            resolution = request.resolution,
            fps = request.fps,
            videoBitrateKbps = request.videoBitrateKbps,
            audioBitrateKbps = request.audioBitrateKbps,
            encoderPreference = request.encoderPreference.name,
            loopMode = request.loopMode.name,
            loopCount = request.loopCount,
            transitionType = request.transitionType.name,
            transitionDurationSec = request.transitionDurationSec,
            videoAudioEnabled = useVideoAudio,
            videoVolume = request.audioMixer.videoVolume,
            micEnabled = useMic,
            micVolume = request.audioMixer.micVolume,
            micSource = request.audioMixer.micSource.name,
            watermarkEnabled = request.watermark.enabled,
            watermarkText = InputValidator.sanitizeWatermarkText(request.watermark.text),
            watermarkLogo = request.watermark.logoPathOrUri,
            watermarkPosition = request.watermark.position.name,
            watermarkOpacity = request.watermark.opacity,
            watermarkDurationSec = request.watermark.durationSeconds,
            recordSimultaneously = request.recordSimultaneously,
            recordingFormat = request.recordingFormat
        )
        return runCatching {
            val resp = api.startStream(dto)
            val body = resp.body()
            if (resp.isSuccessful && body?.ok == true) {
                restoreRemoteState()
                emitLog("RemotePC", "INFO", "PC Server started stream: ${body.message}")
                EngineResult.Success(body.taskId ?: request.taskId, body.message)
            } else {
                val err = body?.message ?: "PC Server refused stream start (HTTP ${resp.code()})."
                emitLog("RemotePC", "ERROR", err)
                EngineResult.Failure(err)
            }
        }.getOrElse { EngineResult.Failure("Failed to start PC stream: ${it.message}") }
    }

    override suspend fun stopStream(): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.stopStream()
            restoreRemoteState()
            if (resp.isSuccessful) EngineResult.Success(Unit, resp.body()?.message ?: "PC stream stopped.")
            else EngineResult.Failure("Failed to stop PC stream (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("Stop command error: ${it.message}") }
    }

    override suspend fun restartStream(request: StreamRequest): EngineResult<String> {
        stopStream()
        return startStream(request)
    }

    override suspend fun startRecording(
        taskId: String,
        inputMediaPath: String,
        outputPath: String,
        format: String
    ): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.startRecording(
                mapOf(
                    "task_id" to taskId,
                    "input_path" to inputMediaPath,
                    "format" to format
                )
            )
            if (resp.isSuccessful && resp.body()?.ok == true) {
                restoreRemoteState()
                EngineResult.Success(resp.body()?.taskId ?: taskId, resp.body()?.message ?: "PC Recording started.")
            } else {
                EngineResult.Failure(resp.body()?.message ?: "PC Recording failed (HTTP ${resp.code()}).")
            }
        }.getOrElse { EngineResult.Failure("PC Recording error: ${it.message}") }
    }

    override suspend fun stopRecording(): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.stopRecording()
            restoreRemoteState()
            if (resp.isSuccessful) EngineResult.Success(Unit, "PC Recording stopped.")
            else EngineResult.Failure("Failed to stop PC recording (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("Stop recording error: ${it.message}") }
    }

    override suspend fun updateAudioMixer(state: AudioMixerState): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        val dto = AudioMixUpdateDto(
            videoAudioEnabled = state.videoAudioEnabled && !state.videoMuted,
            videoVolume = state.videoVolume,
            videoGainDb = state.videoGainDb,
            micEnabled = state.micEnabled && !state.micMuted,
            micVolume = state.micVolume,
            micGainDb = state.micGainDb,
            micSource = state.micSource.name
        )
        return runCatching {
            val resp = api.updateAudioMixer(dto)
            if (resp.isSuccessful) EngineResult.Success(Unit) else EngineResult.Failure("HTTP ${resp.code()}")
        }.getOrElse { EngineResult.Failure(it.message ?: "Mixer sync error") }
    }

    override suspend fun probeDownloadUrl(url: String): EngineResult<MediaProbeInfo> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        if (!InputValidator.isValidDownloadUrl(url)) return EngineResult.Failure("Invalid download URL.")
        return runCatching {
            val resp = api.probeDownload(DownloadProbeRequestDto(url))
            val body = resp.body()
            if (resp.isSuccessful && body != null) {
                EngineResult.Success(
                    MediaProbeInfo(
                        url = body.url,
                        title = body.title,
                        uploader = body.uploader,
                        durationSeconds = body.duration,
                        thumbnailUrl = body.thumbnail,
                        extractor = body.extractor,
                        formats = body.formats.map {
                            MediaFormatOption(
                                formatId = it.formatId,
                                ext = it.ext,
                                resolution = it.resolution,
                                fps = it.fps,
                                vcodec = it.vcodec,
                                acodec = it.acodec,
                                filesizeBytes = it.filesize,
                                isAudioOnly = it.audioOnly,
                                width = it.width,
                                height = it.height,
                                bitrateKbps = it.bitrateKbps,
                                language = it.language,
                                formatNote = it.formatNote,
                                audioChannels = it.audioChannels,
                                isVideoOnly = it.videoOnly ?: (it.vcodec != "none" && it.acodec == "none")
                            )
                        },
                        videoId = body.videoId,
                        description = body.description,
                        channelName = body.channel?.takeIf { it.isNotBlank() } ?: body.uploader,
                        subtitles = body.subtitles.map {
                            com.example.model.SubtitleTrackInfo(
                                languageCode = it.languageCode,
                                name = it.name.ifBlank { it.languageCode },
                                extensions = it.extensions,
                                isAutomatic = false
                            )
                        },
                        automaticCaptions = body.automaticCaptions.map {
                            com.example.model.SubtitleTrackInfo(
                                languageCode = it.languageCode,
                                name = it.name.ifBlank { it.languageCode },
                                extensions = it.extensions,
                                isAutomatic = true
                            )
                        }
                    )
                )
            } else {
                val rawErr = runCatching { resp.errorBody()?.string() }.getOrNull()
                emitLog("RemotePC", "ERROR", "PC yt-dlp probe HTTP ${resp.code()}: ${rawErr?.take(300).orEmpty()}")
                val uiMsg = YtDlpMetadataParser.sanitizeErrorForUi(
                    rawError = rawErr,
                    fallback = "PC yt-dlp probe failed (HTTP ${resp.code()})."
                )
                EngineResult.Failure(uiMsg)
            }
        }.getOrElse { ex ->
            emitLog("RemotePC", "ERROR", "PC probe exception: ${ex::class.java.simpleName}: ${ex.message}")
            EngineResult.Failure(
                YtDlpMetadataParser.sanitizeErrorForUi(
                    rawError = ex.message,
                    fallback = "Unable to extract video metadata from the PC Server."
                )
            )
        }
    }

    override suspend fun startDownload(
        taskId: String,
        url: String,
        formatId: String,
        audioOnly: Boolean,
        extractMp3: Boolean,
        remuxMp4: Boolean,
        outputDir: String
    ): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.startDownload(
                StartDownloadRequestDto(
                    taskId = taskId,
                    url = url,
                    formatId = formatId,
                    audioOnly = audioOnly,
                    extractMp3 = extractMp3,
                    remuxMp4 = remuxMp4
                )
            )
            if (resp.isSuccessful && resp.body()?.ok == true) {
                restoreRemoteState()
                EngineResult.Success(resp.body()?.taskId ?: taskId, resp.body()?.message ?: "PC Download queued.")
            } else {
                EngineResult.Failure(resp.body()?.message ?: "PC Download failed (HTTP ${resp.code()}).")
            }
        }.getOrElse { EngineResult.Failure("PC Download error: ${it.message}") }
    }

    override suspend fun startAdvancedDownload(
        taskId: String,
        plan: com.example.model.ResolvedDownloadPlan,
        onProgress: (com.example.model.ActiveDownloadProgress) -> Unit
    ): EngineResult<CompletedDownloadResult> {
        onProgress(
            com.example.model.ActiveDownloadProgress(
                taskId = taskId,
                title = plan.title,
                url = plan.url,
                mode = plan.mode,
                resolutionLabel = plan.resolutionLabel,
                stage = "Dispatching to PC Server",
                progressPercent = 0f,
                totalBytes = plan.expectedSizeBytes ?: 0L
            )
        )
        val res = startDownload(
            taskId = taskId,
            url = plan.url,
            formatId = plan.ytDlpFormatSelector,
            audioOnly = plan.mode == com.example.model.DownloadMode.AUDIO_ONLY,
            extractMp3 = plan.extractAudioFormat == com.example.model.AudioOutputFormat.MP3,
            remuxMp4 = plan.mergeOutputFormat == "mp4",
            outputDir = ""
        )
        if (res is EngineResult.Failure) return res

        val completion = CompletableDeferred<EngineResult<CompletedDownloadResult>>()
        return coroutineScope {
            val wsCollector = launch {
                downloadEvents.collect { evt ->
                    if (evt.taskId != taskId) return@collect
                    when (evt.status.uppercase()) {
                        "RUNNING", "STARTING", "QUEUED" -> {
                            onProgress(
                                com.example.model.ActiveDownloadProgress(
                                    taskId = taskId,
                                    title = plan.title,
                                    url = plan.url,
                                    mode = plan.mode,
                                    resolutionLabel = plan.resolutionLabel,
                                    stage = evt.stage.ifBlank { "Downloading on PC" },
                                    progressPercent = evt.progressPercent,
                                    downloadedBytes = evt.downloadedBytes,
                                    totalBytes = evt.totalBytes.takeIf { it > 0L } ?: (plan.expectedSizeBytes ?: 0L),
                                    speedBytesPerSec = evt.speedBytesPerSec,
                                    etaSeconds = evt.etaSeconds
                                )
                            )
                        }
                        "COMPLETED" -> {
                            if (!completion.isCompleted) {
                                val rel = evt.relativePath?.takeIf { it.isNotBlank() } ?: "downloads/$taskId"
                                completion.complete(
                                    EngineResult.Success(
                                        data = CompletedDownloadResult(
                                            taskId = taskId,
                                            localFilePath = "pc://$rel",
                                            fileSizeBytes = evt.totalBytes.takeIf { it > 0L } ?: (plan.expectedSizeBytes ?: 0L),
                                            formatExt = rel.substringAfterLast('.', plan.targetExtension),
                                            resolutionLabel = plan.resolutionLabel,
                                            durationSeconds = plan.durationSeconds,
                                            sha256Checksum = null,
                                            isVerifiedPlayable = false
                                        ),
                                        message = "Completed download '${plan.title}' on PC Server ($rel)."
                                    )
                                )
                            }
                        }
                        "FAILED", "CANCELLED" -> {
                            if (!completion.isCompleted) {
                                val msg = evt.error?.takeIf { it.isNotBlank() }
                                    ?: if (evt.status.equals("CANCELLED", ignoreCase = true)) "Download cancelled by user." else "PC download failed."
                                completion.complete(EngineResult.Failure(msg))
                            }
                        }
                    }
                }
            }

            val restFallback = launch(Dispatchers.IO) {
                while (isActive && !completion.isCompleted) {
                    delay(3000L)
                    val tasksResp = runCatching { apiClient.getApi()?.getTasks() }.getOrNull()
                    val remoteTask = tasksResp?.body()?.firstOrNull { it.taskId == taskId }
                    if (remoteTask != null) {
                        when (remoteTask.status.uppercase()) {
                            "RUNNING", "STARTING" -> {
                                onProgress(
                                    com.example.model.ActiveDownloadProgress(
                                        taskId = taskId,
                                        title = plan.title,
                                        url = plan.url,
                                        mode = plan.mode,
                                        resolutionLabel = plan.resolutionLabel,
                                        stage = remoteTask.summary.ifBlank { "Processing on PC Server" },
                                        progressPercent = (remoteTask.progress * 100f).coerceIn(0f, 99f),
                                        totalBytes = plan.expectedSizeBytes ?: 0L
                                    )
                                )
                            }
                            "COMPLETED" -> {
                                if (!completion.isCompleted) {
                                    completion.complete(
                                        EngineResult.Success(
                                            data = CompletedDownloadResult(
                                                taskId = taskId,
                                                localFilePath = "pc://downloads/$taskId",
                                                fileSizeBytes = plan.expectedSizeBytes ?: 0L,
                                                formatExt = plan.targetExtension,
                                                resolutionLabel = plan.resolutionLabel,
                                                durationSeconds = plan.durationSeconds,
                                                sha256Checksum = null,
                                                isVerifiedPlayable = false
                                            ),
                                            message = "Completed download '${plan.title}' on PC Server."
                                        )
                                    )
                                }
                            }
                            "FAILED", "CANCELLED" -> {
                                if (!completion.isCompleted) {
                                    completion.complete(
                                        EngineResult.Failure(
                                            remoteTask.error?.takeIf { it.isNotBlank() }
                                                ?: if (remoteTask.status.equals("CANCELLED", ignoreCase = true)) "Download cancelled by user." else "PC download failed."
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            try {
                val finalResult = completion.await()
                if (finalResult is EngineResult.Success) {
                    fetchPcMediaFiles()
                }
                finalResult
            } finally {
                wsCollector.cancel()
                restFallback.cancel()
            }
        }
    }

    override suspend fun updateYtDlp(): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.updateYtDlp()
            if (resp.isSuccessful && resp.body()?.ok == true) {
                refreshHealth()
                EngineResult.Success(resp.body()!!.message, resp.body()!!.message)
            } else {
                EngineResult.Failure(resp.body()?.message ?: "Update failed.")
            }
        }.getOrElse { EngineResult.Failure("Update error: ${it.message}") }
    }

    override suspend fun startConversion(
        taskId: String,
        inputPath: String,
        outputPath: String,
        outputFormat: String,
        resolution: String,
        bitrateKbps: Int,
        codec: String,
        extractAudioOnly: Boolean
    ): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.startConversion(
                ConvertRequestDto(
                    taskId = taskId,
                    inputPath = inputPath,
                    outputFormat = outputFormat,
                    resolution = resolution,
                    bitrateKbps = bitrateKbps,
                    codec = codec,
                    extractAudio = extractAudioOnly
                )
            )
            if (resp.isSuccessful && resp.body()?.ok == true) {
                restoreRemoteState()
                EngineResult.Success(resp.body()?.taskId ?: taskId, resp.body()?.message ?: "PC Conversion started.")
            } else {
                EngineResult.Failure(resp.body()?.message ?: "Conversion failed (HTTP ${resp.code()}).")
            }
        }.getOrElse { EngineResult.Failure("Conversion error: ${it.message}") }
    }

    override suspend fun cancelTask(taskId: String): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.cancelTask(taskId)
            restoreRemoteState()
            if (resp.isSuccessful) EngineResult.Success(Unit, "Cancelled PC task $taskId")
            else EngineResult.Failure("Cancel failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("Cancel error: ${it.message}") }
    }

    suspend fun fetchPcMediaFiles(): EngineResult<List<PcMediaFileDto>> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.listMedia()
            if (resp.isSuccessful && resp.body() != null) {
                _pcMediaFiles.value = resp.body()!!
                EngineResult.Success(resp.body()!!)
            } else EngineResult.Failure("Failed to list PC media (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("PC media list error: ${it.message}") }
    }

    suspend fun syncPlaylist(dto: PlaylistSyncDto): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.syncPlaylist(dto)
            if (resp.isSuccessful && resp.body()?.ok == true) EngineResult.Success(resp.body()!!.message)
            else EngineResult.Failure(resp.body()?.message ?: "Playlist sync failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("Playlist sync error: ${it.message}") }
    }

    suspend fun syncSchedule(dto: ScheduleSyncDto): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.syncSchedule(dto)
            if (resp.isSuccessful && resp.body()?.ok == true) EngineResult.Success(resp.body()!!.message)
            else EngineResult.Failure(resp.body()?.message ?: "Schedule sync failed.")
        }.getOrElse { EngineResult.Failure("Schedule sync error: ${it.message}") }
    }

    suspend fun fetchRemoteLogs(): EngineResult<List<ServerLogLineDto>> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.getLogs()
            if (resp.isSuccessful && resp.body() != null) {
                _pcLogs.value = resp.body()!!
                EngineResult.Success(resp.body()!!)
            } else EngineResult.Failure("Failed to fetch PC logs.")
        }.getOrElse { EngineResult.Failure("PC logs error: ${it.message}") }
    }

    suspend fun requestServerRestart(): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.restartServer()
            if (resp.isSuccessful) EngineResult.Success(resp.body()?.message ?: "Server restart initiated.")
            else EngineResult.Failure("Unauthorized or failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("Server restart error: ${it.message}") }
    }

    suspend fun requestServerStop(): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.stopServer()
            if (resp.isSuccessful) {
                disconnectKeepPcJobsRunning()
                EngineResult.Success(resp.body()?.message ?: "Server shutdown accepted.")
            } else EngineResult.Failure("Unauthorized or failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("Server stop error: ${it.message}") }
    }

    suspend fun revokeCurrentToken(): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            api.revokeCurrentToken()
            disconnectKeepPcJobsRunning()
            EngineResult.Success(Unit)
        }.getOrElse { EngineResult.Failure("Token revocation error: ${it.message}") }
    }

    suspend fun fetchBroadcastHubState(): EngineResult<PcBroadcastHubStateDto> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.getBroadcastHubState()
            if (resp.isSuccessful && resp.body() != null) EngineResult.Success(resp.body()!!)
            else EngineResult.Failure("PC Broadcast Hub unavailable (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("PC Broadcast Hub error: ${it.message}") }
    }

    suspend fun switchPcProgramCamera(channelId: String): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.switchBroadcastCamera(mapOf("channel_id" to channelId))
            if (resp.isSuccessful) EngineResult.Success(resp.body()?.message ?: "Switched PC camera")
            else EngineResult.Failure("Failed switching PC camera (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("PC camera switch error: ${it.message}") }
    }

    suspend fun selectPcScene(layoutType: String, transitionMode: String): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.selectBroadcastScene(mapOf("layout_type" to layoutType, "transition_mode" to transitionMode))
            if (resp.isSuccessful) EngineResult.Success("Scene updated on PC")
            else EngineResult.Failure("PC scene update failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("PC scene error: ${it.message}") }
    }

    suspend fun updatePcBroadcastAudioChannel(ch: ProAudioChannelState): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.updateBroadcastAudioChannel(
                PcAudioChannelUpdateDto(
                    channelId = ch.channelId,
                    enabled = ch.enabled,
                    muted = ch.muted,
                    volume = ch.volume,
                    gainDb = ch.gainDb,
                    routeToBroadcast = ch.routeToBroadcast,
                    routeToMonitor = ch.routeToMonitor,
                    routeToRecording = ch.routeToRecording
                )
            )
            if (resp.isSuccessful) EngineResult.Success(Unit) else EngineResult.Failure("HTTP ${resp.code()}")
        }.getOrElse { EngineResult.Failure(it.message ?: "PC audio channel sync error") }
    }

    suspend fun updatePcMicDsp(cfg: MicDspConfig): EngineResult<Unit> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.updateBroadcastMicDsp(
                PcMicDspUpdateDto(
                    noiseSuppressionEnabled = cfg.noiseSuppressionEnabled,
                    level = cfg.level.name,
                    noiseGateThresholdDb = cfg.noiseGateThresholdDb,
                    highPassCutoffHz = cfg.highPassCutoffHz,
                    compressorRatio = cfg.compressorRatio,
                    audioDuckingEnabled = cfg.audioDuckingEnabled
                )
            )
            if (resp.isSuccessful) EngineResult.Success(Unit) else EngineResult.Failure("HTTP ${resp.code()}")
        }.getOrElse { EngineResult.Failure(it.message ?: "PC DSP sync error") }
    }

    suspend fun approvePcWirelessCamera(requestId: String): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.approveBroadcastWireless(requestId)
            if (resp.isSuccessful) EngineResult.Success(resp.body()?.message ?: "Approved")
            else EngineResult.Failure("PC approve failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("PC wireless approve error: ${it.message}") }
    }

    suspend fun rejectPcWirelessCamera(requestId: String): EngineResult<String> {
        val api = apiClient.getApi() ?: return EngineResult.Failure("Not connected to a PC Server.")
        return runCatching {
            val resp = api.rejectBroadcastWireless(requestId)
            if (resp.isSuccessful) EngineResult.Success(resp.body()?.message ?: "Rejected")
            else EngineResult.Failure("PC reject failed (HTTP ${resp.code()}).")
        }.getOrElse { EngineResult.Failure("PC wireless reject error: ${it.message}") }
    }

    private fun emitLog(source: String, level: String, message: String) {
        _engineLogs.tryEmit(StudioEngineLog(source = source, level = level, message = message))
    }

    companion object {
        fun parseRemoteDownloadEvent(data: JSONObject): RemoteDownloadEvent? {
            val taskId = data.optString("task_id").takeIf { it.isNotBlank() } ?: return null
            return RemoteDownloadEvent(
                taskId = taskId,
                status = data.optString("status", "RUNNING"),
                stage = data.optString("stage", "Downloading on PC"),
                progressPercent = data.optDouble("progress_percent", 0.0).toFloat(),
                downloadedBytes = data.optLong("downloaded_bytes", 0L),
                totalBytes = data.optLong("total_bytes", 0L),
                speedBytesPerSec = data.optLong("speed_bps", 0L),
                etaSeconds = data.optLong("eta_sec", -1L),
                relativePath = data.optString("relative_path").takeIf { it.isNotBlank() && it != "null" },
                error = data.optString("error").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }
}
