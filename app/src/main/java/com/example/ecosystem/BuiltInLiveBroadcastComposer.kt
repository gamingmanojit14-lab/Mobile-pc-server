package com.example.ecosystem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.example.engine.BuiltInRtmpStreamer
import com.example.engine.EngineResult
import com.example.model.OperatingMode
import com.example.model.StreamRequest
import com.example.model.WatermarkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Real-Time Multi-Camera / Scene Live Broadcast Composer for Only Mobile & Termux modes.
 * Composites Program camera, PiP/Dual/Facecam secondary camera, and Watermark onto hardware
 * MediaCodec H.264 + AAC encoders, publishing to one persistent RTMP/RTMPS session (and optional
 * local MP4 recording) so live camera/scene switching NEVER disconnects viewers.
 */
class BuiltInLiveBroadcastComposer(
    private val context: Context,
    private val eventBus: EcosystemEventBus,
    private val cameraManager: AndroidCameraManager
) {
    private val _metrics = MutableStateFlow(LiveComposerMetrics())
    val metrics: StateFlow<LiveComposerMetrics> = _metrics.asStateFlow()

    private val _latestProgramComposite = MutableStateFlow<Bitmap?>(null)
    val latestProgramComposite: StateFlow<Bitmap?> = _latestProgramComposite.asStateFlow()

    private val audioPcmQueue = LinkedBlockingQueue<ShortArray>(96)
    private var broadcastJob: Job? = null
    private var transitionProgress = 1.0f
    private var transitionStartMs = 0L
    private var lastSceneId = ""

    @Volatile
    private var stopRequested = false

    val isBroadcasting: Boolean
        get() = broadcastJob?.isActive == true

    fun submitMixedBroadcastAudio(pcm: ShortArray) {
        if (!isBroadcasting || pcm.isEmpty()) return
        if (!audioPcmQueue.offer(pcm)) {
            audioPcmQueue.poll()
            audioPcmQueue.offer(pcm)
        }
    }

    fun triggerSceneTransition(scene: ScenePreset) {
        if (scene.sceneId != lastSceneId) {
            lastSceneId = scene.sceneId
            if (scene.transitionMode == SceneTransitionMode.CUT) {
                transitionProgress = 1.0f
            } else {
                transitionProgress = 0.0f
                transitionStartMs = System.currentTimeMillis()
            }
        }
    }

    suspend fun startLiveStudioBroadcast(
        scope: CoroutineScope,
        mode: OperatingMode,
        serverUrl: String,
        streamKey: String,
        resolution: String,
        fps: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        recordLocally: Boolean,
        sceneProvider: () -> ScenePreset,
        gamingConfigProvider: () -> GamingCaptureConfig,
        watermarkProvider: () -> WatermarkConfig
    ): EngineResult<String> = withContext(Dispatchers.IO) {
        if (mode == OperatingMode.MOBILE_PLUS_PC) {
            return@withContext EngineResult.Failure(
                "In Only PC Mode, live camera & scene broadcasting is encoded and published by the PC Server."
            )
        }
        val endpoint = BuiltInRtmpStreamer.parseRtmpEndpoint(serverUrl, streamKey)
            ?: return@withContext EngineResult.Failure("Invalid RTMP/RTMPS URL or empty Stream Key.")

        stop()
        stopRequested = false
        audioPcmQueue.clear()

        val resParts = resolution.split("x")
        val outWidth = ((resParts.getOrNull(0)?.toIntOrNull() ?: 1280) / 2) * 2
        val outHeight = ((resParts.getOrNull(1)?.toIntOrNull() ?: 720) / 2) * 2
        val targetFps = fps.coerceIn(15, 60)

        val recordingFile = if (recordLocally) {
            val recDir = File(context.filesDir, "loopcast_builtin/recordings").apply { mkdirs() }
            File(recDir, "live_studio_${System.currentTimeMillis()}.mp4")
        } else null

        _metrics.value = LiveComposerMetrics(
            isLiveBroadcasting = true,
            isRecordingLocally = recordingFile != null,
            activeMode = mode,
            activeSceneName = sceneProvider().name,
            activeEncoderName = "MediaCodec H.264 + AAC",
            recordingFilePath = recordingFile?.absolutePath
        )

        broadcastJob = scope.launch(Dispatchers.IO) {
            runLiveEncodeAndPublishLoop(
                endpoint = endpoint,
                mode = mode,
                outWidth = outWidth,
                outHeight = outHeight,
                fps = targetFps,
                videoBitrateKbps = videoBitrateKbps,
                audioBitrateKbps = audioBitrateKbps,
                recordingFile = recordingFile,
                sceneProvider = sceneProvider,
                gamingConfigProvider = gamingConfigProvider,
                watermarkProvider = watermarkProvider
            )
        }

        EngineResult.Success(
            "live_composer_${System.currentTimeMillis()}",
            "Live Studio broadcast started (${outWidth}x${outHeight} @ ${targetFps}fps)"
        )
    }

    fun stop() {
        stopRequested = true
        broadcastJob?.cancel()
        broadcastJob = null
        audioPcmQueue.clear()
        _metrics.update {
            it.copy(
                isLiveBroadcasting = false,
                isRecordingLocally = false,
                activeEncoderName = "Idle"
            )
        }
    }

    private suspend fun runLiveEncodeAndPublishLoop(
        endpoint: com.example.engine.RtmpEndpoint,
        mode: OperatingMode,
        outWidth: Int,
        outHeight: Int,
        fps: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        recordingFile: File?,
        sceneProvider: () -> ScenePreset,
        gamingConfigProvider: () -> GamingCaptureConfig,
        watermarkProvider: () -> WatermarkConfig
    ) {
        val dummyReq = StreamRequest(
            taskId = "studio_live",
            profileId = 0L,
            platformName = "Live Studio",
            serverUrl = endpoint.tcUrl,
            streamKey = endpoint.streamName,
            mediaPaths = emptyList(),
            resolution = "${outWidth}x${outHeight}",
            fps = fps,
            videoBitrateKbps = videoBitrateKbps,
            audioBitrateKbps = audioBitrateKbps,
            encoderPreference = com.example.model.EncoderPreference.AUTOMATIC,
            loopMode = com.example.model.LoopMode.INFINITE,
            loopCount = 0,
            transitionType = com.example.model.TransitionType.DIRECT_CUT,
            transitionDurationSec = 0.4f,
            audioMixer = com.example.model.AudioMixerState(),
            watermark = watermarkProvider(),
            recordSimultaneously = recordingFile != null,
            recordingFormat = "mp4",
            recordingOutputPath = recordingFile?.absolutePath
        )

        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outWidth, outHeight).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, videoBitrateKbps.coerceIn(400, 12_000) * 1000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, audioBitrateKbps.coerceIn(64, 320) * 1000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }

        var videoCodec: MediaCodec? = null
        var audioCodec: MediaCodec? = null
        var inputSurface: android.view.Surface? = null
        var muxer: MediaMuxer? = null
        var muxerVideoTrack = -1
        var muxerAudioTrack = -1
        var muxerStarted = false
        var session: BuiltInRtmpStreamer.RtmpSession? = null

        try {
            val vEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            vEnc.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surf = vEnc.createInputSurface()
            vEnc.start()
            videoCodec = vEnc
            inputSurface = surf

            val aEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aEnc.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aEnc.start()
            audioCodec = aEnc

            if (recordingFile != null) {
                muxer = runCatching {
                    MediaMuxer(recordingFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                }.getOrNull()
            }

            val rtmpHelper = BuiltInRtmpStreamer(
                context = context,
                cacheDir = File(context.cacheDir, "rtmp_composer"),
                onTelemetry = {},
                onLog = { src, lvl, msg -> eventBus.log(src, lvl, msg) }
            )

            var reconnects = 0
            val trackStub = com.example.engine.PreparedRtmpTrackInfo(
                localFile = null,
                contentUri = null,
                displayName = "LoopCast Live Studio",
                width = outWidth,
                height = outHeight,
                fps = fps,
                durationMs = 0L,
                avcConfig = byteArrayOf(),
                aacConfig = BuiltInRtmpStreamer.SILENT_AAC_ASC,
                videoTrackIndex = 0,
                audioTrackIndex = 1,
                sampleIsAvcc = false
            )

            session = rtmpHelper.connectAndPublish(endpoint, trackStub, dummyReq)
            var sentVideoHeader = false
            var sentAudioHeader = false
            val vInfo = MediaCodec.BufferInfo()
            val aInfo = MediaCodec.BufferInfo()
            val frameIntervalMs = (1000L / fps).coerceAtLeast(16L)
            val startNano = System.nanoTime()
            var audioPtsUs = 0L
            var encodedVideoCount = 0L
            var encodedAudioCount = 0L

            while (!stopRequested && kotlin.coroutines.coroutineContext[Job]?.isActive == true) {
                val loopStartMs = System.currentTimeMillis()
                val scene = sceneProvider()
                val gamingCfg = gamingConfigProvider()
                val wm = watermarkProvider()

                val progId = cameraManager.programChannelId.value
                val prevId = cameraManager.previewChannelId.value
                val progBmp = cameraManager.getLatestFrameForChannel(progId)
                val secSourceId = scene.secondarySourceId ?: gamingCfg.facecamCameraChannelId ?: prevId
                val secBmp = if (secSourceId != progId) cameraManager.getLatestFrameForChannel(secSourceId) else null

                if (transitionProgress < 1.0f && scene.transitionDurationMs > 0) {
                    val elapsed = (System.currentTimeMillis() - transitionStartMs).toFloat()
                    transitionProgress = (elapsed / scene.transitionDurationMs).coerceIn(0f, 1f)
                }

                val composed = composeSceneBitmap(
                    programBitmap = progBmp,
                    secondaryBitmap = secBmp,
                    scene = scene,
                    gamingConfig = gamingCfg,
                    watermark = wm,
                    outWidth = outWidth,
                    outHeight = outHeight,
                    transitionAlpha = transitionProgress
                )
                _latestProgramComposite.value = composed

                // Draw composed bitmap onto MediaCodec Surface
                runCatching {
                    val canvas = surf.lockHardwareCanvas()
                    try {
                        canvas.drawBitmap(composed, 0f, 0f, null)
                    } finally {
                        surf.unlockCanvasAndPost(canvas)
                    }
                }

                // Drain Video Encoder -> RTMP & Muxer
                while (true) {
                    val outIdx = vEnc.dequeueOutputBuffer(vInfo, 0)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val fmt = vEnc.outputFormat
                        val avcCfg = BuiltInRtmpStreamer.buildAvcDecoderConfigRecord(fmt)
                        if (avcCfg != null && !sentVideoHeader) {
                            runCatching { session?.sendVideoSequenceHeader(0L, avcCfg) }
                            sentVideoHeader = true
                        }
                        if (muxer != null && muxerVideoTrack < 0) {
                            muxerVideoTrack = muxer.addTrack(fmt)
                            if (muxerAudioTrack >= 0 && !muxerStarted) {
                                muxer.start(); muxerStarted = true
                            }
                        }
                    } else if (outIdx >= 0) {
                        val buf = vEnc.getOutputBuffer(outIdx)
                        if (buf != null && vInfo.size > 0 && (vInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val bytes = ByteArray(vInfo.size)
                            buf.position(vInfo.offset)
                            buf.get(bytes)
                            val tsMs = (System.nanoTime() - startNano) / 1_000_000L
                            val isKey = (vInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val avcc = BuiltInRtmpStreamer.annexBToAvcc(bytes)
                            if (avcc.isNotEmpty()) {
                                val sendRes = runCatching {
                                    if (!sentVideoHeader) {
                                        BuiltInRtmpStreamer.buildAvcDecoderConfigRecord(vEnc.outputFormat)?.let { cfg ->
                                            session?.sendVideoSequenceHeader(tsMs, cfg)
                                            sentVideoHeader = true
                                        }
                                    }
                                    session?.sendVideoFrame(tsMs, isKey, avcc)
                                    encodedVideoCount++
                                }
                                if (sendRes.isFailure && reconnects < 4) {
                                    reconnects++
                                    runCatching { session?.close() }
                                    session = runCatching { rtmpHelper.connectAndPublish(endpoint, trackStub, dummyReq) }.getOrNull()
                                    sentVideoHeader = false
                                    sentAudioHeader = false
                                }
                            }
                            if (muxer != null && muxerStarted && muxerVideoTrack >= 0) {
                                buf.position(vInfo.offset)
                                buf.limit(vInfo.offset + vInfo.size)
                                runCatching { muxer.writeSampleData(muxerVideoTrack, buf, vInfo) }
                            }
                        }
                        vEnc.releaseOutputBuffer(outIdx, false)
                    } else {
                        break
                    }
                }

                // Feed Audio Encoder with mixed broadcast PCM (or silence keepalive)
                val inIdx = aEnc.dequeueInputBuffer(0)
                if (inIdx >= 0) {
                    val pcm = audioPcmQueue.poll(0, TimeUnit.MILLISECONDS) ?: ShortArray(960)
                    val inBuf = aEnc.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val bytesLen = minOf(pcm.size * 2, inBuf.capacity())
                        val bb = ByteBuffer.allocate(bytesLen).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        bb.asShortBuffer().put(pcm, 0, bytesLen / 2)
                        inBuf.put(bb.array(), 0, bytesLen)
                        aEnc.queueInputBuffer(inIdx, 0, bytesLen, audioPtsUs, 0)
                        audioPtsUs += (bytesLen / 2) * 1_000_000L / 48_000L
                    }
                }

                // Drain Audio Encoder -> RTMP & Muxer
                while (true) {
                    val outIdx = aEnc.dequeueOutputBuffer(aInfo, 0)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val fmt = aEnc.outputFormat
                        val asc = BuiltInRtmpStreamer.buildAacAudioSpecificConfig(fmt)
                        if (!sentAudioHeader) {
                            runCatching { session?.sendAudioSequenceHeader(0L, asc) }
                            sentAudioHeader = true
                        }
                        if (muxer != null && muxerAudioTrack < 0) {
                            muxerAudioTrack = muxer.addTrack(fmt)
                            if (muxerVideoTrack >= 0 && !muxerStarted) {
                                muxer.start(); muxerStarted = true
                            }
                        }
                    } else if (outIdx >= 0) {
                        val buf = aEnc.getOutputBuffer(outIdx)
                        if (buf != null && aInfo.size > 0 && (aInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val bytes = ByteArray(aInfo.size)
                            buf.position(aInfo.offset)
                            buf.get(bytes)
                            val rawAac = BuiltInRtmpStreamer.stripAdtsHeaderIfPresent(bytes)
                            val tsMs = (System.nanoTime() - startNano) / 1_000_000L
                            runCatching {
                                if (!sentAudioHeader) {
                                    val asc = BuiltInRtmpStreamer.buildAacAudioSpecificConfig(aEnc.outputFormat)
                                    session?.sendAudioSequenceHeader(tsMs, asc)
                                    sentAudioHeader = true
                                }
                                session?.sendAudioFrame(tsMs, rawAac)
                                encodedAudioCount++
                            }
                            if (muxer != null && muxerStarted && muxerAudioTrack >= 0) {
                                buf.position(aInfo.offset)
                                buf.limit(aInfo.offset + aInfo.size)
                                runCatching { muxer.writeSampleData(muxerAudioTrack, buf, aInfo) }
                            }
                        }
                        aEnc.releaseOutputBuffer(outIdx, false)
                    } else {
                        break
                    }
                }

                _metrics.update {
                    it.copy(
                        isLiveBroadcasting = true,
                        isRecordingLocally = muxerStarted,
                        activeMode = mode,
                        activeProgramLabel = cameraManager.channels.value.firstOrNull { c -> c.channelId == progId }?.label ?: "No signal",
                        activePreviewLabel = cameraManager.channels.value.firstOrNull { c -> c.channelId == prevId }?.label ?: "None",
                        activeSceneName = scene.name,
                        encodedVideoFrames = encodedVideoCount,
                        encodedAudioFrames = encodedAudioCount,
                        reconnectAttempts = reconnects,
                        lastError = null
                    )
                }

                val elapsed = System.currentTimeMillis() - loopStartMs
                val sleepMs = (frameIntervalMs - elapsed).coerceAtLeast(4L)
                delay(sleepMs)
            }
        } catch (t: Throwable) {
            if (!stopRequested) {
                _metrics.update { it.copy(isLiveBroadcasting = false, lastError = t.message ?: "Live broadcast interrupted") }
                eventBus.log("LiveComposer", "ERROR", "Live Studio broadcast stopped: ${t.message}")
            }
        } finally {
            runCatching { session?.sendUnpublishAndClose(endpoint.streamName) }
            runCatching { session?.close() }
            runCatching { videoCodec?.stop(); videoCodec?.release() }
            runCatching { audioCodec?.stop(); audioCodec?.release() }
            runCatching { inputSurface?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            _metrics.update { it.copy(isLiveBroadcasting = false, isRecordingLocally = false, activeEncoderName = "Idle") }
        }
    }

    companion object {
        /**
         * Pure scene compositor rendering Single Full, Picture-in-Picture, Dual Side-by-Side,
         * or Gaming Screen + Facecam Overlay with configurable border and watermark.
         */
        fun composeSceneBitmap(
            programBitmap: Bitmap?,
            secondaryBitmap: Bitmap?,
            scene: ScenePreset,
            gamingConfig: GamingCaptureConfig,
            watermark: WatermarkConfig,
            outWidth: Int = 1280,
            outHeight: Int = 720,
            transitionAlpha: Float = 1.0f
        ): Bitmap {
            val out = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.rgb(10, 14, 22))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (transitionAlpha.coerceIn(0.15f, 1.0f) * 255).toInt()
            }

            when (scene.layoutType) {
                SceneLayoutType.SINGLE_FULL -> {
                    if (programBitmap != null) {
                        canvas.drawBitmap(programBitmap, null, Rect(0, 0, outWidth, outHeight), paint)
                    } else {
                        drawNoSignalBanner(canvas, outWidth, outHeight, "LoopCast Studio • Waiting for Camera Signal")
                    }
                }
                SceneLayoutType.SIDE_BY_SIDE -> {
                    val halfW = outWidth / 2
                    if (programBitmap != null) {
                        canvas.drawBitmap(programBitmap, null, Rect(0, 0, halfW - 3, outHeight), paint)
                    } else {
                        drawNoSignalBanner(canvas, halfW, outHeight, "CAM A")
                    }
                    if (secondaryBitmap != null) {
                        canvas.drawBitmap(secondaryBitmap, null, Rect(halfW + 3, 0, outWidth, outHeight), paint)
                    }
                }
                SceneLayoutType.PIP,
                SceneLayoutType.GAME_WITH_FACECAM -> {
                    if (programBitmap != null) {
                        canvas.drawBitmap(programBitmap, null, Rect(0, 0, outWidth, outHeight), paint)
                    } else {
                        drawNoSignalBanner(canvas, outWidth, outHeight, "LoopCast Studio • Select Game or Camera Source")
                    }
                    val overlayBmp = secondaryBitmap
                    val showOverlay = overlayBmp != null && (
                        scene.layoutType == SceneLayoutType.PIP || gamingConfig.facecamEnabled
                    )
                    if (showOverlay && overlayBmp != null) {
                        val scalePct = gamingConfig.facecamSizePercent.coerceIn(14, 42) / 100f
                        val boxW = (outWidth * scalePct).toInt()
                        val boxH = (boxW * 9f / 16f).toInt()
                        val margin = (outWidth * 0.025f).toInt().coerceAtLeast(16)
                        val rect = when (gamingConfig.facecamPosition) {
                            FacecamPosition.TOP_LEFT -> Rect(margin, margin, margin + boxW, margin + boxH)
                            FacecamPosition.TOP_RIGHT -> Rect(outWidth - margin - boxW, margin, outWidth - margin, margin + boxH)
                            FacecamPosition.BOTTOM_LEFT -> Rect(margin, outHeight - margin - boxH, margin + boxW, outHeight - margin)
                            FacecamPosition.BOTTOM_RIGHT -> Rect(outWidth - margin - boxW, outHeight - margin - boxH, outWidth - margin, outHeight - margin)
                        }
                        canvas.drawBitmap(overlayBmp, null, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.STROKE
                            strokeWidth = gamingConfig.facecamBorderWidthDp.coerceIn(1, 10).toFloat()
                            color = runCatching { Color.parseColor(gamingConfig.facecamBorderColorHex) }.getOrDefault(Color.CYAN)
                        }
                        canvas.drawRect(RectF(rect), borderPaint)
                    }
                }
            }

            if (watermark.enabled && watermark.text.isNotBlank()) {
                val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    alpha = (watermark.opacity.coerceIn(0.2f, 1.0f) * 255).toInt()
                    textSize = (outHeight * 0.036f).coerceIn(18f, 44f)
                    isFakeBoldText = true
                }
                canvas.drawText(watermark.text, 28f, 48f, wmPaint)
            }
            return out
        }

        private fun drawNoSignalBanner(canvas: Canvas, w: Int, h: Int, title: String) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                textSize = (h * 0.042f).coerceIn(18f, 36f)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(title, w / 2f, h / 2f, p)
        }
    }
}
