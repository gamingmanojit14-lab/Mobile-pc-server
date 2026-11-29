package com.example.engine

import android.content.Context
import android.net.Uri
import com.example.model.PcInstallerServerStatus
import com.example.security.InputValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Mode 3: Temporary Local LAN HTTP Installer Server running on the Android device.
 * Delivers the bundled `pc-server` package (`loopcast-pc-server.zip`, `install_linux_mac.sh`,
 * and `install_windows.ps1`) to a PC on the same private LAN behind a 6-digit session PIN.
 */
class PcInstallerHttpServer(
    private val context: Context,
    private val assetPrefix: String = "pc-server"
) {

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val servedCounter = AtomicInteger(0)

    private val _status = MutableStateFlow(PcInstallerServerStatus())
    val status: StateFlow<PcInstallerServerStatus> = _status.asStateFlow()

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(
        scope: CoroutineScope,
        preferredPort: Int = DEFAULT_PORT,
        bindHostOverride: String? = null
    ): PcInstallerServerStatus {
        if (isRunning && serverSocket != null) return _status.value

        val bindIp = bindHostOverride?.takeIf { InputValidator.isPrivateLanHost(it) }
            ?: LanMediaServer.findLocalLanIpv4()
            ?: "127.0.0.1"
        val pin = generateSixDigitPin()

        val socket = runCatching {
            ServerSocket(preferredPort, 16, InetAddress.getByName(bindIp))
        }.getOrElse {
            runCatching { ServerSocket(0, 16, InetAddress.getByName(bindIp)) }.getOrNull()
        }

        if (socket == null) {
            val errStatus = PcInstallerServerStatus(
                running = false,
                lastError = "Unable to bind LAN HTTP installer port on $bindIp."
            )
            _status.value = errStatus
            return errStatus
        }

        serverSocket = socket
        isRunning = true
        servedCounter.set(0)
        val actualPort = socket.localPort
        val baseUrl = "http://$bindIp:$actualPort"
        val runningStatus = PcInstallerServerStatus(
            running = true,
            bindIp = bindIp,
            port = actualPort,
            baseUrl = "$baseUrl/?pin=$pin",
            downloadZipUrl = "$baseUrl/loopcast-pc-server.zip?pin=$pin",
            linuxInstallUrl = "$baseUrl/install_linux_mac.sh?pin=$pin",
            windowsInstallUrl = "$baseUrl/install_windows.ps1?pin=$pin",
            sessionPin = pin,
            activeDownloadsServed = 0,
            lastError = null
        )
        _status.value = runningStatus

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && isRunning) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) { handleClient(client) }
            }
        }
        return runningStatus
    }

    fun stop() {
        isRunning = false
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _status.value = PcInstallerServerStatus(running = false)
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 15_000
            val peerHost = client.inetAddress?.hostAddress.orEmpty()
            val peerAllowed = client.inetAddress?.isLoopbackAddress == true ||
                InputValidator.isPrivateLanHost(peerHost)
            val out = client.getOutputStream()
            if (!peerAllowed) {
                writeTextResponse(out, 403, "Forbidden", "text/plain", "Private LAN clients only.")
                return
            }

            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            // Drain headers
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            if (method != "GET" && method != "HEAD") {
                writeTextResponse(out, 405, "Method Not Allowed", "text/plain", "Only GET/HEAD supported.")
                return
            }

            val parsedUri = Uri.parse("http://local$rawTarget")
            val path = parsedUri.path ?: "/"
            val pinParam = parsedUri.getQueryParameter("pin")?.trim().orEmpty()
            val current = _status.value

            when (path) {
                "/health" -> {
                    val json = JSONObject().apply {
                        put("running", isRunning)
                        put("version", "1.0.0")
                        put("served", servedCounter.get())
                    }.toString()
                    writeTextResponse(out, 200, "OK", "application/json", json, headOnly = method == "HEAD")
                }
                "/" -> {
                    val authorized = pinParam == current.sessionPin
                    val html = renderInstallerPortalHtml(current, authorized, pinParam.isNotEmpty() && !authorized)
                    writeTextResponse(out, 200, "OK", "text/html; charset=utf-8", html, headOnly = method == "HEAD")
                }
                "/loopcast-pc-server.zip" -> {
                    if (pinParam != current.sessionPin) {
                        writeTextResponse(out, 401, "Unauthorized", "text/plain", "Valid 6-digit session PIN required.")
                        return
                    }
                    val zipBytes = buildPcServerZipBytes()
                    incrementServedCount()
                    writeBinaryResponse(
                        out = out,
                        contentType = "application/zip",
                        filename = "loopcast-pc-server.zip",
                        payload = zipBytes,
                        headOnly = method == "HEAD"
                    )
                }
                "/install_linux_mac.sh" -> {
                    if (pinParam != current.sessionPin) {
                        writeTextResponse(out, 401, "Unauthorized", "text/plain", "Valid 6-digit session PIN required.")
                        return
                    }
                    val bytes = readAssetBytes("install_linux_mac.sh")
                    incrementServedCount()
                    writeBinaryResponse(
                        out = out,
                        contentType = "text/x-shellscript",
                        filename = "install_linux_mac.sh",
                        payload = bytes,
                        headOnly = method == "HEAD"
                    )
                }
                "/install_windows.ps1" -> {
                    if (pinParam != current.sessionPin) {
                        writeTextResponse(out, 401, "Unauthorized", "text/plain", "Valid 6-digit session PIN required.")
                        return
                    }
                    val bytes = readAssetBytes("install_windows.ps1")
                    incrementServedCount()
                    writeBinaryResponse(
                        out = out,
                        contentType = "text/plain; charset=utf-8",
                        filename = "install_windows.ps1",
                        payload = bytes,
                        headOnly = method == "HEAD"
                    )
                }
                else -> {
                    writeTextResponse(out, 404, "Not Found", "text/plain", "Unknown installer endpoint.")
                }
            }
        }
    }

    private fun incrementServedCount() {
        val next = servedCounter.incrementAndGet()
        synchronized(this) {
            _status.value = _status.value.copy(activeDownloadsServed = next)
        }
    }

    fun buildPcServerZipBytes(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            BUNDLED_FILES.forEach { relPath ->
                val data = readAssetBytes(relPath)
                zos.putNextEntry(ZipEntry("pc-server/$relPath"))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun readAssetBytes(relativePath: String): ByteArray {
        val fullAssetPath = "$assetPrefix/$relativePath"
        return context.assets.open(fullAssetPath).use { it.readBytes() }
    }

    private fun writeTextResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String,
        headOnly: Boolean = false
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        if (!headOnly) {
            out.write(bytes)
        }
        out.flush()
    }

    private fun writeBinaryResponse(
        out: OutputStream,
        contentType: String,
        filename: String,
        payload: ByteArray,
        headOnly: Boolean = false
    ) {
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Disposition: attachment; filename=\"$filename\"\r\n" +
            "Content-Length: ${payload.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        if (!headOnly) {
            out.write(payload)
        }
        out.flush()
    }

    private fun renderInstallerPortalHtml(
        status: PcInstallerServerStatus,
        authorized: Boolean,
        wrongPin: Boolean
    ): String {
        val bodySection = if (!authorized) {
            """
            <div class="card">
              <h2>Enter Session PIN Shown on LoopCast Android</h2>
              ${if (wrongPin) "<p class='err'>Invalid session PIN. Check the 6-digit PIN in your phone's LoopCast app.</p>" else ""}
              <form method="get" action="/">
                <input name="pin" type="text" placeholder="6-digit PIN" maxlength="6" pattern="[0-9]{6}" required />
                <button type="submit">Unlock PC Installer Package</button>
              </form>
            </div>
            """.trimIndent()
        } else {
            val pin = status.sessionPin
            """
            <div class="card">
              <h2>1. Download LoopCast PC Server Package</h2>
              <p>Downloads the complete Python FastAPI + FFmpeg + yt-dlp PC engine directly from your phone over LAN.</p>
              <p><a class="btn" href="/loopcast-pc-server.zip?pin=$pin">Download loopcast-pc-server.zip</a></p>
              <p>
                <a class="btn sec" href="/install_windows.ps1?pin=$pin">Windows Script (install_windows.ps1)</a>
                <a class="btn sec" href="/install_linux_mac.sh?pin=$pin">Linux / macOS Script (install_linux_mac.sh)</a>
              </p>
            </div>
            <div class="card">
              <h2>2. Install &amp; Launch on PC</h2>
              <p><b>Windows PowerShell:</b> Extract ZIP, open folder in PowerShell, run <code>.\install_windows.ps1</code>, then <code>python run_server.py</code>.</p>
              <p><b>Linux / macOS:</b> Extract ZIP, open terminal in folder, run <code>chmod +x install_linux_mac.sh &amp;&amp; ./install_linux_mac.sh</code>, then <code>python3 run_server.py</code>.</p>
              <p>Once started, enter the PC's 6-digit pairing code in LoopCast Android and click <b>Approve</b> on the PC dashboard (<code>http://localhost:8765/dashboard</code>).</p>
            </div>
            """.trimIndent()
        }

        return """<!doctype html>
<html>
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>LoopCast PC Server Installer Portal</title>
  <style>
    body{background:#090c12;color:#f1f5fa;font-family:system-ui,sans-serif;max-width:740px;margin:32px auto;padding:0 16px;}
    .card{background:#111622;border:1px solid #263147;border-radius:14px;padding:18px;margin-bottom:16px;}
    .btn{display:inline-block;background:#00d4ff;color:#051018;font-weight:700;padding:10px 16px;border-radius:10px;text-decoration:none;margin:6px 8px 6px 0;}
    .btn.sec{background:#1e293b;color:#f1f5fa;border:1px solid #334155;}
    input{background:#090c12;color:#fff;border:1px solid #334155;border-radius:8px;padding:10px;font-size:16px;letter-spacing:3px;width:160px;}
    button{background:#00d4ff;color:#051018;border:none;border-radius:8px;padding:10px 16px;font-weight:700;cursor:pointer;margin-left:8px;}
    code{background:#1e293b;padding:2px 6px;border-radius:5px;font-size:13px;}
    .err{color:#f87171;font-weight:600;}
  </style>
</head>
<body>
  <h1>LoopCast Studio — PC Server LAN Installer</h1>
  <p>Mobile delivery server active on <code>${status.bindIp}:${status.port}</code></p>
  $bodySection
</body>
</html>"""
    }

    companion object {
        const val DEFAULT_PORT = 8788

        val BUNDLED_FILES = listOf(
            "run_server.py",
            "requirements.txt",
            "install_linux_mac.sh",
            "install_windows.ps1",
            "loopcast_server/__init__.py",
            "loopcast_server/database.py",
            "loopcast_server/hardware.py",
            "loopcast_server/security.py",
            "loopcast_server/ffmpeg_engine.py",
            "loopcast_server/main.py",
            "loopcast_server/ytdlp_engine.py"
        )

        private fun generateSixDigitPin(): String =
            (100000 + SecureRandom().nextInt(900000)).toString()
    }
}
