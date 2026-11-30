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
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Master Routing Presets
        StudioPanelCard(accentBorder = ElectricCyan.copy(alpha = 0.5f)) {
            StudioSectionHeader(
                title = "Master Audio Routing",
                subtitle = "Independent FFmpeg & DSP amix pipeline for Video, Game, and Microphone channels"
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

        // Headphone-Only Local Monitoring Safety Guard
        StudioPanelCard(
            accentBorder = if (headphoneStatus.monitoringActuallyActive) StudioEmerald else SignalAmber.copy(alpha = 0.6f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Headphones, contentDescription = "Headphone Monitor", tint = ElectricCyan)
                    Column {
                        Text("Headphone-Only Local Monitor", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${headphoneStatus.outputType.label} • ${headphoneStatus.deviceName}",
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
                    "Monitor Volume: ${(headphoneStatus.monitorVolume * 100).toInt()}% (Speaker output strictly disabled)",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = headphoneStatus.monitorVolume,
                    onValueChange = { ecosystem.headphoneMonitor.setMonitorVolume(it) },
                    valueRange = 0f..1.4f
                )
            }
        }

        // Channel 1: Video Audio
        StudioPanelCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Channel 1 • Video Audio", style = MaterialTheme.typography.titleLarge)
                StatusLedBadge(
                    label = if (mixer.videoAudioEnabled && !mixer.videoMuted) "ACTIVE" else "MUTED",
                    color = if (mixer.videoAudioEnabled && !mixer.videoMuted) StudioEmerald else BroadcastCrimson
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { viewModel.updateAudioMixerState { it.copy(videoAudioEnabled = !it.videoAudioEnabled) } },
                    modifier = Modifier.weight(1f).height(48.dp).testTag("video_audio_power")
                ) {
                    Text(if (mixer.videoAudioEnabled) "Audio ON" else "Audio OFF")
                }
                Button(
                    onClick = { viewModel.updateAudioMixerState { it.copy(videoMuted = !it.videoMuted) } },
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

            Text(
                String.format(Locale.US, "Pre-Mix Gain: %+.1f dB", mixer.videoGainDb),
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
                Text("Audio Monitoring (Headphones Only)", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = mixer.videoMonitorEnabled,
                    onCheckedChange = { m ->
                        viewModel.updateAudioMixerState { it.copy(videoMonitorEnabled = m) }
                        if (m) ecosystem.toggleHeadphoneMonitoring(true)
                    }
                )
            }
        }

        // Channel 2: Microphone Audio (Real AudioRecord Capture + DSP + PC WebSocket Transport)
        StudioPanelCard(accentBorder = if (mixer.micEnabled) BroadcastCrimson else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Channel 2 • Microphone", style = MaterialTheme.typography.titleLarge)
                StatusLedBadge(
                    label = when {
                        mixer.micClipping -> "CLIPPING"
                        mixer.micEnabled && mixer.micTransportConnected -> "LIVE -> PC"
                        mixer.micEnabled -> "CAPTURING"
                        else -> "STANDBY"
                    },
                    color = when {
                        mixer.micClipping -> BroadcastCrimson
                        mixer.micEnabled -> StudioEmerald
                        else -> SignalAmber
                    }
                )
            }

            AudioVuMeterBar(levelDb = mixer.micLevelDb, clipping = mixer.micClipping)

            Text("Microphone Source", style = MaterialTheme.typography.labelLarge)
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
                        Text("Transmit Phone Mic to PC", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (pcStatus.connected) "Streams 48kHz PCM over authenticated WebSocket (/ws/audio/mic)"
                            else "Connect to PC Server to enable low-latency LAN mic transport",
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
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (mixer.micEnabled) BroadcastCrimson else StudioEmerald
                    ),
                    modifier = Modifier.weight(1.2f).height(48.dp).testTag("mic_live_capture_button")
                ) {
                    Icon(if (mixer.micEnabled) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = "Toggle Mic Capture")
                    Spacer(Modifier.width(6.dp))
                    Text(if (mixer.micEnabled) "Stop Mic Capture" else "Start Live Mic")
                }

                OutlinedButton(
                    onClick = { viewModel.updateAudioMixerState { it.copy(micMuted = !it.micMuted) } },
                    modifier = Modifier.weight(0.8f).height(48.dp).testTag("mic_mute_button")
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
                String.format(Locale.US, "Mic Gain: %+.1f dB", mixer.micGainDb),
                style = MaterialTheme.typography.labelLarge
            )
            Slider(
                value = mixer.micGainDb,
                onValueChange = { g -> viewModel.updateAudioMixerState { it.copy(micGainDb = g) } },
                valueRange = -12f..18f
            )
        }

        // Mic-Only Noise Suppression & Voice DSP Card
        StudioPanelCard(accentBorder = if (micDsp.noiseSuppressionEnabled) StudioEmerald.copy(alpha = 0.55f) else null) {
            StudioSectionHeader(
                title = "Mic-Only Noise Suppression & DSP",
                subtitle = "Applied strictly to Microphone inputs. Game Audio & Main Video Audio remain untouched.",
                trailing = {
                    Switch(
                        checked = micDsp.noiseSuppressionEnabled,
                        onCheckedChange = { on -> ecosystem.updateMicDsp(scope) { it.copy(noiseSuppressionEnabled = on) } },
                        modifier = Modifier.testTag("mic_ns_toggle")
                    )
                }
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NoiseSuppressionLevel.entries.forEach { lvl ->
                    FilterChip(
                        selected = micDsp.level == lvl,
                        onClick = { ecosystem.proAudioMixer.setNoiseSuppressionLevel(lvl) },
                        label = { Text(lvl.name) }
                    )
                }
            }
            Text(
                "Hardware Effects: NS=${if (micDsp.hardwareNsActive) "ON" else "SW"} • AEC=${if (micDsp.hardwareAecActive) "ON" else "OFF"} • AGC=${if (micDsp.hardwareAgcActive) "ON" else "OFF"}",
                style = MaterialTheme.typography.labelSmall,
                color = ElectricCyan
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Voice Clarity High-Pass (${micDsp.highPassCutoffHz.toInt()} Hz)", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = micDsp.voiceClarityHighPassEnabled,
                    onCheckedChange = { on -> ecosystem.updateMicDsp(scope) { it.copy(voiceClarityHighPassEnabled = on) } }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Audio Ducking (Lower Game/Video when speaking)", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = micDsp.audioDuckingEnabled,
                    onCheckedChange = { on -> ecosystem.updateMicDsp(scope) { it.copy(audioDuckingEnabled = on) } },
                    modifier = Modifier.testTag("audio_ducking_toggle")
                )
            }
            Text(
                String.format(Locale.US, "Noise Gate Threshold: %.0f dB", micDsp.noiseGateThresholdDb),
                style = MaterialTheme.typography.labelLarge
            )
            Slider(
                value = micDsp.noiseGateThresholdDb,
                onValueChange = { th -> ecosystem.updateMicDsp(scope) { it.copy(noiseGateThresholdDb = th) } },
                valueRange = -60f..-20f
            )
        }

        // Pro 8-Channel Audio Matrix
        StudioPanelCard {
            StudioSectionHeader(
                title = "Pro 8-Channel Audio Matrix",
                subtitle = "Per-channel Gain, Mute, Live VU Meter & Broadcast/Monitor/Record Routing"
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                proChannels.forEach { ch ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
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
                                        "${ch.statusNote} • ${if (ch.noiseSuppressionApplied) "DSP NS Active" else "Clean Unprocessed"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (ch.noiseSuppressionApplied) StudioEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(muted = !it.muted) } },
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
                                    label = { Text(if (ch.enabled) "ON" else "OFF") }
                                )
                                FilterChip(
                                    selected = ch.routeToBroadcast,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(routeToBroadcast = !it.routeToBroadcast) } },
                                    label = { Text("Broadcast") }
                                )
                                FilterChip(
                                    selected = ch.routeToMonitor,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(routeToMonitor = !it.routeToMonitor) } },
                                    label = { Text("Monitor") }
                                )
                                FilterChip(
                                    selected = ch.routeToRecording,
                                    onClick = { ecosystem.updateProChannel(ch.channelId, scope) { it.copy(routeToRecording = !it.routeToRecording) } },
                                    label = { Text("Record") }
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

