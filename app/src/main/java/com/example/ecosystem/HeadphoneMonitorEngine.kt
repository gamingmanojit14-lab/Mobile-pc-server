package com.example.ecosystem

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Headphone-Only Local Audio Monitoring Engine.
 * Strictly routes local monitor playback to connected headphones (3.5mm AUX, USB-C, or Bluetooth).
 * Built-in device loudspeaker output is NEVER used for monitoring to prevent echo/feedback.
 * Unplugging headphones immediately halts local AudioTrack playback while keeping live broadcast audio unaffected.
 */
class HeadphoneMonitorEngine(
    private val context: Context,
    private val eventBus: EcosystemEventBus
) {
    private val _status = MutableStateFlow(HeadphoneMonitorStatus())
    val status: StateFlow<HeadphoneMonitorStatus> = _status.asStateFlow()

    private val trackLock = ReentrantLock()
    private var audioTrack: AudioTrack? = null
    private var preferredDevice: AudioDeviceInfo? = null
    private var callbackRegistered = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshConnectedHeadphones()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshConnectedHeadphones()
        }
    }

    fun startWatching() {
        if (callbackRegistered) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            am.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
            callbackRegistered = true
        }
        refreshConnectedHeadphones()
    }

    fun stopWatching() {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (callbackRegistered && am != null) {
            runCatching { am.unregisterAudioDeviceCallback(deviceCallback) }
        }
        callbackRegistered = false
        stopTrackInternal()
    }

    fun refreshConnectedHeadphones(): HeadphoneMonitorStatus {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val outputs = runCatching {
            am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val canReadBtNames = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

        var matchedType = HeadphoneOutputType.NONE
        var matchedName = "None"
        var matchedInfo: AudioDeviceInfo? = null

        for (dev in outputs) {
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> {
                    matchedType = HeadphoneOutputType.WIRED_AUX
                    matchedName = dev.productName?.toString()?.takeIf { it.isNotBlank() } ?: "3.5mm Wired Headphones"
                    matchedInfo = dev
                    break
                }
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> {
                    matchedType = HeadphoneOutputType.USB_C_AUDIO
                    matchedName = dev.productName?.toString()?.takeIf { it.isNotBlank() } ?: "USB-C Audio Headset"
                    matchedInfo = dev
                    break
                }
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                    if (matchedType == HeadphoneOutputType.NONE) {
                        matchedType = HeadphoneOutputType.BLUETOOTH_AUDIO
                        matchedName = if (canReadBtNames) {
                            dev.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth Headphones"
                        } else {
                            "Bluetooth Headphones"
                        }
                        matchedInfo = dev
                    }
                }
            }
        }

        preferredDevice = matchedInfo
        return applyDetectedHeadphoneState(
            connected = matchedType != HeadphoneOutputType.NONE,
            outputType = matchedType,
            deviceName = matchedName
        )
    }

    /**
     * Deterministic state update helper (also directly callable in JVM/Robolectric tests).
     */
    fun applyDetectedHeadphoneState(
        connected: Boolean,
        outputType: HeadphoneOutputType,
        deviceName: String
    ): HeadphoneMonitorStatus {
        val prev = _status.value
        val activeNow = connected && prev.monitoringEnabled
        if (!activeNow) {
            stopTrackInternal()
        }
        val blockedReason = when {
            !connected && prev.monitoringEnabled ->
                "Headphones disconnected — local monitor stopped to protect speaker. Broadcast audio continues uninterrupted."
            !connected ->
                "Connect 3.5mm AUX, USB-C, or Bluetooth headphones to enable monitoring."
            else -> null
        }

        val next = prev.copy(
            connected = connected,
            outputType = if (connected) outputType else HeadphoneOutputType.NONE,
            deviceName = if (connected) deviceName else "None",
            monitoringActuallyActive = activeNow,
            blockedReason = blockedReason,
            broadcastAudioUnaffected = true
        )
        _status.value = next
        if (prev.connected != next.connected || prev.monitoringActuallyActive != next.monitoringActuallyActive) {
            eventBus.emit(EcosystemEvent.HeadphoneStateChanged(next))
            if (!connected && prev.connected) {
                eventBus.log("HeadphoneMonitor", "WARN", "Headphones unplugged; halted local monitor playback without interrupting broadcast.")
            } else if (connected && !prev.connected) {
                eventBus.log("HeadphoneMonitor", "INFO", "Detected ${outputType.label}: $deviceName")
            }
        }
        return next
    }

    fun setMonitoringEnabled(enabled: Boolean): HeadphoneMonitorStatus {
        val cur = _status.value
        if (enabled && !cur.connected) {
            stopTrackInternal()
            val blocked = cur.copy(
                monitoringEnabled = false,
                monitoringActuallyActive = false,
                blockedReason = "Cannot enable local monitoring without connected headphones (3.5mm AUX, USB-C, or Bluetooth)."
            )
            _status.value = blocked
            eventBus.emit(EcosystemEvent.HeadphoneStateChanged(blocked))
            return blocked
        }
        val active = enabled && cur.connected
        if (!active) stopTrackInternal() else ensureAudioTrackReady()
        val updated = cur.copy(
            monitoringEnabled = enabled,
            monitoringActuallyActive = active,
            blockedReason = if (cur.connected) null else cur.blockedReason,
            broadcastAudioUnaffected = true
        )
        _status.value = updated
        eventBus.emit(EcosystemEvent.HeadphoneStateChanged(updated))
        return updated
    }

    fun setMonitorVolume(volume: Float) {
        _status.update { it.copy(monitorVolume = volume.coerceIn(0f, 1.5f)) }
    }

    fun writeMonitorPcm(pcmMono: ShortArray, sampleRate: Int = 48_000) {
        val st = _status.value
        if (!st.connected || !st.monitoringEnabled || !st.monitoringActuallyActive || pcmMono.isEmpty()) {
            return
        }
        trackLock.withLock {
            val track = audioTrack ?: ensureAudioTrackReadyLocked(sampleRate) ?: return
            val vol = st.monitorVolume
            val scaled = if (vol == 1.0f) pcmMono else ShortArray(pcmMono.size) { idx ->
                (pcmMono[idx] * vol).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            runCatching {
                track.write(scaled, 0, scaled.size, AudioTrack.WRITE_NON_BLOCKING)
            }
        }
    }

    private fun ensureAudioTrackReady(sampleRate: Int = 48_000): AudioTrack? = trackLock.withLock {
        ensureAudioTrackReadyLocked(sampleRate)
    }

    private fun ensureAudioTrackReadyLocked(sampleRate: Int): AudioTrack? {
        if (!_status.value.connected) return null
        audioTrack?.let { existing ->
            preferredDevice?.let { dev -> runCatching { existing.setPreferredDevice(dev) } }
            return existing
        }
        return runCatching {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val track = AudioTrack(attrs, fmt, minBuf, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
            preferredDevice?.let { dev -> track.setPreferredDevice(dev) }
            track.play()
            audioTrack = track
            track
        }.getOrNull()
    }

    private fun stopTrackInternal() {
        trackLock.withLock {
            runCatching { audioTrack?.pause() }
            runCatching { audioTrack?.flush() }
            runCatching { audioTrack?.release() }
            audioTrack = null
        }
    }
}
