package com.example.storage

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.StatFs
import com.example.data.local.DownloadHistoryEntity
import com.example.model.LibraryStorageStats
import com.example.security.InputValidator
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

data class VerifiedMediaInfo(
    val isValid: Boolean,
    val fileSizeBytes: Long = 0L,
    val sha256Hex: String? = null,
    val detectedDurationSeconds: Long? = null,
    val detectedResolution: String? = null,
    val failureReason: String? = null
)

data class LibraryAuditAction(
    val downloadId: String,
    val newStatus: String,
    val errorMessage: String?,
    val verifiedPlayable: Boolean
)

/**
 * Manages LoopCast's dedicated private Personal Media Library directory (`filesDir/loopcast_personal_library`)
 * and separate temporary staging directory (`filesDir/loopcast_temp_staging`).
 *
 * Guarantees:
 * - Completed downloads NEVER reside in public Movies/DCIM/Gallery or in `cacheDir`.
 * - Clearing cache or temporary staging NEVER deletes completed downloads.
 * - Strict canonical path confinement prevents path traversal outside LoopCast's library.
 * - Verifies disk space before download/transfer and validates file integrity & container headers
 *   before promoting any file to COMPLETED.
 */
class PersonalMediaStorageManager(
    val libraryDir: File,
    val tempStagingDir: File,
    private val availableBytesProvider: () -> Long,
    private val totalBytesProvider: () -> Long,
    private val androidMediaProbe: ((File) -> Pair<Long?, String?>?)? = null,
    val vaultDir: File = File(libraryDir.parentFile ?: libraryDir, VAULT_DIR_NAME),
    val hiddenDir: File = File(vaultDir, HIDDEN_DIR_NAME)
) {

    constructor(context: Context) : this(
        libraryDir = File(context.filesDir, LIBRARY_DIR_NAME),
        tempStagingDir = File(context.filesDir, TEMP_STAGING_DIR_NAME),
        availableBytesProvider = {
            runCatching {
                val stat = StatFs(context.filesDir.absolutePath)
                stat.availableBlocksLong * stat.blockSizeLong
            }.getOrDefault(0L)
        },
        totalBytesProvider = {
            runCatching {
                val stat = StatFs(context.filesDir.absolutePath)
                stat.blockCountLong * stat.blockSizeLong
            }.getOrDefault(0L)
        },
        androidMediaProbe = { file -> probeWithAndroidRetriever(file) },
        vaultDir = File(context.filesDir, VAULT_DIR_NAME),
        hiddenDir = File(File(context.filesDir, VAULT_DIR_NAME), HIDDEN_DIR_NAME)
    )

    init {
        libraryDir.mkdirs()
        tempStagingDir.mkdirs()
        ensurePrivateDirectory(vaultDir)
        ensurePrivateDirectory(hiddenDir)
    }

    private fun ensurePrivateDirectory(dir: File) {
        dir.mkdirs()
        val noMedia = File(dir, ".nomedia")
        if (!noMedia.exists()) {
            runCatching { noMedia.createNewFile() }
        }
    }

    fun getStorageStats(): LibraryStorageStats {
        libraryDir.mkdirs()
        tempStagingDir.mkdirs()
        val libraryFiles = libraryDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }.orEmpty()
        val tempFiles = tempStagingDir.listFiles()?.filter { it.isFile }.orEmpty()
        return LibraryStorageStats(
            libraryDirectoryPath = libraryDir.absolutePath,
            completedFileCount = libraryFiles.size,
            libraryUsedBytes = libraryFiles.sumOf { it.length() },
            tempStagingBytes = tempFiles.sumOf { it.length() },
            deviceAvailableBytes = availableBytesProvider(),
            deviceTotalBytes = totalBytesProvider()
        )
    }

    fun hasSufficientSpace(
        requiredBytes: Long,
        safetyHeadroomBytes: Long = DEFAULT_SAFETY_HEADROOM_BYTES
    ): Boolean {
        val needed = requiredBytes.coerceAtLeast(0L) + safetyHeadroomBytes.coerceAtLeast(0L)
        val avail = availableBytesProvider()
        return avail >= needed
    }

    fun createStagingPartFile(taskId: String): File {
        tempStagingDir.mkdirs()
        val safeTaskId = taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48).ifBlank { "job" }
        return File(tempStagingDir, "$safeTaskId.part")
    }

    /**
     * Allocates a unique, safe destination file inside `loopcast_personal_library` preserving extension.
     */
    fun allocateUniqueLibraryFile(desiredBaseTitle: String, extension: String): File {
        return allocateUniqueFileIn(libraryDir, desiredBaseTitle, extension)
    }

    fun allocateUniqueVaultFile(desiredBaseTitle: String, extension: String): File {
        ensurePrivateDirectory(vaultDir)
        return allocateUniqueFileIn(vaultDir, desiredBaseTitle, extension)
    }

    fun allocateUniqueHiddenFile(desiredBaseTitle: String, extension: String): File {
        ensurePrivateDirectory(hiddenDir)
        return allocateUniqueFileIn(hiddenDir, desiredBaseTitle, extension)
    }

    private fun allocateUniqueFileIn(targetDir: File, desiredBaseTitle: String, extension: String): File {
        targetDir.mkdirs()
        val cleanExt = extension.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").ifBlank { "mp4" }
        val sanitizedBase = InputValidator.sanitizeFilename(desiredBaseTitle)
            .substringBeforeLast('.', desiredBaseTitle)
            .let { InputValidator.sanitizeFilename(it) }
            .trim('.', ' ', '_')
            .take(88)
            .ifBlank { "loopcast_media" }

        var candidate = File(targetDir, "$sanitizedBase.$cleanExt")
        var counter = 1
        while (candidate.exists()) {
            candidate = File(targetDir, "${sanitizedBase}_($counter).$cleanExt")
            counter++
        }
        require(isInsideDirectory(candidate, targetDir)) { "Allocated file escaped target storage directory" }
        return candidate
    }

    fun moveToVaultDirectory(currentPath: String, titleHint: String): Result<File> {
        ensurePrivateDirectory(vaultDir)
        return moveManagedFile(currentPath, vaultDir, titleHint)
    }

    fun moveToHiddenDirectory(currentPath: String, titleHint: String): Result<File> {
        ensurePrivateDirectory(hiddenDir)
        return moveManagedFile(currentPath, hiddenDir, titleHint)
    }

    fun restoreToLibraryDirectory(currentPath: String, titleHint: String): Result<File> {
        libraryDir.mkdirs()
        return moveManagedFile(currentPath, libraryDir, titleHint)
    }

    private fun moveManagedFile(currentPath: String, targetDir: File, titleHint: String): Result<File> {
        if (currentPath.isBlank()) {
            return Result.failure(IllegalArgumentException("Source media path is empty."))
        }
        val sourceFile = File(currentPath)
        if (!isManagedLibraryFile(currentPath)) {
            return Result.failure(SecurityException("Refused to move file outside LoopCast managed storage."))
        }
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return Result.failure(IllegalStateException("Original media file is missing."))
        }
        // Already directly in the target directory
        val alreadyHere = runCatching {
            sourceFile.parentFile?.canonicalPath == targetDir.canonicalPath
        }.getOrDefault(false)
        if (alreadyHere) return Result.success(sourceFile)

        val ext = sourceFile.extension.ifBlank { "mp4" }
        val baseTitle = titleHint.ifBlank { sourceFile.nameWithoutExtension }
        val destFile = allocateUniqueFileIn(targetDir, baseTitle, ext)
        return if (sourceFile.renameTo(destFile)) {
            Result.success(destFile)
        } else {
            runCatching {
                sourceFile.copyTo(destFile, overwrite = false)
                if (!sourceFile.delete()) {
                    // Best-effort cleanup of duplicate if copy succeeded
                    runCatching { sourceFile.deleteOnExit() }
                }
                destFile
            }.onFailure {
                runCatching { destFile.delete() }
            }
        }
    }

    /**
     * Atomically promotes a verified staging `.part` file into the private Personal Media Library.
     */
    fun promoteStagingFileToLibrary(
        stagingPartFile: File,
        desiredTitle: String,
        extension: String,
        expectedSha256: String? = null
    ): Pair<File?, VerifiedMediaInfo> {
        val verification = verifyMediaFile(stagingPartFile, expectedSha256 = expectedSha256, extensionHint = extension)
        if (!verification.isValid) {
            runCatching { stagingPartFile.delete() }
            return null to verification
        }

        val targetFile = allocateUniqueLibraryFile(desiredTitle, extension)
        val moved = stagingPartFile.renameTo(targetFile)
        if (!moved) {
            runCatching {
                stagingPartFile.copyTo(targetFile, overwrite = false)
                stagingPartFile.delete()
            }.onFailure { ex ->
                runCatching { targetFile.delete() }
                return null to VerifiedMediaInfo(
                    isValid = false,
                    failureReason = "Failed to save downloaded media into LoopCast library: ${ex.message}"
                )
            }
        }
        return targetFile to verification
    }

    /**
     * Verifies a downloaded file is non-empty, passes SHA-256 integrity check (if provided),
     * contains valid media container magic headers, and (on Android) opens cleanly in MediaMetadataRetriever.
     */
    fun verifyMediaFile(
        file: File,
        expectedSha256: String? = null,
        extensionHint: String? = null
    ): VerifiedMediaInfo {
        if (!file.exists() || !file.isFile) {
            return VerifiedMediaInfo(isValid = false, failureReason = "Media file does not exist on device.")
        }
        val size = file.length()
        if (size < MIN_VALID_MEDIA_BYTES) {
            return VerifiedMediaInfo(
                isValid = false,
                fileSizeBytes = size,
                failureReason = "Downloaded file is empty or truncated ($size bytes)."
            )
        }

        val computedSha = runCatching { computeSha256(file) }.getOrNull()
        if (!expectedSha256.isNullOrBlank()) {
            if (computedSha == null || !computedSha.equals(expectedSha256.trim(), ignoreCase = true)) {
                return VerifiedMediaInfo(
                    isValid = false,
                    fileSizeBytes = size,
                    sha256Hex = computedSha,
                    failureReason = "Integrity verification failed (SHA-256 mismatch)."
                )
            }
        }

        val headerBytes = ByteArray(16)
        val headerRead = runCatching {
            FileInputStream(file).use { it.read(headerBytes) }
        }.getOrDefault(-1)
        if (headerRead < 4) {
            return VerifiedMediaInfo(
                isValid = false,
                fileSizeBytes = size,
                sha256Hex = computedSha,
                failureReason = "Unable to read media container header."
            )
        }

        val ext = (extensionHint ?: file.extension).lowercase(Locale.US)
        if (!hasRecognizedMediaSignature(headerBytes, headerRead, ext)) {
            return VerifiedMediaInfo(
                isValid = false,
                fileSizeBytes = size,
                sha256Hex = computedSha,
                failureReason = "File header does not match a valid playable media container (.$ext)."
            )
        }

        // Run Android MediaMetadataRetriever check when running on Android runtime
        var detectedDuration: Long? = null
        var detectedResolution: String? = null
        val probe = androidMediaProbe
        if (probe != null) {
            val probeResult = probe(file)
            if (probeResult == null) {
                return VerifiedMediaInfo(
                    isValid = false,
                    fileSizeBytes = size,
                    sha256Hex = computedSha,
                    failureReason = "Android media decoder could not open the downloaded file."
                )
            }
            detectedDuration = probeResult.first
            detectedResolution = probeResult.second
        }

        return VerifiedMediaInfo(
            isValid = true,
            fileSizeBytes = size,
            sha256Hex = computedSha,
            detectedDurationSeconds = detectedDuration,
            detectedResolution = detectedResolution
        )
    }

    /**
     * Renames a file inside LoopCast's Personal Media Library, Secret Vault, or Hidden Section
     * while keeping it inside the same directory and preserving its file extension.
     */
    fun renameLibraryFile(currentPath: String, newTitle: String): Result<File> {
        val currentFile = File(currentPath)
        val containingDir = resolveManagedDirectory(currentFile)
            ?: return Result.failure(SecurityException("Refused to rename file outside LoopCast Personal Media Library."))
        if (!currentFile.exists()) {
            return Result.failure(IllegalStateException("Original media file is missing."))
        }
        val ext = currentFile.extension.ifBlank { "mp4" }
        val target = allocateUniqueFileIn(containingDir, newTitle, ext)
        return if (currentFile.renameTo(target)) {
            Result.success(target)
        } else {
            Result.failure(IllegalStateException("Could not rename media file on disk."))
        }
    }

    /**
     * Permanently deletes a single media file strictly inside LoopCast's managed directories.
     */
    fun deleteLibraryFile(path: String): Boolean {
        if (path.isBlank()) return true
        val file = File(path)
        if (resolveManagedDirectory(file) == null) return false
        return !file.exists() || file.delete()
    }

    /**
     * Deletes ONLY incomplete `.part` / temporary staging files.
     * NEVER deletes completed downloads in `loopcast_personal_library`.
     */
    fun cleanTemporaryStaging(): Long {
        tempStagingDir.mkdirs()
        var reclaimed = 0L
        tempStagingDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                val len = file.length()
                if (file.delete()) reclaimed += len
            }
        }
        return reclaimed
    }

    /**
     * Audits persisted download entries against actual files on disk (typically on app startup or manual Verify):
     * - Active/in-progress records left behind after an app crash/restart become INTERRUPTED.
     * - Completed local files that are missing on disk become MISSING_FILE.
     * - Completed local files that fail size/header/SHA-256 verification become CORRUPTED.
     */
    fun auditEntries(entries: List<DownloadHistoryEntity>): List<LibraryAuditAction> {
        val actions = mutableListOf<LibraryAuditAction>()
        for (entry in entries) {
            when (entry.status) {
                "RUNNING", "STARTING", "QUEUED" -> {
                    // Clean any leftover staging part file for this download
                    val part = createStagingPartFile(entry.downloadId)
                    if (part.exists()) runCatching { part.delete() }
                    actions += LibraryAuditAction(
                        downloadId = entry.downloadId,
                        newStatus = "INTERRUPTED",
                        errorMessage = "Download was interrupted before completing.",
                        verifiedPlayable = false
                    )
                }
                "COMPLETED" -> {
                    if (entry.engineDevice == "MOBILE_PLUS_PC" && !isManagedLibraryFile(entry.outputPath)) {
                        // Remote PC download residing on PC server — do not mark missing locally
                        continue
                    }
                    val file = File(entry.outputPath)
                    if (entry.outputPath.isBlank() || !file.exists() || !file.isFile) {
                        actions += LibraryAuditAction(
                            downloadId = entry.downloadId,
                            newStatus = "MISSING_FILE",
                            errorMessage = "Media file is no longer present in LoopCast storage.",
                            verifiedPlayable = false
                        )
                    } else {
                        val check = verifyMediaFile(
                            file = file,
                            expectedSha256 = entry.sha256Checksum,
                            extensionHint = entry.formatExt
                        )
                        if (!check.isValid) {
                            actions += LibraryAuditAction(
                                downloadId = entry.downloadId,
                                newStatus = "CORRUPTED",
                                errorMessage = check.failureReason ?: "Media file failed integrity check.",
                                verifiedPlayable = false
                            )
                        } else if (!entry.isVerifiedPlayable) {
                            actions += LibraryAuditAction(
                                downloadId = entry.downloadId,
                                newStatus = "COMPLETED",
                                errorMessage = null,
                                verifiedPlayable = true
                            )
                        }
                    }
                }
            }
        }
        return actions
    }

    fun isManagedLibraryFile(path: String): Boolean {
        if (path.isBlank()) return false
        return resolveManagedDirectory(File(path)) != null
    }

    fun isVaultFile(path: String): Boolean {
        if (path.isBlank()) return false
        return isInsideDirectory(File(path), vaultDir)
    }

    fun isHiddenFile(path: String): Boolean {
        if (path.isBlank()) return false
        return isInsideDirectory(File(path), hiddenDir)
    }

    private fun resolveManagedDirectory(file: File): File? {
        return when {
            isInsideDirectory(file, hiddenDir) -> hiddenDir
            isInsideDirectory(file, vaultDir) -> vaultDir
            isInsideDirectory(file, libraryDir) -> libraryDir
            else -> null
        }
    }

    private fun isInsideDirectory(file: File, baseDir: File): Boolean {
        return runCatching {
            val baseCanonical = baseDir.canonicalPath
            val fileCanonical = file.canonicalPath
            fileCanonical == baseCanonical || fileCanonical.startsWith("$baseCanonical${File.separator}")
        }.getOrDefault(false)
    }

    companion object {
        const val LIBRARY_DIR_NAME = "loopcast_personal_library"
        const val TEMP_STAGING_DIR_NAME = "loopcast_temp_staging"
        const val VAULT_DIR_NAME = "loopcast_secret_vault"
        const val HIDDEN_DIR_NAME = ".hidden"
        const val DEFAULT_SAFETY_HEADROOM_BYTES = 50L * 1024L * 1024L // 50 MB
        const val MIN_VALID_MEDIA_BYTES = 16L

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Validates real container magic bytes to reject HTML error pages, empty stubs, or corrupted dumps.
         */
        fun hasRecognizedMediaSignature(header: ByteArray, length: Int, extension: String): Boolean {
            if (length < 4) return false
            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            val b2 = header[2].toInt() and 0xFF
            val b3 = header[3].toInt() and 0xFF

            // ISO Base Media File Format (MP4, M4A, M4V, MOV, 3GP): "ftyp", "styp", "sidx", "moov", "mdat", "free", "wide", "skip" at offset 4..7
            val boxType = if (length >= 8) {
                String(byteArrayOf(header[4], header[5], header[6], header[7]), Charsets.US_ASCII)
            } else ""
            val isIsoBmff = boxType in setOf("ftyp", "styp", "sidx", "moov", "mdat", "free", "wide", "skip")

            // EBML header (WebM, MKV): 0x1A 0x45 0xDF 0xA3
            val isEbml = b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3

            // Ogg container (OGG, OPUS, OGA): "OggS"
            val isOgg = b0 == 'O'.code && b1 == 'g'.code && b2 == 'g'.code && b3 == 'S'.code

            // MP3: "ID3" tag OR MPEG frame sync (0xFF followed by 0xE0 mask)
            val isMp3 = (b0 == 'I'.code && b1 == 'D'.code && b2 == '3'.code) ||
                (b0 == 0xFF && (b1 and 0xE0) == 0xE0)

            // FLAC: "fLaC"
            val isFlac = b0 == 'f'.code && b1 == 'L'.code && b2 == 'a'.code && b3 == 'C'.code

            // RIFF (WAV, AVI)
            val isRiff = b0 == 'R'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == 'F'.code

            // FLV: "FLV"
            val isFlv = b0 == 'F'.code && b1 == 'L'.code && b2 == 'V'.code

            // MPEG-TS sync byte 0x47
            val isTs = b0 == 0x47

            return when (extension.lowercase(Locale.US)) {
                "mp4", "m4a", "m4v", "mov", "3gp" -> isIsoBmff
                "webm", "mkv" -> isEbml
                "opus", "ogg", "oga" -> isOgg || isEbml
                "mp3" -> isMp3
                "flac" -> isFlac
                "wav", "avi" -> isRiff
                "flv" -> isFlv
                "ts" -> isTs
                else -> isIsoBmff || isEbml || isOgg || isMp3 || isFlac || isRiff || isFlv || isTs
            }
        }

        private fun probeWithAndroidRetriever(file: File): Pair<Long?, String?>? {
            val retriever = MediaMetadataRetriever()
            return try {
                FileInputStream(file).use { fis ->
                    retriever.setDataSource(fis.fd)
                }
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                if (durationMs == null && hasAudio == null && hasVideo == null) {
                    null
                } else {
                    val durSec = durationMs?.let { (it / 1000L).coerceAtLeast(0L) }
                    val res = if (height != null && height > 0) "${height}p" else if (width != null && width > 0) "${width}w" else null
                    durSec to res
                }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }
}
