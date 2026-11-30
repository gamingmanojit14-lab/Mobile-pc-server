package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.engine.BuiltInAndroidEngine
import com.example.engine.BuiltInRtmpStreamer
import com.example.engine.EngineResult
import com.example.engine.FfmpegCommandBuilder
import com.example.engine.PreparedRtmpTrackInfo
import com.example.model.AudioMixerState
import com.example.model.AudioRoutingMode
import com.example.model.EncoderPreference
import com.example.model.LoopMode
import com.example.model.StreamRequest
import com.example.model.TransitionType
import com.example.model.WatermarkConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveStreamingPipelineTest {

    @Test
    fun `parseRtmpEndpoint handles rtmp rtmps ports query params and rejects invalid inputs`(): Unit {
        val yt = BuiltInRtmpStreamer.parseRtmpEndpoint("rtmp://a.rtmp.youtube.com/live2", "abcd-1234-efgh")
        assertNotNull(yt)
        assertFalse(yt!!.useTls)
        assertEquals("a.rtmp.youtube.com", yt.host)
        assertEquals(1935, yt.port)
        assertEquals("live2", yt.app)
        assertEquals("abcd-1234-efgh", yt.streamName)

        val fb = BuiltInRtmpStreamer.parseRtmpEndpoint("rtmps://live-api-s.facebook.com:443/rtmp/", "FB-KEY?s_ps=1")
        assertNotNull(fb)
        assertTrue(fb!!.useTls)
        assertEquals(443, fb.port)
        assertEquals("rtmp", fb.app)
        assertEquals("FB-KEY?s_ps=1", fb.streamName)

        assertNull(BuiltInRtmpStreamer.parseRtmpEndpoint("https://example.com/live", "key123"))
        assertNull(BuiltInRtmpStreamer.parseRtmpEndpoint("rtmp://live.twitch.tv/app", "   "))
    }

    @Test
    fun `amf0 roundtrip annexBToAvcc and adts stripping behave accurately`(): Unit {
        val out = ByteArrayOutputStream()
        BuiltInRtmpStreamer.encodeAmf0(out, "connect")
        BuiltInRtmpStreamer.encodeAmf0(out, 1.0)
        BuiltInRtmpStreamer.encodeAmf0(out, linkedMapOf("app" to "live2", "fpad" to false))
        BuiltInRtmpStreamer.encodeAmf0(out, BuiltInRtmpStreamer.Amf0EcmaArray(linkedMapOf("width" to 1280.0)))

        val decoded = BuiltInRtmpStreamer.decodeAmf0All(out.toByteArray())
        assertEquals(4, decoded.size)
        assertEquals("connect", decoded[0])
        assertEquals(1.0, decoded[1])
        val map = decoded[2] as Map<*, *>
        assertEquals("live2", map["app"])
        assertEquals(false, map["fpad"])
        val ecma = decoded[3] as Map<*, *>
        assertEquals(1280.0, ecma["width"])

        // Annex-B (with AUD NAL type 9 + IDR NAL type 5) -> AVCC length-prefixed NALU without AUD
        val annexB = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x09, 0x10.toByte(),
            0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte()
        )
        val avcc = BuiltInRtmpStreamer.annexBToAvcc(annexB)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x03, 0x65, 0x88.toByte(), 0x84.toByte()),
            avcc
        )

        // ADTS header stripping
        val adtsFrame = byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte(), 0x02, 0x1F, 0xFC.toByte(),
            0x21, 0x10, 0x04
        )
        assertArrayEquals(byteArrayOf(0x21, 0x10, 0x04), BuiltInRtmpStreamer.stripAdtsHeaderIfPresent(adtsFrame))
    }

    @Test
    fun `connectAndPublish completes full RTMP handshake and publish flow and detects bad stream key`(): Unit {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val streamer = BuiltInRtmpStreamer(
            context = context,
            cacheDir = File(context.cacheDir, "rtmp_test"),
            onTelemetry = {},
            onLog = { _, _, _ -> }
        )

        val dummyInput = PreparedRtmpTrackInfo(
            localFile = null,
            contentUri = Uri.EMPTY,
            displayName = "clip.mp4",
            width = 1280,
            height = 720,
            fps = 30,
            durationMs = 5000L,
            avcConfig = byteArrayOf(0x01, 0x42, 0x00, 0x1E, 0xFF.toByte()),
            aacConfig = BuiltInRtmpStreamer.SILENT_AAC_ASC,
            videoTrackIndex = 0,
            audioTrackIndex = 1,
            sampleIsAvcc = true
        )

        // 1. Happy-path RTMP server
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        var receivedMeta = false
        val serverThread = thread {
            server.use { srv ->
                srv.accept().use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val out = client.getOutputStream()

                    // C0 + C1
                    val c0 = input.readUnsignedByte()
                    assertEquals(3, c0)
                    val c1 = ByteArray(1536)
                    input.readFully(c1)
                    // S0 + S1 + S2
                    out.write(3)
                    out.write(ByteArray(1536) { 0x11 })
                    out.write(c1)
                    out.flush()
                    // C2
                    input.readFully(ByteArray(1536))

                    var chunkSize = 128
                    var sentConnectResult = false
                    var sentCreateStreamResult = false
                    var sentPublishStatus = false

                    while (true) {
                        val b0 = try {
                            input.readUnsignedByte()
                        } catch (_: Exception) {
                            break
                        }
                        val fmt = (b0 ushr 6) and 0x03
                        val csid = b0 and 0x3F
                        var msgLen = 0
                        var typeId = 0
                        when (fmt) {
                            0 -> {
                                input.readFully(ByteArray(3)) // ts
                                msgLen = ((input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte())
                                typeId = input.readUnsignedByte()
                                input.readFully(ByteArray(4)) // msid
                            }
                            else -> break
                        }
                        val payload = ByteArray(msgLen)
                        var read = 0
                        while (read < msgLen) {
                            val step = minOf(chunkSize, msgLen - read)
                            input.readFully(payload, read, step)
                            read += step
                            if (read < msgLen) {
                                input.readUnsignedByte() // type 3 continuation header for test
                            }
                        }

                        if (typeId == 1 && payload.size == 4) {
                            chunkSize = java.nio.ByteBuffer.wrap(payload).int
                        } else if (typeId == 20) {
                            val vals = BuiltInRtmpStreamer.decodeAmf0All(payload)
                            val cmd = vals.getOrNull(0) as? String
                            val txn = (vals.getOrNull(1) as? Number)?.toDouble() ?: 0.0
                            when (cmd) {
                                "connect" -> if (!sentConnectResult) {
                                    sentConnectResult = true
                                    val resp = ByteArrayOutputStream().apply {
                                        BuiltInRtmpStreamer.encodeAmf0(this, "_result")
                                        BuiltInRtmpStreamer.encodeAmf0(this, txn)
                                        BuiltInRtmpStreamer.encodeAmf0(this, mapOf("fmsVer" to "FMS/3,0,1"))
                                        BuiltInRtmpStreamer.encodeAmf0(this, mapOf("code" to "NetConnection.Connect.Success", "level" to "status"))
                                    }.toByteArray()
                                    writeTestChunk(out, csid = 3, typeId = 20, msid = 0, payload = resp)
                                }
                                "createStream" -> if (!sentCreateStreamResult) {
                                    sentCreateStreamResult = true
                                    val resp = ByteArrayOutputStream().apply {
                                        BuiltInRtmpStreamer.encodeAmf0(this, "_result")
                                        BuiltInRtmpStreamer.encodeAmf0(this, txn)
                                        BuiltInRtmpStreamer.encodeAmf0(this, null)
                                        BuiltInRtmpStreamer.encodeAmf0(this, 1.0)
                                    }.toByteArray()
                                    writeTestChunk(out, csid = 3, typeId = 20, msid = 0, payload = resp)
                                }
                                "publish" -> if (!sentPublishStatus) {
                                    sentPublishStatus = true
                                    val resp = ByteArrayOutputStream().apply {
                                        BuiltInRtmpStreamer.encodeAmf0(this, "onStatus")
                                        BuiltInRtmpStreamer.encodeAmf0(this, 0.0)
                                        BuiltInRtmpStreamer.encodeAmf0(this, null)
                                        BuiltInRtmpStreamer.encodeAmf0(
                                            this,
                                            mapOf("level" to "status", "code" to "NetStream.Publish.Start", "description" to "Publishing")
                                        )
                                    }.toByteArray()
                                    writeTestChunk(out, csid = 5, typeId = 20, msid = 1, payload = resp)
                                }
                            }
                        } else if (typeId == 18) {
                            val vals = BuiltInRtmpStreamer.decodeAmf0All(payload)
                            if (vals.getOrNull(0) == "@setDataFrame" && vals.getOrNull(1) == "onMetaData") {
                                receivedMeta = true
                                break
                            }
                        }
                    }
                }
            }
        }

        val endpoint = BuiltInRtmpStreamer.parseRtmpEndpoint("rtmp://127.0.0.1:$port/live2", "valid-key")!!
        val req = buildTestStreamRequest(serverUrl = "rtmp://127.0.0.1:$port/live2", streamKey = "valid-key")
        val session = streamer.connectAndPublish(endpoint, dummyInput, req)
        serverThread.join(4000)
        session.close()
        assertTrue("Expected @setDataFrame onMetaData to reach mock RTMP server", receivedMeta)

        // 2. Rejected stream key server (NetStream.Publish.BadName)
        val rejectServer = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val rejectPort = rejectServer.localPort
        val rejectThread = thread {
            runCatching {
                rejectServer.use { srv ->
                    srv.accept().use { client ->
                        val input = DataInputStream(client.getInputStream())
                        val out = client.getOutputStream()
                        input.readUnsignedByte()
                        val c1 = ByteArray(1536)
                        input.readFully(c1)
                        out.write(3); out.write(ByteArray(1536)); out.write(c1); out.flush()
                        input.readFully(ByteArray(1536))

                        var chunkSize = 128
                        while (true) {
                            val b0 = input.readUnsignedByte()
                            val fmt = (b0 ushr 6) and 0x03
                            if (fmt != 0) break
                            input.readFully(ByteArray(3))
                            val msgLen = ((input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte())
                            val typeId = input.readUnsignedByte()
                            input.readFully(ByteArray(4))
                            val payload = ByteArray(msgLen)
                            var read = 0
                            while (read < msgLen) {
                                val step = minOf(chunkSize, msgLen - read)
                                input.readFully(payload, read, step)
                                read += step
                                if (read < msgLen) input.readUnsignedByte()
                            }
                            if (typeId == 1 && payload.size == 4) {
                                chunkSize = java.nio.ByteBuffer.wrap(payload).int
                            } else if (typeId == 20) {
                                val vals = BuiltInRtmpStreamer.decodeAmf0All(payload)
                                val cmd = vals.getOrNull(0) as? String
                                val txn = (vals.getOrNull(1) as? Number)?.toDouble() ?: 0.0
                                when (cmd) {
                                    "connect" -> writeTestChunk(out, 3, 20, 0, ByteArrayOutputStream().apply {
                                        BuiltInRtmpStreamer.encodeAmf0(this, "_result")
                                        BuiltInRtmpStreamer.encodeAmf0(this, txn)
                                        BuiltInRtmpStreamer.encodeAmf0(this, mapOf("fmsVer" to "FMS/3,0,1"))
                                        BuiltInRtmpStreamer.encodeAmf0(this, mapOf("code" to "NetConnection.Connect.Success"))
                                    }.toByteArray())
                                    "createStream" -> writeTestChunk(out, 3, 20, 0, ByteArrayOutputStream().apply {
                                        BuiltInRtmpStreamer.encodeAmf0(this, "_result")
                                        BuiltInRtmpStreamer.encodeAmf0(this, txn)
                                        BuiltInRtmpStreamer.encodeAmf0(this, null)
                                        BuiltInRtmpStreamer.encodeAmf0(this, 1.0)
                                    }.toByteArray())
                                    "publish" -> {
                                        writeTestChunk(out, 5, 20, 1, ByteArrayOutputStream().apply {
                                            BuiltInRtmpStreamer.encodeAmf0(this, "onStatus")
                                            BuiltInRtmpStreamer.encodeAmf0(this, 0.0)
                                            BuiltInRtmpStreamer.encodeAmf0(this, null)
                                            BuiltInRtmpStreamer.encodeAmf0(
                                                this,
                                                mapOf("level" to "error", "code" to "NetStream.Publish.BadName", "description" to "Invalid stream key")
                                            )
                                        }.toByteArray())
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val badEndpoint = BuiltInRtmpStreamer.parseRtmpEndpoint("rtmp://127.0.0.1:$rejectPort/live2", "bad-key")!!
        var rejectedMessage: String? = null
        try {
            streamer.connectAndPublish(badEndpoint, dummyInput, req)
        } catch (e: Exception) {
            rejectedMessage = e.message
        }
        rejectThread.join(3000)
        assertTrue("Expected BadName error message, got $rejectedMessage", rejectedMessage?.contains("Invalid stream key") == true)
    }

    @Test
    fun `ffmpeg command builder sets genpts shortest for silent loop and avoids duplicate stream key`(): Unit {
        val args = FfmpegCommandBuilder.buildStreamArgs(
            request = buildTestStreamRequest(
                serverUrl = "rtmp://a.rtmp.youtube.com/live2/my-key-123",
                streamKey = "my-key-123",
                mediaPaths = listOf("/storage/emulated/0/video.mp4"),
                loopMode = LoopMode.LIMITED_COUNT,
                loopCount = 2,
                audioMixer = AudioMixerState(routingMode = AudioRoutingMode.MUTED)
            ),
            concatListPath = null,
            micPipePath = null,
            resolvedEncoder = "libx264"
        )
        assertTrue(args.contains("-fflags"))
        assertTrue(args.contains("+genpts"))
        assertTrue(args.contains("-shortest"))
        assertEquals("rtmp://a.rtmp.youtube.com/live2/my-key-123", args.last())
    }

    @Test
    fun `builtin engine startStream fails cleanly on empty key without throwing`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = BuiltInAndroidEngine(context)
        val res = engine.startStream(
            buildTestStreamRequest(
                serverUrl = "rtmp://a.rtmp.youtube.com/live2",
                streamKey = "",
                mediaPaths = listOf("/nonexistent/clip.mp4")
            )
        )
        assertTrue(res is EngineResult.Failure)
    }

    private fun buildTestStreamRequest(
        serverUrl: String,
        streamKey: String,
        mediaPaths: List<String> = listOf("/tmp/a.mp4"),
        loopMode: LoopMode = LoopMode.INFINITE,
        loopCount: Int = 1,
        audioMixer: AudioMixerState = AudioMixerState()
    ) = StreamRequest(
        taskId = "stream_test_1",
        profileId = 1L,
        platformName = "Custom RTMP",
        serverUrl = serverUrl,
        streamKey = streamKey,
        mediaPaths = mediaPaths,
        resolution = "1280x720",
        fps = 30,
        videoBitrateKbps = 2500,
        audioBitrateKbps = 128,
        encoderPreference = EncoderPreference.AUTOMATIC,
        loopMode = loopMode,
        loopCount = loopCount,
        transitionType = TransitionType.DIRECT_CUT,
        transitionDurationSec = 1.0f,
        audioMixer = audioMixer,
        watermark = WatermarkConfig(),
        recordSimultaneously = false,
        recordingFormat = "mp4",
        recordingOutputPath = null
    )

    private fun writeTestChunk(out: java.io.OutputStream, csid: Int, typeId: Int, msid: Int, payload: ByteArray) {
        out.write(csid and 0x3F)
        out.write(0); out.write(0); out.write(0) // timestamp 0
        out.write((payload.size ushr 16) and 0xFF)
        out.write((payload.size ushr 8) and 0xFF)
        out.write(payload.size and 0xFF)
        out.write(typeId and 0xFF)
        out.write(msid and 0xFF); out.write((msid ushr 8) and 0xFF); out.write((msid ushr 16) and 0xFF); out.write((msid ushr 24) and 0xFF)
        out.write(payload)
        out.flush()
    }
}
