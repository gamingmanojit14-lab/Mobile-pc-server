package com.example.ecosystem

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.example.model.OperatingMode
import com.example.service.StudioForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Real Android MediaProjection Gaming & Screen Capture Engine with Android 10+ AudioPlaybackCapture
 * for internal Game/System Audio and optional Facecam PiP overlay configuration.
 * Adheres strictly to Android 14+ Foreground Service + MediaProjection.Callback ordering rules.
 */
class GamingCaptureManager(
    private val context: Context,
    private val inputRegistry: UnifiedInputRegistry,
    private val eventBus: EcosystemEventBus,
    private val onScreenFrame: (channelId: String, bitmap: Bitmap) -> Unit,
    private val onGameAudioPcm: (ShortArray) -> Unit,
    private val onChannelRegistered: (CameraChannelState) -> Unit,
    private val onChannelRemoved: (String) -> Unit
) {
    private val _config = MutableStateFlow(
        GamingCaptureConfig(
            systemAudioSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            systemAudioBlockedReason = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                "Android 10+ (API 29) required for internal Game/System Audio capture."
            } else null
        )
    )
    val config: StateFlow<GamingCaptureConfig> = _config.asStateFlow()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionThread: HandlerThread? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var gameAudioRecord: AudioRecord? = null
    private var gameAudioJob: Job? = null

    @Volatile
    var isCapturing: Boolean = false
        private set

    fun createScreenCaptureIntent(): Intent? {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return null
        return mpm.createScreenCaptureIntent()
    }

    fun updateConfig(transform: (GamingCaptureConfig) -> GamingCaptureConfig) {
        _config.update(transform)
    }

    fun startCapture(
        scope: CoroutineScope,
        resultCode: Int,
        data: Intent?,
        ownerMode: OperatingMode,
        includeMicServiceType: Boolean
    ): Boolean {
        if (ownerMode == OperatingMode.MOBILE_PLUS_PC) {
            _config.update {
                it.copy(
                    active = false,
                    statusText = "In Only PC Mode, game/screen capture runs on the PC Server."
                )
            }
            return false
        }
        if (data == null) {
            _config.update { it.copy(consentGranted = false, active = false, statusText = "Screen capture permission cancelled.") }
            return false
        }
        stopCapture(ownerMode)

        // Android 14+: ForegroundService with MEDIA_PROJECTION MUST be started AFTER user consent and BEFORE getMediaProjection.
        StudioForegroundService.start(
            context = context,
            title = "LoopCast Gaming Capture",
            body = "Capturing game screen & system audio for live studio",
            includeMic = includeMicServiceType,
            includeMediaProjection = true
        )

        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val projection = runCatching { mpm?.getMediaProjection(resultCode, data) }.getOrNull()
        if (projection == null) {
            _config.update {
                it.copy(
                    consentGranted = false,
                    active = false,
                    statusText = "Failed to acquire MediaProjection session."
                )
            }
            return false
        }

        val currentCfg = _config.value
        val parts = currentCfg.captureResolution.split("x")
        val width = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(480, 1920) ?: 1280
        val height = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(360, 1080) ?: 720
        val dpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)

        val thread = HandlerThread("LoopCastGameCapture").apply { start() }
        val handler = Handler(thread.looper)

        // Android 14+ MUST register MediaProjection.Callback BEFORE createVirtualDisplay()
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                Handler(Looper.getMainLooper()).post {
                    stopCapture(ownerMode)
                }
            }

            override fun onCapturedContentResize(newWidth: Int, newHeight: Int) {
                if (newWidth > 0 && newHeight > 0) {
                    _config.update { it.copy(captureResolution = "${newWidth}x${newHeight}") }
                }
            }
        }
        projection.registerCallback(cb, handler)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ ir ->
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val plane = img.planes.firstOrNull()
                if (plane != null) {
                    val rowStride = plane.rowStride
                    val pixelStride = plane.pixelStride
                    val rowPadding = rowStride - pixelStride * img.width
                    val bmpWidth = img.width + rowPadding / pixelStride
                    val fullBmp = Bitmap.createBitmap(bmpWidth, img.height, Bitmap.Config.ARGB_8888)
                    fullBmp.copyPixelsFromBuffer(plane.buffer)
                    val cropped = if (bmpWidth != img.width) {
                        Bitmap.createBitmap(fullBmp, 0, 0, img.width, img.height).also { fullBmp.recycle() }
                    } else {
                        fullBmp
                    }
                    onScreenFrame(CHANNEL_ID, cropped)
                }
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, handler)

        val display = runCatching {
            projection.createVirtualDisplay(
                "LoopCastGameDisplay",
                width,
                height,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
        }.getOrNull()

        if (display == null) {
            runCatching { projection.unregisterCallback(cb) }
            runCatching { projection.stop() }
            runCatching { reader.close() }
            runCatching { thread.quitSafely() }
            _config.update { it.copy(active = false, statusText = "Could not create VirtualDisplay.") }
            return false
        }

        mediaProjection = projection
        projectionCallback = cb
        imageReader = reader
        virtualDisplay = display
        projectionThread = thread
        isCapturing = true

        // Register screen capture as a camera/video channel
        onChannelRegistered(
            CameraChannelState(
                channelId = CHANNEL_ID,
                sourceId = CHANNEL_ID,
                label = "Game / Screen Capture",
                sourceType = InputSourceType.GAME_SCREEN_CAPTURE,
                status = InputConnectionStatus.CONNECTED,
                lensFacing = "Screen",
                resolution = "${width}x${height}",
                fps = currentCfg.captureFps,
                isReceivingFrames = true
            )
        )
        inputRegistry.registerOrUpdate(
            InputSource(
                sourceId = CHANNEL_ID,
                name = "Game / Screen Capture",
                type = InputSourceType.GAME_SCREEN_CAPTURE,
                ownerMode = ownerMode,
                connectionStatus = InputConnectionStatus.CONNECTED,
                videoCapability = VideoCapability(
                    supportedResolutions = listOf("1920x1080", "1280x720", "854x480"),
                    maxFps = 60,
                    supportsPreview = true,
                    supportsLiveComposition = true
                ),
                resolution = "${width}x${height}",
                fps = currentCfg.captureFps,
                processingStatus = "MediaProjection Active"
            )
        )

        var sysAudioErr: String? = null
        if (currentCfg.systemAudioEnabled) {
            sysAudioErr = startGameSystemAudioCapture(scope, projection, ownerMode)
        }

        _config.update {
            it.copy(
                enabled = true,
                active = true,
                consentGranted = true,
                statusText = "Capturing Game Screen (${width}x${height})",
                systemAudioBlockedReason = sysAudioErr
            )
        }
        eventBus.emit(EcosystemEvent.GamingCaptureChanged(active = true, reason = "Started ${width}x${height}"))
        eventBus.log("GamingCapture", "INFO", "Started MediaProjection (${width}x${height}) • Game Audio=${sysAudioErr ?: "Active"}")
        return true
    }

    @SuppressLint("MissingPermission")
    private fun startGameSystemAudioCapture(
        scope: CoroutineScope,
        projection: MediaProjection,
        ownerMode: OperatingMode
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return "Android 10+ required for internal game audio capture."
        }
        return runCatching {
            val playbackCfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val sampleRate = 48_000
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val rec = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(playbackCfg)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(minBuf * 2)
                .build()

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { rec.release() }
                return@runCatching "AudioPlaybackCapture blocked or unsupported on this OS build."
            }

            gameAudioRecord = rec
            rec.startRecording()

            inputRegistry.registerOrUpdate(
                InputSource(
                    sourceId = AUDIO_SOURCE_ID,
                    name = "Game / System Audio",
                    type = InputSourceType.GAME_SYSTEM_AUDIO,
                    ownerMode = ownerMode,
                    connectionStatus = InputConnectionStatus.CONNECTED,
                    audioCapability = AudioCapability(listOf(48000), 1, "PCM 16-bit", supportsNoiseSuppression = false),
                    audioFormat = "48kHz Game Audio (Unprocessed)",
                    audioChannels = 1,
                    processingStatus = "Capturing Game Audio"
                )
            )

            gameAudioJob = scope.launch(Dispatchers.IO) {
                val buf = ShortArray(960)
                while (isActive && isCapturing) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        val copy = if (read == buf.size) buf.copyOf() else buf.copyOf(read)
                        onGameAudioPcm(copy)
                    }
                }
            }
            null
        }.getOrElse { err ->
            "Game audio unavailable (${err.message ?: "App restricted playback capture"})"
        }
    }

    fun stopCapture(ownerMode: OperatingMode = OperatingMode.BUILT_IN_ANDROID) {
        val wasCapturing = isCapturing
        isCapturing = false
        gameAudioJob?.cancel()
        gameAudioJob = null
        runCatching { gameAudioRecord?.stop() }
        runCatching { gameAudioRecord?.release() }
        gameAudioRecord = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        projectionCallback?.let { cb -> runCatching { mediaProjection?.unregisterCallback(cb) } }
        projectionCallback = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { projectionThread?.quitSafely() }
        projectionThread = null

        inputRegistry.unregister(CHANNEL_ID)
        inputRegistry.unregister(AUDIO_SOURCE_ID)
        onChannelRemoved(CHANNEL_ID)

        _config.update {
            it.copy(
                active = false,
                enabled = false,
                statusText = if (wasCapturing) "Stopped" else it.statusText
            )
        }
        if (wasCapturing) {
            eventBus.emit(EcosystemEvent.GamingCaptureChanged(active = false, reason = "Stopped"))
            eventBus.log("GamingCapture", "INFO", "Stopped MediaProjection screen & game capture.")
        }
    }

    companion object {
        const val CHANNEL_ID = "cam_game_screen_capture"
        const val AUDIO_SOURCE_ID = "audio_game_system"
    }
}
