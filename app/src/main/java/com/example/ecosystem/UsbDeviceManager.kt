package com.example.ecosystem

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.model.OperatingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Real Android USB OTG Host manager detecting USB Video Class (UVC = 14) external cameras
 * and USB Audio Class (UAC = 1) microphones/capture cards, handling ACTION_USB_PERMISSION,
 * cross-checking OS HAL availability (Camera2 LENS_FACING_EXTERNAL / AudioDeviceInfo USB),
 * and reporting honest compatibility status.
 */
class UsbDeviceManager(
    private val context: Context,
    private val inputRegistry: UnifiedInputRegistry,
    private val eventBus: EcosystemEventBus,
    private val onChannelDiscovered: (CameraChannelState) -> Unit,
    private val onChannelRemoved: (String) -> Unit
) {
    private val _usbDevices = MutableStateFlow<List<UsbAttachedDeviceInfo>>(emptyList())
    val usbDevices: StateFlow<List<UsbAttachedDeviceInfo>> = _usbDevices.asStateFlow()

    private val _usbHostSupported = MutableStateFlow(checkUsbHostFeature())
    val usbHostSupported: StateFlow<Boolean> = _usbHostSupported.asStateFlow()

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    eventBus.log("UsbHost", "INFO", "USB device attached; inspecting UVC/UAC interfaces...")
                    scanAttachedDevices(OperatingMode.BUILT_IN_ANDROID)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    eventBus.log("UsbHost", "INFO", "USB device detached; cleaning up USB channels.")
                    scanAttachedDevices(OperatingMode.BUILT_IN_ANDROID)
                }
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    eventBus.log(
                        "UsbHost",
                        if (granted) "INFO" else "WARN",
                        if (granted) "USB host permission granted." else "USB host permission denied by user."
                    )
                    scanAttachedDevices(OperatingMode.BUILT_IN_ANDROID)
                }
            }
        }
    }

    fun registerReceiver() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun unregisterReceiver() {
        if (!registered) return
        runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    fun checkUsbHostFeature(): Boolean = runCatching {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
    }.getOrDefault(false)

    fun scanAttachedDevices(ownerMode: OperatingMode): List<UsbAttachedDeviceInfo> {
        _usbHostSupported.value = checkUsbHostFeature()
        if (ownerMode == OperatingMode.MOBILE_PLUS_PC) {
            // In Only PC Mode, USB cameras/mics connect directly to the PC
            return emptyList()
        }
        inputRegistry.clearByTypeAndOwner(InputSourceType.USB_MIC, ownerMode)
        val usbMgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        if (usbMgr == null || !_usbHostSupported.value) {
            _usbDevices.value = emptyList()
            return emptyList()
        }

        val halExternalCameras = findExternalHalCameraIds()
        val usbAudioInputs = findUsbAudioInputDevices()
        val list = usbMgr.deviceList?.values?.toList().orEmpty()
        val result = mutableListOf<UsbAttachedDeviceInfo>()

        for ((index, dev) in list.withIndex()) {
            val info = inspectUsbDevice(
                dev = dev,
                hasPerm = runCatching { usbMgr.hasPermission(dev) }.getOrDefault(false),
                halExternalCamId = halExternalCameras.getOrNull(index),
                audioInputId = usbAudioInputs.getOrNull(index)?.id
            )
            result += info

            val baseId = "usb_${dev.vendorId}_${dev.productId}_${dev.deviceId}"
            if (info.hasVideoClass) {
                val chanId = if (info.halCameraId != null) "cam_usb_hal_${info.halCameraId}" else "cam_usb_raw_$baseId"
                val status = when {
                    !info.permissionGranted -> InputConnectionStatus.PERMISSION_REQUIRED
                    info.halCameraId != null -> InputConnectionStatus.CONNECTED
                    else -> InputConnectionStatus.UNSUPPORTED
                }
                val errMsg = when {
                    !info.permissionGranted -> "Tap Grant USB Permission to initialize UVC device."
                    info.halCameraId == null -> "USB UVC device detected, but this Android kernel does not expose an External Camera HAL node (LENS_FACING_EXTERNAL)."
                    else -> null
                }
                inputRegistry.registerOrUpdate(
                    InputSource(
                        sourceId = chanId,
                        name = "USB Cam: ${info.productName}",
                        type = InputSourceType.USB_CAMERA,
                        ownerMode = ownerMode,
                        connectionStatus = status,
                        videoCapability = VideoCapability(
                            supportedResolutions = listOf("1280x720", "640x480"),
                            maxFps = 30,
                            supportsPreview = info.halCameraId != null,
                            supportsLiveComposition = info.halCameraId != null
                        ),
                        resolution = if (info.halCameraId != null) "1280x720" else "—",
                        fps = if (info.halCameraId != null) 30 else 0,
                        processingStatus = info.compatibilityMessage,
                        errorStatus = errMsg
                    )
                )
                onChannelDiscovered(
                    CameraChannelState(
                        channelId = chanId,
                        sourceId = chanId,
                        label = "USB: ${info.productName}",
                        sourceType = InputSourceType.USB_CAMERA,
                        status = status,
                        lensFacing = "USB OTG",
                        resolution = if (info.halCameraId != null) "1280x720" else "Unsupported HAL",
                        fps = if (info.halCameraId != null) 30 else 0,
                        usbVendorProduct = String.format("%04X:%04X", info.vendorId, info.productId),
                        lastError = errMsg
                    )
                )
            }
            if (info.hasAudioClass) {
                val micId = "mic_usb_$baseId"
                val status = when {
                    !info.permissionGranted -> InputConnectionStatus.PERMISSION_REQUIRED
                    info.audioInputDeviceId != null -> InputConnectionStatus.CONNECTED
                    else -> InputConnectionStatus.AVAILABLE
                }
                inputRegistry.registerOrUpdate(
                    InputSource(
                        sourceId = micId,
                        name = "USB Audio: ${info.productName}",
                        type = InputSourceType.USB_MIC,
                        ownerMode = ownerMode,
                        connectionStatus = status,
                        audioCapability = AudioCapability(
                            sampleRates = listOf(48000, 44100),
                            channelCount = 1,
                            formatLabel = "USB PCM 16-bit",
                            supportsNoiseSuppression = true
                        ),
                        audioFormat = "48kHz USB PCM",
                        audioChannels = 1,
                        processingStatus = if (info.audioInputDeviceId != null) {
                            "USB Audio Input Ready"
                        } else {
                            "USB Audio interface detected"
                        }
                    )
                )
            }
        }

        // Remove disconnected USB channels
        val activeUsbCamIds = result.filter { it.hasVideoClass }.map {
            val baseId = "usb_${it.vendorId}_${it.productId}_${it.deviceId}"
            if (it.halCameraId != null) "cam_usb_hal_${it.halCameraId}" else "cam_usb_raw_$baseId"
        }.toSet()
        inputRegistry.cameraSources(ownerMode)
            .filter { it.type == InputSourceType.USB_CAMERA && it.sourceId !in activeUsbCamIds }
            .forEach {
                inputRegistry.unregister(it.sourceId)
                onChannelRemoved(it.sourceId)
            }

        _usbDevices.value = result
        eventBus.emit(EcosystemEvent.UsbDeviceUpdated(result))
        return result
    }

    fun requestPermissionForDevice(deviceId: Int): Boolean {
        val usbMgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val target = usbMgr.deviceList?.values?.firstOrNull { it.deviceId == deviceId } ?: return false
        if (usbMgr.hasPermission(target)) return true
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(
            context,
            deviceId,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        usbMgr.requestPermission(target, pi)
        return true
    }

    private fun inspectUsbDevice(
        dev: UsbDevice,
        hasPerm: Boolean,
        halExternalCamId: String?,
        audioInputId: Int?
    ): UsbAttachedDeviceInfo {
        var hasUvc = dev.deviceClass == UsbConstants.USB_CLASS_VIDEO
        var hasUac = dev.deviceClass == UsbConstants.USB_CLASS_AUDIO
        for (i in 0 until dev.interfaceCount) {
            val iface = dev.getInterface(i)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_VIDEO) hasUvc = true
            if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO) hasUac = true
        }
        val compatible = (hasUvc && halExternalCamId != null) || (hasUac && audioInputId != null)
        val note = buildString {
            if (!hasUvc && !hasUac) append("Not a USB Video/Audio class device")
            else {
                if (hasUvc) {
                    append(if (halExternalCamId != null) "UVC Camera HAL ready ($halExternalCamId)" else "UVC detected (no Android External Camera HAL)")
                }
                if (hasUac) {
                    if (isNotEmpty()) append(" • ")
                    append(if (audioInputId != null) "USB Audio Input ready" else "USB Audio Class detected")
                }
                if (!hasPerm) append(" • Permission needed")
            }
        }
        return UsbAttachedDeviceInfo(
            deviceId = dev.deviceId,
            deviceName = dev.deviceName,
            productName = (dev.productName ?: dev.manufacturerName ?: "USB Device").trim(),
            vendorId = dev.vendorId,
            productId = dev.productId,
            hasVideoClass = hasUvc,
            hasAudioClass = hasUac,
            permissionGranted = hasPerm,
            halCameraId = halExternalCamId,
            audioInputDeviceId = audioInputId,
            compatible = compatible,
            compatibilityMessage = note
        )
    }

    private fun findExternalHalCameraIds(): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return emptyList()
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptyList()
        return runCatching {
            cm.cameraIdList.filter { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
            }
        }.getOrDefault(emptyList())
    }

    private fun findUsbAudioInputDevices(): List<AudioDeviceInfo> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return emptyList()
        return runCatching {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { dev ->
                dev.type == AudioDeviceInfo.TYPE_USB_DEVICE || dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.example.loopcast.USB_PERMISSION"
    }
}
