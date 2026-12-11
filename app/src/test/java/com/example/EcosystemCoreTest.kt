package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.ecosystem.AudioDspProcessor
import com.example.ecosystem.BuiltInLiveBroadcastComposer
import com.example.ecosystem.CameraChannelState
import com.example.ecosystem.CapabilityDetector
import com.example.ecosystem.EcosystemEvent
import com.example.ecosystem.EcosystemEventBus
import com.example.ecosystem.FacecamPosition
import com.example.ecosystem.GamingCaptureConfig
import com.example.ecosystem.GamingCaptureManager
import com.example.ecosystem.HeadphoneMonitorEngine
import com.example.ecosystem.HeadphoneOutputType
import com.example.ecosystem.InputConnectionStatus
import com.example.ecosystem.InputSource
import com.example.ecosystem.InputSourceType
import com.example.ecosystem.LocalSelfSignedTls
import com.example.ecosystem.MicDspConfig
import com.example.ecosystem.NoiseSuppressionLevel
import com.example.ecosystem.ProAudioChannelType
import com.example.ecosystem.ProAudioMixerEngine
import com.example.ecosystem.SceneLayoutType
import com.example.ecosystem.ScenePreset
import com.example.ecosystem.StudioEcosystemManager
import com.example.ecosystem.UnifiedInputRegistry
import com.example.ecosystem.UsbDeviceManager
import com.example.ecosystem.WirelessApprovalState
import com.example.ecosystem.WirelessCameraServer
import com.example.engine.PcApiClient
import com.example.model.OperatingMode
import com.example.model.PcServerStatus
import com.example.model.SystemHealthMetrics
import com.example.model.WatermarkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EcosystemCoreTest {

    @Test
    fun `unified input registry scopes sources cleanly by operating mode`() {
        val bus = EcosystemEventBus()
        val registry = UnifiedInputRegistry(bus)

        registry.registerOrUpdate(
            InputSource(
                sourceId = "cam_back",
                name = "Back Camera",
                type = InputSourceType.INTERNAL_CAMERA,
                ownerMode = OperatingMode.BUILT_IN_ANDROID,
                connectionStatus = InputConnectionStatus.AVAILABLE
            )
        )
        registry.registerOrUpdate(
            InputSource(
                sourceId = "termux_mic",
                name = "Termux Mic",
                type = InputSourceType.BUILT_IN_MIC,
                ownerMode = OperatingMode.MOBILE_ONLY,
                connectionStatus = InputConnectionStatus.CONNECTED
            )
        )
        registry.registerOrUpdate(
            InputSource(
                sourceId = "pc_cam_0",
                name = "PC Webcam",
                type = InputSourceType.USB_CAMERA,
                ownerMode = OperatingMode.MOBILE_PLUS_PC,
                connectionStatus = InputConnectionStatus.CONNECTED
            )
        )

        assertEquals(1, registry.cameraSources(OperatingMode.BUILT_IN_ANDROID).size)
        assertEquals(1, registry.audioSources(OperatingMode.MOBILE_ONLY).size)
        assertEquals(1, registry.cameraSources(OperatingMode.MOBILE_PLUS_PC).size)

        registry.clearAllForOwner(OperatingMode.BUILT_IN_ANDROID)
        assertTrue(registry.listByMode(OperatingMode.BUILT_IN_ANDROID).isEmpty())
        assertEquals(1, registry.listByMode(OperatingMode.MOBILE_ONLY).size)
        assertEquals(1, registry.listByMode(OperatingMode.MOBILE_PLUS_PC).size)
    }

    @Test
    fun `capability detector dynamically scales camera concurrency for built-in and pc modes`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val detector = CapabilityDetector(app)

        val mobileProfile = detector.inspectForMode(OperatingMode.BUILT_IN_ANDROID)
        assertTrue(mobileProfile.maxConcurrentCameras >= 2)
        assertTrue(mobileProfile.cpuCores >= 1)
        assertTrue(mobileProfile.ramTotalMb >= 512L)

        val disconnectedPc = detector.inspectForMode(
            OperatingMode.MOBILE_PLUS_PC,
            PcServerStatus(connected = false),
            SystemHealthMetrics(deviceType = OperatingMode.MOBILE_PLUS_PC, ramTotalMb = 16384L)
        )
        assertEquals(0, disconnectedPc.maxConcurrentCameras)

        val highEndPc = detector.inspectForMode(
            OperatingMode.MOBILE_PLUS_PC,
            PcServerStatus(
                connected = true,
                hostname = "StudioRig",
                availableEncoders = listOf("h264_nvenc", "libx264")
            ),
            SystemHealthMetrics(deviceType = OperatingMode.MOBILE_PLUS_PC, ramTotalMb = 32768L)
        )
        assertEquals(12, highEndPc.maxConcurrentCameras)
        assertEquals("1920x1080", highEndPc.recommendedVideoResolution)
    }

    @Test
    fun `strict Only PC mode stops local Android wireless server and clears local input sources`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pcClient = PcApiClient(app)
        val ecosystem = StudioEcosystemManager(app, pcClient) { _, _ -> }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            ecosystem.onModeChanged(OperatingMode.BUILT_IN_ANDROID, scope)
            val status = ecosystem.wirelessCameraServer.start(
                scope = scope,
                hostMode = OperatingMode.BUILT_IN_ANDROID,
                preferredPort = 0,
                useTls = false,
                bindHostOverride = "127.0.0.1"
            )
            assertTrue("Wireless camera server should bind on loopback for test", status.running)
            assertFalse(ecosystem.isPcRemoteControllerOnly())

            // Switching to Only PC Mode MUST stop local Android wireless hub and clear local sources
            ecosystem.onModeChanged(
                mode = OperatingMode.MOBILE_PLUS_PC,
                scope = scope,
                pcStatus = PcServerStatus(connected = true, hostname = "Workstation"),
                pcHealth = SystemHealthMetrics(deviceType = OperatingMode.MOBILE_PLUS_PC, ramTotalMb = 16384L)
            )

            assertTrue(ecosystem.isPcRemoteControllerOnly())
            assertFalse(ecosystem.wirelessCameraServer.isRunning)
            assertFalse(ecosystem.wirelessServerStatus.value.running)
            assertTrue(ecosystem.inputRegistry.listByMode(OperatingMode.BUILT_IN_ANDROID).isEmpty())
            assertTrue(ecosystem.inputRegistry.listByMode(OperatingMode.MOBILE_ONLY).isEmpty())

            // Attempting to start local wireless hub inside Only PC Mode must refuse safely
            val blocked = ecosystem.wirelessCameraServer.start(
                scope = scope,
                hostMode = OperatingMode.MOBILE_PLUS_PC,
                useTls = false
            )
            assertFalse(blocked.running)
            assertTrue(blocked.lastError.orEmpty().contains("PC Server"))
        } finally {
            ecosystem.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `audio dsp attenuates low noise floor while preserving speech and limiting peaks`() {
        val dsp = AudioDspProcessor()
        val sampleRate = 48_000
        val cfg = MicDspConfig(
            noiseSuppressionEnabled = true,
            level = NoiseSuppressionLevel.HIGH,
            noiseGateThresholdDb = -36f,
            voiceClarityHighPassEnabled = true,
            compressorEnabled = true,
            limiterEnabled = true,
            limiterCeilingDb = -1.0f
        )

        // Quiet low-amplitude ambient noise (~ -48 dB)
        val quietNoise = ShortArray(2400) { i ->
            (120.0 * sin(2.0 * PI * 60.0 * i / sampleRate)).toInt().toShort()
        }
        val gated = dsp.processMicPcm(quietNoise, sampleRate, cfg)
        val inputPeak = quietNoise.maxOf { abs(it.toInt()) }
        val gatedTailPeak = gated.takeLast(400).maxOf { abs(it.toInt()) }
        assertTrue(
            "Expected noise gate + HPF to attenuate low rumble (in=$inputPeak, outTail=$gatedTailPeak)",
            gatedTailPeak < inputPeak / 2
        )
        assertFalse(dsp.isMicSpeechActive)

        // Loud voice-band tone (~1kHz) + extreme peak clipping protection check
        dsp.resetState()
        val speechAndSpike = ShortArray(2400) { i ->
            if (i > 1800) Short.MAX_VALUE
            else (14_000.0 * sin(2.0 * PI * 800.0 * i / sampleRate)).toInt().toShort()
        }
        val processedSpeech = dsp.processMicPcm(speechAndSpike, sampleRate, cfg)
        assertTrue("Speech should mark mic speech active", dsp.isMicSpeechActive)
        val ceilingMax = (32767 * AudioDspProcessor.dbToLinear(-1.0f)).toInt() + 8
        assertTrue(
            "Brickwall limiter must keep samples <= $ceilingMax",
            processedSpeech.maxOf { abs(it.toInt()) } <= ceilingMax
        )
    }

    @Test
    fun `pro audio mixer applies DSP strictly to mic channels and never suppresses game or video audio`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bus = EcosystemEventBus()
        val registry = UnifiedInputRegistry(bus)
        val dsp = AudioDspProcessor()
        val headphones = HeadphoneMonitorEngine(app, bus)
        val mixer = ProAudioMixerEngine(app, registry, bus, dsp, headphones, PcApiClient(app))

        // Attempt to enable noiseSuppressionApplied on MAIN_VIDEO_AUDIO & GAME_SYSTEM_AUDIO must be blocked
        mixer.updateChannel(ProAudioChannelType.MAIN_VIDEO_AUDIO.name) {
            it.copy(noiseSuppressionApplied = true, enabled = true, volume = 1.0f)
        }
        mixer.updateChannel(ProAudioChannelType.GAME_SYSTEM_AUDIO.name) {
            it.copy(noiseSuppressionApplied = true, enabled = true, volume = 1.0f, routeToMonitor = false)
        }
        mixer.updateChannel(ProAudioChannelType.BUILT_IN_MIC.name) {
            it.copy(enabled = true, routeToBroadcast = true, routeToMonitor = false, routeToRecording = false)
        }

        val channelsAfterUpdate = mixer.channels.value.associateBy { it.channelId }
        assertFalse(channelsAfterUpdate.getValue(ProAudioChannelType.MAIN_VIDEO_AUDIO.name).noiseSuppressionApplied)
        assertFalse(channelsAfterUpdate.getValue(ProAudioChannelType.GAME_SYSTEM_AUDIO.name).noiseSuppressionApplied)
        assertTrue(channelsAfterUpdate.getValue(ProAudioChannelType.BUILT_IN_MIC.name).noiseSuppressionApplied)

        // Low-frequency / quiet game audio signal must pass bit-for-bit unprocessed when ducking is OFF
        val gameFrame = ShortArray(480) { i -> (90.0 * sin(2.0 * PI * 75.0 * i / 48_000.0)).toInt().toShort() }
        val quietMic = ShortArray(480) { 40 }
        val mixed = mixer.mixPcmFrame(
            mapOf(
                ProAudioChannelType.GAME_SYSTEM_AUDIO.name to gameFrame,
                ProAudioChannelType.BUILT_IN_MIC.name to quietMic
            )
        )

        // Recording buffer includes GAME_SYSTEM_AUDIO (routeToRecording=true) and excludes BUILT_IN_MIC (routeToRecording=false)
        assertEquals(gameFrame.toList(), mixed.recordingPcm.toList())
        // Monitor buffer excludes both because routeToMonitor was set false on both
        assertTrue(mixed.monitorPcm.all { it.toInt() == 0 })

        // Now turn on Audio Ducking and feed loud mic speech -> GAME_SYSTEM_AUDIO gets ducked smoothly
        mixer.updateMicDspConfig { it.copy(audioDuckingEnabled = true, duckingReductionDb = -12f) }
        val loudMic = ShortArray(960) { i -> (12_000.0 * sin(2.0 * PI * 600.0 * i / 48_000.0)).toInt().toShort() }
        val gameLoud = ShortArray(960) { 10_000 }
        val duckedMix = mixer.mixPcmFrame(
            mapOf(
                ProAudioChannelType.BUILT_IN_MIC.name to loudMic,
                ProAudioChannelType.GAME_SYSTEM_AUDIO.name to gameLoud
            )
        )
        assertTrue(dsp.isMicSpeechActive)
        assertTrue(
            "Expected ducked game audio peak in recording mix < 10000, was ${duckedMix.recordingPcm.maxOf { abs(it.toInt()) }}",
            duckedMix.recordingPcm.maxOf { abs(it.toInt()) } < 10_000
        )
    }

    @Test
    fun `headphone monitor enforces headphone-only playback and stops safely on unplug`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bus = EcosystemEventBus()
        val monitor = HeadphoneMonitorEngine(app, bus)

        // Cannot enable monitor without headphones
        val refused = monitor.setMonitoringEnabled(true)
        assertFalse(refused.monitoringEnabled)
        assertFalse(refused.monitoringActuallyActive)
        assertTrue(refused.broadcastAudioUnaffected)
        assertNotNull(refused.blockedReason)

        // Connect USB-C headphones and enable monitor
        monitor.applyDetectedHeadphoneState(true, HeadphoneOutputType.USB_C_AUDIO, "USB-C Studio DAC")
        val active = monitor.setMonitoringEnabled(true)
        assertTrue(active.connected)
        assertTrue(active.monitoringEnabled)
        assertTrue(active.monitoringActuallyActive)
        assertNull(active.blockedReason)

        // Unplug headphones -> local monitoring stops immediately while broadcast audio stays unaffected
        val unplugged = monitor.applyDetectedHeadphoneState(false, HeadphoneOutputType.NONE, "None")
        assertFalse(unplugged.connected)
        assertFalse(unplugged.monitoringActuallyActive)
        assertTrue(unplugged.broadcastAudioUnaffected)
        assertTrue(unplugged.blockedReason.orEmpty().contains("broadcast audio continues", ignoreCase = true))
    }

    @Test
    fun `local self-signed TLS builds valid X509 cert and wireless server enforces PIN, approval, and ingest`() = runBlocking {
        val tls = LocalSelfSignedTls.createForLanHost("127.0.0.1")
        assertNotNull(tls.certificate)
        assertTrue(tls.certificate.subjectX500Principal.name.contains("LoopCast"))

        val bus = EcosystemEventBus()
        val registry = UnifiedInputRegistry(bus)
        val receivedFrames = AtomicInteger(0)
        val receivedAudio = AtomicInteger(0)
        val frameLatch = CountDownLatch(1)
        val audioLatch = CountDownLatch(1)

        val server = WirelessCameraServer(
            inputRegistry = registry,
            eventBus = bus,
            onVideoFrame = { _, bmp ->
                if (bmp.width > 0 && bmp.height > 0) {
                    receivedFrames.incrementAndGet()
                    frameLatch.countDown()
                }
            },
            onAudioPcm = { _, pcm ->
                if (pcm.isNotEmpty()) {
                    receivedAudio.incrementAndGet()
                    audioLatch.countDown()
                }
            }
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).build()

        try {
            val status = server.start(
                scope = scope,
                hostMode = OperatingMode.BUILT_IN_ANDROID,
                preferredPort = 0,
                useTls = false,
                bindHostOverride = "127.0.0.1"
            )
            assertTrue(status.running)
            assertEquals(6, status.pin.length)
            val baseUrl = "http://127.0.0.1:${status.port}"

            // Wrong PIN must be rejected with 401
            val wrongResp = client.newCall(
                Request.Builder()
                    .url("$baseUrl/api/cam/join-request")
                    .post("""{"pin":"000000","deviceName":"Rogue"}""".toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute()
            assertEquals(401, wrongResp.code)
            wrongResp.close()

            // Valid PIN queues PENDING_APPROVAL
            val joinResp = client.newCall(
                Request.Builder()
                    .url("$baseUrl/api/cam/join-request")
                    .post(
                        """{"pin":"${status.pin}","deviceName":"Galaxy Cam 2","cameraFacing":"environment","resolution":"1280x720","micEnabled":true}"""
                            .toRequestBody("application/json".toMediaType())
                    )
                    .build()
            ).execute()
            assertEquals(200, joinResp.code)
            val joinJson = JSONObject(joinResp.body!!.string())
            joinResp.close()
            val reqId = joinJson.getString("requestId")
            assertEquals("PENDING_APPROVAL", joinJson.getString("status"))
            assertEquals(1, server.pendingRequests.value.size)

            // Main Device approves join request -> issues token
            assertTrue(server.approveJoinRequest(reqId))
            val pollResp = client.newCall(Request.Builder().url("$baseUrl/api/cam/join-status?requestId=$reqId").build()).execute()
            assertEquals(200, pollResp.code)
            val pollJson = JSONObject(pollResp.body!!.string())
            pollResp.close()
            assertEquals(WirelessApprovalState.APPROVED.name, pollJson.getString("status"))
            val token = pollJson.getString("token")
            assertTrue(token.isNotBlank())

            // Connect WebSocket and stream 1 JPEG frame + 1 PCM audio packet
            val wsOpenLatch = CountDownLatch(1)
            val ws = client.newWebSocket(
                Request.Builder().url("ws://127.0.0.1:${status.port}/ws/cam/ingest?token=$token").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        wsOpenLatch.countDown()
                    }
                }
            )
            assertTrue("WebSocket should open", wsOpenLatch.await(3, TimeUnit.SECONDS))

            val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
            val jpegOut = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, jpegOut)
            val jpegBytes = jpegOut.toByteArray()
            val videoPacket = ByteArray(1 + jpegBytes.size).apply {
                this[0] = 0x01
                System.arraycopy(jpegBytes, 0, this, 1, jpegBytes.size)
            }
            assertTrue(ws.send(videoPacket.toByteString()))

            val pcmPayload = ByteBuffer.allocate(1 + 320 * 2).order(ByteOrder.LITTLE_ENDIAN)
            pcmPayload.put(0x02)
            repeat(320) { idx -> pcmPayload.putShort((idx * 10).toShort()) }
            assertTrue(ws.send(pcmPayload.array().toByteString()))

            assertTrue("Wireless JPEG frame should be ingested", frameLatch.await(3, TimeUnit.SECONDS))
            assertTrue("Wireless PCM audio should be ingested", audioLatch.await(3, TimeUnit.SECONDS))
            assertTrue(receivedFrames.get() >= 1)
            assertTrue(receivedAudio.get() >= 1)
            assertEquals(1, server.activeSessions.value.size)

            ws.close(1000, "test done")
            delay(250)
        } finally {
            server.stop()
            client.dispatcher.executorService.shutdown()
            scope.cancel()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `live broadcast scene compositor renders full, pip, side-by-side, and game-facecam layouts`() {
        val prog = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val sec = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val wm = WatermarkConfig(enabled = true, text = "LOOPCAST LIVE")

        val single = BuiltInLiveBroadcastComposer.composeSceneBitmap(
            programBitmap = prog,
            secondaryBitmap = sec,
            scene = ScenePreset("s1", "Single", SceneLayoutType.SINGLE_FULL),
            gamingConfig = GamingCaptureConfig(),
            watermark = wm,
            outWidth = 640,
            outHeight = 360
        )
        assertEquals(640, single.width)
        assertEquals(360, single.height)
        assertEquals(Color.BLUE, single.getPixel(320, 180))

        val sideBySide = BuiltInLiveBroadcastComposer.composeSceneBitmap(
            programBitmap = prog,
            secondaryBitmap = sec,
            scene = ScenePreset("s2", "Dual", SceneLayoutType.SIDE_BY_SIDE),
            gamingConfig = GamingCaptureConfig(),
            watermark = wm,
            outWidth = 640,
            outHeight = 360
        )
        assertEquals(Color.BLUE, sideBySide.getPixel(120, 180))
        assertEquals(Color.RED, sideBySide.getPixel(500, 180))

        val gameFacecam = BuiltInLiveBroadcastComposer.composeSceneBitmap(
            programBitmap = prog,
            secondaryBitmap = sec,
            scene = ScenePreset("s3", "Game+Cam", SceneLayoutType.GAME_WITH_FACECAM),
            gamingConfig = GamingCaptureConfig(
                facecamEnabled = true,
                facecamPosition = FacecamPosition.BOTTOM_RIGHT,
                facecamSizePercent = 25
            ),
            watermark = wm,
            outWidth = 640,
            outHeight = 360
        )
        // Left side below watermark is game (blue); bottom-right region inside facecam overlay is red
        assertEquals(Color.BLUE, gameFacecam.getPixel(40, 120))
        assertEquals(Color.RED, gameFacecam.getPixel(560, 310))
    }

    @Test
    fun `gaming capture and usb manager handle mode isolation and cancelled permission cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bus = EcosystemEventBus()
        val registry = UnifiedInputRegistry(bus)
        val gaming = GamingCaptureManager(
            context = app,
            inputRegistry = registry,
            eventBus = bus,
            onScreenFrame = { _, _ -> },
            onGameAudioPcm = {},
            onChannelRegistered = {},
            onChannelRemoved = {}
        )
        val usb = UsbDeviceManager(
            context = app,
            inputRegistry = registry,
            eventBus = bus,
            onChannelDiscovered = {},
            onChannelRemoved = {}
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            assertFalse(gaming.startCapture(scope, 0, null, OperatingMode.MOBILE_PLUS_PC, includeMicServiceType = false))
            assertTrue(gaming.config.value.statusText.contains("PC Server"))

            assertFalse(gaming.startCapture(scope, 0, null, OperatingMode.BUILT_IN_ANDROID, includeMicServiceType = false))
            assertTrue(gaming.config.value.statusText.contains("cancelled"))

            val pcUsbList = usb.scanAttachedDevices(OperatingMode.MOBILE_PLUS_PC)
            assertTrue(pcUsbList.isEmpty())
            val mobileUsbList = usb.scanAttachedDevices(OperatingMode.BUILT_IN_ANDROID)
            assertNotNull(mobileUsbList)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `yuv420888 to nv21 strips rowStride padding and interleaves semi-planar VU chroma cleanly`() {
        // 4x2 image where hardware sensor pads Y rowStride to 8 bytes (4 padding bytes per row)
        // and uses semi-planar UV pixelStride=2 with uvRowStride=8
        val width = 4
        val height = 2
        val yBytes = byteArrayOf(
            10, 11, 12, 13, 99, 99, 99, 99,
            20, 21, 22, 23, 88, 88, 88, 88
        )
        // Semi-planar interleaved UV planes (pixelStride = 2)
        val uBytes = byteArrayOf(50, 0, 51, 0, 99, 99, 99, 99)
        val vBytes = byteArrayOf(70, 0, 71, 0, 99, 99, 99, 99)

        val nv21 = com.example.ecosystem.AndroidCameraManager.packYuv420888ToNv21(
            width = width,
            height = height,
            yBytes = yBytes,
            yRowStride = 8,
            yPixelStride = 1,
            uBytes = uBytes,
            uRowStride = 8,
            uPixelStride = 2,
            vBytes = vBytes,
            vRowStride = 8,
            vPixelStride = 2
        )

        // Expected NV21: 8 tight Y bytes (no 99/88 padding) + 4 interleaved VU bytes (70,50,71,51)
        val expected = byteArrayOf(
            10, 11, 12, 13,
            20, 21, 22, 23,
            70, 50, 71, 51
        )
        assertEquals(expected.size, nv21.size)
        for (i in expected.indices) {
            assertEquals("Mismatch at NV21 byte $i", expected[i], nv21[i])
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `qr code generator builds scannable black-and-white bitmap and wireless HTTP server serves localhost join and frame upload`() = runBlocking {
        val bus = EcosystemEventBus()
        val registry = UnifiedInputRegistry(bus)
        val receivedFrames = AtomicInteger(0)
        val server = WirelessCameraServer(
            inputRegistry = registry,
            eventBus = bus,
            onVideoFrame = { _, bmp -> if (bmp.width > 0 && bmp.height > 0) receivedFrames.incrementAndGet() },
            onAudioPcm = { _, _ -> }
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Default start() opens real HTTP server (useTls = false) on wildcard port
            val st = server.start(scope, OperatingMode.BUILT_IN_ANDROID, preferredPort = 0)
            assertTrue(st.running)
            assertFalse(st.tlsEnabled)
            assertTrue("Expected direct http:// URL in joinUrl", st.joinUrl.startsWith("http://"))
            assertEquals("QR URI should directly encode joinUrl for instant phone camera scanning", st.joinUrl, st.qrUri)

            // Verify real QR bitmap contains both black and white modules
            val qrBmp = com.example.ui.components.QrCodeGenerator.generateBitmap(st.qrUri, sizePx = 256)
            assertNotNull(qrBmp)
            assertEquals(256, qrBmp!!.width)
            var hasBlack = false
            var hasWhite = false
            for (y in 0 until qrBmp.height step 4) {
                for (x in 0 until qrBmp.width step 4) {
                    when (qrBmp.getPixel(x, y)) {
                        Color.BLACK -> hasBlack = true
                        Color.WHITE -> hasWhite = true
                    }
                }
            }
            assertTrue("QR code must render black finder/data modules", hasBlack)
            assertTrue("QR code must render white background/quiet-zone modules", hasWhite)

            // Verify localhost HTTP /health and /join respond 200 OK
            val client = OkHttpClient()
            val healthResp = client.newCall(
                Request.Builder().url("http://127.0.0.1:${st.port}/health").get().build()
            ).execute()
            assertEquals(200, healthResp.code)
            val healthBody = healthResp.body?.string().orEmpty()
            assertTrue(healthBody.contains("\"scheme\":\"http\""))
            healthResp.close()

            val joinPageResp = client.newCall(
                Request.Builder().url("http://127.0.0.1:${st.port}/join?pin=${st.pin}").get().build()
            ).execute()
            assertEquals(200, joinPageResp.code)
            val html = joinPageResp.body?.string().orEmpty()
            assertTrue(html.contains(st.pin))
            assertTrue(html.contains("LoopCast Wireless Camera"))
            joinPageResp.close()

            // Pair via HTTP, approve on host, and upload JPEG frame directly over HTTP POST /api/cam/frame
            val reqJson = """{"pin":"${st.pin}","deviceName":"HTTP Guest Phone","cameraFacing":"environment","resolution":"640x360","micEnabled":false}"""
            val pairResp = client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:${st.port}/api/cam/join-request")
                    .post(reqJson.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute()
            val reqId = JSONObject(pairResp.body!!.string()).getString("requestId")
            pairResp.close()

            assertTrue(server.approveJoinRequest(reqId))
            val statusResp = client.newCall(
                Request.Builder().url("http://127.0.0.1:${st.port}/api/cam/join-status?requestId=$reqId").get().build()
            ).execute()
            val token = JSONObject(statusResp.body!!.string()).getString("token")
            statusResp.close()

            val sampleBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
            val jpegOut = ByteArrayOutputStream()
            sampleBmp.compress(Bitmap.CompressFormat.JPEG, 80, jpegOut)

            val frameResp = client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:${st.port}/api/cam/frame?token=$token")
                    .post(jpegOut.toByteArray().toRequestBody("image/jpeg".toMediaType()))
                    .build()
            ).execute()
            assertEquals(200, frameResp.code)
            frameResp.close()
            assertEquals(1, receivedFrames.get())
        } finally {
            server.stop()
            scope.cancel()
        }
    }
}
