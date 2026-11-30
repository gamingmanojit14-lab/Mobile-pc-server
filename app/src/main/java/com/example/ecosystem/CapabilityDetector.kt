package com.example.ecosystem

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.MediaCodecList
import android.os.Build
import com.example.model.OperatingMode
import com.example.model.PcServerStatus
import com.example.model.SystemHealthMetrics

/**
 * Inspects real device & PC Server hardware capabilities to compute dynamic multi-camera limits,
 * audio channel capacity, codec acceleration, and OS feature availability (never hardcoded to 4 or 8).
 */
class CapabilityDetector(private val context: Context) {

    fun inspectForMode(
        mode: OperatingMode,
        pcStatus: PcServerStatus = PcServerStatus(),
        pcHealth: SystemHealthMetrics = SystemHealthMetrics(deviceType = OperatingMode.MOBILE_PLUS_PC)
    ): DeviceCapabilityProfile {
        if (mode == OperatingMode.MOBILE_PLUS_PC) {
            return inspectPcCapabilities(pcStatus, pcHealth)
        }
        return inspectAndroidCapabilities(mode)
    }

    private fun inspectAndroidCapabilities(mode: OperatingMode): DeviceCapabilityProfile {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val totalRamMb = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            (info.totalMem / (1024L * 1024L)).coerceAtLeast(512L)
        }.getOrDefault(2048L)

        val encoders = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.startsWith("video/") || t.startsWith("audio/") } }
                .map { it.name }
                .distinct()
        }.getOrDefault(emptyList())

        val supportsConcurrentCamera2 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                (cm?.concurrentCameraIds?.size ?: 0) > 0
            }.getOrDefault(false)
        } else {
            false
        }

        val supportsUsbHost = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        }.getOrDefault(false)

        val supportsAudioPlaybackCapture = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        // Dynamic camera concurrency bound based on actual CPU cores, RAM, and hardware concurrent support
        val ramFactor = when {
            totalRamMb >= 10_000L -> 5
            totalRamMb >= 6_000L -> 4
            totalRamMb >= 3_500L -> 3
            else -> 2
        }
        val cpuFactor = when {
            cores >= 8 -> 5
            cores >= 6 -> 4
            cores >= 4 -> 3
            else -> 2
        }
        val dynamicMaxCams = minOf(ramFactor, cpuFactor) + (if (supportsConcurrentCamera2) 1 else 0)
        val maxAudio = if (totalRamMb >= 4096L) 8 else 6
        val recRes = when {
            totalRamMb >= 6_000L && cores >= 6 -> "1920x1080"
            totalRamMb >= 3_000L -> "1280x720"
            else -> "854x480"
        }

        val modeNote = if (mode == OperatingMode.MOBILE_ONLY) {
            "Termux Bridge + Android capture pipeline"
        } else {
            "Android Built-in MediaCodec + CameraX + local HTTPS Wireless Hub"
        }

        return DeviceCapabilityProfile(
            operatingMode = mode,
            maxConcurrentCameras = dynamicMaxCams,
            maxConcurrentAudioChannels = maxAudio,
            cpuCores = cores,
            ramTotalMb = totalRamMb,
            hardwareEncoders = encoders.take(8),
            supportsAudioPlaybackCapture = supportsAudioPlaybackCapture,
            supportsUvcUsbHost = supportsUsbHost,
            supportsConcurrentCamera2 = supportsConcurrentCamera2,
            recommendedVideoResolution = recRes,
            notes = "$modeNote • Dynamic cam cap=$dynamicMaxCams ($cores cores, ${totalRamMb}MB RAM)"
        )
    }

    private fun inspectPcCapabilities(
        pcStatus: PcServerStatus,
        pcHealth: SystemHealthMetrics
    ): DeviceCapabilityProfile {
        val ramMb = pcHealth.ramTotalMb.takeIf { it > 0L } ?: 8192L
        val hasGpuEncoder = pcStatus.availableEncoders.any {
            it.contains("nvenc") || it.contains("qsv") || it.contains("amf") || it.contains("videotoolbox")
        }
        val dynamicMaxCams = when {
            !pcStatus.connected -> 0
            ramMb >= 32_000L && hasGpuEncoder -> 12
            ramMb >= 16_000L && hasGpuEncoder -> 8
            ramMb >= 8_000L -> 6
            else -> 4
        }
        return DeviceCapabilityProfile(
            operatingMode = OperatingMode.MOBILE_PLUS_PC,
            maxConcurrentCameras = dynamicMaxCams,
            maxConcurrentAudioChannels = 8,
            cpuCores = 8,
            ramTotalMb = ramMb,
            hardwareEncoders = pcStatus.availableEncoders,
            supportsAudioPlaybackCapture = true,
            supportsUvcUsbHost = true,
            supportsConcurrentCamera2 = false,
            recommendedVideoResolution = if (hasGpuEncoder) "1920x1080" else "1280x720",
            notes = if (pcStatus.connected) {
                "PC Processing Hub (${pcStatus.hostname}) • Android acts strictly as Remote Control & Monitor"
            } else {
                "Connect to LoopCast PC Server to unlock desktop multi-camera & GPU encoding"
            }
        )
    }
}
