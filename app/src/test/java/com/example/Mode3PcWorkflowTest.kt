package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.engine.EngineResult
import com.example.engine.PcApiClient
import com.example.engine.PcInstallerHttpServer
import com.example.engine.RemotePcEngine
import com.example.model.PairApprovalState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Mode3PcWorkflowTest {

    @Test
    fun `pc installer server serves html zip scripts and enforces 6 digit pin`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = PcInstallerHttpServer(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val status = server.start(scope, preferredPort = 0, bindHostOverride = "127.0.0.1")
            assertTrue(status.running)
            assertEquals(6, status.sessionPin.length)

            // Health check succeeds without PIN
            val healthConn = (URL("http://127.0.0.1:${status.port}/health").openConnection() as HttpURLConnection)
            assertEquals(200, healthConn.responseCode)

            // Wrong PIN is rejected with 401
            val badConn = (URL("http://127.0.0.1:${status.port}/loopcast-pc-server.zip?pin=000000").openConnection() as HttpURLConnection)
            assertEquals(401, badConn.responseCode)

            // Valid PIN serves complete pc-server zip archive
            val zipConn = (URL(status.downloadZipUrl).openConnection() as HttpURLConnection)
            assertEquals(200, zipConn.responseCode)
            val zipBytes = zipConn.inputStream.readBytes()
            val entryNames = mutableSetOf<String>()
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    entryNames += entry.name
                    entry = zis.nextEntry
                }
            }
            assertTrue(entryNames.contains("pc-server/run_server.py"))
            assertTrue(entryNames.contains("pc-server/loopcast_server/main.py"))
            assertTrue(entryNames.contains("pc-server/loopcast_server/ytdlp_engine.py"))
            assertTrue(entryNames.contains("pc-server/install_linux_mac.sh"))
            assertTrue(entryNames.contains("pc-server/install_windows.ps1"))
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun `remote pc engine parses download_progress websocket events with byte speed and eta`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = RemotePcEngine(PcApiClient(context))

        val wsPayload = JSONObject().apply {
            put("type", "download_progress")
            put(
                "data",
                JSONObject().apply {
                    put("task_id", "dl_pc_99")
                    put("status", "RUNNING")
                    put("stage", "FFmpeg merging video + audio")
                    put("progress_percent", 95.0)
                    put("downloaded_bytes", 9500000L)
                    put("total_bytes", 10000000L)
                    put("speed_bps", 2500000L)
                    put("eta_sec", 2L)
                    put("relative_path", "downloads/video.mp4")
                }
            )
        }.toString()

        val parsed = RemotePcEngine.parseRemoteDownloadEvent(JSONObject(wsPayload).getJSONObject("data"))
        assertNotNull(parsed)
        assertEquals("dl_pc_99", parsed!!.taskId)
        assertEquals("FFmpeg merging video + audio", parsed.stage)
        assertEquals(9500000L, parsed.downloadedBytes)
        assertEquals(10000000L, parsed.totalBytes)
        assertEquals(2500000L, parsed.speedBytesPerSec)
        assertEquals(2L, parsed.etaSeconds)

        val emittedDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3000) { engine.downloadEvents.first() }
        }
        engine.handleWsEvent(wsPayload)
        val emitted = emittedDeferred.await()
        assertEquals("dl_pc_99", emitted.taskId)
        assertEquals("downloads/video.mp4", emitted.relativePath)
    }

    @Test
    fun `remote pc pairing polls approval status until PC approves`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = RemotePcEngine(PcApiClient(context))

        val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        var statusCallCount = 0
        val serverThread = thread(isDaemon = true) {
            runCatching {
                serverSocket.use { srv ->
                    repeat(3) {
                        srv.accept().use { client ->
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine().orEmpty()
                            var contentLength = 0
                            while (true) {
                                val h = reader.readLine() ?: break
                                if (h.isEmpty()) break
                                if (h.lowercase().startsWith("content-length:")) {
                                    contentLength = h.substringAfter(":").trim().toIntOrNull() ?: 0
                                }
                            }
                            if (contentLength > 0) {
                                val buf = CharArray(contentLength)
                                var totalRead = 0
                                while (totalRead < contentLength) {
                                    val n = reader.read(buf, totalRead, contentLength - totalRead)
                                    if (n <= 0) break
                                    totalRead += n
                                }
                            }
                            val jsonBody = when {
                                reqLine.contains("/api/v1/auth/pair/status/") -> {
                                    statusCallCount++
                                    if (statusCallCount == 1) {
                                        """{"request_id":"req_abc","status":"PENDING_APPROVAL","message":"Waiting for PC approval"}"""
                                    } else {
                                        """{"request_id":"req_abc","status":"APPROVED","token":"pc_tok_999","pc_id":"pc_1","hostname":"StudioPC","port":$port,"message":"Approved by StudioPC"}"""
                                    }
                                }
                                reqLine.contains("/api/v1/auth/pair") -> {
                                    """{"token":"","pc_id":"pc_1","hostname":"StudioPC","port":$port,"status":"PENDING_APPROVAL","request_id":"req_abc","message":"Approve on PC dashboard"}"""
                                }
                                else -> """{"detail":"not found"}"""
                            }
                            val payload = jsonBody.toByteArray(Charsets.UTF_8)
                            val resp = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${payload.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            client.getOutputStream().apply {
                                write(resp.toByteArray())
                                write(payload)
                                flush()
                            }
                            runCatching { client.shutdownOutput() }
                        }
                    }
                }
            }
        }

        val res = try {
            engine.pairWithPc(
                host = "127.0.0.1",
                port = port,
                useTls = false,
                pairingCode = "654321",
                deviceId = "dev_test_1"
            )
        } finally {
            runCatching { serverSocket.close() }
        }
        serverThread.join(10_000)

        assertTrue("Expected approved pair result but got $res", res is EngineResult.Success)
        val pairDto = (res as EngineResult.Success).data
        assertEquals("pc_tok_999", pairDto.token)
        assertEquals(PairApprovalState.APPROVED, engine.pairingApprovalState.value)
        assertFalse(engine.pcStatus.value.lastError?.isNotBlank() == true)
    }
}
