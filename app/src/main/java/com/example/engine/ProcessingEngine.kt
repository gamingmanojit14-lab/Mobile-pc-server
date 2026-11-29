package com.example.engine

import com.example.model.ActiveDownloadProgress
import com.example.model.AudioMixerState
import com.example.model.MediaProbeInfo
import com.example.model.OperatingMode
import com.example.model.ResolvedDownloadPlan
import com.example.model.StreamRequest
import com.example.model.StreamTelemetry
import com.example.model.StudioEngineLog
import com.example.model.SystemHealthMetrics
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

sealed class EngineResult<out T> {
    data class Success<T>(val data: T, val message: String = "") : EngineResult<T>()
    data class Failure(val reason: String, val troubleshooting: String = "") : EngineResult<Nothing>()
}

data class CompletedDownloadResult(
    val taskId: String,
    val localFilePath: String,
    val fileSizeBytes: Long,
    val formatExt: String,
    val resolutionLabel: String,
    val durationSeconds: Long,
    val sha256Checksum: String?,
    val isVerifiedPlayable: Boolean
)

/**
 * Shared command & telemetry contract implemented by BOTH the Mobile Termux Processing Engine
 * and the Remote PC Processing Engine. The Android controller routes all tasks through this interface.
 */
interface ProcessingEngine {
    val mode: OperatingMode
    val telemetry: StateFlow<StreamTelemetry>
    val systemHealth: StateFlow<SystemHealthMetrics>
    val engineLogs: SharedFlow<StudioEngineLog>

    suspend fun refreshHealth(): EngineResult<SystemHealthMetrics>

    suspend fun startStream(request: StreamRequest): EngineResult<String>
    suspend fun stopStream(): EngineResult<Unit>
    suspend fun restartStream(request: StreamRequest): EngineResult<String>

    suspend fun startRecording(
        taskId: String,
        inputMediaPath: String,
        outputPath: String,
        format: String
    ): EngineResult<String>

    suspend fun stopRecording(): EngineResult<Unit>

    suspend fun updateAudioMixer(state: AudioMixerState): EngineResult<Unit>

    suspend fun probeDownloadUrl(url: String): EngineResult<MediaProbeInfo>
    suspend fun startDownload(
        taskId: String,
        url: String,
        formatId: String,
        audioOnly: Boolean,
        extractMp3: Boolean,
        remuxMp4: Boolean,
        outputDir: String
    ): EngineResult<String>

    suspend fun startAdvancedDownload(
        taskId: String,
        plan: ResolvedDownloadPlan,
        onProgress: (ActiveDownloadProgress) -> Unit = {}
    ): EngineResult<CompletedDownloadResult>

    suspend fun updateYtDlp(): EngineResult<String>

    suspend fun startConversion(
        taskId: String,
        inputPath: String,
        outputPath: String,
        outputFormat: String,
        resolution: String,
        bitrateKbps: Int,
        codec: String,
        extractAudioOnly: Boolean
    ): EngineResult<String>

    suspend fun cancelTask(taskId: String): EngineResult<Unit>
}
