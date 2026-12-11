package com.example.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecosystem.NoiseSuppressionLevel
import com.example.model.AudioRoutingMode
import com.example.model.MicSource
import com.example.model.OperatingMode
import com.example.ui.components.AudioVuMeterBar
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioExpandableSection
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioMixerScreen(viewModel: StudioViewModel) {
    val ecosystem = viewModel.ecosystem
    val scope = rememberCoroutineScope()
    val mixer by viewModel.audioMixer.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pcStatus by viewModel.pcStatus.collectAsStateWithLifecycle()
    val headphoneStatus by ecosystem.headphoneStatus.collectAsStateWithLifecycle()
    val micDsp by ecosystem.micDspConfig.collectAsStateWithLifecycle()
    val proChannels by ecosystem.proAudioChannels.collectAsStateWithLifecycle()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onMicPermissionResult(granted)
        if (granted) viewModel.toggleLiveMicCapture()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Sound Focus Presets
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.45f)) {
            StudioSectionHeader(
                title = "Sound Focus",
                subtitle = "Choose what your audience hears during your stream"
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AudioRoutingMode.entries.forEach { mode ->
                    FilterChip(
                        selected = mixer.routingMode == mode,
                        onClick = { viewModel.setAudioRoutingMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }
        }

        // Friendly Headphone-Only Listen Guard
        StudioPanelCard(
            accentBorder = if (headphoneStatus.monitoringActuallyActive) StudioEmerald else SignalAmber.copy(alpha = 0.5f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Headphones, contentDescription = "Headphone Monitor", tint = ElectricCyan)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Listen in Headphones", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (headphoneStatus.connected) "${headphoneStatus.deviceName} connected"
                            else "Plug in wired, USB-C, or Bluetooth headphones",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (headphoneStatus.connected) StudioEmerald else SignalAmber
                        )
                    }
                }
                Switch(
                    checked = headphoneStatus.monitoringEnabled,
                    onCheckedChange = { enabled -> ecosystem.toggleHeadphoneMonitoring(enabled) },
                    modifier = Modifier.testTag("headphone_monitor_switch")
                )
            }
            if (!headphoneStatus.blockedReason.isNullOrBlank()) {
                Text(
                    text = headphoneStatus.blockedReason!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = SignalAmber
                )
            }
            if (headphoneStatus.connected) {
                Text(
                    "Headphone volume: ${(headphoneStatus.monitorVolume * 100).toInt()}% (phone speakers stay muted to prevent echo)",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = headphoneStatus.monitorVolume,
                    onValueChange = { ecosystem.headphoneMonitor.setMonitorVolume(it) },
                    valueRange = 0f..1.4f
                )
            }
        }

        // Video & Game Audio
        StudioPanelCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Video & Game Sound", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Clean original audio without voice filtering",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusLedBadge(
                    label = if (mixer.videoAudioEnabled && !mixer.videoMuted) "On" else "Muted",
                    color = if (mixer.videoAudioEnabled && !mixer.videoMuted) StudioEmerald else BroadcastCrimson
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { viewModel.updateAudioMixerState { it.copy(videoAudioEnabled = !it.videoAudioEnabled) } },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("video_audio_power")
                ) {
                    Text(if (mixer.videoAudioEnabled) "Turn Off" else "Turn On")
                }
                Button(
                    onClick = { viewModel.updateAudioMixerState { it.copy(videoMuted = !it.videoMuted) } },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (mixer.videoMuted) BroadcastCrimson else MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("video_audio_mute")
                ) {
                    Icon(if (mixer.videoMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (mixer.videoMuted) "Unmute" else "Mute")
                }
            }

            Text("Volume: ${(mixer.videoVolume * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            Slider(
                value = mixer.videoVolume,
                onValueChange = { v -> viewModel.updateAudioMixerState { it.copy(videoVolume = v) } },
                valueRange = 0f..2f
            )

            StudioExpandableSection(
                title = "Fine-tune Video Gain & Monitor",
                subtitle = String.format(Locale.US, "Boost %+.1f dB", mixer.videoGainDb),
                initiallyExpanded = false,
                accentColor = ElectricCyan
            ) {
                Text(
                    String.format(Locale.US, "Extra Boost: %+.1f dB", mixer.videoGainDb),
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = mixer.videoGainDb,
                    onValueChange = { g -> viewModel.updateAudioMixerState { it.copy(videoGainDb = g) } },
                    valueRange = -12f..18f
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Hear video sound in headphones", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = mixer.videoMonitorEnabled,
                        onCheckedChange = { m ->
                            viewModel.updateAudioMixerState { it.copy(videoMonitorEnabled = m) }
                            if (m) ecosystem.toggleHeadphoneMonitoring(true)
                        }
                    )
                }
            }
        }

        // Microphone Controls
        StudioPanelCard(accentBorder = if (mixer.micEnabled) BroadcastCrimson else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Your Microphone", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Live voice capture with background noise removal",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusLedBadge(
                    label = when {
                        mixer.micClipping -> "Too loud"
                        mixer.micEnabled && mixer.micTransportConnected -> "Live to PC"
                        mixer.micEnabled -> "Live"
                        else -> "Standby"
                    },
                    color = when {
                        mixer.micClipping -> BroadcastCrimson
                        mixer.micEnabled -> StudioEmerald
                        else -> SignalAmber
                    }
                )
            }

            AudioVuMeterBar(levelDb = mixer.micLevelDb, clipping = mixer.micClipping)

            Text("Mic Input", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MicSource.entries.forEach { src ->
                    FilterChip(
                        selected = mixer.micSource == src,
                        onClick = { viewModel.updateAudioMixerState { it.copy(micSource = src) } },
                        label = { Text(src.label) }
                    )
                }
            }

            if (settings.operatingMode == OperatingMode.MOBILE_PLUS_PC) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Send phone mic to PC", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (pcStatus.connected) "Low-latency wireless voice link active"
                            else "Connect to your PC Server to stream your phone mic",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = mixer.transmitPhoneMicToPc,
                        onCheckedChange = { tx -> viewModel.updateAudioMixerState { it.copy(transmitPhoneMicToPc = tx) } }
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        if (!mixer.micPermissionGranted) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleLiveMicCapture()
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (mixer.micEnabled) BroadcastCrimson else StudioEmerald
                    ),
                    modifier = Modifier.weight(1.25f).height(50.dp).testTag("mic_live_capture_button")
                ) {
                    Icon(if (mixer.micEnabled) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = "Toggle Mic Capture")
                    Spacer(Modifier.width(8.dp))
                    Text(if (mixer.micEnabled) "Turn Off Mic" else "Turn On Mic")
                }

                OutlinedButton(
                    onClick = { viewModel.updateAudioMixerState { it.copy(micMuted = !it.micMuted) } },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(0.75f).height(50.dp).testTag("mic_mute_button")
                ) {
                    Text(if (mixer.micMuted) "Unmute" else "Mute")
                }
            }

            Text("Mic Volume: ${(mixer.micVolume * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            Slider(
                value = mixer.micVolume,
                onValueChange = { v -> viewModel.updateAudioMixerState { it.copy(micVolume = v) } },
                valueRange = 0f..2f
            )

            Text(
                String.format(Locale.US, "Mic Boost: %+.1f dB", mixer.micGainDb),
                style = MaterialTheme.typography.labelLarge
            )
            Slider(
                value = mixer.micGainDb,
                onValueChange = { g -> viewModel.updateAudioMixerState { it.copy(micGainDb = g) } },
                valueRange = -12f..18f
            )
        }

        // Clean Voice Clarity Card (Simple presets + expandable advanced DSP)
        StudioPanelCard(accentBorder = if (micDsp.noiseSuppressionEnabled) StudioEmerald.copy(alpha = 0.5f) else null) {
            StudioSectionHeader(
                title = "Voice Clarity & Noise Removal",
                subtitle = "Removes fan & room noise from your mic while keeping game & video audio untouched",
                trailing = {
                    Switch(
                        checked = micDsp.noiseSuppressionEnabled,
                        onCheckedChange = { on -> ecosystem.updateMicDsp(scope) { it.copy(noiseSuppressionEnabled = on) } },
                        modifier = Modifier.testTag("mic_ns_toggle")
                    )
                }
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NoiseSuppressionLevel.entries.forEach { lvl ->
                    val friendlyName = when (lvl) {
                        NoiseSuppressionLevel.LOW -> "Gentle"
                        NoiseSuppressionLevel.MODERATE -> "Balanced"
                        NoiseSuppressionLevel.HIGH -> "Clear"
                        NoiseSuppressionLevel.STUDIO_MAX -> "Studio Quiet"
                    }
                    FilterChip(
                        selected = micDsp.level == lvl,
                        onClick = { ecosystem.proAudioMixer.setNoiseSuppressionLevel(lvl) },
                        label = { Text(friendlyName) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-lower background audio when speaking", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Gently dips game & video sound so your voice stands out",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = micDsp.audioDuckingEnabled,
                    onCheckedChange = { on -> ecosystem.updateMicDsp(scope) { it.copy(audioDuckingEnabled = on) } },
                    modifier = Modifier.testTag("audio_ducking_toggle")
                )
            }

            StudioExpandableSection(
                title = "Advanced Voice Tuning",
                subtitle = "High-pass filter, noise gate threshold & hardware details",
                initiallyExpanded = false,
                accentColor = StudioEmerald
            ) {
                Text(
                    "Device audio engine: Noise Suppression ${if (micDsp.hardwareNsActive) "Hardware" else "Software"} • Echo Cancel ${if (micDsp.hardwareAecActive) "On" else "Off"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Reduce low rumble (${micDsp.highPassCutoffHz.toInt()} Hz)", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = micDsp.voiceClarityHighPassEnabled,
                        onCheckedChange = { on -> ecosystem.updateMicDsp(scope) { it.copy(voiceClarityHighPassEnabled = on) } }
                    )
                }
                Text(
                    String.format(Locale.US, "Background Cutoff Threshold: %.0f dB", micDsp.noiseGateThresholdDb),
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = micDsp.noiseGateThresholdDb,
                    onValueChange = { th -> ecosystem.updateMicDsp(scope) { it.copy(noiseGateThresholdDb = th) } },
                    valueRange = -60f..-20f
                )
            }
        }

        // Collapsible Pro 8-Channel Studio Matrix
        val activeChannelsCount = proChannels.count { it.enabled && !it.muted }
        StudioExpandableSection(
            title = "All 8 Audio Channels",
            subtitle = "$activeChannelsCount active • Individual volume, mute & output routing",
            initiallyExpanded = false,
            accentColor = ElectricCyan,
            trailingBadge = "$activeChannelsCount live"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                proChannels.forEach { ch ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ch.label, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${ch.statusNote} • ${if (ch.noiseSuppressionApplied) "Voice Clarity On" else "Natural Sound"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (ch.noiseSuppressionApplied) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(muted = !it.muted) } },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text(if (ch.muted) "Unmute" else "Mute")
                                }
                            }
                            AudioVuMeterBar(levelDb = ch.levelDb, clipping = ch.clipping)
                            Slider(
                                value = ch.volume,
                                onValueChange = { v -> ecosystem.updateProChannel(ch.channelId, scope) { it.copy(volume = v) } },
                                valueRange = 0f..2f
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = ch.enabled,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(enabled = !it.enabled) } },
                                    label = { Text(if (ch.enabled) "Active" else "Off") }
                                )
                                FilterChip(
                                    selected = ch.routeToBroadcast,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(routeToBroadcast = !it.routeToBroadcast) } },
                                    label = { Text("Stream") }
                                )
                                FilterChip(
                                    selected = ch.routeToMonitor,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(routeToMonitor = !it.routeToMonitor) } },
                                    label = { Text("Headphones") }
                                )
                                FilterChip(
                                    selected = ch.routeToRecording,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(routeToRecording = !it.routeToRecording) } },
                                    label = { Text("Save MP4") }
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
