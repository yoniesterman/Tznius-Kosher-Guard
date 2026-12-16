package com.example.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import com.example.data.model.PatchStyle
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import com.example.vision.PoseSnapshot
import com.example.vision.TzniusAnatomyAnalyzer
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

data class PhotoScanReport(
    val patches: List<OverlayMaskPatch>,
    val cleanPhotoRects: List<Rect>
)

/**
 * Bundled Google ML Kit (Pose Detection 33 landmarks + Face Detection + Selfie Segmentation)
 * photo analyzer for regular Android apps (Chrome, native WhatsApp, social/news/gallery apps).
 *
 * Uses [TzniusAnatomyAnalyzer] to enforce exact Halachic anatomy rules:
 * - Faces are ALWAYS okay.
 * - Females (and uncertain subjects): arms above elbow, legs above mid-calf, and below neckline
 *   are covered or removed; forearms/hands and lower calves/ankles stay visible.
 * - Clearly male subjects: ONLY the underwear / pelvic region is covered or removed.
 */
class RegularAppPhotoAnalyzer {

    private val poseDetector: PoseDetector? = runCatching {
        val opts = PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
            .build()
        PoseDetection.getClient(opts)
    }.onFailure { err ->
        Log.w(TAG, "ML Kit PoseDetector unavailable: ${err.message}")
    }.getOrNull()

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
            .setMinFaceSize(0.05f)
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
    ): PhotoScanReport {
        val patches = mutableListOf<OverlayMaskPatch>()
        val cleanRects = mutableListOf<Rect>()
        val scrW = screenshot.width
        val scrH = screenshot.height
        if (scrW < 64 || scrH < 64) return PhotoScanReport(emptyList(), emptyList())

        // 1. Inspect every explicit native ImageView & Chrome HTML <img> container individually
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
            } else {
                cleanRects.add(clipped)
            }
        }

        // 2. Browser / WebView fallback for CSS background-image / canvas / unexposed images:
        //    Scan overlapping upper & lower viewport bands so multi-photo webpages never miss a 2nd/3rd person!
        val webRect = treeResult.webViewContentBounds
        if (treeResult.hasWebViewOrBrowserCanvas && webRect != null) {
            val clippedWeb = clipToBitmap(webRect, scrW, scrH)
            if (clippedWeb != null) {
                val bands = buildViewportScanBands(clippedWeb)
                for (band in bands) {
                    val patch = inspectRegionWithMlKit(
                        screenshot = screenshot,
                        regionOnScreen = band,
                        isExactPhotoContainer = false,
                        filterMode = filterMode,
                        strictness = strictness,
                        patchStyle = patchStyle
                    )
                    if (patch != null && patches.none { existing -> rectOverlapRatio(existing.screenRect, patch.screenRect) > 0.65f }) {
                        patches.add(patch)
                    }
                }
            }
        }

        return PhotoScanReport(patches = patches, cleanPhotoRects = cleanRects)
    }

    private fun buildViewportScanBands(viewport: Rect): List<Rect> {
        val vh = viewport.height()
        if (vh < 500) return listOf(viewport)
        val midTop = viewport.top + (vh * 0.56f).toInt()
        val midBot = viewport.top + (vh * 0.44f).toInt()
        return listOf(
            Rect(viewport.left, viewport.top, viewport.right, midTop),
            Rect(viewport.left, midBot, viewport.right, viewport.bottom)
        )
    }

    private fun inspectRegionWithMlKit(
        screenshot: Bitmap,
        regionOnScreen: Rect,
        isExactPhotoContainer: Boolean,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle
    ): OverlayMaskPatch? {
        val regW = regionOnScreen.width()
        val regH = regionOnScreen.height()
        if (regW < 48 || regH < 48) return null

        val crop = runCatching {
            Bitmap.createBitmap(screenshot, regionOnScreen.left, regionOnScreen.top, regW, regH)
        }.getOrNull() ?: return null

        val maxDim = if (isExactPhotoContainer) 288 else 384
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

            // 1. Run bundled ML Kit Pose Detection (33 anatomical landmarks)
            val poseSnapshot = poseDetector?.let { detector ->
                runCatching {
                    val pose = Tasks.await(detector.process(inputImage), 1600, TimeUnit.MILLISECONDS)
                    PoseSnapshot.fromMlKitPose(pose)
                }.getOrNull()
            }

            // 2. Run bundled ML Kit Selfie Segmentation
            var personMask: FloatArray? = null
            var maskW = 0
            var maskH = 0
            selfieSegmenter?.let { seg ->
                val segMask = runCatching {
                    Tasks.await(seg.process(inputImage), 1600, TimeUnit.MILLISECONDS)
                }.getOrNull()
                if (segMask != null) {
                    maskW = segMask.width
                    maskH = segMask.height
                    val buf = segMask.buffer
                    buf.rewind()
                    val arr = FloatArray(maskW * maskH)
                    for (i in arr.indices) {
                        arr[i] = buf.float
                    }
                    personMask = arr
                }
            }

            // 3. Run bundled ML Kit Face Detection (faces are always allowed + beard cue)
            val faceRects = mutableListOf<Rect>()
            faceDetector?.let { detector ->
                val faces = runCatching {
                    Tasks.await(detector.process(inputImage), 1200, TimeUnit.MILLISECONDS)
                }.getOrNull().orEmpty()
                for (face in faces) {
                    val b = face.boundingBox
                    faceRects.add(
                        Rect(
                            b.left.coerceIn(0, scaledW),
                            b.top.coerceIn(0, scaledH),
                            b.right.coerceIn(0, scaledW),
                            b.bottom.coerceIn(0, scaledH)
                        )
                    )
                }
            }

            // Fast exit if none of the ML models found a person or face at all
            if (poseSnapshot == null && faceRects.isEmpty() && personMask == null) {
                return null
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
                pose = poseSnapshot,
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
     * Pure deterministic evaluator (unit-testable without native TFLite runtime) that converts
     * Pose landmarks + Face boxes + Person segmentation into 100% solid opaque screen-space covers.
     */
    internal fun analyzePersonMaskForPatches(
        pixels: IntArray,
        w: Int,
        h: Int,
        personMask: FloatArray?,
        maskW: Int,
        maskH: Int,
        faceRects: List<Rect>,
        regionOnScreen: Rect,
        isExactPhotoContainer: Boolean,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle,
        pose: PoseSnapshot? = null
    ): OverlayMaskPatch? {
        val eval = TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = pixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = maskW,
            maskH = maskH,
            faceRects = faceRects,
            pose = pose,
            strictness = strictness,
            isExactPhotoContainer = isExactPhotoContainer
        )

        if (!eval.isQuestionable && filterMode != VisualFilterMode.BLOCK_ALL_PHOTOS) {
            return null
        }

        val scaleX = regionOnScreen.width().toFloat() / w.toFloat()
        val scaleY = regionOnScreen.height().toFloat() / h.toFloat()

        val fillColor = when (patchStyle) {
            PatchStyle.SOLID_BLACK -> Color.BLACK
            PatchStyle.COLOR_MATCHED_SOLID -> sampleClothingColor(pixels, w, h, personMask, maskW, maskH, eval.violatingSkinMask)
            PatchStyle.FROSTED_BLUR -> Color.rgb(22, 28, 40)
        }

        return when (filterMode) {
            VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
            VisualFilterMode.BLOCK_ALL_PHOTOS -> {
                val targetScreenRect = if (isExactPhotoContainer) {
                    Rect(regionOnScreen)
                } else {
                    val padX = ((eval.personMaxX - eval.personMinX) * 0.16f).toInt().coerceAtLeast(10)
                    val padY = ((eval.personMaxY - eval.personMinY) * 0.12f).toInt().coerceAtLeast(10)
                    Rect(
                        regionOnScreen.left + ((eval.personMinX - padX).coerceAtLeast(0) * scaleX).toInt(),
                        regionOnScreen.top + ((eval.personMinY - padY).coerceAtLeast(0) * scaleY).toInt(),
                        regionOnScreen.left + ((eval.personMaxX + padX).coerceAtMost(w) * scaleX).toInt(),
                        regionOnScreen.top + ((eval.personMaxY + padY).coerceAtMost(h) * scaleY).toInt()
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
                val strips = buildSkinStripRects(
                    skinMask = eval.violatingSkinMask,
                    w = w,
                    h = h,
                    minY = eval.skinMinY,
                    maxY = eval.skinMaxY,
                    regionOnScreen = regionOnScreen,
                    scaleX = scaleX,
                    scaleY = scaleY
                )
                if (strips.isEmpty()) return null
                val bounding = Rect(
                    regionOnScreen.left + (eval.skinMinX * scaleX).toInt(),
                    regionOnScreen.top + (eval.skinMinY * scaleY).toInt(),
                    regionOnScreen.left + ((eval.skinMaxX + 1) * scaleX).toInt(),
                    regionOnScreen.top + ((eval.skinMaxY + 1) * scaleY).toInt()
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
                        val padPx = 5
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
        personMask: FloatArray?,
        maskW: Int,
        maskH: Int,
        skinMask: BooleanArray
    ): Int {
        if (personMask == null || maskW <= 0 || maskH <= 0) return Color.rgb(22, 28, 40)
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
                if (personMask[my * maskW + mx] >= TzniusAnatomyAnalyzer.PERSON_CONFIDENCE_THRESHOLD) {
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

    private fun rectOverlapRatio(a: Rect, b: Rect): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        if (interR <= interL || interB <= interT) return 0f
        val interArea = (interR - interL).toFloat() * (interB - interT).toFloat()
        val minArea = min(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1).toFloat()
        return interArea / minArea
    }

    fun close() {
        runCatching { poseDetector?.close() }
        runCatching { selfieSegmenter?.close() }
        runCatching { faceDetector?.close() }
    }

    companion object {
        private const val TAG = "RegularAppPhotoAnalyzer"
    }
}
