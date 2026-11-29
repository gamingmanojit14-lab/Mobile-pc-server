package com.example.engine

import com.example.model.MediaFormatOption
import com.example.model.MediaProbeInfo
import com.example.security.InputValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Pure Android OkHttp-based media probe and direct-stream URL resolver for Mode 2 (Built-in Engine).
 * Never depends on Termux or external executables.
 */
class BuiltInMediaExtractor {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // Maps formatId -> direct downloadable stream URL for the latest probe(s)
    private val resolvedUrlMap = ConcurrentHashMap<String, String>()

    fun resolveDirectStreamUrl(formatId: String, fallbackPageUrl: String): String {
        val mapped = resolvedUrlMap[formatId]
        if (!mapped.isNullOrBlank()) return mapped
        if (formatId.startsWith("http://") || formatId.startsWith("https://")) return formatId
        val key = formatId.substringBefore('+').trim()
        resolvedUrlMap[key]?.let { return it }
        return fallbackPageUrl
    }

    suspend fun probeUrl(rawUrl: String): EngineResult<MediaProbeInfo> = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!InputValidator.isValidDownloadUrl(url)) {
            return@withContext EngineResult.Failure("Enter a valid http:// or https:// media URL.")
        }

        runCatching {
            val probeReq = Request.Builder()
                .url(url)
                .header("User-Agent", "LoopCastStudio-BuiltIn/1.0 (Android)")
                .header("Range", "bytes=0-262143")
                .get()
                .build()

            client.newCall(probeReq).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return@withContext EngineResult.Failure(
                        "HTTP ${resp.code} returned from server while inspecting URL."
                    )
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                val contentLength = parseTotalSize(resp.header("Content-Range"), resp.header("Content-Length"))
                val finalUrl = resp.request.url.toString()

                // Case 1: Direct media file or HLS playlist
                if (isDirectMediaContentType(contentType, finalUrl)) {
                    val ext = inferExtension(contentType, finalUrl)
                    val isAudioOnly = contentType.startsWith("audio/") || ext in setOf("mp3", "m4a", "opus", "ogg", "aac", "wav", "flac")
                    val fmtId = "builtin_direct_${url.hashCode().toUInt()}"
                    resolvedUrlMap[fmtId] = finalUrl
                    val fileNameTitle = deriveTitleFromUrl(finalUrl)
                    val fmt = MediaFormatOption(
                        formatId = fmtId,
                        ext = ext,
                        resolution = if (isAudioOnly) "audio only" else "1080p",
                        fps = if (isAudioOnly) null else 30,
                        vcodec = if (isAudioOnly) "none" else "avc1",
                        acodec = if (ext == "mp3") "mp3" else if (ext == "opus") "opus" else "mp4a.40.2",
                        filesizeBytes = contentLength,
                        isAudioOnly = isAudioOnly,
                        width = if (isAudioOnly) null else 1920,
                        height = if (isAudioOnly) null else 1080,
                        bitrateKbps = null,
                        formatNote = "Direct stream",
                        isVideoOnly = false
                    )
                    return@withContext EngineResult.Success(
                        MediaProbeInfo(
                            url = url,
                            title = fileNameTitle,
                            uploader = URI(finalUrl).host ?: "Direct HTTP",
                            durationSeconds = 0L,
                            thumbnailUrl = null,
                            extractor = "LoopCast Built-in HTTP",
                            formats = listOf(fmt),
                            videoId = url.hashCode().toString()
                        )
                    )
                }

                // Case 2: HTML5 / OpenGraph / JSON metadata extraction
                val body = resp.body?.string().orEmpty().take(512_000)
                val pageTitle = extractHtmlTitle(body) ?: deriveTitleFromUrl(finalUrl)
                val thumb = extractMetaContent(body, "og:image")
                val uploader = extractMetaContent(body, "og:site_name") ?: (URI(finalUrl).host ?: "Web Source")
                val durationSec = extractMetaContent(body, "video:duration")?.toLongOrNull() ?: 0L

                val candidates = linkedSetOf<String>()
                listOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream").forEach { key ->
                    extractMetaContent(body, key)?.let { if (it.startsWith("http")) candidates.add(it) }
                }
                extractVideoTagUrls(body, finalUrl).forEach { candidates.add(it) }
                extractEmbeddedMediaJsonUrls(body).forEach { candidates.add(it) }

                val playableCandidates = candidates.filter { cand ->
                    val lc = cand.lowercase(Locale.US)
                    !lc.endsWith(".html") && !lc.endsWith(".php") && !lc.endsWith(".js")
                }

                if (playableCandidates.isEmpty()) {
                    return@withContext EngineResult.Failure(
                        reason = "No direct downloadable video/audio streams were exposed by this page in Built-in Android mode.",
                        troubleshooting = "Protected streaming platforms that require yt-dlp extractors can be downloaded using Android + Termux (yt-dlp) or Android + PC Server."
                    )
                }

                val formats = playableCandidates.mapIndexed { idx, streamUrl ->
                    val ext = inferExtension("", streamUrl)
                    val isAudio = ext in setOf("mp3", "m4a", "opus", "ogg", "aac", "wav")
                    val height = inferHeightFromUrl(streamUrl)
                    val fmtId = "builtin_${streamUrl.hashCode().toUInt()}_$idx"
                    resolvedUrlMap[fmtId] = streamUrl
                    val sizeBytes = headContentLength(streamUrl)
                    MediaFormatOption(
                        formatId = fmtId,
                        ext = ext,
                        resolution = if (isAudio) "audio only" else "${height}p",
                        fps = if (isAudio) null else 30,
                        vcodec = if (isAudio) "none" else "avc1",
                        acodec = if (ext == "mp3") "mp3" else "mp4a.40.2",
                        filesizeBytes = sizeBytes,
                        isAudioOnly = isAudio,
                        width = if (isAudio) null else (height * 16 / 9),
                        height = if (isAudio) null else height,
                        bitrateKbps = null,
                        formatNote = "Extracted stream #${idx + 1}",
                        isVideoOnly = false
                    )
                }

                EngineResult.Success(
                    MediaProbeInfo(
                        url = url,
                        title = pageTitle,
                        uploader = uploader,
                        durationSeconds = durationSec,
                        thumbnailUrl = thumb,
                        extractor = "LoopCast Built-in Extractor",
                        formats = formats,
                        videoId = url.hashCode().toString()
                    )
                )
            }
        }.getOrElse { err ->
            EngineResult.Failure(
                reason = "Built-in extractor could not inspect URL: ${err.message ?: "Network error"}",
                troubleshooting = "Verify Wi-Fi/internet access or switch to Android + Termux / PC Server for complex sites."
            )
        }
    }

    private fun headContentLength(streamUrl: String): Long? {
        return runCatching {
            val req = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", "LoopCastStudio-BuiltIn/1.0 (Android)")
                .head()
                .build()
            client.newCall(req).execute().use { resp ->
                resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
            }
        }.getOrNull()
    }

    private fun parseTotalSize(contentRange: String?, contentLength: String?): Long? {
        if (!contentRange.isNullOrBlank()) {
            val totalStr = contentRange.substringAfter('/', "").trim()
            totalStr.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        return contentLength?.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun isDirectMediaContentType(contentType: String, url: String): Boolean {
        if (contentType.startsWith("video/") || contentType.startsWith("audio/")) return true
        if (contentType.contains("mpegurl") || contentType.contains("octet-stream")) {
            val path = url.substringBefore('?').lowercase(Locale.US)
            return path.endsWith(".mp4") || path.endsWith(".m4a") || path.endsWith(".webm") ||
                path.endsWith(".mp3") || path.endsWith(".opus") || path.endsWith(".mov") || path.endsWith(".mkv")
        }
        val path = url.substringBefore('?').lowercase(Locale.US)
        return path.endsWith(".mp4") || path.endsWith(".m4a") || path.endsWith(".webm") ||
            path.endsWith(".mp3") || path.endsWith(".opus") || path.endsWith(".wav") || path.endsWith(".mov")
    }

    private fun inferExtension(contentType: String, url: String): String {
        val path = url.substringBefore('?').lowercase(Locale.US)
        return when {
            path.endsWith(".mp4") || contentType.contains("mp4") -> "mp4"
            path.endsWith(".m4a") -> "m4a"
            path.endsWith(".mp3") || contentType.contains("mpeg") -> "mp3"
            path.endsWith(".webm") || contentType.contains("webm") -> "webm"
            path.endsWith(".opus") || contentType.contains("opus") -> "opus"
            path.endsWith(".ogg") || contentType.contains("ogg") -> "ogg"
            path.endsWith(".wav") -> "wav"
            path.endsWith(".mkv") -> "mkv"
            else -> "mp4"
        }
    }

    private fun inferHeightFromUrl(url: String): Int {
        val match = Regex("(\\d{3,4})p").find(url)
        val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return parsed?.coerceIn(144, 4320) ?: 720
    }

    private fun deriveTitleFromUrl(url: String): String {
        val rawName = runCatching {
            val path = URI(url).path.orEmpty().trimEnd('/')
            URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
        }.getOrDefault("")
        return rawName.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
            .ifBlank { "LoopCast Media" }
    }

    private fun extractHtmlTitle(html: String): String? {
        extractMetaContent(html, "og:title")?.let { return it }
        val match = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)
        return match?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractMetaContent(html: String, propertyName: String): String? {
        val escaped = Regex.escape(propertyName)
        val p1 = Regex("""<meta[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val p2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$escaped["']""", RegexOption.IGNORE_CASE)
        return (p1.find(html) ?: p2.find(html))?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractVideoTagUrls(html: String, baseUrl: String): List<String> {
        val urls = mutableListOf<String>()
        val tagRegex = Regex("""<(?:video|source)[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        tagRegex.findAll(html).forEach { match ->
            val src = match.groupValues[1].trim()
            runCatching {
                val resolved = URI(baseUrl).resolve(src).toString()
                if (resolved.startsWith("http://") || resolved.startsWith("https://")) {
                    urls += resolved
                }
            }
        }
        return urls
    }

    private fun extractEmbeddedMediaJsonUrls(html: String): List<String> {
        val urls = mutableListOf<String>()
        val directRegex = Regex("""https?://[^\s"'<>\\]+\.(?:mp4|m4a|webm|mp3)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
        directRegex.findAll(html).take(8).forEach { match ->
            urls += match.value.replace("\\/", "/")
        }
        return urls
    }
}
