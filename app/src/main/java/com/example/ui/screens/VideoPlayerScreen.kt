package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.data.local.DownloadHistoryEntity
import com.example.model.DownloadMode
import com.example.storage.MediaExportManager
import com.example.ui.components.DeleteMediaConfirmDialog
import com.example.ui.components.RenameMediaDialog
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDateTime
import com.example.ui.components.formatDuration
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioViewModel
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

@Composable
fun VideoPlayerScreen(
    entry: DownloadHistoryEntity,
    viewModel: StudioViewModel,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val maxStreamVol = remember(audioManager) {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }

    val isAudioOnly = entry.audioOnly || entry.downloadMode == DownloadMode.AUDIO_ONLY.name
    val isProtectedVaultMedia = entry.vaultState != "NONE"
    val mimeType = remember(entry.formatExt, isAudioOnly) {
        MediaExportManager.mimeTypeForExtension(entry.formatExt, isAudioOnly)
    }

    DisposableEffect(activity, isProtectedVaultMedia) {
        if (isProtectedVaultMedia) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (isProtectedVaultMedia) {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    var isPlaying by remember { mutableStateOf(true) }
    var currentPosMs by remember(entry.downloadId) { mutableLongStateOf(entry.lastPlaybackPositionMs) }
    var durationMs by remember(entry.downloadId) { mutableLongStateOf(entry.durationSeconds * 1000L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showControls by remember { mutableStateOf(true) }
    var isFullscreen by remember { mutableStateOf(false) }
    var isLandscape by remember { mutableStateOf(false) }
    var activeSliderPanel by remember { mutableStateOf<String?>(null) } // "volume" or "brightness"
    var volumeLevel by remember {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxStreamVol.toFloat())
    }
    var brightnessLevel by remember {
        mutableFloatStateOf(
            activity?.window?.attributes?.screenBrightness?.takeIf { it in 0.05f..1f } ?: 0.65f
        )
    }
    var playerError by remember { mutableStateOf<String?>(null) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    val safExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(mimeType)
    ) { uri ->
        if (uri != null) {
            viewModel.exportDownloadedMediaToSaf(entry.downloadId, uri)
        }
    }

    val legacyWritePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.exportDownloadedMediaToGallery(entry.downloadId)
        }
    }

    val exoPlayer = remember(entry.downloadId, entry.outputPath) {
        ExoPlayer.Builder(context).build().apply {
            val file = File(entry.outputPath)
            val mediaItem = MediaItem.fromUri(Uri.fromFile(file))
            setMediaItem(mediaItem)
            prepare()
            val resumeMs = entry.lastPlaybackPositionMs
            if (resumeMs > 1000L) {
                val endGuard = (entry.durationSeconds * 1000L) - 2500L
                if (endGuard <= 0L || resumeMs < endGuard) {
                    seekTo(resumeMs)
                }
            }
            playWhenReady = true
        }
    }

    fun persistCurrentPosition() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.takeIf { it > 0L } ?: durationMs
        val savePos = if (dur > 3000L && pos >= dur - 2000L) 0L else pos
        viewModel.savePlaybackPosition(entry.downloadId, savePos)
    }

    fun restoreWindowAndClose() {
        persistCurrentPosition()
        activity?.let { act ->
            setSystemBarsVisible(act, visible = true)
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val lp = act.window.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            act.window.attributes = lp
        }
        onClose()
    }

    BackHandler { restoreWindowAndClose() }

    // Apply immersive fullscreen mode cleanly
    LaunchedEffect(isFullscreen) {
        activity?.let { act ->
            setSystemBarsVisible(act, visible = !isFullscreen)
        }
    }

    // Apply landscape / portrait toggle cleanly
    LaunchedEffect(isLandscape) {
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Attach ExoPlayer listener and clean up on dispose
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) persistCurrentPosition()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val dur = exoPlayer.duration
                    if (dur > 0L) durationMs = dur
                    playerError = null
                } else if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                    viewModel.savePlaybackPosition(entry.downloadId, 0L)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                playerError = "Playback error: ${error.localizedMessage ?: error.errorCodeName}"
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            persistCurrentPosition()
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            activity?.let { act ->
                setSystemBarsVisible(act, visible = true)
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                val lp = act.window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                act.window.attributes = lp
            }
        }
    }

    // Live position polling + periodic Room position save (every 3 seconds)
    LaunchedEffect(exoPlayer) {
        var tick = 0
        while (true) {
            if (!isScrubbing) {
                currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            val dur = exoPlayer.duration
            if (dur > 0L) durationMs = dur
            tick++
            if (tick % 6 == 0 && exoPlayer.isPlaying) {
                persistCurrentPosition()
            }
            delay(500L)
        }
    }

    val displayedPosMs = if (isScrubbing) scrubPosMs else currentPosMs
    val safeDurationMs = durationMs.coerceAtLeast(1L)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                showControls = !showControls
                if (!showControls) activeSliderPanel = null
            }
            .testTag("video_player_root")
    ) {
        // Real Media3 ExoPlayer surface
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    keepScreenOn = true
                }
            },
            update = { view ->
                if (view.player !== exoPlayer) {
                    view.player = exoPlayer
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Audio-Only artwork & track badge surface
        if (isAudioOnly) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF141B29)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!entry.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = entry.thumbnailUrl,
                            contentDescription = "Audio artwork for ${entry.title}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.AudioFile,
                            contentDescription = "Audio Track",
                            tint = StudioEmerald,
                            modifier = Modifier.size(72.dp)
                        )
                    }
                }
                StatusLedBadge(
                    label = "${entry.formatExt.uppercase()} AUDIO • ${entry.resolution.ifBlank { "Studio Audio" }}",
                    color = StudioEmerald
                )
            }
        }

        // Error state overlay
        if (playerError != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                shape = RoundedCornerShape(14.dp),
                color = Color(0xDD2B1018)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = playerError!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White
                    )
                    TextButton(onClick = { restoreWindowAndClose() }) {
                        Text("Return to Library", color = ElectricCyan)
                    }
                }
            }
        }

        // Controls Overlay (Top Action Bar + Center Transport + Bottom Timeline & Tools)
        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.78f),
                                Color.Black.copy(alpha = 0.18f),
                                Color.Black.copy(alpha = 0.85f)
                            )
                        )
                    )
                    .let { mod ->
                        if (isFullscreen) mod.padding(horizontal = 16.dp, vertical = 12.dp)
                        else mod.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp, vertical = 8.dp)
                    }
            ) {
                // MODULE 3: Player Top Action Bar (Back, Title, Save to Google Files, Save to Gallery, More Options)
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { restoreWindowAndClose() },
                        modifier = Modifier.testTag("player_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back from Player",
                            tint = Color.White
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val sub = listOfNotNull(
                            entry.resolution.takeIf { it.isNotBlank() },
                            entry.formatExt.uppercase().takeIf { it.isNotBlank() },
                            if (entry.fileSizeBytes > 0L) formatBytes(entry.fileSizeBytes) else null
                        ).joinToString(" • ")
                        if (sub.isNotBlank()) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan,
                                maxLines = 1
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            val suggested = MediaExportManager.buildSuggestedExportFilename(
                                entry.title,
                                entry.formatExt
                            )
                            safExportLauncher.launch(suggested)
                        },
                        modifier = Modifier.testTag("player_save_google_files_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderCopy,
                            contentDescription = "Save to Google Files",
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = {
                            if (MediaExportManager.requiresLegacyWriteStoragePermission() &&
                                !MediaExportManager.hasLegacyWriteStoragePermission(context)
                            ) {
                                legacyWritePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else {
                                viewModel.exportDownloadedMediaToGallery(entry.downloadId)
                            }
                        },
                        modifier = Modifier.testTag("player_save_gallery_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoLibrary,
                            contentDescription = "Save to Gallery",
                            tint = Color.White
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { showMoreMenu = true },
                            modifier = Modifier.testTag("player_more_options_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "More Player Options",
                                tint = Color.White
                            )
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Save to Google Files") },
                                leadingIcon = { Icon(Icons.Default.FolderCopy, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    safExportLauncher.launch(
                                        MediaExportManager.buildSuggestedExportFilename(entry.title, entry.formatExt)
                                    )
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Save to Gallery") },
                                leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    if (MediaExportManager.requiresLegacyWriteStoragePermission() &&
                                        !MediaExportManager.hasLegacyWriteStoragePermission(context)
                                    ) {
                                        legacyWritePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                    } else {
                                        viewModel.exportDownloadedMediaToGallery(entry.downloadId)
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Media Details") },
                                leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    showInfoDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null) },
                                onClick = {
                                    showMoreMenu = false
                                    showRenameDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete", color = BroadcastCrimson) },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = BroadcastCrimson) },
                                onClick = {
                                    showMoreMenu = false
                                    showDeleteDialog = true
                                }
                            )
                        }
                    }
                }

                // Center Transport Controls: -10s, Play/Pause, +10s
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            val target = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                            exoPlayer.seekTo(target)
                            currentPosMs = target
                        },
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .testTag("player_rewind_10_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Replay10,
                            contentDescription = "Seek Backward 10 seconds",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                            } else {
                                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                    exoPlayer.seekTo(0L)
                                }
                                exoPlayer.play()
                            }
                        },
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(ElectricCyan.copy(alpha = 0.9f))
                            .testTag("player_play_pause_button")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.Black,
                            modifier = Modifier.size(38.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            val target = (exoPlayer.currentPosition + 10_000L).coerceAtMost(safeDurationMs)
                            exoPlayer.seekTo(target)
                            currentPosMs = target
                        },
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .testTag("player_forward_10_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Forward10,
                            contentDescription = "Seek Forward 10 seconds",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }

                // Bottom Timeline + Speed + Volume + Brightness + Landscape + Fullscreen
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Optional Volume or Brightness slider panel
                    if (activeSliderPanel == "volume") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Volume", tint = ElectricCyan)
                                Slider(
                                    value = volumeLevel,
                                    onValueChange = { v ->
                                        volumeLevel = v.coerceIn(0f, 1f)
                                        val volIndex = (volumeLevel * maxStreamVol).toInt().coerceIn(0, maxStreamVol)
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volIndex, 0)
                                    },
                                    modifier = Modifier.weight(1f).testTag("player_volume_slider")
                                )
                                Text("${(volumeLevel * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    } else if (activeSliderPanel == "brightness") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Default.Brightness6, contentDescription = "Brightness", tint = ElectricCyan)
                                Slider(
                                    value = brightnessLevel,
                                    onValueChange = { b ->
                                        brightnessLevel = b.coerceIn(0.05f, 1f)
                                        activity?.let { act ->
                                            val lp = act.window.attributes
                                            lp.screenBrightness = brightnessLevel
                                            act.window.attributes = lp
                                        }
                                    },
                                    valueRange = 0.05f..1f,
                                    modifier = Modifier.weight(1f).testTag("player_brightness_slider")
                                )
                                Text("${(brightnessLevel * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    // Seek bar + Current Time / Total Duration
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDuration(displayedPosMs / 1000L),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                        Text(
                            text = formatDuration(safeDurationMs / 1000L),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.8f)
                        )
                    }

                    Slider(
                        value = displayedPosMs.toFloat().coerceIn(0f, safeDurationMs.toFloat()),
                        onValueChange = { pos ->
                            isScrubbing = true
                            scrubPosMs = pos.toLong()
                        },
                        onValueChangeFinished = {
                            exoPlayer.seekTo(scrubPosMs)
                            currentPosMs = scrubPosMs
                            isScrubbing = false
                            persistCurrentPosition()
                        },
                        valueRange = 0f..safeDurationMs.toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricCyan,
                            activeTrackColor = ElectricCyan,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("player_seek_slider")
                    )

                    // Bottom utility row: Speed, Volume, Brightness, Rotate Landscape, Fullscreen
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box {
                            TextButton(
                                onClick = { showSpeedMenu = true },
                                modifier = Modifier.testTag("player_speed_button")
                            ) {
                                Icon(Icons.Default.Speed, contentDescription = "Playback Speed", tint = ElectricCyan, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = String.format(Locale.US, "%.2gx", playbackSpeed),
                                    color = Color.White
                                )
                            }
                            DropdownMenu(
                                expanded = showSpeedMenu,
                                onDismissRequest = { showSpeedMenu = false }
                            ) {
                                PLAYBACK_SPEEDS.forEach { spd ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = String.format(Locale.US, "%.2gx", spd),
                                                fontWeight = if (spd == playbackSpeed) FontWeight.Bold else FontWeight.Normal,
                                                color = if (spd == playbackSpeed) ElectricCyan else MaterialTheme.colorScheme.onSurface
                                            )
                                        },
                                        onClick = {
                                            playbackSpeed = spd
                                            exoPlayer.playbackParameters = PlaybackParameters(spd)
                                            showSpeedMenu = false
                                        }
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    activeSliderPanel = if (activeSliderPanel == "volume") null else "volume"
                                },
                                modifier = Modifier.testTag("player_volume_toggle_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "Volume Control",
                                    tint = if (activeSliderPanel == "volume") ElectricCyan else Color.White
                                )
                            }

                            IconButton(
                                onClick = {
                                    activeSliderPanel = if (activeSliderPanel == "brightness") null else "brightness"
                                },
                                modifier = Modifier.testTag("player_brightness_toggle_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Brightness6,
                                    contentDescription = "Brightness Control",
                                    tint = if (activeSliderPanel == "brightness") ElectricCyan else Color.White
                                )
                            }

                            IconButton(
                                onClick = { isLandscape = !isLandscape },
                                modifier = Modifier.testTag("player_landscape_toggle_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ScreenRotation,
                                    contentDescription = "Toggle Landscape Orientation",
                                    tint = if (isLandscape) ElectricCyan else Color.White
                                )
                            }

                            IconButton(
                                onClick = { isFullscreen = !isFullscreen },
                                modifier = Modifier.testTag("player_fullscreen_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                    contentDescription = if (isFullscreen) "Exit Fullscreen" else "Enter Fullscreen",
                                    tint = if (isFullscreen) ElectricCyan else Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInfoDialog) {
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            title = { Text("Media Details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Title: ${entry.title}", style = MaterialTheme.typography.bodySmall)
                    if (entry.channelName.isNotBlank()) {
                        Text("Channel: ${entry.channelName}", style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Quality: ${entry.resolution.ifBlank { "Source" }} (${entry.formatExt.uppercase()})", style = MaterialTheme.typography.bodySmall)
                    Text("Mode: ${entry.downloadMode.replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                    Text("File Size: ${formatBytes(entry.fileSizeBytes)}", style = MaterialTheme.typography.bodySmall)
                    Text("Downloaded: ${formatDateTime(entry.createdAt)}", style = MaterialTheme.typography.bodySmall)
                    Text("Storage: Private LoopCast Personal Library (not published to Gallery)", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                }
            },
            confirmButton = {
                TextButton(onClick = { showInfoDialog = false }) { Text("Close") }
            }
        )
    }

    if (showRenameDialog) {
        RenameMediaDialog(
            currentTitle = entry.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newTitle ->
                showRenameDialog = false
                viewModel.renameDownloadedMedia(entry.downloadId, newTitle)
            }
        )
    }

    if (showDeleteDialog) {
        DeleteMediaConfirmDialog(
            title = entry.title,
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                showDeleteDialog = false
                viewModel.deleteDownloadedMedia(entry.downloadId)
                restoreWindowAndClose()
            }
        )
    }
}

private fun setSystemBarsVisible(activity: Activity, visible: Boolean) {
    val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (visible) {
        controller.show(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
