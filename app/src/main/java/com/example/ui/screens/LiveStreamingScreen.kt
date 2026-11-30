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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.StreamProfileEntity
import com.example.model.EncoderPreference
import com.example.model.LoopMode
import com.example.model.OperatingMode
import com.example.model.StreamPlatform
import com.example.model.TransitionType
import com.example.model.WatermarkPosition
import com.example.security.SecureCredentialVault
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.TelemetryMetricTile
import com.example.ui.components.formatDuration
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveStreamingScreen(viewModel: StudioViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val profiles by viewModel.streamProfiles.collectAsStateWithLifecycle()
    val mediaItems by viewModel.mediaItems.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistEntries by viewModel.playlistEntries.collectAsStateWithLifecycle()
    val watermark by viewModel.watermark.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()

    val isPcMode = settings.operatingMode == OperatingMode.MOBILE_PLUS_PC
    val telemetry = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileTelemetry
        OperatingMode.BUILT_IN_ANDROID -> builtInTelemetry
        OperatingMode.MOBILE_PLUS_PC -> pcTelemetry
    }

    var selectedProfileId by remember { mutableStateOf<Long?>(null) }
    var selectedPlaylistId by remember { mutableStateOf<Long?>(null) }
    var selectedMediaUuids by remember { mutableStateOf(setOf<String>()) }
    var loopMode by remember { mutableStateOf(LoopMode.INFINITE) }
    var loopCount by remember { mutableIntStateOf(3) }
    var transitionType by remember { mutableStateOf(TransitionType.DIRECT_CUT) }
    var transitionDur by remember { mutableFloatStateOf(1.0f) }
    var recordSimultaneously by remember { mutableStateOf(false) }
    var recordingFormat by remember { mutableStateOf("mp4") }
    var showProfileDialog by remember { mutableStateOf(false) }

    val selectedProfile = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.firstOrNull()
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Real Video Preview & Broadcast Monitor
        StudioPanelCard(accentBorder = if (telemetry.isLive) BroadcastCrimson else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Broadcast Monitor", style = MaterialTheme.typography.titleLarge)
                StatusLedBadge(
                    label = if (telemetry.isLive) "LIVE • ${formatDuration(telemetry.durationSeconds)}" else telemetry.connectionStatus,
                    color = if (telemetry.isLive) BroadcastCrimson else ElectricCyan
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF06090F)),
                contentAlignment = Alignment.Center
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap!!.asImageBitmap(),
                        contentDescription = "Selected video preview frame",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                        Text(
                            if (effectiveMediaUuids.isEmpty()) "Select a video or playlist below" else "Preview ready on ${settings.operatingMode.shortLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (watermark.enabled && watermark.text.isNotBlank()) {
                    Text(
                        text = watermark.text,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = watermark.opacity),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricTile("Res", telemetry.outputResolution, ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("FPS", String.format(Locale.US, "%.1f", telemetry.outputFps), ElectricCyan, Modifier.weight(1f))
                TelemetryMetricTile("Bitrate", String.format(Locale.US, "%.0f k", telemetry.currentBitrateKbps), SignalAmber, Modifier.weight(1f))
                TelemetryMetricTile("Speed", telemetry.encodingSpeed, StudioEmerald, Modifier.weight(1f))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        if (selectedProfile == null) {
                            showProfileDialog = true
                        } else {
                            viewModel.startLiveStream(
                                profile = selectedProfile,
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
                    enabled = !telemetry.isLive,
                    colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                    modifier = Modifier.weight(1.2f).height(48.dp).testTag("stream_start_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Start Stream")
                    Spacer(Modifier.width(4.dp))
                    Text("Start Stream")
                }

                OutlinedButton(
                    onClick = { viewModel.stopLiveStream() },
                    enabled = telemetry.isLive,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("stream_stop_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop Stream")
                    Spacer(Modifier.width(4.dp))
                    Text("Stop")
                }

                OutlinedButton(
                    onClick = {
                        selectedProfile?.let { prof ->
                            viewModel.restartLiveStream(
                                prof, effectiveMediaUuids, loopMode, loopCount,
                                transitionType, transitionDur, recordSimultaneously, recordingFormat
                            )
                        }
                    },
                    enabled = telemetry.isLive && selectedProfile != null,
                    modifier = Modifier.height(48.dp).testTag("stream_restart_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Restart Stream")
                }
            }
        }

        // Streaming Destination Profiles (Encrypted Key Vault)
        StudioPanelCard {
            StudioSectionHeader(
                title = "Streaming Profiles",
                subtitle = "Facebook Live, Custom RTMP & RTMPS (keys AES-256 encrypted)",
                trailing = {
                    OutlinedButton(
                        onClick = { showProfileDialog = true },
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
                    "No streaming profiles saved yet. Add a Facebook Live or Custom RTMP/RTMPS destination.",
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
                            .clickable { selectedProfileId = profile.id },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) ElectricCyan.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, if (isSelected) ElectricCyan else MaterialTheme.colorScheme.outline)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(profile.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${profile.platform} • ${profile.resolution}@${profile.fps}fps • ${profile.videoBitrateKbps}kbps • Key: $maskedKey",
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

        // Media & Playlist Source Selection
        StudioPanelCard {
            StudioSectionHeader(
                title = "Video Input Source",
                subtitle = "Choose a Playlist or select individual videos from your library"
            )
            if (playlists.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedPlaylistId == null,
                        onClick = { selectedPlaylistId = null },
                        label = { Text("Manual Videos") }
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
                        "No videos in library yet. Download a video in Downloader or import videos in the Playlists tab.",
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
                                .clickable {
                                    selectedMediaUuids = if (checked) selectedMediaUuids - item.mediaUuid else selectedMediaUuids + item.mediaUuid
                                },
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
                                    "${item.resolution} • $sourceLabel • ${if (available) "Ready on ${settings.operatingMode.shortLabel}" else "Transfer needed"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (available) StudioEmerald else SignalAmber
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    "Active playlist contains ${effectiveMediaUuids.size} enabled video(s).",
                    style = MaterialTheme.typography.bodySmall,
                    color = ElectricCyan
                )
            }
        }

        // Advanced Video Loop & Seamless Transition Engine
        StudioPanelCard {
            StudioSectionHeader(
                title = "Continuous Loop Engine",
                subtitle = "Maintains one persistent RTMP session across loops without disconnecting"
            )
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
                    Text("Repeat Count: $loopCount", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = loopCount.toFloat(),
                        onValueChange = { loopCount = it.toInt().coerceAtLeast(1) },
                        valueRange = 1f..50f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Text("Transition Mode", style = MaterialTheme.typography.labelLarge)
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
                Text("Transition Duration: ${String.format(Locale.US, "%.1fs", transitionDur)}", style = MaterialTheme.typography.labelSmall)
                Slider(value = transitionDur, onValueChange = { transitionDur = it }, valueRange = 0.3f..4.0f)
            }

            // Simultaneous Recording (-f tee)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Simultaneous Stream Recording", style = MaterialTheme.typography.titleSmall)
                    Text("Uses FFmpeg tee muxer (single encoding pass)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = recordSimultaneously, onCheckedChange = { recordSimultaneously = it })
            }
            if (recordSimultaneously) {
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

        // Logo & Text Watermark Overlay Controls
        StudioPanelCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Logo & Text Watermark Overlay", style = MaterialTheme.typography.titleLarge)
                    Text("Applied live via FFmpeg filters without altering source files", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = watermark.enabled,
                    onCheckedChange = { enabled -> viewModel.updateWatermark { it.copy(enabled = enabled) } }
                )
            }
            if (watermark.enabled) {
                OutlinedTextField(
                    value = watermark.text,
                    onValueChange = { txt -> viewModel.updateWatermark { it.copy(text = txt) } },
                    label = { Text("Watermark Text") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = watermark.logoPathOrUri,
                    onValueChange = { logo -> viewModel.updateWatermark { it.copy(logoPathOrUri = logo) } },
                    label = { Text("Logo Image Path (on active engine, optional)") },
                    singleLine = true,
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
                Text("Opacity: ${(watermark.opacity * 100).toInt()}% • Size: ${watermark.sizePercent}%", style = MaterialTheme.typography.labelSmall)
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
        title = { Text("New Streaming Profile") },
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
            ) { Text("Save Profile") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
