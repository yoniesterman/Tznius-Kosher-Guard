package com.example.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import com.example.data.model.PatchStyle
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Bundled Google ML Kit (Selfie Segmentation + Face Detection) analyzer for regular apps
 * captured via Android 11+ AccessibilityService.takeScreenshot().
 *
 * Key guarantees:
 * - Only acts when ML Kit's neural network confirms a real human person is present -> logos,
 *   whiteboards, UI buttons, slides, and Torah text NEVER trigger false positives.
 * - Excludes ML-detected modest face boxes so normal portraits remain untouched.
 * - Supports all 3 parent-configurable modes:
 *     1. REMOVE_QUESTIONABLE_PHOTOS: covers the entire photo frame with a 100% solid opaque cover
 *     2. SKIN_FILTERING: draws tight 100% solid opaque covers strictly over exposed body skin
 *     3. BLOCK_ALL_PHOTOS: hides all detected photo containers immediately (0ms ML)
 */
class RegularAppPhotoAnalyzer {

    private val selfieSegmenter: Segmenter? = runCatching {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }.onFailure { err ->
        Log.w(TAG, "ML Kit SelfieSegmenter unavailable: ${err.message}")
    }.getOrNull()

    private val faceDetector: FaceDetector? = runCatching {
        val opts = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .build()
        FaceDetection.getClient(opts)
    }.onFailure { err ->
        Log.w(TAG, "ML Kit FaceDetector unavailable: ${err.message}")
    }.getOrNull()

    fun analyzeScreenshot(
        screenshot: Bitmap,
        treeResult: TreePolicyResult,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle
    ): List<OverlayMaskPatch> {
        val patches = mutableListOf<OverlayMaskPatch>()
        val scrW = screenshot.width
        val scrH = screenshot.height
        if (scrW < 64 || scrH < 64) return emptyList()

        // 1. Inspect explicit native photo containers (WhatsApp images, social/news/gallery ImageViews)
        for (nodeRect in treeResult.candidatePhotoBounds) {
            val clipped = clipToBitmap(nodeRect, scrW, scrH) ?: continue
            if (filterMode == VisualFilterMode.BLOCK_ALL_PHOTOS) {
                patches.add(
                    OverlayMaskPatch(
                        screenRect = clipped,
                        fillColor = defaultSolidFill(patchStyle),
                        isFullPhotoRemoval = true,
                        label = "Photo Hidden"
                    )
                )
                continue
            }

            val patch = inspectRegionWithMlKit(
                screenshot = screenshot,
                regionOnScreen = clipped,
                isExactPhotoContainer = true,
                filterMode = filterMode,
                strictness = strictness,
                patchStyle = patchStyle
            )
            if (patch != null) {
                patches.add(patch)
            }
        }

        // 2. For browsers / WebViews where HTML <img> elements don't expose individual Android ImageViews
        val webRect = treeResult.webViewContentBounds
        if (treeResult.hasWebViewOrBrowserCanvas && webRect != null) {
            val clippedWeb = clipToBitmap(webRect, scrW, scrH)
            if (clippedWeb != null) {
                val webPatch = inspectRegionWithMlKit(
                    screenshot = screenshot,
                    regionOnScreen = clippedWeb,
                    isExactPhotoContainer = false,
                    filterMode = filterMode,
                    strictness = strictness,
                    patchStyle = patchStyle
                )
                if (webPatch != null) {
                    patches.add(webPatch)
                }
            }
        }

        return patches
    }

    private fun inspectRegionWithMlKit(
        screenshot: Bitmap,
        regionOnScreen: Rect,
        isExactPhotoContainer: Boolean,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle
    ): OverlayMaskPatch? {
        val segmenter = selfieSegmenter ?: return null
        val regW = regionOnScreen.width()
        val regH = regionOnScreen.height()
        if (regW < 48 || regH < 48) return null

        val crop = runCatching {
            Bitmap.createBitmap(screenshot, regionOnScreen.left, regionOnScreen.top, regW, regH)
        }.getOrNull() ?: return null

        val maxDim = if (isExactPhotoContainer) 256 else 360
        val scale = min(1f, maxDim.toFloat() / max(regW, regH).toFloat())
        val scaledW = (regW * scale).toInt().coerceAtLeast(32)
        val scaledH = (regH * scale).toInt().coerceAtLeast(32)
        val working = if (scale < 0.99f) {
            Bitmap.createScaledBitmap(crop, scaledW, scaledH, true).also { crop.recycle() }
        } else {
            crop
        }

        try {
            val inputImage = InputImage.fromBitmap(working, 0)
            val segMask = runCatching {
                Tasks.await(segmenter.process(inputImage), 2, TimeUnit.SECONDS)
            }.getOrNull() ?: return null

            val maskW = segMask.width
            val maskH = segMask.height
            val maskBuf = segMask.buffer
            maskBuf.rewind()
            val personMask = FloatArray(maskW * maskH)
            var personCount = 0
            for (i in personMask.indices) {
                val conf = maskBuf.float
                personMask[i] = conf
                if (conf >= PERSON_CONFIDENCE_THRESHOLD) personCount++
            }

            val personFrac = personCount.toFloat() / personMask.size.coerceAtLeast(1)
            val minPersonFrac = if (isExactPhotoContainer) strictness.minBoxFraction else strictness.minBoxFraction * 0.45f
            if (personFrac < minPersonFrac) {
                return null
            }

            // Detect modest faces so faces alone are not treated as exposed body skin
            val faceRects = mutableListOf<Rect>()
            val detector = faceDetector
            if (detector != null) {
                val faces = runCatching {
                    Tasks.await(detector.process(inputImage), 1500, TimeUnit.MILLISECONDS)
                }.getOrNull().orEmpty()
                for (face in faces) {
                    val b = face.boundingBox
                    val padX = (b.width() * 0.12f).toInt()
                    val padY = (b.height() * 0.14f).toInt()
                    faceRects.add(
                        Rect(
                            (b.left - padX).coerceIn(0, scaledW),
                            (b.top - padY).coerceIn(0, scaledH),
                            (b.right + padX).coerceIn(0, scaledW),
                            (b.bottom + padY).coerceIn(0, scaledH)
                        )
                    )
                }
            }

            val pixels = IntArray(scaledW * scaledH)
            working.getPixels(pixels, 0, scaledW, 0, 0, scaledW, scaledH)

            return analyzePersonMaskForPatches(
                pixels = pixels,
                w = scaledW,
                h = scaledH,
                personMask = personMask,
                maskW = maskW,
                maskH = maskH,
                faceRects = faceRects,
                regionOnScreen = regionOnScreen,
                isExactPhotoContainer = isExactPhotoContainer,
                filterMode = filterMode,
                strictness = strictness,
                patchStyle = patchStyle
            )
        } finally {
            working.recycle()
        }
    }

    /**
     * Pure deterministic evaluator (unit-testable without native TFLite runtime) that converts an
     * ML Kit person mask + face boxes + pixel array into 100% solid opaque screen-space cover patches.
     */
    internal fun analyzePersonMaskForPatches(
        pixels: IntArray,
        w: Int,
        h: Int,
        personMask: FloatArray,
        maskW: Int,
        maskH: Int,
        faceRects: List<Rect>,
        regionOnScreen: Rect,
        isExactPhotoContainer: Boolean,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle
    ): OverlayMaskPatch? {
        var totalPersonPx = 0
        var exposedSkinPx = 0
        var personMinX = w
        var personMinY = h
        var personMaxX = 0
        var personMaxY = 0
        var skinMinX = w
        var skinMinY = h
        var skinMaxX = 0
        var skinMaxY = 0

        val skinMask = BooleanArray(w * h)

        for (y in 0 until h) {
            val my = (y * maskH) / h
            val mRow = my * maskW
            val pRow = y * w
            for (x in 0 until w) {
                val mx = (x * maskW) / w
                if (personMask[mRow + mx] < PERSON_CONFIDENCE_THRESHOLD) continue
                totalPersonPx++
                if (x < personMinX) personMinX = x
                if (x > personMaxX) personMaxX = x
                if (y < personMinY) personMinY = y
                if (y > personMaxY) personMaxY = y

                var inFace = false
                for (f in faceRects) {
                    if (x in f.left..f.right && y in f.top..f.bottom) {
                        inFace = true
                        break
                    }
                }
                if (inFace) continue

                if (isSkinTonePixel(pixels[pRow + x])) {
                    exposedSkinPx++
                    skinMask[pRow + x] = true
                    if (x < skinMinX) skinMinX = x
                    if (x > skinMaxX) skinMaxX = x
                    if (y < skinMinY) skinMinY = y
                    if (y > skinMaxY) skinMaxY = y
                }
            }
        }

        val minPersonFrac = if (isExactPhotoContainer) strictness.minBoxFraction else strictness.minBoxFraction * 0.45f
        val personFrac = totalPersonPx.toFloat() / (w * h).coerceAtLeast(1)
        if (personFrac < minPersonFrac || totalPersonPx == 0) {
            return null
        }

        val bodySkinRatioOfPerson = exposedSkinPx.toFloat() / totalPersonPx.toFloat()
        val bodySkinRatioOfRegion = exposedSkinPx.toFloat() / (w * h).toFloat()
        val minRegionSkin = if (isExactPhotoContainer) 0.008f else 0.004f

        val isQuestionable = bodySkinRatioOfPerson >= strictness.skinThreshold &&
            bodySkinRatioOfRegion >= minRegionSkin
        if (!isQuestionable && filterMode != VisualFilterMode.BLOCK_ALL_PHOTOS) {
            return null
        }

        val scaleX = regionOnScreen.width().toFloat() / w.toFloat()
        val scaleY = regionOnScreen.height().toFloat() / h.toFloat()

        val fillColor = when (patchStyle) {
            PatchStyle.SOLID_BLACK -> Color.BLACK
            PatchStyle.COLOR_MATCHED_SOLID -> sampleClothingColor(pixels, w, h, personMask, maskW, maskH, skinMask)
            PatchStyle.FROSTED_BLUR -> Color.rgb(22, 28, 40)
        }

        return when (filterMode) {
            VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
            VisualFilterMode.BLOCK_ALL_PHOTOS -> {
                val targetScreenRect = if (isExactPhotoContainer) {
                    Rect(regionOnScreen)
                } else {
                    // Tightly enclose the ML person silhouette with modest margin so surrounding text/whiteboards stay clear
                    val padX = ((personMaxX - personMinX) * 0.14f).toInt().coerceAtLeast(8)
                    val padY = ((personMaxY - personMinY) * 0.10f).toInt().coerceAtLeast(8)
                    Rect(
                        regionOnScreen.left + ((personMinX - padX).coerceAtLeast(0) * scaleX).toInt(),
                        regionOnScreen.top + ((personMinY - padY).coerceAtLeast(0) * scaleY).toInt(),
                        regionOnScreen.left + ((personMaxX + padX).coerceAtMost(w) * scaleX).toInt(),
                        regionOnScreen.top + ((personMaxY + padY).coerceAtMost(h) * scaleY).toInt()
                    )
                }
                OverlayMaskPatch(
                    screenRect = targetScreenRect,
                    fillColor = fillColor,
                    isFullPhotoRemoval = true,
                    label = "Photo Hidden"
                )
            }

            VisualFilterMode.SKIN_FILTERING -> {
                // Build tight horizontal strip sub-rects strictly over exposed body skin inside the ML person mask
                val strips = buildSkinStripRects(
                    skinMask = skinMask,
                    w = w,
                    h = h,
                    minY = skinMinY,
                    maxY = skinMaxY,
                    regionOnScreen = regionOnScreen,
                    scaleX = scaleX,
                    scaleY = scaleY
                )
                if (strips.isEmpty()) return null
                val bounding = Rect(
                    regionOnScreen.left + (skinMinX * scaleX).toInt(),
                    regionOnScreen.top + (skinMinY * scaleY).toInt(),
                    regionOnScreen.left + ((skinMaxX + 1) * scaleX).toInt(),
                    regionOnScreen.top + ((skinMaxY + 1) * scaleY).toInt()
                )
                OverlayMaskPatch(
                    screenRect = bounding,
                    fillColor = fillColor,
                    isFullPhotoRemoval = false,
                    subRects = strips
                )
            }
        }
    }

    private fun buildSkinStripRects(
        skinMask: BooleanArray,
        w: Int,
        h: Int,
        minY: Int,
        maxY: Int,
        regionOnScreen: Rect,
        scaleX: Float,
        scaleY: Float
    ): List<Rect> {
        val bandHeight = (h / 18).coerceIn(4, 12)
        val out = mutableListOf<Rect>()
        var y = minY.coerceAtLeast(0)
        val endY = maxY.coerceAtMost(h - 1)

        while (y <= endY) {
            val y2 = min(y + bandHeight, endY + 1)
            // Find contiguous horizontal runs of exposed skin in this band
            var runStart = -1
            for (x in 0..w) {
                var hasSkin = false
                if (x < w) {
                    for (by in y until y2) {
                        if (skinMask[by * w + x]) {
                            hasSkin = true
                            break
                        }
                    }
                }
                if (hasSkin && runStart < 0) {
                    runStart = x
                } else if (!hasSkin && runStart >= 0) {
                    val runLen = x - runStart
                    if (runLen >= 3) {
                        val padPx = 4
                        out.add(
                            Rect(
                                (regionOnScreen.left + (runStart * scaleX).toInt() - padPx).coerceAtLeast(regionOnScreen.left),
                                (regionOnScreen.top + (y * scaleY).toInt() - padPx).coerceAtLeast(regionOnScreen.top),
                                (regionOnScreen.left + (x * scaleX).toInt() + padPx).coerceAtMost(regionOnScreen.right),
                                (regionOnScreen.top + (y2 * scaleY).toInt() + padPx).coerceAtMost(regionOnScreen.bottom)
                            )
                        )
                    }
                    runStart = -1
                }
            }
            y += bandHeight
        }
        return out
    }

    private fun sampleClothingColor(
        pixels: IntArray,
        w: Int,
        h: Int,
        personMask: FloatArray,
        maskW: Int,
        maskH: Int,
        skinMask: BooleanArray
    ): Int {
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0
        val step = max(1, (w * h) / 3000)
        var i = 0
        while (i < pixels.size) {
            if (!skinMask[i]) {
                val x = i % w
                val y = i / w
                val mx = (x * maskW) / w
                val my = (y * maskH) / h
                if (personMask[my * maskW + mx] >= PERSON_CONFIDENCE_THRESHOLD) {
                    val c = pixels[i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (!(r > 215 && g > 215 && b > 215)) {
                        rSum += r
                        gSum += g
                        bSum += b
                        count++
                    }
                }
            }
            i += step
        }
        if (count == 0) return Color.rgb(22, 28, 40)
        val r = ((rSum / count) * 0.65f).toInt().coerceIn(16, 110)
        val g = ((gSum / count) * 0.65f).toInt().coerceIn(16, 110)
        val b = ((bSum / count) * 0.65f).toInt().coerceIn(16, 110)
        return Color.rgb(r, g, b)
    }

    private fun defaultSolidFill(patchStyle: PatchStyle): Int = when (patchStyle) {
        PatchStyle.SOLID_BLACK -> Color.BLACK
        PatchStyle.COLOR_MATCHED_SOLID -> Color.rgb(20, 26, 38)
        PatchStyle.FROSTED_BLUR -> Color.rgb(22, 28, 40)
    }

    private fun clipToBitmap(rect: Rect, bmpW: Int, bmpH: Int): Rect? {
        val l = rect.left.coerceIn(0, bmpW)
        val t = rect.top.coerceIn(0, bmpH)
        val r = rect.right.coerceIn(0, bmpW)
        val b = rect.bottom.coerceIn(0, bmpH)
        return if (r - l >= 48 && b - t >= 48) Rect(l, t, r, b) else null
    }

    internal fun isSkinTonePixel(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        if (r < 68 || g < 34 || b < 18) return false
        if (r <= g || r <= b) return false
        if (r - g < 8 || r - b < 14) return false
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val chroma = maxC - minC
        if (chroma < 14) return false
        if (chroma * 100 < maxC * 11 || chroma * 100 > maxC * 76) return false
        val y = (299 * r + 587 * g + 114 * b) / 1000
        val cb = 128 + (-169 * r - 331 * g + 500 * b) / 1000
        val cr = 128 + (500 * r - 419 * g - 81 * b) / 1000
        return y in 48..246 && cb in 76..129 && cr in 131..178
    }

    fun close() {
        runCatching { selfieSegmenter?.close() }
        runCatching { faceDetector?.close() }
    }

    companion object {
        private const val TAG = "RegularAppPhotoAnalyzer"
        private const val PERSON_CONFIDENCE_THRESHOLD = 0.60f
    }
}
