package com.example.ui.screens

import android.graphics.Bitmap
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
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
import com.example.ui.components.StatusLedBadge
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
            Column(modifier = Modifier.weight(1f)) {
                Text("Program & Preview Monitor", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (isPcRemoteMode) "Remote PC Monitor — PC Server processes & encodes output"
                    else "Live Program feed stays continuous while switching cameras",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusLedBadge(
                label = if (isLiveBroadcasting) "ON AIR" else "STANDBY",
                color = if (isLiveBroadcasting) BroadcastCrimson else StudioEmerald
            )
        }

        // Main Program Monitor (16:9)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF070B12))
                .border(
                    width = 1.5.dp,
                    color = if (isLiveBroadcasting) BroadcastCrimson else MaterialTheme.colorScheme.outline,
                    shape = RoundedCornerShape(12.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            when {
                programBitmap != null -> {
                    Image(
                        bitmap = programBitmap.asImageBitmap(),
                        contentDescription = "Program Live Output Preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                programIsInternal && cameraPermissionGranted -> {
                    val boundId = programChannel!!.channelId
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            }
                        },
                        update = { pv ->
                            onBindCameraX(lifecycleOwner, pv, boundId)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                !isPcRemoteMode && !cameraPermissionGranted -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = SignalAmber, modifier = Modifier.size(32.dp))
                        Text("Camera permission needed for live local preview", style = MaterialTheme.typography.bodySmall)
                        Button(
                            onClick = onRequestCameraPermission,
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("studio_grant_camera_button")
                        ) {
                            Text("Grant Camera Permission")
                        }
                    }
                }
                else -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Videocam, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(30.dp))
                        Text(
                            text = programChannel?.label ?: if (isPcRemoteMode) "No PC camera active yet" else "Select a Camera Source",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
                shape = RoundedCornerShape(8.dp),
                color = BroadcastCrimson.copy(alpha = 0.88f)
            ) {
                Text(
                    text = "PROGRAM: ${programChannel?.label ?: "None"}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Secondary Preview Strip + Take/Swap Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(74.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF0A101A))
                    .border(1.dp, ElectricCyan.copy(alpha = 0.4f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = "Preview Camera Feed",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Text(
                    text = "PREVIEW: ${previewChannel?.label ?: "None selected"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .background(Color(0xAA000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Button(
                onClick = onSwapPreviewToProgram,
                enabled = previewChannel != null,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("studio_swap_preview_button")
            ) {
                Icon(Icons.Default.SwapHoriz, contentDescription = "Take Preview to Program")
                Spacer(Modifier.width(6.dp))
                Text("Take / Cut")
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
            title = "Multi-Camera Sources (${channels.size} / Cap $maxConcurrentCameras)",
            subtitle = "Tap a channel to send live to Program or stage in Preview",
            trailing = {
                OutlinedButton(
                    onClick = onRescanCameras,
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("studio_rescan_cameras")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Rescan Cameras", modifier = Modifier.size(18.dp))
                }
            }
        )
        if (channels.isEmpty()) {
            Text(
                "No camera sources detected for this mode yet. Grant Camera permission, connect a wireless phone camera, or attach a USB OTG camera.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                channels.forEach { ch ->
                    val roleColor = when (ch.role) {
                        CameraRole.PROGRAM -> BroadcastCrimson
                        CameraRole.PREVIEW -> ElectricCyan
                        CameraRole.STANDBY -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        border = BorderStroke(
                            1.dp,
                            if (ch.role == CameraRole.PROGRAM) BroadcastCrimson else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(ch.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    StatusLedBadge(label = ch.role.label, color = roleColor)
                                }
                                Text(
                                    "${ch.sourceType.label} • ${ch.resolution} @ ${ch.fps}fps • ${ch.status.label}",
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
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { onSetPreview(ch.channelId) },
                                    modifier = Modifier.height(48.dp).testTag("cam_preview_${ch.channelId}")
                                ) {
                                    Text("PVW")
                                }
                                Button(
                                    onClick = { onSwitchProgram(ch.channelId) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (ch.role == CameraRole.PROGRAM) BroadcastCrimson else MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.height(48.dp).testTag("cam_program_${ch.channelId}")
                                ) {
                                    Text("LIVE")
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
    StudioPanelCard(accentBorder = if (serverStatus.running) StudioEmerald.copy(alpha = 0.6f) else null) {
        StudioSectionHeader(
            title = if (isPcRemoteMode) "PC Wireless Mobile Camera Hub" else "Wireless Mobile Camera Server (LAN)",
            subtitle = if (isPcRemoteMode) {
                "Secondary phones connect directly to PC Server via Browser URL / QR + PIN"
            } else {
                "Connect secondary phone cameras via HTTPS Browser URL / QR + 6-digit PIN"
            },
            trailing = {
                StatusLedBadge(
                    label = if (serverStatus.running) "ACTIVE (${serverStatus.connectedCount})" else "STOPPED",
                    color = if (serverStatus.running) StudioEmerald else SignalAmber
                )
            }
        )

        if (!isPcRemoteMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = if (serverStatus.running) onStopServer else onStartServer,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (serverStatus.running) BroadcastCrimson else StudioEmerald
                    ),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("wireless_server_toggle")
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (serverStatus.running) "Stop Wireless Cam Server" else "Start Wireless Cam Server")
                }
            }
        }

        if (serverStatus.running) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "6-Digit Pairing PIN: ${serverStatus.pin}",
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Bold),
                        color = ElectricCyan
                    )
                    Text(
                        text = "Browser URL: ${serverStatus.joinUrl}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.QrCode2, contentDescription = "QR Pairing URI", tint = StudioEmerald, modifier = Modifier.size(18.dp))
                        Text(
                            text = serverStatus.qrUri,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (!serverStatus.lastError.isNullOrBlank()) {
            Text(serverStatus.lastError, style = MaterialTheme.typography.bodySmall, color = BroadcastCrimson)
        }

        val waiting = pendingRequests.filter { it.state == WirelessApprovalState.PENDING_APPROVAL }
        if (waiting.isNotEmpty()) {
            Text("Pending Connection Approvals (${waiting.size})", style = MaterialTheme.typography.titleSmall, color = SignalAmber)
            waiting.forEach { req ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF1E1910),
                    border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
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
                                modifier = Modifier.height(48.dp).testTag("wireless_reject_${req.requestId}")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Reject wireless camera")
                            }
                            Button(
                                onClick = { onApproveRequest(req.requestId) },
                                colors = ButtonDefaults.buttonColors(containerColor = StudioEmerald),
                                modifier = Modifier.height(48.dp).testTag("wireless_approve_${req.requestId}")
                            ) {
                                Icon(Icons.Default.Check, contentDescription = "Accept wireless camera")
                                Spacer(Modifier.width(4.dp))
                                Text("Accept")
                            }
                        }
                    }
                }
            }
        }

        if (activeSessions.isNotEmpty()) {
            Text("Connected Wireless Cameras", style = MaterialTheme.typography.titleSmall)
            activeSessions.forEach { sess ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(sess.deviceName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${sess.resolution} • ${sess.framesReceived} video frames • ${sess.remoteAddress}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { onDisconnectClient(sess.clientId) },
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Disconnect")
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
    StudioPanelCard {
        StudioSectionHeader(
            title = "USB External Cameras & Audio (OTG)",
            subtitle = if (isPcRemoteMode) "In Only PC Mode, attach USB cameras/mics directly to your PC"
            else if (usbHostSupported) "Detects UVC webcams, HDMI capture cards, and USB audio interfaces"
            else "USB Host (OTG) hardware feature unavailable on this device",
            trailing = {
                OutlinedButton(
                    onClick = onRescanUsb,
                    enabled = !isPcRemoteMode,
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("usb_rescan_button")
                ) {
                    Icon(Icons.Default.Usb, contentDescription = "Scan USB Devices")
                }
            }
        )

        if (isPcRemoteMode) {
            Text(
                "PC-attached USB cameras appear automatically in Multi-Camera Sources above.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (usbDevices.isEmpty()) {
            Text(
                "No USB Video/Audio device attached. Plug in a UVC webcam, HDMI capture card, or USB mic via OTG adapter.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            usbDevices.forEach { dev ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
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
                                modifier = Modifier.height(48.dp).testTag("usb_perm_${dev.deviceId}")
                            ) {
                                Text("Grant USB")
                            }
                        } else {
                            StatusLedBadge(
                                label = if (dev.compatible) "READY" else "NO HAL",
                                color = if (dev.compatible) StudioEmerald else SignalAmber
                            )
                        }
                    }
                }
            }
        }
    }
}
