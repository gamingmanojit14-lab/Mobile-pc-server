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
    fun `builtin engine initializes isolated workspace and supports update and repair without termux`() = runBlocking {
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
    fun `builtin engine downloads real bytes reports byte speed progress and promotes into library`() = runBlocking {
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
                    val out = client.getOutputStream()
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: video/mp4\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(header.toByteArray())
                    out.write(payload)
                    out.flush()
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
    fun `builtin engine cancels active download cleanly`() = runBlocking {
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
}
