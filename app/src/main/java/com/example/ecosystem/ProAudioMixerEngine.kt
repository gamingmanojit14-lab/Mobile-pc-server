package com.example.ecosystem

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.example.engine.PcApiClient
import com.example.model.MicSource
import com.example.model.OperatingMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

data class MixedAudioFrame(
    val broadcastPcm: ShortArray,
    val monitorPcm: ShortArray,
    val recordingPcm: ShortArray,
    val broadcastRmsDb: Float,
    val broadcastClipping: Boolean
)

/**
 * Pro 8-Channel Audio Mixer Engine supporting independent Volume, Gain, Mute, Routing
 * (Broadcast / Local Monitor / Recording), Audio Ducking, Mic-only DSP Noise Suppression,
 * Headphone-only Monitoring, and real-time Android AudioRecord + LAN PC transport.
 */
class ProAudioMixerEngine(
    private val context: Context,
    private val inputRegistry: UnifiedInputRegistry,
    private val eventBus: EcosystemEventBus,
    private val dspProcessor: AudioDspProcessor,
    private val headphoneMonitor: HeadphoneMonitorEngine,
    private val pcApiClient: PcApiClient,
    private val onBroadcastMixedAudio: ((ShortArray) -> Unit)? = null
) {
    private val _channels = MutableStateFlow(buildDefaultChannels())
    val channels: StateFlow<List<ProAudioChannelState>> = _channels.asStateFlow()

    private val _micDspConfig = MutableStateFlow(
        MicDspConfig(hardwareNsAvailable = dspProcessor.isHardwareNoiseSuppressorAvailable())
    )
    val micDspConfig: StateFlow<MicDspConfig> = _micDspConfig.asStateFlow()

    private var captureJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var hwEffects: AudioDspProcessor.HardwareEffectsHandle? = null
    private var pcMicSocket: WebSocket? = null

    @Volatile
    private var pcMicSocketReady: Boolean = false

    @Volatile
    var isMicCapturing: Boolean = false
        private set

    @Volatile
    private var activeMicChannelId: String = ProAudioChannelType.BUILT_IN_MIC.name

    @Volatile
    private var duckingGainCurrent: Float = 1.0f

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun updateMicDspConfig(transform: (MicDspConfig) -> MicDspConfig) {
        _micDspConfig.update { current ->
            val next = transform(current)
            val nsApplied = next.noiseSuppressionEnabled
            _channels.update { list ->
                list.map { ch ->
                    if (ch.type.isMicrophone) ch.copy(noiseSuppressionApplied = nsApplied)
                    else ch.copy(noiseSuppressionApplied = false)
                }
            }
            next
        }
    }

    fun setNoiseSuppressionLevel(level: NoiseSuppressionLevel) {
        updateMicDspConfig {
            it.copy(
                noiseSuppressionEnabled = true,
                level = level,
                noiseGateThresholdDb = level.gateDb,
                highPassCutoffHz = level.hpfHz,
                compressorRatio = level.compressionRatio
            )
        }
    }

    fun updateChannel(channelId: String, transform: (ProAudioChannelState) -> ProAudioChannelState) {
        _channels.update { list ->
            list.map { ch ->
                if (ch.channelId == channelId) {
                    val updated = transform(ch)
                    // Enforce safety invariant: non-mic channels NEVER have mic noise suppression
                    if (!ch.type.isMicrophone) updated.copy(noiseSuppressionApplied = false)
                    else updated
                } else ch
            }
        }
    }

    fun setChannelAvailable(channelId: String, available: Boolean, enabled: Boolean? = null, note: String? = null) {
        _channels.update { list ->
            list.map { ch ->
                if (ch.channelId == channelId) {
                    ch.copy(
                        available = available,
                        enabled = enabled ?: ch.enabled,
                        statusNote = note ?: ch.statusNote
                    )
                } else ch
            }
        }
    }

    fun syncAvailableInputsForMode(mode: OperatingMode) {
        if (mode == OperatingMode.MOBILE_PLUS_PC) {
            // In Only PC Mode, audio mixing & device capture run on the PC Server
            return
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val inputs = runCatching {
            am?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val hasUsbMic = inputs.any {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val hasBtMic = inputs.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        val hasExt = inputs.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_LINE_ANALOG
        }

        setChannelAvailable(
            ProAudioChannelType.USB_MIC.name,
            available = hasUsbMic,
            note = if (hasUsbMic) "USB Mic Connected" else "No USB Mic attached"
        )
        setChannelAvailable(
            ProAudioChannelType.BLUETOOTH_MIC.name,
            available = hasBtMic,
            note = if (hasBtMic) "Bluetooth Mic Ready" else "No Bluetooth Mic paired"
        )
        setChannelAvailable(
            ProAudioChannelType.EXTERNAL_AUDIO_INPUT.name,
            available = hasExt,
            note = if (hasExt) "Line/Headset Input Ready" else "No External Audio jack"
        )

        val micPerm = hasRecordAudioPermission()
        inputRegistry.registerOrUpdate(
            InputSource(
                sourceId = "audio_built_in_mic",
                name = "Built-in Microphone",
                type = InputSourceType.BUILT_IN_MIC,
                ownerMode = mode,
                connectionStatus = if (micPerm) {
                    if (isMicCapturing) InputConnectionStatus.CONNECTED else InputConnectionStatus.AVAILABLE
                } else {
                    InputConnectionStatus.PERMISSION_REQUIRED
                },
                audioCapability = AudioCapability(listOf(48000), 1, "PCM 16-bit", supportsNoiseSuppression = true),
                audioFormat = "48kHz PCM • DSP NS",
                audioChannels = 1,
                processingStatus = if (micPerm) "Ready" else "Grant RECORD_AUDIO"
            )
        )
    }

    fun startMicCapture(
        scope: CoroutineScope,
        micSource: MicSource,
        streamToPc: Boolean,
        onTelemetry: (levelDb: Float, clipping: Boolean, pcConnected: Boolean) -> Unit
    ): Boolean {
        if (!hasRecordAudioPermission()) return false
        stopMicCapture()

        val sampleRate = 48_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false

        val audioSourceId = when (micSource) {
            MicSource.ANDROID_PHONE -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            MicSource.EXTERNAL_MIC -> MediaRecorder.AudioSource.MIC
            MicSource.PC_MICROPHONE -> MediaRecorder.AudioSource.MIC
        }

        val record = try {
            AudioRecord(
                audioSourceId,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, 4096)
            )
        } catch (_: SecurityException) {
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            return false
        }

        activeMicChannelId = when (micSource) {
            MicSource.EXTERNAL_MIC -> {
                val usbAvailable = _channels.value.firstOrNull { it.channelId == ProAudioChannelType.USB_MIC.name }?.available == true
                if (usbAvailable) ProAudioChannelType.USB_MIC.name else ProAudioChannelType.EXTERNAL_AUDIO_INPUT.name
            }
            else -> ProAudioChannelType.BUILT_IN_MIC.name
        }

        // Route preferred AudioDeviceInfo if external/Bluetooth mic selected
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (micSource == MicSource.EXTERNAL_MIC && am != null) {
            val preferred = runCatching {
                am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                }
            }.getOrNull()
            if (preferred != null) {
                runCatching { record.setPreferredDevice(preferred) }
            }
        }

        dspProcessor.resetState()
        val cfg = _micDspConfig.value
        val effects = dspProcessor.attachHardwareEffects(record.audioSessionId, cfg)
        hwEffects = effects
        updateMicDspConfig {
            it.copy(
                hardwareNsActive = effects.nsActive,
                hardwareAecActive = effects.aecActive,
                hardwareAgcActive = effects.agcActive
            )
        }

        if (streamToPc) {
            pcMicSocket = pcApiClient.openMicAudioWebSocket(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    pcMicSocketReady = true
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    pcMicSocketReady = false
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    pcMicSocketReady = false
                }
            })
        }

        audioRecord = record
        isMicCapturing = true
        setChannelAvailable(activeMicChannelId, available = true, enabled = true, note = "Capturing 48kHz")
        runCatching { record.startRecording() }

        captureJob = scope.launch(Dispatchers.IO) {
            val rawBuf = ShortArray(960)
            val byteBuf = ByteArray(rawBuf.size * 2)
            while (isActive && isMicCapturing) {
                val read = record.read(rawBuf, 0, rawBuf.size)
                if (read <= 0) continue
                val frame = if (read == rawBuf.size) rawBuf else rawBuf.copyOf(read)
                val processedMic = dspProcessor.processMicPcm(frame, sampleRate, _micDspConfig.value)
                val mixed = mixPcmFrame(mapOf(activeMicChannelId to processedMic))
                val micState = _channels.value.firstOrNull { it.channelId == activeMicChannelId }
                val micLevel = micState?.levelDb ?: -60f
                val micClip = micState?.clipping ?: false

                if (streamToPc && pcMicSocketReady) {
                    ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                        .put(processedMic, 0, processedMic.size)
                    pcMicSocket?.send(byteBuf.toByteString(0, processedMic.size * 2))
                }

                onTelemetry(micLevel, micClip, pcMicSocketReady)
                if (mixed.broadcastPcm.isNotEmpty()) {
                    onBroadcastMixedAudio?.invoke(mixed.broadcastPcm)
                }
            }
        }
        return true
    }

    fun stopMicCapture() {
        isMicCapturing = false
        captureJob?.cancel()
        captureJob = null
        hwEffects?.release()
        hwEffects = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { pcMicSocket?.close(1000, "Mic stopped") }
        pcMicSocket = null
        pcMicSocketReady = false
        updateChannel(activeMicChannelId) {
            it.copy(enabled = false, levelDb = -60f, peakDb = -60f, clipping = false, statusNote = "Standby")
        }
    }

    /**
     * Mixes arbitrary per-channel PCM frames into separate Broadcast, Headphone Monitor, and Recording
     * output buffers, enforcing:
     * - Mic-only DSP (Game/Video audio never suppressed)
     * - Independent channel volume, pre-mix gain, mute, and routing flags
     * - Optional smooth Audio Ducking of Main Video + Game Audio when voice speech is active
     * - Headphone-only local monitoring (never speaker)
     */
    fun mixPcmFrame(
        channelInputs: Map<String, ShortArray>,
        sampleRate: Int = 48_000
    ): MixedAudioFrame {
        if (channelInputs.isEmpty()) {
            val empty = ShortArray(0)
            return MixedAudioFrame(empty, empty, empty, -60f, false)
        }
        val frameLen = channelInputs.values.maxOfOrNull { it.size } ?: 0
        if (frameLen == 0) {
            val empty = ShortArray(0)
            return MixedAudioFrame(empty, empty, empty, -60f, false)
        }

        val broadcastAcc = DoubleArray(frameLen)
        val monitorAcc = DoubleArray(frameLen)
        val recordingAcc = DoubleArray(frameLen)

        val dspCfg = _micDspConfig.value
        val snapshot = _channels.value

        // Process microphone channels first so speech detection & DSP state update
        // BEFORE computing audio ducking gain for game/video channels (independent of list order).
        val processedMicFrames = HashMap<String, ShortArray>()
        for (ch in snapshot) {
            if (!ch.type.isMicrophone) continue
            val raw = channelInputs[ch.channelId] ?: continue
            processedMicFrames[ch.channelId] = dspProcessor.processMicPcm(raw, sampleRate, dspCfg)
        }

        val duckTarget = if (dspCfg.audioDuckingEnabled && dspProcessor.isMicSpeechActive) {
            AudioDspProcessor.dbToLinear(dspCfg.duckingReductionDb.coerceIn(-24f, 0f))
        } else 1.0f
        duckingGainCurrent += 0.2f * (duckTarget - duckingGainCurrent)

        for (ch in snapshot) {
            val raw = channelInputs[ch.channelId] ?: continue
            val samples = if (ch.type.isMicrophone) {
                processedMicFrames[ch.channelId] ?: raw
            } else {
                raw
            }

            val gainLinear = 10.0.pow(ch.gainDb / 20.0).toFloat()
            val duckFactor = if (!ch.type.isMicrophone &&
                (ch.type == ProAudioChannelType.MAIN_VIDEO_AUDIO || ch.type == ProAudioChannelType.GAME_SYSTEM_AUDIO)
            ) {
                duckingGainCurrent
            } else 1.0f

            val effectiveScale = if (!ch.enabled || ch.muted) 0f else (ch.volume * gainLinear * duckFactor)
            val channelOut = ShortArray(samples.size)
            for (i in samples.indices) {
                val s = (samples[i] * effectiveScale).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                channelOut[i] = s.toShort()
                if (ch.routeToBroadcast) broadcastAcc[i] += s.toDouble()
                if (ch.routeToMonitor) monitorAcc[i] += s.toDouble()
                if (ch.routeToRecording) recordingAcc[i] += s.toDouble()
            }

            val rmsDb = AudioDspProcessor.computeRmsDb(channelOut)
            val peakDb = AudioDspProcessor.computePeakDb(channelOut)
            val clip = AudioDspProcessor.isClipping(channelOut)
            updateChannel(ch.channelId) {
                it.copy(
                    levelDb = rmsDb,
                    peakDb = peakDb,
                    clipping = clip,
                    noiseSuppressionApplied = ch.type.isMicrophone && dspCfg.noiseSuppressionEnabled
                )
            }
            if (clip) {
                eventBus.emit(EcosystemEvent.AudioClippingDetected(ch.channelId, peakDb))
            }
        }

        val broadcastOut = clampAccToShortArray(broadcastAcc)
        val monitorOut = clampAccToShortArray(monitorAcc)
        val recordingOut = clampAccToShortArray(recordingAcc)

        // Feed monitor PCM strictly to headphones (no-op if unplugged)
        headphoneMonitor.writeMonitorPcm(monitorOut, sampleRate)

        return MixedAudioFrame(
            broadcastPcm = broadcastOut,
            monitorPcm = monitorOut,
            recordingPcm = recordingOut,
            broadcastRmsDb = AudioDspProcessor.computeRmsDb(broadcastOut),
            broadcastClipping = AudioDspProcessor.isClipping(broadcastOut)
        )
    }

    private fun clampAccToShortArray(acc: DoubleArray): ShortArray {
        val out = ShortArray(acc.size)
        for (i in acc.indices) {
            out[i] = acc[i].toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    companion object {
        fun buildDefaultChannels(): List<ProAudioChannelState> = listOf(
            ProAudioChannelState(
                channelId = ProAudioChannelType.MAIN_VIDEO_AUDIO.name,
                type = ProAudioChannelType.MAIN_VIDEO_AUDIO,
                label = "Main Video Audio",
                enabled = true,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = false,
                statusNote = "Unprocessed (No NS)"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.GAME_SYSTEM_AUDIO.name,
                type = ProAudioChannelType.GAME_SYSTEM_AUDIO,
                label = "Game / System Audio",
                enabled = true,
                routeToBroadcast = true,
                routeToMonitor = true,
                routeToRecording = true,
                noiseSuppressionApplied = false,
                statusNote = "Unprocessed (No NS)"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.WIRELESS_CAMERA_AUDIO.name,
                type = ProAudioChannelType.WIRELESS_CAMERA_AUDIO,
                label = "Wireless Camera Audio",
                enabled = false,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = false,
                statusNote = "Awaiting wireless client"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.BUILT_IN_MIC.name,
                type = ProAudioChannelType.BUILT_IN_MIC,
                label = "Built-in Mic",
                enabled = false,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = true,
                statusNote = "Voice DSP + NS Ready"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.USB_MIC.name,
                type = ProAudioChannelType.USB_MIC,
                label = "USB Microphone",
                enabled = false,
                available = false,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = true,
                statusNote = "No USB Mic attached"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.BLUETOOTH_MIC.name,
                type = ProAudioChannelType.BLUETOOTH_MIC,
                label = "Bluetooth Microphone",
                enabled = false,
                available = false,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = true,
                statusNote = "No Bluetooth Mic paired"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.EXTERNAL_AUDIO_INPUT.name,
                type = ProAudioChannelType.EXTERNAL_AUDIO_INPUT,
                label = "External Audio Input",
                enabled = false,
                available = false,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = true,
                statusNote = "No External Audio jack"
            ),
            ProAudioChannelState(
                channelId = ProAudioChannelType.USB_CAMERA_AUDIO.name,
                type = ProAudioChannelType.USB_CAMERA_AUDIO,
                label = "USB Camera Audio",
                enabled = false,
                available = false,
                routeToBroadcast = true,
                routeToMonitor = false,
                routeToRecording = true,
                noiseSuppressionApplied = true,
                statusNote = "No USB Camera attached"
            )
        )
    }
}
