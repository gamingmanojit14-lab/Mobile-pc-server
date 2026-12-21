package com.example.ui.screens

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.DownloadMode
import com.example.ui.components.DownloadedMediaCard
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.TelemetryMetricTile
import com.example.ui.components.formatBytes
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalMediaLibraryScreen(
    viewModel: StudioViewModel,
    onOpenDownloader: () -> Unit,
    onOpenVault: () -> Unit = {}
) {
    val libraryItems by viewModel.personalMediaLibrary.collectAsStateWithLifecycle()
    val storageStats by viewModel.libraryStorageStats.collectAsStateWithLifecycle()
    val vaultCount by viewModel.vaultCount.collectAsStateWithLifecycle()
    val hiddenCount by viewModel.hiddenCount.collectAsStateWithLifecycle()
    val totalProtected = vaultCount + hiddenCount

    var searchQuery by remember { mutableStateOf("") }
    var selectedModeFilter by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshLibraryStorageStats()
    }

    val filteredItems = remember(libraryItems, searchQuery, selectedModeFilter) {
        val q = searchQuery.trim().lowercase()
        libraryItems.filter { item ->
            val modeMatch = selectedModeFilter == null || item.downloadMode == selectedModeFilter
            val queryMatch = q.isEmpty() ||
                item.title.lowercase().contains(q) ||
                item.channelName.lowercase().contains(q) ||
                item.resolution.lowercase().contains(q) ||
                item.formatExt.lowercase().contains(q)
            modeMatch && queryMatch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Private Storage Summary Card
        StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.55f)) {
            StudioSectionHeader(
                title = "Personal Media Library",
                subtitle = "Private LoopCast storage • Files remain inside LoopCast until you export them",
                trailing = {
                    StatusLedBadge(label = "${libraryItems.size} SAVED", color = StudioEmerald)
                }
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Private Storage",
                    tint = ElectricCyan,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Not automatically published to Gallery, Movies, or DCIM. Safe from cache clearing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryMetricTile(
                    label = "Library Used",
                    value = formatBytes(storageStats.libraryUsedBytes),
                    accent = ElectricCyan,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Device Free",
                    value = formatBytes(storageStats.deviceAvailableBytes),
                    accent = StudioEmerald,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Temp Staging",
                    value = formatBytes(storageStats.tempStagingBytes),
                    accent = SignalAmber,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.auditPersonalMediaLibrary(silent = false) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("library_verify_files_button")
                ) {
                    Icon(Icons.Default.VerifiedUser, contentDescription = "Verify Library Files", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Verify Files")
                }

                OutlinedButton(
                    onClick = { viewModel.cleanTemporaryDownloadCache() },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("library_clean_temp_button")
                ) {
                    Icon(Icons.Default.CleaningServices, contentDescription = "Clean Temporary Staging", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Clean Temp")
                }
            }

            Button(
                onClick = onOpenVault,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("library_open_vault_button")
            ) {
                Icon(Icons.Default.Lock, contentDescription = "Open Secret Vault", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (totalProtected > 0) "Open Secret Vault ($totalProtected protected)"
                    else "Open Secret Vault"
                )
            }
        }

        // Search & Filter Card
        StudioPanelCard {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search your downloaded media") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("library_search_input")
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedModeFilter == null,
                    onClick = { selectedModeFilter = null },
                    label = { Text("All (${libraryItems.size})") },
                    modifier = Modifier.testTag("library_filter_all")
                )
                FilterChip(
                    selected = selectedModeFilter == DownloadMode.VIDEO_AUDIO.name,
                    onClick = { selectedModeFilter = DownloadMode.VIDEO_AUDIO.name },
                    label = { Text("Video + Audio") },
                    modifier = Modifier.testTag("library_filter_video_audio")
                )
                FilterChip(
                    selected = selectedModeFilter == DownloadMode.VIDEO_ONLY.name,
                    onClick = { selectedModeFilter = DownloadMode.VIDEO_ONLY.name },
                    label = { Text("Video Only") },
                    modifier = Modifier.testTag("library_filter_video_only")
                )
                FilterChip(
                    selected = selectedModeFilter == DownloadMode.AUDIO_ONLY.name,
                    onClick = { selectedModeFilter = DownloadMode.AUDIO_ONLY.name },
                    label = { Text("Audio Only") },
                    modifier = Modifier.testTag("library_filter_audio_only")
                )
            }
        }

        // Media Items List
        if (filteredItems.isEmpty()) {
            StudioPanelCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (libraryItems.isEmpty()) {
                            "Your Personal Media Library is empty."
                        } else {
                            "No downloaded media matches your filter."
                        },
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Download videos or audio in the Downloader to play them privately inside LoopCast and export copies on demand.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (libraryItems.isEmpty()) {
                        Button(
                            onClick = onOpenDownloader,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("library_go_to_downloader_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = "Open Downloader", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open Downloader")
                        }
                    }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                filteredItems.forEach { entry ->
                    DownloadedMediaCard(
                        entry = entry,
                        onPlay = { viewModel.openInAppPlayer(it) },
                        onExportToSaf = { id, uri -> viewModel.exportDownloadedMediaToSaf(id, uri) },
                        onExportToGallery = { id -> viewModel.exportDownloadedMediaToGallery(id) },
                        onRename = { id, newTitle -> viewModel.renameDownloadedMedia(id, newTitle) },
                        onDelete = { id -> viewModel.deleteDownloadedMedia(id) },
                        onMoveToVault = { id -> viewModel.requestMoveToVault(id) }
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}
