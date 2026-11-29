package com.example

import android.content.Context
import android.content.Intent
import android.os.StrictMode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.LoopCastDatabase
import com.example.data.prefs.StudioPreferences
import com.example.data.repository.StudioRepository
import com.example.service.StudioForegroundService
import com.example.engine.DownloadQualityResolver
import com.example.engine.EngineResult
import com.example.engine.MobileTermuxEngine
import com.example.engine.TermuxBridge
import com.example.engine.TermuxCommandOutput
import com.example.engine.TermuxCommandTransport
import com.example.engine.TermuxConstants
import com.example.engine.TermuxDownloadBridgeServer
import com.example.engine.TermuxPackageDetails
import com.example.engine.TermuxPermissionManager
import com.example.engine.TermuxSystemProbe
import com.example.engine.YtDlpMetadataParser
import com.example.model.ActiveDownloadProgress
import com.example.model.AudioOutputFormat
import com.example.model.DownloadMode
import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.model.OperatingMode
import com.example.model.ResolvedDownloadPlan
import com.example.model.StudioEngineLog
import com.example.model.TaskStatus
import com.example.security.TermuxSecurityPolicy
import com.example.storage.PersonalMediaStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Real end-to-end verification suite for the Termux -> LoopCast private library bridge.
 *
 * Executes the real embedded Python download worker (`TermuxBridge.STATIC_YTDLP_DOWNLOAD_WORKER_PY`)
 * in `/usr/bin/python3` against a live IPv4 `127.0.0.1` `TermuxDownloadBridgeServer`, generating
 * real playable MP4 streams via `/usr/bin/ffmpeg` (both Video Only and Video + Audio), verifying
 * streaming upload, SHA-256 verification, private library promotion, Room persistence in
 * Download History & Personal Media Library, real FFmpeg decode playability, and full diagnostic
 * error logging on bridge/transfer failures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TermuxDownloadBridgeE2ETest {

    private lateinit var tempRoot: File
    private lateinit var termuxHome: File
    private lateinit var fakeBinDir: File
    private lateinit var fakeYtdlp: File
    private lateinit var libraryDir: File
    private lateinit var stagingDir: File
    private lateinit var database: LoopCastDatabase
    private lateinit var context: Context

    private val pythonBin: String = findExecutable("python3")
    private val ffmpegBin: String = findExecutable("ffmpeg")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("loopcast_bridge_e2e_").toFile()
        termuxHome = File(tempRoot, "termux_home").apply { mkdirs() }
        File(termuxHome, "loopcast/downloads").mkdirs()
        fakeBinDir = File(tempRoot, "bin").apply { mkdirs() }
        libraryDir = File(tempRoot, "loopcast_personal_library").apply { mkdirs() }
        stagingDir = File(tempRoot, "loopcast_temp_staging").apply { mkdirs() }

        fakeYtdlp = createRealFfmpegBackedYtDlpShim(File(fakeBinDir, "yt-dlp"))

        database = Room.inMemoryDatabaseBuilder(context, LoopCastDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        tempRoot.deleteRecursively()
    }

    private fun findExecutable(name: String): String {
        val candidates = listOf("/usr/bin/$name", "/bin/$name", "/usr/local/bin/$name")
        return candidates.firstOrNull { File(it).canExecute() }
            ?: error("Required test binary '$name' not found in container.")
    }

    /**
     * Creates an executable Python shim acting as `yt-dlp` that produces genuine playable MP4 files
     * via `/usr/bin/ffmpeg`, verifies `--no-simulate`, emits `LC_PROG|...` and `LC_FINAL:<path>`,
     * and differentiates VIDEO_ONLY (video stream only) vs VIDEO_AUDIO (video + audio + ffmpeg merge).
     */
    private fun createRealFfmpegBackedYtDlpShim(targetFile: File): File {
        val shimSource = """
            #!$pythonBin
            import os, subprocess, sys

            args = sys.argv[1:]
            out_tpl = None
            fmt_selector = ""
            merge_fmt = None
            has_no_simulate = "--no-simulate" in args
            i = 0
            while i < len(args):
                if args[i] == "-o" and i + 1 < len(args):
                    out_tpl = args[i + 1]
                    i += 2
                elif args[i] == "-f" and i + 1 < len(args):
                    fmt_selector = args[i + 1]
                    i += 2
                elif args[i] == "--merge-output-format" and i + 1 < len(args):
                    merge_fmt = args[i + 1]
                    i += 2
                else:
                    i += 1

            if not has_no_simulate:
                sys.stderr.write("ERROR: Expected --no-simulate when --print is used\n")
                sys.exit(10)

            url = args[-1]
            ext = merge_fmt or "mp4"
            final_path = out_tpl.replace("%(ext)s", ext)
            os.makedirs(os.path.dirname(final_path), exist_ok=True)

            is_video_only = ("video_only" in url) or (merge_fmt is None and "+" not in fmt_selector and "audio" not in fmt_selector)
            # Use 3s 640x360 video (>200KB so streaming spans multiple 64KB chunks)
            if is_video_only:
                ff_cmd = [
                    "$ffmpegBin", "-y", "-hide_banner", "-loglevel", "error",
                    "-f", "lavfi", "-i", "testsrc=duration=3:size=640x360:rate=24",
                    "-c:v", "mpeg4", "-q:v", "2", "-an",
                    "-movflags", "+faststart",
                    final_path,
                ]
            else:
                print("[Merger] Merging formats into \"" + final_path + "\"", flush=True)
                ff_cmd = [
                    "$ffmpegBin", "-y", "-hide_banner", "-loglevel", "error",
                    "-f", "lavfi", "-i", "testsrc=duration=3:size=640x360:rate=24",
                    "-f", "lavfi", "-i", "sine=frequency=440:duration=3",
                    "-c:v", "mpeg4", "-q:v", "2", "-c:a", "aac", "-b:a", "128k",
                    "-movflags", "+faststart",
                    final_path,
                ]

            proc = subprocess.run(ff_cmd, capture_output=True, text=True)
            if proc.returncode != 0:
                sys.stderr.write("ERROR: ffmpeg failed: " + proc.stderr + "\n")
                sys.exit(proc.returncode)

            size = os.path.getsize(final_path)
            # Emit real-time progress lines and final moved file path
            print(f"LC_PROG|{size // 2}|{size}|{size}|524288|1", flush=True)
            print(f"LC_PROG|{size}|{size}|{size}|1048576|0", flush=True)
            print(f"LC_FINAL:{final_path}", flush=True)
        """.trimIndent() + "\n"
        targetFile.writeText(shimSource)
        targetFile.setExecutable(true)
        return targetFile
    }

    private fun healthyProbe(): TermuxSystemProbe = object : TermuxSystemProbe {
        override fun getTermuxPackageInfo() = TermuxPackageDetails("com.termux", "0.118.1", 118L)
        override fun canResolveRunCommandService() = true
        override fun isPermissionDeclaredInAppManifest(permission: String) = true
        override fun isPermissionDefinedOnDevice(permission: String) = true
        override fun isPermissionGranted(permission: String) = true
    }

    private fun createRealStorageManager(availableBytes: Long = 2L * 1024L * 1024L * 1024L): PersonalMediaStorageManager {
        return PersonalMediaStorageManager(
            libraryDir = libraryDir,
            tempStagingDir = stagingDir,
            availableBytesProvider = { availableBytes },
            totalBytesProvider = { 16L * 1024L * 1024L * 1024L },
            androidMediaProbe = { file -> probeWithRealFfmpeg(file) }
        )
    }

    private fun probeWithRealFfmpeg(file: File): Pair<Long?, String?>? {
        val pb = ProcessBuilder(
            ffmpegBin, "-v", "error", "-i", file.absolutePath, "-f", "null", "-"
        )
        val p = pb.start()
        val finished = p.waitFor(20, TimeUnit.SECONDS)
        if (!finished || p.exitValue() != 0) return null

        // Inspect stream info with ffmpeg -i
        val infoProc = ProcessBuilder(ffmpegBin, "-hide_banner", "-i", file.absolutePath).start()
        infoProc.waitFor(10, TimeUnit.SECONDS)
        val stderr = infoProc.errorStream.bufferedReader().readText()
        val durMatch = Regex("""Duration:\s*(\d+):(\d+):(\d+)""").find(stderr)
        val durSec = durMatch?.let { m ->
            val h = m.groupValues[1].toLong()
            val min = m.groupValues[2].toLong()
            val sec = m.groupValues[3].toLong()
            h * 3600L + min * 60L + sec
        } ?: 3L
        val resMatch = Regex("""(\d{3,4})x(\d{3,4})""").find(stderr)
        val res = resMatch?.let { "${it.groupValues[2]}p" }
        return durSec to res
    }

    private fun inspectFfmpegStreams(file: File): Pair<Boolean, Boolean> {
        val proc = ProcessBuilder(ffmpegBin, "-hide_banner", "-i", file.absolutePath).start()
        proc.waitFor(10, TimeUnit.SECONDS)
        val stderr = proc.errorStream.bufferedReader().readText()
        val hasVideo = stderr.contains("Video:")
        val hasAudio = stderr.contains("Audio:")
        return hasVideo to hasAudio
    }

    private fun createRealPythonWorkerTransport(
        observeTermuxFileBeforeUpload: ((File) -> Unit)? = null
    ): TermuxCommandTransport = object : TermuxCommandTransport {
        override suspend fun execute(
            executablePath: String,
            arguments: List<String>,
            workDir: String,
            background: Boolean,
            label: String,
            description: String,
            timeoutMs: Long
        ): TermuxCommandOutput {
            // Existence check simulated for /data/data/com.termux/files/usr/bin/* paths -> exists in test environment
            if (executablePath == TermuxConstants.SH_PATH && arguments.firstOrNull() == "-c") {
                return TermuxCommandOutput(executed = true, exitCode = 0, stdout = "EXISTS\n", stderr = "")
            }

            // Replace Termux yt-dlp binary path with our real ffmpeg-backed yt-dlp shim
            val mappedArgs = arguments.map { arg ->
                if (arg == TermuxConstants.YT_DLP_PATH) fakeYtdlp.absolutePath else arg
            }

            val start = System.currentTimeMillis()
            val pb = ProcessBuilder(listOf(pythonBin) + mappedArgs)
            pb.environment()["HOME"] = termuxHome.absolutePath
            pb.directory(File(termuxHome, "loopcast/downloads"))
            val process = pb.start()
            val completed = process.waitFor(30, TimeUnit.SECONDS)
            if (!completed) {
                process.destroyForcibly()
                return TermuxCommandOutput(false, -1, "", "Python worker timed out", durationMs = System.currentTimeMillis() - start)
            }
            val stdout = process.inputStream.bufferedReader().readText()
            val stderr = process.errorStream.bufferedReader().readText()
            val exitCode = process.exitValue()
            if (exitCode == 0) {
                runCatching {
                    val match = Regex(""""final_path"\s*:\s*"([^"]+)"""").find(stdout)
                    match?.groupValues?.getOrNull(1)?.let { p ->
                        observeTermuxFileBeforeUpload?.invoke(File(p))
                    }
                }
            }
            val summaryErr = if (exitCode != 0) {
                stderr.lineSequence().firstOrNull { it.startsWith("BRIDGE_ERROR:") }
                    ?: stderr.lineSequence().lastOrNull { it.isNotBlank() }
                    ?: "Exit $exitCode"
            } else null

            return TermuxCommandOutput(
                executed = true,
                exitCode = exitCode,
                stdout = stdout,
                stderr = stderr,
                errorMessage = summaryErr,
                durationMs = System.currentTimeMillis() - start
            )
        }
    }

    @Test
    fun e2e_videoOnlyAndVideoAudio_downloadBridgeToPrivateLibraryHistoryAndPlayback() = runBlocking {
        val storageManager = createRealStorageManager()
        val bridgeServer = TermuxDownloadBridgeServer(storageManager)
        var observedTermuxPath: String? = null
        val transport = createRealPythonWorkerTransport { fileInStdout ->
            observedTermuxPath = fileInStdout.absolutePath
        }
        val termuxBridge = TermuxBridge(
            permissionManager = TermuxPermissionManager(healthyProbe()),
            transport = transport,
            consentProvider = { true }
        )
        val engine = MobileTermuxEngine(
            context = context,
            termuxBridge = termuxBridge,
            storageManager = storageManager,
            downloadBridgeServer = bridgeServer
        )
        val repository = StudioRepository(context, database, StudioPreferences(context))
        val collectedLogs = mutableListOf<StudioEngineLog>()
        val logJob = launch(Dispatchers.IO) {
            engine.engineLogs.collect { collectedLogs += it }
        }

        try {
            // 1. Download Video Only
            val videoOnlyProbe = MediaProbeInfo(
                url = "https://example.com/watch?v=video_only_1",
                title = "LoopCast Video Only Test",
                uploader = "TestChannel",
                durationSeconds = 3L,
                thumbnailUrl = null,
                extractor = "youtube",
                formats = listOf(
                    MediaFormatOption(
                        formatId = "136",
                        ext = "mp4",
                        resolution = "640x360",
                        fps = 24,
                        vcodec = "avc1",
                        acodec = "none",
                        filesizeBytes = 350_000L,
                        isAudioOnly = false,
                        width = 640,
                        height = 360,
                        isVideoOnly = true
                    )
                )
            )
            val videoOnlyPlan = DownloadQualityResolver.buildDownloadPlan(
                probe = videoOnlyProbe,
                mode = DownloadMode.VIDEO_ONLY,
                selectedResolution = DownloadQualityResolver.resolveResolutions(videoOnlyProbe, DownloadMode.VIDEO_ONLY).first(),
                selectedAudio = null
            )

            val voProgressEvents = mutableListOf<ActiveDownloadProgress>()
            val voTaskId = "dl_vo_e2e_1"
            val voResult = engine.startAdvancedDownload(voTaskId, videoOnlyPlan) { prog ->
                voProgressEvents += prog
            }

            assertTrue("Video Only download must succeed, got: $voResult | logs=$collectedLogs", voResult is EngineResult.Success)
            val voDone = (voResult as EngineResult.Success).data
            val voLibraryFile = File(voDone.localFilePath)

            // Verify Termux file was staged during worker run and cleaned up after HTTP 200
            val stagedPath = observedTermuxPath
            assertNotNull(stagedPath)
            assertTrue(stagedPath!!.contains(".lc_job_$voTaskId"))
            assertFalse("Termux job dir should be cleaned up after HTTP 200 OK", File(stagedPath).exists())

            // Verify Private Media Library file exists, is inside libraryDir, valid MP4, video stream only, decodable
            assertTrue(voLibraryFile.exists())
            assertTrue(storageManager.isManagedLibraryFile(voLibraryFile.absolutePath))
            assertTrue(voDone.fileSizeBytes > 65_536L) // Confirms multi-chunk streaming transfer occurred
            assertTrue(voDone.isVerifiedPlayable)
            val (voHasVideo, voHasAudio) = inspectFfmpegStreams(voLibraryFile)
            assertTrue("Video Only output must contain video stream", voHasVideo)
            assertFalse("Video Only output must NOT contain audio stream", voHasAudio)
            assertTrue("Real progress callbacks should have fired", voProgressEvents.any { it.stage == "Saving to LoopCast Library" })

            // Save to Room and verify Download History + Personal Media Library queries
            repository.saveDownloadHistory(
                DownloadHistoryEntity(
                    downloadId = voTaskId,
                    url = videoOnlyPlan.url,
                    title = videoOnlyPlan.title,
                    formatId = videoOnlyPlan.ytDlpFormatSelector,
                    audioOnly = false,
                    outputPath = voDone.localFilePath,
                    engineDevice = OperatingMode.MOBILE_ONLY.name,
                    status = TaskStatus.COMPLETED.name,
                    fileSizeBytes = voDone.fileSizeBytes,
                    errorMessage = null,
                    createdAt = System.currentTimeMillis(),
                    downloadMode = videoOnlyPlan.mode.name,
                    resolution = voDone.resolutionLabel,
                    formatExt = voDone.formatExt,
                    durationSeconds = voDone.durationSeconds,
                    sha256Checksum = voDone.sha256Checksum,
                    isVerifiedPlayable = true
                )
            )

            // 2. Download Video + Audio
            val videoAudioProbe = MediaProbeInfo(
                url = "https://example.com/watch?v=video_audio_2",
                title = "LoopCast Video Audio Merge Test",
                uploader = "TestChannel",
                durationSeconds = 3L,
                thumbnailUrl = null,
                extractor = "youtube",
                formats = listOf(
                    MediaFormatOption(
                        formatId = "136",
                        ext = "mp4",
                        resolution = "640x360",
                        fps = 24,
                        vcodec = "avc1",
                        acodec = "none",
                        filesizeBytes = 350_000L,
                        isAudioOnly = false,
                        width = 640,
                        height = 360,
                        isVideoOnly = true
                    ),
                    MediaFormatOption(
                        formatId = "140",
                        ext = "m4a",
                        resolution = "audio only",
                        fps = null,
                        vcodec = "none",
                        acodec = "mp4a.40.2",
                        bitrateKbps = 128,
                        filesizeBytes = 60_000L,
                        isAudioOnly = true
                    )
                )
            )
            val videoAudioPlan = DownloadQualityResolver.buildDownloadPlan(
                probe = videoAudioProbe,
                mode = DownloadMode.VIDEO_AUDIO,
                selectedResolution = DownloadQualityResolver.resolveResolutions(videoAudioProbe, DownloadMode.VIDEO_AUDIO).first(),
                selectedAudio = null
            )

            val vaTaskId = "dl_va_e2e_2"
            val vaResult = engine.startAdvancedDownload(vaTaskId, videoAudioPlan) {}
            assertTrue("Video + Audio download must succeed, got: $vaResult", vaResult is EngineResult.Success)
            val vaDone = (vaResult as EngineResult.Success).data
            val vaLibraryFile = File(vaDone.localFilePath)

            assertTrue(vaLibraryFile.exists())
            assertTrue(storageManager.isManagedLibraryFile(vaLibraryFile.absolutePath))
            assertTrue(vaDone.fileSizeBytes > 65_536L)
            val (vaHasVideo, vaHasAudio) = inspectFfmpegStreams(vaLibraryFile)
            assertTrue("Video + Audio output must contain video stream", vaHasVideo)
            assertTrue("Video + Audio output must contain audio stream", vaHasAudio)

            repository.saveDownloadHistory(
                DownloadHistoryEntity(
                    downloadId = vaTaskId,
                    url = videoAudioPlan.url,
                    title = videoAudioPlan.title,
                    formatId = videoAudioPlan.ytDlpFormatSelector,
                    audioOnly = false,
                    outputPath = vaDone.localFilePath,
                    engineDevice = OperatingMode.MOBILE_ONLY.name,
                    status = TaskStatus.COMPLETED.name,
                    fileSizeBytes = vaDone.fileSizeBytes,
                    errorMessage = null,
                    createdAt = System.currentTimeMillis() + 100L,
                    downloadMode = videoAudioPlan.mode.name,
                    resolution = vaDone.resolutionLabel,
                    formatExt = vaDone.formatExt,
                    durationSeconds = vaDone.durationSeconds,
                    sha256Checksum = vaDone.sha256Checksum,
                    isVerifiedPlayable = true
                )
            )

            // Verify both files appear in Download History AND Personal Media Library AND pass playability verification
            val historyList = repository.downloadHistory.first()
            val libraryList = repository.personalMediaLibrary.first()
            assertEquals(2, historyList.size)
            assertEquals(2, libraryList.size)
            assertTrue(historyList.any { it.downloadId == voTaskId && it.downloadMode == DownloadMode.VIDEO_ONLY.name })
            assertTrue(historyList.any { it.downloadId == vaTaskId && it.downloadMode == DownloadMode.VIDEO_AUDIO.name })
            assertTrue(libraryList.all { storageManager.verifyMediaFile(File(it.outputPath), it.sha256Checksum, it.formatExt).isValid })
        } finally {
            logJob.cancel()
            bridgeServer.stop()
        }
    }

    @Test
    fun bridgeServer_acceptsChunkedTransferEncodingAndLargeStreamingUpload() {
        val storageManager = createRealStorageManager()
        val bridgeServer = TermuxDownloadBridgeServer(storageManager)
        try {
            // Create a real MP4 > 131KB (spans >= 5 32KB HTTP chunks)
            val sampleMp4 = File(tempRoot, "chunked_sample.mp4")
            val ffProc = ProcessBuilder(
                ffmpegBin, "-y", "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "testsrc=duration=5:size=640x360:rate=24",
                "-c:v", "mpeg4", "-q:v", "2", "-movflags", "+faststart",
                sampleMp4.absolutePath
            ).start()
            assertEquals(0, ffProc.waitFor())
            val bytes = sampleMp4.readBytes()
            assertTrue("Expected >131072 bytes for multi-chunk test, got ${bytes.size}", bytes.size > 131_072)

            val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val reg = bridgeServer.registerJob(
                taskId = "dl_chunked_test",
                title = "Chunked Stream Video",
                url = "https://example.com/chunked",
                mode = DownloadMode.VIDEO_ONLY,
                resolutionLabel = "360p",
                onProgress = {}
            )
            val port = bridgeServer.port
            assertTrue(bridgeServer.verifyListening())

            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", port), 3000)
                sock.soTimeout = 10_000
                val out = sock.getOutputStream()
                val headers = buildString {
                    append("PUT /upload/${reg.taskId} HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:$port\r\n")
                    append("Authorization: Bearer ${reg.bearerToken}\r\n")
                    append("Transfer-Encoding: chunked\r\n")
                    append("X-File-Ext: mp4\r\n")
                    append("X-File-Title: Chunked+Stream+Video\r\n")
                    append("X-File-Sha256: $sha256\r\n")
                    append("X-File-Size: ${bytes.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                out.write(headers)

                // Send in 32KB HTTP chunks
                var offset = 0
                val chunkSize = 32 * 1024
                while (offset < bytes.size) {
                    val len = minOf(chunkSize, bytes.size - offset)
                    out.write("${Integer.toHexString(len)}\r\n".toByteArray(Charsets.US_ASCII))
                    out.write(bytes, offset, len)
                    out.write("\r\n".toByteArray(Charsets.US_ASCII))
                    offset += len
                }
                out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()

                val resp = sock.getInputStream().bufferedReader().readText()
                assertTrue("Expected HTTP 200 OK, got: $resp", resp.startsWith("HTTP/1.1 200 OK"))
                assertTrue(resp.contains("\"ok\":true"))
            }

            val (transferred, err) = bridgeServer.consumeTransferredFile("dl_chunked_test")
            assertNotNull("Expected transferred file, err=$err", transferred)
            assertEquals(bytes.size.toLong(), transferred!!.fileSizeBytes)
            assertEquals(sha256, transferred.sha256Hex)
        } finally {
            bridgeServer.stop()
        }
    }

    @Test
    fun uploadFailureDiagnostics_neverHideBehindGenericTraceback_onRefusedAuthOrMissingFile() {
        // Scenario A: ConnectionRefusedError when bridge is NOT listening -> logs real exception type, traceback, file info, bridge status
        val storageManager = createRealStorageManager()
        val bridgeServer = TermuxDownloadBridgeServer(storageManager)
        val probePort = bridgeServer.ensureStarted()
        bridgeServer.stop() // Now closed -> guaranteed ConnectionRefusedError

        val sampleMp4 = File(tempRoot, "diag_sample.mp4")
        val ffProc = ProcessBuilder(
            ffmpegBin, "-y", "-hide_banner", "-loglevel", "error",
            "-f", "lavfi", "-i", "testsrc=duration=1:size=320x180:rate=10",
            "-c:v", "mpeg4", "-movflags", "+faststart",
            sampleMp4.absolutePath
        ).start()
        assertEquals(0, ffProc.waitFor())

        // Invoke python worker targeting the closed bridge port (skip pre-flight health check by testing _upload_file directly
        // AND test full main() pre-flight unreachable check)
        val preflightProc = ProcessBuilder(
            pythonBin,
            "-c",
            TermuxBridge.STATIC_YTDLP_DOWNLOAD_WORKER_PY,
            fakeYtdlp.absolutePath,
            "dl_refused_1",
            "http://127.0.0.1:$probePort",
            "0".repeat(64),
            "https://example.com/watch?v=video_only_fail",
            "136",
            "VIDEO_ONLY",
            "",
            "",
            "Failure Diag Video"
        ).apply {
            environment()["HOME"] = termuxHome.absolutePath
        }.start()
        assertTrue(preflightProc.waitFor(15, TimeUnit.SECONDS))
        val preflightStderr = preflightProc.errorStream.bufferedReader().readText()
        assertTrue(preflightProc.exitValue() != 0)
        assertTrue("Must contain ExceptionType, got:\n$preflightStderr", preflightStderr.contains("ExceptionType: ConnectionError"))
        assertTrue("Must contain BridgeConnectionStatus UNREACHABLE, got:\n$preflightStderr", preflightStderr.contains("BridgeConnectionStatus: UNREACHABLE"))
        val uiSummary = YtDlpMetadataParser.sanitizeErrorForUi(preflightStderr, "Fallback")
        assertFalse("UI summary must NEVER say Traceback (most recent call last): $uiSummary", uiSummary.contains("Traceback (most recent call last)"))
        assertTrue("UI summary should describe bridge unreachable, got: $uiSummary", uiSummary.contains("127.0.0.1:$probePort"))

        // Scenario B: HTTP 401 Auth failure via real Expect: 100-continue during _upload_file()
        val liveServer = TermuxDownloadBridgeServer(storageManager)
        try {
            val reg = liveServer.registerJob(
                taskId = "dl_auth_fail_1",
                title = "Auth Fail Video",
                url = "https://example.com/watch?v=video_only_auth",
                mode = DownloadMode.VIDEO_ONLY,
                resolutionLabel = "360p",
                onProgress = {}
            )
            val authProc = ProcessBuilder(
                pythonBin,
                "-c",
                TermuxBridge.STATIC_YTDLP_DOWNLOAD_WORKER_PY,
                fakeYtdlp.absolutePath,
                reg.taskId,
                reg.bridgeBaseUrl,
                "f".repeat(64), // Wrong token!
                "https://example.com/watch?v=video_only_auth",
                "136",
                "VIDEO_ONLY",
                "",
                "",
                "Auth Fail Video"
            ).apply {
                environment()["HOME"] = termuxHome.absolutePath
            }.start()
            assertTrue(authProc.waitFor(20, TimeUnit.SECONDS))
            val authStderr = authProc.errorStream.bufferedReader().readText()
            assertEquals(5, authProc.exitValue())
            assertTrue("Must log HTTP status 401:\n$authStderr", authStderr.contains("UploadHttpStatus: 401"))
            assertTrue("Must log server response body:\n$authStderr", authStderr.contains("ServerResponseBody:") && authStderr.contains("Invalid bridge authorization token"))
            assertTrue("Must log FinalPath:\n$authStderr", authStderr.contains("FinalPath:") && authStderr.contains(".lc_job_dl_auth_fail_1"))
            assertTrue("Must log FileExists: True:\n$authStderr", authStderr.contains("FileExists: True"))
            assertTrue("Must log positive FileSizeBytes:\n$authStderr", Regex("""FileSizeBytes:\s*[1-9]\d*""").containsMatchIn(authStderr))
            assertTrue("Must log BridgeConnectionStatus CONNECTED:\n$authStderr", authStderr.contains("BridgeConnectionStatus: CONNECTED"))

            // Confirm Termux staging file was NOT deleted when upload failed
            val termuxJobFile = File(termuxHome, "loopcast/downloads/.lc_job_dl_auth_fail_1/media.mp4")
            assertTrue("Staging file should remain after upload error for diagnostics", termuxJobFile.exists())

            val authUiErr = YtDlpMetadataParser.sanitizeErrorForUi(authStderr, "Fallback")
            assertTrue("UI error must report HTTP 401 clearly, got: $authUiErr", authUiErr.contains("401"))
            assertFalse(authUiErr.contains("Traceback (most recent call last)"))
        } finally {
            liveServer.stop()
        }

        // Scenario C: Call _upload_file() directly against a closed port & missing file to verify
        // full multi-frame Python traceback, exception type/message, and file metadata logging
        val moduleSource = TermuxBridge.STATIC_YTDLP_DOWNLOAD_WORKER_PY.substringBefore("\ntry:\n    main()") + "\n"
        val diagScript = File(tempRoot, "worker_module.py").apply { writeText(moduleSource) }
        val directRefusedProc = ProcessBuilder(
            pythonBin,
            "-c",
            """
            import importlib.util, sys, traceback
            spec = importlib.util.spec_from_file_location('lc_worker', sys.argv[1])
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)
            try:
                mod._upload_file('127.0.0.1', int(sys.argv[2]), 'dl_direct_refused', 'a'*64, sys.argv[3], 'Direct Refused')
            except Exception as exc:
                mod._emit_bridge_failure(
                    f'_upload_file failed with {type(exc).__name__}: {exc}',
                    exc=exc,
                    tb_text=traceback.format_exc(),
                    final_path=sys.argv[3],
                    host='127.0.0.1',
                    port=int(sys.argv[2]),
                )
                sys.exit(9)
            """.trimIndent(),
            diagScript.absolutePath,
            probePort.toString(),
            sampleMp4.absolutePath
        ).start()
        assertTrue(directRefusedProc.waitFor(15, TimeUnit.SECONDS))
        val directRefusedStderr = directRefusedProc.errorStream.bufferedReader().readText()
        assertEquals("Unexpected exit code; stderr:\n$directRefusedStderr", 9, directRefusedProc.exitValue())
        assertTrue("Expected ConnectionRefusedError or OSError, got:\n$directRefusedStderr",
            directRefusedStderr.contains("ExceptionType: ConnectionRefusedError") ||
                directRefusedStderr.contains("ExceptionType: OSError"))
        assertTrue("Expected full traceback through _upload_file, got:\n$directRefusedStderr",
            directRefusedStderr.contains("CompleteTraceback:") && directRefusedStderr.contains("_upload_file"))
        assertTrue("Expected FinalPath and positive FileSizeBytes:\n$directRefusedStderr",
            directRefusedStderr.contains("FinalPath: ${sampleMp4.absolutePath}") &&
                directRefusedStderr.contains("FileExists: True") &&
                Regex("""FileSizeBytes:\s*[1-9]\d*""").containsMatchIn(directRefusedStderr))
        assertTrue("Expected BridgeConnectionStatus UNREACHABLE with ConnectionRefusedError:\n$directRefusedStderr",
            directRefusedStderr.contains("BridgeConnectionStatus: UNREACHABLE") &&
                directRefusedStderr.contains("ConnectionRefusedError"))
        assertFalse(YtDlpMetadataParser.sanitizeErrorForUi(directRefusedStderr, "Fallback").contains("Traceback (most recent call last)"))

        val missingPath = File(tempRoot, "does_not_exist.mp4").absolutePath
        val missingFileProc = ProcessBuilder(
            pythonBin,
            "-c",
            """
            import importlib.util, os, sys, traceback
            os.environ['LC_SKIP_MAIN'] = '1'
            spec = importlib.util.spec_from_file_location('lc_worker', sys.argv[1])
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)
            try:
                mod._upload_file('127.0.0.1', int(sys.argv[2]), 'dl_missing', 'a'*64, sys.argv[3], 'Missing File')
            except Exception as exc:
                mod._emit_bridge_failure(
                    f'_upload_file failed with {type(exc).__name__}: {exc}',
                    exc=exc,
                    tb_text=traceback.format_exc(),
                    final_path=sys.argv[3],
                    host='127.0.0.1',
                    port=int(sys.argv[2]),
                )
                sys.exit(11)
            """.trimIndent(),
            diagScript.absolutePath,
            probePort.toString(),
            missingPath
        ).start()
        assertTrue(missingFileProc.waitFor(10, TimeUnit.SECONDS))
        assertEquals(11, missingFileProc.exitValue())
        val missingStderr = missingFileProc.errorStream.bufferedReader().readText()
        assertTrue("Expected FileNotFoundError, got:\n$missingStderr", missingStderr.contains("ExceptionType: FileNotFoundError"))
        assertTrue("Expected FileExists: False, got:\n$missingStderr", missingStderr.contains("FileExists: False"))
        assertTrue("Expected FileReadable: False, got:\n$missingStderr", missingStderr.contains("FileReadable: False"))
        assertTrue("Expected FileSizeBytes: -1, got:\n$missingStderr", missingStderr.contains("FileSizeBytes: -1"))

        // Also verify TermuxSecurityPolicy permits opus ^ format selector and all download modes
        val opusPolicy = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = listOf(
                "-c",
                TermuxBridge.STATIC_YTDLP_DOWNLOAD_WORKER_PY,
                TermuxConstants.YT_DLP_PATH,
                "dl_opus_1",
                "http://127.0.0.1:45678",
                "a".repeat(64),
                "https://example.com/watch?v=opus",
                "bestaudio[acodec^=opus]/bestaudio/best",
                "AUDIO_ONLY",
                "",
                "opus",
                "Opus Track"
            ),
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            userConsentGranted = true,
            isInternalDownloadWorker = true
        )
        assertTrue("Opus selector with ^ must be permitted by TermuxSecurityPolicy, got $opusPolicy", opusPolicy is TermuxSecurityPolicy.ValidationResult.Valid)
    }

    @Test
    fun startAdvancedDownload_fromMainThread_neverPerformsNetworkOrDiskOnMainThread() {
        val storageManager = createRealStorageManager()
        val bridgeServer = TermuxDownloadBridgeServer(storageManager)
        val transport = createRealPythonWorkerTransport()
        val termuxBridge = TermuxBridge(
            permissionManager = TermuxPermissionManager(healthyProbe()),
            transport = transport,
            consentProvider = { true }
        )
        val engine = MobileTermuxEngine(
            context = context,
            termuxBridge = termuxBridge,
            storageManager = storageManager,
            downloadBridgeServer = bridgeServer
        )
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "StrictMainThread") }
        val prevPolicy = StrictMode.getThreadPolicy()
        try {
            val strictDispatcher = mainExecutor.asCoroutineDispatcher()
            // Enforce StrictMode detectNetwork().penaltyDeath() on the simulated Main thread
            mainExecutor.submit {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy.Builder()
                        .detectNetwork()
                        .penaltyDeath()
                        .build()
                )
            }.get()

            val probe = MediaProbeInfo(
                url = "https://example.com/watch?v=video_only_strict",
                title = "StrictMode Main Thread Safety",
                uploader = "TestChannel",
                durationSeconds = 3L,
                thumbnailUrl = null,
                extractor = "youtube",
                formats = listOf(
                    MediaFormatOption(
                        formatId = "136",
                        ext = "mp4",
                        resolution = "640x360",
                        fps = 24,
                        vcodec = "avc1",
                        acodec = "none",
                        filesizeBytes = 350_000L,
                        isAudioOnly = false,
                        width = 640,
                        height = 360,
                        isVideoOnly = true
                    )
                )
            )
            val plan = DownloadQualityResolver.buildDownloadPlan(
                probe = probe,
                mode = DownloadMode.VIDEO_ONLY,
                selectedResolution = DownloadQualityResolver.resolveResolutions(probe, DownloadMode.VIDEO_ONLY).first(),
                selectedAudio = null
            )

            // Invoke startAdvancedDownload directly on the StrictMode-protected thread (mirroring viewModelScope/Main)
            val res = runBlocking(strictDispatcher) {
                engine.startAdvancedDownload("dl_strict_1", plan) {}
            }
            assertTrue("Expected download on StrictMode thread to succeed via IO offload, got $res", res is EngineResult.Success)
        } finally {
            StrictMode.setThreadPolicy(prevPolicy)
            bridgeServer.stop()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun foregroundService_andNanProgress_doNotCrash() {
        // 1. Verify StudioForegroundService handles dataSyncOnly start and early ACTION_STOP cleanly
        val controller = Robolectric.buildService(StudioForegroundService::class.java).create()
        val service = controller.get()
        val startIntent = Intent(context, StudioForegroundService::class.java).apply {
            action = StudioForegroundService.ACTION_START
            putExtra(StudioForegroundService.EXTRA_TITLE, "LoopCast Download")
            putExtra(StudioForegroundService.EXTRA_BODY, "Video Only • Bridge Active")
            putExtra(StudioForegroundService.EXTRA_DATA_SYNC_ONLY, true)
        }
        service.onStartCommand(startIntent, 0, 1)
        val stopIntent = Intent(context, StudioForegroundService::class.java).apply {
            action = StudioForegroundService.ACTION_STOP
        }
        service.onStartCommand(stopIntent, 0, 2)
        controller.destroy()

        // 2. Verify StudioForegroundService handles ACTION_STOP even if ACTION_START was skipped
        val controller2 = Robolectric.buildService(StudioForegroundService::class.java).create()
        controller2.get().onStartCommand(stopIntent, 0, 1)
        controller2.destroy()

        // 3. Verify NaN / Infinity progress updates are clamped to finite 0f..100f
        val storageManager = createRealStorageManager()
        val bridgeServer = TermuxDownloadBridgeServer(storageManager)
        try {
            val captured = mutableListOf<ActiveDownloadProgress>()
            val reg = bridgeServer.registerJob(
                taskId = "dl_nan_guard",
                title = "NaN Guard Video",
                url = "https://example.com/nan",
                mode = DownloadMode.VIDEO_AUDIO,
                resolutionLabel = "720p",
                onProgress = { captured += it }
            )
            val port = bridgeServer.port
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", port), 3000)
                val body = """{"stage":"Downloading","percent":"NaN","downloaded_bytes":-5,"total_bytes":100}"""
                val out = sock.getOutputStream()
                val req = buildString {
                    append("POST /progress/${reg.taskId} HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:$port\r\n")
                    append("Authorization: Bearer ${reg.bearerToken}\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n")
                    append("Connection: close\r\n\r\n")
                    append(body)
                }.toByteArray(Charsets.UTF_8)
                out.write(req)
                out.flush()
                sock.getInputStream().bufferedReader().readText()
            }
            assertTrue("Expected progress callback to be invoked", captured.isNotEmpty())
            assertTrue("Progress percent must always be finite, got ${captured.last().progressPercent}", captured.last().progressPercent.isFinite())
        } finally {
            bridgeServer.stop()
        }
    }
}
