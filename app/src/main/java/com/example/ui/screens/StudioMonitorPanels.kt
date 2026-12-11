package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ecosystem.CameraChannelState
import com.example.ecosystem.CameraRole
import com.example.ecosystem.InputConnectionStatus
import com.example.ecosystem.InputSourceType
import com.example.ecosystem.UsbAttachedDeviceInfo
import com.example.ecosystem.WirelessApprovalState
import com.example.ecosystem.WirelessCameraJoinRequest
import com.example.ecosystem.WirelessCameraServerStatus
import com.example.ecosystem.WirelessCameraSession
import com.example.ui.components.QrCodeGenerator
import com.example.ui.components.StatusLedBadge
import com.example.ui.components.StudioExpandableSection
import com.example.ui.components.StudioPanelCard
import com.example.ui.components.StudioSectionHeader
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald

@Composable
fun ProgramPreviewMonitorDeck(
    isPcRemoteMode: Boolean,
    isLiveBroadcasting: Boolean,
    programChannel: CameraChannelState?,
    previewChannel: CameraChannelState?,
    programBitmap: Bitmap?,
    previewBitmap: Bitmap?,
    cameraPermissionGranted: Boolean,
    onBindCameraX: (androidx.lifecycle.LifecycleOwner, PreviewView, String) -> Unit,
    onRequestCameraPermission: () -> Unit,
    onSwapPreviewToProgram: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val programIsInternal = !isPcRemoteMode &&
        programChannel != null &&
        (programChannel.sourceType == InputSourceType.INTERNAL_CAMERA ||
            programChannel.channelId.startsWith("cam_usb_hal_"))

    StudioPanelCard(accentBorder = if (isLiveBroadcasting) BroadcastCrimson else ElectricCyan.copy(alpha = 0.55f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Live Viewfinder", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (isPcRemoteMode) "Your PC handles encoding while you control shots here"
                    else "Your stream stays smooth even when you switch cameras",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusLedBadge(
                label = if (isLiveBroadcasting) "On air" else "Ready",
                color = if (isLiveBroadcasting) BroadcastCrimson else StudioEmerald
            )
        }

        // Main 16:9 Viewfinder
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF080A0F))
                .border(
                    width = 1.dp,
                    color = if (isLiveBroadcasting) BroadcastCrimson.copy(alpha = 0.8f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(16.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            when {
                programIsInternal && cameraPermissionGranted -> {
                    val boundId = programChannel!!.channelId
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                        },
                        update = { pv ->
                            onBindCameraX(lifecycleOwner, pv, boundId)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    // When broadcasting live scenes/overlays, show the composited live output on top
                    if (isLiveBroadcasting && programBitmap != null) {
                        Image(
                            bitmap = programBitmap.asImageBitmap(),
                            contentDescription = "Live Broadcast Output Preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                programBitmap != null -> {
                    Image(
                        bitmap = programBitmap.asImageBitmap(),
                        contentDescription = "Live Viewfinder Preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                !isPcRemoteMode && !cameraPermissionGranted -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = SignalAmber, modifier = Modifier.size(34.dp))
                        Text(
                            "Allow camera access to see your live preview",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onRequestCameraPermission,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("studio_grant_camera_button")
                        ) {
                            Text("Enable Camera")
                        }
                    }
                }
                else -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(30.dp))
                        Text(
                            text = programChannel?.label ?: if (isPcRemoteMode) "Waiting for a PC camera" else "Pick a camera below",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                shape = RoundedCornerShape(999.dp),
                color = if (isLiveBroadcasting) BroadcastCrimson.copy(alpha = 0.9f) else Color(0xAA0C0E13)
            ) {
                Text(
                    text = "Main • ${programChannel?.label ?: "None"}",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Next Shot Preview + Smooth Switch Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(68.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0C1018))
                    .border(0.75.dp, ElectricCyan.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = "Next Camera Preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xB3000000)
                ) {
                    Text(
                        text = "Next • ${previewChannel?.label ?: "None queued"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Button(
                onClick = onSwapPreviewToProgram,
                enabled = previewChannel != null,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .height(50.dp)
                    .testTag("studio_swap_preview_button")
            ) {
                Icon(Icons.Default.SwapHoriz, contentDescription = "Switch to Next Camera")
                Spacer(Modifier.width(6.dp))
                Text("Switch")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiCameraChannelStrip(
    channels: List<CameraChannelState>,
    maxConcurrentCameras: Int,
    onSwitchProgram: (String) -> Unit,
    onSetPreview: (String) -> Unit,
    onRescanCameras: () -> Unit
) {
    StudioPanelCard {
        StudioSectionHeader(
            title = "Cameras (${channels.size})",
            subtitle = "Choose which camera is live now or stage one next (up to $maxConcurrentCameras)",
            trailing = {
                OutlinedButton(
                    onClick = onRescanCameras,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("studio_rescan_cameras")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Cameras", modifier = Modifier.size(18.dp))
                }
            }
        )
        if (channels.isEmpty()) {
            Text(
                "No cameras ready yet. Allow camera access, connect a wireless phone, or plug in a USB camera.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                channels.forEach { ch ->
                    val roleColor = when (ch.role) {
                        CameraRole.PROGRAM -> BroadcastCrimson
                        CameraRole.PREVIEW -> ElectricCyan
                        CameraRole.STANDBY -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val roleLabel = when (ch.role) {
                        CameraRole.PROGRAM -> "Main"
                        CameraRole.PREVIEW -> "Next"
                        CameraRole.STANDBY -> "Ready"
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(
                            width = if (ch.role == CameraRole.PROGRAM) 1.dp else 0.75.dp,
                            color = if (ch.role == CameraRole.PROGRAM) BroadcastCrimson.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(ch.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    StatusLedBadge(label = roleLabel, color = roleColor)
                                }
                                Text(
                                    "${ch.sourceType.label} • ${ch.resolution} • ${ch.status.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (ch.status == InputConnectionStatus.ERROR || ch.status == InputConnectionStatus.UNSUPPORTED) {
                                        SignalAmber
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                if (!ch.lastError.isNullOrBlank()) {
                                    Text(ch.lastError, style = MaterialTheme.typography.labelSmall, color = SignalAmber)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { onSetPreview(ch.channelId) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.height(48.dp).testTag("cam_preview_${ch.channelId}")
                                ) {
                                    Text("Next")
                                }
                                Button(
                                    onClick = { onSwitchProgram(ch.channelId) },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (ch.role == CameraRole.PROGRAM) BroadcastCrimson else MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.height(48.dp).testTag("cam_program_${ch.channelId}")
                                ) {
                                    Text("Live")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WirelessCameraHubPanel(
    isPcRemoteMode: Boolean,
    serverStatus: WirelessCameraServerStatus,
    pendingRequests: List<WirelessCameraJoinRequest>,
    activeSessions: List<WirelessCameraSession>,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onApproveRequest: (String) -> Unit,
    onRejectRequest: (String) -> Unit,
    onDisconnectClient: (String) -> Unit
) {
    val waiting = pendingRequests.filter { it.state == WirelessApprovalState.PENDING_APPROVAL }
    StudioExpandableSection(
        title = if (isPcRemoteMode) "Wireless Phone Cameras (via PC)" else "Add Another Phone Wirelessly",
        subtitle = when {
            waiting.isNotEmpty() -> "${waiting.size} phone waiting for your approval"
            serverStatus.running -> "${serverStatus.connectedCount} wireless camera(s) connected • PIN ${serverStatus.pin}"
            isPcRemoteMode -> "Join extra phones directly to your PC via browser link & PIN"
            else -> "Turn any nearby phone on your Wi-Fi into a wireless camera"
        },
        initiallyExpanded = serverStatus.running || waiting.isNotEmpty(),
        accentColor = if (waiting.isNotEmpty()) SignalAmber else StudioEmerald,
        trailingBadge = if (serverStatus.running) "Open (${serverStatus.connectedCount})" else null
    ) {
        if (!isPcRemoteMode) {
            Button(
                onClick = if (serverStatus.running) onStopServer else onStartServer,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (serverStatus.running) BroadcastCrimson else StudioEmerald
                ),
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("wireless_server_toggle")
            ) {
                Icon(Icons.Default.WifiTethering, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (serverStatus.running) "Close Wireless Camera Room" else "Open Wireless Camera Room")
            }
        }

        if (serverStatus.running) {
            val context = LocalContext.current
            val clipboard = LocalClipboardManager.current
            var showFullQrDialog by remember { mutableStateOf(false) }

            val qrTargetUrl = serverStatus.joinUrl.ifBlank { serverStatus.qrUri }
            val localhostUrl = "http://localhost:${serverStatus.port}/join?pin=${serverStatus.pin}"
            val qrBitmap = remember(qrTargetUrl) {
                QrCodeGenerator.generateBitmap(qrTargetUrl, sizePx = 560)
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, StudioEmerald.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Invite PIN: ${serverStatus.pin}",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = ElectricCyan
                            )
                            Text(
                                text = "HTTP Server Running • Port ${serverStatus.port}",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioEmerald
                            )
                        }
                        StatusLedBadge(label = "HTTP LIVE", color = StudioEmerald)
                    }

                    // Immediate scannable QR Code (tap to enlarge full-screen)
                    if (qrBitmap != null) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            border = BorderStroke(2.dp, ElectricCyan.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .size(216.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { showFullQrDialog = true }
                                .testTag("wireless_qr_image")
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Scan QR code to open Wireless Camera HTTP Server",
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.None,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(10.dp)
                            )
                        }
                        Text(
                            text = "Scan with another phone's camera or tap QR to enlarge",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }

                    // Direct Wi-Fi / Hotspot HTTP Link + Localhost Link
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Wi-Fi / Hotspot URL:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = qrTargetUrl,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Localhost (this phone): $localhostUrl",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = ElectricCyan
                        )
                    }

                    // Action Buttons: Enlarge QR, Copy Link, Open Localhost in Browser
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showFullQrDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("wireless_open_qr_button")
                        ) {
                            Icon(Icons.Default.QrCode2, contentDescription = "Enlarge QR", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Big QR", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(qrTargetUrl))
                                Toast.makeText(context, "HTTP link copied", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("wireless_copy_url_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy Link", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy", maxLines = 1)
                        }
                        Button(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(localhostUrl)))
                                }.onFailure {
                                    Toast.makeText(context, "Open $localhostUrl in your browser", Toast.LENGTH_LONG).show()
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.1f).height(48.dp).testTag("wireless_open_localhost_button")
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = "Open Localhost", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Open", maxLines = 1)
                        }
                    }
                }
            }

            if (showFullQrDialog && qrBitmap != null) {
                AlertDialog(
                    onDismissRequest = { showFullQrDialog = false },
                    title = {
                        Text("Scan Wireless Camera QR", style = MaterialTheme.typography.titleLarge)
                    },
                    text = {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = Color.White,
                                modifier = Modifier.size(260.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "Large scannable QR code",
                                    contentScale = ContentScale.Fit,
                                    filterQuality = FilterQuality.None,
                                    modifier = Modifier.fillMaxSize().padding(12.dp)
                                )
                            }
                            Text(
                                text = "PIN: ${serverStatus.pin}",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = ElectricCyan
                            )
                            Text(
                                text = qrTargetUrl,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    confirmButton = {
                        Button(onClick = { showFullQrDialog = false }) {
                            Text("Done")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(qrTargetUrl))
                            Toast.makeText(context, "HTTP link copied", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("Copy URL")
                        }
                    }
                )
            }
        }

        if (!serverStatus.lastError.isNullOrBlank()) {
            Text(serverStatus.lastError, style = MaterialTheme.typography.bodySmall, color = BroadcastCrimson)
        }

        if (waiting.isNotEmpty()) {
            Text("Waiting for your approval", style = MaterialTheme.typography.titleSmall, color = SignalAmber)
            waiting.forEach { req ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF211B11),
                    border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(req.deviceName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${req.remoteAddress} • ${req.cameraFacing} • ${req.requestedResolution}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { onRejectRequest(req.requestId) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.height(48.dp).testTag("wireless_reject_${req.requestId}")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Decline wireless camera")
                            }
                            Button(
                                onClick = { onApproveRequest(req.requestId) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = StudioEmerald),
                                modifier = Modifier.height(48.dp).testTag("wireless_approve_${req.requestId}")
                            ) {
                                Icon(Icons.Default.Check, contentDescription = "Accept wireless camera")
                                Spacer(Modifier.width(4.dp))
                                Text("Allow")
                            }
                        }
                    }
                }
            }
        }

        if (activeSessions.isNotEmpty()) {
            Text("Connected wireless phones", style = MaterialTheme.typography.titleSmall)
            activeSessions.forEach { sess ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(sess.deviceName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${sess.resolution} • ${sess.framesReceived} frames • ${sess.remoteAddress}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { onDisconnectClient(sess.clientId) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Remove")
                    }
                }
            }
        }
    }
}

@Composable
fun UsbDeviceInspectorPanel(
    isPcRemoteMode: Boolean,
    usbHostSupported: Boolean,
    usbDevices: List<UsbAttachedDeviceInfo>,
    onRescanUsb: () -> Unit,
    onRequestUsbPermission: (Int) -> Unit
) {
    StudioExpandableSection(
        title = "USB Cameras & Capture Cards",
        subtitle = when {
            isPcRemoteMode -> "Plug USB webcams or capture cards into your PC"
            usbDevices.isNotEmpty() -> "${usbDevices.size} USB device(s) found"
            usbHostSupported -> "Plug in a USB webcam or capture card via OTG adapter"
            else -> "USB Host is not supported on this phone"
        },
        initiallyExpanded = usbDevices.isNotEmpty(),
        accentColor = ElectricCyan
    ) {
        if (!isPcRemoteMode) {
            OutlinedButton(
                onClick = onRescanUsb,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("usb_rescan_button")
            ) {
                Icon(Icons.Default.Usb, contentDescription = "Scan USB Devices")
                Spacer(Modifier.width(8.dp))
                Text("Check Connected USB Devices")
            }
        }

        if (isPcRemoteMode) {
            Text(
                "Cameras plugged into your PC show up automatically in your Cameras list above.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (usbDevices.isEmpty()) {
            Text(
                "No USB camera or microphone plugged in right now.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            usbDevices.forEach { dev ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.productName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                dev.compatibilityMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (dev.compatible) StudioEmerald else SignalAmber
                            )
                        }
                        if (!dev.permissionGranted) {
                            Button(
                                onClick = { onRequestUsbPermission(dev.deviceId) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.height(48.dp).testTag("usb_perm_${dev.deviceId}")
                            ) {
                                Text("Allow")
                            }
                        } else {
                            StatusLedBadge(
                                label = if (dev.compatible) "Ready" else "Unsupported",
                                color = if (dev.compatible) StudioEmerald else SignalAmber
                            )
                        }
                    }
                }
            }
        }
    }
}
