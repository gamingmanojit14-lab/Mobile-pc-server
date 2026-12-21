package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "stream_profiles")
data class StreamProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val platform: String, // StreamPlatform.name
    val serverUrl: String,
    val encryptedStreamKey: String,
    val resolution: String = "1280x720",
    val fps: Int = 30,
    val videoBitrateKbps: Int = 3500,
    val audioBitrateKbps: Int = 128,
    val encoderPreference: String = "AUTOMATIC",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "media_items",
    indices = [Index(value = ["mediaUuid"], unique = true)]
)
data class MediaItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaUuid: String,
    val displayName: String,
    val localContentUri: String? = null,
    val localStagePath: String? = null,
    val pcRelativePath: String? = null,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val resolution: String = "Unknown",
    val codec: String = "Unknown",
    val mimeType: String = "video/mp4",
    val sourceDevice: String = "MOBILE", // MOBILE, PC, BOTH
    val sha256Checksum: String? = null,
    val isAvailableOnMobile: Boolean = false,
    val isAvailableOnPc: Boolean = false,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val loopMode: String = "PLAYLIST_LOOP",
    val loopCount: Int = 0,
    val transitionType: String = "DIRECT_CUT",
    val transitionDurationSec: Float = 1.0f,
    val videoVolume: Float = 1.0f,
    val micVolume: Float = 0.85f,
    val audioRoutingMode: String = "VIDEO_ONLY",
    val syncedWithPc: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_entries",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("playlistId"), Index("mediaUuid")]
)
data class PlaylistEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val mediaUuid: String,
    val orderIndex: Int,
    val enabled: Boolean = true
)

@Entity(tableName = "studio_tasks")
data class StudioTaskEntity(
    @PrimaryKey val taskId: String,
    val engineDevice: String, // MOBILE_ONLY or MOBILE_PLUS_PC
    val taskType: String, // TaskType.name
    val status: String, // TaskStatus.name
    val title: String,
    val progress: Float = 0f,
    val startTimeMs: Long = System.currentTimeMillis(),
    val lastUpdateMs: Long = System.currentTimeMillis(),
    val errorDetails: String? = null,
    val retryCount: Int = 0,
    val outputPath: String? = null
)

@Entity(tableName = "paired_pcs")
data class PairedPcEntity(
    @PrimaryKey val pcId: String,
    val hostname: String,
    val ipAddress: String,
    val port: Int = 8765,
    val useTls: Boolean = false,
    val encryptedAuthToken: String,
    val lastConnectedAt: Long = System.currentTimeMillis(),
    val cpuInfo: String = "Unknown",
    val gpuInfo: String = "Unknown",
    val ffmpegVersion: String = "Unknown",
    val ytdlpVersion: String = "Unknown"
)

@Entity(tableName = "schedules")
data class ScheduleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val targetEngine: String, // MOBILE_ONLY or MOBILE_PLUS_PC
    val actionType: String, // STREAM_START, STREAM_STOP, PLAYLIST_START, RECORDING_START
    val playlistId: Long? = null,
    val profileId: Long? = null,
    val startTimeEpochMs: Long,
    val durationMinutes: Int = 60,
    val recurrence: String = "ONCE", // ONCE, DAILY, WEEKLY
    val recordStream: Boolean = false,
    val enabled: Boolean = true
)

@Entity(tableName = "download_history")
data class DownloadHistoryEntity(
    @PrimaryKey val downloadId: String,
    val url: String,
    val title: String,
    val formatId: String,
    val audioOnly: Boolean,
    val outputPath: String,
    val engineDevice: String,
    val status: String,
    val fileSizeBytes: Long = 0L,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val videoId: String = "",
    val channelName: String = "",
    val thumbnailUrl: String? = null,
    val downloadMode: String = if (audioOnly) "AUDIO_ONLY" else "VIDEO_AUDIO",
    val resolution: String = "",
    val formatExt: String = if (audioOnly) "m4a" else "mp4",
    val durationSeconds: Long = 0L,
    val lastPlaybackPositionMs: Long = 0L,
    val sha256Checksum: String? = null,
    val isVerifiedPlayable: Boolean = false,
    val vaultState: String = "NONE" // NONE, VAULT, HIDDEN
)

@Entity(tableName = "conversion_presets")
data class ConversionPresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val outputFormat: String,
    val resolution: String,
    val bitrateKbps: Int,
    val codec: String,
    val extractAudioOnly: Boolean = false
)

@Entity(tableName = "recording_history")
data class RecordingHistoryEntity(
    @PrimaryKey val recordingId: String,
    val fileName: String,
    val outputPath: String,
    val format: String,
    val engineDevice: String,
    val durationSeconds: Long,
    val fileSizeBytes: Long,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "studio_logs")
data class LogEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val source: String,
    val level: String,
    val message: String
)
