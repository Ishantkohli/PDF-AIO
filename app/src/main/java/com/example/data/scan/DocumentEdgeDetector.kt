package com.example.data.scan

import android.graphics.Bitmap
import android.graphics.PointF
import androidx.camera.core.ImageProxy
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 100% Deterministic Multi-Signal Computer Vision Document Edge & Quad Detector.
 *
 * Pipeline:
 * 1. Downsampled RGB + YUV luminance/chroma extraction with sensor rotation compensation.
 * 2. Low-light adaptive percentile contrast stretching when scene luminance is dim.
 * 3. 3x3 Gaussian blur + multi-signal gradient (luminance Sobel + chroma difference fusion)
 *    so colored paper on light backgrounds and cream/toned sheets still stand out clearly.
 * 4. Gradient-orientation partitioning into Top, Right, Bottom, and Left boundary edge buckets
 *    paired with RANSAC-style collinear straight-line fitting + analytical corner intersections
 *    (preventing interior artwork/objects like roofs or doors from cross-snapping corners).
 * 5. Geometric validation (convexity, area [0.16..0.96], interior angles 35°–145°, perimeter support).
 * 6. Preview/capture FILL_CENTER aspect transformation & corner-velocity motion gating.
 */
object DocumentEdgeDetector {

    data class NormalizedQuad(
        val topLeft: PointF,
        val topRight: PointF,
        val bottomRight: PointF,
        val bottomLeft: PointF
    ) {
        fun corners(): List<PointF> = listOf(topLeft, topRight, bottomRight, bottomLeft)
    }

    data class DetectionResult(
        val quad: NormalizedQuad?,
        val confidenceScore: Float,
        val areaFraction: Float,
        val meanLuminance: Float = 128f
    )

    data class StabilityUpdate(
        val smoothedQuad: NormalizedQuad?,
        val isStable: Boolean,
        val stableFrameCount: Int,
        val shouldAutoCapture: Boolean,
        val hintText: String,
        val isLowLight: Boolean = false
    )

    class QuadStabilityTracker(
        private val requiredStableFrames: Int = 5,
        private val maxCornerDrift: Float = 0.032f,
        private val autoCaptureCooldownMs: Long = 2200L,
        private val minConfidenceForLock: Float = 0.35f
    ) {
        private var lastQuad: NormalizedQuad? = null
        private var prevDrift: Float = 0f
        private var stableCount: Int = 0
        private var lastAutoCaptureMs: Long = 0L

        fun reset() {
            lastQuad = null
            prevDrift = 0f
            stableCount = 0
        }

        fun update(
            result: DetectionResult,
            autoCaptureEnabled: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ): StabilityUpdate {
            val isLowLight = result.meanLuminance < 68f
            val detected = if (result.confidenceScore >= minConfidenceForLock) result.quad else null
            if (detected == null) {
                stableCount = (stableCount - 1).coerceAtLeast(0)
                if (stableCount == 0) lastQuad = null
                return StabilityUpdate(
                    smoothedQuad = lastQuad,
                    isStable = false,
                    stableFrameCount = 0,
                    shouldAutoCapture = false,
                    hintText = if (isLowLight) "Low light — turn on torch or move to brighter spot" else "Align document inside frame",
                    isLowLight = isLowLight
                )
            }

            val prev = lastQuad
            if (prev == null) {
                lastQuad = detected
                prevDrift = maxCornerDrift
                stableCount = 1
                return StabilityUpdate(
                    smoothedQuad = detected,
                    isStable = false,
                    stableFrameCount = 1,
                    shouldAutoCapture = false,
                    hintText = "Document detected — hold steady",
                    isLowLight = isLowLight
                )
            }

            val drift = maxCornerDistance(prev, detected)
            // Adaptive EMA smoothing: steadier near lock, brisk during motion
            val alpha = if (drift <= maxCornerDrift) 0.32f else 0.58f
            val blended = NormalizedQuad(
                topLeft = lerp(prev.topLeft, detected.topLeft, alpha),
                topRight = lerp(prev.topRight, detected.topRight, alpha),
                bottomRight = lerp(prev.bottomRight, detected.bottomRight, alpha),
                bottomLeft = lerp(prev.bottomLeft, detected.bottomLeft, alpha)
            )
            lastQuad = blended

            val motionSteady = drift <= maxCornerDrift && prevDrift <= maxCornerDrift * 1.35f
            prevDrift = drift

            if (drift <= maxCornerDrift) {
                stableCount++
            } else {
                stableCount = 1
            }

            val isStable = stableCount >= requiredStableFrames && motionSteady
            val cooldownElapsed = (nowMs - lastAutoCaptureMs) >= autoCaptureCooldownMs
            val triggerCapture = autoCaptureEnabled && isStable && cooldownElapsed
            if (triggerCapture) {
                lastAutoCaptureMs = nowMs
                stableCount = 0
            }

            val hint = when {
                triggerCapture -> "Capturing document..."
                isStable -> "Locked — tap shutter or hold to auto-capture"
                drift > maxCornerDrift -> "Hold phone steady (${stableCount}/$requiredStableFrames)..."
                else -> "Hold steady (${stableCount}/$requiredStableFrames)..."
            }

            return StabilityUpdate(
                smoothedQuad = blended,
                isStable = isStable,
                stableFrameCount = stableCount,
                shouldAutoCapture = triggerCapture,
                hintText = hint,
                isLowLight = isLowLight
            )
        }

        private fun maxCornerDistance(a: NormalizedQuad, b: NormalizedQuad): Float {
            return maxOf(
                hypot(a.topLeft.x - b.topLeft.x, a.topLeft.y - b.topLeft.y),
                hypot(a.topRight.x - b.topRight.x, a.topRight.y - b.topRight.y),
                hypot(a.bottomRight.x - b.bottomRight.x, a.bottomRight.y - b.bottomRight.y),
                hypot(a.bottomLeft.x - b.bottomLeft.x, a.bottomLeft.y - b.bottomLeft.y)
            )
        }

        private fun lerp(a: PointF, b: PointF, t: Float): PointF {
            return PointF(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        }
    }

    /**
     * Maps a normalized quad from an analysis buffer (e.g. 4:3 upright CameraX frame) into
     * visible PreviewView normalized coordinates under ScaleType.FILL_CENTER so the cyan overlay
     * matches the exact pixels displayed to the user.
     */
    fun mapAnalysisQuadToPreview(
        quad: NormalizedQuad,
        analysisWidth: Int,
        analysisHeight: Int,
        previewWidth: Int,
        previewHeight: Int
    ): NormalizedQuad {
        if (analysisWidth <= 0 || analysisHeight <= 0 || previewWidth <= 0 || previewHeight <= 0) {
            return quad
        }
        val aRatio = analysisWidth.toFloat() / analysisHeight.toFloat()
        val pRatio = previewWidth.toFloat() / previewHeight.toFloat()

        // Under FILL_CENTER, one axis fills 100% while the orthogonal axis is center-cropped
        val (visW, visH) = if (aRatio > pRatio) {
            // Analysis buffer is wider than preview -> horizontal sides cropped
            (pRatio / aRatio) to 1f
        } else {
            // Analysis buffer is taller than preview -> vertical top/bottom cropped
            1f to (aRatio / pRatio)
        }
        val offX = (1f - visW) * 0.5f
        val offY = (1f - visH) * 0.5f

        fun tx(pt: PointF): PointF = PointF(
            ((pt.x - offX) / visW.coerceAtLeast(0.05f)).coerceIn(0f, 1f),
            ((pt.y - offY) / visH.coerceAtLeast(0.05f)).coerceIn(0f, 1f)
        )

        return NormalizedQuad(
            topLeft = tx(quad.topLeft),
            topRight = tx(quad.topRight),
            bottomRight = tx(quad.bottomRight),
            bottomLeft = tx(quad.bottomLeft)
        )
    }

    /**
     * Maps a normalized quad from PreviewView coordinates back into full captured photo coordinates
     * (and compensates active optical/digital zoom crop centered in frame) so saved crops align
     * 1:1 with the visible boundary shown in PreviewView.
     */
    fun mapPreviewQuadToSensorPhoto(
        previewQuad: NormalizedQuad,
        photoWidth: Int,
        photoHeight: Int,
        previewWidth: Int,
        previewHeight: Int,
        zoomRatio: Float = 1f
    ): NormalizedQuad {
        if (photoWidth <= 0 || photoHeight <= 0 || previewWidth <= 0 || previewHeight <= 0) {
            return previewQuad
        }
        val cRatio = photoWidth.toFloat() / photoHeight.toFloat()
        val pRatio = previewWidth.toFloat() / previewHeight.toFloat()

        val (visW, visH) = if (cRatio > pRatio) {
            (pRatio / cRatio) to 1f
        } else {
            1f to (cRatio / pRatio)
        }
        val offX = (1f - visW) * 0.5f
        val offY = (1f - visH) * 0.5f
        val safeZoom = zoomRatio.coerceAtLeast(1f)

        fun inverseTx(pt: PointF): PointF {
            val baseX = offX + pt.x * visW
            val baseY = offY + pt.y * visH
            // Zoom shrinks sensor FoV symmetrically around (0.5, 0.5); if ImageCapture also captures
            // zoomed frame, caller passes zoomRatio=1f, else passes preview-only zoom compensation
            val zoomedX = 0.5f + (baseX - 0.5f) / safeZoom
            val zoomedY = 0.5f + (baseY - 0.5f) / safeZoom
            return PointF(zoomedX.coerceIn(0f, 1f), zoomedY.coerceIn(0f, 1f))
        }

        return NormalizedQuad(
            topLeft = inverseTx(previewQuad.topLeft),
            topRight = inverseTx(previewQuad.topRight),
            bottomRight = inverseTx(previewQuad.bottomRight),
            bottomLeft = inverseTx(previewQuad.bottomLeft)
        )
    }

    /**
     * Analyzes a CameraX ImageProxy (YUV_420_888) Y + U/V planes respecting sensor rotationDegrees
     * so returned normalized coordinates live in upright rotated buffer space `[0..1]`.
     */
    fun detectFromImageProxy(imageProxy: ImageProxy): DetectionResult {
        val yPlane = imageProxy.planes.firstOrNull() ?: return DetectionResult(null, 0f, 0f)
        val rawW = imageProxy.width
        val rawH = imageProxy.height
        if (rawW <= 0 || rawH <= 0) return DetectionResult(null, 0f, 0f)

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val yBuf = yPlane.buffer
        val yLimit = yBuf.limit()

        val uPlane = imageProxy.planes.getOrNull(1)
        val vPlane = imageProxy.planes.getOrNull(2)
        val uBuf = uPlane?.buffer
        val vBuf = vPlane?.buffer
        val uLimit = uBuf?.limit() ?: 0
        val vLimit = vBuf?.limit() ?: 0
        val uRowStride = uPlane?.rowStride ?: 0
        val uPixelStride = uPlane?.pixelStride ?: 0
        val vRowStride = vPlane?.rowStride ?: 0
        val vPixelStride = vPlane?.pixelStride ?: 0
        val hasChroma = uBuf != null && vBuf != null && uLimit > 0 && vLimit > 0

        val rotation = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
        val rotatedPortrait = rotation == 90 || rotation == 270
        val dispW = if (rotatedPortrait) rawH else rawW
        val dispH = if (rotatedPortrait) rawW else rawH

        val targetW = 160
        val scale = targetW.toFloat() / dispW.coerceAtLeast(1)
        val w = targetW.coerceAtLeast(32)
        val h = (dispH * scale).roundToInt().coerceAtLeast(32)
        val total = w * h

        val luma = IntArray(total)
        val chromaU = IntArray(total) { 128 }
        val chromaV = IntArray(total) { 128 }

        val invHm1 = 1f / (h - 1).coerceAtLeast(1)
        val invWm1 = 1f / (w - 1).coerceAtLeast(1)
        val maxRawX = (rawW - 1).coerceAtLeast(0)
        val maxRawY = (rawH - 1).coerceAtLeast(0)

        for (dy in 0 until h) {
            val ny = dy * invHm1
            val rowOut = dy * w
            for (dx in 0 until w) {
                val nx = dx * invWm1
                val sxNorm: Float
                val syNorm: Float
                when (rotation) {
                    90 -> {
                        sxNorm = ny
                        syNorm = 1f - nx
                    }
                    180 -> {
                        sxNorm = 1f - nx
                        syNorm = 1f - ny
                    }
                    270 -> {
                        sxNorm = 1f - ny
                        syNorm = nx
                    }
                    else -> {
                        sxNorm = nx
                        syNorm = ny
                    }
                }
                val sx = (sxNorm * maxRawX + 0.5f).toInt().coerceIn(0, maxRawX)
                val sy = (syNorm * maxRawY + 0.5f).toInt().coerceIn(0, maxRawY)
                val yIdx = sy * yRowStride + sx * yPixelStride
                val outIdx = rowOut + dx
                luma[outIdx] = if (yIdx in 0 until yLimit) (yBuf.get(yIdx).toInt() and 0xFF) else 0

                if (hasChroma) {
                    val cxIdx = sx shr 1
                    val cyIdx = sy shr 1
                    val uOff = cyIdx * uRowStride + cxIdx * uPixelStride
                    val vOff = cyIdx * vRowStride + cxIdx * vPixelStride
                    if (uOff in 0 until uLimit) chromaU[outIdx] = uBuf!!.get(uOff).toInt() and 0xFF
                    if (vOff in 0 until vLimit) chromaV[outIdx] = vBuf!!.get(vOff).toInt() and 0xFF
                }
            }
        }

        return detectMultiSignal(luma, chromaU, chromaV, w, h)
    }

    /**
     * Analyzes an Android Bitmap using full RGB -> YUV multi-signal extraction.
     */
    fun detectFromBitmap(bitmap: Bitmap): DetectionResult {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return DetectionResult(null, 0f, 0f)
        }
        val targetW = 160
        val scale = targetW.toFloat() / bitmap.width.coerceAtLeast(1)
        val w = targetW.coerceAtLeast(32)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(32)

        val scaled = if (bitmap.width == w && bitmap.height == h) bitmap
        else Bitmap.createScaledBitmap(bitmap, w, h, true)

        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()

        val luma = IntArray(w * h)
        val chromaU = IntArray(w * h)
        val chromaV = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val y = (r * 299 + g * 587 + b * 114) / 1000
            val u = ((-169 * r - 331 * g + 500 * b) / 1000 + 128).coerceIn(0, 255)
            val v = ((500 * r - 419 * g - 81 * b) / 1000 + 128).coerceIn(0, 255)
            luma[i] = y
            chromaU[i] = u
            chromaV[i] = v
        }

        return detectMultiSignal(luma, chromaU, chromaV, w, h)
    }

    internal fun detectFromGrayscale(gray: IntArray, w: Int, h: Int): DetectionResult {
        val neutral = IntArray(gray.size) { 128 }
        return detectMultiSignal(gray, neutral, neutral, w, h)
    }

    internal fun detectMultiSignal(
        rawLuma: IntArray,
        rawU: IntArray,
        rawV: IntArray,
        w: Int,
        h: Int
    ): DetectionResult {
        if (w < 24 || h < 24 || rawLuma.size < w * h) return DetectionResult(null, 0f, 0f)

        // 0. Measure scene luminance & apply adaptive contrast normalization when low-light
        var lumaSum = 0L
        var minL = 255
        var maxL = 0
        for (i in 0 until w * h) {
            val v = rawLuma[i]
            lumaSum += v
            if (v < minL) minL = v
            if (v > maxL) maxL = v
        }
        val meanLum = lumaSum.toFloat() / (w * h)
        val normLuma = if (meanLum < 95f && (maxL - minL) in 16..180) {
            val span = (maxL - minL).coerceAtLeast(1)
            IntArray(w * h) { idx -> (((rawLuma[idx] - minL) * 255f) / span).roundToInt().coerceIn(0, 255) }
        } else {
            rawLuma
        }

        // 1. 3x3 Gaussian smoothing on normalized luminance & chroma
        val blurred = IntArray(w * h)
        val blurU = IntArray(w * h)
        val blurV = IntArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            val rowUp = (y - 1) * w
            val rowDn = (y + 1) * w
            for (x in 1 until w - 1) {
                blurred[row + x] = (
                    normLuma[rowUp + x - 1] + 2 * normLuma[rowUp + x] + normLuma[rowUp + x + 1] +
                        2 * normLuma[row + x - 1] + 4 * normLuma[row + x] + 2 * normLuma[row + x + 1] +
                        normLuma[rowDn + x - 1] + 2 * normLuma[rowDn + x] + normLuma[rowDn + x + 1]
                    ) shr 4
                blurU[row + x] = (rawU[rowUp + x] + rawU[row + x - 1] + 4 * rawU[row + x] + rawU[row + x + 1] + rawU[rowDn + x]) shr 3
                blurV[row + x] = (rawV[rowUp + x] + rawV[row + x - 1] + 4 * rawV[row + x] + rawV[row + x + 1] + rawV[rowDn + x]) shr 3
            }
        }

        // 2. Multi-signal fused Sobel gradient (Luminance + weighted Chrominance gradient)
        val mag = IntArray(w * h)
        val gradX = IntArray(w * h)
        val gradY = IntArray(w * h)
        var magSum = 0L
        var count = 0

        for (y in 2 until h - 2) {
            val row = y * w
            val rowUp = (y - 1) * w
            val rowDn = (y + 1) * w
            for (x in 2 until w - 2) {
                val lGx = -blurred[rowUp + x - 1] + blurred[rowUp + x + 1] -
                    2 * blurred[row + x - 1] + 2 * blurred[row + x + 1] -
                    blurred[rowDn + x - 1] + blurred[rowDn + x + 1]
                val lGy = -blurred[rowUp + x - 1] - 2 * blurred[rowUp + x] - blurred[rowUp + x + 1] +
                    blurred[rowDn + x - 1] + 2 * blurred[rowDn + x] + blurred[rowDn + x + 1]

                val uGx = blurU[row + x + 1] - blurU[row + x - 1]
                val uGy = blurU[rowDn + x] - blurU[rowUp + x]
                val vGx = blurV[row + x + 1] - blurV[row + x - 1]
                val vGy = blurV[rowDn + x] - blurV[rowUp + x]

                val chromaMag = ((abs(uGx) + abs(uGy) + abs(vGx) + abs(vGy)) * 1.4f).roundToInt()
                val lumaMag = abs(lGx) + abs(lGy)
                val fused = max(lumaMag, (lumaMag * 0.72f + chromaMag * 0.85f).roundToInt())

                gradX[row + x] = lGx
                gradY[row + x] = lGy
                mag[row + x] = fused
                magSum += fused
                count++
            }
        }

        if (count == 0) return DetectionResult(null, 0f, 0f, meanLum)
        val meanMag = magSum.toFloat() / count
        var varSum = 0.0
        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                val d = mag[row + x] - meanMag
                varSum += d * d
            }
        }
        val stdDev = sqrt(varSum / count).toFloat()
        // If frame is virtually flat / featureless (like solid blank paper), reject immediately
        if (stdDev < 8f && meanMag < 12f) {
            return DetectionResult(null, 0f, 0f, meanLum)
        }
        val threshold = max(58f, meanMag + 1.35f * stdDev)

        // 3. Binary edge mask + 3x3 connectivity pruning
        val isEdge = BooleanArray(w * h)
        for (y in 3 until h - 3) {
            val row = y * w
            for (x in 3 until w - 3) {
                if (mag[row + x] >= threshold) {
                    isEdge[row + x] = true
                }
            }
        }

        val cx = w / 2f
        val cy = h / 2f
        val strongPts = ArrayList<PointF>()
        val topBuckets = ArrayList<PointF>()
        val rightBuckets = ArrayList<PointF>()
        val bottomBuckets = ArrayList<PointF>()
        val leftBuckets = ArrayList<PointF>()

        for (y in 3 until h - 3) {
            val row = y * w
            for (x in 3 until w - 3) {
                if (!isEdge[row + x]) continue
                var neighbors = 0
                for (ny in -1..1) {
                    for (nx in -1..1) {
                        if ((nx != 0 || ny != 0) && isEdge[(y + ny) * w + (x + nx)]) {
                            neighbors++
                        }
                    }
                }
                if (neighbors < 2) continue

                val pt = PointF(x.toFloat(), y.toFloat())
                strongPts.add(pt)

                // Partition by local Sobel orientation + quadrant side for straight-boundary fitting
                val ax = abs(gradX[row + x])
                val ay = abs(gradY[row + x])
                val isHorizDominant = ay >= ax * 0.7f || mag[row + x] > 0 && ay >= ax * 0.55f
                val isVertDominant = ax >= ay * 0.7f || mag[row + x] > 0 && ax >= ay * 0.55f

                if (isHorizDominant && y < cy * 0.92f) topBuckets.add(pt)
                if (isHorizDominant && y > cy * 1.08f) bottomBuckets.add(pt)
                if (isVertDominant && x < cx * 0.92f) leftBuckets.add(pt)
                if (isVertDominant && x > cx * 1.08f) rightBuckets.add(pt)
            }
        }

        if (strongPts.size < 36) return DetectionResult(null, 0f, 0f, meanLum)

        // 4A. Line-Intersection Quad Candidate (prevents interior clutter/roofs from hijacking corners)
        val lineQuadPx = fitCollinearBoundaryQuad(
            topPts = topBuckets,
            rightPts = rightBuckets,
            bottomPts = bottomBuckets,
            leftPts = leftBuckets,
            isEdge = isEdge,
            w = w,
            h = h
        )

        // 4B. Extreme-Hull Outer Quad Candidate (handles heavily rotated/diamond sheets cleanly)
        val minRadius = min(w, h) * 0.14f
        val outerPts = strongPts.filter { pt -> hypot(pt.x - cx, pt.y - cy) >= minRadius }
        val hullCandidates = if (outerPts.size >= 24) outerPts else strongPts
        val extremeQuadPx = extractExtremeQuadPx(hullCandidates)

        val candidatesToEvaluate = listOfNotNull(lineQuadPx, extremeQuadPx)
        var bestResult: DetectionResult? = null
        var bestRank = -1f

        for (pxCorners in candidatesToEvaluate) {
            val evaluated = evaluateQuadCandidate(
                tl = pxCorners[0],
                tr = pxCorners[1],
                br = pxCorners[2],
                bl = pxCorners[3],
                isEdge = isEdge,
                w = w,
                h = h,
                meanLum = meanLum
            ) ?: continue

            // Score favors strong continuous perimeter + natural paper aspect/solidity
            val rank = evaluated.confidenceScore + (evaluated.areaFraction * 0.12f)
            if (rank > bestRank) {
                bestRank = rank
                bestResult = evaluated
            }
        }

        return bestResult ?: DetectionResult(null, 0f, 0f, meanLum)
    }

    private fun extractExtremeQuadPx(candidates: List<PointF>): Array<PointF>? {
        var tl: PointF? = null
        var tr: PointF? = null
        var br: PointF? = null
        var bl: PointF? = null

        var minSum = Float.MAX_VALUE
        var maxDiff = -Float.MAX_VALUE
        var maxSum = -Float.MAX_VALUE
        var minDiff = Float.MAX_VALUE

        for (p in candidates) {
            val sum = p.x + p.y
            val diff = p.x - p.y
            if (sum < minSum) {
                minSum = sum
                tl = p
            }
            if (diff > maxDiff) {
                maxDiff = diff
                tr = p
            }
            if (sum > maxSum) {
                maxSum = sum
                br = p
            }
            if (diff < minDiff) {
                minDiff = diff
                bl = p
            }
        }
        return if (tl != null && tr != null && br != null && bl != null) {
            arrayOf(tl, tr, br, bl)
        } else null
    }

    private data class Line2D(val a: Float, val b: Float, val c: Float) { // a*x + b*y + c = 0
        fun distanceTo(p: PointF): Float {
            val norm = hypot(a, b).coerceAtLeast(1e-5f)
            return abs(a * p.x + b * p.y + c) / norm
        }
    }

    /**
     * Fits straight dominant boundary lines along Top, Right, Bottom, Left buckets and computes
     * their 4 analytical corners. Strongly suppresses interior zigzag/triangle roofs.
     */
    private fun fitCollinearBoundaryQuad(
        topPts: List<PointF>,
        rightPts: List<PointF>,
        bottomPts: List<PointF>,
        leftPts: List<PointF>,
        isEdge: BooleanArray,
        w: Int,
        h: Int
    ): Array<PointF>? {
        val topLine = fitBestSegmentLine(topPts, isHorizontal = true, w = w, h = h) ?: return null
        val rightLine = fitBestSegmentLine(rightPts, isHorizontal = false, w = w, h = h) ?: return null
        val bottomLine = fitBestSegmentLine(bottomPts, isHorizontal = true, w = w, h = h) ?: return null
        val leftLine = fitBestSegmentLine(leftPts, isHorizontal = false, w = w, h = h) ?: return null

        val tl = intersectLines(topLine, leftLine) ?: return null
        val tr = intersectLines(topLine, rightLine) ?: return null
        val br = intersectLines(bottomLine, rightLine) ?: return null
        val bl = intersectLines(bottomLine, leftLine) ?: return null

        val pad = 4f
        for (c in listOf(tl, tr, br, bl)) {
            if (!c.x.isFinite() || !c.y.isFinite() ||
                c.x < -pad || c.x > w + pad || c.y < -pad || c.y > h + pad
            ) {
                return null
            }
        }

        // Verify intersections actually have local perimeter edge continuity
        val avgSupp = (
            sampleEdgeSupport(isEdge, w, h, tl, tr) +
                sampleEdgeSupport(isEdge, w, h, tr, br) +
                sampleEdgeSupport(isEdge, w, h, br, bl) +
                sampleEdgeSupport(isEdge, w, h, bl, tl)
            ) / 4f
        return if (avgSupp >= 0.30f) arrayOf(tl, tr, br, bl) else null
    }

    private fun fitBestSegmentLine(
        pts: List<PointF>,
        isHorizontal: Boolean,
        w: Int,
        h: Int
    ): Line2D? {
        if (pts.size < 6) return null
        val sorted = if (isHorizontal) pts.sortedBy { it.x } else pts.sortedBy { it.y }
        val step = (sorted.size / 14).coerceAtLeast(1)
        val sampled = sorted.filterIndexed { idx, _ -> idx % step == 0 }.take(18)
        if (sampled.size < 2) return null

        var bestLine: Line2D? = null
        var bestInliers = -1
        val maxSpan = if (isHorizontal) w * 0.25f else h * 0.25f

        for (i in 0 until sampled.lastIndex) {
            val p1 = sampled[i]
            for (j in i + 1 until sampled.size) {
                val p2 = sampled[j]
                val span = if (isHorizontal) abs(p2.x - p1.x) else abs(p2.y - p1.y)
                if (span < maxSpan) continue

                val dx = p2.x - p1.x
                val dy = p2.y - p1.y
                // Reject lines whose slope violates expected document edge orientation (> 38 deg)
                if (isHorizontal && abs(dy) > abs(dx) * 0.78f) continue
                if (!isHorizontal && abs(dx) > abs(dy) * 0.78f) continue

                val a = dy
                val b = -dx
                val c = dx * p1.y - dy * p1.x
                val norm = hypot(a, b).coerceAtLeast(1e-5f)
                val scaledThreshold = 2.4f * norm
                var inliers = 0
                for (k in 0 until pts.size) {
                    val p = pts[k]
                    if (abs(a * p.x + b * p.y + c) <= scaledThreshold) inliers++
                }
                if (inliers > bestInliers) {
                    bestInliers = inliers
                    bestLine = Line2D(a = a, b = b, c = c)
                }
            }
        }
        return if (bestInliers >= 6) bestLine else null
    }

    private fun intersectLines(l1: Line2D, l2: Line2D): PointF? {
        val det = l1.a * l2.b - l2.a * l1.b
        if (abs(det) < 1e-4f) return null
        val x = (l1.b * l2.c - l2.b * l1.c) / det
        val y = (l2.a * l1.c - l1.a * l2.c) / det
        return PointF(x, y)
    }

    private fun evaluateQuadCandidate(
        tl: PointF,
        tr: PointF,
        br: PointF,
        bl: PointF,
        isEdge: BooleanArray,
        w: Int,
        h: Int,
        meanLum: Float
    ): DetectionResult? {
        val quad = NormalizedQuad(
            topLeft = PointF((tl.x / w).coerceIn(0f, 1f), (tl.y / h).coerceIn(0f, 1f)),
            topRight = PointF((tr.x / w).coerceIn(0f, 1f), (tr.y / h).coerceIn(0f, 1f)),
            bottomRight = PointF((br.x / w).coerceIn(0f, 1f), (br.y / h).coerceIn(0f, 1f)),
            bottomLeft = PointF((bl.x / w).coerceIn(0f, 1f), (bl.y / h).coerceIn(0f, 1f))
        )

        if (!isValidConvexQuad(quad) || !hasReasonableCornerAngles(quad)) {
            return null
        }

        val areaFrac = polygonArea(quad.corners())
        if (areaFrac < 0.16f || areaFrac > 0.96f) {
            return null
        }

        val edgeSupport = (
            sampleEdgeSupport(isEdge, w, h, tl, tr) +
                sampleEdgeSupport(isEdge, w, h, tr, br) +
                sampleEdgeSupport(isEdge, w, h, br, bl) +
                sampleEdgeSupport(isEdge, w, h, bl, tl)
            ) / 4f

        if (edgeSupport < 0.25f) return null
        return DetectionResult(
            quad = quad,
            confidenceScore = edgeSupport,
            areaFraction = areaFrac,
            meanLuminance = meanLum
        )
    }

    private fun sampleEdgeSupport(isEdge: BooleanArray, w: Int, h: Int, a: PointF, b: PointF): Float {
        val steps = 24
        var hits = 0
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val sx = (a.x + (b.x - a.x) * t).roundToInt().coerceIn(2, w - 3)
            val sy = (a.y + (b.y - a.y) * t).roundToInt().coerceIn(2, h - 3)
            var found = false
            for (dy in -2..2) {
                for (dx in -2..2) {
                    if (isEdge[(sy + dy) * w + (sx + dx)]) {
                        found = true
                        break
                    }
                }
                if (found) break
            }
            if (found) hits++
        }
        return hits.toFloat() / (steps + 1)
    }

    internal fun hasReasonableCornerAngles(quad: NormalizedQuad): Boolean {
        val pts = quad.corners()
        for (i in 0 until 4) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val v2x = next.x - curr.x
            val v2y = next.y - curr.y
            val mag1 = hypot(v1x, v1y)
            val mag2 = hypot(v2x, v2y)
            if (mag1 < 1e-4f || mag2 < 1e-4f) return false
            val cosAngle = ((v1x * v2x + v1y * v2y) / (mag1 * mag2)).coerceIn(-1f, 1f)
            val angleDeg = Math.toDegrees(acos(cosAngle.toDouble()))
            if (angleDeg < 35.0 || angleDeg > 145.0) return false
        }
        return true
    }

    internal fun isValidConvexQuad(quad: NormalizedQuad): Boolean {
        val pts = quad.corners()
        var positive = 0
        var negative = 0
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val edgeLen = hypot(p1.x - p0.x, p1.y - p0.y)
            if (edgeLen < 0.14f) return false

            val dx1 = p1.x - p0.x
            val dy1 = p1.y - p0.y
            val dx2 = p2.x - p1.x
            val dy2 = p2.y - p1.y
            val cross = dx1 * dy2 - dy1 * dx2
            if (abs(cross) < 1e-4f) return false
            if (cross > 0f) positive++ else negative++
        }
        return positive == 4 || negative == 4
    }

    internal fun polygonArea(pts: List<PointF>): Float {
        var sum = 0f
        for (i in pts.indices) {
            val j = (i + 1) % pts.size
            sum += pts[i].x * pts[j].y - pts[j].x * pts[i].y
        }
        return abs(sum) * 0.5f
    }
}
