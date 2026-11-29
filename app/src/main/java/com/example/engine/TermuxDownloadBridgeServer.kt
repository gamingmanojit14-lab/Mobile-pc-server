package com.example.engine

import com.example.model.ActiveDownloadProgress
import com.example.model.DownloadMode
import com.example.storage.PersonalMediaStorageManager
import com.example.storage.VerifiedMediaInfo
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class TransferredMediaFile(
    val taskId: String,
    val localLibraryFile: File,
    val extension: String,
    val fileSizeBytes: Long,
    val sha256Hex: String,
    val verification: VerifiedMediaInfo
)

data class BridgeJobRegistration(
    val taskId: String,
    val bridgeBaseUrl: String,
    val bearerToken: String
)

data class OutboundMediaRegistration(
    val mediaKey: String,
    val bridgeBaseUrl: String,
    val bearerToken: String,
    val targetFileName: String,
    val expectedSizeBytes: Long
)

/**
 * Loopback-only (`127.0.0.1`) authenticated Termux-to-LoopCast file transfer and live progress bridge.
 *
 * Why this architecture is required:
 * Android sandboxing prevents LoopCast APK from directly reading Termux's private filesystem
 * (`/data/data/com.termux/files/home/loopcast/downloads`). Instead, Termux's download worker:
 *  1. Verifies bridge readiness via `GET /health`.
 *  2. Streams real-time yt-dlp progress via `POST /progress/<taskId>` (and receives cancel signals).
 *  3. Streams the finished media file via `PUT /upload/<taskId>` (fixed `Content-Length` or HTTP
 *     `Transfer-Encoding: chunked`, with optional `Expect: 100-continue` pre-validation) + SHA-256.
 *  4. LoopCast checks free storage, streams to `loopcast_temp_staging/<taskId>.part` in 64KB chunks,
 *     verifies byte count + SHA-256 + playable media container header, and atomically moves the
 *     verified file into LoopCast's private `loopcast_personal_library` directory before returning HTTP 200 OK.
 *
 * Security:
 * - Strictly bound to IPv4 `127.0.0.1` — never exposed to Wi-Fi/LAN or mismatched IPv6 `::1`.
 * - Every job uses a fresh 256-bit `SecureRandom` Bearer token compared in constant time.
 */
class TermuxDownloadBridgeServer(
    private val storageManager: PersonalMediaStorageManager
) {
    private data class ActiveJobContext(
        val taskId: String,
        val title: String,
        val url: String,
        val mode: DownloadMode,
        val resolutionLabel: String,
        val bearerTokenBytes: ByteArray,
        val onProgress: (ActiveDownloadProgress) -> Unit,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var transferredFile: TransferredMediaFile? = null,
        @Volatile var transferError: String? = null
    )

    private data class OutboundMediaEntry(
        val mediaKey: String,
        val bearerTokenBytes: ByteArray,
        val contentType: String,
        val totalBytes: Long,
        val streamOpener: () -> InputStream?
    )

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(false)
    private val jobs = ConcurrentHashMap<String, ActiveJobContext>()
    private val outboundEntries = ConcurrentHashMap<String, OutboundMediaEntry>()
    private val secureRandom = SecureRandom()

    val isRunning: Boolean
        get() = running.get() && serverSocket?.let { !it.isClosed } == true

    val port: Int
        get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun ensureStarted(): Int {
        val current = serverSocket
        if (running.get() && current != null && !current.isClosed) {
            if (verifyListening(timeoutMs = 1500)) {
                return current.localPort
            }
            // Existing socket stopped responding — restart cleanly
            runCatching { current.close() }
            serverSocket = null
            running.set(false)
        }

        val ipv4Loopback = InetAddress.getByAddress("127.0.0.1", byteArrayOf(127, 0, 0, 1))
        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(ipv4Loopback, 0), 32)
        }
        serverSocket = socket
        running.set(true)
        executor.execute { acceptLoop(socket) }

        if (!verifyListening(timeoutMs = 3000)) {
            throw IllegalStateException("TermuxDownloadBridgeServer failed health verification on 127.0.0.1:${socket.localPort}")
        }
        return socket.localPort
    }

    /**
     * Performs a real loopback TCP + HTTP `GET /health` check against `127.0.0.1:port`.
     */
    fun verifyListening(timeoutMs: Int = 2000): Boolean {
        val listenPort = port
        if (!running.get() || listenPort <= 0) return false
        return runCatching {
            Socket().use { probe ->
                probe.connect(InetSocketAddress("127.0.0.1", listenPort), timeoutMs)
                probe.soTimeout = timeoutMs
                val out = probe.getOutputStream()
                out.write("GET /health HTTP/1.1\r\nHost: 127.0.0.1:$listenPort\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                val statusLine = readAsciiLine(BufferedInputStream(probe.getInputStream(), 1024)).orEmpty()
                statusLine.contains("200")
            }
        }.getOrDefault(false)
    }

    fun registerJob(
        taskId: String,
        title: String,
        url: String,
        mode: DownloadMode,
        resolutionLabel: String,
        onProgress: (ActiveDownloadProgress) -> Unit
    ): BridgeJobRegistration {
        val safeId = sanitizeTaskId(taskId)
        val listenPort = ensureStarted()
        val tokenBytes = ByteArray(32)
        secureRandom.nextBytes(tokenBytes)
        val tokenHex = tokenBytes.joinToString("") { "%02x".format(it) }
        jobs[safeId] = ActiveJobContext(
            taskId = safeId,
            title = title,
            url = url,
            mode = mode,
            resolutionLabel = resolutionLabel,
            bearerTokenBytes = tokenHex.toByteArray(Charsets.UTF_8),
            onProgress = onProgress
        )
        return BridgeJobRegistration(
            taskId = safeId,
            bridgeBaseUrl = "http://127.0.0.1:$listenPort",
            bearerToken = tokenHex
        )
    }

    fun requestCancel(taskId: String) {
        jobs[sanitizeTaskId(taskId)]?.cancelled?.set(true)
    }

    fun isCancelled(taskId: String): Boolean = jobs[sanitizeTaskId(taskId)]?.cancelled?.get() == true

    fun consumeTransferredFile(taskId: String): Pair<TransferredMediaFile?, String?> {
        val safeId = sanitizeTaskId(taskId)
        val job = jobs.remove(safeId) ?: return null to "Download transfer session not found ($safeId)."
        return job.transferredFile to job.transferError
    }

    fun unregisterJob(taskId: String) {
        jobs.remove(sanitizeTaskId(taskId))
    }

    fun registerOutboundFile(
        mediaKey: String,
        targetFileName: String,
        file: File,
        contentType: String = "application/octet-stream"
    ): OutboundMediaRegistration {
        val length = if (file.exists() && file.isFile) file.length() else -1L
        return registerOutboundStream(
            mediaKey = mediaKey,
            targetFileName = targetFileName,
            totalBytes = length,
            contentType = contentType,
            streamOpener = { if (file.exists() && file.canRead()) file.inputStream() else null }
        )
    }

    fun registerOutboundBytes(
        mediaKey: String,
        targetFileName: String,
        bytes: ByteArray,
        contentType: String = "text/plain; charset=utf-8"
    ): OutboundMediaRegistration {
        return registerOutboundStream(
            mediaKey = mediaKey,
            targetFileName = targetFileName,
            totalBytes = bytes.size.toLong(),
            contentType = contentType,
            streamOpener = { bytes.inputStream() }
        )
    }

    fun registerOutboundStream(
        mediaKey: String,
        targetFileName: String,
        totalBytes: Long,
        contentType: String = "application/octet-stream",
        streamOpener: () -> InputStream?
    ): OutboundMediaRegistration {
        val safeKey = sanitizeTaskId(mediaKey)
        val listenPort = ensureStarted()
        val tokenBytes = ByteArray(32)
        secureRandom.nextBytes(tokenBytes)
        val tokenHex = tokenBytes.joinToString("") { "%02x".format(it) }
        outboundEntries[safeKey] = OutboundMediaEntry(
            mediaKey = safeKey,
            bearerTokenBytes = tokenHex.toByteArray(Charsets.UTF_8),
            contentType = contentType,
            totalBytes = totalBytes,
            streamOpener = streamOpener
        )
        return OutboundMediaRegistration(
            mediaKey = safeKey,
            bridgeBaseUrl = "http://127.0.0.1:$listenPort",
            bearerToken = tokenHex,
            targetFileName = targetFileName,
            expectedSizeBytes = totalBytes
        )
    }

    fun unregisterOutbound(mediaKey: String) {
        outboundEntries.remove(sanitizeTaskId(mediaKey))
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        jobs.clear()
        outboundEntries.clear()
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            try {
                val client = server.accept()
                executor.execute { handleClient(client) }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        var matchedJob: ActiveJobContext? = null
        var responseSent = false
        socket.use { client ->
            runCatching {
                client.soTimeout = SOCKET_IO_TIMEOUT_MS
                client.tcpNoDelay = true
            }
            val output = client.getOutputStream()
            try {
                val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeErrorResponse(output, 400, "Bad Request", "Malformed request line")
                    responseSent = true
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                val path = parts[1].substringBefore('?')

                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase(Locale.US)
                        val value = line.substring(colon + 1).trim()
                        headers[key] = value
                    }
                }

                if (method == "GET" && path == "/health") {
                    val body = JSONObject().apply {
                        put("ok", true)
                        put("host", "127.0.0.1")
                        put("port", port)
                        put("running", isRunning)
                    }.toString()
                    writeJsonResponse(output, 200, "OK", body)
                    responseSent = true
                    return
                }

                val segments = path.trimStart('/').split('/')
                if (segments.size != 2) {
                    writeErrorResponse(output, 404, "Not Found", "Unknown endpoint: $path")
                    responseSent = true
                    return
                }
                val action = segments[0]
                val taskId = sanitizeTaskId(segments[1])

                if (action == "outbound") {
                    val outbound = outboundEntries[taskId]
                    if (outbound == null) {
                        writeErrorResponse(output, 404, "Not Found", "Unknown outbound media session: $taskId")
                        responseSent = true
                        return
                    }
                    val authHeader = headers["authorization"].orEmpty()
                    val suppliedToken = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
                        authHeader.substring(7).trim()
                    } else ""
                    val authorized = suppliedToken.isNotEmpty() && MessageDigest.isEqual(
                        suppliedToken.toByteArray(Charsets.UTF_8),
                        outbound.bearerTokenBytes
                    )
                    if (!authorized) {
                        writeErrorResponse(output, 401, "Unauthorized", "Invalid bridge authorization token for outbound media $taskId")
                        responseSent = true
                        return
                    }
                    if (method == "GET" || method == "HEAD") {
                        handleOutboundMediaGet(output, headers, outbound, headOnly = method == "HEAD")
                        responseSent = true
                    } else {
                        writeErrorResponse(output, 405, "Method Not Allowed", "Method $method not allowed on /outbound")
                        responseSent = true
                    }
                    return
                }

                val job = jobs[taskId]
                if (job == null) {
                    writeErrorResponse(output, 404, "Not Found", "Unknown task session: $taskId")
                    responseSent = true
                    return
                }
                matchedJob = job

                // Constant-time Bearer token validation
                val authHeader = headers["authorization"].orEmpty()
                val suppliedToken = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
                    authHeader.substring(7).trim()
                } else ""
                val authorized = suppliedToken.isNotEmpty() && MessageDigest.isEqual(
                    suppliedToken.toByteArray(Charsets.UTF_8),
                    job.bearerTokenBytes
                )
                if (!authorized) {
                    val errMsg = "Invalid bridge authorization token for task $taskId"
                    if (action == "upload") job.transferError = errMsg
                    writeErrorResponse(output, 401, "Unauthorized", errMsg)
                    responseSent = true
                    return
                }

                when {
                    method == "POST" && action == "progress" -> {
                        handleProgressPost(input, output, headers, job)
                        responseSent = true
                    }
                    method == "PUT" && action == "upload" -> {
                        handleMediaUploadPut(client, input, output, headers, job)
                        responseSent = true
                    }
                    else -> {
                        writeErrorResponse(output, 405, "Method Not Allowed", "Method $method not allowed on /$action")
                        responseSent = true
                    }
                }
            } catch (t: Throwable) {
                val msg = "Bridge server error: ${t.message ?: t::class.java.simpleName}"
                matchedJob?.let {
                    if (it.transferError.isNullOrBlank()) {
                        it.transferError = msg
                    }
                }
                if (!responseSent) {
                    writeErrorResponse(output, 500, "Internal Server Error", msg)
                }
            }
        }
    }

    private fun handleOutboundMediaGet(
        output: OutputStream,
        headers: Map<String, String>,
        entry: OutboundMediaEntry,
        headOnly: Boolean
    ) {
        val stream = entry.streamOpener()
        if (stream == null) {
            writeErrorResponse(output, 404, "Not Found", "Source media is missing or unreadable on LoopCast.")
            return
        }
        stream.use { inputStream ->
            val total = entry.totalBytes
            val rangeHeader = headers["range"]
            if (total > 0L && rangeHeader != null && rangeHeader.startsWith("bytes=", ignoreCase = true)) {
                val spec = rangeHeader.substring(6).trim().substringBefore(',')
                val parts = spec.split('-', limit = 2)
                val start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val endReq = parts.getOrNull(1)?.toLongOrNull() ?: (total - 1L)
                val end = minOf(endReq, total - 1L)
                if (start < 0L || start >= total || end < start) {
                    val h = buildString {
                        append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                        append("Content-Range: bytes */$total\r\n")
                        append("Content-Length: 0\r\n")
                        append("Connection: close\r\n\r\n")
                    }.toByteArray(Charsets.US_ASCII)
                    output.write(h)
                    output.flush()
                    return
                }
                val sliceLen = (end - start) + 1L
                var skipped = 0L
                while (skipped < start) {
                    val s = inputStream.skip(start - skipped)
                    if (s > 0L) {
                        skipped += s
                    } else {
                        val b = inputStream.read()
                        if (b == -1) break
                        skipped++
                    }
                }
                val h = buildString {
                    append("HTTP/1.1 206 Partial Content\r\n")
                    append("Content-Type: ${entry.contentType}\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Range: bytes $start-$end/$total\r\n")
                    append("Content-Length: $sliceLen\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                output.write(h)
                if (!headOnly) {
                    val buf = ByteArray(64 * 1024)
                    var rem = sliceLen
                    while (rem > 0L) {
                        val n = inputStream.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        rem -= n
                    }
                }
                output.flush()
                return
            }

            if (total >= 0L) {
                val h = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: ${entry.contentType}\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Length: $total\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                output.write(h)
                if (!headOnly) {
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inputStream.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
                output.flush()
            } else {
                // Unknown length fallback (read cleanly without unbounded buffering for normal streams)
                val h = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: ${entry.contentType}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                output.write(h)
                if (!headOnly) {
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inputStream.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
                output.flush()
            }
        }
    }

    private fun handleProgressPost(
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        job: ActiveJobContext
    ) {
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_PROGRESS_BODY_BYTES) ?: 0
        val bodyBytes = readExactBytes(input, contentLength)
        runCatching {
            val bodyText = bodyBytes.toString(Charsets.UTF_8)
            if (bodyText.isNotBlank()) {
                val json = JSONObject(bodyText)
                val rawPct = json.optDouble("percent", 0.0)
                val safePct = if (rawPct.isFinite()) rawPct.toFloat().coerceIn(0f, 100f) else 0f
                val progress = ActiveDownloadProgress(
                    taskId = job.taskId,
                    title = job.title,
                    url = job.url,
                    mode = job.mode,
                    resolutionLabel = job.resolutionLabel,
                    stage = json.optString("stage", "Downloading").ifBlank { "Downloading" },
                    progressPercent = safePct,
                    downloadedBytes = json.optLong("downloaded_bytes", 0L).coerceAtLeast(0L),
                    totalBytes = json.optLong("total_bytes", 0L).coerceAtLeast(0L),
                    speedBytesPerSec = json.optLong("speed_bps", 0L).coerceAtLeast(0L),
                    etaSeconds = json.optLong("eta_sec", -1L),
                    isCancellable = !job.cancelled.get()
                )
                job.onProgress(progress)
            }
        }
        val cancelFlag = job.cancelled.get()
        val respJson = JSONObject().apply {
            put("ok", true)
            put("cancel", cancelFlag)
        }.toString()
        writeJsonResponse(output, 200, "OK", respJson)
    }

    private fun handleMediaUploadPut(
        client: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        job: ActiveJobContext
    ) {
        if (job.cancelled.get()) {
            job.transferError = "Download cancelled by user."
            writeErrorResponse(output, 499, "Client Closed Request", "Download cancelled by user.")
            return
        }

        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase(Locale.US)
        val isChunked = transferEncoding.contains("chunked")
        val declaredContentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val declaredTotalHint = if (!isChunked) {
            declaredContentLength
        } else {
            headers["x-file-size"]?.toLongOrNull()?.takeIf { it > 0L } ?: -1L
        }

        if (!isChunked) {
            if (declaredContentLength <= 0L || declaredContentLength > MAX_UPLOAD_BYTES) {
                val msg = "Invalid upload Content-Length ($declaredContentLength)."
                job.transferError = msg
                writeErrorResponse(output, 400, "Bad Request", msg)
                return
            }
        }

        val spaceCheckBytes = if (declaredTotalHint > 0L) declaredTotalHint else 1L
        if (!storageManager.hasSufficientSpace(spaceCheckBytes)) {
            val msg = "Insufficient device storage to save downloaded file (${spaceCheckBytes / (1024 * 1024)} MB required plus headroom)."
            job.transferError = msg
            writeErrorResponse(output, 507, "Insufficient Storage", msg)
            return
        }

        // Honor HTTP Expect: 100-continue so Python learns about pre-flight validation errors
        // cleanly without getting BrokenPipeError while writing large streams.
        if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
            output.flush()
        }

        val rawExt = headers["x-file-ext"].orEmpty().trim().trimStart('.').lowercase(Locale.US)
        val rawTitleHeader = headers["x-file-title"]?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
        }?.takeIf { it.isNotBlank() } ?: job.title
        val expectedSha256 = headers["x-file-sha256"]?.trim()?.takeIf { it.length == 64 }

        val partFile = storageManager.createStagingPartFile(job.taskId)
        val digest = MessageDigest.getInstance("SHA-256")
        var totalRead = 0L

        val streamResult = runCatching {
            FileOutputStream(partFile).use { fos ->
                val buffer = ByteArray(64 * 1024)
                var lastProgressEmitMs = 0L

                fun emitUploadProgress(force: Boolean = false) {
                    val now = System.currentTimeMillis()
                    val knownTotal = declaredTotalHint.takeIf { it > 0L } ?: totalRead
                    if (force || now - lastProgressEmitMs >= 250L || (declaredTotalHint > 0L && totalRead == declaredTotalHint)) {
                        lastProgressEmitMs = now
                        val pct = if (knownTotal > 0L) {
                            val raw = (totalRead.toDouble() / knownTotal.toDouble()) * 100.0
                            if (raw.isFinite()) raw.toFloat().coerceIn(0f, 100f) else 0f
                        } else 99.5f
                        job.onProgress(
                            ActiveDownloadProgress(
                                taskId = job.taskId,
                                title = job.title,
                                url = job.url,
                                mode = job.mode,
                                resolutionLabel = job.resolutionLabel,
                                stage = "Saving to LoopCast Library",
                                progressPercent = pct,
                                downloadedBytes = totalRead,
                                totalBytes = knownTotal,
                                speedBytesPerSec = 0L,
                                etaSeconds = 0L,
                                isCancellable = false
                            )
                        )
                    }
                }

                if (isChunked) {
                    readChunkedBody(input, buffer) { bytesRead ->
                        if (job.cancelled.get()) {
                            throw InterruptedException("Download cancelled during transfer.")
                        }
                        if (totalRead + bytesRead > MAX_UPLOAD_BYTES) {
                            throw IllegalArgumentException("Chunked upload exceeded maximum allowed file size.")
                        }
                        fos.write(buffer, 0, bytesRead)
                        digest.update(buffer, 0, bytesRead)
                        totalRead += bytesRead
                        emitUploadProgress()
                    }
                } else {
                    while (totalRead < declaredContentLength) {
                        if (job.cancelled.get()) {
                            throw InterruptedException("Download cancelled during transfer.")
                        }
                        val toRead = minOf(buffer.size.toLong(), declaredContentLength - totalRead).toInt()
                        val n = input.read(buffer, 0, toRead)
                        if (n <= 0) break
                        fos.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        totalRead += n
                        emitUploadProgress()
                    }
                }
                fos.flush()
                emitUploadProgress(force = true)
            }
        }

        if (streamResult.isFailure) {
            runCatching { partFile.delete() }
            val err = streamResult.exceptionOrNull()
            val statusCode = if (err is InterruptedException || job.cancelled.get()) 499 else 400
            val reasonText = if (statusCode == 499) "Client Closed Request" else "Bad Request"
            val msg = err?.message ?: "Stream upload failed after $totalRead bytes."
            job.transferError = msg
            writeErrorResponse(output, statusCode, reasonText, msg)
            runCatching { client.shutdownOutput() }
            return
        }

        if ((!isChunked && totalRead != declaredContentLength) || totalRead <= 0L) {
            runCatching { partFile.delete() }
            val reason = "Incomplete file transfer ($totalRead of ${if (isChunked) "chunked stream" else declaredContentLength} bytes received)."
            job.transferError = reason
            writeErrorResponse(output, 400, "Bad Request", reason)
            return
        }

        if (declaredTotalHint > 0L && totalRead != declaredTotalHint) {
            runCatching { partFile.delete() }
            val reason = "Incomplete file transfer ($totalRead of $declaredTotalHint bytes received)."
            job.transferError = reason
            writeErrorResponse(output, 400, "Bad Request", reason)
            return
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (expectedSha256 != null && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            runCatching { partFile.delete() }
            val reason = "File transfer integrity mismatch (SHA-256 verification failed: expected=$expectedSha256 actual=$actualSha)."
            job.transferError = reason
            writeErrorResponse(output, 422, "Unprocessable Entity", reason)
            return
        }

        val resolvedExt = rawExt.ifBlank { "mp4" }
        val (promotedFile, verification) = storageManager.promoteStagingFileToLibrary(
            stagingPartFile = partFile,
            desiredTitle = rawTitleHeader,
            extension = resolvedExt,
            expectedSha256 = actualSha
        )

        if (promotedFile == null || !verification.isValid) {
            val reason = verification.failureReason ?: "Downloaded file failed media verification."
            job.transferError = reason
            writeErrorResponse(output, 422, "Unprocessable Entity", reason)
            return
        }

        job.transferredFile = TransferredMediaFile(
            taskId = job.taskId,
            localLibraryFile = promotedFile,
            extension = resolvedExt,
            fileSizeBytes = verification.fileSizeBytes,
            sha256Hex = actualSha,
            verification = verification
        )
        val successBody = JSONObject().apply {
            put("ok", true)
            put("taskId", job.taskId)
            put("bytes", verification.fileSizeBytes)
            put("sha256", actualSha)
            put("extension", resolvedExt)
            put("libraryPath", promotedFile.name)
        }.toString()
        writeJsonResponse(output, 200, "OK", successBody)
    }

    private inline fun readChunkedBody(
        input: BufferedInputStream,
        buffer: ByteArray,
        onChunkData: (Int) -> Unit
    ) {
        while (true) {
            val sizeLine = readAsciiLine(input)
                ?: throw EOFException("Unexpected EOF reading chunked size header.")
            val hexLen = sizeLine.substringBefore(';').trim()
            val chunkSize = hexLen.toIntOrNull(16)
                ?: throw IllegalArgumentException("Malformed HTTP chunk size: '$sizeLine'")
            if (chunkSize == 0) {
                // Consume trailing headers up to empty line
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            var remaining = chunkSize
            while (remaining > 0) {
                val toRead = minOf(remaining, buffer.size)
                val n = input.read(buffer, 0, toRead)
                if (n <= 0) {
                    throw EOFException("Unexpected EOF inside HTTP chunk ($remaining bytes remaining).")
                }
                onChunkData(n)
                remaining -= n
            }
            // Consume CRLF after chunk payload
            val cr = input.read()
            val lf = if (cr == '\r'.code) input.read() else cr
            if (lf != '\n'.code) {
                throw IllegalArgumentException("Malformed chunk terminator after HTTP chunk.")
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var gotAny = false
        while (true) {
            val b = input.read()
            if (b == -1) return if (gotAny) baos.toString(Charsets.UTF_8.name()).trimEnd('\r') else null
            gotAny = true
            if (b == '\n'.code) break
            if (baos.size() < 8192) baos.write(b)
        }
        return baos.toString(Charsets.UTF_8.name()).trimEnd('\r')
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun writeErrorResponse(output: OutputStream, statusCode: Int, reason: String, errorMessage: String) {
        val body = JSONObject().apply {
            put("ok", false)
            put("status", statusCode)
            put("error", errorMessage)
        }.toString()
        writeJsonResponse(output, statusCode, reason, body)
    }

    private fun writeJsonResponse(output: OutputStream, statusCode: Int, reason: String, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        runCatching {
            output.write(header)
            output.write(bodyBytes)
            output.flush()
        }
    }

    companion object {
        private const val SOCKET_IO_TIMEOUT_MS = 300_000
        private const val MAX_PROGRESS_BODY_BYTES = 16 * 1024
        private const val MAX_UPLOAD_BYTES = 16L * 1024L * 1024L * 1024L // 16 GB cap

        fun sanitizeTaskId(taskId: String): String =
            taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64).ifBlank { "dl_job" }
    }
}
