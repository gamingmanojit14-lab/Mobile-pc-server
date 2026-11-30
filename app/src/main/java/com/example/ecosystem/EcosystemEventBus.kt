package com.example.ecosystem

import com.example.model.OperatingMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed interface EcosystemEvent {
    data class SourceRegistered(val source: InputSource) : EcosystemEvent
    data class SourceRemoved(val sourceId: String) : EcosystemEvent
    data class CameraSwitched(val programChannelId: String?, val previewChannelId: String?) : EcosystemEvent
    data class WirelessJoinRequested(val request: WirelessCameraJoinRequest) : EcosystemEvent
    data class WirelessSessionChanged(val session: WirelessCameraSession, val connected: Boolean) : EcosystemEvent
    data class HeadphoneStateChanged(val status: HeadphoneMonitorStatus) : EcosystemEvent
    data class UsbDeviceUpdated(val devices: List<UsbAttachedDeviceInfo>) : EcosystemEvent
    data class GamingCaptureChanged(val active: Boolean, val reason: String) : EcosystemEvent
    data class AudioClippingDetected(val channelId: String, val levelDb: Float) : EcosystemEvent
    data class ModeTransitioned(val mode: OperatingMode, val roleDescription: String) : EcosystemEvent
    data class PipelineLog(val source: String, val level: String, val message: String) : EcosystemEvent
}

class EcosystemEventBus {
    private val _events = MutableSharedFlow<EcosystemEvent>(
        replay = 0,
        extraBufferCapacity = 128
    )
    val events: SharedFlow<EcosystemEvent> = _events.asSharedFlow()

    fun emit(event: EcosystemEvent) {
        _events.tryEmit(event)
    }

    fun log(source: String, level: String, message: String) {
        _events.tryEmit(EcosystemEvent.PipelineLog(source, level, message))
    }
}
