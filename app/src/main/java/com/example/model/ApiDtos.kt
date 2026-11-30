package com.example.model

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class PairRequestDto(
    @Json(name = "pairing_code") val pairingCode: String,
    @Json(name = "device_name") val deviceName: String,
    @Json(name = "device_id") val deviceId: String
)

@JsonClass(generateAdapter = true)
data class PairResponseDto(
    @Json(name = "token") val token: String = "",
    @Json(name = "pc_id") val pcId: String = "",
    @Json(name = "hostname") val hostname: String = "",
    @Json(name = "port") val port: Int = 8765,
    @Json(name = "status") val status: String = "APPROVED",
    @Json(name = "request_id") val requestId: String? = null,
    @Json(name = "message") val message: String? = null
)

@JsonClass(generateAdapter = true)
data class PairApprovalStatusDto(
    @Json(name = "request_id") val requestId: String,
    @Json(name = "status") val status: String,
    @Json(name = "token") val token: String? = null,
    @Json(name = "pc_id") val pcId: String? = null,
    @Json(name = "hostname") val hostname: String? = null,
    @Json(name = "port") val port: Int? = null,
    @Json(name = "message") val message: String? = null
)

@JsonClass(generateAdapter = true)
data class ServerHealthDto(
    @Json(name = "status") val status: String,
    @Json(name = "hostname") val hostname: String,
    @Json(name = "ip_address") val ipAddress: String,
    @Json(name = "port") val port: Int,
    @Json(name = "ffmpeg_version") val ffmpegVersion: String,
    @Json(name = "ytdlp_version") val ytdlpVersion: String,
    @Json(name = "cpu_info") val cpuInfo: String,
    @Json(name = "gpu_info") val gpuInfo: String,
    @Json(name = "available_encoders") val availableEncoders: List<String>,
    @Json(name = "active_jobs") val activeJobs: Int,
    @Json(name = "media_dir") val mediaDir: String,
    @Json(name = "cpu_percent") val cpuPercent: Float,
    @Json(name = "gpu_percent") val gpuPercent: Float?,
    @Json(name = "ram_used_mb") val ramUsedMb: Long,
    @Json(name = "ram_total_mb") val ramTotalMb: Long,
    @Json(name = "vram_used_mb") val vramUsedMb: Long?,
    @Json(name = "vram_total_mb") val vramTotalMb: Long?,
    @Json(name = "storage_free_gb") val storageFreeGb: Float,
    @Json(name = "storage_total_gb") val storageTotalGb: Float,
    @Json(name = "gpu_temp_c") val gpuTempC: Float?,
    @Json(name = "net_kbps") val netKbps: Float?
)

@JsonClass(generateAdapter = true)
data class StartStreamRequestDto(
    @Json(name = "task_id") val taskId: String,
    @Json(name = "platform") val platform: String,
    @Json(name = "server_url") val serverUrl: String,
    @Json(name = "stream_key") val streamKey: String,
    @Json(name = "media_sources") val mediaSources: List<String>,
    @Json(name = "resolution") val resolution: String,
    @Json(name = "fps") val fps: Int,
    @Json(name = "video_bitrate_kbps") val videoBitrateKbps: Int,
    @Json(name = "audio_bitrate_kbps") val audioBitrateKbps: Int,
    @Json(name = "encoder_preference") val encoderPreference: String,
    @Json(name = "loop_mode") val loopMode: String,
    @Json(name = "loop_count") val loopCount: Int,
    @Json(name = "transition_type") val transitionType: String,
    @Json(name = "transition_duration_sec") val transitionDurationSec: Float,
    @Json(name = "video_audio_enabled") val videoAudioEnabled: Boolean,
    @Json(name = "video_volume") val videoVolume: Float,
    @Json(name = "mic_enabled") val micEnabled: Boolean,
    @Json(name = "mic_volume") val micVolume: Float,
    @Json(name = "mic_source") val micSource: String,
    @Json(name = "watermark_enabled") val watermarkEnabled: Boolean,
    @Json(name = "watermark_text") val watermarkText: String,
    @Json(name = "watermark_logo") val watermarkLogo: String,
    @Json(name = "watermark_position") val watermarkPosition: String,
    @Json(name = "watermark_opacity") val watermarkOpacity: Float,
    @Json(name = "watermark_duration_sec") val watermarkDurationSec: Int,
    @Json(name = "record_simultaneously") val recordSimultaneously: Boolean,
    @Json(name = "recording_format") val recordingFormat: String
)

@JsonClass(generateAdapter = true)
data class RemoteTaskDto(
    @Json(name = "task_id") val taskId: String,
    @Json(name = "task_type") val taskType: String,
    @Json(name = "status") val status: String,
    @Json(name = "progress") val progress: Float,
    @Json(name = "started_at") val startedAt: Long,
    @Json(name = "updated_at") val updatedAt: Long,
    @Json(name = "summary") val summary: String,
    @Json(name = "error") val error: String?
)

@JsonClass(generateAdapter = true)
data class StreamStatusDto(
    @Json(name = "is_live") val isLive: Boolean,
    @Json(name = "is_recording") val isRecording: Boolean,
    @Json(name = "task_id") val taskId: String?,
    @Json(name = "status") val status: String,
    @Json(name = "current_media") val currentMedia: String,
    @Json(name = "loop_iteration") val loopIteration: Int,
    @Json(name = "duration_sec") val durationSec: Long,
    @Json(name = "resolution") val resolution: String,
    @Json(name = "fps") val fps: Float,
    @Json(name = "bitrate_kbps") val bitrateKbps: Float,
    @Json(name = "dropped_frames") val droppedFrames: Long,
    @Json(name = "speed") val speed: String,
    @Json(name = "encoder") val encoder: String,
    @Json(name = "recording_bytes") val recordingBytes: Long,
    @Json(name = "error") val error: String?
)

@JsonClass(generateAdapter = true)
data class DownloadProbeRequestDto(
    @Json(name = "url") val url: String
)

@JsonClass(generateAdapter = true)
data class SubtitleTrackDto(
    @Json(name = "language_code") val languageCode: String,
    @Json(name = "name") val name: String = "",
    @Json(name = "extensions") val extensions: List<String> = emptyList(),
    @Json(name = "is_automatic") val isAutomatic: Boolean = false
)

@JsonClass(generateAdapter = true)
data class DownloadFormatDto(
    @Json(name = "format_id") val formatId: String,
    @Json(name = "ext") val ext: String,
    @Json(name = "resolution") val resolution: String,
    @Json(name = "fps") val fps: Int? = null,
    @Json(name = "vcodec") val vcodec: String = "none",
    @Json(name = "acodec") val acodec: String = "none",
    @Json(name = "filesize") val filesize: Long? = null,
    @Json(name = "audio_only") val audioOnly: Boolean = false,
    @Json(name = "width") val width: Int? = null,
    @Json(name = "height") val height: Int? = null,
    @Json(name = "bitrate_kbps") val bitrateKbps: Int? = null,
    @Json(name = "language") val language: String? = null,
    @Json(name = "format_note") val formatNote: String? = null,
    @Json(name = "audio_channels") val audioChannels: Int? = null,
    @Json(name = "video_only") val videoOnly: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class DownloadProbeResponseDto(
    @Json(name = "url") val url: String,
    @Json(name = "title") val title: String,
    @Json(name = "uploader") val uploader: String = "Unknown",
    @Json(name = "duration") val duration: Long = 0L,
    @Json(name = "thumbnail") val thumbnail: String? = null,
    @Json(name = "extractor") val extractor: String = "yt-dlp",
    @Json(name = "formats") val formats: List<DownloadFormatDto> = emptyList(),
    @Json(name = "video_id") val videoId: String = "",
    @Json(name = "description") val description: String = "",
    @Json(name = "channel") val channel: String? = null,
    @Json(name = "subtitles") val subtitles: List<SubtitleTrackDto> = emptyList(),
    @Json(name = "automatic_captions") val automaticCaptions: List<SubtitleTrackDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StartDownloadRequestDto(
    @Json(name = "task_id") val taskId: String,
    @Json(name = "url") val url: String,
    @Json(name = "format_id") val formatId: String,
    @Json(name = "audio_only") val audioOnly: Boolean,
    @Json(name = "extract_mp3") val extractMp3: Boolean,
    @Json(name = "remux_mp4") val remuxMp4: Boolean
)

@JsonClass(generateAdapter = true)
data class ConvertRequestDto(
    @Json(name = "task_id") val taskId: String,
    @Json(name = "input_path") val inputPath: String,
    @Json(name = "output_format") val outputFormat: String,
    @Json(name = "resolution") val resolution: String,
    @Json(name = "bitrate_kbps") val bitrateKbps: Int,
    @Json(name = "codec") val codec: String,
    @Json(name = "extract_audio") val extractAudio: Boolean
)

@JsonClass(generateAdapter = true)
data class PcMediaFileDto(
    @Json(name = "relative_path") val relativePath: String,
    @Json(name = "name") val name: String,
    @Json(name = "size_bytes") val sizeBytes: Long,
    @Json(name = "modified_at") val modifiedAt: Long,
    @Json(name = "sha256") val sha256: String?
)

@JsonClass(generateAdapter = true)
data class PlaylistSyncDto(
    @Json(name = "playlist_id") val playlistId: Long,
    @Json(name = "name") val name: String,
    @Json(name = "loop_mode") val loopMode: String,
    @Json(name = "loop_count") val loopCount: Int,
    @Json(name = "transition_type") val transitionType: String,
    @Json(name = "transition_duration_sec") val transitionDurationSec: Float,
    @Json(name = "video_volume") val videoVolume: Float,
    @Json(name = "mic_volume") val micVolume: Float,
    @Json(name = "items") val items: List<PlaylistSyncItemDto>
)

@JsonClass(generateAdapter = true)
data class PlaylistSyncItemDto(
    @Json(name = "media_uuid") val mediaUuid: String,
    @Json(name = "display_name") val displayName: String,
    @Json(name = "pc_relative_path") val pcRelativePath: String?,
    @Json(name = "lan_url") val lanUrl: String?,
    @Json(name = "order_index") val orderIndex: Int,
    @Json(name = "enabled") val enabled: Boolean
)

@JsonClass(generateAdapter = true)
data class AudioMixUpdateDto(
    @Json(name = "video_audio_enabled") val videoAudioEnabled: Boolean,
    @Json(name = "video_volume") val videoVolume: Float,
    @Json(name = "video_gain_db") val videoGainDb: Float,
    @Json(name = "mic_enabled") val micEnabled: Boolean,
    @Json(name = "mic_volume") val micVolume: Float,
    @Json(name = "mic_gain_db") val micGainDb: Float,
    @Json(name = "mic_source") val micSource: String
)

@JsonClass(generateAdapter = true)
data class ScheduleSyncDto(
    @Json(name = "schedule_id") val scheduleId: Long,
    @Json(name = "action_type") val actionType: String,
    @Json(name = "playlist_id") val playlistId: Long?,
    @Json(name = "start_epoch_ms") val startEpochMs: Long,
    @Json(name = "duration_minutes") val durationMinutes: Int,
    @Json(name = "recurrence") val recurrence: String,
    @Json(name = "enabled") val enabled: Boolean,
    @Json(name = "record_stream") val recordStream: Boolean
)

@JsonClass(generateAdapter = true)
data class ServerActionResponseDto(
    @Json(name = "ok") val ok: Boolean,
    @Json(name = "message") val message: String,
    @Json(name = "task_id") val taskId: String? = null
)

@JsonClass(generateAdapter = true)
data class UploadVerifyResponseDto(
    @Json(name = "ok") val ok: Boolean,
    @Json(name = "relative_path") val relativePath: String,
    @Json(name = "size_bytes") val sizeBytes: Long,
    @Json(name = "sha256") val sha256: String
)

@JsonClass(generateAdapter = true)
data class ServerLogLineDto(
    @Json(name = "timestamp") val timestamp: Long,
    @Json(name = "level") val level: String,
    @Json(name = "source") val source: String,
    @Json(name = "message") val message: String
)

@JsonClass(generateAdapter = true)
data class PcCameraChannelDto(
    @Json(name = "channel_id") val channelId: String,
    @Json(name = "label") val label: String,
    @Json(name = "source_type") val sourceType: String,
    @Json(name = "status") val status: String,
    @Json(name = "resolution") val resolution: String = "1280x720",
    @Json(name = "fps") val fps: Int = 30,
    @Json(name = "is_receiving_frames") val isReceivingFrames: Boolean = false,
    @Json(name = "error") val error: String? = null
)

@JsonClass(generateAdapter = true)
data class PcWirelessPendingDto(
    @Json(name = "request_id") val requestId: String,
    @Json(name = "device_name") val deviceName: String,
    @Json(name = "camera_facing") val cameraFacing: String = "environment",
    @Json(name = "resolution") val resolution: String = "1280x720",
    @Json(name = "mic_enabled") val micEnabled: Boolean = true,
    @Json(name = "remote_address") val remoteAddress: String = "",
    @Json(name = "state") val state: String = "PENDING_APPROVAL"
)

@JsonClass(generateAdapter = true)
data class PcBroadcastHubStateDto(
    @Json(name = "max_concurrent_cameras") val maxConcurrentCameras: Int = 4,
    @Json(name = "program_channel_id") val programChannelId: String? = null,
    @Json(name = "preview_channel_id") val previewChannelId: String? = null,
    @Json(name = "active_layout") val activeLayout: String = "SINGLE_FULL",
    @Json(name = "transition_mode") val transitionMode: String = "CUT",
    @Json(name = "wireless_pin") val wirelessPin: String = "",
    @Json(name = "wireless_join_url") val wirelessJoinUrl: String = "",
    @Json(name = "cameras") val cameras: List<PcCameraChannelDto> = emptyList(),
    @Json(name = "pending_wireless_requests") val pendingWirelessRequests: List<PcWirelessPendingDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class PcAudioChannelUpdateDto(
    @Json(name = "channel_id") val channelId: String,
    @Json(name = "enabled") val enabled: Boolean,
    @Json(name = "muted") val muted: Boolean,
    @Json(name = "volume") val volume: Float,
    @Json(name = "gain_db") val gainDb: Float,
    @Json(name = "route_to_broadcast") val routeToBroadcast: Boolean,
    @Json(name = "route_to_monitor") val routeToMonitor: Boolean,
    @Json(name = "route_to_recording") val routeToRecording: Boolean
)

@JsonClass(generateAdapter = true)
data class PcMicDspUpdateDto(
    @Json(name = "noise_suppression_enabled") val noiseSuppressionEnabled: Boolean,
    @Json(name = "level") val level: String,
    @Json(name = "noise_gate_threshold_db") val noiseGateThresholdDb: Float,
    @Json(name = "high_pass_cutoff_hz") val highPassCutoffHz: Float,
    @Json(name = "compressor_ratio") val compressorRatio: Float,
    @Json(name = "audio_ducking_enabled") val audioDuckingEnabled: Boolean
)

