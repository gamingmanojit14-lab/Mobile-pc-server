package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.LoopMode
import com.example.model.TaskStatus
import com.example.model.TransferMethod
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaylistLibraryScreen(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val mediaItems by viewModel.mediaItems.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val entries by viewModel.playlistEntries.collectAsStateWithLifecycle()
    val transferQueue by viewModel.transferQueue.collectAsStateWithLifecycle()
    val lanServerUrl by viewModel.lanServerUrl.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var selectedPlaylistId by remember(playlists) { mutableStateOf(playlists.firstOrNull()?.id) }
    var destinationFolder by remember { mutableStateOf("uploads") }

    // Zero-permission Android Photo Picker for multiple videos (Play-policy compliant)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importMediaUris(uris)
    }

    // SAF OpenDocument fallback for browsing folders / custom containers (mkv, flv, mov)
    val safPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importMediaUris(uris)
    }

    val filteredMedia = remember(mediaItems, searchQuery) {
        if (searchQuery.isBlank()) mediaItems
        else mediaItems.filter { it.displayName.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Playlists (${playlists.size})") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Media (${mediaItems.size})") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("PC Transfer (${transferQueue.size})") })
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (selectedTab) {
                0 -> {
                    // Playlists Tab
                    StudioPanelCard {
                        StudioSectionHeader(
                            title = "Loop Playlists",
                            subtitle = "Portable media references kept separate from device paths",
                            trailing = {
                                Button(
                                    onClick = { showCreatePlaylistDialog = true },
                                    modifier = Modifier.testTag("create_playlist_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Create playlist", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("New")
                                }
                            }
                        )
                        if (playlists.isEmpty()) {
                            Text(
                                "No playlists yet. Create a playlist to automate multi-video continuous loops.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                playlists.forEach { pl ->
                                    FilterChip(
                                        selected = selectedPlaylistId == pl.id,
                                        onClick = { selectedPlaylistId = pl.id },
                                        label = { Text(pl.name) }
                                    )
                                }
                            }
                        }
                    }

                    val activePlaylist = playlists.firstOrNull { it.id == selectedPlaylistId }
                    if (activePlaylist != null) {
                        val plEntries = entries.filter { it.playlistId == activePlaylist.id }.sortedBy { it.orderIndex }
                        val mediaByUuid = mediaItems.associateBy { it.mediaUuid }

                        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(activePlaylist.name, style = MaterialTheme.typography.titleLarge)
                                    Text(
                                        "${activePlaylist.loopMode} • ${plEntries.count { it.enabled }}/${plEntries.size} active items",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ElectricCyan
                                    )
                                }
                                Row {
                                    IconButton(onClick = { viewModel.duplicatePlaylist(activePlaylist.id) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate playlist")
                                    }
                                    IconButton(onClick = { viewModel.deletePlaylist(activePlaylist.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete playlist", tint = BroadcastCrimson)
                                    }
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { viewModel.syncPlaylistToPc(activePlaylist) },
                                    enabled = pcStatus.connected,
                                    modifier = Modifier.weight(1f).testTag("sync_playlist_pc_button")
                                ) {
                                    Icon(Icons.Default.Sync, contentDescription = "Sync to PC", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (activePlaylist.syncedWithPc) "Re-Sync PC" else "Sync to PC")
                                }
                            }

                            if (plEntries.isEmpty()) {
                                Text("Add videos from your Media Library below.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                plEntries.forEachIndexed { idx, entry ->
                                    val media = mediaByUuid[entry.mediaUuid]
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = entry.enabled,
                                                onCheckedChange = { viewModel.togglePlaylistEntry(entry) }
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    "${idx + 1}. ${media?.displayName ?: "Missing file"}",
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                                Text(
                                                    "Mobile: ${if (media?.isAvailableOnMobile == true) "OK" else "No"} • PC: ${if (media?.isAvailableOnPc == true) "OK" else "Not uploaded"}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (media != null) StudioEmerald else BroadcastCrimson
                                                )
                                            }
                                            IconButton(onClick = { viewModel.movePlaylistEntry(activePlaylist.id, entry.id, true) }, enabled = idx > 0) {
                                                Icon(Icons.Default.ArrowUpward, contentDescription = "Move up")
                                            }
                                            IconButton(onClick = { viewModel.movePlaylistEntry(activePlaylist.id, entry.id, false) }, enabled = idx < plEntries.lastIndex) {
                                                Icon(Icons.Default.ArrowDownward, contentDescription = "Move down")
                                            }
                                            IconButton(onClick = { viewModel.removePlaylistEntry(entry.id) }) {
                                                Icon(Icons.Default.Delete, contentDescription = "Remove from playlist", tint = BroadcastCrimson)
                                            }
                                        }
                                    }
                                }
                            }

                            if (mediaItems.isNotEmpty()) {
                                Text("Quick Add Video to '${activePlaylist.name}'", style = MaterialTheme.typography.labelLarge)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    mediaItems.take(10).forEach { m ->
                                        OutlinedButton(onClick = { viewModel.addMediaToPlaylist(activePlaylist.id, m.mediaUuid) }) {
                                            Text("+ ${m.displayName.take(18)}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    // Unified Media Library Tab
                    StudioPanelCard {
                        StudioSectionHeader(
                            title = "Unified Media Library",
                            subtitle = "Zero-permission Photo Picker & Storage Access Framework"
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                    )
                                },
                                modifier = Modifier.weight(1f).height(48.dp).testTag("pick_videos_button")
                            ) {
                                Icon(Icons.Default.VideoLibrary, contentDescription = "Pick Videos", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick Videos")
                            }
                            OutlinedButton(
                                onClick = { safPickerLauncher.launch(arrayOf("video/*")) },
                                modifier = Modifier.weight(1f).height(48.dp).testTag("browse_saf_button")
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = "Browse SAF", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Browse SAF")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                label = { Text("Search media...") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = { viewModel.verifyMediaLibrary() },
                                modifier = Modifier.height(52.dp).testTag("verify_media_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Verify media files")
                            }
                        }
                    }

                    if (filteredMedia.isEmpty()) {
                        StudioPanelCard {
                            Text(
                                "No media files imported yet. Use 'Pick Videos' or 'Browse SAF' to add local videos, or connect your PC Server to index PC media folders.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        filteredMedia.forEach { item ->
                            StudioPanelCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(item.displayName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "${item.resolution} • ${formatDuration(item.durationMs / 1000L)} • ${formatBytes(item.sizeBytes)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            StatusLedBadge(
                                                label = if (item.isAvailableOnMobile) "PHONE OK" else "NO PHONE",
                                                color = if (item.isAvailableOnMobile) StudioEmerald else SignalAmber
                                            )
                                            StatusLedBadge(
                                                label = if (item.isAvailableOnPc) "PC READY" else "NOT ON PC",
                                                color = if (item.isAvailableOnPc) ElectricCyan else SignalAmber
                                            )
                                        }
                                    }
                                    if (item.isAvailableOnMobile && !item.isAvailableOnPc) {
                                        IconButton(onClick = { viewModel.transferMediaToPc(item, settings.defaultTransferMethod, destinationFolder) }) {
                                            Icon(Icons.Default.CloudUpload, contentDescription = "Transfer to PC", tint = ElectricCyan)
                                        }
                                    }
                                    IconButton(onClick = { viewModel.deleteMediaItem(item.mediaUuid) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete from library", tint = BroadcastCrimson)
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    // Mobile-to-PC Transfer & Direct LAN Media Server Tab
                    StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
                        StudioSectionHeader(
                            title = "Mobile-to-PC Transfer Method",
                            subtitle = "Original phone videos are never deleted automatically"
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TransferMethod.entries.forEach { method ->
                                FilterChip(
                                    selected = settings.defaultTransferMethod == method,
                                    onClick = { viewModel.updateSettings { it.copy(defaultTransferMethod = method) } },
                                    label = { Text(method.label) }
                                )
                            }
                        }
                        Text(
                            settings.defaultTransferMethod.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = destinationFolder,
                            onValueChange = { destinationFolder = it },
                            label = { Text("PC Destination Subfolder") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Direct LAN Media Access Server (Method B)
                    StudioPanelCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Direct LAN Media Endpoint", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    lanServerUrl ?: "Offline — enable to let PC stream phone videos via HTTP byte-range",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (lanServerUrl != null) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = lanServerUrl != null,
                                onCheckedChange = { viewModel.toggleLanMediaServer() }
                            )
                        }
                    }

                    // Active & Completed Transfer Queue
                    StudioPanelCard {
                        StudioSectionHeader(title = "Transfer Queue", subtitle = "SHA-256 verified LAN transfers")
                        if (transferQueue.isEmpty()) {
                            Text(
                                "No active transfers. Select a local video in the Media tab and tap Upload to PC.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            transferQueue.forEach { job ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(job.fileName, style = MaterialTheme.typography.titleSmall)
                                                Text(
                                                    "${job.status.label} • ${formatBytes(job.transferredBytes)} / ${formatBytes(job.totalBytes)} • ${formatBytes(job.speedBytesPerSec)}/s • ETA ${job.etaSeconds}s",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (job.status == TaskStatus.RUNNING) {
                                                IconButton(onClick = { viewModel.cancelTransfer(job.transferId) }) {
                                                    Icon(Icons.Default.Cancel, contentDescription = "Cancel transfer", tint = BroadcastCrimson)
                                                }
                                            }
                                        }
                                        LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth())
                                        if (!job.sha256.isNullOrBlank()) {
                                            Text("SHA-256 verified: ${job.sha256.take(16)}...", style = MaterialTheme.typography.labelSmall, color = StudioEmerald)
                                        }
                                        if (!job.error.isNullOrBlank()) {
                                            Text(job.error, style = MaterialTheme.typography.labelSmall, color = BroadcastCrimson)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showCreatePlaylistDialog) {
        var name by remember { mutableStateOf("") }
        var loopMode by remember { mutableStateOf(LoopMode.PLAYLIST_LOOP) }
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            title = { Text("Create Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Playlist Name") }, singleLine = true)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(LoopMode.PLAYLIST_LOOP, LoopMode.SEQUENTIAL, LoopMode.LIMITED_COUNT, LoopMode.CUSTOM_PLAYLIST).forEach { m ->
                            FilterChip(selected = loopMode == m, onClick = { loopMode = m }, label = { Text(m.label) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createPlaylist(name.ifBlank { "Studio Playlist ${playlists.size + 1}" }, loopMode)
                    showCreatePlaylistDialog = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) { Text("Cancel") }
            }
        )
    }
}
