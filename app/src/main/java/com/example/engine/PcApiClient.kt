package com.example.engine

import android.content.Context
import android.net.Uri
import com.example.model.AudioMixUpdateDto
import com.example.model.ConvertRequestDto
import com.example.model.DownloadProbeRequestDto
import com.example.model.DownloadProbeResponseDto
import com.example.model.PairApprovalStatusDto
import com.example.model.PairRequestDto
import com.example.model.PairResponseDto
import com.example.model.PcAudioChannelUpdateDto
import com.example.model.PcBroadcastHubStateDto
import com.example.model.PcMediaFileDto
import com.example.model.PcMicDspUpdateDto
import com.example.model.PlaylistSyncDto
import com.example.model.RemoteTaskDto
import com.example.model.ScheduleSyncDto
import com.example.model.ServerActionResponseDto
import com.example.model.ServerHealthDto
import com.example.model.ServerLogLineDto
import com.example.model.StartDownloadRequestDto
import com.example.model.StartStreamRequestDto
import com.example.model.StreamStatusDto
import com.example.model.UploadVerifyResponseDto
import com.example.security.InputValidator
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

interface LoopCastPcApiService {
    @POST("api/v1/auth/pair")
    suspend fun pairDevice(@Body body: PairRequestDto): Response<PairResponseDto>

    @GET("api/v1/auth/pair/status/{requestId}")
    suspend fun getPairApprovalStatus(@Path("requestId") requestId: String): Response<PairApprovalStatusDto>

    @POST("api/v1/auth/revoke")
    suspend fun revokeCurrentToken(): Response<ServerActionResponseDto>

    @GET("api/v1/health")
    suspend fun getHealth(): Response<ServerHealthDto>

    @GET("api/v1/stream/status")
    suspend fun getStreamStatus(): Response<StreamStatusDto>

    @POST("api/v1/stream/start")
    suspend fun startStream(@Body body: StartStreamRequestDto): Response<ServerActionResponseDto>

    @POST("api/v1/stream/stop")
    suspend fun stopStream(): Response<ServerActionResponseDto>

    @POST("api/v1/stream/restart")
    suspend fun restartStream(@Body body: StartStreamRequestDto): Response<ServerActionResponseDto>

    @POST("api/v1/recording/start")
    suspend fun startRecording(@Body body: Map<String, String>): Response<ServerActionResponseDto>

    @POST("api/v1/recording/stop")
    suspend fun stopRecording(): Response<ServerActionResponseDto>

    @POST("api/v1/audio/mixer")
    suspend fun updateAudioMixer(@Body body: AudioMixUpdateDto): Response<ServerActionResponseDto>

    @POST("api/v1/downloader/probe")
    suspend fun probeDownload(@Body body: DownloadProbeRequestDto): Response<DownloadProbeResponseDto>

    @POST("api/v1/downloader/start")
    suspend fun startDownload(@Body body: StartDownloadRequestDto): Response<ServerActionResponseDto>

    @POST("api/v1/downloader/update")
    suspend fun updateYtDlp(): Response<ServerActionResponseDto>

    @POST("api/v1/converter/start")
    suspend fun startConversion(@Body body: ConvertRequestDto): Response<ServerActionResponseDto>

    @GET("api/v1/tasks")
    suspend fun getTasks(): Response<List<RemoteTaskDto>>

    @POST("api/v1/tasks/{taskId}/cancel")
    suspend fun cancelTask(@Path("taskId") taskId: String): Response<ServerActionResponseDto>

    @GET("api/v1/media/list")
    suspend fun listMedia(): Response<List<PcMediaFileDto>>

    @POST("api/v1/playlists/sync")
    suspend fun syncPlaylist(@Body body: PlaylistSyncDto): Response<ServerActionResponseDto>

    @POST("api/v1/schedules/sync")
    suspend fun syncSchedule(@Body body: ScheduleSyncDto): Response<ServerActionResponseDto>

    @GET("api/v1/logs")
    suspend fun getLogs(): Response<List<ServerLogLineDto>>

    @POST("api/v1/server/restart")
    suspend fun restartServer(): Response<ServerActionResponseDto>

    @POST("api/v1/server/stop")
    suspend fun stopServer(): Response<ServerActionResponseDto>

    @GET("api/v1/broadcast/state")
    suspend fun getBroadcastHubState(): Response<PcBroadcastHubStateDto>

    @POST("api/v1/broadcast/camera/switch")
    suspend fun switchBroadcastCamera(@Body body: Map<String, String>): Response<ServerActionResponseDto>

    @POST("api/v1/broadcast/scene")
    suspend fun selectBroadcastScene(@Body body: Map<String, String>): Response<ServerActionResponseDto>

    @POST("api/v1/broadcast/audio/channel")
    suspend fun updateBroadcastAudioChannel(@Body body: PcAudioChannelUpdateDto): Response<ServerActionResponseDto>

    @POST("api/v1/broadcast/audio/dsp")
    suspend fun updateBroadcastMicDsp(@Body body: PcMicDspUpdateDto): Response<ServerActionResponseDto>

    @POST("api/v1/broadcast/wireless/approve/{requestId}")
    suspend fun approveBroadcastWireless(@Path("requestId") requestId: String): Response<ServerActionResponseDto>

    @POST("api/v1/broadcast/wireless/reject/{requestId}")
    suspend fun rejectBroadcastWireless(@Path("requestId") requestId: String): Response<ServerActionResponseDto>
}

data class PcEndpointConfig(
    val host: String,
    val port: Int,
    val useTls: Boolean,
    val authToken: String
) {
    val httpBaseUrl: String
        get() = "${if (useTls) "https" else "http"}://$host:$port/"

    val wsBaseUrl: String
        get() = "${if (useTls) "wss" else "ws"}://$host:$port"
}

/**
 * Authenticated OkHttp + Retrofit + WebSocket client for LoopCast PC Server communication,
 * including real chunked streaming file upload with SHA-256 verification and live progress callbacks.
 */
class PcApiClient(private val context: Context) {

    val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    @Volatile
    private var currentConfig: PcEndpointConfig? = null

    @Volatile
    private var okHttpClient: OkHttpClient? = null

    @Volatile
    private var apiService: LoopCastPcApiService? = null

    fun configure(config: PcEndpointConfig) {
        require(InputValidator.isPrivateLanHost(config.host)) {
            "PC Server address must be on the local LAN or localhost."
        }
        require(InputValidator.isValidPort(config.port)) {
            "Port must be between 1024 and 65535."
        }
        currentConfig = config
        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val reqBuilder = chain.request().newBuilder()
                val token = currentConfig?.authToken.orEmpty()
                if (token.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer $token")
                }
                chain.proceed(reqBuilder.build())
            }
            .build()
        okHttpClient = client
        apiService = Retrofit.Builder()
            .baseUrl(config.httpBaseUrl)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(LoopCastPcApiService::class.java)
    }

    fun getConfig(): PcEndpointConfig? = currentConfig

    fun getApi(): LoopCastPcApiService? = apiService

    fun clear() {
        currentConfig = null
        apiService = null
        okHttpClient = null
    }

    fun openEventsWebSocket(listener: WebSocketListener): WebSocket? {
        val cfg = currentConfig ?: return null
        val client = okHttpClient ?: return null
        if (cfg.authToken.isBlank()) return null
        val req = Request.Builder()
            .url("${cfg.wsBaseUrl}/ws/events")
            .header("Authorization", "Bearer ${cfg.authToken}")
            .build()
        return client.newWebSocket(req, listener)
    }

    fun openMicAudioWebSocket(listener: WebSocketListener): WebSocket? {
        val cfg = currentConfig ?: return null
        val client = okHttpClient ?: return null
        if (cfg.authToken.isBlank()) return null
        val req = Request.Builder()
            .url("${cfg.wsBaseUrl}/ws/audio/mic")
            .header("Authorization", "Bearer ${cfg.authToken}")
            .build()
        return client.newWebSocket(req, listener)
    }

    /**
     * Streams a local Android SAF URI directly to the PC Server with real progress, speed,
     * ETA, and SHA-256 integrity verification (never deletes the phone original).
     */
    suspend fun uploadMediaFile(
        contentUri: Uri,
        fileName: String,
        destinationFolder: String,
        totalBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: (transferred: Long, speedBytesPerSec: Long, etaSec: Long) -> Unit
    ): EngineResult<UploadVerifyResponseDto> = withContext(Dispatchers.IO) {
        val cfg = currentConfig ?: return@withContext EngineResult.Failure("No PC server connected.")
        val client = okHttpClient ?: return@withContext EngineResult.Failure("HTTP client unavailable.")
        val safeName = InputValidator.sanitizeFilename(fileName)
        val safeFolder = InputValidator.sanitizeFilename(destinationFolder).ifBlank { "uploads" }

        val digest = MessageDigest.getInstance("SHA-256")
        val startMs = System.currentTimeMillis()

        val requestBody = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = if (totalBytes > 0L) totalBytes else -1L
            override fun writeTo(sink: BufferedSink) {
                val input = context.contentResolver.openInputStream(contentUri)
                    ?: throw IllegalStateException("Cannot open local media URI for upload.")
                input.use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    var sent = 0L
                    var lastReport = 0L
                    while (true) {
                        if (isCancelled()) throw InterruptedException("Upload cancelled by user.")
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        sink.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        sent += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 250L || sent == totalBytes) {
                            val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                            val speed = (sent / elapsedSec).toLong()
                            val remaining = if (totalBytes > sent && speed > 0L) (totalBytes - sent) / speed else 0L
                            onProgress(sent, speed, remaining)
                            lastReport = now
                        }
                    }
                }
            }
        }

        val request = Request.Builder()
            .url("${cfg.httpBaseUrl}api/v1/media/upload?filename=$safeName&folder=$safeFolder")
            .header("X-File-Size", totalBytes.toString())
            .post(requestBody)
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                val bodyText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext EngineResult.Failure("PC upload failed (HTTP ${response.code}): $bodyText")
                }
                val adapter = moshi.adapter(UploadVerifyResponseDto::class.java)
                val parsed = adapter.fromJson(bodyText)
                    ?: return@withContext EngineResult.Failure("Invalid upload verification response from PC.")
                val localSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (parsed.sha256.isNotBlank() && !parsed.sha256.equals(localSha256, ignoreCase = true)) {
                    return@withContext EngineResult.Failure(
                        "File integrity mismatch after transfer (SHA-256 differs). Retry transfer."
                    )
                }
                EngineResult.Success(parsed, "Verified SHA-256 (${parsed.sizeBytes} bytes)")
            }
        }.getOrElse { err ->
            EngineResult.Failure(err.message ?: "Upload interrupted.")
        }
    }
}
