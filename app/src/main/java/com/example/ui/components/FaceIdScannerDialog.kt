package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.security.FaceBiometricMatcher
import com.example.security.FaceDescriptor
import com.example.security.FaceIdTemplate
import com.example.ui.theme.BroadcastCrimson
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.StudioEmerald
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class FaceIdScanMode {
    ENROLL,
    VERIFY
}

/**
 * Native phone-style circular Face ID scanner powered by CameraX front camera and
 * offline on-device ML Kit Face Detection.
 *
 * - ENROLL: Captures multiple aligned face samples and returns a mathematical [FaceIdTemplate].
 *           Zero raw face photos are ever saved to disk.
 * - VERIFY: Compares live camera frames against the enrolled [FaceIdTemplate] and invokes
 *           [onVerified] only after consecutive high-confidence matches.
 */
@Composable
fun FaceIdScannerDialog(
    mode: FaceIdScanMode,
    enrolledTemplate: FaceIdTemplate? = null,
    onDismiss: () -> Unit,
    onEnrolled: (FaceIdTemplate) -> Unit = {},
    onVerified: () -> Unit = {},
    skipLabel: String? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var statusText by remember(mode) {
        mutableStateOf(
            if (mode == FaceIdScanMode.ENROLL) "Position your face inside the circle"
            else "Look at the camera to verify your Face ID"
        )
    }
    var scanProgress by remember { mutableFloatStateOf(0f) }
    var isSuccess by remember { mutableStateOf(false) }
    var isFailed by remember { mutableStateOf(false) }
    var retryNonce by remember { mutableIntStateOf(0) }

    val enrollSamples = remember(retryNonce) { mutableStateListOf<FaceDescriptor>() }
    val verifyMatchStreak = remember(retryNonce) { mutableIntStateOf(0) }
    val verifyRejectCount = remember(retryNonce) { mutableIntStateOf(0) }
    val isProcessingFrame = remember { AtomicBoolean(false) }
    var lastAcceptedAtMs by remember(retryNonce) { mutableStateOf(0L) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            cameraError = "Camera permission is required for Face ID scanning."
        }
    }

    val detector = remember {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.22f)
            .build()
        FaceDetection.getClient(options)
    }

    DisposableEffect(detector) {
        onDispose { runCatching { detector.close() } }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(isSuccess) {
        if (isSuccess) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            delay(850L)
            if (mode == FaceIdScanMode.VERIFY) {
                onVerified()
            }
        }
    }

    val ringTransition = rememberInfiniteTransition(label = "face_ring")
    val sweepAngle by ringTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep"
    )

    val ringAccent = when {
        isSuccess -> StudioEmerald
        isFailed -> BroadcastCrimson
        else -> ElectricCyan
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .testTag("face_id_scanner_dialog"),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ringAccent.copy(alpha = 0.45f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Face,
                            contentDescription = null,
                            tint = ringAccent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = if (mode == FaceIdScanMode.ENROLL) "Set Up Custom Face ID" else "Verify by Face ID",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close scanner")
                    }
                }

                // Circular mobile-style biometric scanner ring
                Box(
                    modifier = Modifier.size(264.dp),
                    contentAlignment = Alignment.Center
                ) {
                    // Camera preview clipped in center circle
                    Box(
                        modifier = Modifier
                            .size(216.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF0A0D12)),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            !hasCameraPermission || cameraError != null -> {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(16.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.VideocamOff,
                                        contentDescription = "Camera unavailable",
                                        tint = BroadcastCrimson,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Text(
                                        text = cameraError ?: "Allow camera access to scan your face.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                            else -> {
                                FaceIdCameraPreview(
                                    lifecycleOwner = lifecycleOwner,
                                    active = !isSuccess && !isFailed,
                                    onError = { cameraError = it },
                                    onFrame = { uprightBitmap, finishFrame ->
                                        if (isSuccess || isFailed || !isProcessingFrame.compareAndSet(false, true)) {
                                            uprightBitmap.recycle()
                                            finishFrame()
                                            return@FaceIdCameraPreview
                                        }
                                        val now = System.currentTimeMillis()
                                        if (now - lastAcceptedAtMs < 240L) {
                                            uprightBitmap.recycle()
                                            isProcessingFrame.set(false)
                                            finishFrame()
                                            return@FaceIdCameraPreview
                                        }

                                        val inputImage = InputImage.fromBitmap(uprightBitmap, 0)
                                        detector.process(inputImage)
                                            .addOnSuccessListener { faces ->
                                                when {
                                                    faces.isEmpty() -> {
                                                        statusText = "Position your face inside the circle"
                                                        if (mode == FaceIdScanMode.VERIFY) verifyMatchStreak.intValue = 0
                                                    }
                                                    faces.size > 1 -> {
                                                        statusText = "Only one face should be in front of the camera"
                                                        if (mode == FaceIdScanMode.VERIFY) verifyMatchStreak.intValue = 0
                                                    }
                                                    else -> {
                                                        val face = faces.first()
                                                        val qualityMsg = FaceBiometricMatcher.checkFaceQuality(
                                                            face = face,
                                                            frameWidth = uprightBitmap.width,
                                                            frameHeight = uprightBitmap.height
                                                        )
                                                        if (qualityMsg != null) {
                                                            statusText = qualityMsg
                                                        } else {
                                                            val descriptor = FaceBiometricMatcher.extractDescriptor(face, uprightBitmap)
                                                            if (descriptor != null) {
                                                                lastAcceptedAtMs = now
                                                                if (mode == FaceIdScanMode.ENROLL) {
                                                                    enrollSamples.add(descriptor)
                                                                    val pct = (enrollSamples.size.toFloat() / FaceBiometricMatcher.MIN_ENROLL_SAMPLES.toFloat())
                                                                        .coerceIn(0f, 1f)
                                                                    scanProgress = pct
                                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                    statusText = when {
                                                                        enrollSamples.size < 3 -> "Hold still… scanning (${enrollSamples.size}/${FaceBiometricMatcher.MIN_ENROLL_SAMPLES})"
                                                                        enrollSamples.size < 6 -> "Keep looking steadily (${enrollSamples.size}/${FaceBiometricMatcher.MIN_ENROLL_SAMPLES})"
                                                                        else -> "Almost done… (${enrollSamples.size}/${FaceBiometricMatcher.MIN_ENROLL_SAMPLES})"
                                                                    }
                                                                    if (enrollSamples.size >= FaceBiometricMatcher.MIN_ENROLL_SAMPLES) {
                                                                        val template = FaceBiometricMatcher.buildTemplate(enrollSamples.toList())
                                                                        if (template != null) {
                                                                            isSuccess = true
                                                                            statusText = "Face ID registered successfully!"
                                                                            onEnrolled(template)
                                                                        } else {
                                                                            isFailed = true
                                                                            statusText = "Could not build face template. Please try again."
                                                                        }
                                                                    }
                                                                } else {
                                                                    val target = enrolledTemplate
                                                                    if (target == null) {
                                                                        isFailed = true
                                                                        statusText = "No Face ID enrolled yet."
                                                                    } else {
                                                                        val score = FaceBiometricMatcher.compare(target, descriptor)
                                                                        if (score.isMatch) {
                                                                            verifyMatchStreak.intValue += 1
                                                                            verifyRejectCount.intValue = 0
                                                                            scanProgress = (verifyMatchStreak.intValue.toFloat() /
                                                                                FaceBiometricMatcher.REQUIRED_VERIFY_STREAK.toFloat())
                                                                                .coerceIn(0f, 1f)
                                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                            if (verifyMatchStreak.intValue >= FaceBiometricMatcher.REQUIRED_VERIFY_STREAK) {
                                                                                isSuccess = true
                                                                                statusText = "Face ID verified! Unlocking Vault…"
                                                                            } else {
                                                                                statusText = "Matching your face…"
                                                                            }
                                                                        } else {
                                                                            verifyMatchStreak.intValue = 0
                                                                            verifyRejectCount.intValue += 1
                                                                            scanProgress = 0.08f
                                                                            statusText = "Face not recognized — stay centered"
                                                                            if (verifyRejectCount.intValue >= 14) {
                                                                                isFailed = true
                                                                                statusText = "Face ID didn't match. Check lighting and try again."
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            .addOnFailureListener {
                                                statusText = "Hold still while camera adjusts…"
                                            }
                                            .addOnCompleteListener {
                                                uprightBitmap.recycle()
                                                isProcessingFrame.set(false)
                                                finishFrame()
                                            }
                                    }
                                )
                            }
                        }

                        if (isSuccess) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(StudioEmerald.copy(alpha = 0.25f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Face ID success",
                                    tint = StudioEmerald,
                                    modifier = Modifier.size(68.dp)
                                )
                            }
                        }
                    }

                    // 60-tick radial mobile-style Face ID ring overlay
                    Canvas(modifier = Modifier.size(258.dp)) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val innerRadius = size.minDimension / 2f - 14.dp.toPx()
                        val outerRadius = size.minDimension / 2f - 3.dp.toPx()
                        val tickCount = 60
                        val litTicks = (tickCount * scanProgress).toInt()

                        for (i in 0 until tickCount) {
                            val angleDeg = (i * (360f / tickCount)) - 90f
                            val rad = angleDeg * (PI / 180.0)
                            val start = Offset(
                                x = center.x + (innerRadius * cos(rad)).toFloat(),
                                y = center.y + (innerRadius * sin(rad)).toFloat()
                            )
                            val end = Offset(
                                x = center.x + (outerRadius * cos(rad)).toFloat(),
                                y = center.y + (outerRadius * sin(rad)).toFloat()
                            )
                            val isLit = isSuccess || i < litTicks
                            drawLine(
                                color = when {
                                    isLit -> ringAccent
                                    isFailed -> BroadcastCrimson.copy(alpha = 0.4f)
                                    else -> Color.White.copy(alpha = 0.22f)
                                },
                                start = start,
                                end = end,
                                strokeWidth = if (isLit) 3.5.dp.toPx() else 2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        if (!isSuccess && !isFailed && hasCameraPermission && cameraError == null) {
                            drawArc(
                                color = ringAccent.copy(alpha = 0.55f),
                                startAngle = sweepAngle,
                                sweepAngle = 68f,
                                useCenter = false,
                                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }
                }

                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = when {
                        isSuccess -> StudioEmerald
                        isFailed -> BroadcastCrimson
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    textAlign = TextAlign.Center
                )

                Text(
                    text = if (mode == FaceIdScanMode.ENROLL) {
                        "Stored only inside this app as an encrypted mathematical template — no photos are saved."
                    } else {
                        "Keep your face evenly lit and look straight ahead."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    if (!hasCameraPermission) {
                        Button(
                            onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Allow Camera")
                        }
                    } else if (isFailed || cameraError != null) {
                        Button(
                            onClick = {
                                cameraError = null
                                isFailed = false
                                scanProgress = 0f
                                lastAcceptedAtMs = 0L
                                statusText = if (mode == FaceIdScanMode.ENROLL) {
                                    "Position your face inside the circle"
                                } else {
                                    "Look at the camera to verify your Face ID"
                                }
                                retryNonce++
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("face_id_retry_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Try Again")
                        }
                    }

                    if (skipLabel != null && !isSuccess) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text(skipLabel)
                        }
                    } else if (!isSuccess) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun FaceIdCameraPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    active: Boolean,
    onError: (String) -> Unit,
    onFrame: (Bitmap, () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(lifecycleOwner, active) {
        if (!active) {
            onDispose { }
        } else {
            val providerFuture = ProcessCameraProvider.getInstance(context)
            var provider: ProcessCameraProvider? = null
            providerFuture.addListener({
                runCatching {
                    val cameraProvider = providerFuture.get()
                    provider = cameraProvider
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    analysis.setAnalyzer(executor) { imageProxy ->
                        val bitmap = imageProxyToUprightBitmap(imageProxy)
                        if (bitmap != null) {
                            onFrame(bitmap) { imageProxy.close() }
                        } else {
                            imageProxy.close()
                        }
                    }
                    val selector = if (cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                }.onFailure { ex ->
                    onError("Front camera could not start: ${ex.message ?: "unavailable"}")
                }
            }, ContextCompat.getMainExecutor(context))

            onDispose {
                runCatching { provider?.unbindAll() }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { executor.shutdown() }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize()
    )
}

private fun imageProxyToUprightBitmap(imageProxy: ImageProxy): Bitmap? {
    return runCatching {
        val raw = imageProxy.toBitmap()
        val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()
        if (rotation == 0f) {
            raw
        } else {
            val matrix = Matrix().apply { postRotate(rotation) }
            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (rotated !== raw) raw.recycle()
            rotated
        }
    }.getOrNull()
}
