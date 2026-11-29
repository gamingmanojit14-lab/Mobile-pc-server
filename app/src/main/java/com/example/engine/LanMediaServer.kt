package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Embedded authenticated HTTP/1.1 local-network media server for Method B (Direct LAN Media Access).
 * Serves registered Android SAF media URIs to the paired PC Server with full byte-range (206 Partial Content)
 * seeking support without requiring a permanent file copy.
 * Strictly binds only to a local Wi-Fi IPv4 interface and enforces Bearer token authentication.
 */
class LanMediaServer(private val context: Context) {

    private val registeredMedia = ConcurrentHashMap<String, Uri>()
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var bindIp: String = ""
        private set

    @Volatile
    var port: Int = DEFAULT_PORT
        private set

    @Volatile
    var sessionToken: String = generateToken()
        private set

    fun registerMedia(mediaUuid: String, uri: Uri): String? {
        registeredMedia[mediaUuid] = uri
        if (!isRunning || bindIp.isBlank()) return null
        return "http://$bindIp:$port/media/$mediaUuid?token=$sessionToken"
    }

    fun start(scope: CoroutineScope, preferredPort: Int = DEFAULT_PORT): String? {
        if (isRunning) return "http://$bindIp:$port"
        val wifiIp = findLocalLanIpv4() ?: return null
        sessionToken = generateToken()
        val socket = runCatching {
            ServerSocket(preferredPort, 16, java.net.InetAddress.getByName(wifiIp))
        }.getOrElse {
            runCatching { ServerSocket(0, 16, java.net.InetAddress.getByName(wifiIp)) }.getOrNull()
        } ?: return null

        serverSocket = socket
        bindIp = wifiIp
        port = socket.localPort
        isRunning = true

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && isRunning) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) { handleClient(client) }
            }
        }
        return "http://$bindIp:$port"
    }

    fun stop() {
        isRunning = false
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val out = client.getOutputStream()

            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            // Authenticate via Bearer header or session query token
            val queryToken = Uri.parse("http://local$rawTarget").getQueryParameter("token")
            val authHeader = headers["authorization"]?.removePrefix("Bearer ")?.trim()
            if (queryToken != sessionToken && authHeader != sessionToken) {
                writeSimpleResponse(out, 401, "Unauthorized", "Authentication required.")
                return
            }

            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(out, 405, "Method Not Allowed", "Only GET/HEAD supported.")
                return
            }

            val pathOnly = rawTarget.substringBefore("?")
            if (!pathOnly.startsWith("/media/")) {
                writeSimpleResponse(out, 404, "Not Found", "Unknown endpoint.")
                return
            }
            val mediaUuid = pathOnly.removePrefix("/media/").trim()
            val uri = registeredMedia[mediaUuid]
            if (uri == null) {
                writeSimpleResponse(out, 404, "Not Found", "Media not registered.")
                return
            }

            val fileSize = queryFileSize(uri)
            val mimeType = context.contentResolver.getType(uri) ?: "video/mp4"
            val rangeHeader = headers["range"]

            var rangeStart = 0L
            var rangeEnd = if (fileSize > 0L) fileSize - 1L else -1L
            var isPartial = false

            if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=") && fileSize > 0L) {
                val rangeSpec = rangeHeader.removePrefix("bytes=").substringBefore(",")
                val bounds = rangeSpec.split("-")
                val startParsed = bounds.getOrNull(0)?.toLongOrNull()
                val endParsed = bounds.getOrNull(1)?.toLongOrNull()
                if (startParsed != null && startParsed in 0 until fileSize) {
                    rangeStart = startParsed
                    rangeEnd = (endParsed ?: (fileSize - 1L)).coerceIn(rangeStart, fileSize - 1L)
                    isPartial = true
                }
            }

            val contentLength = if (fileSize > 0L) (rangeEnd - rangeStart + 1L) else -1L
            val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            val headerBlock = buildString {
                append("$statusLine\r\n")
                append("Content-Type: $mimeType\r\n")
                append("Accept-Ranges: bytes\r\n")
                if (contentLength >= 0L) append("Content-Length: $contentLength\r\n")
                if (isPartial && fileSize > 0L) {
                    append("Content-Range: bytes $rangeStart-$rangeEnd/$fileSize\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            out.write(headerBlock.toByteArray(Charsets.US_ASCII))

            if (method == "HEAD") {
                out.flush()
                return
            }

            context.contentResolver.openInputStream(uri)?.use { stream ->
                if (rangeStart > 0L) {
                    var skipped = 0L
                    while (skipped < rangeStart) {
                        val s = stream.skip(rangeStart - skipped)
                        if (s <= 0L) break
                        skipped += s
                    }
                }
                val buffer = ByteArray(64 * 1024)
                var remaining = if (contentLength >= 0L) contentLength else Long.MAX_VALUE
                while (remaining > 0L) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = stream.read(buffer, 0, toRead)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    if (contentLength >= 0L) remaining -= read
                }
                out.flush()
            }
        }
    }

    private fun writeSimpleResponse(out: java.io.OutputStream, code: Int, reason: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $code $reason\r\nContent-Type: text/plain\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun queryFileSize(uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx)
            }
        }
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
    }

    companion object {
        const val DEFAULT_PORT = 8922

        fun findLocalLanIpv4(): String? {
            return runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            return addr.hostAddress
                        }
                    }
                }
                null
            }.getOrNull()
        }

        private fun generateToken(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
