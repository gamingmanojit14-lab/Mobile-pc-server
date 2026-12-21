package com.example.data.repository

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.local.ConversionPresetEntity
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.LogEntryEntity
import com.example.data.local.LoopCastDatabase
import com.example.data.local.MediaItemEntity
import com.example.data.local.PairedPcEntity
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistEntryEntity
import com.example.data.local.RecordingHistoryEntity
import com.example.data.local.ScheduleEntity
import com.example.data.local.StreamProfileEntity
import com.example.data.local.StudioTaskEntity
import com.example.data.prefs.StudioPreferences
import com.example.data.prefs.StudioSettings
import com.example.security.InputValidator
import com.example.security.SecureCredentialVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class StudioRepository(
    private val context: Context,
    private val database: LoopCastDatabase,
    private val preferences: StudioPreferences
) {
    val settings: Flow<StudioSettings> = preferences.settingsFlow
    val streamProfiles: Flow<List<StreamProfileEntity>> = database.streamProfileDao().observeAll()
    val mediaItems: Flow<List<MediaItemEntity>> = database.mediaLibraryDao().observeAll()
    val playlists: Flow<List<PlaylistEntity>> = database.playlistDao().observePlaylists()
    val playlistEntries: Flow<List<PlaylistEntryEntity>> = database.playlistDao().observeAllEntries()
    val allTasks: Flow<List<StudioTaskEntity>> = database.studioTaskDao().observeAllTasks()
    val activeTasks: Flow<List<StudioTaskEntity>> = database.studioTaskDao().observeActiveTasks()
    val pairedPcs: Flow<List<PairedPcEntity>> = database.pairedPcDao().observePairedPcs()
    val schedules: Flow<List<ScheduleEntity>> = database.scheduleDao().observeSchedules()
    val downloadHistory: Flow<List<DownloadHistoryEntity>> = database.historyDao().observeDownloads()
    val personalMediaLibrary: Flow<List<DownloadHistoryEntity>> = database.historyDao().observePersonalLibrary()
    val vaultItems: Flow<List<DownloadHistoryEntity>> = database.historyDao().observeVaultItems()
    val hiddenItems: Flow<List<DownloadHistoryEntity>> = database.historyDao().observeHiddenItems()
    val vaultCount: Flow<Int> = database.historyDao().observeVaultCount()
    val hiddenCount: Flow<Int> = database.historyDao().observeHiddenCount()
    val conversionPresets: Flow<List<ConversionPresetEntity>> = database.historyDao().observePresets()
    val recordingHistory: Flow<List<RecordingHistoryEntity>> = database.historyDao().observeRecordings()
    val recentLogs: Flow<List<LogEntryEntity>> = database.historyDao().observeRecentLogs()

    suspend fun ensureDefaultConversionPresets() {
        val existing = database.historyDao().observePresets().first()
        if (existing.isEmpty()) {
            database.historyDao().upsertPreset(
                ConversionPresetEntity(
                    name = "1080p Broadcast H.264",
                    outputFormat = "mp4",
                    resolution = "1920x1080",
                    bitrateKbps = 4500,
                    codec = "libx264"
                )
            )
            database.historyDao().upsertPreset(
                ConversionPresetEntity(
                    name = "720p Stream Ready",
                    outputFormat = "mp4",
                    resolution = "1280x720",
                    bitrateKbps = 2500,
                    codec = "libx264"
                )
            )
            database.historyDao().upsertPreset(
                ConversionPresetEntity(
                    name = "High-Quality MP3 Audio",
                    outputFormat = "mp3",
                    resolution = "source",
                    bitrateKbps = 192,
                    codec = "libmp3lame",
                    extractAudioOnly = true
                )
            )
        }
    }

    suspend fun updateSettings(transform: (StudioSettings) -> StudioSettings) {
        preferences.updateSettings(transform)
    }

    suspend fun saveStreamProfile(
        id: Long = 0,
        name: String,
        platform: String,
        serverUrl: String,
        rawStreamKey: String,
        resolution: String,
        fps: Int,
        videoBitrateKbps: Int,
        audioBitrateKbps: Int,
        encoderPreference: String
    ): Long {
        val existing = if (id > 0) database.streamProfileDao().getById(id) else null
        val encryptedKey = if (rawStreamKey.isNotBlank()) {
            SecureCredentialVault.encrypt(rawStreamKey.trim())
        } else {
            existing?.encryptedStreamKey ?: ""
        }
        return database.streamProfileDao().upsert(
            StreamProfileEntity(
                id = id,
                name = name.trim().ifEmpty { platform },
                platform = platform,
                serverUrl = serverUrl.trim(),
                encryptedStreamKey = encryptedKey,
                resolution = resolution,
                fps = fps,
                videoBitrateKbps = videoBitrateKbps,
                audioBitrateKbps = audioBitrateKbps,
                encoderPreference = encoderPreference
            )
        )
    }

    fun decryptStreamKey(profile: StreamProfileEntity): String =
        SecureCredentialVault.decrypt(profile.encryptedStreamKey)

    suspend fun deleteStreamProfile(id: Long) = database.streamProfileDao().deleteById(id)

    suspend fun importLocalMediaFromUri(uri: Uri): MediaItemEntity = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        var displayName = "video_${System.currentTimeMillis()}.mp4"
        var sizeBytes = 0L
        val mimeType = context.contentResolver.getType(uri) ?: "video/mp4"

        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) {
                    displayName = InputValidator.sanitizeFilename(cursor.getString(nameIndex) ?: displayName)
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    sizeBytes = cursor.getLong(sizeIndex)
                }
            }
        }

        var durationMs = 0L
        var resolution = "Unknown"
        var codec = mimeType.substringAfter("/", "mp4")

        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (width != null && height != null) {
                resolution = "${width}x${height}"
            }
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
            if (bitrate != null && bitrate > 0) {
                codec = "${codec.uppercase()} • ${bitrate / 1000} kbps"
            }
        }.also {
            runCatching { retriever.release() }
        }

        val item = MediaItemEntity(
            mediaUuid = UUID.randomUUID().toString(),
            displayName = displayName,
            localContentUri = uri.toString(),
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            resolution = resolution,
            codec = codec,
            mimeType = mimeType,
            sourceDevice = "MOBILE",
            isAvailableOnMobile = true,
            isAvailableOnPc = false
        )
        database.mediaLibraryDao().upsert(item)
        item
    }

    suspend fun registerDownloadedMediaItem(entry: DownloadHistoryEntity): MediaItemEntity? = withContext(Dispatchers.IO) {
        if (entry.audioOnly || entry.downloadMode == "AUDIO_ONLY" || entry.outputPath.isBlank()) {
            return@withContext null
        }
        val file = java.io.File(entry.outputPath)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return@withContext null

        val fileUri = Uri.fromFile(file).toString()
        val existing = database.mediaLibraryDao().observeAll().first().firstOrNull {
            it.localContentUri == fileUri ||
                it.localContentUri == file.absolutePath ||
                (entry.sha256Checksum != null && it.sha256Checksum == entry.sha256Checksum)
        }
        if (existing != null) {
            if (!existing.isAvailableOnMobile) {
                database.mediaLibraryDao().updateMobileAvailability(existing.mediaUuid, true)
            }
            return@withContext existing
        }

        var durationMs = entry.durationSeconds.coerceAtLeast(0L) * 1000L
        var resolution = entry.resolution.ifBlank { "Unknown" }
        val ext = entry.formatExt.lowercase().ifBlank { file.extension.lowercase().ifBlank { "mp4" } }
        val mimeType = when (ext) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "ts" -> "video/mp2t"
            "flv" -> "video/x-flv"
            else -> "video/mp4"
        }
        var codec = ext.uppercase()
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(file.absolutePath)
            val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (d != null && d > 0L) durationMs = d
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (w != null && h != null && w > 0 && h > 0) {
                resolution = "${w}x${h}"
            }
        }.also {
            runCatching { retriever.release() }
        }

        val item = MediaItemEntity(
            mediaUuid = "dl_${entry.downloadId}",
            displayName = InputValidator.sanitizeFilename(entry.title.ifBlank { file.nameWithoutExtension }) + ".$ext",
            localContentUri = fileUri,
            durationMs = durationMs,
            sizeBytes = file.length(),
            resolution = resolution,
            codec = codec,
            mimeType = mimeType,
            sourceDevice = "MOBILE_DOWNLOAD",
            sha256Checksum = entry.sha256Checksum,
            isAvailableOnMobile = true,
            isAvailableOnPc = false
        )
        database.mediaLibraryDao().upsert(item)
        item
    }

    suspend fun registerPcMediaFile(
        relativePath: String,
        name: String,
        sizeBytes: Long,
        sha256: String?
    ) {
        val currentItems = database.mediaLibraryDao().observeAll().first()
        val existing = currentItems.firstOrNull {
            it.pcRelativePath == relativePath || (sha256 != null && it.sha256Checksum == sha256)
        }
        if (existing != null) {
            database.mediaLibraryDao().updatePcAvailability(existing.mediaUuid, relativePath, true, sha256)
        } else {
            database.mediaLibraryDao().upsert(
                MediaItemEntity(
                    mediaUuid = UUID.randomUUID().toString(),
                    displayName = InputValidator.sanitizeFilename(name),
                    pcRelativePath = relativePath,
                    sizeBytes = sizeBytes,
                    sourceDevice = "PC",
                    sha256Checksum = sha256,
                    isAvailableOnMobile = false,
                    isAvailableOnPc = true
                )
            )
        }
    }

    suspend fun verifyLocalMediaFiles(): Int = withContext(Dispatchers.IO) {
        val items = database.mediaLibraryDao().observeAll().first()
        var missingCount = 0
        for (item in items) {
            val uriStr = item.localContentUri ?: continue
            val accessible = runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(uriStr), "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (!accessible) missingCount++
            if (accessible != item.isAvailableOnMobile) {
                database.mediaLibraryDao().updateMobileAvailability(item.mediaUuid, accessible)
            }
        }
        missingCount
    }

    suspend fun updateMediaPcPath(uuid: String, pcPath: String, sha256: String?) {
        database.mediaLibraryDao().updatePcAvailability(uuid, pcPath, true, sha256)
    }

    suspend fun deleteMediaItem(uuid: String) = database.mediaLibraryDao().deleteByUuid(uuid)

    suspend fun createPlaylist(name: String, loopMode: String = "PLAYLIST_LOOP"): Long =
        database.playlistDao().upsertPlaylist(PlaylistEntity(name = name.trim().ifEmpty { "Untitled Playlist" }, loopMode = loopMode))

    suspend fun updatePlaylist(playlist: PlaylistEntity) =
        database.playlistDao().updatePlaylist(playlist.copy(updatedAt = System.currentTimeMillis()))

    suspend fun duplicatePlaylist(sourceId: Long): Long? {
        val source = database.playlistDao().getPlaylistById(sourceId) ?: return null
        val entries = database.playlistDao().getEntriesForPlaylist(sourceId)
        val newId = database.playlistDao().upsertPlaylist(
            source.copy(id = 0, name = "${source.name} (Copy)", syncedWithPc = false, updatedAt = System.currentTimeMillis())
        )
        entries.forEach { entry ->
            database.playlistDao().insertEntry(entry.copy(id = 0, playlistId = newId))
        }
        return newId
    }

    suspend fun deletePlaylist(playlistId: Long) = database.playlistDao().deletePlaylist(playlistId)

    suspend fun addMediaToPlaylist(playlistId: Long, mediaUuid: String) {
        val existing = database.playlistDao().getEntriesForPlaylist(playlistId)
        database.playlistDao().insertEntry(
            PlaylistEntryEntity(
                playlistId = playlistId,
                mediaUuid = mediaUuid,
                orderIndex = existing.size,
                enabled = true
            )
        )
    }

    suspend fun togglePlaylistEntry(entry: PlaylistEntryEntity) =
        database.playlistDao().updateEntry(entry.copy(enabled = !entry.enabled))

    suspend fun removePlaylistEntry(entryId: Long) = database.playlistDao().deleteEntry(entryId)

    suspend fun movePlaylistEntry(playlistId: Long, entryId: Long, moveUp: Boolean) {
        val entries = database.playlistDao().getEntriesForPlaylist(playlistId).toMutableList()
        val idx = entries.indexOfFirst { it.id == entryId }
        if (idx < 0) return
        val targetIdx = if (moveUp) idx - 1 else idx + 1
        if (targetIdx !in entries.indices) return
        val item = entries.removeAt(idx)
        entries.add(targetIdx, item)
        entries.forEachIndexed { index, entry ->
            database.playlistDao().updateEntry(entry.copy(orderIndex = index))
        }
    }

    suspend fun upsertTask(task: StudioTaskEntity) = database.studioTaskDao().upsertTask(task)

    suspend fun updateTaskState(taskId: String, status: String, progress: Float, error: String? = null) =
        database.studioTaskDao().updateTaskState(taskId, status, progress, System.currentTimeMillis(), error)

    suspend fun clearFinishedTasks() = database.studioTaskDao().clearFinishedTasks()

    suspend fun savePairedPc(
        pcId: String,
        hostname: String,
        ipAddress: String,
        port: Int,
        useTls: Boolean,
        rawToken: String,
        cpuInfo: String = "Unknown",
        gpuInfo: String = "Unknown",
        ffmpegVersion: String = "Unknown",
        ytdlpVersion: String = "Unknown"
    ) {
        val encrypted = SecureCredentialVault.encrypt(rawToken)
        database.pairedPcDao().upsert(
            PairedPcEntity(
                pcId = pcId,
                hostname = hostname,
                ipAddress = ipAddress,
                port = port,
                useTls = useTls,
                encryptedAuthToken = encrypted,
                lastConnectedAt = System.currentTimeMillis(),
                cpuInfo = cpuInfo,
                gpuInfo = gpuInfo,
                ffmpegVersion = ffmpegVersion,
                ytdlpVersion = ytdlpVersion
            )
        )
        preferences.updateSettings { it.copy(activePcId = pcId) }
    }

    fun decryptPcToken(pc: PairedPcEntity): String = SecureCredentialVault.decrypt(pc.encryptedAuthToken)

    suspend fun getPairedPc(pcId: String): PairedPcEntity? = database.pairedPcDao().getById(pcId)

    suspend fun deletePairedPc(pcId: String) = database.pairedPcDao().deleteById(pcId)

    suspend fun saveSchedule(schedule: ScheduleEntity): Long = database.scheduleDao().upsert(schedule)

    suspend fun setScheduleEnabled(id: Long, enabled: Boolean) = database.scheduleDao().setEnabled(id, enabled)

    suspend fun deleteSchedule(id: Long) = database.scheduleDao().deleteById(id)

    suspend fun saveDownloadHistory(entry: DownloadHistoryEntity) = database.historyDao().upsertDownload(entry)

    suspend fun getAllDownloadsSnapshot(): List<DownloadHistoryEntity> = database.historyDao().getAllDownloadsSnapshot()

    suspend fun getDownloadById(downloadId: String): DownloadHistoryEntity? = database.historyDao().getDownloadById(downloadId)

    suspend fun findCompletedDuplicate(
        videoId: String,
        url: String,
        downloadMode: String,
        resolution: String,
        formatExt: String
    ): DownloadHistoryEntity? = database.historyDao().findCompletedDuplicate(
        videoId = videoId,
        url = url,
        downloadMode = downloadMode,
        resolution = resolution,
        formatExt = formatExt
    )

    suspend fun updateDownloadPlaybackPosition(downloadId: String, positionMs: Long) =
        database.historyDao().updatePlaybackPosition(downloadId, positionMs.coerceAtLeast(0L))

    suspend fun renameDownloadEntry(downloadId: String, newTitle: String, newOutputPath: String) =
        database.historyDao().renameDownload(downloadId, newTitle, newOutputPath)

    suspend fun updateDownloadVaultLocation(downloadId: String, vaultState: String, newOutputPath: String) =
        database.historyDao().updateVaultLocation(downloadId, vaultState, newOutputPath)

    suspend fun updateDownloadVerification(
        downloadId: String,
        status: String,
        errorMessage: String?,
        verified: Boolean
    ) = database.historyDao().updateDownloadVerification(downloadId, status, errorMessage, verified)

    suspend fun deleteDownloadHistory(downloadId: String) = database.historyDao().deleteDownloadById(downloadId)

    suspend fun saveConversionPreset(preset: ConversionPresetEntity) = database.historyDao().upsertPreset(preset)

    suspend fun deleteConversionPreset(id: Long) = database.historyDao().deletePreset(id)

    suspend fun saveRecordingHistory(entry: RecordingHistoryEntity) = database.historyDao().upsertRecording(entry)

    suspend fun log(source: String, level: String, message: String) {
        database.historyDao().insertLog(
            LogEntryEntity(
                timestampMs = System.currentTimeMillis(),
                source = source,
                level = level,
                message = message.take(8192)
            )
        )
    }

    suspend fun clearLogs() = database.historyDao().clearLogs()

    /**
     * Exports portable studio configuration (profiles without plaintext secrets, playlists,
     * conversion presets, schedules, and non-sensitive settings) to JSON.
     */
    suspend fun exportPortableConfigJson(): String = withContext(Dispatchers.IO) {
        val root = JSONObject()
        root.put("schema", "loopcast-studio-config-v1")
        root.put("exportedAt", System.currentTimeMillis())

        val currentSettings = settings.first()
        root.put("settings", JSONObject().apply {
            put("operatingMode", currentSettings.operatingMode.name)
            put("defaultResolution", currentSettings.defaultResolution)
            put("defaultFps", currentSettings.defaultFps)
            put("defaultVideoBitrateKbps", currentSettings.defaultVideoBitrateKbps)
            put("defaultAudioBitrateKbps", currentSettings.defaultAudioBitrateKbps)
            put("defaultEncoder", currentSettings.defaultEncoder.name)
            put("defaultTransferMethod", currentSettings.defaultTransferMethod.name)
            put("concurrentDownloads", currentSettings.concurrentDownloads)
        })

        val profilesArray = JSONArray()
        streamProfiles.first().forEach { p ->
            profilesArray.put(JSONObject().apply {
                put("name", p.name)
                put("platform", p.platform)
                put("serverUrl", p.serverUrl)
                // Stream keys are intentionally omitted from portable plain exports for security
                put("resolution", p.resolution)
                put("fps", p.fps)
                put("videoBitrateKbps", p.videoBitrateKbps)
                put("audioBitrateKbps", p.audioBitrateKbps)
                put("encoderPreference", p.encoderPreference)
            })
        }
        root.put("streamProfiles", profilesArray)

        val playlistsArray = JSONArray()
        playlists.first().forEach { pl ->
            playlistsArray.put(JSONObject().apply {
                put("name", pl.name)
                put("loopMode", pl.loopMode)
                put("loopCount", pl.loopCount)
                put("transitionType", pl.transitionType)
                put("transitionDurationSec", pl.transitionDurationSec.toDouble())
            })
        }
        root.put("playlists", playlistsArray)

        val presetsArray = JSONArray()
        conversionPresets.first().forEach { pr ->
            presetsArray.put(JSONObject().apply {
                put("name", pr.name)
                put("outputFormat", pr.outputFormat)
                put("resolution", pr.resolution)
                put("bitrateKbps", pr.bitrateKbps)
                put("codec", pr.codec)
                put("extractAudioOnly", pr.extractAudioOnly)
            })
        }
        root.put("conversionPresets", presetsArray)

        root.toString(2)
    }

    suspend fun importPortableConfigJson(jsonText: String): Int = withContext(Dispatchers.IO) {
        val root = JSONObject(jsonText)
        require(root.optString("schema") == "loopcast-studio-config-v1") {
            "Unsupported LoopCast configuration schema."
        }
        var importedCount = 0
        val profiles = root.optJSONArray("streamProfiles") ?: JSONArray()
        for (i in 0 until profiles.length()) {
            val obj = profiles.getJSONObject(i)
            val url = obj.optString("serverUrl")
            if (InputValidator.isValidRtmpUrl(url)) {
                saveStreamProfile(
                    name = obj.optString("name", "Imported Profile"),
                    platform = obj.optString("platform", "CUSTOM_RTMP"),
                    serverUrl = url,
                    rawStreamKey = "",
                    resolution = obj.optString("resolution", "1280x720"),
                    fps = obj.optInt("fps", 30),
                    videoBitrateKbps = obj.optInt("videoBitrateKbps", 3500),
                    audioBitrateKbps = obj.optInt("audioBitrateKbps", 128),
                    encoderPreference = obj.optString("encoderPreference", "AUTOMATIC")
                )
                importedCount++
            }
        }
        val playlistsArr = root.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until playlistsArr.length()) {
            val obj = playlistsArr.getJSONObject(i)
            createPlaylist(
                name = obj.optString("name", "Imported Playlist"),
                loopMode = obj.optString("loopMode", "PLAYLIST_LOOP")
            )
            importedCount++
        }
        val presetsArr = root.optJSONArray("conversionPresets") ?: JSONArray()
        for (i in 0 until presetsArr.length()) {
            val obj = presetsArr.getJSONObject(i)
            val codec = obj.optString("codec", "libx264")
            val format = obj.optString("outputFormat", "mp4")
            if (InputValidator.isAllowedCodec(codec) && InputValidator.isAllowedFormat(format)) {
                saveConversionPreset(
                    ConversionPresetEntity(
                        name = obj.optString("name", "Imported Preset"),
                        outputFormat = format,
                        resolution = obj.optString("resolution", "1280x720"),
                        bitrateKbps = obj.optInt("bitrateKbps", 2500),
                        codec = codec,
                        extractAudioOnly = obj.optBoolean("extractAudioOnly", false)
                    )
                )
                importedCount++
            }
        }
        importedCount
    }
}
