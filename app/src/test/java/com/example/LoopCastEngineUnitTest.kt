package com.example

import com.example.engine.FfmpegCommandBuilder
import com.example.model.AudioMixerState
import com.example.model.AudioRoutingMode
import com.example.model.EncoderPreference
import com.example.model.LoopMode
import com.example.model.StreamRequest
import com.example.model.TransitionType
import com.example.model.WatermarkConfig
import com.example.model.WatermarkPosition
import com.example.security.InputValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopCastEngineUnitTest {

    @Test
    fun inputValidator_blocksTraversalAndInvalidUrls() {
        assertTrue(InputValidator.isValidRtmpUrl("rtmps://live-api-s.facebook.com:443/rtmp/"))
        assertTrue(InputValidator.isValidRtmpUrl("rtmp://ingest.example.com/live"))
        assertFalse(InputValidator.isValidRtmpUrl("http://example.com/live"))
        assertFalse(InputValidator.isValidRtmpUrl("rtmp://host/live\nrm -rf /"))

        assertTrue(InputValidator.isValidDownloadUrl("https://example.com/watch?v=123"))
        assertFalse(InputValidator.isValidDownloadUrl("file:///etc/passwd"))
        assertFalse(InputValidator.isValidDownloadUrl("https://example.com/a b"))

        assertTrue(InputValidator.isPrivateLanHost("192.168.1.42"))
        assertTrue(InputValidator.isPrivateLanHost("10.0.0.15"))
        assertTrue(InputValidator.isPrivateLanHost("172.16.4.9"))
        assertFalse(InputValidator.isPrivateLanHost("8.8.8.8"))

        assertFalse(InputValidator.isSafeRelativePath("../secret.key"))
        assertFalse(InputValidator.isSafeRelativePath("/etc/passwd"))
        assertTrue(InputValidator.isSafeRelativePath("uploads/video.mp4"))
    }

    @Test
    fun ffmpegBuilder_generatesContinuousInfiniteLoopAndTeeRecording() {
        val req = StreamRequest(
            taskId = "stream_test1",
            profileId = 1L,
            platformName = "FACEBOOK_LIVE",
            serverUrl = "rtmps://live-api-s.facebook.com:443/rtmp/",
            streamKey = "FB-SECRET-KEY-9999",
            mediaPaths = listOf("/media/loop_video.mp4"),
            resolution = "1280x720",
            fps = 30,
            videoBitrateKbps = 3500,
            audioBitrateKbps = 128,
            encoderPreference = EncoderPreference.AUTOMATIC,
            loopMode = LoopMode.INFINITE,
            loopCount = 0,
            transitionType = TransitionType.FADE,
            transitionDurationSec = 1.0f,
            audioMixer = AudioMixerState(routingMode = AudioRoutingMode.VIDEO_ONLY, videoVolume = 1.0f),
            watermark = WatermarkConfig(enabled = true, text = "LoopCast Live", position = WatermarkPosition.TOP_RIGHT),
            recordSimultaneously = true,
            recordingFormat = "mp4",
            recordingOutputPath = "/recordings/out.mp4"
        )

        val encoder = FfmpegCommandBuilder.selectVideoEncoder(
            EncoderPreference.AUTOMATIC,
            listOf("h264_nvenc", "libx264")
        )
        assertEquals("h264_nvenc", encoder)

        val args = FfmpegCommandBuilder.buildStreamArgs(
            request = req,
            concatListPath = null,
            micPipePath = null,
            resolvedEncoder = encoder
        )

        assertTrue(args.contains("-stream_loop"))
        assertEquals("-1", args[args.indexOf("-stream_loop") + 1])
        assertTrue(args.contains("tee"))
        assertTrue(args.any { it.contains("drawtext=text='LoopCast Live'") })

        val redacted = InputValidator.redactSecrets(args.joinToString(" "), listOf(req.streamKey))
        assertFalse(redacted.contains("FB-SECRET-KEY-9999"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun ffmpegProgressParser_extractsRealTelemetry() {
        val line = "frame=  450 fps=29.9 q=28.0 size=    5120kB time=00:01:15.20 bitrate=3482.5kbits/s drop=2 speed=1.01x"
        val parsed = FfmpegCommandBuilder.parseProgressLine(line)
        assertNotNull(parsed)
        assertEquals(450L, parsed!!.frame)
        assertEquals(29.9f, parsed.fps, 0.05f)
        assertEquals(3482.5f, parsed.bitrateKbps, 0.1f)
        assertEquals(2L, parsed.droppedFrames)
        assertEquals(75L, parsed.outTimeSeconds)
        assertEquals("1.01x", parsed.speed)
    }
}
