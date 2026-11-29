package com.example.storage

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.example.model.MediaExportResult
import com.example.security.InputValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale

/**
 * Handles explicit user-triggered exports from LoopCast's Personal Media Library:
 * 1. Save to Google Files -> Android Storage Access Framework (SAF CreateDocument URI).
 * 2. Save to Gallery -> Android MediaStore (zero-permission Scoped Storage on API 29+,
 *    legacy Movies/LoopCast + MediaScanner on API 24-28).
 *
 * Guarantees:
 * - Exports ONLY happen on explicit user action.
 * - Copies exact bytes without re-encoding.
 * - Preserves original filename & extension.
 * - Original file in LoopCast's Personal Media Library is ALWAYS kept intact.
 */
object MediaExportManager {

    const val GALLERY_SUBFOLDER = "LoopCast"

    fun mimeTypeForExtension(extension: String, isAudioOnly: Boolean = false): String {
        return when (extension.lowercase(Locale.US).trimStart('.')) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> if (isAudioOnly) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "opus" -> "audio/opus"
            "ogg", "oga" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            else -> if (isAudioOnly) "audio/*" else "video/mp4"
        }
    }

    fun buildSuggestedExportFilename(title: String, extension: String): String {
        val cleanExt = extension.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").ifBlank { "mp4" }
        val base = InputValidator.sanitizeFilename(title)
            .substringBeforeLast('.', title)
            .let { InputValidator.sanitizeFilename(it) }
            .trim('.', ' ', '_')
            .take(80)
            .ifBlank { "LoopCast_Media" }
        return "$base.$cleanExt"
    }

    fun requiresLegacyWriteStoragePermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun hasLegacyWriteStoragePermission(context: Context): Boolean {
        if (!requiresLegacyWriteStoragePermission()) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Pure byte-copy routine preserving the source file untouched without re-encoding.
     * Verifies exact byte count written.
     */
    fun copyFileExactBytes(sourceFile: File, outputStream: OutputStream): Long {
        require(sourceFile.exists() && sourceFile.isFile) { "Source media file not found." }
        val expectedBytes = sourceFile.length()
        require(expectedBytes > 0L) { "Source media file is empty." }

        var copied = 0L
        FileInputStream(sourceFile).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                outputStream.write(buffer, 0, n)
                copied += n
            }
            outputStream.flush()
        }
        check(copied == expectedBytes) {
            "Incomplete export copy: wrote $copied of $expectedBytes bytes."
        }
        return copied
    }

    /**
     * Option 1: Save to Google Files (or any user-selected location via Android SAF CreateDocument).
     */
    suspend fun exportToSafUri(
        context: Context,
        sourceFile: File,
        destinationUri: Uri
    ): MediaExportResult = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return@withContext MediaExportResult.Failure("Source file is missing from LoopCast library.")
        }
        runCatching {
            val bytes = context.contentResolver.openOutputStream(destinationUri, "w")?.use { out ->
                copyFileExactBytes(sourceFile, out)
            } ?: return@withContext MediaExportResult.Failure("Could not open selected destination file.")
            MediaExportResult.Success(
                destinationLabel = "Saved copy to Google Files (${sourceFile.name})",
                bytesCopied = bytes
            )
        }.getOrElse { ex ->
            MediaExportResult.Failure("Save to Google Files failed: ${ex.message ?: ex::class.java.simpleName}")
        }
    }

    /**
     * Option 2: Save to Gallery (Movies/LoopCast for video, Music/LoopCast for audio-only).
     * Never moves or deletes the original file in LoopCast.
     */
    suspend fun exportToGallery(
        context: Context,
        sourceFile: File,
        displayTitle: String,
        extension: String,
        isAudioOnly: Boolean
    ): MediaExportResult = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return@withContext MediaExportResult.Failure("Source file is missing from LoopCast library.")
        }

        val cleanExt = extension.ifBlank { sourceFile.extension.ifBlank { if (isAudioOnly) "m4a" else "mp4" } }
        val fileName = buildSuggestedExportFilename(displayTitle, cleanExt)
        val mimeType = mimeTypeForExtension(cleanExt, isAudioOnly)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = if (isAudioOnly) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val relativeFolder = if (isAudioOnly) {
                "${Environment.DIRECTORY_MUSIC}/$GALLERY_SUBFOLDER"
            } else {
                "${Environment.DIRECTORY_MOVIES}/$GALLERY_SUBFOLDER"
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeFolder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            var insertedUri: Uri? = null
            return@withContext runCatching {
                insertedUri = resolver.insert(collection, values)
                    ?: return@withContext MediaExportResult.Failure("Android MediaStore could not create gallery entry.")
                val bytes = resolver.openOutputStream(insertedUri!!, "w")?.use { out ->
                    copyFileExactBytes(sourceFile, out)
                } ?: throw IllegalStateException("Could not open MediaStore output stream.")

                val publishValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(insertedUri!!, publishValues, null, null)

                MediaExportResult.Success(
                    destinationLabel = if (isAudioOnly) "Saved to Music/$GALLERY_SUBFOLDER ($fileName)" else "Saved to Gallery • Movies/$GALLERY_SUBFOLDER ($fileName)",
                    bytesCopied = bytes
                )
            }.getOrElse { ex ->
                insertedUri?.let { runCatching { resolver.delete(it, null, null) } }
                MediaExportResult.Failure("Save to Gallery failed: ${ex.message ?: ex::class.java.simpleName}")
            }
        } else {
            // Legacy Android 7-9 (API 24-28)
            if (!hasLegacyWriteStoragePermission(context)) {
                return@withContext MediaExportResult.Failure(
                    "Storage write permission is required on Android 9 and below to save to Gallery."
                )
            }
            return@withContext runCatching {
                @Suppress("DEPRECATION")
                val baseDir = Environment.getExternalStoragePublicDirectory(
                    if (isAudioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
                )
                val targetDir = File(baseDir, GALLERY_SUBFOLDER).apply { mkdirs() }
                var outFile = File(targetDir, fileName)
                var idx = 1
                val baseNoExt = fileName.substringBeforeLast('.')
                while (outFile.exists()) {
                    outFile = File(targetDir, "${baseNoExt}_($idx).$cleanExt")
                    idx++
                }
                val bytes = FileOutputStream(outFile).use { out ->
                    copyFileExactBytes(sourceFile, out)
                }
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(outFile.absolutePath),
                    arrayOf(mimeType),
                    null
                )
                MediaExportResult.Success(
                    destinationLabel = if (isAudioOnly) "Saved to Music/$GALLERY_SUBFOLDER (${outFile.name})" else "Saved to Gallery • Movies/$GALLERY_SUBFOLDER (${outFile.name})",
                    bytesCopied = bytes
                )
            }.getOrElse { ex ->
                MediaExportResult.Failure("Save to Gallery failed: ${ex.message ?: ex::class.java.simpleName}")
            }
        }
    }
}
