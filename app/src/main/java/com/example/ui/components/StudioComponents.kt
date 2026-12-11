package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.OperatingMode
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import com.example.ui.viewmodel.StudioBannerMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class WorkspaceGroup(val title: String) {
    STUDIO("Studio"),
    MEDIA("Media"),
    SYSTEM("System")
}

enum class StudioDestination(
    val route: String,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
    val icon: ImageVector,
    val group: WorkspaceGroup,
    val showInBottomBar: Boolean = false
) {
    DASHBOARD(
        route = "dashboard",
        label = "Home",
        shortLabel = "Home",
        subtitle = "Overview & quick start",
        icon = Icons.Default.Dashboard,
        group = WorkspaceGroup.STUDIO,
        showInBottomBar = true
    ),
    LIVE_STREAMING(
        route = "live_streaming",
        label = "Live Streaming",
        shortLabel = "Stream",
        subtitle = "Setup, On-Air, Cameras, Playlists & Schedule",
        icon = Icons.Default.LiveTv,
        group = WorkspaceGroup.STUDIO,
        showInBottomBar = true
    ),
    AUDIO_MIXER(
        route = "audio_mixer",
        label = "Audio & Mic",
        shortLabel = "Audio",
        subtitle = "Voice clarity, mixer & headphones",
        icon = Icons.Default.GraphicEq,
        group = WorkspaceGroup.STUDIO,
        showInBottomBar = true
    ),
    DOWNLOADER(
        route = "downloader",
        label = "Video Downloader",
        shortLabel = "Download",
        subtitle = "Save videos & offline library",
        icon = Icons.Default.Download,
        group = WorkspaceGroup.MEDIA,
        showInBottomBar = true
    ),
    CONVERTER(
        route = "converter",
        label = "Media Tools",
        shortLabel = "Media",
        subtitle = "Video converter & local recorder",
        icon = Icons.Default.Transform,
        group = WorkspaceGroup.MEDIA,
        showInBottomBar = false
    ),
    PROCESSING_ENV(
        route = "processing_env",
        label = "Engine & PC",
        shortLabel = "Engine",
        subtitle = "Phone, Termux, Remote PC & Health",
        icon = Icons.Default.Memory,
        group = WorkspaceGroup.SYSTEM,
        showInBottomBar = true
    ),
    SETTINGS(
        route = "settings",
        label = "Settings & Logs",
        shortLabel = "Settings",
        subtitle = "Preferences, backup & activity",
        icon = Icons.Default.Settings,
        group = WorkspaceGroup.SYSTEM,
        showInBottomBar = false
    )
}

data class SubToolTab(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badgeText: String? = null,
    val isLiveAccent: Boolean = false
)

/**
 * Clean, human-friendly sub-tool bar placed directly inside each workspace so every tool
 * belonging to a topic stays right below the header without switching sidebar sections.
 */
@Composable
fun StudioSubToolBar(
    tabs: List<SubToolTab>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            androidx.compose.foundation.lazy.LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(tabs.size) { index ->
                    val tab = tabs[index]
                    val selected = tab.id == selectedId
                    val accent = when {
                        tab.isLiveAccent -> BroadcastCrimson
                        selected -> ElectricCyan
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val bg by animateColorAsState(
                        targetValue = when {
                            selected && tab.isLiveAccent -> BroadcastCrimson.copy(alpha = 0.18f)
                            selected -> ElectricCyan.copy(alpha = 0.16f)
                            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                        },
                        animationSpec = tween(180),
                        label = "subtool_bg"
                    )
                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelect(tab.id) }
                            .testTag("subtool_tab_${tab.id}"),
                        shape = RoundedCornerShape(14.dp),
                        color = bg,
                        border = BorderStroke(
                            width = if (selected) 1.dp else 0.75.dp,
                            color = if (selected) accent.copy(alpha = 0.6f)
                            else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = accent,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            if (!tab.badgeText.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            if (tab.isLiveAccent) BroadcastCrimson
                                            else accent.copy(alpha = 0.22f)
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = tab.badgeText,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (tab.isLiveAccent) Color.White else accent,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
            androidx.compose.material3.HorizontalDivider(
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            )
        }
    }
}

@Composable
fun StudioPanelCard(
    modifier: Modifier = Modifier,
    accentBorder: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val baseSurface = MaterialTheme.colorScheme.surface
    val cardModifier = if (accentBorder != null) {
        modifier.fillMaxWidth()
    } else {
        modifier.fillMaxWidth()
    }
    Card(
        modifier = cardModifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = baseSurface),
        border = BorderStroke(
            width = if (accentBorder != null) 1.dp else 0.75.dp,
            color = accentBorder?.copy(alpha = 0.55f) ?: MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (accentBorder != null) {
                        Modifier.background(
                            Brush.verticalGradient(
                                listOf(
                                    accentBorder.copy(alpha = 0.08f),
                                    Color.Transparent
                                )
                            )
                        )
                    } else {
                        Modifier
                    }
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
fun StudioSectionHeader(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/**
 * Friendly collapsible container for advanced settings so screens remain calm and uncluttered
 * while keeping every advanced feature a single smooth tap away.
 */
@Composable
fun StudioExpandableSection(
    title: String,
    subtitle: String? = null,
    initiallyExpanded: Boolean = false,
    accentColor: Color = ElectricCyan,
    trailingBadge: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220),
        label = "expand_chevron"
    )

    StudioPanelCard(accentBorder = if (expanded) accentColor.copy(alpha = 0.5f) else null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!trailingBadge.isNullOrBlank()) {
                    StatusLedBadge(label = trailingBadge, color = accentColor)
                }
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.rotate(rotation)
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(220)) + fadeIn(animationSpec = tween(180)),
            exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(animationSpec = tween(150))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content
            )
        }
    }
}

@Composable
fun StatusLedBadge(
    label: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.13f),
        border = BorderStroke(0.8.dp, color.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ModeSwitcherBar(
    currentMode: OperatingMode,
    onSelectMode: (OperatingMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f))
            .border(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OperatingMode.entries.forEach { mode ->
            val selected = mode == currentMode
            val accent = when (mode) {
                OperatingMode.MOBILE_ONLY -> SignalAmber
                OperatingMode.BUILT_IN_ANDROID -> StudioEmerald
                OperatingMode.MOBILE_PLUS_PC -> ElectricCyan
            }
            val bgColor by animateColorAsState(
                targetValue = if (selected) accent.copy(alpha = 0.18f) else Color.Transparent,
                animationSpec = tween(180),
                label = "mode_bg"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(bgColor)
                    .border(
                        width = if (selected) 1.dp else 0.dp,
                        color = if (selected) accent.copy(alpha = 0.65f) else Color.Transparent,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clickable { onSelectMode(mode) }
                    .testTag("mode_switch_${mode.name.lowercase()}")
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = mode.shortLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun TelemetryMetricTile(
    label: String,
    value: String,
    accent: Color = ElectricCyan,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Modern smooth studio audio level bar rendering genuine RMS dB (-60 dB to 0 dB).
 */
@Composable
fun AudioVuMeterBar(
    levelDb: Float,
    clipping: Boolean,
    modifier: Modifier = Modifier
) {
    val normalized = ((levelDb.coerceIn(-60f, 0f) + 60f) / 60f)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            val fillWidth = size.width * normalized
            val barBrush = Brush.horizontalGradient(
                colors = listOf(StudioEmerald, SignalAmber, BroadcastCrimson)
            )
            if (fillWidth > 0f) {
                drawRoundRect(
                    brush = barBrush,
                    topLeft = Offset.Zero,
                    size = Size(fillWidth, size.height),
                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (levelDb <= -58f) "Quiet" else String.format(Locale.US, "%.0f dB", levelDb),
                style = MaterialTheme.typography.labelSmall,
                color = if (clipping) BroadcastCrimson else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (clipping) {
                Text(
                    text = "Too loud — lower mic gain",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = BroadcastCrimson
                )
            }
        }
    }
}

@Composable
fun StudioBannerHost(
    banner: StudioBannerMessage?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = banner != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        if (banner != null) {
            val accent = if (banner.isError) BroadcastCrimson else ElectricCyan
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                shape = RoundedCornerShape(16.dp),
                color = if (banner.isError) Color(0xFF2B131A) else Color(0xFF102332),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = banner.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!banner.troubleshooting.isNullOrBlank()) {
                            Text(
                                text = "Helpful tip: ${banner.troubleshooting}",
                                style = MaterialTheme.typography.bodySmall,
                                color = accent
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp).testTag("dismiss_banner_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss notification", tint = accent)
                    }
                }
            }
        }
    }
}

fun formatDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0L)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return String.format(Locale.US, "%.1f %s", value, units[idx])
}

fun formatTimestamp(epochMs: Long): String {
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}

fun formatDateTime(epochMs: Long): String {
    val fmt = SimpleDateFormat("MMM d, yyyy • HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}

fun formatTransferSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "—"
    return "${formatBytes(bytesPerSec)}/s"
}

fun formatEtaSeconds(seconds: Long): String {
    if (seconds < 0L) return "—"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}
