package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.OperatingMode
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
fun ConverterScreen(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val mediaItems by viewModel.mediaItems.collectAsStateWithLifecycle()
    val presets by viewModel.conversionPresets.collectAsStateWithLifecycle()

    var selectedUuids by remember { mutableStateOf(setOf<String>()) }
    var outputFormat by remember { mutableStateOf("mp4") }
    var resolution by remember { mutableStateOf("1280x720") }
    var bitrate by remember { mutableStateOf("2500") }
    var codec by remember { mutableStateOf("libx264") }
    var extractAudio by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "Batch Video Converter",
                subtitle = when (settings.operatingMode) {
                    OperatingMode.MOBILE_ONLY -> "Powered by FFmpeg on Android + Termux"
                    OperatingMode.BUILT_IN_ANDROID -> "Powered by Android Built-in Media3 Transformer & MediaCodec"
                    OperatingMode.MOBILE_PLUS_PC -> "Powered by FFmpeg on PC Server"
                }
            )

            Text("Saved Presets", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                presets.forEach { preset ->
                    FilterChip(
                        selected = outputFormat == preset.outputFormat && resolution == preset.resolution && extractAudio == preset.extractAudioOnly,
                        onClick = {
                            outputFormat = preset.outputFormat
                            resolution = preset.resolution
                            bitrate = preset.bitrateKbps.toString()
                            codec = preset.codec
                            extractAudio = preset.extractAudioOnly
                        },
                        label = { Text(preset.name) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete preset",
                                modifier = Modifier.size(15.dp).clickable { viewModel.deleteConversionPreset(preset.id) }
                            )
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Extract Audio Only", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = extractAudio,
                    onCheckedChange = {
                        extractAudio = it
                        if (it) {
                            outputFormat = "mp3"
                            codec = "libmp3lame"
                            bitrate = "192"
                        } else {
                            outputFormat = "mp4"
                            codec = "libx264"
                            bitrate = "2500"
                        }
                    }
                )
            }

            Text("Output Format", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val fmts = if (extractAudio) listOf("mp3", "aac", "m4a", "wav") else listOf("mp4", "mkv", "flv", "webm")
                fmts.forEach { f ->
                    FilterChip(selected = outputFormat == f, onClick = { outputFormat = f }, label = { Text(f.uppercase()) })
                }
            }

            if (!extractAudio) {
                Text("Target Resolution", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("source", "1920x1080", "1280x720", "854x480").forEach { res ->
                        FilterChip(selected = resolution == res, onClick = { resolution = res }, label = { Text(res) })
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = bitrate,
                    onValueChange = { bitrate = it.filter(Char::isDigit) },
                    label = { Text("Bitrate (kbps)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = codec,
                    onValueChange = { codec = it },
                    label = { Text("Codec") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Save New Preset Name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        viewModel.saveConversionPreset(
                            presetName, outputFormat, resolution,
                            bitrate.toIntOrNull() ?: 2500, codec, extractAudio
                        )
                        presetName = ""
                    },
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.Save, contentDescription = "Save preset")
                }
            }
        }

        StudioPanelCard {
            StudioSectionHeader(
                title = "Select Source Videos (${selectedUuids.size})",
                subtitle = "Queue multiple files for batch FFmpeg conversion"
            )
            if (mediaItems.isEmpty()) {
                Text("Import videos in the Playlists tab first.", style = MaterialTheme.typography.bodySmall, color = SignalAmber)
            } else {
                mediaItems.forEach { item ->
                    val checked = item.mediaUuid in selectedUuids
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedUuids = if (checked) selectedUuids - item.mediaUuid else selectedUuids + item.mediaUuid
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = {
                                selectedUuids = if (it) selectedUuids + item.mediaUuid else selectedUuids - item.mediaUuid
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text("${item.resolution} • ${formatBytes(item.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val chosen = mediaItems.filter { it.mediaUuid in selectedUuids }
                    viewModel.startBatchConversion(
                        mediaList = chosen,
                        outputFormat = outputFormat,
                        resolution = resolution,
                        bitrateKbps = bitrate.toIntOrNull() ?: 2500,
                        codec = codec,
                        extractAudioOnly = extractAudio
                    )
                },
                enabled = selectedUuids.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("converter_start_batch")
            ) {
                Icon(Icons.Default.Transform, contentDescription = "Start Batch Conversion")
                Spacer(Modifier.width(6.dp))
                Text("Start Batch Conversion (${selectedUuids.size})")
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecordingScreen(viewModel: StudioViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val mediaItems by viewModel.mediaItems.collectAsStateWithLifecycle()
    val recordingHistory by viewModel.recordingHistory.collectAsStateWithLifecycle()
    val mobileTelemetry by viewModel.mobileTelemetry.collectAsStateWithLifecycle()
    val builtInTelemetry by viewModel.builtInTelemetry.collectAsStateWithLifecycle()
    val pcTelemetry by viewModel.pcTelemetry.collectAsStateWithLifecycle()

    val telemetry = when (settings.operatingMode) {
        OperatingMode.MOBILE_ONLY -> mobileTelemetry
        OperatingMode.BUILT_IN_ANDROID -> builtInTelemetry
        OperatingMode.MOBILE_PLUS_PC -> pcTelemetry
    }

    var selectedFormat by remember { mutableStateOf("mp4") }
    var selectedMediaUuid by remember(mediaItems) { mutableStateOf(mediaItems.firstOrNull()?.mediaUuid) }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.updateSettings { it.copy(outputFolderUri = uri.toString()) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        StudioPanelCard(accentBorder = if (telemetry.isRecording) BroadcastCrimson else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Stream & Media Recorder", style = MaterialTheme.typography.titleLarge)
                StatusLedBadge(
                    label = if (telemetry.isRecording) "REC ACTIVE" else "STANDBY",
                    color = if (telemetry.isRecording) BroadcastCrimson else StudioEmerald
                )
            }
            Text(
                "Simultaneous streaming + recording is also available in Live Stream using FFmpeg's single-encode tee muxer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text("Recording Format", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("mp4", "mkv", "flv").forEach { fmt ->
                    FilterChip(selected = selectedFormat == fmt, onClick = { selectedFormat = fmt }, label = { Text(fmt.uppercase()) })
                }
            }

            OutlinedButton(
                onClick = { folderPicker.launch(null) },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Select Recording Folder", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (settings.outputFolderUri.isBlank()) "Select Output Folder (SAF)"
                    else "Output Folder Configured"
                )
            }

            if (mediaItems.isNotEmpty()) {
                Text("Source Media", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    mediaItems.take(8).forEach { m ->
                        FilterChip(
                            selected = selectedMediaUuid == m.mediaUuid,
                            onClick = { selectedMediaUuid = m.mediaUuid },
                            label = { Text(m.displayName.take(20)) }
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val media = mediaItems.firstOrNull { it.mediaUuid == selectedMediaUuid }
                        viewModel.startStandaloneRecording(media, selectedFormat)
                    },
                    enabled = !telemetry.isRecording,
                    colors = ButtonDefaults.buttonColors(containerColor = BroadcastCrimson),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("recording_start_button")
                ) {
                    Icon(Icons.Default.FiberManualRecord, contentDescription = "Start Recording")
                    Spacer(Modifier.width(6.dp))
                    Text("Start Recording")
                }
                OutlinedButton(
                    onClick = { viewModel.stopStandaloneRecording() },
                    enabled = telemetry.isRecording,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("recording_stop_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop Recording")
                    Spacer(Modifier.width(6.dp))
                    Text("Stop")
                }
            }
        }

        StudioPanelCard {
            StudioSectionHeader(title = "Recording History", subtitle = "${recordingHistory.size} recording(s)")
            if (recordingHistory.isEmpty()) {
                Text("No recordings saved yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                recordingHistory.forEach { rec ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(rec.fileName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${rec.format.uppercase()} • ${rec.engineDevice} • ${formatDuration(rec.durationSeconds)} • ${formatBytes(rec.fileSizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan
                            )
                            Text(rec.outputPath, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
