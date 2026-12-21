package com.example.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.local.DownloadHistoryEntity
import com.example.model.DownloadMode
import com.example.storage.MediaExportManager
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import java.io.File

@Composable
fun DownloadedMediaCard(
    entry: DownloadHistoryEntity,
    onPlay: (DownloadHistoryEntity) -> Unit,
    onExportToSaf: (String, android.net.Uri) -> Unit,
    onExportToGallery: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onMoveToVault: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isAudio = entry.audioOnly || entry.downloadMode == DownloadMode.AUDIO_ONLY.name
    val isPlayable = entry.status == "COMPLETED" &&
        entry.outputPath.isNotBlank() &&
        !entry.outputPath.startsWith("pc://") &&
        runCatching { File(entry.outputPath).exists() }.getOrDefault(false)

    var showMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    val mimeType = remember(entry.formatExt, isAudio) {
        MediaExportManager.mimeTypeForExtension(entry.formatExt, isAudio)
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(mimeType)
    ) { uri ->
        if (uri != null) {
            onExportToSaf(entry.downloadId, uri)
        }
    }

    val legacyWritePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onExportToGallery(entry.downloadId)
        }
    }

    val statusColor = when (entry.status) {
        "COMPLETED" -> if (isPlayable) StudioEmerald else SignalAmber
        "FAILED", "CORRUPTED", "MISSING_FILE" -> BroadcastCrimson
        "INTERRUPTED", "CANCELLED" -> SignalAmber
        else -> ElectricCyan
    }

    val modeLabel = when (entry.downloadMode) {
        DownloadMode.VIDEO_ONLY.name -> "Video Only"
        DownloadMode.AUDIO_ONLY.name -> "Audio Only"
        else -> "Video + Audio"
    }

    val resumeFraction = if (entry.durationSeconds > 0L && entry.lastPlaybackPositionMs > 0L) {
        val raw = entry.lastPlaybackPositionMs.toFloat() / (entry.durationSeconds * 1000f)
        if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
    } else 0f

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = isPlayable) { onPlay(entry) }
            .testTag("download_media_card_${entry.downloadId}"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(
            width = 1.dp,
            color = if (isPlayable) MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            else statusColor.copy(alpha = 0.45f)
        )
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Thumbnail or audio/video badge
                Box(
                    modifier = Modifier
                        .size(width = 96.dp, height = 62.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0E1522)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!entry.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = entry.thumbnailUrl,
                            contentDescription = "Thumbnail for ${entry.title}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        Icon(
                            imageVector = if (isAudio) Icons.Default.AudioFile else Icons.Default.VideoFile,
                            contentDescription = if (isAudio) "Audio item" else "Video item",
                            tint = if (isAudio) StudioEmerald else ElectricCyan,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    if (entry.durationSeconds > 0L) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp),
                            shape = RoundedCornerShape(4.dp),
                            color = Color.Black.copy(alpha = 0.75f)
                        ) {
                            Text(
                                text = formatDuration(entry.durationSeconds),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    val specParts = buildList {
                        if (entry.resolution.isNotBlank()) add(entry.resolution)
                        add(modeLabel)
                        if (entry.formatExt.isNotBlank()) add(entry.formatExt.uppercase())
                        if (entry.fileSizeBytes > 0L) add(formatBytes(entry.fileSizeBytes))
                    }
                    Text(
                        text = specParts.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusLedBadge(
                            label = entry.status.replace('_', ' '),
                            color = statusColor
                        )
                        Text(
                            text = formatDateTime(entry.createdAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (resumeFraction > 0.01f && resumeFraction < 0.98f) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    LinearProgressIndicator(
                        progress = { resumeFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = ElectricCyan,
                        trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    )
                    Text(
                        text = "Resume at ${formatDuration(entry.lastPlaybackPositionMs / 1000L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!entry.errorMessage.isNullOrBlank()) {
                Text(
                    text = entry.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = BroadcastCrimson,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { onPlay(entry) },
                    enabled = isPlayable,
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("play_media_button_${entry.downloadId}")
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play ${entry.title}",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (resumeFraction > 0.02f && resumeFraction < 0.96f) "Resume" else "Play")
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isPlayable && onMoveToVault != null) {
                        IconButton(
                            onClick = { onMoveToVault(entry.downloadId) },
                            modifier = Modifier.testTag("lock_to_vault_button_${entry.downloadId}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Move ${entry.title} to Secret Vault",
                                tint = ElectricCyan,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            modifier = Modifier.testTag("more_media_options_${entry.downloadId}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "More options for ${entry.title}"
                            )
                        }

                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Play") },
                            enabled = isPlayable,
                            leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                onPlay(entry)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Save to Google Files") },
                            enabled = isPlayable,
                            leadingIcon = { Icon(Icons.Default.FolderCopy, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                val suggested = MediaExportManager.buildSuggestedExportFilename(
                                    entry.title,
                                    entry.formatExt
                                )
                                safLauncher.launch(suggested)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Save to Gallery") },
                            enabled = isPlayable,
                            leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                if (MediaExportManager.requiresLegacyWriteStoragePermission() &&
                                    !MediaExportManager.hasLegacyWriteStoragePermission(context)
                                ) {
                                    legacyWritePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                } else {
                                    onExportToGallery(entry.downloadId)
                                }
                            }
                        )
                        if (isPlayable && onMoveToVault != null) {
                            DropdownMenuItem(
                                text = { Text("Move to Secret Vault") },
                                leadingIcon = {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = ElectricCyan)
                                },
                                onClick = {
                                    showMenu = false
                                    onMoveToVault(entry.downloadId)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null) },
                            onClick = {
                                showMenu = false
                                showRenameDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = BroadcastCrimson) },
                            leadingIcon = {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = BroadcastCrimson)
                            },
                            onClick = {
                                showMenu = false
                                showDeleteDialog = true
                            }
                        )
                    }
                }
                }
            }
        }
    }

    if (showRenameDialog) {
        RenameMediaDialog(
            currentTitle = entry.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newTitle ->
                showRenameDialog = false
                onRename(entry.downloadId, newTitle)
            }
        )
    }

    if (showDeleteDialog) {
        DeleteMediaConfirmDialog(
            title = entry.title,
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                showDeleteDialog = false
                onDelete(entry.downloadId)
            }
        )
    }
}

@Composable
fun RenameMediaDialog(
    currentTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember(currentTitle) { mutableStateOf(currentTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Media") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("Title") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_media_input")
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft.trim()) },
                enabled = draft.isNotBlank(),
                modifier = Modifier.testTag("confirm_rename_media_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun DeleteMediaConfirmDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete Downloaded Media?") },
        text = {
            Text(
                "Permanently delete \"$title\" from LoopCast's Personal Media Library? Any copies previously exported to Google Files or Gallery will not be affected."
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                modifier = Modifier.testTag("confirm_delete_media_button")
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
