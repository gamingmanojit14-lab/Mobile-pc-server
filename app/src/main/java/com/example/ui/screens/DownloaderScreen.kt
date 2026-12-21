package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.engine.DownloadQualityResolver
import com.example.model.ActiveDownloadProgress
import com.example.model.AudioOutputFormat
import com.example.model.DownloadMode
import com.example.ui.components.DownloadedMediaCard
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.formatEtaSeconds
import com.example.ui.components.formatTransferSpeed
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloaderScreen(
    viewModel: StudioViewModel,
    onOpenMediaLibrary: () -> Unit = {}
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val probed by viewModel.probedDownload.collectAsStateWithLifecycle()
    val isProbing by viewModel.isProbingUrl.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val history by viewModel.downloadHistory.collectAsStateWithLifecycle()
    val personalLibrary by viewModel.personalMediaLibrary.collectAsStateWithLifecycle()
    val activeDownloads by viewModel.activeDownloads.collectAsStateWithLifecycle()
    val pendingDuplicate by viewModel.pendingDuplicatePlan.collectAsStateWithLifecycle()

    var urlInput by remember { mutableStateOf("") }
    var batchUrls by remember { mutableStateOf("") }
    var downloadMode by remember { mutableStateOf(DownloadMode.VIDEO_AUDIO) }
    var selectedAudioOutputFormat by remember { mutableStateOf(AudioOutputFormat.M4A) }
    var showFullDescription by remember(probed) { mutableStateOf(false) }

    val resolutionOptions = remember(probed, downloadMode) {
        probed?.let { DownloadQualityResolver.resolveResolutions(it, downloadMode) }.orEmpty()
    }
    val audioOptions = remember(probed) {
        probed?.let { DownloadQualityResolver.resolveAudioQualities(it) }.orEmpty()
    }

    var selectedResolutionHeight by remember(probed, downloadMode) {
        mutableStateOf<Int?>(null)
    }
    var selectedAudioFormatId by remember(probed) {
        mutableStateOf<String?>(null)
    }

    LaunchedEffect(resolutionOptions) {
        if (resolutionOptions.isNotEmpty() && resolutionOptions.none { it.height == selectedResolutionHeight }) {
            // Default to 1080p if available, otherwise highest available
            selectedResolutionHeight = resolutionOptions.firstOrNull { it.height == 1080 }?.height
                ?: resolutionOptions.first().height
        }
    }

    LaunchedEffect(audioOptions) {
        if (audioOptions.isNotEmpty() && audioOptions.none { it.formatId == selectedAudioFormatId }) {
            selectedAudioFormatId = audioOptions.first().formatId
        }
    }

    val selectedResolution = resolutionOptions.firstOrNull { it.height == selectedResolutionHeight }
        ?: resolutionOptions.firstOrNull()
    val selectedAudio = audioOptions.firstOrNull { it.formatId == selectedAudioFormatId }
        ?: audioOptions.firstOrNull()

    val resolvedPlan = remember(probed, downloadMode, selectedResolution, selectedAudio, selectedAudioOutputFormat) {
        probed?.let { info ->
            DownloadQualityResolver.buildDownloadPlan(
                probe = info,
                mode = downloadMode,
                selectedResolution = selectedResolution,
                selectedAudio = selectedAudio,
                audioOutputFormat = selectedAudioOutputFormat
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & URL Input
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "Advanced Video Downloader",
                subtitle = "Saves privately to LoopCast Library • Engine: ${settings.operatingMode.label}",
                trailing = {
                    OutlinedButton(
                        onClick = { viewModel.updateYtDlpEngine() },
                        enabled = !isBusy,
                        modifier = Modifier.testTag("update_ytdlp_button")
                    ) {
                        Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Update yt-dlp", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Update")
                    }
                }
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Video or Audio URL (http:// or https://)") },
                placeholder = { Text("Paste link here...") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("downloader_url_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { viewModel.probeDownloadUrl(urlInput) },
                    enabled = !isProbing && urlInput.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("downloader_probe_button")
                ) {
                    if (isProbing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Default.Search, contentDescription = "Extract Info", modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (isProbing) "Analyzing..." else "Extract Info")
                }

                OutlinedButton(
                    onClick = onOpenMediaLibrary,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("downloader_open_library_button")
                ) {
                    Icon(Icons.Default.VideoLibrary, contentDescription = "Personal Media Library", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Library (${personalLibrary.size})")
                }
            }
        }

        // SECTION 5: Live Download Progress (shown prominently while downloads run)
        if (activeDownloads.isNotEmpty()) {
            StudioPanelCard(accentBorder = SignalAmber.copy(alpha = 0.7f)) {
                StudioSectionHeader(
                    title = "Active Downloads (${activeDownloads.size})",
                    subtitle = "Streaming live progress & verified private library transfer"
                )
                activeDownloads.values.forEach { progress ->
                    ActiveDownloadProgressCard(
                        progress = progress,
                        onCancel = { viewModel.cancelActiveDownload(progress.taskId) }
                    )
                }
            }
        }

        // SECTION 1: Video Info
        if (probed != null) {
            val info = probed!!
            StudioPanelCard(accentBorder = StudioEmerald.copy(alpha = 0.6f)) {
                if (!info.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = info.thumbnailUrl,
                        contentDescription = "Thumbnail for ${info.title}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("downloader_thumbnail")
                    )
                }

                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.testTag("downloader_video_title")
                )

                val metaParts = buildList {
                    add(info.channelName.ifBlank { info.uploader })
                    if (info.durationSeconds > 0L) add(formatDuration(info.durationSeconds))
                    if (info.extractor.isNotBlank()) add(info.extractor)
                }
                Text(
                    text = metaParts.joinToString(" • "),
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricCyan
                )

                if (info.subtitles.isNotEmpty() || info.automaticCaptions.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.ClosedCaption,
                            contentDescription = "Subtitles available",
                            tint = SignalAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Subtitles: ${info.subtitles.size} • Auto-captions: ${info.automaticCaptions.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (info.description.isNotBlank()) {
                    Text(
                        text = info.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (showFullDescription) 20 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (info.description.length > 140) {
                        TextButton(
                            onClick = { showFullDescription = !showFullDescription },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(if (showFullDescription) "Show Less" else "Read More")
                        }
                    }
                }
            }

            // SECTION 2: Download Mode (3 Explicit Options)
            StudioPanelCard {
                StudioSectionHeader(
                    title = "Download Mode",
                    subtitle = "Choose whether to keep audio, strip audio, or extract audio only"
                )
                DownloadMode.entries.forEach { modeOption ->
                    val selected = downloadMode == modeOption
                    val modeIcon = when (modeOption) {
                        DownloadMode.VIDEO_AUDIO -> Icons.Default.Movie
                        DownloadMode.VIDEO_ONLY -> Icons.Default.VideocamOff
                        DownloadMode.AUDIO_ONLY -> Icons.Default.GraphicEq
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { downloadMode = modeOption }
                            .testTag("download_mode_${modeOption.name.lowercase()}"),
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) ElectricCyan.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            RadioButton(selected = selected, onClick = { downloadMode = modeOption })
                            Icon(
                                imageVector = modeIcon,
                                contentDescription = modeOption.label,
                                tint = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = modeOption.label,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = modeOption.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // SECTION 3: Quality Selection (Dynamic Resolutions OR Audio Quality + Format)
            StudioPanelCard {
                if (downloadMode == DownloadMode.AUDIO_ONLY) {
                    StudioSectionHeader(
                        title = "Audio Format & Quality",
                        subtitle = "Video resolutions hidden in Audio Only mode"
                    )
                    Text("Output Format", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AudioOutputFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = selectedAudioOutputFormat == fmt,
                                onClick = { selectedAudioOutputFormat = fmt },
                                label = { Text(fmt.label) },
                                modifier = Modifier.testTag("audio_format_${fmt.extension}")
                            )
                        }
                    }
                    Text(
                        text = selectedAudioOutputFormat.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = "Available Audio Qualities (${audioOptions.size})",
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (audioOptions.isEmpty()) {
                        Text(
                            text = "Best available audio stream will be extracted automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        audioOptions.forEach { opt ->
                            val selected = selectedAudio?.formatId == opt.formatId
                            val sizeText = opt.estimatedSizeBytes?.let { bytes ->
                                if (opt.isExactSize) formatBytes(bytes) else "~${formatBytes(bytes)}"
                            } ?: "Size varies"
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { selectedAudioFormatId = opt.formatId }
                                    .testTag("audio_quality_option_${opt.formatId}"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) StudioEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) StudioEmerald else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        RadioButton(selected = selected, onClick = { selectedAudioFormatId = opt.formatId })
                                        Column {
                                            Text(opt.label, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                text = "Source: ${opt.ext.uppercase()} • ID ${opt.formatId}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Text(
                                        text = sizeText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = StudioEmerald
                                    )
                                }
                            }
                        }
                    }
                } else {
                    StudioSectionHeader(
                        title = "Available Video Resolutions (${resolutionOptions.size})",
                        subtitle = "Sorted highest to lowest by actual video height • Unavailable sizes omitted"
                    )
                    if (resolutionOptions.isEmpty()) {
                        Text(
                            text = "No selectable video streams were listed for this media.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        resolutionOptions.forEach { res ->
                            val selected = selectedResolution?.height == res.height
                            val sizeLabel = res.estimatedSizeBytes?.let { bytes ->
                                if (res.isExactSize) formatBytes(bytes) else "~${formatBytes(bytes)}"
                            } ?: "Size unknown"
                            val specSubtitle = buildList {
                                if (res.width != null && res.width > 0) add("${res.width}x${res.height}")
                                res.fps?.let { if (it > 30) add("${it}fps") }
                                add(res.containerExt.uppercase())
                                if (res.requiresSeparateAudioMerge) add("FFmpeg Merge")
                                else if (downloadMode == DownloadMode.VIDEO_ONLY) add("No Audio")
                                else add("Direct")
                            }.joinToString(" • ")

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { selectedResolutionHeight = res.height }
                                    .testTag("resolution_option_${res.height}p"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) ElectricCyan.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        RadioButton(
                                            selected = selected,
                                            onClick = { selectedResolutionHeight = res.height }
                                        )
                                        Column {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.HighQuality,
                                                    contentDescription = null,
                                                    tint = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Text(
                                                    text = res.label,
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                            }
                                            Text(
                                                text = specSubtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (res.requiresSeparateAudioMerge) SignalAmber else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Text(
                                        text = sizeLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ElectricCyan
                                    )
                                }
                            }
                        }
                    }
                }

                // SECTION 4: Primary Download Button
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = {
                        resolvedPlan?.let { plan ->
                            viewModel.requestAdvancedDownload(plan)
                        }
                    },
                    enabled = resolvedPlan != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("downloader_start_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Start Download", modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    val btnLabel = resolvedPlan?.let {
                        "Download ${it.resolutionLabel} • ${it.mode.shortLabel}"
                    } ?: "Download"
                    Text(btnLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        } else if (urlInput.isNotBlank()) {
            // Direct Quick Download without probing if desired
            StudioPanelCard {
                Text(
                    text = "Tip: Tap Extract Info above to pick exact resolutions and formats, or Quick Download Best right away.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        viewModel.startDownloadTask(
                            url = urlInput,
                            title = "",
                            formatId = "",
                            audioOnly = downloadMode == DownloadMode.AUDIO_ONLY,
                            extractMp3 = selectedAudioOutputFormat == AudioOutputFormat.MP3,
                            remuxMp4 = downloadMode == DownloadMode.VIDEO_AUDIO,
                            downloadMode = downloadMode
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("downloader_quick_download_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = "Quick Download Best", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Quick Download Best (${downloadMode.shortLabel})")
                }
            }
        }

        // Batch Download Queue (Clean collapsible drawer)
        com.example.ui.components.StudioExpandableSection(
            title = "Download Multiple Links at Once",
            subtitle = "Paste a list of links to save them one after another",
            initiallyExpanded = false,
            accentColor = ElectricCyan
        ) {
            OutlinedTextField(
                value = batchUrls,
                onValueChange = { batchUrls = it },
                label = { Text("Links (one per line)") },
                minLines = 2,
                maxLines = 5,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("downloader_batch_input")
            )
            OutlinedButton(
                onClick = {
                    val urls = batchUrls.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
                    urls.forEach { u ->
                        viewModel.startDownloadTask(
                            url = u,
                            title = u,
                            formatId = "",
                            audioOnly = downloadMode == DownloadMode.AUDIO_ONLY,
                            extractMp3 = selectedAudioOutputFormat == AudioOutputFormat.MP3,
                            remuxMp4 = downloadMode == DownloadMode.VIDEO_AUDIO,
                            downloadMode = downloadMode
                        )
                    }
                    batchUrls = ""
                },
                enabled = batchUrls.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("downloader_batch_start")
            ) {
                Text("Download All (${downloadMode.shortLabel})")
            }
        }

        // MODULE 7: Redesigned Download History
        StudioPanelCard {
            StudioSectionHeader(
                title = "Download History",
                subtitle = "${history.size} recorded item(s) • Tap any completed video to play inside LoopCast",
                trailing = {
                    TextButton(
                        onClick = onOpenMediaLibrary,
                        modifier = Modifier.testTag("history_open_library_link")
                    ) {
                        Text("Media Library")
                    }
                }
            )
            if (history.isEmpty()) {
                Text(
                    text = "No downloads yet. Extract a URL above to save media privately inside LoopCast.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    history.take(20).forEach { dl ->
                        DownloadedMediaCard(
                            entry = dl,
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
        }

        Spacer(Modifier.height(12.dp))
    }

    // Duplicate Download Confirmation Dialog (Module 8)
    pendingDuplicate?.let { (plan, existing) ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDuplicateDownload() },
            title = { Text("Already in Personal Media Library") },
            text = {
                Text(
                    "\"${existing.title}\" (${plan.resolutionLabel}, ${plan.mode.shortLabel}) is already saved in LoopCast. Do you want to play the existing file or download another copy?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissDuplicateDownload()
                        viewModel.openInAppPlayer(existing)
                    },
                    modifier = Modifier.testTag("duplicate_play_existing_button")
                ) {
                    Text("Play Existing")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = { viewModel.confirmDuplicateDownload() },
                        modifier = Modifier.testTag("duplicate_download_again_button")
                    ) {
                        Text("Download Again")
                    }
                    TextButton(onClick = { viewModel.dismissDuplicateDownload() }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }
}

@Composable
private fun ActiveDownloadProgressCard(
    progress: ActiveDownloadProgress,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
        border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("active_download_card_${progress.taskId}")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val safePct = if (progress.progressPercent.isFinite()) {
                progress.progressPercent.coerceIn(0f, 100f)
            } else 0f
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = progress.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${progress.stage} • ${progress.resolutionLabel} • ${progress.mode.shortLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                }
                Text(
                    text = String.format(Locale.US, "%.0f%%", safePct),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SignalAmber
                )
            }

            if (safePct > 0f) {
                LinearProgressIndicator(
                    progress = { (safePct / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = ElectricCyan,
                    trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = ElectricCyan
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val transferMetrics = buildList {
                    if (progress.totalBytes > 0L) {
                        add("${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}")
                    } else if (progress.downloadedBytes > 0L) {
                        add(formatBytes(progress.downloadedBytes))
                    }
                    if (progress.speedBytesPerSec > 0L) add(formatTransferSpeed(progress.speedBytesPerSec))
                    if (progress.etaSeconds >= 0L) add("ETA ${formatEtaSeconds(progress.etaSeconds)}")
                }.joinToString(" • ")

                Text(
                    text = transferMetrics.ifBlank { "Connecting to active processing engine..." },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )

                TextButton(
                    onClick = onCancel,
                    enabled = progress.isCancellable,
                    colors = ButtonDefaults.textButtonColors(contentColor = BroadcastCrimson),
                    modifier = Modifier.testTag("cancel_download_button_${progress.taskId}")
                ) {
                    Icon(Icons.Default.Cancel, contentDescription = "Cancel Download", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancel")
                }
            }
        }
    }
}
