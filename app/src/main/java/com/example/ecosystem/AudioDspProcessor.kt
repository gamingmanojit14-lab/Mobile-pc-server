package com.example.ecosystem

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Real-time DSP & hardware AudioEffect processor strictly for MICROPHONE channels.
 * Main Video Audio and Game / System Audio NEVER pass through noise suppression or voice DSP.
 */
class AudioDspProcessor {

    data class HardwareEffectsHandle(
        val noiseSuppressor: NoiseSuppressor?,
        val echoCanceler: AcousticEchoCanceler?,
        val gainControl: AutomaticGainControl?,
        val nsActive: Boolean,
        val aecActive: Boolean,
        val agcActive: Boolean
    ) {
        fun release() {
            runCatching { noiseSuppressor?.release() }
            runCatching { echoCanceler?.release() }
            runCatching { gainControl?.release() }
        }
    }

    // Stateful filter/envelope memory across consecutive audio buffers
    private var hpfPrevIn = 0f
    private var hpfPrevOut = 0f
    private var gateGainEnvelope = 1f
    private var compGainEnvelope = 1f
    private var speechDetectorEnvelope = 0f

    @Volatile
    var isMicSpeechActive: Boolean = false
        private set

    fun resetState() {
        hpfPrevIn = 0f
        hpfPrevOut = 0f
        gateGainEnvelope = 1f
        compGainEnvelope = 1f
        speechDetectorEnvelope = 0f
        isMicSpeechActive = false
    }

    /**
     * Attaches Android OS hardware NoiseSuppressor, AcousticEchoCanceler, and AutomaticGainControl
     * to a microphone AudioRecord session ID when supported by the device HAL.
     */
    fun attachHardwareEffects(audioSessionId: Int, config: MicDspConfig): HardwareEffectsHandle {
        if (audioSessionId <= 0 || !config.noiseSuppressionEnabled) {
            return HardwareEffectsHandle(null, null, null, false, false, false)
        }
        val ns = runCatching {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
            } else null
        }.getOrNull()
        val aec = runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
            } else null
        }.getOrNull()
        val agc = runCatching {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(audioSessionId)?.apply { enabled = true }
            } else null
        }.getOrNull()

        return HardwareEffectsHandle(
            noiseSuppressor = ns,
            echoCanceler = aec,
            gainControl = agc,
            nsActive = ns?.enabled == true,
            aecActive = aec?.enabled == true,
            agcActive = agc?.enabled == true
        )
    }

    fun isHardwareNoiseSuppressorAvailable(): Boolean =
        runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)

    /**
     * Deterministic real-time microphone voice DSP chain:
     * 1) High-Pass Filter (removes low rumble/wind/AC hum)
     * 2) Envelope-following Soft-Knee Noise Gate (attenuates steady ambient noise)
     * 3) RMS Dynamic Range Compressor (evens out voice loudness)
     * 4) Brickwall Ceiling Limiter (prevents digital clipping)
     */
    fun processMicPcm(
        samples: ShortArray,
        sampleRate: Int,
        config: MicDspConfig
    ): ShortArray {
        if (samples.isEmpty()) return samples
        if (!config.noiseSuppressionEnabled) {
            isMicSpeechActive = computeRmsDb(samples) > -38f
            return samples.copyOf()
        }

        val sr = sampleRate.coerceIn(8000, 96000).toFloat()
        val fc = config.highPassCutoffHz.coerceIn(40f, 300f)
        val rc = 1.0f / (2.0f * PI.toFloat() * fc)
        val dt = 1.0f / sr
        val alpha = rc / (rc + dt)

        val gateThresholdLinear = dbToLinear(config.noiseGateThresholdDb)
        val gateFloorGain = when (config.level) {
            NoiseSuppressionLevel.LOW -> 0.16f
            NoiseSuppressionLevel.MODERATE -> 0.08f
            NoiseSuppressionLevel.HIGH -> 0.03f
            NoiseSuppressionLevel.STUDIO_MAX -> 0.015f
        }
        val compThresholdDb = -18f
        val compRatio = config.compressorRatio.coerceIn(1.2f, 8.0f)
        val ceilingLinear = dbToLinear(config.limiterCeilingDb.coerceIn(-6f, -0.1f))

        val out = ShortArray(samples.size)
        var blockRmsSum = 0.0

        for (i in samples.indices) {
            var x = samples[i] / 32768.0f

            // 1. High-Pass Filter
            if (config.voiceClarityHighPassEnabled) {
                val y = alpha * (hpfPrevOut + x - hpfPrevIn)
                hpfPrevIn = x
                hpfPrevOut = y
                x = y
            }

            val absX = abs(x)
            // Fast attack / smooth release envelope follower
            val envCoeff = if (absX > speechDetectorEnvelope) 0.05f else 0.0025f
            speechDetectorEnvelope += envCoeff * (absX - speechDetectorEnvelope)

            // 2. Soft-Knee Noise Gate
            if (config.noiseGateEnabled) {
                val targetGate = when {
                    speechDetectorEnvelope >= gateThresholdLinear -> 1.0f
                    speechDetectorEnvelope >= gateThresholdLinear * 0.5f -> {
                        val ratio = (speechDetectorEnvelope - gateThresholdLinear * 0.5f) /
                            (gateThresholdLinear * 0.5f).coerceAtLeast(1e-6f)
                        gateFloorGain + ratio * (1.0f - gateFloorGain)
                    }
                    else -> gateFloorGain
                }
                val gateSmooth = if (targetGate > gateGainEnvelope) 0.04f else 0.005f
                gateGainEnvelope += gateSmooth * (targetGate - gateGainEnvelope)
                x *= gateGainEnvelope
            }

            // 3. Voice Dynamic Range Compressor
            if (config.compressorEnabled) {
                val levelDb = 20.0f * log10(abs(x).coerceAtLeast(1e-5f))
                val targetComp = if (levelDb > compThresholdDb) {
                    val overDb = levelDb - compThresholdDb
                    val compressedDb = compThresholdDb + overDb / compRatio
                    dbToLinear(compressedDb - levelDb)
                } else {
                    1.0f
                }
                val compSmooth = if (targetComp < compGainEnvelope) 0.05f else 0.004f
                compGainEnvelope += compSmooth * (targetComp - compGainEnvelope)
                x *= compGainEnvelope
            }

            // 4. Brickwall Peak Limiter
            if (config.limiterEnabled) {
                if (x > ceilingLinear) x = ceilingLinear
                else if (x < -ceilingLinear) x = -ceilingLinear
            }

            val clamped = (x * 32767.0f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = clamped.toShort()
            blockRmsSum += clamped.toDouble() * clamped.toDouble()
        }

        val rmsDb = (20.0 * log10(sqrt(blockRmsSum / samples.size).coerceAtLeast(1.0) / 32767.0)).toFloat()
        isMicSpeechActive = rmsDb > (config.noiseGateThresholdDb + 4f)
        return out
    }

    companion object {
        fun dbToLinear(db: Float): Float = 10.0.pow((db / 20.0).toDouble()).toFloat()

        fun computeRmsDb(samples: ShortArray, count: Int = samples.size): Float {
            if (count <= 0 || samples.isEmpty()) return -60f
            val n = minOf(count, samples.size)
            var sum = 0.0
            for (i in 0 until n) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / n).coerceAtLeast(1.0)
            return (20.0 * log10(rms / 32767.0)).toFloat().coerceIn(-60f, 0f)
        }

        fun computePeakDb(samples: ShortArray, count: Int = samples.size): Float {
            if (count <= 0 || samples.isEmpty()) return -60f
            val n = minOf(count, samples.size)
            var peak = 1
            for (i in 0 until n) {
                val a = abs(samples[i].toInt())
                if (a > peak) peak = a
            }
            return (20.0 * log10(peak / 32767.0)).toFloat().coerceIn(-60f, 0f)
        }

        fun isClipping(samples: ShortArray, count: Int = samples.size): Boolean {
            val n = minOf(count, samples.size)
            for (i in 0 until n) {
                if (abs(samples[i].toInt()) >= 32400) return true
            }
            return false
        }
    }
}
