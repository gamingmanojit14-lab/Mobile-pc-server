package com.example.engine

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.resume

/**
 * Pure Android media processing pipeline for Mode 2 (Android Built-in Engine) backed by
 * MediaCodec, MediaExtractor, MediaMuxer, and Jetpack Media3 Transformer.
 * Strictly avoids dynamic executable downloads and complies with Android W^X & Play policies.
 */
object BuiltInMediaProcessor {

    fun inspectHardwareAndSoftwareEncoders(): List<String> {
        return runCatching {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            codecList.codecInfos
                .filter { it.isEncoder }
                .flatMap { info ->
                    info.supportedTypes.mapNotNull { mime ->
                        when {
                            mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) ->
                                "H.264 (${if (info.isHardwareAccelerated) "HW" else "SW"}:${info.name})"
                            mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) ->
                                "H.265 (${if (info.isHardwareAccelerated) "HW" else "SW"}:${info.name})"
                            mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true) ->
                                "AAC (${info.name})"
                            else -> null
                        }
                    }
                }
                .distinct()
                .take(12)
        }.getOrDefault(listOf("H.264 (Android MediaCodec)", "AAC (Android MediaCodec)"))
    }

    /**
     * Losslessly strips audio tracks from a container into a clean video-only MP4 using MediaExtractor + MediaMuxer.
     */
    suspend fun stripAudioToVideoOnly(inputFile: File, outputFile: File): Result<File> = withContext(Dispatchers.IO) {
        copySingleTrackType(
            inputFile = inputFile,
            outputFile = outputFile,
            mimePrefix = "video/",
            muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        )
    }

    /**
     * Extracts audio track natively (M4A/AAC fast path via MediaMuxer, or Media3 Transformer fallback).
     */
    suspend fun extractAudioTrack(
        context: Context,
        inputFile: File,
        outputFile: File,
        targetExtension: String
    ): Result<File> = withContext(Dispatchers.IO) {
        if (targetExtension.equals("m4a", ignoreCase = true) || targetExtension.equals("aac", ignoreCase = true)) {
            val fastCopy = copySingleTrackType(
                inputFile = inputFile,
                outputFile = outputFile,
                mimePrefix = "audio/",
                muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            if (fastCopy.isSuccess) return@withContext fastCopy
        }
        runMedia3Transform(
            context = context,
            inputUri = Uri.fromFile(inputFile),
            outputFile = outputFile,
            targetResolution = "source",
            codec = "aac",
            extractAudioOnly = true,
            onProgress = {}
        )
    }

    /**
     * Real video/audio transcode or remux via Jetpack Media3 Transformer + MediaCodec.
     */
    suspend fun runMedia3Transform(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        targetResolution: String,
        codec: String,
        extractAudioOnly: Boolean,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.Main) {
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val effects = mutableListOf<Effect>()
        if (!extractAudioOnly && targetResolution != "source" && targetResolution.contains("x")) {
            val h = targetResolution.substringAfter('x').toIntOrNull()
            if (h != null && h > 0) {
                effects += Presentation.createForHeight(h)
            }
        }

        val mediaItem = MediaItem.fromUri(inputUri)
        val editedBuilder = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(false)
            .setRemoveVideo(extractAudioOnly)
        if (effects.isNotEmpty() && !extractAudioOnly) {
            editedBuilder.setEffects(androidx.media3.transformer.Effects(emptyList(), effects))
        }
        val editedMediaItem = editedBuilder.build()

        val transformerBuilder = Transformer.Builder(context)
        if (!extractAudioOnly) {
            val videoMime = when {
                codec.contains("265", ignoreCase = true) || codec.contains("hevc", ignoreCase = true) ->
                    MimeTypes.VIDEO_H265
                else -> MimeTypes.VIDEO_H264
            }
            transformerBuilder.setVideoMimeType(videoMime)
        } else {
            transformerBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
        }

        suspendCancellableCoroutine { cont ->
            val progressHolder = ProgressHolder()
            val handler = Handler(Looper.getMainLooper())
            var finished = false

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished = true
                    onProgress(1f)
                    if (cont.isActive) cont.resume(Result.success(outputFile))
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    finished = true
                    runCatching { outputFile.delete() }
                    if (cont.isActive) {
                        cont.resume(
                            Result.failure(
                                IllegalStateException(
                                    exportException.message ?: "Media3 Transformer export failed (${exportException.errorCodeName})"
                                )
                            )
                        )
                    }
                }
            }

            val transformer = transformerBuilder.addListener(listener).build()
            cont.invokeOnCancellation {
                handler.post { runCatching { transformer.cancel() } }
            }

            try {
                transformer.start(editedMediaItem, outputFile.absolutePath)
                val poller = object : Runnable {
                    override fun run() {
                        if (finished || !cont.isActive) return
                        val state = transformer.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
                        }
                        handler.postDelayed(this, 300L)
                    }
                }
                handler.postDelayed(poller, 300L)
            } catch (t: Throwable) {
                finished = true
                if (cont.isActive) cont.resume(Result.failure(t))
            }
        }
    }

    /**
     * Losslessly muxes separate video-only and audio-only containers into a single MP4 (or WebM on API 26+)
     * using native Android MediaExtractor + MediaMuxer.
     */
    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        preferWebm: Boolean = false
    ): Result<File> = withContext(Dispatchers.IO) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        runCatching {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            var videoTrackIndex = -1
            var videoFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                    break
                }
            }
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }

            require(videoTrackIndex >= 0 && videoFormat != null) {
                "Downloaded video stream contains no video track."
            }
            require(audioTrackIndex >= 0 && audioFormat != null) {
                "Downloaded audio stream contains no audio track."
            }

            videoExtractor.selectTrack(videoTrackIndex)
            audioExtractor.selectTrack(audioTrackIndex)

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            val muxFormat = if (preferWebm && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }
            val instance = MediaMuxer(outputFile.absolutePath, muxFormat)
            muxer = instance
            val muxVideoTrack = instance.addTrack(videoFormat)
            val muxAudioTrack = instance.addTrack(audioFormat)
            instance.start()

            val videoMax = runCatching { videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
            val audioMax = runCatching { audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
            val bufSize = maxOf(2 * 1024 * 1024, videoMax, audioMax)
            val buffer = ByteBuffer.allocate(bufSize)
            val info = android.media.MediaCodec.BufferInfo()

            while (true) {
                buffer.clear()
                val sampleSize = videoExtractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = videoExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = videoExtractor.sampleFlags
                instance.writeSampleData(muxVideoTrack, buffer, info)
                videoExtractor.advance()
            }

            while (true) {
                buffer.clear()
                val sampleSize = audioExtractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = audioExtractor.sampleFlags
                instance.writeSampleData(muxAudioTrack, buffer, info)
                audioExtractor.advance()
            }

            instance.stop()
            outputFile
        }.also {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun copySingleTrackType(
        inputFile: File,
        outputFile: File,
        mimePrefix: String,
        muxerFormat: Int
    ): Result<File> {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return runCatching {
            extractor.setDataSource(inputFile.absolutePath)
            var selectedTrack = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith(mimePrefix)) {
                    selectedTrack = i
                    trackFormat = fmt
                    break
                }
            }
            require(selectedTrack >= 0 && trackFormat != null) {
                "Source container has no $mimePrefix track."
            }
            extractor.selectTrack(selectedTrack)
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            val instance = MediaMuxer(outputFile.absolutePath, muxerFormat)
            muxer = instance
            val muxTrackIdx = instance.addTrack(trackFormat)
            instance.start()

            val maxInput = runCatching { trackFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
            val buffer = ByteBuffer.allocate(maxOf(2 * 1024 * 1024, maxInput))
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                info.flags = extractor.sampleFlags
                instance.writeSampleData(muxTrackIdx, buffer, info)
                extractor.advance()
            }
            instance.stop()
            outputFile
        }.also {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }
}
