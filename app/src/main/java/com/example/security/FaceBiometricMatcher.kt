package com.example.security

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Compact mathematical biometric descriptor extracted from a single live camera frame.
 * Never contains raw photos — only normalized geometric ratios and a tiny 8x8 luminance signature.
 */
data class FaceDescriptor(
    val geometric: FloatArray,
    val appearance: FloatArray
)

/**
 * Persisted enrolled custom Face ID template computed from the centroid of multiple scan frames.
 */
data class FaceIdTemplate(
    val version: Int = TEMPLATE_VERSION,
    val sampleCount: Int,
    val geometric: FloatArray,
    val appearance: FloatArray,
    val enrolledAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): String = JSONObject().apply {
        put("v", version)
        put("n", sampleCount)
        put("t", enrolledAtMs)
        put("g", JSONArray().apply { geometric.forEach { put(it.toDouble()) } })
        put("a", JSONArray().apply { appearance.forEach { put(it.toDouble()) } })
    }.toString()

    companion object {
        const val TEMPLATE_VERSION = 1

        fun fromJson(raw: String?): FaceIdTemplate? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                val gArr = obj.getJSONArray("g")
                val aArr = obj.getJSONArray("a")
                val g = FloatArray(gArr.length()) { i -> gArr.getDouble(i).toFloat() }
                val a = FloatArray(aArr.length()) { i -> aArr.getDouble(i).toFloat() }
                if (g.isEmpty() || a.isEmpty()) return null
                FaceIdTemplate(
                    version = obj.optInt("v", TEMPLATE_VERSION),
                    sampleCount = obj.optInt("n", 1),
                    geometric = g,
                    appearance = a,
                    enrolledAtMs = obj.optLong("t", 0L)
                )
            }.getOrNull()
        }
    }
}

data class FaceMatchScore(
    val geometricSimilarity: Float,
    val appearanceSimilarity: Float,
    val combinedScore: Float,
    val isMatch: Boolean
)

/**
 * Pure on-device Face ID feature extractor & matcher used by LoopCast's custom native vault Face ID.
 * Combines:
 * 1) Roll-compensated, scale-normalized ML Kit facial landmark ratios.
 * 2) Zero-mean, L2-normalized 8x8 grayscale inner-face luminance fingerprint.
 */
object FaceBiometricMatcher {

    const val GEOMETRIC_DIM = 17
    const val PATCH_GRID = 8
    const val APPEARANCE_DIM = PATCH_GRID * PATCH_GRID
    const val MIN_ENROLL_SAMPLES = 8
    const val REQUIRED_VERIFY_STREAK = 3

    // Conservative dual thresholds to resist false accepts while allowing natural lighting/angle shifts.
    const val MATCH_COMBINED_THRESHOLD = 0.80f
    const val MATCH_GEOMETRIC_THRESHOLD = 0.82f
    const val MATCH_APPEARANCE_THRESHOLD = 0.65f

    /**
     * Checks head angle and eyes-open cues before accepting a frame for enrollment or verification.
     * Returns null when quality is good, or a short plain-language guidance message otherwise.
     */
    fun checkFaceQuality(face: Face, frameWidth: Int, frameHeight: Int): String? {
        val box = face.boundingBox
        val minDim = min(frameWidth, frameHeight).coerceAtLeast(1)
        val widthRatio = box.width().toFloat() / minDim.toFloat()
        if (widthRatio < 0.24f) return "Move your face closer to the circle"
        if (widthRatio > 0.88f) return "Move slightly back from the camera"

        if (kotlin.math.abs(face.headEulerAngleY) > 22f || kotlin.math.abs(face.headEulerAngleZ) > 20f) {
            return "Look straight into the camera"
        }

        val leftEyeProb = face.leftEyeOpenProbability
        val rightEyeProb = face.rightEyeOpenProbability
        if (leftEyeProb != null && rightEyeProb != null && leftEyeProb < 0.22f && rightEyeProb < 0.22f) {
            return "Keep your eyes open while scanning"
        }

        val requiredLandmarks = listOf(
            FaceLandmark.LEFT_EYE,
            FaceLandmark.RIGHT_EYE,
            FaceLandmark.NOSE_BASE,
            FaceLandmark.MOUTH_LEFT,
            FaceLandmark.MOUTH_RIGHT,
            FaceLandmark.MOUTH_BOTTOM,
            FaceLandmark.LEFT_CHEEK,
            FaceLandmark.RIGHT_CHEEK
        )
        if (requiredLandmarks.any { face.getLandmark(it) == null }) {
            return "Keep your full face inside the circle"
        }
        return null
    }

    /**
     * Extracts a normalized [FaceDescriptor] from a verified single-face detection and its upright frame bitmap.
     */
    fun extractDescriptor(face: Face, uprightBitmap: Bitmap): FaceDescriptor? {
        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: return null
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: return null
        val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position ?: return null
        val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position ?: return null
        val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position ?: return null
        val mouthBottom = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position ?: return null
        val leftCheek = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position ?: return null
        val rightCheek = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position ?: return null

        val geometric = buildGeometricVector(
            leftEye = leftEye,
            rightEye = rightEye,
            nose = nose,
            mouthLeft = mouthLeft,
            mouthRight = mouthRight,
            mouthBottom = mouthBottom,
            leftCheek = leftCheek,
            rightCheek = rightCheek,
            boundingBox = face.boundingBox
        ) ?: return null

        val appearance = extractAppearanceSignature(uprightBitmap, face.boundingBox) ?: return null
        return FaceDescriptor(geometric = geometric, appearance = appearance)
    }

    internal fun buildGeometricVector(
        leftEye: PointF,
        rightEye: PointF,
        nose: PointF,
        mouthLeft: PointF,
        mouthRight: PointF,
        mouthBottom: PointF,
        leftCheek: PointF,
        rightCheek: PointF,
        boundingBox: Rect
    ): FloatArray? {
        // Ensure canonical left->right ordering regardless of front-camera mirroring
        val (eyeA, eyeB) = if (leftEye.x <= rightEye.x) leftEye to rightEye else rightEye to leftEye
        val dx = eyeB.x - eyeA.x
        val dy = eyeB.y - eyeA.y
        val eyeDist = hypot(dx, dy)
        if (eyeDist < 8f) return null

        val midX = (eyeA.x + eyeB.x) * 0.5f
        val midY = (eyeA.y + eyeB.y) * 0.5f
        val angle = atan2(dy, dx)
        val cosA = cos(-angle)
        val sinA = sin(-angle)

        fun norm(p: PointF): Pair<Float, Float> {
            val rx = p.x - midX
            val ry = p.y - midY
            val ux = (rx * cosA - ry * sinA) / eyeDist
            val uy = (rx * sinA + ry * cosA) / eyeDist
            return ux to uy
        }

        val (noseX, noseY) = norm(nose)
        val (mLX, mLY) = norm(mouthLeft)
        val (mRX, mRY) = norm(mouthRight)
        val (mBX, mBY) = norm(mouthBottom)
        val (cLX, cLY) = norm(leftCheek)
        val (cRX, cRY) = norm(rightCheek)

        val mouthWidth = hypot(mRX - mLX, mRY - mLY)
        val cheekWidth = hypot(cRX - cLX, cRY - cLY)
        val eyeToNose = hypot(noseX, noseY)
        val noseToMouth = hypot(mBX - noseX, mBY - noseY)
        val boxAspect = boundingBox.width().toFloat() / max(1, boundingBox.height()).toFloat()

        return floatArrayOf(
            noseX, noseY,
            min(mLX, mRX), (mLY + mRY) * 0.5f,
            max(mLX, mRX), mBY,
            min(cLX, cRX), (cLY + cRY) * 0.5f,
            max(cLX, cRX), mBX,
            mouthWidth,
            cheekWidth,
            eyeToNose,
            noseToMouth,
            boxAspect,
            (mBY - noseY).coerceAtLeast(0f),
            (noseY / max(0.05f, mBY))
        )
    }

    private fun extractAppearanceSignature(bitmap: Bitmap, rawBox: Rect): FloatArray? {
        if (bitmap.width < PATCH_GRID || bitmap.height < PATCH_GRID) return null
        // Crop inner face area slightly inset to reduce background hair/wall noise
        val padX = (rawBox.width() * 0.10f).toInt()
        val padY = (rawBox.height() * 0.08f).toInt()
        val left = (rawBox.left + padX).coerceIn(0, bitmap.width - PATCH_GRID)
        val top = (rawBox.top + padY).coerceIn(0, bitmap.height - PATCH_GRID)
        val right = (rawBox.right - padX).coerceIn(left + PATCH_GRID, bitmap.width)
        val bottom = (rawBox.bottom - padY).coerceIn(top + PATCH_GRID, bitmap.height)
        val cropW = right - left
        val cropH = bottom - top
        if (cropW < PATCH_GRID || cropH < PATCH_GRID) return null

        val raw = FloatArray(APPEARANCE_DIM)
        var sum = 0f
        for (gy in 0 until PATCH_GRID) {
            val yStart = top + (gy * cropH) / PATCH_GRID
            val yEnd = max(yStart + 1, top + ((gy + 1) * cropH) / PATCH_GRID).coerceAtMost(bitmap.height)
            for (gx in 0 until PATCH_GRID) {
                val xStart = left + (gx * cropW) / PATCH_GRID
                val xEnd = max(xStart + 1, left + ((gx + 1) * cropW) / PATCH_GRID).coerceAtMost(bitmap.width)
                var cellSum = 0f
                var cellCount = 0
                val stepX = max(1, (xEnd - xStart) / 4)
                val stepY = max(1, (yEnd - yStart) / 4)
                var y = yStart
                while (y < yEnd) {
                    var x = xStart
                    while (x < xEnd) {
                        val px = bitmap.getPixel(x, y)
                        val r = (px shr 16) and 0xFF
                        val g = (px shr 8) and 0xFF
                        val b = px and 0xFF
                        cellSum += 0.299f * r + 0.587f * g + 0.114f * b
                        cellCount++
                        x += stepX
                    }
                    y += stepY
                }
                val avg = if (cellCount > 0) cellSum / cellCount else 0f
                raw[gy * PATCH_GRID + gx] = avg
                sum += avg
            }
        }
        val mean = sum / APPEARANCE_DIM
        var normSq = 0f
        for (i in raw.indices) {
            val centered = raw[i] - mean
            raw[i] = centered
            normSq += centered * centered
        }
        val norm = sqrt(normSq)
        if (norm < 1e-4f) return null
        for (i in raw.indices) raw[i] /= norm
        return raw
    }

    /**
     * Builds a single averaged template from captured enrollment samples.
     */
    fun buildTemplate(samples: List<FaceDescriptor>, nowMs: Long = System.currentTimeMillis()): FaceIdTemplate? {
        if (samples.isEmpty()) return null
        val gDim = samples.first().geometric.size
        val aDim = samples.first().appearance.size
        val gAvg = FloatArray(gDim)
        val aAvg = FloatArray(aDim)
        for (s in samples) {
            if (s.geometric.size != gDim || s.appearance.size != aDim) continue
            for (i in 0 until gDim) gAvg[i] += s.geometric[i]
            for (i in 0 until aDim) aAvg[i] += s.appearance[i]
        }
        val n = samples.size.toFloat()
        for (i in 0 until gDim) gAvg[i] /= n
        var aNormSq = 0f
        for (i in 0 until aDim) {
            aAvg[i] /= n
            aNormSq += aAvg[i] * aAvg[i]
        }
        val aNorm = sqrt(aNormSq)
        if (aNorm > 1e-4f) {
            for (i in 0 until aDim) aAvg[i] /= aNorm
        }
        return FaceIdTemplate(
            sampleCount = samples.size,
            geometric = gAvg,
            appearance = aAvg,
            enrolledAtMs = nowMs
        )
    }

    /**
     * Compares a live [FaceDescriptor] against the enrolled [FaceIdTemplate].
     */
    fun compare(template: FaceIdTemplate, live: FaceDescriptor): FaceMatchScore {
        if (template.geometric.size != live.geometric.size || template.appearance.size != live.appearance.size) {
            return FaceMatchScore(0f, 0f, 0f, false)
        }
        val geoDistScore = euclideanSimilarity(template.geometric, live.geometric)
        val appCosine = cosineSimilarity(template.appearance, live.appearance).coerceIn(0f, 1f)
        val combined = 0.55f * geoDistScore + 0.45f * appCosine
        val isMatch = combined >= MATCH_COMBINED_THRESHOLD &&
            geoDistScore >= MATCH_GEOMETRIC_THRESHOLD &&
            appCosine >= MATCH_APPEARANCE_THRESHOLD
        return FaceMatchScore(
            geometricSimilarity = geoDistScore,
            appearanceSimilarity = appCosine,
            combinedScore = combined,
            isMatch = isMatch
        )
    }

    internal fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom < 1e-6f) 0f else (dot / denom)
    }

    internal fun euclideanSimilarity(a: FloatArray, b: FloatArray): Float {
        var sq = 0f
        for (i in a.indices) {
            val d = a[i] - b[i]
            sq += d * d
        }
        val dist = sqrt(sq / a.size.coerceAtLeast(1))
        // Smooth decay: 0.0 -> 1.0, 0.06 -> ~0.83, 0.15 -> ~0.64, 0.30 -> ~0.40
        return (1f / (1f + dist * 3.5f)).coerceIn(0f, 1f)
    }
}
