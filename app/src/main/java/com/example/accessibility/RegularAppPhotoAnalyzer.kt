package com.example.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.PatchStyle
import com.example.data.model.VisionStrictness
import com.example.data.model.VisualFilterMode
import com.example.vision.ClassifierVerdict
import com.example.vision.ModestyClassifierEngine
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class PhotoScanReport(
    val patches: List<OverlayMaskPatch>,
    val cleanPhotoRects: List<Rect>,
    val imagesEvaluated: Int = 0,
    val poseOrSegmentationHits: Int = 0,
    val lastError: String? = null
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
class RegularAppPhotoAnalyzer(
    private val classifierEngine: ModestyClassifierEngine? = null
) {

    private val initErrors = mutableListOf<String>()

    private val poseDetector: PoseDetector? = runCatching {
        val opts = PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
            .build()
        PoseDetection.getClient(opts)
    }.onFailure { err ->
        val msg = "ML Kit PoseDetector init failed: ${err.message ?: err.javaClass.simpleName}"
        Log.e(TAG, msg, err)
        initErrors.add(msg)
    }.getOrNull()

    private val selfieSegmenter: Segmenter? = runCatching {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }.onFailure { err ->
        val msg = "ML Kit SelfieSegmenter init failed: ${err.message ?: err.javaClass.simpleName}"
        Log.e(TAG, msg, err)
        initErrors.add(msg)
    }.getOrNull()

    private val faceDetector: FaceDetector? = runCatching {
        val opts = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f)
            .build()
        FaceDetection.getClient(opts)
    }.onFailure { err ->
        val msg = "ML Kit FaceDetector init failed: ${err.message ?: err.javaClass.simpleName}"
        Log.e(TAG, msg, err)
        initErrors.add(msg)
    }.getOrNull()

    val mlInitError: String?
        get() = initErrors.firstOrNull()

    val areAllModelsReady: Boolean
        get() = poseDetector != null && selfieSegmenter != null && faceDetector != null

    private data class RegionInspectionOutcome(
        val patch: OverlayMaskPatch? = null,
        val evaluated: Boolean = false,
        val hadPoseOrSegHit: Boolean = false,
        val error: String? = null
    )

    fun analyzeScreenshot(
        screenshot: Bitmap,
        treeResult: TreePolicyResult,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle,
        displayWidth: Int = screenshot.width,
        displayHeight: Int = screenshot.height,
        engineMode: ImageFilterEngineMode = ImageFilterEngineMode.HIDE_PEOPLE_ONLY
    ): PhotoScanReport {
        val scrW = screenshot.width
        val scrH = screenshot.height
        if (scrW < 64 || scrH < 64) {
            return PhotoScanReport(emptyList(), emptyList(), lastError = "Screenshot too small (${scrW}x${scrH})")
        }

        // Defensively guarantee software ARGB_8888 bitmap before any getPixels() or ML Kit InputImage call
        var ownedSoftwareCopy: Bitmap? = null
        val readableScreenshot = if (screenshot.config == Bitmap.Config.HARDWARE || screenshot.config != Bitmap.Config.ARGB_8888) {
            val copied = runCatching { screenshot.copy(Bitmap.Config.ARGB_8888, false) }
                .onFailure { err -> Log.e(TAG, "Software ARGB_8888 bitmap copy failed: ${err.message}", err) }
                .getOrNull()
                ?: return PhotoScanReport(
                    patches = emptyList(),
                    cleanPhotoRects = emptyList(),
                    lastError = "Hardware-to-software ARGB_8888 copy failed"
                )
            ownedSoftwareCopy = copied
            copied
        } else {
            screenshot
        }

        val patches = mutableListOf<OverlayMaskPatch>()
        val cleanRects = mutableListOf<Rect>()
        var imagesEvaluated = 0
        var poseOrSegHits = 0
        var lastError: String? = mlInitError

        val safeDisplayW = displayWidth.coerceAtLeast(1)
        val safeDisplayH = displayHeight.coerceAtLeast(1)
        val toBitmapX = scrW.toFloat() / safeDisplayW.toFloat()
        val toBitmapY = scrH.toFloat() / safeDisplayH.toFloat()

        try {
            // 1. Inspect every explicit native ImageView, Chrome HTML <img>, and media container individually
            for (nodeRect in treeResult.candidatePhotoBounds) {
                val bmpRect = scaleRectToBitmap(nodeRect, toBitmapX, toBitmapY, scrW, scrH) ?: continue
                val screenRect = clipToBounds(nodeRect, safeDisplayW, safeDisplayH) ?: continue
                if (filterMode == VisualFilterMode.BLOCK_ALL_PHOTOS) {
                    imagesEvaluated++
                    patches.add(
                        OverlayMaskPatch(
                            screenRect = screenRect,
                            fillColor = defaultSolidFill(patchStyle),
                            isFullPhotoRemoval = true,
                            label = "Photo Hidden"
                        )
                    )
                    continue
                }

                val outcome = inspectRegionWithMlKit(
                    screenshot = readableScreenshot,
                    cropInBitmap = bmpRect,
                    regionOnScreen = screenRect,
                    isExactPhotoContainer = true,
                    filterMode = filterMode,
                    strictness = strictness,
                    patchStyle = patchStyle,
                    engineMode = engineMode
                )
                if (outcome.evaluated) imagesEvaluated++
                if (outcome.hadPoseOrSegHit) poseOrSegHits++
                if (outcome.error != null) lastError = outcome.error

                if (outcome.patch != null) {
                    patches.add(outcome.patch)
                } else {
                    cleanRects.add(screenRect)
                }
            }

            // 2. Browser / WebView OR third-party Compose/Litho/Flutter fallback viewport scan:
            //    Scan overlapping upper & lower viewport bands so multi-photo feeds & opaque view trees
            //    never miss a person!
            val viewportRect = when {
                treeResult.hasWebViewOrBrowserCanvas && treeResult.webViewContentBounds != null ->
                    treeResult.webViewContentBounds
                treeResult.fallbackScanViewport != null ->
                    treeResult.fallbackScanViewport
                else -> null
            }

            if (viewportRect != null) {
                val clippedViewport = clipToBounds(viewportRect, safeDisplayW, safeDisplayH)
                if (clippedViewport != null) {
                    val bands = buildViewportScanBands(clippedViewport)
                    for (bandScreenRect in bands) {
                        val bandBmpRect = scaleRectToBitmap(bandScreenRect, toBitmapX, toBitmapY, scrW, scrH)
                            ?: continue
                        val outcome = inspectRegionWithMlKit(
                            screenshot = readableScreenshot,
                            cropInBitmap = bandBmpRect,
                            regionOnScreen = bandScreenRect,
                            isExactPhotoContainer = false,
                            filterMode = filterMode,
                            strictness = strictness,
                            patchStyle = patchStyle,
                            engineMode = engineMode
                        )
                        if (outcome.evaluated) imagesEvaluated++
                        if (outcome.hadPoseOrSegHit) poseOrSegHits++
                        if (outcome.error != null) lastError = outcome.error

                        val patch = outcome.patch
                        if (patch != null && patches.none { existing -> rectOverlapRatio(existing.screenRect, patch.screenRect) > 0.65f }) {
                            patches.add(patch)
                        }
                    }
                }
            }
        } finally {
            ownedSoftwareCopy?.recycle()
        }

        return PhotoScanReport(
            patches = patches,
            cleanPhotoRects = cleanRects,
            imagesEvaluated = imagesEvaluated,
            poseOrSegmentationHits = poseOrSegHits,
            lastError = lastError
        )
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
        cropInBitmap: Rect,
        regionOnScreen: Rect,
        isExactPhotoContainer: Boolean,
        filterMode: VisualFilterMode,
        strictness: VisionStrictness,
        patchStyle: PatchStyle,
        engineMode: ImageFilterEngineMode = ImageFilterEngineMode.HIDE_PEOPLE_ONLY
    ): RegionInspectionOutcome {
        val regW = cropInBitmap.width()
        val regH = cropInBitmap.height()
        if (regW < 48 || regH < 48) return RegionInspectionOutcome()

        val crop = runCatching {
            Bitmap.createBitmap(screenshot, cropInBitmap.left, cropInBitmap.top, regW, regH)
        }.onFailure { err ->
            Log.w(TAG, "Bitmap crop failed: ${err.message}")
        }.getOrNull() ?: return RegionInspectionOutcome(error = "Bitmap crop failed (${regW}x${regH})")

        val shortEdge = min(regW, regH).toFloat()
        val longEdge = max(regW, regH).toFloat()
        val maxLongEdge = if (isExactPhotoContainer) 640f else 720f
        // Upscale small/medium thumbnails so crowd figures and medium shots have >= 320px short edge for ML Kit Pose/Face
        val scale = if (shortEdge < MIN_SHORT_EDGE_PX) {
            min(MIN_SHORT_EDGE_PX / shortEdge, maxLongEdge / longEdge)
        } else {
            min(1f, maxLongEdge / longEdge)
        }
        val scaledW = (regW * scale).toInt().coerceAtLeast(32)
        val scaledH = (regH * scale).toInt().coerceAtLeast(32)
        val working = if (abs(scale - 1f) > 0.01f) {
            Bitmap.createScaledBitmap(crop, scaledW, scaledH, true).also { crop.recycle() }
        } else {
            crop
        }

        var regionError: String? = null
        try {
            if (engineMode == ImageFilterEngineMode.ON_DEVICE_CLASSIFIER &&
                classifierEngine != null &&
                filterMode != VisualFilterMode.BLOCK_ALL_PHOTOS &&
                isExactPhotoContainer
            ) {
                val cls = classifierEngine.classify(working, strictness)
                when (cls.verdict) {
                    ClassifierVerdict.MODESTY_VIOLATION -> {
                        return RegionInspectionOutcome(
                            patch = OverlayMaskPatch(
                                screenRect = Rect(regionOnScreen),
                                fillColor = defaultSolidFill(patchStyle),
                                isFullPhotoRemoval = true,
                                label = "Photo Hidden (AI Classifier)",
                                containerRect = Rect(regionOnScreen)
                            ),
                            evaluated = true,
                            hadPoseOrSegHit = true,
                            error = null
                        )
                    }
                    ClassifierVerdict.SAFE -> {
                        return RegionInspectionOutcome(
                            patch = null,
                            evaluated = true,
                            hadPoseOrSegHit = false,
                            error = null
                        )
                    }
                    ClassifierVerdict.BORDERLINE,
                    ClassifierVerdict.UNAVAILABLE -> Unit // Fall through cleanly to TzniusAnatomyAnalyzer
                }
            }

            val inputImage = InputImage.fromBitmap(working, 0)

            // 1. Run bundled ML Kit Pose Detection (33 anatomical landmarks)
            val poseSnapshot = poseDetector?.let { detector ->
                runCatching {
                    val pose = Tasks.await(detector.process(inputImage), POSE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    PoseSnapshot.fromMlKitPose(pose)
                }.onFailure { err ->
                    val msg = "Pose ML failed: ${err.cause?.message ?: err.message ?: err.javaClass.simpleName}"
                    Log.w(TAG, msg)
                    regionError = msg
                }.getOrNull()
            }

            // 2. Run bundled ML Kit Selfie Segmentation
            var personMask: FloatArray? = null
            var maskW = 0
            var maskH = 0
            var segHasPerson = false
            selfieSegmenter?.let { seg ->
                val segMask = runCatching {
                    Tasks.await(seg.process(inputImage), SEGMENTATION_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }.onFailure { err ->
                    val msg = "SelfieSeg ML failed: ${err.cause?.message ?: err.message ?: err.javaClass.simpleName}"
                    Log.w(TAG, msg)
                    regionError = msg
                }.getOrNull()
                if (segMask != null) {
                    maskW = segMask.width
                    maskH = segMask.height
                    val buf = segMask.buffer
                    buf.rewind()
                    val arr = FloatArray(maskW * maskH)
                    var personPx = 0
                    for (i in arr.indices) {
                        val v = buf.float
                        arr[i] = v
                        if (v >= TzniusAnatomyAnalyzer.PURE_SILHOUETTE_CONFIDENCE_THRESHOLD) {
                            personPx++
                        }
                    }
                    personMask = arr
                    segHasPerson = arr.isNotEmpty() && (personPx.toFloat() / arr.size.toFloat()) >= 0.035f
                }
            }

            // 3. Run bundled ML Kit Face Detection (faces are always allowed + beard cue)
            val faceRects = mutableListOf<Rect>()
            faceDetector?.let { detector ->
                val faces = runCatching {
                    Tasks.await(detector.process(inputImage), FACE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }.onFailure { err ->
                    val msg = "Face ML failed: ${err.cause?.message ?: err.message ?: err.javaClass.simpleName}"
                    Log.w(TAG, msg)
                    regionError = msg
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

            val hadHit = poseSnapshot != null || segHasPerson || faceRects.isNotEmpty()

            // Fast exit ONLY for broad non-exact viewport bands when no ML model found a person/face.
            // Exact photo containers still pass into TzniusAnatomyAnalyzer so headless close-up torso/belly
            // photos can be caught by the contiguous skin-region fallback.
            if (!isExactPhotoContainer && poseSnapshot == null && faceRects.isEmpty() && personMask == null) {
                return RegionInspectionOutcome(
                    patch = null,
                    evaluated = true,
                    hadPoseOrSegHit = false,
                    error = regionError
                )
            }

            val pixels = IntArray(scaledW * scaledH)
            working.getPixels(pixels, 0, scaledW, 0, 0, scaledW, scaledH)

            val patch = analyzePersonMaskForPatches(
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
                patchStyle = patchStyle,
                engineMode = engineMode
            )
            return RegionInspectionOutcome(
                patch = patch,
                evaluated = true,
                hadPoseOrSegHit = hadHit,
                error = regionError
            )
        } catch (e: Exception) {
            val msg = "Vision analysis exception: ${e.message ?: e.javaClass.simpleName}"
            Log.e(TAG, msg, e)
            return RegionInspectionOutcome(evaluated = true, error = msg)
        } finally {
            working.recycle()
        }
    }

    /**
     * Fast person-presence check for [ImageFilterEngineMode.HIDE_PEOPLE_ONLY].
     * Product-only photos (zero ML person pixels, zero pose landmarks, zero faces) stay untouched.
     */
    internal fun detectPersonPresence(
        @Suppress("UNUSED_PARAMETER") pixels: IntArray,
        w: Int,
        h: Int,
        personMask: FloatArray?,
        maskW: Int,
        maskH: Int,
        faceRects: List<Rect>,
        pose: PoseSnapshot?
    ): Boolean {
        if (w <= 0 || h <= 0) return false
        if (pose != null && pose.hasUsableBodyLandmarks()) return true
        if (faceRects.isNotEmpty()) return true
        if (personMask != null && maskW > 0 && maskH > 0 && personMask.isNotEmpty()) {
            var personPx = 0
            var silPx = 0
            for (v in personMask) {
                if (v >= TzniusAnatomyAnalyzer.PERSON_CONFIDENCE_THRESHOLD) personPx++
                if (v >= TzniusAnatomyAnalyzer.PURE_SILHOUETTE_CONFIDENCE_THRESHOLD) silPx++
            }
            val total = personMask.size.toFloat()
            val personFrac = personPx.toFloat() / total
            val silhouetteFallbackFrac = silPx.toFloat() / total
            if (personFrac >= 0.04f || silhouetteFallbackFrac >= 0.04f) return true
        }
        return false
    }

    private fun computePersonScreenRect(
        w: Int,
        h: Int,
        personMask: FloatArray?,
        maskW: Int,
        maskH: Int,
        faceRects: List<Rect>,
        pose: PoseSnapshot?,
        regionOnScreen: Rect
    ): Rect {
        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0

        if (personMask != null && maskW > 0 && maskH > 0) {
            for (my in 0 until maskH) {
                val rowOff = my * maskW
                val sy = (my * h) / maskH
                for (mx in 0 until maskW) {
                    if (personMask[rowOff + mx] >= TzniusAnatomyAnalyzer.PURE_SILHOUETTE_CONFIDENCE_THRESHOLD) {
                        val sx = (mx * w) / maskW
                        if (sx < minX) minX = sx
                        if (sx > maxX) maxX = sx
                        if (sy < minY) minY = sy
                        if (sy > maxY) maxY = sy
                    }
                }
            }
        }
        for (f in faceRects) {
            minX = min(minX, f.left)
            minY = min(minY, f.top)
            maxX = max(maxX, f.right)
            maxY = max(maxY, f.bottom)
        }
        if (pose != null) {
            listOfNotNull(
                pose.nose, pose.leftShoulder, pose.rightShoulder,
                pose.leftElbow, pose.rightElbow, pose.leftHip, pose.rightHip,
                pose.leftKnee, pose.rightKnee, pose.leftAnkle, pose.rightAnkle
            ).filter { it.isConfident() }.forEach { pt ->
                minX = min(minX, pt.x.toInt())
                minY = min(minY, pt.y.toInt())
                maxX = max(maxX, pt.x.toInt())
                maxY = max(maxY, pt.y.toInt())
            }
        }
        if (maxX <= minX || maxY <= minY) return Rect(regionOnScreen)
        val scaleX = regionOnScreen.width().toFloat() / w.toFloat()
        val scaleY = regionOnScreen.height().toFloat() / h.toFloat()
        val padX = ((maxX - minX) * 0.16f).toInt().coerceAtLeast(10)
        val padY = ((maxY - minY) * 0.12f).toInt().coerceAtLeast(10)
        return Rect(
            regionOnScreen.left + ((minX - padX).coerceAtLeast(0) * scaleX).toInt(),
            regionOnScreen.top + ((minY - padY).coerceAtLeast(0) * scaleY).toInt(),
            regionOnScreen.left + ((maxX + padX).coerceAtMost(w) * scaleX).toInt(),
            regionOnScreen.top + ((maxY + padY).coerceAtMost(h) * scaleY).toInt()
        )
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
        pose: PoseSnapshot? = null,
        engineMode: ImageFilterEngineMode = ImageFilterEngineMode.ON_DEVICE_CLASSIFIER
    ): OverlayMaskPatch? {
        if (filterMode != VisualFilterMode.BLOCK_ALL_PHOTOS &&
            (engineMode == ImageFilterEngineMode.HIDE_PEOPLE_ONLY ||
                engineMode == ImageFilterEngineMode.SAFE_BROWSER_FIRST)
        ) {
            val hasPerson = detectPersonPresence(
                pixels = pixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = maskW,
                maskH = maskH,
                faceRects = faceRects,
                pose = pose
            )
            if (!hasPerson) return null
            val targetRect = if (isExactPhotoContainer) {
                Rect(regionOnScreen)
            } else {
                computePersonScreenRect(w, h, personMask, maskW, maskH, faceRects, pose, regionOnScreen)
            }
            return OverlayMaskPatch(
                screenRect = targetRect,
                fillColor = defaultSolidFill(patchStyle),
                isFullPhotoRemoval = true,
                label = "Photo Hidden (Person Detected)",
                containerRect = if (isExactPhotoContainer) Rect(regionOnScreen) else targetRect
            )
        }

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
                    label = "Photo Hidden",
                    containerRect = if (isExactPhotoContainer) Rect(regionOnScreen) else targetScreenRect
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
                    subRects = strips,
                    containerRect = Rect(regionOnScreen)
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

    private fun clipToBounds(rect: Rect, maxW: Int, maxH: Int): Rect? {
        val l = rect.left.coerceIn(0, maxW)
        val t = rect.top.coerceIn(0, maxH)
        val r = rect.right.coerceIn(0, maxW)
        val b = rect.bottom.coerceIn(0, maxH)
        return if (r - l >= 48 && b - t >= 48) Rect(l, t, r, b) else null
    }

    private fun scaleRectToBitmap(rect: Rect, scaleX: Float, scaleY: Float, bmpW: Int, bmpH: Int): Rect? {
        val l = (rect.left * scaleX).toInt().coerceIn(0, bmpW)
        val t = (rect.top * scaleY).toInt().coerceIn(0, bmpH)
        val r = (rect.right * scaleX).toInt().coerceIn(0, bmpW)
        val b = (rect.bottom * scaleY).toInt().coerceIn(0, bmpH)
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
        private const val MIN_SHORT_EDGE_PX = 320f
        private const val POSE_TIMEOUT_MS = 3500L
        private const val SEGMENTATION_TIMEOUT_MS = 3500L
        private const val FACE_TIMEOUT_MS = 2500L
    }
}
