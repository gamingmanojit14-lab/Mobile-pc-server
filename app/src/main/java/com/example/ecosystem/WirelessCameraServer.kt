package com.example.ecosystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.engine.LanMediaServer
import com.example.model.OperatingMode
import com.example.security.InputValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLServerSocket

/**
 * Embedded LAN Wireless Camera Server (HTTPS + WSS with self-signed TLS or HTTP+WS for tests).
 * Allows secondary smartphones to join via browser URL / QR code + 6-digit PIN, enforces explicit
 * Main-Device Accept/Reject approval, and ingests live JPEG video + 16-bit PCM audio frames.
 */
class WirelessCameraServer(
    private val inputRegistry: UnifiedInputRegistry,
    private val eventBus: EcosystemEventBus,
    private val onVideoFrame: (channelId: String, bitmap: Bitmap) -> Unit,
    private val onAudioPcm: (channelId: String, pcm: ShortArray) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _status = MutableStateFlow(WirelessCameraServerStatus())
    val status: StateFlow<WirelessCameraServerStatus> = _status.asStateFlow()

    private val _pendingRequests = MutableStateFlow<List<WirelessCameraJoinRequest>>(emptyList())
    val pendingRequests: StateFlow<List<WirelessCameraJoinRequest>> = _pendingRequests.asStateFlow()

    private val _activeSessions = MutableStateFlow<List<WirelessCameraSession>>(emptyList())
    val activeSessions: StateFlow<List<WirelessCameraSession>> = _activeSessions.asStateFlow()

    private val pendingTokens = ConcurrentHashMap<String, IssuedTokenRecord>()
    private val tokenToClient = ConcurrentHashMap<String, IssuedTokenRecord>()
    private val activeSockets = ConcurrentHashMap<String, Socket>()

    private data class IssuedTokenRecord(
        val requestId: String,
        val token: String,
        val clientId: String,
        val channelId: String,
        val deviceName: String,
        val cameraFacing: String,
        val resolution: String,
        val micEnabled: Boolean,
        val remoteAddress: String
    )

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(
        scope: CoroutineScope,
        hostMode: OperatingMode,
        preferredPort: Int = DEFAULT_PORT,
        useTls: Boolean = false,
        bindHostOverride: String? = null
    ): WirelessCameraServerStatus {
        if (hostMode == OperatingMode.MOBILE_PLUS_PC) {
            val err = WirelessCameraServerStatus(
                running = false,
                hostMode = hostMode,
                lastError = "In Only PC Mode, wireless cameras connect directly to the PC Server."
            )
            _status.value = err
            return err
        }
        if (isRunning && serverSocket != null) return _status.value

        val advertisedIp = bindHostOverride?.takeIf { InputValidator.isPrivateLanHost(it) }
            ?: LanMediaServer.findLocalLanIpv4()
            ?: "127.0.0.1"
        val pin = generateSixDigitPin()

        // Bind wildcard 0.0.0.0 when no explicit host override is given so BOTH
        // http://localhost:<port> (this phone) AND http://<LAN_IP>:<port> (other phones) work!
        val bindAddress: InetAddress? = bindHostOverride?.takeIf { InputValidator.isPrivateLanHost(it) }
            ?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }

        val socket: ServerSocket? = if (useTls) {
            runCatching {
                val tls = LocalSelfSignedTls.createForLanHost(advertisedIp)
                val srv = runCatching {
                    if (bindAddress != null) tls.serverSocketFactory.createServerSocket(preferredPort, 16, bindAddress)
                    else tls.serverSocketFactory.createServerSocket(preferredPort, 16)
                }.getOrElse {
                    if (bindAddress != null) tls.serverSocketFactory.createServerSocket(0, 16, bindAddress)
                    else tls.serverSocketFactory.createServerSocket(0, 16)
                }
                (srv as? SSLServerSocket)?.useClientMode = false
                srv
            }.getOrNull()
        } else {
            runCatching {
                if (bindAddress != null) ServerSocket(preferredPort, 16, bindAddress)
                else ServerSocket(preferredPort, 16)
            }.getOrElse {
                runCatching {
                    if (bindAddress != null) ServerSocket(0, 16, bindAddress)
                    else ServerSocket(0, 16)
                }.getOrNull()
            }
        }

        if (socket == null) {
            val errStatus = WirelessCameraServerStatus(
                running = false,
                tlsEnabled = useTls,
                hostMode = hostMode,
                lastError = "Failed to bind wireless camera server on $advertisedIp."
            )
            _status.value = errStatus
            return errStatus
        }

        serverSocket = socket
        isRunning = true
        val actualPort = socket.localPort
        val scheme = if (useTls) "https" else "http"
        val joinUrl = "$scheme://$advertisedIp:$actualPort/join?pin=$pin"
        // Encode direct HTTP join URL in QR code so ANY phone's camera or QR scanner opens it immediately
        val qrUri = joinUrl

        val nextStatus = WirelessCameraServerStatus(
            running = true,
            tlsEnabled = useTls,
            hostMode = hostMode,
            bindIp = advertisedIp,
            port = actualPort,
            pin = pin,
            joinUrl = joinUrl,
            qrUri = qrUri,
            connectedCount = 0,
            pendingCount = 0,
            lastError = null
        )
        _status.value = nextStatus
        eventBus.log("WirelessCamHub", "INFO", "Wireless camera HTTP server listening at $joinUrl (localhost:$actualPort, PIN: $pin)")

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && isRunning) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) { handleConnection(client) }
            }
        }
        return nextStatus
    }

    fun stop() {
        isRunning = false
        acceptJob?.cancel()
        acceptJob = null
        activeSockets.values.forEach { runCatching { it.close() } }
        activeSockets.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        pendingTokens.clear()
        tokenToClient.clear()
        _pendingRequests.value = emptyList()
        val oldSessions = _activeSessions.value
        _activeSessions.value = emptyList()
        oldSessions.forEach {
            inputRegistry.unregister(it.channelId)
        }
        _status.value = WirelessCameraServerStatus(running = false)
        eventBus.log("WirelessCamHub", "INFO", "Wireless camera server stopped.")
    }

    fun approveJoinRequest(requestId: String): Boolean {
        val req = _pendingRequests.value.firstOrNull { it.requestId == requestId } ?: return false
        val token = UUID.randomUUID().toString().replace("-", "")
        val clientId = "wcam_${requestId.takeLast(6)}"
        val channelId = "cam_wireless_$clientId"
        val rec = IssuedTokenRecord(
            requestId = requestId,
            token = token,
            clientId = clientId,
            channelId = channelId,
            deviceName = req.deviceName,
            cameraFacing = req.cameraFacing,
            resolution = req.requestedResolution,
            micEnabled = req.micEnabled,
            remoteAddress = req.remoteAddress
        )
        pendingTokens[requestId] = rec
        tokenToClient[token] = rec
        _pendingRequests.update { list ->
            list.map { if (it.requestId == requestId) it.copy(state = WirelessApprovalState.APPROVED) else it }
        }
        refreshStatusCounts()
        eventBus.log("WirelessCamHub", "INFO", "Approved wireless camera '${req.deviceName}' ($channelId)")
        return true
    }

    fun rejectJoinRequest(requestId: String): Boolean {
        val existed = _pendingRequests.value.any { it.requestId == requestId }
        if (!existed) return false
        _pendingRequests.update { list ->
            list.map { if (it.requestId == requestId) it.copy(state = WirelessApprovalState.REJECTED) else it }
        }
        pendingTokens.remove(requestId)
        refreshStatusCounts()
        eventBus.log("WirelessCamHub", "WARN", "Rejected wireless camera request $requestId")
        return true
    }

    fun disconnectClient(clientId: String) {
        activeSockets.remove(clientId)?.let { runCatching { it.close() } }
        val removed = _activeSessions.value.firstOrNull { it.clientId == clientId }
        _activeSessions.update { list -> list.filterNot { it.clientId == clientId } }
        if (removed != null) {
            tokenToClient.entries.removeIf { it.value.clientId == clientId }
            inputRegistry.unregister(removed.channelId)
            eventBus.emit(EcosystemEvent.WirelessSessionChanged(removed.copy(active = false), connected = false))
            eventBus.log("WirelessCamHub", "INFO", "Disconnected wireless camera '${removed.deviceName}'")
        }
        refreshStatusCounts()
    }

    private fun handleConnection(socket: Socket) {
        var keepOpenForWs = false
        try {
            socket.soTimeout = 20_000
            val peerHost = socket.inetAddress?.hostAddress.orEmpty()
            val out = socket.getOutputStream()
            val peerAllowed = socket.inetAddress?.isLoopbackAddress == true || InputValidator.isPrivateLanHost(peerHost)
            if (!peerAllowed) {
                writeHttp(out, 403, "Forbidden", "text/plain", "LAN clients only.".toByteArray())
                return
            }

            val bis = BufferedInputStream(socket.getInputStream(), 32 * 1024)
            val requestLine = readHeaderLine(bis) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            val headers = HashMap<String, String>()
            while (true) {
                val line = readHeaderLine(bis) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val uri = Uri.parse("https://local$rawTarget")
            val path = uri.path ?: "/"

            // WebSocket Upgrade for live frame/audio ingest
            if (headers["upgrade"]?.equals("websocket", ignoreCase = true) == true &&
                path == "/ws/cam/ingest"
            ) {
                val token = uri.getQueryParameter("token")
                    ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
                    ?: ""
                val rec = tokenToClient[token]
                val wsKey = headers["sec-websocket-key"]
                if (rec == null || wsKey.isNullOrBlank()) {
                    writeHttp(out, 401, "Unauthorized", "text/plain", "Invalid session token.".toByteArray())
                    return
                }
                completeWebSocketHandshake(out, wsKey)
                keepOpenForWs = true
                runWebSocketIngestLoop(socket, bis, rec)
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2 * 1024 * 1024) ?: 0
            val bodyBytes = if (contentLength > 0) readExactBytes(bis, contentLength) else ByteArray(0)

            when {
                method == "GET" && path == "/health" -> {
                    val healthJson = """{"ok":true,"running":true,"scheme":"${if (_status.value.tlsEnabled) "https" else "http"}","port":${_status.value.port}}"""
                    writeHttp(out, 200, "OK", "application/json", healthJson.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && (path == "/" || path == "/join") -> {
                    val prefillPin = uri.getQueryParameter("pin").orEmpty().take(6)
                    val html = renderJoinPageHtml(prefillPin, _status.value.tlsEnabled)
                    writeHttp(out, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                }
                method == "POST" && path == "/api/cam/join-request" -> {
                    handleJoinRequest(bodyBytes, peerHost, out)
                }
                method == "GET" && path == "/api/cam/join-status" -> {
                    val reqId = uri.getQueryParameter("requestId").orEmpty()
                    handleJoinStatus(reqId, out)
                }
                method == "POST" && path == "/api/cam/frame" -> {
                    val token = uri.getQueryParameter("token")
                        ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
                        ?: ""
                    handleHttpFrameUpload(token, bodyBytes, out)
                }
                method == "POST" && path == "/api/cam/disconnect" -> {
                    val json = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
                    val token = json?.optString("token").orEmpty()
                    tokenToClient[token]?.let { disconnectClient(it.clientId) }
                    writeHttp(out, 200, "OK", "application/json", """{"ok":true}""".toByteArray())
                }
                else -> {
                    writeHttp(out, 404, "Not Found", "text/plain", "Not found".toByteArray())
                }
            }
        } catch (_: Throwable) {
            // Connection closed / malformed
        } finally {
            if (!keepOpenForWs) runCatching { socket.close() }
        }
    }

    private fun handleJoinRequest(bodyBytes: ByteArray, peerHost: String, out: OutputStream) {
        val json = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
        if (json == null) {
            writeHttp(out, 400, "Bad Request", "application/json", """{"ok":false,"message":"Invalid JSON"}""".toByteArray())
            return
        }
        val pin = json.optString("pin").trim()
        val expectedPin = _status.value.pin
        if (pin.isEmpty() || !MessageDigest.isEqual(pin.toByteArray(), expectedPin.toByteArray())) {
            writeHttp(out, 401, "Unauthorized", "application/json", """{"ok":false,"message":"Invalid 6-digit PIN"}""".toByteArray())
            return
        }
        val deviceName = json.optString("deviceName").trim().ifBlank { "Mobile Camera ($peerHost)" }.take(48)
        val facing = json.optString("cameraFacing").ifBlank { "environment" }
        val resolution = json.optString("resolution").ifBlank { "1280x720" }
        val micEnabled = json.optBoolean("micEnabled", true)
        val requestId = "wreq_${UUID.randomUUID().toString().take(8)}"

        val req = WirelessCameraJoinRequest(
            requestId = requestId,
            deviceName = deviceName,
            cameraFacing = facing,
            requestedResolution = resolution,
            micEnabled = micEnabled,
            remoteAddress = peerHost
        )
        _pendingRequests.update { list -> listOf(req) + list.filterNot { it.requestId == requestId } }
        refreshStatusCounts()
        eventBus.emit(EcosystemEvent.WirelessJoinRequested(req))
        eventBus.log("WirelessCamHub", "INFO", "Join request from '$deviceName' ($peerHost) awaiting Accept/Reject")

        val resp = JSONObject().apply {
            put("ok", true)
            put("requestId", requestId)
            put("status", "PENDING_APPROVAL")
            put("message", "Waiting for Main Device Accept/Reject confirmation...")
        }.toString()
        writeHttp(out, 200, "OK", "application/json", resp.toByteArray(Charsets.UTF_8))
    }

    private fun handleJoinStatus(requestId: String, out: OutputStream) {
        val req = _pendingRequests.value.firstOrNull { it.requestId == requestId }
        if (req == null) {
            writeHttp(out, 404, "Not Found", "application/json", """{"status":"NOT_FOUND"}""".toByteArray())
            return
        }
        val rec = pendingTokens[requestId]
        val resp = JSONObject().apply {
            put("requestId", requestId)
            put("status", req.state.name)
            if (req.state == WirelessApprovalState.APPROVED && rec != null) {
                put("token", rec.token)
                put("channelId", rec.channelId)
                put("clientId", rec.clientId)
            }
        }.toString()
        writeHttp(out, 200, "OK", "application/json", resp.toByteArray(Charsets.UTF_8))
    }

    private fun handleHttpFrameUpload(token: String, jpegBytes: ByteArray, out: OutputStream) {
        val rec = tokenToClient[token]
        if (rec == null) {
            writeHttp(out, 401, "Unauthorized", "application/json", """{"ok":false,"message":"Invalid session token"}""".toByteArray())
            return
        }
        if (jpegBytes.isEmpty()) {
            writeHttp(out, 400, "Bad Request", "application/json", """{"ok":false,"message":"Empty frame"}""".toByteArray())
            return
        }
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        if (bmp == null) {
            writeHttp(out, 400, "Bad Request", "application/json", """{"ok":false,"message":"Invalid image data"}""".toByteArray())
            return
        }
        ensureSessionRegistered(rec)
        onVideoFrame(rec.channelId, bmp)
        _activeSessions.update { list ->
            list.map {
                if (it.clientId == rec.clientId) {
                    it.copy(framesReceived = it.framesReceived + 1, lastFrameAtMs = System.currentTimeMillis())
                } else it
            }
        }
        writeHttp(out, 200, "OK", "application/json", """{"ok":true}""".toByteArray())
    }

    private fun ensureSessionRegistered(rec: IssuedTokenRecord) {
        if (_activeSessions.value.any { it.clientId == rec.clientId }) return
        val session = WirelessCameraSession(
            clientId = rec.clientId,
            channelId = rec.channelId,
            deviceName = rec.deviceName,
            cameraFacing = rec.cameraFacing,
            resolution = rec.resolution,
            micEnabled = rec.micEnabled,
            remoteAddress = rec.remoteAddress,
            active = true
        )
        _activeSessions.update { list -> list.filterNot { it.clientId == rec.clientId } + session }
        _pendingRequests.update { list -> list.filterNot { it.requestId == rec.requestId } }
        refreshStatusCounts()
        inputRegistry.registerOrUpdate(
            InputSource(
                sourceId = rec.channelId,
                name = "Wireless: ${rec.deviceName}",
                type = InputSourceType.WIRELESS_CAMERA,
                ownerMode = _status.value.hostMode,
                connectionStatus = InputConnectionStatus.CONNECTED,
                videoCapability = VideoCapability(
                    supportedResolutions = listOf("1280x720", "854x480", "640x360"),
                    maxFps = 30,
                    supportsPreview = true,
                    supportsLiveComposition = true
                ),
                audioCapability = if (rec.micEnabled) {
                    AudioCapability(sampleRates = listOf(48000), channelCount = 1, formatLabel = "PCM 16-bit")
                } else null,
                resolution = rec.resolution,
                fps = 24,
                audioFormat = if (rec.micEnabled) "48kHz PCM" else "Muted",
                audioChannels = if (rec.micEnabled) 1 else 0,
                processingStatus = "Streaming frames over Local HTTP"
            )
        )
        eventBus.emit(EcosystemEvent.WirelessSessionChanged(session, connected = true))
    }

    private fun runWebSocketIngestLoop(
        socket: Socket,
        bis: BufferedInputStream,
        rec: IssuedTokenRecord
    ) {
        socket.soTimeout = 0
        activeSockets[rec.clientId] = socket
        val session = WirelessCameraSession(
            clientId = rec.clientId,
            channelId = rec.channelId,
            deviceName = rec.deviceName,
            cameraFacing = rec.cameraFacing,
            resolution = rec.resolution,
            micEnabled = rec.micEnabled,
            remoteAddress = rec.remoteAddress,
            active = true
        )
        _activeSessions.update { list -> list.filterNot { it.clientId == rec.clientId } + session }
        _pendingRequests.update { list -> list.filterNot { it.requestId == rec.requestId } }
        refreshStatusCounts()

        val ownerMode = _status.value.hostMode
        inputRegistry.registerOrUpdate(
            InputSource(
                sourceId = rec.channelId,
                name = "Wireless: ${rec.deviceName}",
                type = InputSourceType.WIRELESS_CAMERA,
                ownerMode = ownerMode,
                connectionStatus = InputConnectionStatus.CONNECTED,
                videoCapability = VideoCapability(
                    supportedResolutions = listOf("1280x720", "854x480", "640x360"),
                    maxFps = 30,
                    supportsPreview = true,
                    supportsLiveComposition = true
                ),
                audioCapability = if (rec.micEnabled) {
                    AudioCapability(sampleRates = listOf(48000), channelCount = 1, formatLabel = "PCM 16-bit")
                } else null,
                resolution = rec.resolution,
                fps = 24,
                audioFormat = if (rec.micEnabled) "48kHz PCM" else "Muted",
                audioChannels = if (rec.micEnabled) 1 else 0,
                processingStatus = "Streaming frames over LAN"
            )
        )
        eventBus.emit(EcosystemEvent.WirelessSessionChanged(session, connected = true))

        val dis = DataInputStream(bis)
        val out = socket.getOutputStream()
        try {
            while (isRunning) {
                val frame = readWebSocketFrame(dis) ?: break
                when (frame.opcode) {
                    0x8 -> break // Close
                    0x9 -> writeWebSocketPong(out, frame.payload) // Ping -> Pong
                    0x1 -> {
                        // Text signaling / WebRTC SDP / ICE / metadata
                        val txt = String(frame.payload, Charsets.UTF_8)
                        if (txt.contains("webrtc_offer")) {
                            val ack = """{"type":"signaling_ack","mode":"ws_media_bridge"}""".toByteArray()
                            writeWebSocketText(out, ack)
                        }
                    }
                    0x2 -> {
                        // Binary media packet: [0x01]=JPEG frame, [0x02]=16-bit LE PCM audio
                        if (frame.payload.size <= 1) continue
                        val kind = frame.payload[0].toInt() and 0xFF
                        if (kind == 0x01) {
                            val bmp = BitmapFactory.decodeByteArray(frame.payload, 1, frame.payload.size - 1)
                            if (bmp != null) {
                                onVideoFrame(rec.channelId, bmp)
                                _activeSessions.update { list ->
                                    list.map {
                                        if (it.clientId == rec.clientId) {
                                            it.copy(
                                                framesReceived = it.framesReceived + 1,
                                                lastFrameAtMs = System.currentTimeMillis()
                                            )
                                        } else it
                                    }
                                }
                            }
                        } else if (kind == 0x02 && rec.micEnabled) {
                            val byteLen = frame.payload.size - 1
                            val sampleCount = byteLen / 2
                            if (sampleCount > 0) {
                                val shorts = ShortArray(sampleCount)
                                ByteBuffer.wrap(frame.payload, 1, sampleCount * 2)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer()
                                    .get(shorts)
                                onAudioPcm(rec.channelId, shorts)
                                _activeSessions.update { list ->
                                    list.map {
                                        if (it.clientId == rec.clientId) {
                                            it.copy(audioFramesReceived = it.audioFramesReceived + 1)
                                        } else it
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Stream closed cleanly
        } finally {
            disconnectClient(rec.clientId)
        }
    }

    private fun refreshStatusCounts() {
        _status.update { st ->
            st.copy(
                connectedCount = _activeSessions.value.size,
                pendingCount = _pendingRequests.value.count { it.state == WirelessApprovalState.PENDING_APPROVAL }
            )
        }
    }

    private data class WsFrame(val opcode: Int, val payload: ByteArray)

    private fun completeWebSocketHandshake(out: OutputStream, key: String) {
        val acceptRaw = MessageDigest.getInstance("SHA-1")
            .digest((key.trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
        val accept = Base64.getEncoder().encodeToString(acceptRaw)
        val resp = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        out.write(resp.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun readWebSocketFrame(dis: DataInputStream): WsFrame? {
        val b0 = try {
            dis.readUnsignedByte()
        } catch (_: EOFException) {
            return null
        }
        val b1 = dis.readUnsignedByte()
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) {
            len = dis.readUnsignedShort().toLong()
        } else if (len == 127L) {
            len = dis.readLong()
        }
        if (len < 0 || len > 4 * 1024 * 1024) return null
        val mask = ByteArray(4)
        if (masked) dis.readFully(mask)
        val payload = ByteArray(len.toInt())
        dis.readFully(payload)
        if (masked) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return WsFrame(opcode, payload)
    }

    private fun writeWebSocketPong(out: OutputStream, payload: ByteArray) {
        synchronized(out) {
            out.write(0x8A)
            out.write(payload.size.coerceAtMost(125))
            if (payload.isNotEmpty()) out.write(payload, 0, payload.size.coerceAtMost(125))
            out.flush()
        }
    }

    private fun writeWebSocketText(out: OutputStream, payload: ByteArray) {
        synchronized(out) {
            out.write(0x81)
            if (payload.size < 126) {
                out.write(payload.size)
            } else {
                out.write(126)
                out.write((payload.size ushr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            out.write(payload)
            out.flush()
        }
    }

    private fun readHeaderLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buf, read, count - read)
            if (n <= 0) break
            read += n
        }
        return buf
    }

    private fun writeHttp(out: OutputStream, code: Int, status: String, contentType: String, body: ByteArray) {
        val header = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun renderJoinPageHtml(prefillPin: String, tls: Boolean): String {
        val safePin = prefillPin.filter(Char::isDigit).take(6)
        return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>LoopCast Wireless Camera</title>
<style>
  body { background:#0b0f17; color:#f1f5fa; font-family:system-ui,-apple-system,sans-serif; margin:0; padding:16px; }
  .card { max-width:460px; margin:0 auto; background:#141b29; border:1px solid #263147; border-radius:16px; padding:18px; }
  h1 { font-size:20px; margin:0 0 6px; color:#00d4ff; }
  .pill { display:inline-block; padding:4px 10px; border-radius:999px; font-size:12px; font-weight:600; background:#0f2a22; color:#34d399; margin-bottom:10px; }
  label { display:block; font-size:12px; color:#9aa8be; margin:10px 0 4px; }
  input, select { width:100%; box-sizing:border-box; padding:11px; border-radius:10px; border:1px solid #33415c; background:#0b101b; color:#fff; font-size:15px; }
  button { width:100%; margin-top:12px; padding:13px; border:none; border-radius:12px; font-weight:700; font-size:15px; cursor:pointer; }
  .primary { background:#00d4ff; color:#04101a; }
  .secondary { background:#1e293b; color:#e2e8f0; border:1px solid #334155; }
  .danger { background:#e11d48; color:#fff; }
  video { width:100%; border-radius:12px; margin-top:12px; background:#000; aspect-ratio:16/9; object-fit:cover; }
  .status { margin-top:10px; padding:10px 12px; border-radius:10px; background:#0f172a; font-size:13px; color:#a5f3fc; line-height:1.4; }
  .hint { margin-top:10px; padding:10px 12px; border-radius:10px; background:#1e1b0f; border:1px solid #785d1a; font-size:12px; color:#fde68a; display:none; line-height:1.45; }
</style>
</head>
<body>
<div class="card">
  <h1>LoopCast Wireless Camera</h1>
  <div class="pill">${if (tls) "HTTPS + WSS Live" else "Local HTTP + WS Live"}</div>
  <label>6-Digit Pairing PIN</label>
  <input id="pin" maxlength="6" inputmode="numeric" value="$safePin" placeholder="Enter 6-digit PIN">
  <label>Device Name</label>
  <input id="devName" value="Guest Phone Camera">
  <label>Camera</label>
  <select id="facing">
    <option value="environment">Rear Camera</option>
    <option value="user">Front Camera</option>
  </select>
  <label>Resolution</label>
  <select id="res">
    <option value="1280x720">720p HD (1280x720)</option>
    <option value="854x480">480p SD (854x480)</option>
    <option value="640x360">360p Low-Latency (640x360)</option>
  </select>
  <label><input id="micToggle" type="checkbox" checked style="width:auto;margin-right:6px;">Send Microphone Audio</label>
  <button id="joinBtn" class="primary" onclick="requestJoin()">Connect to LoopCast Studio</button>
  <button id="snapBtn" class="secondary" style="display:none;" onclick="document.getElementById('camFile').click()">Capture &amp; Send Camera Frame</button>
  <input id="camFile" type="file" accept="image/*" capture="environment" style="display:none;" onchange="sendCapturedFile(this)">
  <button id="discBtn" class="danger" style="display:none;" onclick="disconnectCam()">Disconnect Camera</button>
  <div id="status" class="status">Connected to local server. Tap Connect to pair.</div>
  <div id="httpHint" class="hint"></div>
  <video id="preview" autoplay playsinline muted></video>
</div>
<script>
let mediaStream = null;
let ws = null;
let sessionToken = "";
let frameTimer = null;
let liveCameraAvailable = false;

async function requestJoin() {
  const statusEl = document.getElementById('status');
  const hintEl = document.getElementById('httpHint');
  const pin = document.getElementById('pin').value.trim();
  const deviceName = document.getElementById('devName').value.trim();
  const cameraFacing = document.getElementById('facing').value;
  const resolution = document.getElementById('res').value;
  const micEnabled = document.getElementById('micToggle').checked;
  const [w, h] = resolution.split('x').map(Number);

  liveCameraAvailable = false;
  if (navigator.mediaDevices && navigator.mediaDevices.getUserMedia) {
    try {
      mediaStream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: cameraFacing, width: { ideal: w }, height: { ideal: h }, frameRate: { ideal: 24 } },
        audio: micEnabled
      });
      document.getElementById('preview').srcObject = mediaStream;
      liveCameraAvailable = true;
      hintEl.style.display = 'none';
    } catch (e) {
      statusEl.textContent = "Camera permission note: " + e.message + " — continuing with HTTP pairing...";
    }
  } else {
    hintEl.style.display = 'block';
    hintEl.innerHTML = 'Your browser restricts live HTTP camera streams on LAN IPs. You can still pair & send frames below, or open <b>chrome://flags/#unsafely-treat-insecure-origin-as-secure</b> and add <b>' + location.origin + '</b> for 24fps live video.';
  }

  statusEl.textContent = "Submitting PIN & waiting for Main Device Allow...";
  const res = await fetch('/api/cam/join-request', {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify({ pin, deviceName, cameraFacing, resolution, micEnabled: liveCameraAvailable && micEnabled })
  });
  const data = await res.json();
  if (!res.ok || !data.ok) {
    statusEl.textContent = data.message || "Join rejected";
    return;
  }
  pollApproval(data.requestId, w, h, liveCameraAvailable && micEnabled);
}

async function pollApproval(requestId, w, h, micEnabled) {
  const statusEl = document.getElementById('status');
  const timer = setInterval(async () => {
    const r = await fetch('/api/cam/join-status?requestId=' + encodeURIComponent(requestId));
    const st = await r.json();
    if (st.status === 'APPROVED') {
      clearInterval(timer);
      sessionToken = st.token;
      document.getElementById('joinBtn').style.display = 'none';
      document.getElementById('discBtn').style.display = 'block';
      if (liveCameraAvailable) {
        statusEl.textContent = "Approved! Streaming live video to LoopCast Studio...";
        startWsStream(st.token, w, h, micEnabled);
      } else {
        statusEl.textContent = "Approved! Tap 'Capture & Send Camera Frame' below to send live photos to LoopCast.";
        document.getElementById('snapBtn').style.display = 'block';
      }
    } else if (st.status === 'REJECTED') {
      clearInterval(timer);
      statusEl.textContent = "Connection declined on Main Device.";
      stopTracks();
    }
  }, 1200);
}

async function sendCapturedFile(input) {
  if (!input.files || !input.files[0] || !sessionToken) return;
  const statusEl = document.getElementById('status');
  statusEl.textContent = "Uploading camera frame...";
  try {
    const file = input.files[0];
    const buf = await file.arrayBuffer();
    const resp = await fetch('/api/cam/frame?token=' + encodeURIComponent(sessionToken), {
      method: 'POST',
      headers: {'Content-Type': 'image/jpeg'},
      body: buf
    });
    if (resp.ok) {
      statusEl.textContent = "Frame sent live to LoopCast Studio! Tap again to update.";
    } else {
      statusEl.textContent = "Upload failed (HTTP " + resp.status + ")";
    }
  } catch (e) {
    statusEl.textContent = "Upload error: " + e.message;
  }
  input.value = "";
}

function startWsStream(token, w, h, micEnabled) {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  ws = new WebSocket(proto + '//' + location.host + '/ws/cam/ingest?token=' + encodeURIComponent(token));
  ws.binaryType = 'arraybuffer';
  const video = document.getElementById('preview');
  const canvas = document.createElement('canvas');
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext('2d');

  ws.onopen = () => {
    frameTimer = setInterval(() => {
      if (!ws || ws.readyState !== 1 || video.readyState < 2) return;
      ctx.drawImage(video, 0, 0, w, h);
      canvas.toBlob(async (blob) => {
        if (!blob || !ws || ws.readyState !== 1) return;
        const ab = await blob.arrayBuffer();
        const pkt = new Uint8Array(ab.byteLength + 1);
        pkt[0] = 0x01;
        pkt.set(new Uint8Array(ab), 1);
        ws.send(pkt.buffer);
      }, 'image/jpeg', 0.72);
    }, 66);

    if (micEnabled && mediaStream && mediaStream.getAudioTracks().length > 0) {
      try {
        const ac = new (window.AudioContext || window.webkitAudioContext)({ sampleRate: 48000 });
        const src = ac.createMediaStreamSource(mediaStream);
        const proc = ac.createScriptProcessor(1024, 1, 1);
        proc.onaudioprocess = (ev) => {
          if (!ws || ws.readyState !== 1) return;
          const inp = ev.inputBuffer.getChannelData(0);
          const pkt = new Uint8Array(1 + inp.length * 2);
          pkt[0] = 0x02;
          const view = new DataView(pkt.buffer, 1);
          for (let i = 0; i < inp.length; i++) {
            const s = Math.max(-1, Math.min(1, inp[i]));
            view.setInt16(i * 2, s < 0 ? s * 0x8000 : s * 0x7FFF, true);
          }
          ws.send(pkt.buffer);
        };
        src.connect(proc);
        proc.connect(ac.destination);
      } catch (_) {}
    }
  };
  ws.onclose = () => {
    document.getElementById('status').textContent = "Disconnected from LoopCast Studio.";
    document.getElementById('joinBtn').style.display = 'block';
    document.getElementById('discBtn').style.display = 'none';
    document.getElementById('snapBtn').style.display = 'none';
  };
}

function stopTracks() {
  if (frameTimer) { clearInterval(frameTimer); frameTimer = null; }
  if (mediaStream) { mediaStream.getTracks().forEach(t => t.stop()); mediaStream = null; }
}

async function disconnectCam() {
  stopTracks();
  if (ws) { ws.close(); ws = null; }
  if (sessionToken) {
    await fetch('/api/cam/disconnect', {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({ token: sessionToken })
    }).catch(() => {});
  }
  document.getElementById('status').textContent = "Disconnected.";
  document.getElementById('joinBtn').style.display = 'block';
  document.getElementById('discBtn').style.display = 'none';
  document.getElementById('snapBtn').style.display = 'none';
}
</script>
</body>
</html>"""
    }

    companion object {
        const val DEFAULT_PORT = 8792

        fun generateSixDigitPin(): String {
            val code = 100_000 + SecureRandom().nextInt(900_000)
            return code.toString()
        }
    }
}
