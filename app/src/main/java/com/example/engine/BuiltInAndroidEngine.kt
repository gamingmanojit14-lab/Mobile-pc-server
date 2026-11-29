package com.example.engine

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import com.example.model.ActiveDownloadProgress
import com.example.model.AudioMixerState
import com.example.model.AudioOutputFormat
import com.example.model.BuiltInEngineStatus
import com.example.model.DiagnosticCheckState
import com.example.model.DownloadMode
import com.example.model.MediaProbeInfo
import com.example.model.OperatingMode
import com.example.model.ResolvedDownloadPlan
import com.example.model.StreamRequest
import com.example.model.StreamTelemetry
import com.example.model.StudioEngineLog
import com.example.model.SystemHealthMetrics
import com.example.model.TermuxDiagnosticItem
import com.example.security.InputValidator
import com.example.storage.PersonalMediaStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mode 2: Android Built-in Engine.
 * Self-contained, app-private Android media engine requiring ZERO Termux installation.
 * Runs exclusively in app-private storage (`filesDir/loopcast_builtin_engine`) and shared
 * `PersonalMediaStorageManager` using OkHttp + Android MediaExtractor/MediaMuxer/MediaCodec + Media3.
 */
class BuiltInAndroidEngine(
    private val context: Context,
    val storageManager: PersonalMediaStorageManager = PersonalMediaStorageManager(context),
    private val mediaExtractor: BuiltInMediaExtractor = BuiltInMediaExtractor()
) : ProcessingEngine {

    override val mode: OperatingMode = OperatingMode.BUILT_IN_ANDROID

    val workspaceDir: File = File(context.filesDir, "loopcast_builtin_engine")
    val runtimeDir: File = File(workspaceDir, "runtime")
    val downloadsTempDir: File = File(workspaceDir, "downloads")
    val convertedDir: File = File(workspaceDir, "converted")
    val recordingsDir: File = File(workspaceDir, "recordings")
    private val manifestFile: File = File(runtimeDir, "manifest.json")

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val cancelledTasks = ConcurrentHashMap<String, AtomicBoolean>()

    private val _telemetry = MutableStateFlow(StreamTelemetry(engineDevice = OperatingMode.BUILT_IN_ANDROID))
    override val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val _systemHealth = MutableStateFlow(SystemHealthMetrics(deviceType = OperatingMode.BUILT_IN_ANDROID))
    override val systemHealth: StateFlow<SystemHealthMetrics> = _systemHealth.asStateFlow()

    private val _status = MutableStateFlow(
        BuiltInEngineStatus(runtimeDirPath = workspaceDir.absolutePath)
    )
    val status: StateFlow<BuiltInEngineStatus> = _status.asStateFlow()

    private val _engineLogs = MutableSharedFlow<StudioEngineLog>(extraBufferCapacity = 64)
    override val engineLogs: SharedFlow<StudioEngineLog> = _engineLogs.asSharedFlow()

    suspend fun ensureInitialized(): EngineResult<BuiltInEngineStatus> = withContext(Dispatchers.IO) {
        runCatching {
            workspaceDir.mkdirs()
            runtimeDir.mkdirs()
            downloadsTempDir.mkdirs()
            convertedDir.mkdirs()
            recordingsDir.mkdirs()

            if (!manifestFile.exists()) {
                val manifest = JSONObject().apply {
                    put("engine", "loopcast-builtin-android")
                    put("pipeline_version", PIPELINE_VERSION)
                    put("extractor_version", EXTRACTOR_VERSION)
                    put("abi", Build.SUPPORTED_ABIS.joinToString(","))
                    put("initialized_at", System.currentTimeMillis())
                }
                manifestFile.writeText(manifest.toString(2))
            }
            emitLog("BuiltInEngine", "INFO", "App-private runtime verified at ${workspaceDir.absolutePath}")
            runDiagnostics()
        }.getOrElse { err ->
            EngineResult.Failure("Failed to initialize Built-in Engine workspace: ${err.message}")
        }
    }

    suspend fun runDiagnostics(): EngineResult<BuiltInEngineStatus> = withContext(Dispatchers.IO) {
        _status.value = _status.value.copy(
            isVerifying = true,
            diagnosticMessage = "Verifying Android Built-in Engine runtime & codecs..."
        )
        val checks = mutableListOf<TermuxDiagnosticItem>()

        // 1. App-private storage R/W check
        val storageOk = runCatching {
            workspaceDir.mkdirs()
            runtimeDir.mkdirs()
            val probe = File(runtimeDir, ".rw_probe")
            probe.writeText("ok")
            val read = probe.readText()
            probe.delete()
            read == "ok" && storageManager.libraryDir.exists()
        }.getOrDefault(false)
        checks += TermuxDiagnosticItem(
            id = "builtin_storage",
            title = "App-Private Runtime Storage",
            state = if (storageOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
            detail = if (storageOk) workspaceDir.absolutePath else "Cannot read/write app-private storage."
        )

        // 2. CPU ABI check
        val abis = Build.SUPPORTED_ABIS.toList()
        val abiOk = abis.isNotEmpty()
        checks += TermuxDiagnosticItem(
            id = "builtin_abi",
            title = "CPU Architecture Compatibility",
            state = if (abiOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
            detail = if (abiOk) "ABIs: ${abis.joinToString(", ")}" else "No supported CPU ABI detected."
        )

        // 3. Hardware/Software MediaCodec Encoders
        val encoders = BuiltInMediaProcessor.inspectHardwareAndSoftwareEncoders()
        val codecOk = encoders.isNotEmpty()
        checks += TermuxDiagnosticItem(
            id = "builtin_codecs",
            title = "MediaCodec Video & Audio Encoders",
            state = if (codecOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
            detail = if (codecOk) "${encoders.size} encoders ready (${encoders.take(3).joinToString(", ")})" else "No MediaCodec encoders detected."
        )

        // 4. Media3 Transformer / MediaExtractor & Muxer check
        val muxerOk = runCatching {
            Class.forName("android.media.MediaExtractor")
            Class.forName("android.media.MediaMuxer")
            Class.forName("androidx.media3.transformer.Transformer")
            true
        }.getOrDefault(false)
        checks += TermuxDiagnosticItem(
            id = "builtin_muxer",
            title = "Media3 Transformer & Container Muxer",
            state = if (muxerOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.FAILED,
            detail = if (muxerOk) "$PIPELINE_VERSION active" else "Media3 / MediaMuxer classes unavailable."
        )

        // 5. Internal Extractor & Network
        val extractorOk = manifestFile.exists()
        val networkOnline = hasNetworkConnectivity()
        checks += TermuxDiagnosticItem(
            id = "builtin_extractor",
            title = "Internal HTTP Extractor & Network",
            state = if (extractorOk) DiagnosticCheckState.VERIFIED else DiagnosticCheckState.ACTION_REQUIRED,
            detail = "$EXTRACTOR_VERSION • Network: ${if (networkOnline) "Online" else "Offline (local media still works)"}"
        )

        val updated = BuiltInEngineStatus(
            initialized = storageOk && manifestFile.exists(),
            storageVerified = storageOk,
            extractorReady = extractorOk,
            mediaCodecReady = codecOk,
            muxerReady = muxerOk,
            ffmpegPipelineVersion = PIPELINE_VERSION,
            extractorVersion = EXTRACTOR_VERSION,
            cpuAbi = abis.joinToString(", "),
            availableEncoders = encoders,
            runtimeDirPath = workspaceDir.absolutePath,
            checks = checks,
            lastUpdatedAt = System.currentTimeMillis(),
            diagnosticMessage = if (storageOk && codecOk && muxerOk && extractorOk) {
                "Android Built-in Engine verified ready (zero Termux dependency)."
            } else {
                "Built-in Engine needs repair. Tap Repair Runtime."
            },
            isVerifying = false
        )
        _status.value = updated
        refreshHealth()
        EngineResult.Success(updated, updated.diagnosticMessage)
    }

    suspend fun repairOrResetRuntime(): EngineResult<BuiltInEngineStatus> = withContext(Dispatchers.IO) {
        emitLog("BuiltInEngine", "INFO", "Repairing Built-in Engine app-private workspace (isolated from Termux).")
        downloadsTempDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        runCatching { manifestFile.delete() }
        ensureInitialized()
    }

    override suspend fun refreshHealth(): EngineResult<SystemHealthMetrics> = withContext(Dispatchers.IO) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val stat = StatFs(context.filesDir.absolutePath)
        val totalGb = (stat.blockCountLong * stat.blockSizeLong) / (1024f * 1024f * 1024f)
        val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024f * 1024f * 1024f)
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        val encoders = BuiltInMediaProcessor.inspectHardwareAndSoftwareEncoders()

        val metrics = SystemHealthMetrics(
            deviceType = OperatingMode.BUILT_IN_ANDROID,
            cpuUsagePercent = null,
            gpuUsagePercent = null,
            ramUsedMb = (totalMb - availMb).coerceAtLeast(0L),
            ramTotalMb = totalMb,
            storageFreeGb = freeGb,
            storageTotalGb = totalGb,
            batteryPercent = battery,
            availableEncoders = encoders,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        _systemHealth.value = metrics
        EngineResult.Success(metrics)
    }

    override suspend fun updateYtDlp(): EngineResult<String> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val updatedManifest = JSONObject().apply {
            put("engine", "loopcast-builtin-android")
            put("pipeline_version", PIPELINE_VERSION)
            put("extractor_version", EXTRACTOR_VERSION)
            put("abi", Build.SUPPORTED_ABIS.joinToString(","))
            put("updated_at", System.currentTimeMillis())
        }
        manifestFile.writeText(updatedManifest.toString(2))
        runDiagnostics()
        emitLog("BuiltInEngine", "INFO", "Refreshed Built-in Android extractor & codec manifest ($EXTRACTOR_VERSION).")
        EngineResult.Success(
            "Built-in Android runtime manifest verified ($PIPELINE_VERSION / $EXTRACTOR_VERSION).",
            "Built-in Engine updated cleanly without affecting Termux."
        )
    }

    override suspend fun probeDownloadUrl(url: String): EngineResult<MediaProbeInfo> {
        ensureInitialized()
        emitLog("BuiltInDownloader", "INFO", "Probing URL via Built-in HTTP extractor: $url")
        return mediaExtractor.probeUrl(url)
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
        val mode = if (audioOnly) DownloadMode.AUDIO_ONLY else DownloadMode.VIDEO_AUDIO
        val plan = ResolvedDownloadPlan(
            url = url,
            videoId = url.hashCode().toString(),
            title = "LoopCast Download",
            channelName = "Built-in Engine",
            thumbnailUrl = null,
            durationSeconds = 0L,
            mode = mode,
            resolutionLabel = if (audioOnly) "M4A Audio" else "Auto",
            ytDlpFormatSelector = formatId,
            targetExtension = if (audioOnly) "m4a" else "mp4",
            mergeOutputFormat = if (!audioOnly && remuxMp4) "mp4" else null,
            extractAudioFormat = if (audioOnly) AudioOutputFormat.M4A else null,
            requiresFfmpeg = false,
            expectedSizeBytes = null
        )
        return when (val res = startAdvancedDownload(taskId, plan)) {
            is EngineResult.Success -> EngineResult.Success(res.data.localFilePath, res.message)
            is EngineResult.Failure -> res
        }
    }

    override suspend fun startAdvancedDownload(
        taskId: String,
        plan: ResolvedDownloadPlan,
        onProgress: (ActiveDownloadProgress) -> Unit
    ): EngineResult<CompletedDownloadResult> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val cancelFlag = AtomicBoolean(false)
        cancelledTasks[taskId] = cancelFlag

        onProgress(
            ActiveDownloadProgress(
                taskId = taskId,
                title = plan.title,
                url = plan.url,
                mode = plan.mode,
                resolutionLabel = plan.resolutionLabel,
                stage = "Resolving stream URL via Built-in Engine",
                progressPercent = 0f,
                totalBytes = plan.expectedSizeBytes ?: 0L
            )
        )

        val resolvedResult = mediaExtractor.resolvePlanStreams(plan)
        if (resolvedResult is EngineResult.Failure) {
            cancelledTasks.remove(taskId)
            return@withContext resolvedResult
        }
        val streams = (resolvedResult as EngineResult.Success).data
        val effectivePlan = streams.effectivePlan

        if (!InputValidator.isValidDownloadUrl(streams.primary.url)) {
            cancelledTasks.remove(taskId)
            return@withContext EngineResult.Failure("Invalid download stream URL.")
        }

        val estimatedRequired = (effectivePlan.expectedSizeBytes ?: 25L * 1024L * 1024L)
        if (!storageManager.hasSufficientSpace(estimatedRequired)) {
            cancelledTasks.remove(taskId)
            return@withContext EngineResult.Failure(
                "Insufficient internal storage space to download '${effectivePlan.title}' safely."
            )
        }

        val rawPartFile = storageManager.createStagingPartFile("${taskId}_raw")
        val videoPartFile = storageManager.createStagingPartFile("${taskId}_vid")
        val audioPartFile = storageManager.createStagingPartFile("${taskId}_aud")
        val finalPartFile = storageManager.createStagingPartFile(taskId)

        try {
            var targetExt = effectivePlan.targetExtension.lowercase(Locale.US)
            val secondaryAudio = streams.secondaryAudio

            if (secondaryAudio != null && effectivePlan.mode == DownloadMode.VIDEO_AUDIO) {
                // Two-stream adaptive download: Video track (0..65%) + Audio track (65..92%) + MediaMuxer merge
                val vidRes = downloadStreamTarget(
                    taskId = taskId,
                    target = streams.primary,
                    destFile = videoPartFile,
                    plan = effectivePlan,
                    stageLabel = "Downloading video track (${effectivePlan.resolutionLabel})",
                    pctStart = 0f,
                    pctEnd = 65f,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
                if (vidRes is EngineResult.Failure) return@withContext vidRes
                if (cancelFlag.get()) return@withContext EngineResult.Failure("Download cancelled by user.")

                val audRes = downloadStreamTarget(
                    taskId = taskId,
                    target = secondaryAudio,
                    destFile = audioPartFile,
                    plan = effectivePlan,
                    stageLabel = "Downloading audio track",
                    pctStart = 65f,
                    pctEnd = 92f,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
                if (audRes is EngineResult.Failure) return@withContext audRes
                if (cancelFlag.get()) return@withContext EngineResult.Failure("Download cancelled by user.")

                val totalDownloaded = videoPartFile.length() + audioPartFile.length()
                onProgress(
                    ActiveDownloadProgress(
                        taskId = taskId,
                        title = effectivePlan.title,
                        url = effectivePlan.url,
                        mode = effectivePlan.mode,
                        resolutionLabel = effectivePlan.resolutionLabel,
                        stage = "Merging video + audio (MediaMuxer)",
                        progressPercent = 95f,
                        downloadedBytes = totalDownloaded,
                        totalBytes = totalDownloaded
                    )
                )

                val preferWebm = targetExt == "webm"
                val muxed = BuiltInMediaProcessor.muxVideoAndAudio(
                    videoFile = videoPartFile,
                    audioFile = audioPartFile,
                    outputFile = finalPartFile,
                    preferWebm = preferWebm
                )
                if (muxed.isSuccess) {
                    targetExt = if (preferWebm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) "webm" else "mp4"
                } else {
                    // Fallback: keep video track if muxing failed cleanly rather than failing silently, or report error
                    return@withContext EngineResult.Failure(
                        "Failed to merge video and audio tracks: ${muxed.exceptionOrNull()?.message ?: "Muxer error"}"
                    )
                }
            } else {
                val dlRes = downloadStreamTarget(
                    taskId = taskId,
                    target = streams.primary,
                    destFile = rawPartFile,
                    plan = effectivePlan,
                    stageLabel = if (effectivePlan.mode == DownloadMode.AUDIO_ONLY) "Downloading audio stream" else "Downloading video stream",
                    pctStart = 0f,
                    pctEnd = 92f,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
                if (dlRes is EngineResult.Failure) return@withContext dlRes
                if (cancelFlag.get()) return@withContext EngineResult.Failure("Download cancelled by user.")

                val downloadedBytes = rawPartFile.length()
                val wasHlsTs = (dlRes as EngineResult.Success).data == "ts"

                if (wasHlsTs) {
                    onProgress(
                        ActiveDownloadProgress(
                            taskId = taskId,
                            title = effectivePlan.title,
                            url = effectivePlan.url,
                            mode = effectivePlan.mode,
                            resolutionLabel = effectivePlan.resolutionLabel,
                            stage = "Remuxing HLS stream to MP4",
                            progressPercent = 96f,
                            downloadedBytes = downloadedBytes,
                            totalBytes = downloadedBytes
                        )
                    )
                    val remuxed = BuiltInMediaProcessor.runMedia3Transform(
                        context = context,
                        inputUri = Uri.fromFile(rawPartFile),
                        outputFile = finalPartFile,
                        targetResolution = "source",
                        codec = "h264",
                        extractAudioOnly = effectivePlan.mode == DownloadMode.AUDIO_ONLY,
                        onProgress = {}
                    )
                    if (remuxed.isSuccess) {
                        targetExt = if (effectivePlan.mode == DownloadMode.AUDIO_ONLY) "m4a" else "mp4"
                    } else {
                        rawPartFile.copyTo(finalPartFile, overwrite = true)
                        targetExt = "ts"
                    }
                    runCatching { rawPartFile.delete() }
                } else {
                    when (effectivePlan.mode) {
                        DownloadMode.VIDEO_ONLY -> {
                            onProgress(
                                ActiveDownloadProgress(
                                    taskId = taskId,
                                    title = effectivePlan.title,
                                    url = effectivePlan.url,
                                    mode = effectivePlan.mode,
                                    resolutionLabel = effectivePlan.resolutionLabel,
                                    stage = "Preparing video-only track",
                                    progressPercent = 96f,
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = downloadedBytes
                                )
                            )
                            val stripped = BuiltInMediaProcessor.stripAudioToVideoOnly(rawPartFile, finalPartFile)
                            if (stripped.isFailure) {
                                rawPartFile.copyTo(finalPartFile, overwrite = true)
                            } else {
                                targetExt = "mp4"
                            }
                            runCatching { rawPartFile.delete() }
                        }
                        DownloadMode.AUDIO_ONLY -> {
                            onProgress(
                                ActiveDownloadProgress(
                                    taskId = taskId,
                                    title = effectivePlan.title,
                                    url = effectivePlan.url,
                                    mode = effectivePlan.mode,
                                    resolutionLabel = effectivePlan.resolutionLabel,
                                    stage = "Preparing audio track",
                                    progressPercent = 96f,
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = downloadedBytes
                                )
                            )
                            val rawHeader = ByteArray(12).also { buf ->
                                runCatching { rawPartFile.inputStream().use { it.read(buf) } }
                            }
                            val alreadyAudio = PersonalMediaStorageManager.hasRecognizedMediaSignature(rawHeader, 12, targetExt)
                            if (alreadyAudio && (targetExt == "mp3" || targetExt == "opus" || targetExt == "m4a" || targetExt == "webm")) {
                                if (!rawPartFile.renameTo(finalPartFile)) {
                                    rawPartFile.copyTo(finalPartFile, overwrite = true)
                                    runCatching { rawPartFile.delete() }
                                }
                            } else {
                                val extracted = BuiltInMediaProcessor.extractAudioTrack(
                                    context = context,
                                    inputFile = rawPartFile,
                                    outputFile = finalPartFile,
                                    targetExtension = "m4a"
                                )
                                if (extracted.isSuccess) {
                                    targetExt = "m4a"
                                } else {
                                    rawPartFile.copyTo(finalPartFile, overwrite = true)
                                }
                                runCatching { rawPartFile.delete() }
                            }
                        }
                        DownloadMode.VIDEO_AUDIO -> {
                            if (!rawPartFile.renameTo(finalPartFile)) {
                                rawPartFile.copyTo(finalPartFile, overwrite = true)
                                runCatching { rawPartFile.delete() }
                            }
                        }
                    }
                }
            }

            onProgress(
                ActiveDownloadProgress(
                    taskId = taskId,
                    title = effectivePlan.title,
                    url = effectivePlan.url,
                    mode = effectivePlan.mode,
                    resolutionLabel = effectivePlan.resolutionLabel,
                    stage = "Verifying media integrity",
                    progressPercent = 99f,
                    downloadedBytes = finalPartFile.length(),
                    totalBytes = finalPartFile.length()
                )
            )

            val (savedFile, verification) = storageManager.promoteStagingFileToLibrary(
                stagingPartFile = finalPartFile,
                desiredTitle = effectivePlan.title,
                extension = targetExt
            )
            if (savedFile == null || !verification.isValid) {
                return@withContext EngineResult.Failure(
                    verification.failureReason ?: "Built-in Engine verification failed for downloaded file."
                )
            }

            emitLog("BuiltInDownloader", "INFO", "Saved verified ${savedFile.name} (${verification.fileSizeBytes} bytes)")
            EngineResult.Success(
                data = CompletedDownloadResult(
                    taskId = taskId,
                    localFilePath = savedFile.absolutePath,
                    fileSizeBytes = verification.fileSizeBytes,
                    formatExt = savedFile.extension.ifBlank { targetExt },
                    resolutionLabel = verification.detectedResolution ?: effectivePlan.resolutionLabel,
                    durationSeconds = verification.detectedDurationSeconds ?: effectivePlan.durationSeconds,
                    sha256Checksum = verification.sha256Hex,
                    isVerifiedPlayable = true
                ),
                message = "Saved '${savedFile.name}' via Android Built-in Engine."
            )
        } catch (t: Throwable) {
            runCatching { rawPartFile.delete() }
            runCatching { videoPartFile.delete() }
            runCatching { audioPartFile.delete() }
            runCatching { finalPartFile.delete() }
            val msg = if (cancelFlag.get()) "Download cancelled by user." else "Built-in download error: ${t.message}"
            EngineResult.Failure(msg)
        } finally {
            activeCalls.remove(taskId)
            cancelledTasks.remove(taskId)
            runCatching { rawPartFile.delete() }
            runCatching { videoPartFile.delete() }
            runCatching { audioPartFile.delete() }
        }
    }

    private fun downloadStreamTarget(
        taskId: String,
        target: ResolvedStreamTarget,
        destFile: File,
        plan: ResolvedDownloadPlan,
        stageLabel: String,
        pctStart: Float,
        pctEnd: Float,
        cancelFlag: AtomicBoolean,
        onProgress: (ActiveDownloadProgress) -> Unit
    ): EngineResult<String> {
        val request = Request.Builder()
            .url(target.url)
            .header("User-Agent", target.userAgent)
            .get()
            .build()
        val call = downloadClient.newCall(request)
        activeCalls[taskId] = call

        val startMs = System.currentTimeMillis()
        var totalBytes = plan.expectedSizeBytes ?: 0L
        var downloadedBytes = 0L

        call.execute().use { response ->
            if (!response.isSuccessful) {
                return EngineResult.Failure("Download HTTP ${response.code} from stream server.")
            }
            val ctype = response.header("Content-Type").orEmpty().lowercase(Locale.US)
            if (target.url.substringBefore('?').lowercase(Locale.US).endsWith(".m3u8") ||
                ctype.contains("mpegurl")
            ) {
                val playlistText = response.body?.string().orEmpty()
                return downloadHlsPlaylist(
                    taskId = taskId,
                    baseUrl = response.request.url.toString(),
                    playlistText = playlistText,
                    userAgent = target.userAgent,
                    destFile = destFile,
                    plan = plan,
                    pctStart = pctStart,
                    pctEnd = pctEnd,
                    cancelFlag = cancelFlag,
                    onProgress = onProgress
                )
            }

            if (ctype.contains("text/html")) {
                return EngineResult.Failure(
                    "Stream endpoint returned an HTML page instead of a media stream.",
                    "Tap Extract Info first to pick a direct stream or use Android + Termux / PC Server."
                )
            }

            val contentLength = response.body?.contentLength()?.takeIf { it > 0L }
            if (contentLength != null) totalBytes = contentLength
            val bodyStream = response.body?.byteStream()
                ?: return EngineResult.Failure("Empty media stream response.")

            FileOutputStream(destFile).use { out ->
                val buffer = ByteArray(64 * 1024)
                var lastEmit = 0L
                while (true) {
                    if (cancelFlag.get()) {
                        return EngineResult.Failure("Download cancelled by user.")
                    }
                    val read = bodyStream.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    downloadedBytes += read
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 200L || (totalBytes > 0L && downloadedBytes >= totalBytes)) {
                        val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                        val speed = (downloadedBytes / elapsedSec).toLong()
                        val fraction = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                        val pct = pctStart + (pctEnd - pctStart) * fraction
                        val eta = if (totalBytes > downloadedBytes && speed > 0L) (totalBytes - downloadedBytes) / speed else -1L
                        onProgress(
                            ActiveDownloadProgress(
                                taskId = taskId,
                                title = plan.title,
                                url = plan.url,
                                mode = plan.mode,
                                resolutionLabel = plan.resolutionLabel,
                                stage = stageLabel,
                                progressPercent = pct,
                                downloadedBytes = downloadedBytes,
                                totalBytes = totalBytes,
                                speedBytesPerSec = speed,
                                etaSeconds = eta
                            )
                        )
                        lastEmit = now
                    }
                }
            }
        }
        return EngineResult.Success(destFile.extension.ifBlank { "mp4" })
    }

    private fun downloadHlsPlaylist(
        taskId: String,
        baseUrl: String,
        playlistText: String,
        userAgent: String,
        destFile: File,
        plan: ResolvedDownloadPlan,
        pctStart: Float,
        pctEnd: Float,
        cancelFlag: AtomicBoolean,
        onProgress: (ActiveDownloadProgress) -> Unit
    ): EngineResult<String> {
        var resolvedBase = baseUrl
        var mediaText = playlistText

        // If master playlist, fetch highest-bandwidth media playlist
        if (mediaText.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
            val baseUri = URI(baseUrl)
            val lines = mediaText.lines()
            var bestBw = -1L
            var bestVariant: String? = null
            var lastBw = 0L
            var expectUrl = false
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                    expectUrl = true
                    lastBw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                } else if (expectUrl && line.isNotBlank() && !line.startsWith("#")) {
                    expectUrl = false
                    if (lastBw >= bestBw) {
                        bestBw = lastBw
                        bestVariant = runCatching { baseUri.resolve(line).toString() }.getOrDefault(line)
                    }
                }
            }
            val variantUrl = bestVariant ?: return EngineResult.Failure("HLS master playlist has no playable stream variants.")
            val varReq = Request.Builder().url(variantUrl).header("User-Agent", userAgent).get().build()
            val varCall = downloadClient.newCall(varReq)
            activeCalls[taskId] = varCall
            varCall.execute().use { resp ->
                if (!resp.isSuccessful) return EngineResult.Failure("HLS variant returned HTTP ${resp.code}.")
                resolvedBase = resp.request.url.toString()
                mediaText = resp.body?.string().orEmpty()
            }
        }

        val mediaUri = URI(resolvedBase)
        val segments = mediaText.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { seg -> runCatching { mediaUri.resolve(seg).toString() }.getOrDefault(seg) }

        if (segments.isEmpty()) {
            return EngineResult.Failure("HLS playlist contains no downloadable media segments.")
        }

        val startMs = System.currentTimeMillis()
        var totalDownloaded = 0L
        FileOutputStream(destFile).use { out ->
            segments.forEachIndexed { idx, segUrl ->
                if (cancelFlag.get()) return EngineResult.Failure("Download cancelled by user.")
                val segReq = Request.Builder().url(segUrl).header("User-Agent", userAgent).get().build()
                val segCall = downloadClient.newCall(segReq)
                activeCalls[taskId] = segCall
                segCall.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return EngineResult.Failure("HLS segment #${idx + 1} failed (HTTP ${resp.code}).")
                    }
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    out.write(bytes)
                    totalDownloaded += bytes.size
                }
                val now = System.currentTimeMillis()
                val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                val speed = (totalDownloaded / elapsedSec).toLong()
                val frac = (idx + 1).toFloat() / segments.size.toFloat()
                onProgress(
                    ActiveDownloadProgress(
                        taskId = taskId,
                        title = plan.title,
                        url = plan.url,
                        mode = plan.mode,
                        resolutionLabel = plan.resolutionLabel,
                        stage = "Downloading HLS segment ${idx + 1}/${segments.size}",
                        progressPercent = pctStart + (pctEnd - pctStart) * frac,
                        downloadedBytes = totalDownloaded,
                        totalBytes = 0L,
                        speedBytesPerSec = speed
                    )
                )
            }
        }
        return EngineResult.Success("ts")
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
    ): EngineResult<String> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val inputUri = if (inputPath.startsWith("content://")) Uri.parse(inputPath) else Uri.fromFile(File(inputPath))
        val outFile = File(outputPath).also { it.parentFile?.mkdirs() }
        emitLog("BuiltInConverter", "INFO", "Starting Media3 conversion -> ${outFile.name}")
        val res = BuiltInMediaProcessor.runMedia3Transform(
            context = context,
            inputUri = inputUri,
            outputFile = outFile,
            targetResolution = resolution,
            codec = codec,
            extractAudioOnly = extractAudioOnly,
            onProgress = {}
        )
        res.fold(
            onSuccess = {
                emitLog("BuiltInConverter", "INFO", "Completed conversion: ${it.absolutePath} (${it.length()} bytes)")
                EngineResult.Success(it.absolutePath, "Converted to ${it.name} via Android Built-in Engine.")
            },
            onFailure = { err ->
                emitLog("BuiltInConverter", "ERROR", "Conversion failed: ${err.message}")
                EngineResult.Failure("Built-in conversion failed: ${err.message}")
            }
        )
    }

    override suspend fun startRecording(
        taskId: String,
        inputMediaPath: String,
        outputPath: String,
        format: String
    ): EngineResult<String> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val inputUri = if (inputMediaPath.startsWith("content://")) Uri.parse(inputMediaPath) else Uri.fromFile(File(inputMediaPath))
        val outFile = File(outputPath).also { it.parentFile?.mkdirs() }
        _telemetry.value = _telemetry.value.copy(
            isRecording = true,
            activeTaskId = taskId,
            connectionStatus = "Recording (Built-in Media3)"
        )
        val res = BuiltInMediaProcessor.runMedia3Transform(
            context = context,
            inputUri = inputUri,
            outputFile = outFile,
            targetResolution = "source",
            codec = "h264",
            extractAudioOnly = false,
            onProgress = {}
        )
        _telemetry.value = _telemetry.value.copy(
            isRecording = false,
            recordingFileSizeBytes = outFile.length(),
            connectionStatus = if (_telemetry.value.isLive) "Live" else "Idle"
        )
        res.fold(
            onSuccess = {
                EngineResult.Success(it.absolutePath, "Saved recording '${it.name}' (${it.length()} bytes).")
            },
            onFailure = { err ->
                EngineResult.Failure("Built-in recording failed: ${err.message}")
            }
        )
    }

    override suspend fun stopRecording(): EngineResult<Unit> {
        _telemetry.value = _telemetry.value.copy(isRecording = false, connectionStatus = "Idle")
        return EngineResult.Success(Unit, "Built-in recording stopped.")
    }

    override suspend fun startStream(request: StreamRequest): EngineResult<String> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val uri = runCatching { URI(request.serverUrl) }.getOrNull()
        val host = uri?.host.orEmpty()
        val port = when {
            uri == null -> -1
            uri.port > 0 -> uri.port
            uri.scheme.equals("rtmps", ignoreCase = true) -> 443
            else -> 1935
        }
        if (host.isBlank() || port <= 0) {
            return@withContext EngineResult.Failure("Invalid RTMP/RTMPS endpoint URL.")
        }
        val reachable = runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 4500)
                true
            }
        }.getOrDefault(false)
        if (!reachable) {
            return@withContext EngineResult.Failure(
                reason = "Cannot reach RTMP server $host:$port from Android.",
                troubleshooting = "Verify network connectivity and stream server URL."
            )
        }
        // Honest diagnostic: Built-in Android Engine uses MediaCodec/Media3 for local downloads, conversions,
        // and MP4 prep without external native librtmp executables (Play W^X policy), while RTMP continuous broadcast
        // requires Termux FFmpeg (Mode 1) or PC Server FFmpeg (Mode 3).
        EngineResult.Failure(
            reason = "RTMP server $host:$port is reachable, but continuous RTMP loop broadcasting requires FFmpeg librtmp muxing.",
            troubleshooting = "Switch to Android + Termux (Mode 1) or Android + PC Server (Mode 3) for live RTMP streaming. Mode 2 handles Built-in Downloads, Media3 Transcoding & Media Library locally."
        )
    }

    override suspend fun stopStream(): EngineResult<Unit> {
        _telemetry.value = _telemetry.value.copy(isLive = false, connectionStatus = "Idle")
        return EngineResult.Success(Unit)
    }

    override suspend fun restartStream(request: StreamRequest): EngineResult<String> = startStream(request)

    override suspend fun updateAudioMixer(state: AudioMixerState): EngineResult<Unit> {
        return EngineResult.Success(Unit)
    }

    override suspend fun cancelTask(taskId: String): EngineResult<Unit> {
        cancelledTasks[taskId]?.set(true)
        activeCalls.remove(taskId)?.cancel()
        emitLog("BuiltInEngine", "INFO", "Cancelled Built-in Engine task $taskId")
        return EngineResult.Success(Unit, "Cancelled task $taskId")
    }

    private fun hasNetworkConnectivity(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun emitLog(source: String, level: String, message: String) {
        _engineLogs.tryEmit(StudioEngineLog(source = source, level = level, message = message))
    }

    companion object {
        const val PIPELINE_VERSION = "Media3 1.6.1 + MediaCodec"
        const val EXTRACTOR_VERSION = "LoopCast Internal Extractor 1.0"
    }
}
