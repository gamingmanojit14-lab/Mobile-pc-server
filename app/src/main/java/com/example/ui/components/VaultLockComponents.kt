package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.security.SecretVaultManager
import com.example.security.VaultAuthResult
import com.example.security.VaultLockType
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.StudioEmerald
import kotlinx.coroutines.delay
import kotlin.math.hypot

/**
 * Interactive 3x3 Pattern Lock pad with smooth drag-to-connect, automatic midpoint selection,
 * glowing active line, haptic ticks, and error feedback.
 */
@Composable
fun PatternLockPad(
    onPatternComplete: (String) -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    enabled: Boolean = true,
    accentColor: Color = ElectricCyan
) {
    val haptics = LocalHapticFeedback.current
    val selectedNodes = remember { mutableStateListOf<Int>() }
    var pointerPosition by remember { mutableStateOf<Offset?>(null) }
    var padSizePx by remember { mutableStateOf(0f) }

    val lineColor = if (isError) BroadcastCrimson else accentColor
    val idleDotColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f)
    val ringBgColor = lineColor.copy(alpha = 0.16f)

    LaunchedEffect(isError) {
        if (isError) {
            delay(500L)
            selectedNodes.clear()
            pointerPosition = null
        }
    }

    fun nodeCenter(index: Int, width: Float): Offset {
        val row = index / 3
        val col = index % 3
        val step = width / 3f
        return Offset(step * col + step / 2f, step * row + step / 2f)
    }

    fun hitTestNode(pos: Offset, width: Float): Int? {
        if (width <= 0f) return null
        val threshold = (width / 3f) * 0.40f
        for (i in 0..8) {
            val c = nodeCenter(i, width)
            if (hypot(pos.x - c.x, pos.y - c.y) <= threshold) return i
        }
        return null
    }

    fun intermediateNode(from: Int, to: Int): Int? {
        val r1 = from / 3
        val c1 = from % 3
        val r2 = to / 3
        val c2 = to % 3
        return if ((r1 + r2) % 2 == 0 && (c1 + c2) % 2 == 0) {
            val mr = (r1 + r2) / 2
            val mc = (c1 + c2) / 2
            val mid = mr * 3 + mc
            if (mid != from && mid != to) mid else null
        } else null
    }

    fun appendNode(index: Int) {
        if (selectedNodes.contains(index)) return
        val last = selectedNodes.lastOrNull()
        if (last != null) {
            val mid = intermediateNode(last, index)
            if (mid != null && !selectedNodes.contains(mid)) {
                selectedNodes.add(mid)
            }
        }
        selectedNodes.add(index)
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Surface(
        modifier = modifier
            .widthIn(max = 276.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .testTag("vault_pattern_pad"),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, if (isError) BroadcastCrimson.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .padding(14.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { start ->
                            padSizePx = size.width.toFloat()
                            selectedNodes.clear()
                            pointerPosition = start
                            hitTestNode(start, padSizePx)?.let { appendNode(it) }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val pos = change.position
                            pointerPosition = pos
                            hitTestNode(pos, padSizePx)?.let { appendNode(it) }
                        },
                        onDragEnd = {
                            val result = SecretVaultManager.formatPatternNodes(selectedNodes.toList())
                            pointerPosition = null
                            if (selectedNodes.isNotEmpty()) {
                                onPatternComplete(result)
                                selectedNodes.clear()
                            }
                        },
                        onDragCancel = {
                            pointerPosition = null
                            selectedNodes.clear()
                        }
                    )
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        padSizePx = size.width.toFloat()
                        hitTestNode(offset, padSizePx)?.let {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
        ) {
            val w = size.width
            padSizePx = w
            val strokePx = 7.dp.toPx()

            // Draw connecting lines between selected nodes
            for (i in 0 until selectedNodes.size - 1) {
                val p1 = nodeCenter(selectedNodes[i], w)
                val p2 = nodeCenter(selectedNodes[i + 1], w)
                drawLine(
                    color = lineColor.copy(alpha = 0.85f),
                    start = p1,
                    end = p2,
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round
                )
            }

            // Draw trailing live line to user's finger
            val lastNode = selectedNodes.lastOrNull()
            val pointer = pointerPosition
            if (lastNode != null && pointer != null) {
                drawLine(
                    color = lineColor.copy(alpha = 0.45f),
                    start = nodeCenter(lastNode, w),
                    end = pointer,
                    strokeWidth = strokePx * 0.75f,
                    cap = StrokeCap.Round
                )
            }

            // Draw 3x3 nodes
            for (i in 0..8) {
                val center = nodeCenter(i, w)
                val isSelected = selectedNodes.contains(i)
                if (isSelected) {
                    drawCircle(
                        color = ringBgColor,
                        radius = 22.dp.toPx(),
                        center = center
                    )
                    drawCircle(
                        color = lineColor,
                        radius = 22.dp.toPx(),
                        center = center,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = lineColor,
                        radius = 8.dp.toPx(),
                        center = center
                    )
                } else {
                    drawCircle(
                        color = idleDotColor.copy(alpha = 0.22f),
                        radius = 12.dp.toPx(),
                        center = center
                    )
                    drawCircle(
                        color = idleDotColor,
                        radius = 5.5.dp.toPx(),
                        center = center
                    )
                }
            }
        }
    }
}

/**
 * Tactile numeric PIN keypad with dot preview and confirm button.
 */
@Composable
fun PinLockPad(
    pin: String,
    onPinChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    minLength: Int = 4,
    maxLength: Int = 8,
    enabled: Boolean = true,
    isError: Boolean = false,
    accentColor: Color = ElectricCyan,
    submitLabel: String = "Unlock"
) {
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // PIN Dot Indicator Row
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 4.dp)
        ) {
            val totalDots = maxOf(minLength, pin.length).coerceAtMost(maxLength)
            repeat(totalDots) { idx ->
                val filled = idx < pin.length
                val dotColor = when {
                    isError -> BroadcastCrimson
                    filled -> accentColor
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                }
                Box(
                    modifier = Modifier
                        .size(if (filled) 15.dp else 13.dp)
                        .clip(CircleShape)
                        .background(if (filled) dotColor else Color.Transparent)
                        .let { mod ->
                            if (!filled) mod.background(dotColor.copy(alpha = 0.22f)) else mod
                        }
                )
            }
        }

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("CLEAR", "0", "BACK")
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { row ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    row.forEach { key ->
                        when (key) {
                            "CLEAR" -> {
                                Surface(
                                    modifier = Modifier
                                        .size(62.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = enabled && pin.isNotEmpty()) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onPinChange("")
                                        }
                                        .testTag("vault_pin_clear"),
                                    shape = CircleShape,
                                    color = Color.Transparent
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "C",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (pin.isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                        )
                                    }
                                }
                            }
                            "BACK" -> {
                                Surface(
                                    modifier = Modifier
                                        .size(62.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = enabled && pin.isNotEmpty()) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onPinChange(pin.dropLast(1))
                                        }
                                        .testTag("vault_pin_backspace"),
                                    shape = CircleShape,
                                    color = Color.Transparent
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                                            contentDescription = "Delete digit",
                                            tint = if (pin.isNotEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                            else -> {
                                Surface(
                                    modifier = Modifier
                                        .size(62.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = enabled && pin.length < maxLength) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onPinChange(pin + key)
                                        }
                                        .testTag("vault_pin_key_$key"),
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = key,
                                            style = MaterialTheme.typography.titleLarge.copy(
                                                fontSize = 22.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = { onSubmit(pin) },
            enabled = enabled && pin.length >= minLength,
            modifier = Modifier
                .widthIn(min = 180.dp)
                .height(48.dp)
                .testTag("vault_pin_submit"),
            colors = ButtonDefaults.buttonColors(containerColor = accentColor)
        ) {
            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(submitLabel)
        }
    }
}

@Composable
fun PasswordLockInput(
    password: String,
    onPasswordChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    label: String = "Enter Password",
    submitLabel: String = "Unlock",
    enabled: Boolean = true,
    isError: Boolean = false,
    accentColor: Color = ElectricCyan
) {
    var visible by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text(label) },
            singleLine = true,
            isError = isError,
            enabled = enabled,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (visible) "Hide password" else "Show password"
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (password.trim().length >= 4 && enabled) onSubmit(password)
                }
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vault_password_input")
        )

        Button(
            onClick = { onSubmit(password) },
            enabled = enabled && password.trim().length >= 4,
            colors = ButtonDefaults.buttonColors(containerColor = accentColor),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("vault_password_submit")
        ) {
            Text(submitLabel)
        }
    }
}

@Composable
fun LockTypeSelectorRow(
    selected: VaultLockType,
    onSelect: (VaultLockType) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        VaultLockType.entries.forEach { type ->
            val icon = when (type) {
                VaultLockType.PIN -> Icons.Default.Dialpad
                VaultLockType.PASSWORD -> Icons.Default.Password
                VaultLockType.PATTERN -> Icons.Default.GridOn
            }
            val shortLabel = when (type) {
                VaultLockType.PIN -> "PIN"
                VaultLockType.PASSWORD -> "Password"
                VaultLockType.PATTERN -> "Pattern"
            }
            FilterChip(
                selected = selected == type,
                onClick = { onSelect(type) },
                label = { Text(shortLabel, maxLines = 1) },
                leadingIcon = {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("vault_lock_type_${type.name.lowercase()}")
            )
        }
    }
}

@Composable
fun CooldownTickerBanner(
    lockoutUntilMs: Long,
    onExpired: () -> Unit
) {
    var remainingSeconds by remember(lockoutUntilMs) {
        mutableIntStateOf(((lockoutUntilMs - System.currentTimeMillis() + 999L) / 1000L).toInt().coerceAtLeast(0))
    }

    LaunchedEffect(lockoutUntilMs) {
        while (remainingSeconds > 0) {
            delay(500L)
            val next = ((lockoutUntilMs - System.currentTimeMillis() + 999L) / 1000L).toInt().coerceAtLeast(0)
            remainingSeconds = next
        }
        onExpired()
    }

    if (remainingSeconds > 0) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = BroadcastCrimson.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, BroadcastCrimson.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Too many attempts. Try again in ${remainingSeconds}s.",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = BroadcastCrimson,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
    }
}

/**
 * Dialog to set up or change the outer Secret Vault lock (PIN / Password / Pattern) with confirmation step.
 */
@Composable
fun VaultSetupDialog(
    title: String,
    subtitle: String,
    initialType: VaultLockType = VaultLockType.PIN,
    onDismiss: () -> Unit,
    onSave: (VaultLockType, String) -> VaultAuthResult
) {
    var selectedType by remember { mutableStateOf(initialType) }
    var firstSecret by remember(selectedType) { mutableStateOf("") }
    var draftInput by remember(selectedType) { mutableStateOf("") }
    var errorMsg by remember(selectedType) { mutableStateOf<String?>(null) }
    var isPatternError by remember { mutableStateOf(false) }

    val confirming = firstSecret.isNotEmpty()

    fun handleEntry(raw: String) {
        val normalized = SecretVaultManager.normalizeAndValidate(selectedType, raw)
        if (normalized == null) {
            errorMsg = SecretVaultManager.validationHintFor(selectedType)
            isPatternError = selectedType == VaultLockType.PATTERN
            return
        }
        if (!confirming) {
            firstSecret = normalized
            draftInput = ""
            errorMsg = null
            isPatternError = false
        } else {
            if (normalized != firstSecret) {
                errorMsg = "Entries didn't match. Please try again."
                isPatternError = selectedType == VaultLockType.PATTERN
                draftInput = ""
                return
            }
            when (val res = onSave(selectedType, normalized)) {
                is VaultAuthResult.Success -> onDismiss()
                is VaultAuthResult.ValidationError -> errorMsg = res.message
                is VaultAuthResult.WrongCredential -> errorMsg = "Could not verify lock."
                is VaultAuthResult.LockedOut -> errorMsg = "Locked out for ${res.remainingSeconds}s."
                is VaultAuthResult.HardLocked -> errorMsg = "Vault locked. Verify by your Face ID."
                is VaultAuthResult.NotConfigured -> errorMsg = "Please try again."
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (confirming) "Confirm your ${selectedType.label.lowercase()} to finish." else subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                if (!confirming) {
                    LockTypeSelectorRow(
                        selected = selectedType,
                        onSelect = { selectedType = it }
                    )
                }

                when (selectedType) {
                    VaultLockType.PIN -> {
                        PinLockPad(
                            pin = draftInput,
                            onPinChange = {
                                draftInput = it
                                errorMsg = null
                            },
                            onSubmit = { handleEntry(it) },
                            submitLabel = if (confirming) "Save PIN" else "Continue",
                            isError = errorMsg != null
                        )
                    }
                    VaultLockType.PASSWORD -> {
                        PasswordLockInput(
                            password = draftInput,
                            onPasswordChange = {
                                draftInput = it
                                errorMsg = null
                            },
                            onSubmit = { handleEntry(it) },
                            label = if (confirming) "Re-enter password" else "Create password",
                            submitLabel = if (confirming) "Save Password" else "Continue",
                            isError = errorMsg != null
                        )
                    }
                    VaultLockType.PATTERN -> {
                        Text(
                            text = if (confirming) "Draw the same pattern again" else "Draw a pattern (min 4 dots)",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricCyan
                        )
                        PatternLockPad(
                            onPatternComplete = { pattern ->
                                errorMsg = null
                                isPatternError = false
                                handleEntry(pattern)
                            },
                            isError = isPatternError
                        )
                    }
                }

                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = BroadcastCrimson,
                        textAlign = TextAlign.Center
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) {
                    TextButton(onClick = {
                        firstSecret = ""
                        draftInput = ""
                        errorMsg = null
                        isPatternError = false
                    }) {
                        Text("Start Over")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    )
}

/**
 * Focused dialog to set up or change the inner Hidden Section Pattern Lock.
 */
@Composable
fun HiddenPatternSetupDialog(
    title: String = "Set Hidden Section Pattern",
    subtitle: String = "Draw a separate pattern to lock your deepest hidden videos inside the Secret Vault.",
    onDismiss: () -> Unit,
    onSave: (String) -> VaultAuthResult
) {
    var firstPattern by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isPatternError by remember { mutableStateOf(false) }

    val confirming = firstPattern.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (confirming) "Draw the same pattern again to confirm." else subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                StatusLedBadge(
                    label = if (confirming) "STEP 2 OF 2" else "STEP 1 OF 2",
                    color = if (confirming) StudioEmerald else SignalAmber
                )
                PatternLockPad(
                    accentColor = SignalAmber,
                    isError = isPatternError,
                    onPatternComplete = { raw ->
                        val valid = SecretVaultManager.normalizeAndValidate(VaultLockType.PATTERN, raw)
                        if (valid == null) {
                            errorMsg = "Connect at least 4 dots."
                            isPatternError = true
                            return@PatternLockPad
                        }
                        if (!confirming) {
                            firstPattern = valid
                            errorMsg = null
                            isPatternError = false
                        } else if (valid != firstPattern) {
                            errorMsg = "Patterns didn't match. Draw again."
                            isPatternError = true
                        } else {
                            when (val res = onSave(valid)) {
                                is VaultAuthResult.Success -> onDismiss()
                                is VaultAuthResult.ValidationError -> {
                                    errorMsg = res.message
                                    isPatternError = true
                                }
                                else -> {
                                    errorMsg = "Could not save pattern."
                                    isPatternError = true
                                }
                            }
                        }
                    }
                )
                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = BroadcastCrimson,
                        textAlign = TextAlign.Center
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) {
                    TextButton(onClick = {
                        firstPattern = ""
                        errorMsg = null
                        isPatternError = false
                    }) {
                        Text("Redraw")
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}
