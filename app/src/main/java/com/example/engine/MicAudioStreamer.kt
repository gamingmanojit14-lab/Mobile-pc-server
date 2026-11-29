package com.example.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class MicCaptureTelemetry(
    val capturing: Boolean = false,
    val levelDb: Float = -60f,
    val clipping: Boolean = false,
    val pcTransportConnected: Boolean = false,
    val error: String? = null
)

/**
 * Real Android AudioRecord microphone capture engine (48kHz, 16-bit PCM mono).
 * Computes genuine RMS dB VU levels & clipping detection, and optionally streams low-latency
 * authenticated binary PCM frames to the PC Processing Server over WebSocket (/ws/audio/mic).
 */
class MicAudioStreamer(
    private val context: Context,
    private val pcApiClient: PcApiClient
) {
    private var captureJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var pcAudioSocket: WebSocket? = null

    @Volatile
    var isCapturing: Boolean = false
        private set

    @Volatile
    private var pcSocketReady: Boolean = false

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startCapture(
        scope: CoroutineScope,
        streamToPc: Boolean,
        gainMultiplier: Float,
        onTelemetry: (MicCaptureTelemetry) -> Unit
    ): Boolean {
        if (!hasRecordAudioPermission()) {
            onTelemetry(MicCaptureTelemetry(capturing = false, error = "RECORD_AUDIO permission required."))
            return false
        }
        stopCapture()

        val sampleRate = 48_000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBuf <= 0) {
            onTelemetry(MicCaptureTelemetry(capturing = false, error = "AudioRecord buffer unavailable on this device."))
            return false
        }

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                encoding,
                maxOf(minBuf * 2, 4096)
            )
        } catch (e: SecurityException) {
            onTelemetry(MicCaptureTelemetry(capturing = false, error = "Microphone permission denied."))
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onTelemetry(MicCaptureTelemetry(capturing = false, error = "Failed to initialize Android microphone."))
            return false
        }

        if (streamToPc) {
            pcAudioSocket = pcApiClient.openMicAudioWebSocket(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    pcSocketReady = true
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    pcSocketReady = false
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    pcSocketReady = false
                }
            })
        }

        audioRecord = record
        isCapturing = true
        record.startRecording()

        captureJob = scope.launch(Dispatchers.IO) {
            val shortBuf = ShortArray(960) // 20ms frame at 48kHz
            val byteBuf = ByteArray(shortBuf.size * 2)
            while (isActive && isCapturing) {
                val read = record.read(shortBuf, 0, shortBuf.size)
                if (read <= 0) continue

                var sumSquares = 0.0
                var peak = 0
                for (i in 0 until read) {
                    val scaled = (shortBuf[i] * gainMultiplier).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    shortBuf[i] = scaled.toShort()
                    val a = abs(scaled)
                    if (a > peak) peak = a
                    sumSquares += scaled.toDouble() * scaled.toDouble()
                }

                val rms = sqrt(sumSquares / read).coerceAtLeast(1.0)
                val db = (20.0 * log10(rms / 32767.0)).toFloat().coerceIn(-60f, 0f)
                val clipping = peak >= 32400

                if (streamToPc && pcSocketReady) {
                    ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shortBuf, 0, read)
                    pcAudioSocket?.send(byteBuf.toByteString(0, read * 2))
                }

                onTelemetry(
                    MicCaptureTelemetry(
                        capturing = true,
                        levelDb = db,
                        clipping = clipping,
                        pcTransportConnected = pcSocketReady
                    )
                )
            }
        }
        return true
    }

    fun stopCapture() {
        isCapturing = false
        captureJob?.cancel()
        captureJob = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { pcAudioSocket?.close(1000, "Mic stopped") }
        pcAudioSocket = null
        pcSocketReady = false
    }
}
