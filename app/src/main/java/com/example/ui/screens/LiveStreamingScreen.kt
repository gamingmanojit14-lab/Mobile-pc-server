package com.example.ui.screens

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.camera.view.PreviewView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecosystem.InputSourceType
import com.example.ecosystem.SceneLayoutType
import com.example.model.EncoderPreference
import com.example.model.LoopMode
import com.example.model.OperatingMode
import com.example.model.StreamPlatform
import com.example.model.TransitionType
import com.example.model.WatermarkPosition
import com.example.security.SecureCredentialVault
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioExpandableSection
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveStreamingScreen(
    viewModel: StudioViewModel,
    onSwitchSubTab: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ecosystem = viewModel.ecosystem

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val profiles by viewModel.streamProfiles.collectAsStateWithLifecycle()
    val mediaItems by viewModel.mediaItems.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistEntries by viewModel.playlistEntries.collectAsStateWithLifecycle()
    val watermark by viewModel.watermark.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()
    val composerMetrics by ecosystem.composerMetrics.collectAsStateWithLifecycle()
    val channels by ecosystem.cameraChannels.collectAsStateWithLifecycle()
    val programId by ecosystem.programChannelId.collectAsStateWithLifecycle()
    val scenes by ecosystem.scenes.collectAsStateWithLifecycle()
    val activeSceneId by ecosystem.activeSceneId.collectAsStateWithLifecycle()
    val programBmp by ecosystem.latestProgramBitmap.collectAsStateWithLifecycle()
    val camPermGranted by ecosystem.cameraPermissionGranted.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    val isPcMode = settings.operatingMode == OperatingMode.MOBILE_PLUS_PC
    val telemetry = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileTelemetry
        OperatingMode.BUILT_IN_ANDROID -> builtInTelemetry
        OperatingMode.MOBILE_PLUS_PC -> pcTelemetry
    }

    val isLiveNow = telemetry.isLive || composerMetrics.isLiveBroadcasting
    var enteredLiveRoom by rememberSaveable { mutableStateOf(false) }
    var sourceKindName by rememberSaveable { mutableStateOf(BroadcastSourceKind.PLAYLIST_VIDEO.name) }
    val sourceKind = runCatching { BroadcastSourceKind.valueOf(sourceKindName) }
        .getOrDefault(BroadcastSourceKind.PLAYLIST_VIDEO)

    var selectedProfileId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedPlaylistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedMediaUuids by remember { mutableStateOf(setOf<String>()) }
    var loopMode by remember { mutableStateOf(LoopMode.INFINITE) }
    var loopCount by remember { mutableIntStateOf(3) }
    var transitionType by remember { mutableStateOf(TransitionType.DIRECT_CUT) }
    var transitionDur by remember { mutableFloatStateOf(1.0f) }
    var recordSimultaneously by remember { mutableStateOf(false) }
    var recordingFormat by remember { mutableStateOf("mp4") }
    var showProfileDialog by remember { mutableStateOf(false) }

    val selectedProfile = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.firstOrNull()
    val activeScene = scenes.firstOrNull { it.sceneId == activeSceneId } ?: scenes.first()

    // Setup quality overrides (seeded from the selected profile so user can tweak right before going live)
    var setupResolution by remember(selectedProfile?.id) {
        mutableStateOf(selectedProfile?.resolution ?: "1280x720")
    }
    var setupFps by remember(selectedProfile?.id) {
        mutableIntStateOf(selectedProfile?.fps ?: 30)
    }
    var setupBitrateKbps by remember(selectedProfile?.id) {
        mutableFloatStateOf((selectedProfile?.videoBitrateKbps ?: 3500).toFloat())
    }

    val effectiveMediaUuids = remember(selectedPlaylistId, selectedMediaUuids, playlistEntries) {
        if (selectedPlaylistId != null) {
            playlistEntries
                .filter { it.playlistId == selectedPlaylistId && it.enabled }
                .sortedBy { it.orderIndex }
                .map { it.mediaUuid }
        } else {
            selectedMediaUuids.toList()
        }
    }

    // Real video thumbnail frame preview from first selected local media URI
    val firstLocalUri = remember(effectiveMediaUuids, mediaItems) {
        val firstUuid = effectiveMediaUuids.firstOrNull()
        mediaItems.firstOrNull { it.mediaUuid == firstUuid }?.localContentUri
    }
    var previewBitmap by remember(firstLocalUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(firstLocalUri) {
        previewBitmap = if (firstLocalUri != null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(context, Uri.parse(firstLocalUri))
                    val frame = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    mmr.release()
                    frame
                }.getOrNull()
            }
        } else null
    }

    // Automatically enter the Live Control Room whenever a broadcast becomes live
    LaunchedEffect(isLiveNow) {
        if (isLiveNow) {
            enteredLiveRoom = true
            if (composerMetrics.isLiveBroadcasting && !telemetry.isLive) {
                sourceKindName = BroadcastSourceKind.CAMERA_STUDIO.name
            }
        }
    }

    // STAGE 2: LIVE ON-AIR CONTROL ROOM
    if (isLiveNow || enteredLiveRoom) {
        LiveControlRoomPanel(
            viewModel = viewModel,
            sourceKind = sourceKind,
            activeProfile = selectedProfile,
            telemetry = telemetry,
            previewBitmap = previewBitmap,
            loopMode = loopMode,
            onLoopModeChange = { loopMode = it },
            transitionType = transitionType,
            onTransitionTypeChange = { transitionType = it },
            recordSimultaneously = recordSimultaneously,
            onRecordSimultaneouslyChange = { recordSimultaneously = it },
            onApplyLiveQualityChange = { newRes, newFps, newBitrate ->
                setupResolution = newRes
                setupFps = newFps
                setupBitrateKbps = newBitrate.toFloat()
                val prof = selectedProfile ?: return@LiveControlRoomPanel
                val rawKey = viewModel.repository.decryptStreamKey(prof)
                viewModel.saveStreamProfile(
                    id = prof.id,
                    name = prof.name,
                    platform = prof.platform,
                    serverUrl = prof.serverUrl,
                    rawStreamKey = rawKey,
                    resolution = newRes,
                    fps = newFps,
                    videoBitrateKbps = newBitrate,
                    audioBitrateKbps = prof.audioBitrateKbps,
                    encoderPreference = prof.encoderPreference
                )
                val updatedProf = prof.copy(
                    resolution = newRes,
                    fps = newFps,
                    videoBitrateKbps = newBitrate
                )
                if (sourceKind == BroadcastSourceKind.CAMERA_STUDIO || composerMetrics.isLiveBroadcasting) {
                    scope.launch {
                        ecosystem.stopLiveStudioBroadcast()
                        delay(350L)
                        ecosystem.startLiveStudioBroadcast(
                            scope = scope,
                            serverUrl = updatedProf.serverUrl,
                            streamKey = rawKey,
                            resolution = newRes,
                            fps = newFps,
                            videoBitrateKbps = newBitrate,
                            audioBitrateKbps = updatedProf.audioBitrateKbps,
                            recordLocally = recordSimultaneously
                        )
                    }
                } else {
                    viewModel.restartLiveStream(
                        profile = updatedProf,
                        selectedMediaUuids = effectiveMediaUuids,
                        loopMode = loopMode,
                        loopCount = loopCount,
                        transitionType = transitionType,
                        transitionDurationSec = transitionDur,
                        recordSimultaneously = recordSimultaneously,
                        recordingFormat = recordingFormat
                    )
                }
            },
            onRestartStream = {
                val prof = selectedProfile ?: return@LiveControlRoomPanel
                val rawKey = viewModel.repository.decryptStreamKey(prof)
                val effectiveProf = prof.copy(
                    resolution = setupResolution,
                    fps = setupFps,
                    videoBitrateKbps = setupBitrateKbps.toInt()
                )
                if (sourceKind == BroadcastSourceKind.CAMERA_STUDIO || composerMetrics.isLiveBroadcasting) {
                    scope.launch {
                        ecosystem.stopLiveStudioBroadcast()
                        delay(350L)
                        ecosystem.startLiveStudioBroadcast(
                            scope = scope,
                            serverUrl = effectiveProf.serverUrl,
                            streamKey = rawKey,
                            resolution = effectiveProf.resolution,
                            fps = effectiveProf.fps,
                            videoBitrateKbps = effectiveProf.videoBitrateKbps,
                            audioBitrateKbps = effectiveProf.audioBitrateKbps,
                            recordLocally = recordSimultaneously
                        )
                    }
                } else {
                    viewModel.restartLiveStream(
                        profile = effectiveProf,
                        selectedMediaUuids = effectiveMediaUuids,
                        loopMode = loopMode,
                        loopCount = loopCount,
                        transitionType = transitionType,
                        transitionDurationSec = transitionDur,
                        recordSimultaneously = recordSimultaneously,
                        recordingFormat = recordingFormat
                    )
                }
            },
            onEndBroadcast = {
                if (telemetry.isLive) viewModel.stopLiveStream()
                if (composerMetrics.isLiveBroadcasting) ecosystem.stopLiveStudioBroadcast()
                enteredLiveRoom = false
            },
            onBackToSetup = {
                enteredLiveRoom = false
            }
        )
        return
    }

    // STAGE 1: CLEAN STREAM SETUP FLOW (Directly transitions into Stage 2 on Go Live)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Calm 2-Step Journey Strip
        StreamJourneyHeader(currentStep = 1)

        // Step 1: Choose Broadcast Type
        StudioPanelCard {
            StudioSectionHeader(
                title = "1. What are you streaming?",
                subtitle = "Set up cleanly here — once you start, you'll go straight into your Live Control Room"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                BroadcastSourceKind.entries.forEach { kind ->
                    val selected = sourceKind == kind
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { sourceKindName = kind.name }
                            .testTag("stream_source_${kind.name.lowercase()}"),
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) ElectricCyan.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 0.75.dp,
                            color = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (kind == BroadcastSourceKind.PLAYLIST_VIDEO) Icons.Default.PlaylistPlay else Icons.Default.Cameraswitch,
                                contentDescription = kind.label,
                                tint = if (selected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = kind.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = kind.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Step 2: Where are you going live? (Destination Profile)
        StudioPanelCard {
            StudioSectionHeader(
                title = "2. Stream destination",
                subtitle = "Facebook Live, YouTube or custom RTMP (stream keys stay encrypted)",
                trailing = {
                    OutlinedButton(
                        onClick = { showProfileDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("add_stream_profile_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add Stream Profile", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }
            )
            if (profiles.isEmpty()) {
                Text(
                    "Add your first destination to get started. You only need your server URL and stream key once.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                profiles.forEach { profile ->
                    val isSelected = profile.id == selectedProfile?.id
                    val maskedKey = SecureCredentialVault.maskSecret(viewModel.repository.decryptStreamKey(profile))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { selectedProfileId = profile.id },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) ElectricCyan.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(
                            width = if (isSelected) 1.25.dp else 0.75.dp,
                            color = if (isSelected) ElectricCyan else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(profile.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${profile.platform} • ${profile.resolution}@${profile.fps}fps • Key: $maskedKey",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { viewModel.deleteStreamProfile(profile.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete profile", tint = BroadcastCrimson)
                            }
                        }
                    }
                }
            }
        }

        // Step 3: Content / Camera Setup
        StudioPanelCard {
            if (sourceKind == BroadcastSourceKind.PLAYLIST_VIDEO) {
                StudioSectionHeader(
                    title = "3. Choose your videos",
                    subtitle = "Pick a playlist or individual clips to broadcast",
                    trailing = {
                        if (onSwitchSubTab != null) {
                            TextButton(onClick = { onSwitchSubTab("playlists") }) {
                                Text("Manage Playlists")
                            }
                        }
                    }
                )
                // Clean 16:9 setup preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF070A10)),
                    contentAlignment = Alignment.Center
                ) {
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap!!.asImageBitmap(),
                            contentDescription = "Selected video preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                            Text(
                                if (effectiveMediaUuids.isEmpty()) "Select a video or playlist below" else "Ready on ${settings.operatingMode.shortLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (playlists.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedPlaylistId == null,
                            onClick = { selectedPlaylistId = null },
                            label = { Text("Pick Videos") }
                        )
                        playlists.forEach { pl ->
                            FilterChip(
                                selected = selectedPlaylistId == pl.id,
                                onClick = { selectedPlaylistId = pl.id },
                                label = { Text(pl.name) }
                            )
                        }
                    }
                }

                if (selectedPlaylistId == null) {
                    if (mediaItems.isEmpty()) {
                        Text(
                            "Your video list is empty. Download videos in the Downloader tab or import videos from Playlists.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SignalAmber
                        )
                    } else {
                        mediaItems.forEach { item ->
                            val available = if (isPcMode) item.isAvailableOnPc else item.isAvailableOnMobile
                            val checked = item.mediaUuid in selectedMediaUuids
                            val sourceLabel = if (item.sourceDevice == "MOBILE_DOWNLOAD") "Downloaded" else item.sourceDevice
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        selectedMediaUuids = if (checked) selectedMediaUuids - item.mediaUuid else selectedMediaUuids + item.mediaUuid
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedMediaUuids = if (it) selectedMediaUuids + item.mediaUuid else selectedMediaUuids - item.mediaUuid
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.displayName, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${item.resolution} • $sourceLabel • ${if (available) "Ready" else "Needs sync"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (available) StudioEmerald else SignalAmber
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "Selected playlist has ${effectiveMediaUuids.size} active video(s) ready to stream.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioEmerald
                    )
                }
            } else {
                // CAMERA / SCREEN LIVE SETUP
                StudioSectionHeader(
                    title = "3. Starting camera & layout",
                    subtitle = "You can switch cameras, layouts and facecam live at any moment after starting",
                    trailing = {
                        if (onSwitchSubTab != null) {
                            TextButton(onClick = { onSwitchSubTab("cameras") }) {
                                Text("Add Cameras")
                            }
                        }
                    }
                )
                val programChannel = channels.firstOrNull { it.channelId == programId }
                val programIsInternal = !isPcMode &&
                    programChannel != null &&
                    (programChannel.sourceType == InputSourceType.INTERNAL_CAMERA ||
                        programChannel.channelId.startsWith("cam_usb_hal_"))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF070A10)),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        programIsInternal && camPermGranted -> {
                            val boundId = programChannel!!.channelId
                            AndroidView(
                                factory = { ctx ->
                                    PreviewView(ctx).apply {
                                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                        scaleType = PreviewView.ScaleType.FILL_CENTER
                                    }
                                },
                                update = { pv ->
                                    ecosystem.bindLocalCameraPreview(lifecycleOwner, pv, boundId)
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        programBmp != null -> {
                            Image(
                                bitmap = programBmp!!.asImageBitmap(),
                                contentDescription = "Starting camera preview",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        else -> {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.Cameraswitch, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(32.dp))
                                Text(
                                    "Live camera compositor ready (${activeScene.layoutType.label})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                if (channels.isNotEmpty()) {
                    Text("Starting Camera", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        channels.forEach { ch ->
                            FilterChip(
                                selected = ch.channelId == programId,
                                onClick = { ecosystem.switchProgramCamera(ch.channelId, scope) },
                                label = { Text(ch.label) }
                            )
                        }
                    }
                }
                Text("Starting Layout", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SceneLayoutType.entries.forEach { layout ->
                        FilterChip(
                            selected = activeScene.layoutType == layout,
                            onClick = { ecosystem.updateActiveSceneLayout(layout, activeScene.transitionMode, scope) },
                            label = { Text(layout.label) }
                        )
                    }
                }
            }
        }

        // Step 4: Quality & Extras (Clean collapsible cards)
        StudioExpandableSection(
            title = "4. Video Quality & Recording",
            subtitle = "$setupResolution • ${setupFps}fps • ${setupBitrateKbps.toInt()} kbps${if (recordSimultaneously) " • Saving copy" else ""}",
            initiallyExpanded = false,
            accentColor = ElectricCyan
        ) {
            Text("Resolution", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("1920x1080" to "1080p Full HD", "1280x720" to "720p HD", "854x480" to "480p Saver").forEach { (res, label) ->
                    FilterChip(
                        selected = setupResolution == res,
                        onClick = { setupResolution = res },
                        label = { Text(label) }
                    )
                }
            }
            Text("Frame Rate", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(24, 30, 60).forEach { fps ->
                    FilterChip(
                        selected = setupFps == fps,
                        onClick = { setupFps = fps },
                        label = { Text("$fps fps") }
                    )
                }
            }
            Text("Video Bitrate: ${setupBitrateKbps.toInt()} kbps", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = setupBitrateKbps,
                onValueChange = { setupBitrateKbps = it },
                valueRange = 1000f..6500f
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Save a copy while streaming", style = MaterialTheme.typography.titleSmall)
                    Text("Records locally without slowing down your stream", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = recordSimultaneously, onCheckedChange = { recordSimultaneously = it })
            }
            if (recordSimultaneously && sourceKind == BroadcastSourceKind.PLAYLIST_VIDEO) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("mp4", "mkv", "flv").forEach { fmt ->
                        FilterChip(
                            selected = recordingFormat == fmt,
                            onClick = { recordingFormat = fmt },
                            label = { Text(fmt.uppercase()) }
                        )
                    }
                }
            }
        }

        if (sourceKind == BroadcastSourceKind.PLAYLIST_VIDEO) {
            StudioExpandableSection(
                title = "Loop & Transitions",
                subtitle = "${loopMode.label} • ${transitionType.label}",
                initiallyExpanded = false,
                accentColor = SignalAmber
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LoopMode.entries.forEach { mode ->
                        FilterChip(
                            selected = loopMode == mode,
                            onClick = { loopMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }
                if (loopMode == LoopMode.LIMITED_COUNT) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Repeat count: $loopCount", style = MaterialTheme.typography.bodyMedium)
                        Slider(
                            value = loopCount.toFloat(),
                            onValueChange = { loopCount = it.toInt().coerceAtLeast(1) },
                            valueRange = 1f..50f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Text("Clip Switch Effect", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransitionType.entries.forEach { tr ->
                        FilterChip(
                            selected = transitionType == tr,
                            onClick = { transitionType = tr },
                            label = { Text(tr.label) }
                        )
                    }
                }
                if (transitionType != TransitionType.DIRECT_CUT) {
                    Text("Effect duration: ${String.format(Locale.US, "%.1fs", transitionDur)}", style = MaterialTheme.typography.labelSmall)
                    Slider(value = transitionDur, onValueChange = { transitionDur = it }, valueRange = 0.3f..4.0f)
                }
            }
        }

        StudioExpandableSection(
            title = "Channel Name & Logo Overlay",
            subtitle = if (watermark.enabled) "Showing \"${watermark.text.ifBlank { "Custom logo" }}\"" else "Optional text or logo badge (also editable live)",
            initiallyExpanded = watermark.enabled,
            accentColor = StudioEmerald
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Show overlay on stream", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = watermark.enabled,
                    onCheckedChange = { enabled -> viewModel.updateWatermark { it.copy(enabled = enabled) } }
                )
            }
            if (watermark.enabled) {
                OutlinedTextField(
                    value = watermark.text,
                    onValueChange = { txt -> viewModel.updateWatermark { it.copy(text = txt) } },
                    label = { Text("Overlay text") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = watermark.logoPathOrUri,
                    onValueChange = { logo -> viewModel.updateWatermark { it.copy(logoPathOrUri = logo) } },
                    label = { Text("Logo file path (optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WatermarkPosition.entries.forEach { pos ->
                        FilterChip(
                            selected = watermark.position == pos,
                            onClick = { viewModel.updateWatermark { it.copy(position = pos) } },
                            label = { Text(pos.label) }
                        )
                    }
                }
                Text("Visibility: ${(watermark.opacity * 100).toInt()}% • Size: ${watermark.sizePercent}%", style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = watermark.opacity,
                    onValueChange = { op -> viewModel.updateWatermark { it.copy(opacity = op) } },
                    valueRange = 0.1f..1.0f
                )
                Slider(
                    value = watermark.sizePercent.toFloat(),
                    onValueChange = { sz -> viewModel.updateWatermark { it.copy(sizePercent = sz.toInt()) } },
                    valueRange = 5f..40f
                )
            }
        }

        // Primary Go Live CTA -> Transitions Straight Into Live Control Room!
        StudioPanelCard(accentBorder = BroadcastCrimson) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = selectedProfile?.name ?: "No destination selected yet",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (sourceKind == BroadcastSourceKind.PLAYLIST_VIDEO) {
                            "${effectiveMediaUuids.size} video(s) • $setupResolution @ ${setupFps}fps"
                        } else {
                            "Live Camera (${activeScene.layoutType.label}) • $setupResolution @ ${setupFps}fps"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusLedBadge(label = settings.operatingMode.shortLabel, color = ElectricCyan)
            }

            Button(
                onClick = {
                    val prof = selectedProfile
                    if (prof == null) {
                        showProfileDialog = true
                        return@Button
                    }
                    val effectiveProf = prof.copy(
                        resolution = setupResolution,
                        fps = setupFps,
                        videoBitrateKbps = setupBitrateKbps.toInt()
                    )
                    if (sourceKind == BroadcastSourceKind.CAMERA_STUDIO) {
                        val rawKey = viewModel.repository.decryptStreamKey(prof)
                        ecosystem.startLiveStudioBroadcast(
                            scope = scope,
                            serverUrl = effectiveProf.serverUrl,
                            streamKey = rawKey,
                            resolution = effectiveProf.resolution,
                            fps = effectiveProf.fps,
                            videoBitrateKbps = effectiveProf.videoBitrateKbps,
                            audioBitrateKbps = effectiveProf.audioBitrateKbps,
                            recordLocally = recordSimultaneously
                        )
                        enteredLiveRoom = true
                    } else {
                        viewModel.startLiveStream(
                            profile = effectiveProf,
                            selectedMediaUuids = effectiveMediaUuids,
                            loopMode = loopMode,
                            loopCount = loopCount,
                            transitionType = transitionType,
                            transitionDurationSec = transitionDur,
                            recordSimultaneously = recordSimultaneously,
                            recordingFormat = recordingFormat
                        )
                        if (effectiveMediaUuids.isNotEmpty()) {
                            enteredLiveRoom = true
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("stream_start_button")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Go Live")
                Spacer(Modifier.width(8.dp))
                Text("Go Live & Open Control Room", style = MaterialTheme.typography.titleSmall)
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showProfileDialog) {
        StreamProfileDialog(
            onDismiss = { showProfileDialog = false },
            onSave = { name, platform, url, key, res, fps, vBitrate, aBitrate, enc ->
                viewModel.saveStreamProfile(
                    name = name,
                    platform = platform.name,
                    serverUrl = url,
                    rawStreamKey = key,
                    resolution = res,
                    fps = fps,
                    videoBitrateKbps = vBitrate,
                    audioBitrateKbps = aBitrate,
                    encoderPreference = enc.name
                )
                showProfileDialog = false
            }
        )
    }
}

@Composable
private fun StreamJourneyHeader(currentStep: Int) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StepPill(number = "1", title = "Stream Setup", active = currentStep == 1, accent = ElectricCyan)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
            )
            StepPill(number = "2", title = "Live Control Room", active = currentStep == 2, accent = BroadcastCrimson)
        }
    }
}

@Composable
private fun StepPill(number: String, title: String, active: Boolean, accent: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (active) accent else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (active) Color(0xFF0A0D14) else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamProfileDialog(
    onDismiss: () -> Unit,
    onSave: (String, StreamPlatform, String, String, String, Int, Int, Int, EncoderPreference) -> Unit
) {
    var name by remember { mutableStateOf("Facebook Live Primary") }
    var platform by remember { mutableStateOf(StreamPlatform.FACEBOOK_LIVE) }
    var serverUrl by remember { mutableStateOf(StreamPlatform.FACEBOOK_LIVE.defaultServerUrl) }
    var streamKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var resolution by remember { mutableStateOf("1280x720") }
    var fps by remember { mutableStateOf("30") }
    var vBitrate by remember { mutableStateOf("3500") }
    var aBitrate by remember { mutableStateOf("128") }
    var encoderPref by remember { mutableStateOf(EncoderPreference.AUTOMATIC) }

    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Streaming Destination") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StreamPlatform.entries.forEach { p ->
                        FilterChip(
                            selected = platform == p,
                            onClick = {
                                platform = p
                                serverUrl = p.defaultServerUrl
                                errorText = null
                            },
                            label = { Text(p.label) }
                        )
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it; errorText = null }, label = { Text("Profile Name") }, singleLine = true)
                OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it; errorText = null }, label = { Text("RTMP / RTMPS Server URL") }, singleLine = true)
                OutlinedTextField(
                    value = streamKey,
                    onValueChange = { streamKey = it; errorText = null },
                    label = { Text("Stream Key (Encrypted at rest)") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                    }
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("1920x1080", "1280x720", "854x480").forEach { res ->
                        FilterChip(selected = resolution == res, onClick = { resolution = res }, label = { Text(res) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = fps, onValueChange = { fps = it.filter(Char::isDigit) }, label = { Text("FPS") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = vBitrate, onValueChange = { vBitrate = it.filter(Char::isDigit) }, label = { Text("Video kbps") }, modifier = Modifier.weight(1.3f))
                    OutlinedTextField(value = aBitrate, onValueChange = { aBitrate = it.filter(Char::isDigit) }, label = { Text("Audio kbps") }, modifier = Modifier.weight(1.2f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EncoderPreference.entries.forEach { enc ->
                        FilterChip(selected = encoderPref == enc, onClick = { encoderPref = enc }, label = { Text(enc.label) })
                    }
                }
                if (errorText != null) {
                    Text(errorText!!, style = MaterialTheme.typography.bodySmall, color = BroadcastCrimson)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedUrl = serverUrl.trim()
                    val trimmedKey = streamKey.trim()
                    when {
                        !com.example.security.InputValidator.isValidRtmpUrl(trimmedUrl) ->
                            errorText = "Enter a valid rtmp:// or rtmps:// server URL."
                        trimmedKey.isBlank() ->
                            errorText = "Stream Key is required to start live streaming."
                        else -> onSave(
                            name, platform, trimmedUrl, trimmedKey, resolution,
                            fps.toIntOrNull() ?: 30,
                            vBitrate.toIntOrNull() ?: 3500,
                            aBitrate.toIntOrNull() ?: 128,
                            encoderPref
                        )
                    }
                },
                modifier = Modifier.testTag("save_stream_profile_confirm")
            ) { Text("Save Destination") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
