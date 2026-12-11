package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.engine.BuiltInAndroidEngine
import com.example.engine.EngineResult
import com.example.model.ActiveDownloadProgress
import com.example.model.DownloadMode
import com.example.model.ResolvedDownloadPlan
import com.example.storage.PersonalMediaStorageManager
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BuiltInAndroidEngineTest {

    private fun createSyntheticMp4Payload(sizeBytes: Int = 8192): ByteArray {
        val bytes = ByteArray(sizeBytes) { (it % 251).toByte() }
        // ISO BMFF ftyp box header
        val header = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x02, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '1'.code.toByte()
        )
        System.arraycopy(header, 0, bytes, 0, header.size)
        return bytes
    }

    @Test
    fun `builtin engine initializes isolated workspace and supports update and repair without termux`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = PersonalMediaStorageManager(
            libraryDir = File(context.filesDir, "loopcast_personal_library"),
            tempStagingDir = File(context.filesDir, "loopcast_temp_staging"),
            availableBytesProvider = { 10L * 1024L * 1024L * 1024L },
            totalBytesProvider = { 64L * 1024L * 1024L * 1024L },
            androidMediaProbe = { 10L to "1280x720" }
        )
        val engine = BuiltInAndroidEngine(context, storageManager = storage)

        val initRes = engine.ensureInitialized()
        assertTrue(initRes is EngineResult.Success)
        val status = (initRes as EngineResult.Success).data
        assertTrue(status.initialized)
        assertTrue(status.storageVerified)
        assertTrue(engine.workspaceDir.absolutePath.contains("loopcast_builtin_engine"))
        assertFalse(engine.workspaceDir.absolutePath.contains("com.termux"))
        assertTrue(File(engine.runtimeDir, "manifest.json").exists())

        val updateRes = engine.updateYtDlp()
        assertTrue(updateRes is EngineResult.Success)

        // Create junk temp file and verify repair cleans staging without touching Termux
        val junk = File(engine.downloadsTempDir, "stale.part").apply { writeText("junk") }
        assertTrue(junk.exists())
        val repairRes = engine.repairOrResetRuntime()
        assertTrue(repairRes is EngineResult.Success)
        assertFalse(junk.exists())
        assertTrue(File(engine.runtimeDir, "manifest.json").exists())
    }

    @Test
    fun `builtin engine downloads real bytes reports byte speed progress and promotes into library`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = PersonalMediaStorageManager(
            libraryDir = File(context.filesDir, "test_builtin_lib"),
            tempStagingDir = File(context.filesDir, "test_builtin_tmp"),
            availableBytesProvider = { 10L * 1024L * 1024L * 1024L },
            totalBytesProvider = { 64L * 1024L * 1024L * 1024L },
            androidMediaProbe = { 15L to "1280x720" }
        )
        val engine = BuiltInAndroidEngine(context, storageManager = storage)
        val payload = createSyntheticMp4Payload(16384)

        val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val serverThread = thread {
            serverSocket.use { srv ->
                srv.accept().use { client ->
                    val reader = java.io.BufferedReader(java.io.InputStreamReader(client.getInputStream()))
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                    }
                    val out = client.getOutputStream()
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: video/mp4\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray())
                    out.write(payload)
                    out.flush()
                    runCatching { client.shutdownOutput() }
                }
            }
        }

        val updates = mutableListOf<ActiveDownloadProgress>()
        val plan = ResolvedDownloadPlan(
            url = "http://127.0.0.1:$port/sample.mp4",
            videoId = "sample1",
            title = "BuiltIn Sample",
            channelName = "LoopCast Test",
            thumbnailUrl = null,
            durationSeconds = 15L,
            mode = DownloadMode.VIDEO_AUDIO,
            resolutionLabel = "720p",
            ytDlpFormatSelector = "http://127.0.0.1:$port/sample.mp4",
            targetExtension = "mp4",
            mergeOutputFormat = null,
            extractAudioFormat = null,
            requiresFfmpeg = false,
            expectedSizeBytes = payload.size.toLong()
        )

        val result = engine.startAdvancedDownload("dl_builtin_1", plan) { progress ->
            updates += progress
        }
        serverThread.join(3000)

        assertTrue("Expected success but got $result", result is EngineResult.Success)
        val completed = (result as EngineResult.Success).data
        val savedFile = File(completed.localFilePath)
        assertTrue(savedFile.exists())
        assertEquals(payload.size.toLong(), completed.fileSizeBytes)
        assertTrue(updates.any { it.downloadedBytes > 0L && it.totalBytes == payload.size.toLong() })
        savedFile.delete()
    }

    @Test
    fun `builtin engine cancels active download cleanly`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = PersonalMediaStorageManager(
            libraryDir = File(context.filesDir, "test_builtin_cancel_lib"),
            tempStagingDir = File(context.filesDir, "test_builtin_cancel_tmp"),
            availableBytesProvider = { 10L * 1024L * 1024L * 1024L },
            totalBytesProvider = { 64L * 1024L * 1024L * 1024L },
            androidMediaProbe = { 15L to "1280x720" }
        )
        val engine = BuiltInAndroidEngine(context, storageManager = storage)

        val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val serverThread = thread {
            runCatching {
                serverSocket.use { srv ->
                    srv.accept().use { client ->
                        val out = client.getOutputStream()
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: video/mp4\r\n" +
                            "Content-Length: 5242880\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(header.toByteArray())
                        out.write(createSyntheticMp4Payload(1024))
                        out.flush()
                        Thread.sleep(3000)
                    }
                }
            }
        }

        val plan = ResolvedDownloadPlan(
            url = "http://127.0.0.1:$port/slow.mp4",
            videoId = "slow1",
            title = "Slow Stream",
            channelName = "LoopCast Test",
            thumbnailUrl = null,
            durationSeconds = 60L,
            mode = DownloadMode.VIDEO_AUDIO,
            resolutionLabel = "720p",
            ytDlpFormatSelector = "http://127.0.0.1:$port/slow.mp4",
            targetExtension = "mp4",
            mergeOutputFormat = null,
            extractAudioFormat = null,
            requiresFfmpeg = false,
            expectedSizeBytes = 5_242_880L
        )

        val deferred = async {
            engine.startAdvancedDownload("dl_cancel_1", plan)
        }
        delay(250L)
        engine.cancelTask("dl_cancel_1")
        val result = deferred.await()
        runCatching { serverSocket.close() }
        serverThread.join(1000)

        assertTrue(result is EngineResult.Failure)
    }

    @Test
    fun `extractor parses youtube player json and resolves dual video plus audio streams`(): Unit = runBlocking {
        val extractor = com.example.engine.BuiltInMediaExtractor()
        val ytJson = org.json.JSONObject(
            """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {
                "videoId": "dQw4w9WgXcQ",
                "title": "Sample LoopCast Clip",
                "author": "LoopCast Channel",
                "lengthSeconds": "120"
              },
              "streamingData": {
                "formats": [
                  {
                    "itag": 18,
                    "url": "https://cdn.example.com/prog360.mp4",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "width": 640,
                    "height": 360,
                    "fps": 30,
                    "bitrate": 500000
                  }
                ],
                "adaptiveFormats": [
                  {
                    "itag": 137,
                    "url": "https://cdn.example.com/video1080.mp4",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "width": 1920,
                    "height": 1080,
                    "fps": 30,
                    "bitrate": 4000000
                  },
                  {
                    "itag": 140,
                    "url": "https://cdn.example.com/audio128.m4a",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000,
                    "audioChannels": 2
                  }
                ]
              }
            }
            """.trimIndent()
        )

        val ytId = com.example.engine.BuiltInMediaExtractor.extractYouTubeVideoId("https://youtu.be/dQw4w9WgXcQ?t=5")
        assertEquals("dQw4w9WgXcQ", ytId)

        val probe = extractor.parseYouTubePlayerJson(
            root = ytJson,
            videoId = "dQw4w9WgXcQ",
            originalUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            clientUserAgent = "TestAgent/1.0"
        )!!
        assertEquals("Sample LoopCast Clip", probe.title)
        assertEquals(3, probe.formats.size)

        val resolutions = com.example.engine.DownloadQualityResolver.resolveResolutions(probe, DownloadMode.VIDEO_AUDIO)
        val fullHd = resolutions.first { it.height == 1080 }
        val plan = com.example.engine.DownloadQualityResolver.buildDownloadPlan(probe, DownloadMode.VIDEO_AUDIO, fullHd, null)
        val streamsRes = extractor.resolvePlanStreams(plan)
        assertTrue(streamsRes is EngineResult.Success)
        val streams = (streamsRes as EngineResult.Success).data
        assertEquals("https://cdn.example.com/video1080.mp4", streams.primary.url)
        assertEquals("https://cdn.example.com/audio128.m4a", streams.secondaryAudio?.url)
        assertEquals("TestAgent/1.0", streams.primary.userAgent)
    }

    @Test
    fun `builtin engine quick download auto-extracts video from html page without prior probe`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = PersonalMediaStorageManager(
            libraryDir = File(context.filesDir, "test_builtin_html_lib"),
            tempStagingDir = File(context.filesDir, "test_builtin_html_tmp"),
            availableBytesProvider = { 10L * 1024L * 1024L * 1024L },
            totalBytesProvider = { 64L * 1024L * 1024L * 1024L },
            androidMediaProbe = { 12L to "1280x720" }
        )
        val engine = BuiltInAndroidEngine(context, storageManager = storage)
        val payload = createSyntheticMp4Payload(12288)

        val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val serverThread = thread {
            serverSocket.use { srv ->
                repeat(3) {
                    runCatching {
                        srv.accept().use { client ->
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine().orEmpty()
                            while (true) {
                                val h = reader.readLine() ?: break
                                if (h.isEmpty()) break
                            }
                            val out = client.getOutputStream()
                            if (reqLine.contains("/watch")) {
                                val html = """
                                    <html><head>
                                    <meta property="og:title" content="HTML5 Page Video" />
                                    </head><body>
                                    <video src="/media/clip_720p.mp4"></video>
                                    </body></html>
                                """.trimIndent().toByteArray()
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(html)
                            } else {
                                val method = if (reqLine.startsWith("HEAD")) "HEAD" else "GET"
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                if (method == "GET") out.write(payload)
                            }
                            out.flush()
                        }
                    }
                }
            }
        }

        // Un-probed Quick Download plan (selector is generic yt-dlp pattern, NOT a direct URL)
        val quickPlan = ResolvedDownloadPlan(
            url = "http://127.0.0.1:$port/watch",
            videoId = "",
            title = "http://127.0.0.1:$port/watch",
            channelName = "",
            thumbnailUrl = null,
            durationSeconds = 0L,
            mode = DownloadMode.VIDEO_AUDIO,
            resolutionLabel = "Best Available",
            ytDlpFormatSelector = "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best",
            targetExtension = "mp4",
            mergeOutputFormat = "mp4",
            extractAudioFormat = null,
            requiresFfmpeg = true,
            expectedSizeBytes = null
        )

        val result = engine.startAdvancedDownload("dl_quick_html", quickPlan)
        serverThread.join(4000)

        assertTrue("Expected quick download success but got $result", result is EngineResult.Success)
        val completed = (result as EngineResult.Success).data
        assertEquals(payload.size.toLong(), completed.fileSizeBytes)
        File(completed.localFilePath).delete()
    }

    @Test
    fun `builtin engine downloads HLS m3u8 playlist segments cleanly`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = PersonalMediaStorageManager(
            libraryDir = File(context.filesDir, "test_builtin_hls_lib"),
            tempStagingDir = File(context.filesDir, "test_builtin_hls_tmp"),
            availableBytesProvider = { 10L * 1024L * 1024L * 1024L },
            totalBytesProvider = { 64L * 1024L * 1024L * 1024L },
            androidMediaProbe = { 8L to "1280x720" }
        )
        val engine = BuiltInAndroidEngine(
            context = context,
            storageManager = storage,
            media3TransformRunner = { _, _, _, _, _, _, _ ->
                Result.failure(UnsupportedOperationException("Robolectric Media3 skip"))
            }
        )
        val tsSegment = ByteArray(188 * 4) { idx -> if (idx % 188 == 0) 0x47.toByte() else (idx % 100).toByte() }

        val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val serverThread = thread {
            serverSocket.use { srv ->
                repeat(4) {
                    runCatching {
                        srv.accept().use { client ->
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine().orEmpty()
                            while (true) {
                                val h = reader.readLine() ?: break
                                if (h.isEmpty()) break
                            }
                            val out = client.getOutputStream()
                            when {
                                reqLine.contains("master.m3u8") -> {
                                    val m3u8 = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720\nmedia.m3u8\n".toByteArray()
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.write(m3u8)
                                }
                                reqLine.contains("media.m3u8") -> {
                                    val m3u8 = "#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-ENDLIST\n".toByteArray()
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.write(m3u8)
                                }
                                else -> {
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${tsSegment.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.write(tsSegment)
                                }
                            }
                            out.flush()
                        }
                    }
                }
            }
        }

        val probeRes = engine.probeDownloadUrl("http://127.0.0.1:$port/master.m3u8")
        assertTrue("Expected HLS probe success but got $probeRes", probeRes is EngineResult.Success)
        val probe = (probeRes as EngineResult.Success).data
        val plan = com.example.engine.DownloadQualityResolver.buildDownloadPlan(probe, DownloadMode.VIDEO_AUDIO, null, null)

        val dlRes = engine.startAdvancedDownload("dl_hls_1", plan)
        serverThread.join(4000)

        assertTrue("Expected HLS download success but got $dlRes", dlRes is EngineResult.Success)
        val done = (dlRes as EngineResult.Success).data
        assertEquals((tsSegment.size * 2).toLong(), done.fileSizeBytes)
        File(done.localFilePath).delete()
    }
}
