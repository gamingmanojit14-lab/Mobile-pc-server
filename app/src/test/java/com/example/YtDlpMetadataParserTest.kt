package com.example

import com.example.engine.TermuxBridge
import com.example.engine.TermuxCommandOutput
import com.example.engine.TermuxCommandTransport
import com.example.engine.TermuxConstants
import com.example.engine.TermuxPermissionManager
import com.example.engine.YtDlpMetadataParser
import com.example.engine.YtDlpParseResult
import com.example.security.TermuxSecurityPolicy
import com.example.service.TermuxResultReceiver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtDlpMetadataParserTest {

    @Test
    fun parse_normalYoutubeVideoWithUnicodeAndEscapes_extractsAllFields() {
        val json = """
            {
              "id": "dQw4w9WgXcQ",
              "title": "Live Studio Session \u2014 \"Tokyo \u6771\u4eac\" \u2764\ufe0f",
              "thumbnail": "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
              "duration": 213,
              "description": "Line 1 with \\backslash\\ and \"quotes\"\nLine 2: 24/7 broadcast setup.",
              "channel": "LoopCast Official Channel",
              "uploader": "LoopCastUploader",
              "extractor": "youtube",
              "formats": [
                {
                  "format_id": "18",
                  "ext": "mp4",
                  "width": 640,
                  "height": 360,
                  "resolution": "640x360",
                  "fps": 30,
                  "vcodec": "avc1.42001E",
                  "acodec": "mp4a.40.2",
                  "filesize": 15728640,
                  "tbr": 590.4
                },
                {
                  "format_id": "137",
                  "ext": "mp4",
                  "width": 1920,
                  "height": 1080,
                  "resolution": "1920x1080",
                  "fps": 30,
                  "vcodec": "avc1.640028",
                  "acodec": "none",
                  "filesize_approx": 62914560,
                  "tbr": 2400.2
                },
                {
                  "format_id": "140",
                  "ext": "m4a",
                  "resolution": "audio only",
                  "vcodec": "none",
                  "acodec": "mp4a.40.2",
                  "filesize": 3456789,
                  "abr": 129.5,
                  "language": "en",
                  "format_note": "medium",
                  "audio_channels": 2
                }
              ],
              "subtitles": {
                "en": [
                  {
                    "ext": "vtt",
                    "url": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en&signature=SECRET123",
                    "name": "English"
                  }
                ]
              },
              "automatic_captions": {}
            }
        """.trimIndent()

        val result = YtDlpMetadataParser.parse(json, "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue("Expected success, got $result", result is YtDlpParseResult.Success)
        val info = (result as YtDlpParseResult.Success).probeInfo

        assertEquals("dQw4w9WgXcQ", info.videoId)
        assertTrue(info.title.contains("Tokyo 東京"))
        assertTrue(info.title.contains("\"Tokyo"))
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", info.thumbnailUrl)
        assertEquals(213L, info.durationSeconds)
        assertTrue(info.description.contains("Line 1 with \\backslash\\"))
        assertTrue(info.description.contains("\nLine 2:"))
        assertEquals("LoopCast Official Channel", info.channelName)
        assertEquals("youtube", info.extractor)
        assertEquals(2, info.videoFormats.size)
        assertEquals(1, info.audioFormats.size)
        assertEquals("137", info.videoFormats.first().formatId)
        assertTrue(info.videoFormats.first().isVideoOnly)
        assertEquals(62914560L, info.videoFormats.first().filesizeBytes)
        assertEquals(1, info.subtitles.size)
        assertEquals("en", info.subtitles.first().languageCode)
        assertEquals("English", info.subtitles.first().name)
        assertEquals(listOf("vtt"), info.subtitles.first().extensions)
    }

    @Test
    fun parse_hugeAutomaticCaptionsWithSignedUrls_parsesCleanlyOverOneMegabyte() {
        val signedSuffix = "&expire=1799999999&ei=AbCdEfGhIjKlMnOpQrStUvWxYz&ip=203.0.113.10&" +
            "sparams=caps,asr_langs,v,xoaf,hl,ip,ipbits,expire,signature&" +
            "signature=" + "A1B2C3D4E5F6".repeat(24)
        val exts = listOf("json3", "srv1", "srv2", "srv3", "ttml", "vtt")
        val captionsBuilder = StringBuilder()
        val languageCount = 140
        for (i in 0 until languageCount) {
            if (i > 0) captionsBuilder.append(',')
            val code = "lang$i"
            captionsBuilder.append("\"$code\":[")
            exts.forEachIndexed { idx, ext ->
                if (idx > 0) captionsBuilder.append(',')
                captionsBuilder.append(
                    """{"ext":"$ext","url":"https://www.youtube.com/api/timedtext?v=BIGCAP123&lang=$code&fmt=$ext$signedSuffix","name":"Language $i"}"""
                )
            }
            captionsBuilder.append(']')
        }

        val bigJson = """
            {
              "id": "BIGCAP123",
              "title": "Conference Keynote With 140 Auto-Caption Languages",
              "thumbnail": "https://i.ytimg.com/vi/BIGCAP123/hqdefault.jpg",
              "duration": 4200,
              "channel": "Global Dev Conference",
              "extractor": "youtube",
              "formats": [
                {"format_id":"22","ext":"mp4","width":1280,"height":720,"fps":30,"vcodec":"avc1","acodec":"mp4a","filesize":120000000}
              ],
              "subtitles": {
                "en": [{"ext":"vtt","url":"https://www.youtube.com/api/timedtext?v=BIGCAP123&lang=en$signedSuffix","name":"English"}],
                "fr": [{"ext":"vtt","url":"https://www.youtube.com/api/timedtext?v=BIGCAP123&lang=fr$signedSuffix","name":"French"}]
              },
              "automatic_captions": { $captionsBuilder }
            }
        """.trimIndent()

        assertTrue("Test payload should exceed 300KB to verify large JSON handling", bigJson.length > 300_000)

        val result = YtDlpMetadataParser.parse(bigJson, "https://youtu.be/BIGCAP123")
        assertTrue("Expected success on large auto-caption JSON, got $result", result is YtDlpParseResult.Success)
        val info = (result as YtDlpParseResult.Success).probeInfo

        assertEquals("BIGCAP123", info.videoId)
        assertEquals(2, info.subtitles.size)
        assertEquals(languageCount, info.automaticCaptions.size)
        assertEquals(1, info.videoFormats.size)
        // Verify signed URLs are never retained anywhere in the parsed domain object
        assertFalse(info.toString().contains("timedtext"))
        assertFalse(info.toString().contains("signature="))
    }

    @Test
    fun parse_multipleAudioTracks_preservesAllLanguagesAndBitrates() {
        val json = """
            {
              "id": "MULTIAUDIO",
              "title": "Multilingual Documentary",
              "channel": "World Cinema",
              "duration": 1800,
              "extractor": "youtube",
              "formats": [
                {"format_id":"251-en","ext":"webm","vcodec":"none","acodec":"opus","abr":160,"language":"en","format_note":"English original","audio_channels":2,"filesize":28000000},
                {"format_id":"140-es","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":128,"language":"es","format_note":"Spanish dubbed","audio_channels":2,"filesize":22000000},
                {"format_id":"140-hi","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":128,"language":"hi","format_note":"Hindi dubbed","audio_channels":2,"filesize":22100000},
                {"format_id":"251-ja","ext":"webm","vcodec":"none","acodec":"opus","abr":155,"language":"ja","format_note":"Japanese dubbed","audio_channels":2,"filesize":27000000},
                {"format_id":"137","ext":"mp4","width":1920,"height":1080,"fps":30,"vcodec":"avc1","acodec":"none","filesize":350000000}
              ]
            }
        """.trimIndent()

        val result = YtDlpMetadataParser.parse(json, "https://youtube.com/watch?v=MULTIAUDIO")
        assertTrue(result is YtDlpParseResult.Success)
        val info = (result as YtDlpParseResult.Success).probeInfo

        assertEquals(4, info.audioFormats.size)
        val langs = info.audioFormats.mapNotNull { it.language }.toSet()
        assertEquals(setOf("en", "es", "hi", "ja"), langs)
        assertTrue(info.audioFormats.all { it.isAudioOnly })
        assertEquals(1, info.videoFormats.size)
    }

    @Test
    fun parse_multipleResolutionsAndStoryboards_filtersStoryboardsAndSortsResolutionsDescending() {
        val json = """
            {
              "id": "MULTIRES4K",
              "title": "4K 60fps HDR Test Reel",
              "channel": "Cinema Tests",
              "duration": 300,
              "extractor": "youtube",
              "formats": [
                {"format_id":"sb0","ext":"mhtml","vcodec":"none","acodec":"none","format_note":"storyboard","width":160,"height":90},
                {"format_id":"18","ext":"mp4","width":640,"height":360,"fps":30,"vcodec":"avc1","acodec":"mp4a","filesize":12000000},
                {"format_id":"135","ext":"mp4","width":854,"height":480,"fps":30,"vcodec":"avc1","acodec":"none","filesize":20000000},
                {"format_id":"136","ext":"mp4","width":1280,"height":720,"fps":30,"vcodec":"avc1","acodec":"none","filesize":40000000},
                {"format_id":"299","ext":"mp4","width":1920,"height":1080,"fps":59.94,"vcodec":"avc1","acodec":"none","filesize":95000000},
                {"format_id":"308","ext":"webm","width":2560,"height":1440,"fps":60,"vcodec":"vp9","acodec":"none","filesize":180000000},
                {"format_id":"315","ext":"webm","width":3840,"height":2160,"fps":60,"vcodec":"vp9","acodec":"none","filesize":390000000}
              ]
            }
        """.trimIndent()

        val result = YtDlpMetadataParser.parse(json, "https://youtube.com/watch?v=MULTIRES4K")
        assertTrue(result is YtDlpParseResult.Success)
        val info = (result as YtDlpParseResult.Success).probeInfo

        assertEquals(6, info.videoFormats.size)
        assertFalse(info.formats.any { it.formatId == "sb0" })
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "480p", "360p"), info.availableResolutions)
        assertEquals(60, info.videoFormats.first { it.formatId == "299" }.fps)
    }

    @Test
    fun parse_longVideoWithFloatDurationAndLargeFilesize_handles64BitSizes() {
        val json = """
            {
              "id": "LONGSTREAM10H",
              "title": "10 Hour Ambient Rain & Studio Loop",
              "channel": "Ambient Audio",
              "duration": 39245.6,
              "extractor": "youtube",
              "formats": [
                {
                  "format_id": "299",
                  "ext": "mp4",
                  "width": 1920,
                  "height": 1080,
                  "fps": 60,
                  "vcodec": "avc1",
                  "acodec": "none",
                  "filesize": null,
                  "filesize_approx": 5368709120,
                  "tbr": 1100.5
                }
              ]
            }
        """.trimIndent()

        val result = YtDlpMetadataParser.parse(json, "https://youtube.com/watch?v=LONGSTREAM10H")
        assertTrue(result is YtDlpParseResult.Success)
        val info = (result as YtDlpParseResult.Success).probeInfo

        assertEquals(39246L, info.durationSeconds)
        assertEquals(5_368_709_120L, info.videoFormats.first().filesizeBytes)
    }

    @Test
    fun parse_missingAndNullMetadataFields_gracefullyAppliesDefaultsAndThumbnailFallback() {
        val json = """
            {
              "id": null,
              "title": null,
              "thumbnail": null,
              "thumbnails": [
                {"url": "https://img.example.com/small.jpg", "width": 120, "height": 90},
                {"url": "https://img.example.com/large.jpg", "width": 1280, "height": 720}
              ],
              "duration": null,
              "description": null,
              "channel": null,
              "uploader": null,
              "channel_id": "UC_FALLBACK_99",
              "subtitles": null,
              "automatic_captions": null,
              "formats": [
                {"format_id": "0", "ext": null, "vcodec": "h264", "acodec": "aac", "resolution": null, "fps": null, "filesize": null}
              ]
            }
        """.trimIndent()

        val result = YtDlpMetadataParser.parse(json, "https://example.com/video/123")
        assertTrue(result is YtDlpParseResult.Success)
        val info = (result as YtDlpParseResult.Success).probeInfo

        assertEquals("Untitled Media", info.title)
        assertEquals("UC_FALLBACK_99", info.channelName)
        assertEquals(0L, info.durationSeconds)
        assertEquals("https://img.example.com/large.jpg", info.thumbnailUrl)
        assertEquals("", info.description)
        assertTrue(info.subtitles.isEmpty())
        assertTrue(info.automaticCaptions.isEmpty())
        assertEquals(1, info.formats.size)
        assertEquals("mp4", info.formats.first().ext)
    }

    @Test
    fun parse_truncatedStdoutOrMidJsonSignedUrl_neverLeaksRawJsonOrSignedUrlsToUi() {
        // Case A: Termux reported stdout truncation (stdout_original_length > stdout.length)
        val truncatedFragment = """
            ,"url":"https://www.youtube.com/api/timedtext?v=abc&signature=SUPER_SECRET_TOKEN&expire=1999999999","name":"English"}]}
        """.trimIndent()

        val resTruncated = YtDlpMetadataParser.parse(
            rawStdout = truncatedFragment,
            requestUrl = "https://youtube.com/watch?v=abc",
            stdoutTruncated = true,
            stdoutOriginalLength = 1_650_000
        )
        assertTrue(resTruncated is YtDlpParseResult.Failure)
        val failA = resTruncated as YtDlpParseResult.Failure
        assertFalse(failA.userMessage.contains("SUPER_SECRET_TOKEN"))
        assertFalse(failA.userMessage.contains("timedtext"))
        assertFalse(failA.userMessage.contains("Expected literal value"))
        assertTrue(failA.userMessage.contains("truncated", ignoreCase = true))
        assertTrue(failA.technicalDetails.contains("1650000"))

        // Case B: Mid-JSON fragment without truncation flag (exact repro of "Expected literal value at character 0")
        val resMidJson = YtDlpMetadataParser.parse(truncatedFragment, "https://youtube.com/watch?v=abc")
        assertTrue(resMidJson is YtDlpParseResult.Failure)
        val failB = resMidJson as YtDlpParseResult.Failure
        assertFalse(failB.userMessage.contains("SUPER_SECRET_TOKEN"))
        assertFalse(failB.userMessage.contains("timedtext"))
        assertFalse(failB.userMessage.contains("{\""))

        // Case C: Cut-off JSON object (EOF mid-stream)
        val cutOff = """{"id":"abc","title":"Cut Off Video","formats":[{"format_id":"18""""
        val resEof = YtDlpMetadataParser.parse(cutOff, "https://youtube.com/watch?v=abc")
        assertTrue(resEof is YtDlpParseResult.Failure)
        val failC = resEof as YtDlpParseResult.Failure
        assertTrue(failC.userMessage.contains("incomplete", ignoreCase = true))

        // Case D: Trailing garbage / multiple JSON blobs
        val trailing = """{"id":"abc","title":"One","formats":[]}{"id":"def"}"""
        val resTrailing = YtDlpMetadataParser.parse(trailing, "https://youtube.com/watch?v=abc")
        assertTrue(resTrailing is YtDlpParseResult.Failure)
    }

    @Test
    fun sanitizeErrorForUi_hidesSignedUrlsAndRawJsonWhileKeepingReadableReasons() {
        val privateErr = YtDlpMetadataParser.sanitizeErrorForUi(
            "ERROR: [youtube] xyz: Private video. Sign in if you've been granted access to this video",
            "Fallback error"
        )
        assertTrue(privateErr.contains("private", ignoreCase = true))

        val signedDump = YtDlpMetadataParser.sanitizeErrorForUi(
            """{"url":"https://www.youtube.com/api/timedtext?v=123&signature=SECRET999&expire=12345"}""",
            "Unable to extract video information."
        )
        assertEquals("Unable to extract video information.", signedDump)
        assertFalse(signedDump.contains("SECRET999"))
        assertFalse(signedDump.contains("timedtext"))
    }

    @Test
    fun termuxResultReceiver_parsesStdoutOriginalLengthFromStringIntAndLongValues() {
        assertEquals(1_482_000, TermuxResultReceiver.parseOptionalInt("1482000"))
        assertEquals(250_000, TermuxResultReceiver.parseOptionalInt(250_000))
        assertEquals(500_000, TermuxResultReceiver.parseOptionalInt(500_000L))
        assertNull(TermuxResultReceiver.parseOptionalInt("not-a-number"))
        assertNull(TermuxResultReceiver.parseOptionalInt(null))

        val truncatedOutput = TermuxCommandOutput(
            executed = true,
            exitCode = 0,
            stdout = "partial",
            stderr = "",
            stdoutOriginalLength = 150_000
        )
        assertTrue(truncatedOutput.stdoutTruncated)

        val fullOutput = TermuxCommandOutput(
            executed = true,
            exitCode = 0,
            stdout = "{\"id\":\"ok\"}",
            stderr = "",
            stdoutOriginalLength = 11
        )
        assertFalse(fullOutput.stdoutTruncated)
    }

    @Test
    fun securityPolicy_allowsOnlyStaticMetadataProbeAndBlocksArbitraryPythonCode() {
        val validProbe = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = listOf(
                "-c",
                TermuxBridge.STATIC_YTDLP_METADATA_PROBE_PY,
                TermuxConstants.YT_DLP_PATH,
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
            ),
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            userConsentGranted = true,
            isInternalMetadataProbe = true
        )
        assertTrue(validProbe is TermuxSecurityPolicy.ValidationResult.Valid)

        // Arbitrary python -c must remain strictly blocked even if isInternalMetadataProbe is true
        val arbitraryCode = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = listOf("-c", "import os; os.system('id')", TermuxConstants.YT_DLP_PATH, "https://youtube.com/watch?v=abc"),
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            userConsentGranted = true,
            isInternalMetadataProbe = true
        )
        assertTrue(arbitraryCode is TermuxSecurityPolicy.ValidationResult.Rejected)

        // Invalid URL scheme must be rejected
        val badUrl = TermuxSecurityPolicy.validateApprovedCommand(
            executablePath = TermuxConstants.PYTHON_PATH,
            arguments = listOf(
                "-c",
                TermuxBridge.STATIC_YTDLP_METADATA_PROBE_PY,
                TermuxConstants.YT_DLP_PATH,
                "file:///etc/passwd"
            ),
            workDir = TermuxConstants.LOOPCAST_DOWNLOADS_DIR,
            userConsentGranted = true,
            isInternalMetadataProbe = true
        )
        assertTrue(badUrl is TermuxSecurityPolicy.ValidationResult.Rejected)
    }

    @Test
    fun termuxBridge_probeYtDlpMetadata_usesStaticPythonExtractorAndParsesCompactOutput() = runTest {
        val recordedCalls = mutableListOf<Pair<String, List<String>>>()
        val fakeTransport = object : TermuxCommandTransport {
            override suspend fun execute(
                executablePath: String,
                arguments: List<String>,
                workDir: String,
                background: Boolean,
                label: String,
                description: String,
                timeoutMs: Long
            ): TermuxCommandOutput {
                recordedCalls += executablePath to arguments
                return when (executablePath) {
                    TermuxConstants.SH_PATH -> TermuxCommandOutput(executed = true, exitCode = 0, stdout = "EXISTS\n", stderr = "")
                    TermuxConstants.PYTHON_PATH -> TermuxCommandOutput(
                        executed = true,
                        exitCode = 0,
                        stdout = """{"id":"COMPACT1","title":"Compact Extracted Video","thumbnail":"https://i.ytimg.com/vi/COMPACT1/hq.jpg","duration":615,"description":"Clean desc","channel":"Studio Channel","uploader":"Studio Channel","extractor":"youtube","formats":[{"format_id":"137","ext":"mp4","width":1920,"height":1080,"fps":30,"vcodec":"avc1","acodec":"none","filesize":50000000},{"format_id":"140","ext":"m4a","vcodec":"none","acodec":"mp4a","abr":128,"language":"en"}],"subtitles":{"en":{"name":"English","exts":["vtt"]}},"automatic_captions":{"en":{"name":"English","exts":["vtt","srv3"]},"es":{"name":"Spanish","exts":["vtt"]}}}""",
                        stderr = ""
                    )
                    else -> TermuxCommandOutput(executed = false, exitCode = 1, stdout = "", stderr = "Unexpected executable")
                }
            }
        }

        val fakePermManager = TermuxPermissionManager(
            object : com.example.engine.TermuxSystemProbe {
                override fun getTermuxPackageInfo() = com.example.engine.TermuxPackageDetails(
                    packageName = TermuxConstants.TERMUX_PACKAGE_NAME,
                    versionName = "0.118.1",
                    versionCode = 118L
                )
                override fun canResolveRunCommandService() = true
                override fun isPermissionDeclaredInAppManifest(permission: String) = true
                override fun isPermissionDefinedOnDevice(permission: String) = true
                override fun isPermissionGranted(permission: String) = true
            }
        )

        val bridge = TermuxBridge(
            permissionManager = fakePermManager,
            transport = fakeTransport,
            consentProvider = { true }
        )

        val out = bridge.probeYtDlpMetadata("https://www.youtube.com/watch?v=COMPACT1")
        assertTrue(out.executed)
        assertEquals(0, out.exitCode)
        assertFalse(out.stdoutTruncated)
        assertTrue(recordedCalls.any { it.first == TermuxConstants.PYTHON_PATH && it.second.first() == "-c" })

        val parsed = YtDlpMetadataParser.parse(out.stdout, "https://www.youtube.com/watch?v=COMPACT1")
        assertTrue(parsed is YtDlpParseResult.Success)
        val info = (parsed as YtDlpParseResult.Success).probeInfo
        assertEquals("COMPACT1", info.videoId)
        assertEquals("Compact Extracted Video", info.title)
        assertEquals("Studio Channel", info.channelName)
        assertEquals(1, info.videoFormats.size)
        assertEquals(1, info.audioFormats.size)
        assertEquals(1, info.subtitles.size)
        assertEquals(2, info.automaticCaptions.size)
    }
}
