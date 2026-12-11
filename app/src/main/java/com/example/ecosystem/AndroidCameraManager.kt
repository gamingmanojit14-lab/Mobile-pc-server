package com.example.ecosystem

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Build
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.model.OperatingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Dynamic Multi-Camera & Program/Preview Coordinator for Android local modes (Only Mobile & Termux).
 * Discovers real Camera2 lenses (Rear, Front, External HAL UVC), merges dynamically connected
 * Wireless Cameras and Gaming Screen Capture, and exposes Program/Preview frames for live composition
 * without interrupting active RTMP streaming on camera switches.
 */
class AndroidCameraManager(
    private val context: Context,
    private val inputRegistry: UnifiedInputRegistry,
    private val eventBus: EcosystemEventBus,
    private val onProgramFrame: ((Bitmap) -> Unit)? = null
) {
    private val _channels = MutableStateFlow<List<CameraChannelState>>(emptyList())
    val channels: StateFlow<List<CameraChannelState>> = _channels.asStateFlow()

    private val _programChannelId = MutableStateFlow<String?>(null)
    val programChannelId: StateFlow<String?> = _programChannelId.asStateFlow()

    private val _previewChannelId = MutableStateFlow<String?>(null)
    val previewChannelId: StateFlow<String?> = _previewChannelId.asStateFlow()

    private val _cameraPermissionGranted = MutableStateFlow(hasCameraPermission())
    val cameraPermissionGranted: StateFlow<Boolean> = _cameraPermissionGranted.asStateFlow()

    private val _latestProgramBitmap = MutableStateFlow<Bitmap?>(null)
    val latestProgramBitmap: StateFlow<Bitmap?> = _latestProgramBitmap.asStateFlow()

    private val _latestPreviewBitmap = MutableStateFlow<Bitmap?>(null)
    val latestPreviewBitmap: StateFlow<Bitmap?> = _latestPreviewBitmap.asStateFlow()

    private val channelFrames = ConcurrentHashMap<String, Bitmap>()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var activeCameraProvider: ProcessCameraProvider? = null
    private var activeBoundChannelId: String? = null
    private var activeBoundPreviewView: PreviewView? = null

    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun refreshPermission() {
        _cameraPermissionGranted.value = hasCameraPermission()
    }

    fun inspectHardwareCameras(ownerMode: OperatingMode, maxCap: Int): List<CameraChannelState> {
        refreshPermission()
        if (ownerMode == OperatingMode.MOBILE_PLUS_PC) {
            return emptyList()
        }
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return emptyList()

        val cameraIds = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        val permGranted = hasCameraPermission()
        val discovered = mutableListOf<CameraChannelState>()

        for (camId in cameraIds) {
            if (discovered.size >= maxCap.coerceAtLeast(1)) break
            val chars = runCatching { cm.getCameraCharacteristics(camId) }.getOrNull() ?: continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            val isExternal = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                facing == CameraCharacteristics.LENS_FACING_EXTERNAL
            val facingLabel = when (facing) {
                CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                CameraCharacteristics.LENS_FACING_BACK -> "Rear"
                else -> if (isExternal) "External USB" else "Camera #$camId"
            }
            val map: StreamConfigurationMap? = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes: Array<Size> = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
            val bestSize = sizes.firstOrNull { it.width == 1280 && it.height == 720 }
                ?: sizes.firstOrNull { it.width <= 1920 }
                ?: Size(1280, 720)
            val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val maxFps = fpsRanges?.maxOfOrNull { it.upper }?.coerceIn(15, 60) ?: 30
            val channelId = if (isExternal) "cam_usb_hal_$camId" else "cam_internal_$camId"
            val srcType = if (isExternal) InputSourceType.USB_CAMERA else InputSourceType.INTERNAL_CAMERA
            val label = if (isExternal) "USB Camera ($camId)" else "$facingLabel Camera ($camId)"

            val status = if (permGranted) InputConnectionStatus.AVAILABLE else InputConnectionStatus.PERMISSION_REQUIRED
            val channel = CameraChannelState(
                channelId = channelId,
                sourceId = channelId,
                label = label,
                sourceType = srcType,
                role = CameraRole.STANDBY,
                status = status,
                lensFacing = facingLabel,
                resolution = "${bestSize.width}x${bestSize.height}",
                fps = maxFps,
                isMirror = facing == CameraCharacteristics.LENS_FACING_FRONT
            )
            discovered += channel

            inputRegistry.registerOrUpdate(
                InputSource(
                    sourceId = channelId,
                    name = label,
                    type = srcType,
                    ownerMode = ownerMode,
                    connectionStatus = status,
                    videoCapability = VideoCapability(
                        supportedResolutions = sizes.take(4).map { "${it.width}x${it.height}" }
                            .ifEmpty { listOf("1280x720") },
                        maxFps = maxFps,
                        supportsPreview = true,
                        supportsLiveComposition = true
                    ),
                    resolution = channel.resolution,
                    fps = maxFps,
                    processingStatus = if (permGranted) "Camera2 Ready" else "Grant CAMERA permission"
                )
            )
        }

        mergeChannelsPreservingDynamic(discovered)
        return _channels.value
    }

    fun upsertExternalChannel(channel: CameraChannelState) {
        _channels.update { list ->
            val filtered = list.filterNot { it.channelId == channel.channelId }
            val role = assignRoleIfUnset(channel.channelId, filtered)
            (filtered + channel.copy(role = role)).let(::syncRoles)
        }
        ensureDefaultProgramAndPreview()
    }

    fun removeChannel(channelId: String) {
        channelFrames.remove(channelId)
        _channels.update { list ->
            list.filterNot { it.channelId == channelId }.let(::syncRoles)
        }
        if (_programChannelId.value == channelId) {
            _programChannelId.value = _channels.value.firstOrNull()?.channelId
        }
        if (_previewChannelId.value == channelId) {
            _previewChannelId.value = _channels.value.firstOrNull { it.channelId != _programChannelId.value }?.channelId
        }
        updateMonitorBitmaps()
    }

    fun switchProgramCamera(channelId: String) {
        val target = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        val oldProgram = _programChannelId.value
        _programChannelId.value = target.channelId
        if (_previewChannelId.value == target.channelId && oldProgram != null && oldProgram != target.channelId) {
            _previewChannelId.value = oldProgram
        }
        _channels.update(::syncRoles)
        updateMonitorBitmaps()
        eventBus.emit(EcosystemEvent.CameraSwitched(_programChannelId.value, _previewChannelId.value))
        eventBus.log("MultiCamera", "INFO", "Switched Program (Main) camera to '${target.label}' without dropping stream.")
    }

    fun setPreviewCamera(channelId: String) {
        val target = _channels.value.firstOrNull { it.channelId == channelId } ?: return
        _previewChannelId.value = target.channelId
        _channels.update(::syncRoles)
        updateMonitorBitmaps()
        eventBus.emit(EcosystemEvent.CameraSwitched(_programChannelId.value, _previewChannelId.value))
    }

    fun swapPreviewToProgram() {
        val nextProgram = _previewChannelId.value ?: return
        switchProgramCamera(nextProgram)
    }

    fun ingestExternalFrame(channelId: String, bitmap: Bitmap) {
        channelFrames[channelId] = bitmap
        val now = System.currentTimeMillis()
        _channels.update { list ->
            list.map {
                if (it.channelId == channelId) {
                    it.copy(
                        isReceivingFrames = true,
                        status = if (it.channelId == _programChannelId.value) {
                            InputConnectionStatus.ACTIVE_IN_PROGRAM
                        } else {
                            InputConnectionStatus.CONNECTED
                        },
                        lastFrameAtMs = now
                    )
                } else it
            }
        }
        if (channelId == _programChannelId.value) {
            _latestProgramBitmap.value = bitmap
            onProgramFrame?.invoke(bitmap)
        } else if (channelId == _previewChannelId.value) {
            _latestPreviewBitmap.value = bitmap
        }
    }

    fun getLatestFrameForChannel(channelId: String?): Bitmap? =
        if (channelId == null) null else channelFrames[channelId]

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    fun bindLivePreviewAndCapture(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        channelId: String
    ) {
        if (!hasCameraPermission()) {
            refreshPermission()
            return
        }
        // Avoid tearing down and restarting CameraX on every Compose recomposition for the same lens
        if (activeBoundChannelId == channelId && activeBoundPreviewView === previewView && activeCameraProvider != null) {
            return
        }
        val camId = when {
            channelId.startsWith("cam_internal_") -> channelId.removePrefix("cam_internal_")
            channelId.startsWith("cam_usb_hal_") -> channelId.removePrefix("cam_usb_hal_")
            else -> return
        }
        val shouldMirror = _channels.value.firstOrNull { it.channelId == channelId }?.isMirror == true

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            runCatching {
                val provider = providerFuture.get()
                activeCameraProvider = provider
                activeBoundChannelId = channelId
                activeBoundPreviewView = previewView
                provider.unbindAll()

                val selector = CameraSelector.Builder()
                    .addCameraFilter { infos ->
                        infos.filter { info ->
                            runCatching { Camera2CameraInfo.from(info).cameraId == camId }.getOrDefault(false)
                        }.ifEmpty { infos.take(1) }
                    }
                    .build()

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                // Use native RGBA_8888 output so device-specific YUV rowStride/pixelStride padding
                // never produces green vertical stripe corruption on real Android hardware.
                val analysis = ImageAnalysis.Builder()
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { imgAnalysis ->
                        imgAnalysis.setAnalyzer(analysisExecutor) { proxy ->
                            val bmp = try {
                                imageProxyToBitmap(proxy, mirrorHorizontal = shouldMirror)
                            } finally {
                                proxy.close()
                            }
                            if (bmp != null) {
                                ingestExternalFrame(channelId, bmp)
                            }
                        }
                    }

                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                _channels.update { list ->
                    list.map {
                        if (it.channelId == channelId) {
                            it.copy(status = InputConnectionStatus.CONNECTED, isReceivingFrames = true, lastError = null)
                        } else it
                    }
                }
            }.onFailure { err ->
                activeBoundChannelId = null
                activeBoundPreviewView = null
                _channels.update { list ->
                    list.map {
                        if (it.channelId == channelId) {
                            it.copy(status = InputConnectionStatus.ERROR, lastError = err.message)
                        } else it
                    }
                }
                eventBus.log("MultiCamera", "ERROR", "Failed binding CameraX channel $channelId: ${err.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun releaseCameraX() {
        runCatching { activeCameraProvider?.unbindAll() }
        activeBoundChannelId = null
        activeBoundPreviewView = null
    }

    fun shutdown() {
        releaseCameraX()
        channelFrames.clear()
        _latestProgramBitmap.value = null
        _latestPreviewBitmap.value = null
    }

    private fun mergeChannelsPreservingDynamic(hardwareList: List<CameraChannelState>) {
        _channels.update { existing ->
            val dynamic = existing.filter {
                it.sourceType == InputSourceType.WIRELESS_CAMERA ||
                    it.sourceType == InputSourceType.GAME_SCREEN_CAPTURE ||
                    (it.sourceType == InputSourceType.USB_CAMERA && !it.channelId.startsWith("cam_usb_hal_"))
            }
            val merged = (hardwareList + dynamic).distinctBy { it.channelId }
            merged
        }
        ensureDefaultProgramAndPreview()
        _channels.update(::syncRoles)
    }

    private fun assignRoleIfUnset(channelId: String, others: List<CameraChannelState>): CameraRole {
        if (_programChannelId.value == null && others.isEmpty()) {
            _programChannelId.value = channelId
            return CameraRole.PROGRAM
        }
        if (_previewChannelId.value == null && channelId != _programChannelId.value) {
            _previewChannelId.value = channelId
            return CameraRole.PREVIEW
        }
        return CameraRole.STANDBY
    }

    private fun ensureDefaultProgramAndPreview() {
        val list = _channels.value
        if (list.isEmpty()) return
        if (_programChannelId.value == null || list.none { it.channelId == _programChannelId.value }) {
            _programChannelId.value = list.first().channelId
        }
        if (_previewChannelId.value == null || list.none { it.channelId == _previewChannelId.value }) {
            _previewChannelId.value = list.firstOrNull { it.channelId != _programChannelId.value }?.channelId
        }
    }

    private fun syncRoles(list: List<CameraChannelState>): List<CameraChannelState> {
        val prog = _programChannelId.value
        val prev = _previewChannelId.value
        return list.map { ch ->
            val role = when (ch.channelId) {
                prog -> CameraRole.PROGRAM
                prev -> CameraRole.PREVIEW
                else -> CameraRole.STANDBY
            }
            ch.copy(role = role)
        }
    }

    private fun updateMonitorBitmaps() {
        _latestProgramBitmap.value = _programChannelId.value?.let { channelFrames[it] }
        _latestPreviewBitmap.value = _previewChannelId.value?.let { channelFrames[it] }
    }

    private fun imageProxyToBitmap(image: ImageProxy, mirrorHorizontal: Boolean): Bitmap? {
        return runCatching {
            val decoded: Bitmap = when {
                image.format == android.graphics.PixelFormat.RGBA_8888 -> {
                    image.toBitmap()
                }
                image.format == ImageFormat.YUV_420_888 && image.planes.size >= 3 -> {
                    runCatching { image.toBitmap() }.getOrElse {
                        val nv21 = yuv420888ToNv21(
                            width = image.width,
                            height = image.height,
                            yPlane = image.planes[0],
                            uPlane = image.planes[1],
                            vPlane = image.planes[2]
                        )
                        val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
                        val out = ByteArrayOutputStream()
                        yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 85, out)
                        val raw = out.toByteArray()
                        BitmapFactory.decodeByteArray(raw, 0, raw.size)
                            ?: return@runCatching null
                    }
                }
                else -> image.toBitmap()
            }

            val rot = image.imageInfo.rotationDegrees
            if (rot == 0 && !mirrorHorizontal) {
                decoded
            } else {
                val matrix = Matrix().apply {
                    if (rot != 0) postRotate(rot.toFloat())
                    if (mirrorHorizontal) postScale(-1f, 1f)
                }
                val transformed = Bitmap.createBitmap(
                    decoded,
                    0,
                    0,
                    decoded.width,
                    decoded.height,
                    matrix,
                    true
                )
                if (transformed !== decoded) {
                    decoded.recycle()
                }
                transformed
            }
        }.getOrNull()
    }

    companion object {
        /**
         * Stride-safe YUV_420_888 -> NV21 packing respecting arbitrary sensor rowStride & pixelStride
         * padding so frames never exhibit green/purple vertical striping on any Android hardware.
         */
        internal fun yuv420888ToNv21(
            width: Int,
            height: Int,
            yPlane: ImageProxy.PlaneProxy,
            uPlane: ImageProxy.PlaneProxy,
            vPlane: ImageProxy.PlaneProxy
        ): ByteArray {
            val yBuffer = yPlane.buffer.duplicate().apply { rewind() }
            val uBuffer = uPlane.buffer.duplicate().apply { rewind() }
            val vBuffer = vPlane.buffer.duplicate().apply { rewind() }
            return packYuv420888ToNv21(
                width = width,
                height = height,
                yBytes = ByteArray(yBuffer.remaining()).also { yBuffer.get(it) },
                yRowStride = yPlane.rowStride,
                yPixelStride = yPlane.pixelStride,
                uBytes = ByteArray(uBuffer.remaining()).also { uBuffer.get(it) },
                uRowStride = uPlane.rowStride,
                uPixelStride = uPlane.pixelStride,
                vBytes = ByteArray(vBuffer.remaining()).also { vBuffer.get(it) },
                vRowStride = vPlane.rowStride,
                vPixelStride = vPlane.pixelStride
            )
        }

        internal fun packYuv420888ToNv21(
            width: Int,
            height: Int,
            yBytes: ByteArray,
            yRowStride: Int,
            yPixelStride: Int,
            uBytes: ByteArray,
            uRowStride: Int,
            uPixelStride: Int,
            vBytes: ByteArray,
            vRowStride: Int,
            vPixelStride: Int
        ): ByteArray {
            val ySize = width * height
            val nv21 = ByteArray(ySize + (width * height) / 2)

            var dstPos = 0
            if (yPixelStride == 1 && yRowStride == width) {
                System.arraycopy(yBytes, 0, nv21, 0, minOf(ySize, yBytes.size))
                dstPos = ySize
            } else {
                for (row in 0 until height) {
                    val rowStart = row * yRowStride
                    if (yPixelStride == 1) {
                        val copyLen = minOf(width, yBytes.size - rowStart).coerceAtLeast(0)
                        if (copyLen > 0) System.arraycopy(yBytes, rowStart, nv21, dstPos, copyLen)
                        dstPos += width
                    } else {
                        for (col in 0 until width) {
                            val srcIdx = rowStart + col * yPixelStride
                            nv21[dstPos++] = if (srcIdx < yBytes.size) yBytes[srcIdx] else 0
                        }
                    }
                }
            }

            val chromaHeight = height / 2
            val chromaWidth = width / 2
            var uvDst = ySize
            for (row in 0 until chromaHeight) {
                val uRowStart = row * uRowStride
                val vRowStart = row * vRowStride
                for (col in 0 until chromaWidth) {
                    val vIdx = vRowStart + col * vPixelStride
                    val uIdx = uRowStart + col * uPixelStride
                    if (uvDst + 1 < nv21.size) {
                        nv21[uvDst++] = if (vIdx < vBytes.size) vBytes[vIdx] else 128.toByte()
                        nv21[uvDst++] = if (uIdx < uBytes.size) uBytes[uIdx] else 128.toByte()
                    }
                }
            }
            return nv21
        }
    }
}
