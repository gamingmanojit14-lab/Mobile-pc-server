package com.example.security

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/**
 * Centralized input validation for URLs, LAN addresses, filenames, and FFmpeg parameters.
 * Prevents path traversal, SSRF, and command injection across both processing engines.
 */
object InputValidator {
    private val SAFE_FILENAME_REGEX = Regex("^[a-zA-Z0-9._\\- ()]+$")
    private val RESOLUTION_REGEX = Regex("^\\d{3,4}x\\d{3,4}$")
    private val CODEC_ALLOWLIST = setOf(
        "libx264", "libx265", "h264_nvenc", "hevc_nvenc", "h264_qsv",
        "h264_amf", "h264_videotoolbox", "h264_vaapi", "h264_mediacodec",
        "copy", "aac", "libmp3lame", "libopus"
    )
    private val FORMAT_ALLOWLIST = setOf("mp4", "mkv", "flv", "webm", "mov", "mp3", "aac", "m4a", "wav")

    fun isValidRtmpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.contains('\n') || trimmed.contains('\r')) return false
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            (scheme == "rtmp" || scheme == "rtmps") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun isValidDownloadUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048 || trimmed.any { it.isWhitespace() }) return false
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun isValidPort(port: Int): Boolean = port in 1024..65535

    fun isPrivateLanHost(host: String): Boolean {
        val trimmed = host.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.equals("localhost", ignoreCase = true) || trimmed == "127.0.0.1") return true
        if (trimmed.endsWith(".local", ignoreCase = true)) return true
        return runCatching {
            val parts = trimmed.split(".")
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val a = octets[0]
            val b = octets[1]
            // RFC 1918 private LAN ranges + link-local
            a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }.getOrDefault(false)
    }

    fun sanitizeFilename(name: String): String {
        val cleaned = name
            .replace("..", "_")
            .replace("/", "_")
            .replace("\\", "_")
            .replace("\u0000", "")
            .trim()
            .take(140)
        return if (cleaned.isEmpty()) "media_file" else cleaned
    }

    fun isSafeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.startsWith("\\")) return false
        if (path.contains("..") || path.contains("\u0000") || path.contains("~")) return false
        return true
    }

    fun sanitizeWatermarkText(text: String): String {
        // Strip characters that can break FFmpeg drawtext filter expressions
        return text
            .replace(":", " ")
            .replace("'", "")
            .replace("\\", "")
            .replace(";", "")
            .replace("[", "(")
            .replace("]", ")")
            .replace("%", "pct")
            .trim()
            .take(80)
    }

    fun isValidResolution(res: String): Boolean = RESOLUTION_REGEX.matches(res.trim())

    fun isAllowedCodec(codec: String): Boolean = codec.trim().lowercase() in CODEC_ALLOWLIST

    fun isAllowedFormat(format: String): Boolean = format.trim().lowercase() in FORMAT_ALLOWLIST

    fun redactSecrets(message: String, secrets: Collection<String>): String {
        var result = message
        secrets.filter { it.length >= 4 }.forEach { secret ->
            result = result.replace(secret, "[REDACTED]")
        }
        return result
    }
}
