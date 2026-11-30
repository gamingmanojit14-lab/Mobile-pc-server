package com.example.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.model.AudioRoutingMode
import com.example.model.LoopMode
import com.example.model.StreamRequest
import com.example.model.StreamTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal data class RtmpEndpoint(
    val useTls: Boolean,
    val host: String,
    val port: Int,
    val app: String,
    val tcUrl: String,
    val streamName: String
)

internal data class PreparedRtmpTrackInfo(
    val localFile: File?,
    val contentUri: Uri?,
    val displayName: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationMs: Long,
    val avcConfig: ByteArray,
    val aacConfig: ByteArray?,
    val videoTrackIndex: Int,
    val audioTrackIndex: Int,
    val sampleIsAvcc: Boolean
)

/**
 * Pure Kotlin RTMP / RTMPS (FLV over TCP/TLS) continuous loop streamer for Mode 2
 * (Android Built-in Engine). Zero external binaries or Termux dependencies.
 */
class BuiltInRtmpStreamer(
    private val context: Context,
    private val cacheDir: File,
    private val onTelemetry: (StreamTelemetry) -> Unit,
    private val onLog: (source: String, level: String, message: String) -> Unit
) {
    private var streamJob: Job? = null
    @Volatile
    private var activeSocket: Socket? = null
    @Volatile
    private var stopRequested: Boolean = false

    val isStreaming: Boolean
        get() = streamJob?.isActive == true

    suspend fun start(
        scope: CoroutineScope,
        request: StreamRequest
    ): EngineResult<String> = withContext(Dispatchers.IO) {
        stop()
        stopRequested = false

        val endpoint = parseRtmpEndpoint(request.serverUrl, request.streamKey)
            ?: return@withContext EngineResult.Failure(
                reason = "Invalid RTMP/RTMPS endpoint URL or empty stream key.",
                troubleshooting = "Verify server URL (rtmp:// or rtmps://) and stream key in Streaming Profiles."
            )

        if (request.mediaPaths.isEmpty()) {
            return@withContext EngineResult.Failure("Select at least one video before starting a live stream.")
        }

        onTelemetry(
            StreamTelemetry(
                isLive = false,
                activeTaskId = request.taskId,
                connectionStatus = "Preparing media tracks...",
                currentMediaName = request.mediaPaths.first().substringAfterLast('/'),
                outputResolution = request.resolution,
                activeEncoder = "Android Built-in RTMP"
            )
        )

        val preparedInputs = mutableListOf<PreparedRtmpTrackInfo>()
        for ((idx, pathOrUri) in request.mediaPaths.withIndex()) {
            val prep = prepareMediaSource(pathOrUri, idx)
            if (prep.isFailure) {
                val err = prep.exceptionOrNull()?.message ?: "Unable to prepare media input #$idx"
                onLog("BuiltInStream", "ERROR", err)
                return@withContext EngineResult.Failure(
                    reason = err,
                    troubleshooting = "Ensure the selected video is valid and accessible on device."
                )
            }
            preparedInputs += prep.getOrThrow()
        }

        val session = try {
            connectAndPublish(endpoint, preparedInputs.first(), request)
        } catch (t: Throwable) {
            val msg = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            onLog("BuiltInStream", "ERROR", "RTMP connect/publish failed: $msg")
            onTelemetry(
                StreamTelemetry(
                    isLive = false,
                    connectionStatus = "Stream Failed",
                    lastError = msg
                )
            )
            return@withContext EngineResult.Failure(
                reason = msg,
                troubleshooting = "Verify RTMP/RTMPS URL, stream key, and internet connectivity."
            )
        }

        activeSocket = session.socket
        val firstInput = preparedInputs.first()
        val initialRes = "${firstInput.width}x${firstInput.height}"
        val encoderLabel = "Android MediaExtractor + RTMP/FLV"
        onTelemetry(
            StreamTelemetry(
                isLive = true,
                isRecording = false,
                activeTaskId = request.taskId,
                connectionStatus = if (endpoint.useTls) "Live (Built-in RTMPS)" else "Live (Built-in RTMP)",
                currentMediaName = firstInput.displayName,
                currentLoopIteration = 1,
                totalLoops = if (request.loopMode == LoopMode.LIMITED_COUNT) request.loopCount else 0,
                outputResolution = initialRes,
                outputFps = firstInput.fps.toFloat(),
                encodingSpeed = "1.0x",
                activeEncoder = encoderLabel
            )
        )
        onLog(
            "BuiltInStream",
            "INFO",
            "Live ${if (endpoint.useTls) "RTMPS" else "RTMP"} stream published to ${endpoint.host}:${endpoint.port}/${endpoint.app} ($initialRes)"
        )

        streamJob = scope.launch(Dispatchers.IO) {
            runStreamingLoop(session, endpoint, preparedInputs, request, encoderLabel)
        }

        EngineResult.Success(
            request.taskId,
            "Live stream started via Android Built-in ${if (endpoint.useTls) "RTMPS" else "RTMP"} Engine."
        )
    }

    suspend fun stop(): EngineResult<Unit> = withContext(Dispatchers.IO) {
        stopRequested = true
        val job = streamJob
        streamJob = null
        val sock = activeSocket
        activeSocket = null
        runCatching { sock?.close() }
        runCatching { job?.cancel() }
        onTelemetry(
            StreamTelemetry(
                isLive = false,
                isRecording = false,
                connectionStatus = "Stopped",
                activeTaskId = null
            )
        )
        EngineResult.Success(Unit, "Built-in live stream stopped.")
    }

    private suspend fun prepareMediaSource(pathOrUri: String, index: Int): Result<PreparedRtmpTrackInfo> {
        val rawUri = if (pathOrUri.startsWith("content://") || pathOrUri.startsWith("file://")) {
            Uri.parse(pathOrUri)
        } else {
            Uri.fromFile(File(pathOrUri))
        }
        val displayName = rawUri.lastPathSegment?.substringAfterLast('/') ?: "video_${index + 1}.mp4"
        val extracted = inspectMediaTracks(rawUri, displayName)
        if (extracted.isSuccess) return extracted

        val firstFailure = extracted.exceptionOrNull()
        val needsTranscode = firstFailure?.message?.contains("UNSUPPORTED_CODEC") == true
        if (!needsTranscode) return extracted

        // Normalize HEVC / VP9 / Opus / incompatible containers once into H.264 + AAC MP4
        cacheDir.mkdirs()
        val cacheName = "rtmp_norm_${pathOrUri.hashCode().toUInt().toString(16)}.mp4"
        val normalizedFile = File(cacheDir, cacheName)
        if (!normalizedFile.exists() || normalizedFile.length() <= 0L) {
            onLog("BuiltInStream", "INFO", "Normalizing '$displayName' to H.264/AAC for RTMP broadcast...")
            val xform = BuiltInMediaProcessor.runMedia3Transform(
                context = context,
                inputUri = rawUri,
                outputFile = normalizedFile,
                targetResolution = "source",
                codec = "h264",
                extractAudioOnly = false,
                onProgress = {}
            )
            if (xform.isFailure) {
                return Result.failure(
                    xform.exceptionOrNull() ?: IllegalStateException("Media3 normalization failed for $displayName")
                )
            }
        }
        return inspectMediaTracks(Uri.fromFile(normalizedFile), displayName)
    }

    private fun inspectMediaTracks(uri: Uri, displayName: String): Result<PreparedRtmpTrackInfo> {
        val extractor = MediaExtractor()
        return runCatching {
            if (uri.scheme == "file" || uri.scheme == null) {
                val p = uri.path ?: error("Invalid media file path.")
                val f = File(p)
                require(f.exists() && f.canRead() && f.length() > 0L) {
                    "Media file not found or empty: ${f.name}"
                }
                extractor.setDataSource(f.absolutePath)
            } else {
                extractor.setDataSource(context, uri, null)
            }

            var videoIdx = -1
            var videoFormat: MediaFormat? = null
            var audioIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (videoIdx < 0 && mime.startsWith("video/")) {
                    videoIdx = i
                    videoFormat = fmt
                } else if (audioIdx < 0 && mime.startsWith("audio/")) {
                    audioIdx = i
                    audioFormat = fmt
                }
            }
            require(videoIdx >= 0 && videoFormat != null) { "Input '$displayName' contains no video track." }
            val vMime = videoFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            if (!vMime.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)) {
                error("UNSUPPORTED_CODEC: Video codec $vMime requires H.264 normalization.")
            }
            if (audioIdx >= 0 && audioFormat != null) {
                val aMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!aMime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)) {
                    error("UNSUPPORTED_CODEC: Audio codec $aMime requires AAC normalization.")
                }
            }

            val avcConfig = buildAvcDecoderConfigRecord(videoFormat)
                ?: error("Missing H.264 SPS/PPS headers in '$displayName'.")
            val aacConfig = audioFormat?.let { buildAacAudioSpecificConfig(it) }
            val csd0Bytes = runCatching {
                val bb = videoFormat.getByteBuffer("csd-0") ?: return@runCatching null
                val dup = bb.duplicate()
                ByteArray(dup.remaining()).also { dup.get(it) }
            }.getOrNull()
            val sampleIsAvcc = csd0Bytes != null && !isAnnexB(csd0Bytes) && csd0Bytes.firstOrNull() == 0x01.toByte()

            val width = runCatching { videoFormat.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(1280)
            val height = runCatching { videoFormat.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(720)
            val fps = runCatching { videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30).coerceIn(15, 60)
            val durationUs = runCatching { videoFormat.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)

            PreparedRtmpTrackInfo(
                localFile = if (uri.scheme == "file" || uri.scheme == null) uri.path?.let(::File) else null,
                contentUri = if (uri.scheme == "content") uri else null,
                displayName = displayName,
                width = width,
                height = height,
                fps = fps,
                durationMs = (durationUs / 1000L).coerceAtLeast(0L),
                avcConfig = avcConfig,
                aacConfig = aacConfig,
                videoTrackIndex = videoIdx,
                audioTrackIndex = audioIdx,
                sampleIsAvcc = sampleIsAvcc
            )
        }.also {
            runCatching { extractor.release() }
        }
    }

    private suspend fun runStreamingLoop(
        session: RtmpSession,
        endpoint: RtmpEndpoint,
        inputs: List<PreparedRtmpTrackInfo>,
        request: StreamRequest,
        encoderLabel: String
    ) {
        val streamStartNano = System.nanoTime()
        var timestampOffsetMs = 0L
        var loopIteration = 0
        var lastSeqAvcHash = 0
        var lastSeqAacHash = 0
        var lastTelemetryUpdateNano = 0L
        var bytesSinceTelemetry = 0L
        var framesSinceTelemetry = 0

        val maxLoops = when (request.loopMode) {
            LoopMode.SEQUENTIAL -> 1
            LoopMode.LIMITED_COUNT -> request.loopCount.coerceAtLeast(1)
            else -> Int.MAX_VALUE
        }
        val includeVideoAudio = request.audioMixer.videoAudioEnabled &&
            !request.audioMixer.videoMuted &&
            request.audioMixer.routingMode != AudioRoutingMode.MUTED &&
            request.audioMixer.routingMode != AudioRoutingMode.MIC_ONLY

        try {
            val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
            while (!stopRequested && currentCoroutineContext().isActive && loopIteration < maxLoops) {
                loopIteration++
                for (input in inputs) {
                    if (stopRequested || !currentCoroutineContext().isActive) break

                    // Emit AVC sequence header whenever resolution/SPS/PPS changes
                    val avcHash = input.avcConfig.contentHashCode()
                    if (avcHash != lastSeqAvcHash) {
                        session.sendVideoSequenceHeader(timestampOffsetMs, input.avcConfig)
                        lastSeqAvcHash = avcHash
                    }

                    val aacCfg = if (includeVideoAudio) input.aacConfig else SILENT_AAC_ASC
                    val aacHash = aacCfg?.contentHashCode() ?: 0
                    if (aacCfg != null && aacHash != lastSeqAacHash) {
                        session.sendAudioSequenceHeader(timestampOffsetMs, aacCfg)
                        lastSeqAacHash = aacHash
                    }

                    val extractor = MediaExtractor()
                    try {
                        if (input.localFile != null) {
                            extractor.setDataSource(input.localFile.absolutePath)
                        } else if (input.contentUri != null) {
                            extractor.setDataSource(context, input.contentUri, null)
                        } else {
                            error("Media source unavailable for ${input.displayName}")
                        }
                        extractor.selectTrack(input.videoTrackIndex)
                        if (includeVideoAudio && input.audioTrackIndex >= 0) {
                            extractor.selectTrack(input.audioTrackIndex)
                        }

                        var maxSampleTimeMsInClip = 0L
                        var nextSilentAudioMs = 0L

                        while (!stopRequested && currentCoroutineContext().isActive) {
                            val trackIdx = extractor.sampleTrackIndex
                            if (trackIdx < 0) break

                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) break

                            val sampleTimeMs = (extractor.sampleTime / 1000L).coerceAtLeast(0L)
                            if (sampleTimeMs > maxSampleTimeMsInClip) maxSampleTimeMsInClip = sampleTimeMs
                            val dtsMs = timestampOffsetMs + sampleTimeMs

                            // Real-time pacing aligned to stream start clock
                            val elapsedMs = (System.nanoTime() - streamStartNano) / 1_000_000L
                            val aheadMs = dtsMs - elapsedMs
                            if (aheadMs > 5L) {
                                val sleepMs = aheadMs.coerceAtMost(1500L)
                                delay(sleepMs)
                                if (stopRequested) break
                            }

                            val sampleBytes = ByteArray(size)
                            buffer.position(0)
                            buffer.get(sampleBytes, 0, size)

                            if (trackIdx == input.videoTrackIndex) {
                                val isKey = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                val avccPayload = if (input.sampleIsAvcc && !isAnnexB(sampleBytes)) {
                                    sampleBytes
                                } else {
                                    annexBToAvcc(sampleBytes)
                                }
                                if (avccPayload.isNotEmpty()) {
                                    session.sendVideoFrame(dtsMs, isKey, avccPayload)
                                    bytesSinceTelemetry += avccPayload.size
                                    framesSinceTelemetry++
                                }

                                // If source has no audio track (or audio muted), keep sending silent AAC keepalive frames
                                if ((!includeVideoAudio || input.audioTrackIndex < 0) && sampleTimeMs >= nextSilentAudioMs) {
                                    session.sendAudioFrame(dtsMs, SILENT_AAC_FRAME)
                                    nextSilentAudioMs = sampleTimeMs + 21L
                                }
                            } else if (trackIdx == input.audioTrackIndex && includeVideoAudio) {
                                val rawAac = stripAdtsHeaderIfPresent(sampleBytes)
                                if (rawAac.isNotEmpty()) {
                                    session.sendAudioFrame(dtsMs, rawAac)
                                    bytesSinceTelemetry += rawAac.size
                                }
                            }

                            // Drain any non-blocking server ack/ping control packets periodically
                            session.drainControlPacketsIfReadable()

                            val nowNano = System.nanoTime()
                            if (nowNano - lastTelemetryUpdateNano >= 500_000_000L) {
                                val intervalSec = if (lastTelemetryUpdateNano == 0L) 0.5 else (nowNano - lastTelemetryUpdateNano) / 1e9
                                val kbps = ((bytesSinceTelemetry * 8.0) / 1000.0 / intervalSec.coerceAtLeast(0.1)).toFloat()
                                val fpsMeasured = (framesSinceTelemetry / intervalSec.coerceAtLeast(0.1)).toFloat()
                                lastTelemetryUpdateNano = nowNano
                                bytesSinceTelemetry = 0L
                                framesSinceTelemetry = 0

                                onTelemetry(
                                    StreamTelemetry(
                                        isLive = true,
                                        isRecording = false,
                                        activeTaskId = request.taskId,
                                        connectionStatus = if (endpoint.useTls) "Live (Built-in RTMPS)" else "Live (Built-in RTMP)",
                                        currentMediaName = input.displayName,
                                        currentLoopIteration = loopIteration,
                                        totalLoops = if (request.loopMode == LoopMode.LIMITED_COUNT) request.loopCount else 0,
                                        durationSeconds = ((nowNano - streamStartNano) / 1_000_000_000L),
                                        outputResolution = "${input.width}x${input.height}",
                                        outputFps = fpsMeasured,
                                        currentBitrateKbps = kbps,
                                        encodingSpeed = "1.0x",
                                        activeEncoder = encoderLabel
                                    )
                                )
                            }
                            extractor.advance()
                        }

                        val frameStepMs = (1000L / input.fps.coerceAtLeast(15)).coerceAtLeast(16L)
                        timestampOffsetMs += maxOf(maxSampleTimeMsInClip + frameStepMs, input.durationMs)
                    } finally {
                        runCatching { extractor.release() }
                    }
                }
            }

            if (!stopRequested) {
                runCatching { session.sendUnpublishAndClose(endpoint.streamName) }
                onTelemetry(
                    StreamTelemetry(
                        isLive = false,
                        isRecording = false,
                        connectionStatus = "Completed",
                        activeTaskId = null
                    )
                )
                onLog("BuiltInStream", "INFO", "Stream finished cleanly after $loopIteration loop(s).")
            }
        } catch (t: Throwable) {
            if (!stopRequested) {
                val msg = t.message ?: t::class.java.simpleName
                onLog("BuiltInStream", "ERROR", "Stream interrupted: $msg")
                onTelemetry(
                    StreamTelemetry(
                        isLive = false,
                        isRecording = false,
                        connectionStatus = "Disconnected",
                        activeTaskId = null,
                        lastError = msg
                    )
                )
            }
        } finally {
            runCatching { session.close() }
            if (activeSocket == session.socket) activeSocket = null
        }
    }

    internal fun connectAndPublish(
        endpoint: RtmpEndpoint,
        firstInput: PreparedRtmpTrackInfo,
        request: StreamRequest
    ): RtmpSession {
        val rawSocket = Socket()
        rawSocket.tcpNoDelay = true
        rawSocket.soTimeout = 12_000
        rawSocket.connect(InetSocketAddress(endpoint.host, endpoint.port), 6000)

        val socket: Socket = if (endpoint.useTls) {
            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val sslSock = sslFactory.createSocket(rawSocket, endpoint.host, endpoint.port, true) as SSLSocket
            sslSock.soTimeout = 12_000
            sslSock.startHandshake()
            sslSock
        } else {
            rawSocket
        }

        val session = RtmpSession(socket)
        try {
            session.performHandshake()
            session.sendSetChunkSize(4096)

            // 1. connect
            val connectProps = linkedMapOf<String, Any?>(
                "app" to endpoint.app,
                "type" to "nonprivate",
                "flashVer" to "FMLE/3.0 (compatible; LoopCast)",
                "tcUrl" to endpoint.tcUrl,
                "fpad" to false,
                "capabilities" to 15.0,
                "audioCodecs" to 0x0FFF.toDouble(),
                "videoCodecs" to 0x00FF.toDouble(),
                "videoFunction" to 1.0
            )
            session.sendAmf0Command(
                csid = 3,
                msid = 0,
                command = "connect",
                transactionId = 1.0,
                commandObject = connectProps
            )
            session.awaitTransactionResult(1.0)
            session.sendWindowAckSize(2_500_000)

            // 2. releaseStream & FCPublish (best-effort; some servers don't reply to these)
            session.sendAmf0Command(3, 0, "releaseStream", 2.0, null, endpoint.streamName)
            session.sendAmf0Command(3, 0, "FCPublish", 3.0, null, endpoint.streamName)

            // 3. createStream
            session.sendAmf0Command(3, 0, "createStream", 4.0, null)
            val createResult = session.awaitTransactionResult(4.0)
            val streamId = (createResult.lastOrNull() as? Number)?.toInt()?.coerceAtLeast(1) ?: 1
            session.mediaStreamId = streamId

            // 4. publish
            session.sendAmf0Command(
                csid = 8,
                msid = streamId,
                command = "publish",
                transactionId = 0.0,
                commandObject = null,
                endpoint.streamName,
                "live"
            )
            session.awaitPublishStart()

            // 5. @setDataFrame onMetaData
            val meta = linkedMapOf<String, Any?>(
                "width" to firstInput.width.toDouble(),
                "height" to firstInput.height.toDouble(),
                "videodatarate" to request.videoBitrateKbps.toDouble(),
                "framerate" to firstInput.fps.toDouble(),
                "videocodecid" to 7.0,
                "audiodatarate" to request.audioBitrateKbps.toDouble(),
                "audiosamplerate" to 48000.0,
                "audiosamplesize" to 16.0,
                "stereo" to true,
                "audiocodecid" to 10.0,
                "encoder" to "LoopCast Built-in RTMP 1.0"
            )
            session.sendAmf0Data(
                csid = 4,
                msid = streamId,
                "@setDataFrame",
                "onMetaData",
                Amf0EcmaArray(meta)
            )
            return session
        } catch (t: Throwable) {
            runCatching { session.close() }
            throw t
        }
    }

    internal class RtmpSession(val socket: Socket) {
        private val rawIn = BufferedInputStream(socket.getInputStream(), 16 * 1024)
        private val input = DataInputStream(rawIn)
        private val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)

        private var outChunkSize = 128
        private var inChunkSize = 128
        var mediaStreamId: Int = 1

        private data class InboundStreamState(
            var timestamp: Long = 0L,
            var length: Int = 0,
            var typeId: Int = 0,
            var streamId: Int = 0,
            val buffer: ByteArrayOutputStream = ByteArrayOutputStream()
        )

        private val inboundStreams = HashMap<Int, InboundStreamState>()

        fun performHandshake() {
            val c1 = ByteArray(1536)
            SecureRandom().nextBytes(c1)
            // timestamp=0, zero=0
            for (i in 0 until 8) c1[i] = 0
            output.write(0x03)
            output.write(c1)
            output.flush()

            val s0 = input.readByte().toInt() and 0xFF
            if (s0 != 0x03) throw IOException("Unsupported RTMP server version: $s0")
            val s1 = ByteArray(1536)
            input.readFully(s1)
            val s2 = ByteArray(1536)
            input.readFully(s2)

            output.write(s1)
            output.flush()
        }

        fun sendSetChunkSize(chunkSize: Int) {
            val payload = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(chunkSize).array()
            writeChunkMessage(csid = 2, timestampMs = 0L, typeId = 1, msid = 0, payload = payload)
            outChunkSize = chunkSize
        }

        fun sendWindowAckSize(windowSize: Int) {
            val payload = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(windowSize).array()
            writeChunkMessage(csid = 2, timestampMs = 0L, typeId = 5, msid = 0, payload = payload)
        }

        fun sendAmf0Command(
            csid: Int,
            msid: Int,
            command: String,
            transactionId: Double,
            commandObject: Any?,
            vararg args: Any?
        ) {
            val out = ByteArrayOutputStream()
            encodeAmf0(out, command)
            encodeAmf0(out, transactionId)
            encodeAmf0(out, commandObject)
            for (arg in args) encodeAmf0(out, arg)
            writeChunkMessage(csid = csid, timestampMs = 0L, typeId = 20, msid = msid, payload = out.toByteArray())
        }

        fun sendAmf0Data(csid: Int, msid: Int, vararg items: Any?) {
            val out = ByteArrayOutputStream()
            for (item in items) encodeAmf0(out, item)
            writeChunkMessage(csid = csid, timestampMs = 0L, typeId = 18, msid = msid, payload = out.toByteArray())
        }

        fun sendVideoSequenceHeader(timestampMs: Long, avcConfig: ByteArray) {
            val payload = ByteArray(5 + avcConfig.size)
            payload[0] = 0x17.toByte() // keyframe + AVC
            payload[1] = 0x00.toByte() // AVC sequence header
            payload[2] = 0x00
            payload[3] = 0x00
            payload[4] = 0x00
            System.arraycopy(avcConfig, 0, payload, 5, avcConfig.size)
            writeChunkMessage(csid = 6, timestampMs = timestampMs, typeId = 9, msid = mediaStreamId, payload = payload)
        }

        fun sendVideoFrame(timestampMs: Long, isKeyframe: Boolean, avccNalUnits: ByteArray) {
            val payload = ByteArray(5 + avccNalUnits.size)
            payload[0] = if (isKeyframe) 0x17.toByte() else 0x27.toByte()
            payload[1] = 0x01.toByte() // AVC NALU
            payload[2] = 0x00
            payload[3] = 0x00
            payload[4] = 0x00
            System.arraycopy(avccNalUnits, 0, payload, 5, avccNalUnits.size)
            writeChunkMessage(csid = 6, timestampMs = timestampMs, typeId = 9, msid = mediaStreamId, payload = payload)
        }

        fun sendAudioSequenceHeader(timestampMs: Long, audioSpecificConfig: ByteArray) {
            val payload = ByteArray(2 + audioSpecificConfig.size)
            payload[0] = 0xAF.toByte() // AAC, 44kHz+, 16-bit, stereo
            payload[1] = 0x00.toByte() // AAC sequence header
            System.arraycopy(audioSpecificConfig, 0, payload, 2, audioSpecificConfig.size)
            writeChunkMessage(csid = 4, timestampMs = timestampMs, typeId = 8, msid = mediaStreamId, payload = payload)
        }

        fun sendAudioFrame(timestampMs: Long, rawAacFrame: ByteArray) {
            val payload = ByteArray(2 + rawAacFrame.size)
            payload[0] = 0xAF.toByte()
            payload[1] = 0x01.toByte() // AAC raw
            System.arraycopy(rawAacFrame, 0, payload, 2, rawAacFrame.size)
            writeChunkMessage(csid = 4, timestampMs = timestampMs, typeId = 8, msid = mediaStreamId, payload = payload)
        }

        fun sendUnpublishAndClose(streamName: String) {
            sendAmf0Command(3, 0, "FCUnpublish", 0.0, null, streamName)
            sendAmf0Command(3, 0, "deleteStream", 0.0, null, mediaStreamId.toDouble())
            close()
        }

        fun drainControlPacketsIfReadable() {
            while (rawIn.available() > 0) {
                readNextMessage() ?: break
            }
        }

        fun awaitTransactionResult(expectedTxnId: Double): List<Any?> {
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                val msg = readNextMessage() ?: throw EOFException("RTMP server closed connection")
                if (msg.typeId == 20) {
                    val values = decodeAmf0All(msg.payload)
                    val cmd = values.getOrNull(0) as? String ?: continue
                    val txn = (values.getOrNull(1) as? Number)?.toDouble() ?: -1.0
                    if (cmd == "_result" && txn == expectedTxnId) {
                        return values
                    } else if (cmd == "_error" && (txn == expectedTxnId || txn == 0.0)) {
                        val desc = extractAmfErrorDescription(values) ?: "RTMP server rejected request."
                        throw IOException(desc)
                    }
                }
            }
            throw IOException("Timed out waiting for RTMP server command response.")
        }

        fun awaitPublishStart() {
            val prevTimeout = runCatching { socket.soTimeout }.getOrDefault(12_000)
            runCatching { socket.soTimeout = 3_500 }
            try {
                val deadline = System.currentTimeMillis() + 4_000L
                while (System.currentTimeMillis() < deadline) {
                    val msg = try {
                        readNextMessage()
                    } catch (_: java.net.SocketTimeoutException) {
                        // Some minimal RTMP servers silently accept publish without sending onStatus
                        return
                    } ?: throw EOFException("RTMP server closed connection during publish")
                    when (msg.typeId) {
                        4 -> {
                            // User Control StreamBegin (event 0) indicates stream is ready
                            if (msg.payload.size >= 2) {
                                val evt = ((msg.payload[0].toInt() and 0xFF) shl 8) or (msg.payload[1].toInt() and 0xFF)
                                if (evt == 0) return
                            }
                        }
                        20 -> {
                            val values = decodeAmf0All(msg.payload)
                            val cmd = values.getOrNull(0) as? String ?: continue
                            if (cmd == "onStatus") {
                                @Suppress("UNCHECKED_CAST")
                                val info = values.getOrNull(3) as? Map<String, Any?> ?: emptyMap()
                                val code = info["code"]?.toString().orEmpty()
                                val level = info["level"]?.toString().orEmpty()
                                val desc = info["description"]?.toString().orEmpty()
                                if (level.equals("error", ignoreCase = true) ||
                                    code.contains("BadName", ignoreCase = true) ||
                                    code.contains("Failed", ignoreCase = true) ||
                                    code.contains("Rejected", ignoreCase = true)
                                ) {
                                    throw IOException(desc.ifBlank { "RTMP publish failed ($code)" })
                                }
                                if (code.contains("Publish.Start", ignoreCase = true) || level.equals("status", ignoreCase = true)) {
                                    return
                                }
                            } else if (cmd == "_error") {
                                throw IOException(extractAmfErrorDescription(values) ?: "RTMP publish rejected by server.")
                            }
                        }
                    }
                }
            } finally {
                runCatching { socket.soTimeout = prevTimeout }
            }
        }

        private data class RtmpMessage(val typeId: Int, val streamId: Int, val timestamp: Long, val payload: ByteArray)

        private fun readNextMessage(): RtmpMessage? {
            while (true) {
                val firstByte = try {
                    input.readUnsignedByte()
                } catch (_: EOFException) {
                    return null
                }
                val fmt = (firstByte ushr 6) and 0x03
                val csidLow = firstByte and 0x3F
                val csid = when (csidLow) {
                    0 -> (input.readUnsignedByte() + 64)
                    1 -> ((input.readUnsignedByte()) + (input.readUnsignedByte() shl 8) + 64)
                    else -> csidLow
                }
                val state = inboundStreams.getOrPut(csid) { InboundStreamState() }
                when (fmt) {
                    0 -> {
                        val ts = readUint24()
                        state.length = readUint24().toInt()
                        state.typeId = input.readUnsignedByte()
                        state.streamId = readInt32LE()
                        state.timestamp = if (ts == 0xFFFFFFL) readUint32BE() else ts
                    }
                    1 -> {
                        val tsDelta = readUint24()
                        state.length = readUint24().toInt()
                        state.typeId = input.readUnsignedByte()
                        val delta = if (tsDelta == 0xFFFFFFL) readUint32BE() else tsDelta
                        state.timestamp += delta
                    }
                    2 -> {
                        val tsDelta = readUint24()
                        val delta = if (tsDelta == 0xFFFFFFL) readUint32BE() else tsDelta
                        state.timestamp += delta
                    }
                    3 -> {
                        if (state.timestamp >= 0xFFFFFFL && state.buffer.size() == 0) {
                            state.timestamp = readUint32BE()
                        }
                    }
                }

                val remaining = state.length - state.buffer.size()
                if (remaining > 0) {
                    val toRead = minOf(remaining, inChunkSize)
                    val chunk = ByteArray(toRead)
                    input.readFully(chunk)
                    state.buffer.write(chunk)
                }

                if (state.buffer.size() >= state.length) {
                    val payload = state.buffer.toByteArray()
                    state.buffer.reset()
                    handleControlMessageIfNeeded(state.typeId, payload)
                    return RtmpMessage(state.typeId, state.streamId, state.timestamp, payload)
                }
            }
        }

        private fun handleControlMessageIfNeeded(typeId: Int, payload: ByteArray) {
            if (typeId == 1 && payload.size >= 4) {
                inChunkSize = ByteBuffer.wrap(payload, 0, 4).order(ByteOrder.BIG_ENDIAN).int.coerceIn(128, 65536)
            } else if (typeId == 4 && payload.size >= 6) {
                val eventType = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                if (eventType == 6) { // PingRequest -> respond with PingResponse (7)
                    val pong = payload.copyOf(6)
                    pong[0] = 0x00
                    pong[1] = 0x07
                    writeChunkMessage(csid = 2, timestampMs = 0L, typeId = 4, msid = 0, payload = pong)
                }
            }
        }

        @Synchronized
        private fun writeChunkMessage(csid: Int, timestampMs: Long, typeId: Int, msid: Int, payload: ByteArray) {
            val useExtendedTs = timestampMs >= 0xFFFFFFL
            val headerTs = if (useExtendedTs) 0xFFFFFF else timestampMs.toInt()
            var offset = 0
            var firstChunk = true
            do {
                val len = minOf(outChunkSize, payload.size - offset)
                if (firstChunk) {
                    writeBasicHeader(fmt = 0, csid = csid)
                    writeUint24(headerTs)
                    writeUint24(payload.size)
                    output.write(typeId and 0xFF)
                    writeInt32LE(msid)
                    if (useExtendedTs) writeUint32BE(timestampMs)
                    firstChunk = false
                } else {
                    writeBasicHeader(fmt = 3, csid = csid)
                    if (useExtendedTs) writeUint32BE(timestampMs)
                }
                if (len > 0) {
                    output.write(payload, offset, len)
                }
                offset += len
            } while (offset < payload.size)
            output.flush()
        }

        private fun writeBasicHeader(fmt: Int, csid: Int) {
            if (csid < 64) {
                output.write(((fmt and 0x03) shl 6) or (csid and 0x3F))
            } else {
                output.write(((fmt and 0x03) shl 6))
                output.write((csid - 64) and 0xFF)
            }
        }

        private fun writeUint24(v: Int) {
            output.write((v ushr 16) and 0xFF)
            output.write((v ushr 8) and 0xFF)
            output.write(v and 0xFF)
        }

        private fun writeInt32LE(v: Int) {
            output.write(v and 0xFF)
            output.write((v ushr 8) and 0xFF)
            output.write((v ushr 16) and 0xFF)
            output.write((v ushr 24) and 0xFF)
        }

        private fun writeUint32BE(v: Long) {
            output.write(((v ushr 24) and 0xFF).toInt())
            output.write(((v ushr 16) and 0xFF).toInt())
            output.write(((v ushr 8) and 0xFF).toInt())
            output.write((v and 0xFF).toInt())
        }

        private fun readUint24(): Long {
            val b0 = input.readUnsignedByte().toLong()
            val b1 = input.readUnsignedByte().toLong()
            val b2 = input.readUnsignedByte().toLong()
            return (b0 shl 16) or (b1 shl 8) or b2
        }

        private fun readInt32LE(): Int {
            val b0 = input.readUnsignedByte()
            val b1 = input.readUnsignedByte()
            val b2 = input.readUnsignedByte()
            val b3 = input.readUnsignedByte()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        private fun readUint32BE(): Long {
            val b0 = input.readUnsignedByte().toLong()
            val b1 = input.readUnsignedByte().toLong()
            val b2 = input.readUnsignedByte().toLong()
            val b3 = input.readUnsignedByte().toLong()
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    internal class Amf0EcmaArray(val entries: Map<String, Any?>)

    companion object {
        // Silent 48kHz stereo AAC-LC AudioSpecificConfig + minimal silent raw frame
        internal val SILENT_AAC_ASC = byteArrayOf(0x11, 0x90.toByte())
        internal val SILENT_AAC_FRAME = byteArrayOf(0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C)

        internal fun parseRtmpEndpoint(serverUrl: String, streamKey: String): RtmpEndpoint? {
            val trimmedUrl = serverUrl.trim()
            val cleanedKey = streamKey.trim().trimStart('/')
            if (trimmedUrl.isBlank() || cleanedKey.isBlank()) return null
            val uri = runCatching { URI(trimmedUrl) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "rtmp" && scheme != "rtmps") return null
            val useTls = scheme == "rtmps"
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            val port = when {
                uri.port > 0 -> uri.port
                useTls -> 443
                else -> 1935
            }
            val rawPath = uri.path.orEmpty().trim('/')
            val querySuffix = uri.rawQuery?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
            val app = (if (rawPath.isBlank()) "live" else rawPath) + querySuffix
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val tcUrl = "$scheme://$host$portPart/$app"
            return RtmpEndpoint(
                useTls = useTls,
                host = host,
                port = port,
                app = app,
                tcUrl = tcUrl,
                streamName = cleanedKey
            )
        }

        internal fun encodeAmf0(out: ByteArrayOutputStream, value: Any?) {
            when (value) {
                null -> out.write(0x05)
                is Number -> {
                    out.write(0x00)
                    val bits = java.lang.Double.doubleToRawLongBits(value.toDouble())
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((bits ushr shift) and 0xFF).toInt())
                    }
                }
                is Boolean -> {
                    out.write(0x01)
                    out.write(if (value) 1 else 0)
                }
                is String -> {
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    out.write(0x02)
                    out.write((bytes.size ushr 8) and 0xFF)
                    out.write(bytes.size and 0xFF)
                    out.write(bytes)
                }
                is Amf0EcmaArray -> {
                    out.write(0x08)
                    val cnt = value.entries.size
                    out.write((cnt ushr 24) and 0xFF)
                    out.write((cnt ushr 16) and 0xFF)
                    out.write((cnt ushr 8) and 0xFF)
                    out.write(cnt and 0xFF)
                    for ((k, v) in value.entries) {
                        writeAmf0Key(out, k)
                        encodeAmf0(out, v)
                    }
                    out.write(0x00); out.write(0x00); out.write(0x09)
                }
                is Map<*, *> -> {
                    out.write(0x03)
                    for ((k, v) in value) {
                        if (k != null) {
                            writeAmf0Key(out, k.toString())
                            encodeAmf0(out, v)
                        }
                    }
                    out.write(0x00); out.write(0x00); out.write(0x09)
                }
                else -> encodeAmf0(out, value.toString())
            }
        }

        private fun writeAmf0Key(out: ByteArrayOutputStream, key: String) {
            val bytes = key.toByteArray(Charsets.UTF_8)
            out.write((bytes.size ushr 8) and 0xFF)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }

        internal fun decodeAmf0All(bytes: ByteArray): List<Any?> {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val result = mutableListOf<Any?>()
            while (buf.hasRemaining()) {
                result += decodeAmf0Value(buf)
            }
            return result
        }

        private fun decodeAmf0Value(buf: ByteBuffer): Any? {
            if (!buf.hasRemaining()) return null
            return when (buf.get().toInt() and 0xFF) {
                0x00 -> if (buf.remaining() >= 8) buf.double else null
                0x01 -> if (buf.hasRemaining()) (buf.get().toInt() != 0) else false
                0x02 -> readAmf0ShortString(buf)
                0x03 -> {
                    val map = linkedMapOf<String, Any?>()
                    while (buf.remaining() >= 3) {
                        val key = readAmf0ShortString(buf)
                        if (key.isEmpty() && buf.hasRemaining() && (buf.get(buf.position()).toInt() and 0xFF) == 0x09) {
                            buf.get()
                            break
                        }
                        map[key] = decodeAmf0Value(buf)
                    }
                    map
                }
                0x05, 0x06 -> null
                0x08 -> {
                    if (buf.remaining() >= 4) buf.int // count
                    val map = linkedMapOf<String, Any?>()
                    while (buf.remaining() >= 3) {
                        val key = readAmf0ShortString(buf)
                        if (key.isEmpty() && buf.hasRemaining() && (buf.get(buf.position()).toInt() and 0xFF) == 0x09) {
                            buf.get()
                            break
                        }
                        map[key] = decodeAmf0Value(buf)
                    }
                    map
                }
                0x0A -> {
                    val count = if (buf.remaining() >= 4) buf.int else 0
                    val list = mutableListOf<Any?>()
                    repeat(count.coerceIn(0, 1024)) { list += decodeAmf0Value(buf) }
                    list
                }
                0x0C -> {
                    val len = if (buf.remaining() >= 4) buf.int.coerceIn(0, buf.remaining()) else 0
                    val arr = ByteArray(len)
                    buf.get(arr)
                    String(arr, Charsets.UTF_8)
                }
                else -> null
            }
        }

        private fun readAmf0ShortString(buf: ByteBuffer): String {
            if (buf.remaining() < 2) return ""
            val len = buf.short.toInt() and 0xFFFF
            if (len <= 0 || len > buf.remaining()) return ""
            val arr = ByteArray(len)
            buf.get(arr)
            return String(arr, Charsets.UTF_8)
        }

        private fun extractAmfErrorDescription(values: List<Any?>): String? {
            for (v in values) {
                if (v is Map<*, *>) {
                    val desc = v["description"]?.toString()?.takeIf { it.isNotBlank() }
                    if (desc != null) return desc
                    val code = v["code"]?.toString()?.takeIf { it.isNotBlank() }
                    if (code != null) return code
                }
            }
            return null
        }

        internal fun isAnnexB(bytes: ByteArray): Boolean {
            if (bytes.size >= 4 && bytes[0] == 0.toByte() && bytes[1] == 0.toByte() && bytes[2] == 0.toByte() && bytes[3] == 1.toByte()) {
                return true
            }
            if (bytes.size >= 3 && bytes[0] == 0.toByte() && bytes[1] == 0.toByte() && bytes[2] == 1.toByte()) {
                return true
            }
            return false
        }

        internal fun buildAvcDecoderConfigRecord(format: MediaFormat): ByteArray? {
            val csd0 = runCatching {
                val bb = format.getByteBuffer("csd-0") ?: return@runCatching null
                ByteArray(bb.remaining()).also { bb.duplicate().get(it) }
            }.getOrNull() ?: return null

            if (csd0.size >= 7 && !isAnnexB(csd0) && csd0[0] == 0x01.toByte()) {
                return csd0
            }

            val csd1 = runCatching {
                val bb = format.getByteBuffer("csd-1") ?: return@runCatching null
                ByteArray(bb.remaining()).also { bb.duplicate().get(it) }
            }.getOrNull()

            val nalus = mutableListOf<ByteArray>()
            nalus += splitAnnexBNalus(csd0)
            if (csd1 != null) nalus += splitAnnexBNalus(csd1)

            val sps = nalus.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 7 } ?: return null
            val pps = nalus.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 8 } ?: return null
            if (sps.size < 4) return null

            val out = ByteArrayOutputStream()
            out.write(0x01) // configurationVersion
            out.write(sps[1].toInt() and 0xFF) // AVCProfileIndication
            out.write(sps[2].toInt() and 0xFF) // profile_compatibility
            out.write(sps[3].toInt() and 0xFF) // AVCLevelIndication
            out.write(0xFF) // lengthSizeMinusOne = 3 (4-byte NALU lengths)
            out.write(0xE1) // numOfSequenceParameterSets = 1
            out.write((sps.size ushr 8) and 0xFF)
            out.write(sps.size and 0xFF)
            out.write(sps)
            out.write(0x01) // numOfPictureParameterSets = 1
            out.write((pps.size ushr 8) and 0xFF)
            out.write(pps.size and 0xFF)
            out.write(pps)
            return out.toByteArray()
        }

        internal fun splitAnnexBNalus(bytes: ByteArray): List<ByteArray> {
            val nalus = mutableListOf<ByteArray>()
            var i = 0
            var start = -1
            while (i < bytes.size) {
                val scLen = when {
                    i + 3 < bytes.size && bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte() &&
                        bytes[i + 2] == 0.toByte() && bytes[i + 3] == 1.toByte() -> 4
                    i + 2 < bytes.size && bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte() &&
                        bytes[i + 2] == 1.toByte() -> 3
                    else -> 0
                }
                if (scLen > 0) {
                    if (start in 0 until i) {
                        nalus += bytes.copyOfRange(start, i)
                    }
                    i += scLen
                    start = i
                } else {
                    i++
                }
            }
            if (start in 0 until bytes.size) {
                nalus += bytes.copyOfRange(start, bytes.size)
            }
            return nalus
        }

        internal fun annexBToAvcc(bytes: ByteArray): ByteArray {
            val nalus = splitAnnexBNalus(bytes)
            if (nalus.isEmpty()) return bytes
            val out = ByteArrayOutputStream(bytes.size + nalus.size * 4)
            for (nal in nalus) {
                if (nal.isEmpty()) continue
                val naluType = nal[0].toInt() and 0x1F
                if (naluType == 9) continue // Skip AUD NAL units
                out.write((nal.size ushr 24) and 0xFF)
                out.write((nal.size ushr 16) and 0xFF)
                out.write((nal.size ushr 8) and 0xFF)
                out.write(nal.size and 0xFF)
                out.write(nal)
            }
            return out.toByteArray()
        }

        internal fun buildAacAudioSpecificConfig(format: MediaFormat): ByteArray {
            val csd0 = runCatching {
                val bb = format.getByteBuffer("csd-0") ?: return@runCatching null
                if (bb.remaining() >= 2) ByteArray(bb.remaining()).also { bb.duplicate().get(it) } else null
            }.getOrNull()
            if (csd0 != null) return csd0

            val sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(48000)
            val channels = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2).coerceIn(1, 2)
            val freqIdx = when (sampleRate) {
                96000 -> 0
                88200 -> 1
                64000 -> 2
                48000 -> 3
                44100 -> 4
                32000 -> 5
                24000 -> 6
                22050 -> 7
                16000 -> 8
                else -> 4
            }
            val objectType = 2 // AAC-LC
            val b0 = ((objectType shl 3) or (freqIdx ushr 1)) and 0xFF
            val b1 = (((freqIdx and 1) shl 7) or (channels shl 3)) and 0xFF
            return byteArrayOf(b0.toByte(), b1.toByte())
        }

        internal fun stripAdtsHeaderIfPresent(bytes: ByteArray): ByteArray {
            if (bytes.size > 7 && bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xF0) == 0xF0) {
                val hasCrc = (bytes[1].toInt() and 0x01) == 0
                val headerLen = if (hasCrc) 9 else 7
                if (bytes.size > headerLen) return bytes.copyOfRange(headerLen, bytes.size)
            }
            return bytes
        }
    }
}
