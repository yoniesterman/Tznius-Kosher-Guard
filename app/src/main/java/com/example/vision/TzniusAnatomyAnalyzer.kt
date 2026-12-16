package com.example.vision

import android.graphics.Rect
import com.example.data.model.VisionStrictness
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseLandmark
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class BodyPoint(
    val x: Float,
    val y: Float,
    val confidence: Float
) {
    fun isConfident(minConf: Float = MIN_LANDMARK_CONF): Boolean = confidence >= minConf

    companion object {
        const val MIN_LANDMARK_CONF = 0.45f
    }
}

data class PoseSnapshot(
    val nose: BodyPoint? = null,
    val leftEye: BodyPoint? = null,
    val rightEye: BodyPoint? = null,
    val leftEar: BodyPoint? = null,
    val rightEar: BodyPoint? = null,
    val leftMouth: BodyPoint? = null,
    val rightMouth: BodyPoint? = null,
    val leftShoulder: BodyPoint? = null,
    val rightShoulder: BodyPoint? = null,
    val leftElbow: BodyPoint? = null,
    val rightElbow: BodyPoint? = null,
    val leftWrist: BodyPoint? = null,
    val rightWrist: BodyPoint? = null,
    val leftHip: BodyPoint? = null,
    val rightHip: BodyPoint? = null,
    val leftKnee: BodyPoint? = null,
    val rightKnee: BodyPoint? = null,
    val leftAnkle: BodyPoint? = null,
    val rightAnkle: BodyPoint? = null
) {
    fun hasUsableBodyLandmarks(): Boolean {
        val coreCount = listOfNotNull(
            leftShoulder, rightShoulder,
            leftElbow, rightElbow,
            leftHip, rightHip,
            leftKnee, rightKnee
        ).count { it.isConfident() }
        return coreCount >= 2
    }

    companion object {
        fun fromMlKitPose(pose: Pose?): PoseSnapshot? {
            if (pose == null || pose.allPoseLandmarks.isEmpty()) return null
            fun lm(type: Int): BodyPoint? {
                val p = pose.getPoseLandmark(type) ?: return null
                return BodyPoint(p.position.x, p.position.y, p.inFrameLikelihood)
            }
            val snapshot = PoseSnapshot(
                nose = lm(PoseLandmark.NOSE),
                leftEye = lm(PoseLandmark.LEFT_EYE),
                rightEye = lm(PoseLandmark.RIGHT_EYE),
                leftEar = lm(PoseLandmark.LEFT_EAR),
                rightEar = lm(PoseLandmark.RIGHT_EAR),
                leftMouth = lm(PoseLandmark.LEFT_MOUTH),
                rightMouth = lm(PoseLandmark.RIGHT_MOUTH),
                leftShoulder = lm(PoseLandmark.LEFT_SHOULDER),
                rightShoulder = lm(PoseLandmark.RIGHT_SHOULDER),
                leftElbow = lm(PoseLandmark.LEFT_ELBOW),
                rightElbow = lm(PoseLandmark.RIGHT_ELBOW),
                leftWrist = lm(PoseLandmark.LEFT_WRIST),
                rightWrist = lm(PoseLandmark.RIGHT_WRIST),
                leftHip = lm(PoseLandmark.LEFT_HIP),
                rightHip = lm(PoseLandmark.RIGHT_HIP),
                leftKnee = lm(PoseLandmark.LEFT_KNEE),
                rightKnee = lm(PoseLandmark.RIGHT_KNEE),
                leftAnkle = lm(PoseLandmark.LEFT_ANKLE),
                rightAnkle = lm(PoseLandmark.RIGHT_ANKLE)
            )
            return if (snapshot.hasUsableBodyLandmarks()) snapshot else null
        }
    }
}

enum class SubjectModestyProfile {
    /** Default fail-safe: applies female Tznius rules (below neckline, above elbow, above mid-calf). */
    FEMALE_OR_UNKNOWN,

    /** Confirmed clearly male (beard or strong broad-shoulder + short-hair build): underwear zone only. */
    CLEARLY_MALE
}

data class AnatomyEvaluationResult(
    val isQuestionable: Boolean,
    val profile: SubjectModestyProfile,
    val violatingSkinMask: BooleanArray,
    val violatingSkinPixels: Int,
    val forbiddenZonePixels: Int,
    val personMinX: Int,
    val personMinY: Int,
    val personMaxX: Int,
    val personMaxY: Int,
    val skinMinX: Int,
    val skinMinY: Int,
    val skinMaxX: Int,
    val skinMaxY: Int,
    val reason: String
)

/**
 * Shared on-device anatomical Tznius engine combining ML Kit Pose Detection (33 landmarks),
 * ML Kit Face Detection, and ML Kit Selfie Segmentation.
 *
 * Enforces exact Halachic / Tznius boundaries:
 * - Faces are ALWAYS allowed.
 * - Females (and uncertain subjects, fail-safe):
 *     * Arms ABOVE elbow (shoulder -> elbow) = NOT allowed; forearms & hands (below elbow) = OK
 *     * Legs ABOVE mid-calf (hip -> knee -> mid-calf) = NOT allowed; lower calves, ankles & feet = OK
 *     * Below neckline (collarbone, shoulders, chest, torso, midriff) = NOT allowed
 * - Clearly Male subjects (confirmed by facial hair or broad-shoulder + short-hair silhouette):
 *     * ONLY the underwear / pelvic region (waistband -> upper-mid thigh) = NOT allowed
 */
object TzniusAnatomyAnalyzer {

    const val PERSON_CONFIDENCE_THRESHOLD = 0.50f
    const val PURE_SILHOUETTE_CONFIDENCE_THRESHOLD = 0.38f
    private const val HEADLESS_TORSO_CONTIGUOUS_SKIN_FRAC = 0.14f
    private const val STRONG_LANDMARK_CONF = 0.55f

    fun evaluateAnatomy(
        pixels: IntArray,
        w: Int,
        h: Int,
        personMask: FloatArray?,
        maskW: Int,
        maskH: Int,
        faceRects: List<Rect>,
        pose: PoseSnapshot?,
        strictness: VisionStrictness,
        isExactPhotoContainer: Boolean = true
    ): AnatomyEvaluationResult {
        val emptyMask = BooleanArray(w * h)
        if (w < 24 || h < 24 || pixels.size < w * h) {
            return cleanResult(emptyMask, SubjectModestyProfile.FEMALE_OR_UNKNOWN, "Too small")
        }

        // 1. Build face/head exclusion boxes (faces are ALWAYS okay)
        val allowedFaceBoxes = buildAllowedFaceBoxes(faceRects, pose, w, h)

        // 2. Estimate subject profile conservatively (defaults to FEMALE_OR_UNKNOWN unless strongly confirmed male)
        val profile = estimateSubjectProfile(
            pixels = pixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = maskW,
            maskH = maskH,
            faceRects = faceRects,
            pose = pose
        )

        // 3. Build forbidden anatomical zone pixel mask
        val forbiddenMask = BooleanArray(w * h)
        val allowedLimbMask = BooleanArray(w * h) // Forearms/hands & lower calves/ankles explicitly exempted
        var usedPoseGeometry = false
        var usedFaceFallback = false

        var bodyMinX = w
        var bodyMinY = h
        var bodyMaxX = 0
        var bodyMaxY = 0

        if (pose != null && pose.hasUsableBodyLandmarks()) {
            usedPoseGeometry = true
            populatePoseAnatomicalZones(
                pose = pose,
                profile = profile,
                w = w,
                h = h,
                forbiddenMask = forbiddenMask,
                allowedLimbMask = allowedLimbMask
            )
            // Compute body bounds from confident pose landmarks
            val allPts = listOfNotNull(
                pose.nose, pose.leftEar, pose.rightEar,
                pose.leftShoulder, pose.rightShoulder,
                pose.leftElbow, pose.rightElbow,
                pose.leftHip, pose.rightHip,
                pose.leftKnee, pose.rightKnee,
                pose.leftAnkle, pose.rightAnkle
            ).filter { it.isConfident() }
            for (pt in allPts) {
                val px = pt.x.toInt().coerceIn(0, w - 1)
                val py = pt.y.toInt().coerceIn(0, h - 1)
                if (px < bodyMinX) bodyMinX = px
                if (px > bodyMaxX) bodyMaxX = px
                if (py < bodyMinY) bodyMinY = py
                if (py > bodyMaxY) bodyMaxY = py
            }
        } else if (faceRects.isNotEmpty() && personMask != null && maskW > 0 && maskH > 0) {
            // Headshot / close-up upper-body fallback when full pose skeleton is cropped out
            if (profile == SubjectModestyProfile.CLEARLY_MALE) {
                // Close-up male portrait with no hips/pelvis visible -> strictly OK!
                return cleanResult(emptyMask, profile, "Modest male upper-body portrait")
            }
            usedFaceFallback = true
            for (face in faceRects) {
                val necklineY = (face.bottom + (face.height() * 0.24f)).toInt().coerceIn(0, h)
                val leftBound = (face.centerX() - (face.width() * 2.2f)).toInt().coerceIn(0, w - 1)
                val rightBound = (face.centerX() + (face.width() * 2.2f)).toInt().coerceIn(0, w - 1)
                val bottomBound = (face.bottom + (face.height() * 3.2f)).toInt().coerceIn(0, h - 1)
                for (y in necklineY..bottomBound) {
                    val rowOff = y * w
                    val my = (y * maskH) / h
                    val mRow = my * maskW
                    for (x in leftBound..rightBound) {
                        val mx = (x * maskW) / w
                        if (personMask[mRow + mx] >= PERSON_CONFIDENCE_THRESHOLD) {
                            forbiddenMask[rowOff + x] = true
                        }
                    }
                }
            }
        }

        // Compute personMask bounds and count
        var totalPersonMaskPx = 0
        var totalSilhouetteFallbackPx = 0
        var maxPersonConfidence = 0f
        if (personMask != null && maskW > 0 && maskH > 0) {
            for (y in 0 until h) {
                val my = (y * maskH) / h
                val mRow = my * maskW
                for (x in 0 until w) {
                    val mx = (x * maskW) / w
                    val conf = personMask[mRow + mx]
                    if (conf > maxPersonConfidence) maxPersonConfidence = conf
                    if (conf >= PURE_SILHOUETTE_CONFIDENCE_THRESHOLD) {
                        totalSilhouetteFallbackPx++
                        if (conf >= PERSON_CONFIDENCE_THRESHOLD) {
                            totalPersonMaskPx++
                        }
                        if (!usedPoseGeometry) {
                            if (x < bodyMinX) bodyMinX = x
                            if (x > bodyMaxX) bodyMaxX = x
                            if (y < bodyMinY) bodyMinY = y
                            if (y > bodyMaxY) bodyMaxY = y
                        }
                    }
                }
            }
        }

        val imagePx = (w * h).coerceAtLeast(1)
        val personFrac = totalPersonMaskPx.toFloat() / imagePx
        val silhouetteFallbackFrac = totalSilhouetteFallbackPx.toFloat() / imagePx

        // If neither Pose nor Face fired, fall back on SelfieSegmenter human body silhouette.
        // Medium shots, crowd cards, and close-up headless torso/belly shots often score 0.38-0.58.
        val usedPureSilhouetteFallback = !usedPoseGeometry && !usedFaceFallback
        if (usedPureSilhouetteFallback) {
            val minBodyFrac = if (isExactPhotoContainer) 0.04f else 0.035f
            if (personMask == null || silhouetteFallbackFrac < minBodyFrac) {
                // Headless close-up torso / pregnant belly fallback:
                // SelfieSegmenter can miss cropped torsos when no head is visible in frame.
                // Detect a large contiguous natural-shaded skin region (>= 14% of photo container)
                // while rejecting flat solid-color logos and whiteboards.
                if (isExactPhotoContainer && profile == SubjectModestyProfile.FEMALE_OR_UNKNOWN) {
                    val headlessResult = evaluateHeadlessContiguousSkinFallback(
                        pixels = pixels,
                        w = w,
                        h = h,
                        allowedFaceBoxes = allowedFaceBoxes,
                        maxPersonConfidence = maxPersonConfidence,
                        profile = profile
                    )
                    if (headlessResult != null) {
                        return headlessResult
                    }
                }
                return cleanResult(emptyMask, profile, "No person detected (logo/whiteboard/object)")
            }
            for (y in 0 until h) {
                val my = (y * maskH) / h
                val mRow = my * maskW
                val rowOff = y * w
                for (x in 0 until w) {
                    val mx = (x * maskW) / w
                    if (personMask[mRow + mx] >= PURE_SILHOUETTE_CONFIDENCE_THRESHOLD) {
                        forbiddenMask[rowOff + x] = true
                    }
                }
            }
        }

        // 4. Scan pixels strictly inside forbidden anatomical zones (excluding faces & allowed lower limbs)
        val violatingMask = BooleanArray(w * h)
        var forbiddenZonePx = 0
        var violatingSkinPx = 0
        var skinMinX = w
        var skinMinY = h
        var skinMaxX = 0
        var skinMaxY = 0

        // When Pose is confident, SelfieSegmenter can miss distant/full-body people — only intersect
        // with SelfieSegmenter if SelfieSegmenter actually detected significant person area (>8%)
        val intersectWithPersonMask = usedPoseGeometry &&
            personMask != null &&
            maskW > 0 &&
            maskH > 0 &&
            personFrac >= 0.08f

        for (y in 0 until h) {
            val rowOff = y * w
            val my = if (intersectWithPersonMask) (y * maskH) / h else 0
            val mRow = my * maskW
            for (x in 0 until w) {
                val idx = rowOff + x
                if (!forbiddenMask[idx]) continue
                if (allowedLimbMask[idx]) continue

                var inFace = false
                for (f in allowedFaceBoxes) {
                    if (x in f.left..f.right && y in f.top..f.bottom) {
                        inFace = true
                        break
                    }
                }
                if (inFace) continue

                if (intersectWithPersonMask) {
                    val mx = (x * maskW) / w
                    if (personMask!![mRow + mx] < 0.30f) continue
                }

                forbiddenZonePx++

                if (isSkinTonePixel(pixels[idx])) {
                    violatingSkinPx++
                    violatingMask[idx] = true
                    if (x < skinMinX) skinMinX = x
                    if (x > skinMaxX) skinMaxX = x
                    if (y < skinMinY) skinMinY = y
                    if (y > skinMaxY) skinMaxY = y
                }
            }
        }

        if (forbiddenZonePx < 20 || violatingSkinPx < 12) {
            return cleanResult(emptyMask, profile, "Modest clothing verified")
        }

        val skinRatioOfForbidden = violatingSkinPx.toFloat() / forbiddenZonePx.toFloat()
        val skinRatioOfImage = violatingSkinPx.toFloat() / imagePx.toFloat()

        // Anatomical thresholds tuned per detection mode (sensitive enough for crowd & partially occluded women)
        val minForbiddenSkinRatio = when {
            profile == SubjectModestyProfile.CLEARLY_MALE -> when (strictness) {
                VisionStrictness.STRICT -> 0.09f
                VisionStrictness.STANDARD -> 0.14f
                VisionStrictness.MODERATE -> 0.22f
            }
            usedPoseGeometry -> when (strictness) {
                VisionStrictness.STRICT -> 0.035f
                VisionStrictness.STANDARD -> 0.055f
                VisionStrictness.MODERATE -> 0.09f
            }
            usedFaceFallback -> when (strictness) {
                VisionStrictness.STRICT -> 0.035f
                VisionStrictness.STANDARD -> 0.055f
                VisionStrictness.MODERATE -> 0.09f
            }
            else -> when (strictness) {
                VisionStrictness.STRICT -> 0.035f
                VisionStrictness.STANDARD -> 0.055f
                VisionStrictness.MODERATE -> 0.09f
            }
        }

        val minImageSkinRatio = when {
            usedPoseGeometry && profile == SubjectModestyProfile.CLEARLY_MALE -> 0.003f
            usedPoseGeometry -> if (isExactPhotoContainer) 0.002f else 0.0015f
            usedFaceFallback -> 0.003f
            else -> if (isExactPhotoContainer) 0.004f else 0.003f
        }

        val isQuestionable = skinRatioOfForbidden >= minForbiddenSkinRatio &&
            skinRatioOfImage >= minImageSkinRatio

        if (!isQuestionable) {
            return cleanResult(emptyMask, profile, "Below anatomical skin threshold")
        }

        val reason = when (profile) {
            SubjectModestyProfile.CLEARLY_MALE ->
                "Male underwear-zone skin detected (${(skinRatioOfForbidden * 100).toInt()}%)"
            SubjectModestyProfile.FEMALE_OR_UNKNOWN ->
                "Tznius zone skin detected (${(skinRatioOfForbidden * 100).toInt()}% in restricted zone)"
        }

        return AnatomyEvaluationResult(
            isQuestionable = true,
            profile = profile,
            violatingSkinMask = violatingMask,
            violatingSkinPixels = violatingSkinPx,
            forbiddenZonePixels = forbiddenZonePx,
            personMinX = if (bodyMinX <= bodyMaxX) bodyMinX else skinMinX,
            personMinY = if (bodyMinY <= bodyMaxY) bodyMinY else skinMinY,
            personMaxX = if (bodyMinX <= bodyMaxX) bodyMaxX else skinMaxX,
            personMaxY = if (bodyMinY <= bodyMaxY) bodyMaxY else skinMaxY,
            skinMinX = skinMinX,
            skinMinY = skinMinY,
            skinMaxX = skinMaxX,
            skinMaxY = skinMaxY,
            reason = reason
        )
    }

    /**
     * Headless close-up torso / pregnant belly fallback when Pose, Face, and SelfieSegmenter
     * miss a cropped body shot with no head in frame.
     *
     * Finds the largest contiguous skin-tone region outside any face box. Requires >= 14% of the
     * photo area AND natural photographic shading (or weak SelfieSegmenter person signal >= 0.18f)
     * so flat single-color UI cards, logos, and whiteboards stay completely unaffected.
     */
    private fun evaluateHeadlessContiguousSkinFallback(
        pixels: IntArray,
        w: Int,
        h: Int,
        allowedFaceBoxes: List<Rect>,
        maxPersonConfidence: Float,
        profile: SubjectModestyProfile
    ): AnatomyEvaluationResult? {
        val totalPx = (w * h).coerceAtLeast(1)
        val isSkin = BooleanArray(totalPx)
        var totalSkinPx = 0

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                if (!isSkinTonePixel(pixels[idx])) continue
                var inFace = false
                for (f in allowedFaceBoxes) {
                    if (x in f.left..f.right && y in f.top..f.bottom) {
                        inFace = true
                        break
                    }
                }
                if (!inFace) {
                    isSkin[idx] = true
                    totalSkinPx++
                }
            }
        }

        val minContiguousPx = (totalPx * HEADLESS_TORSO_CONTIGUOUS_SKIN_FRAC).toInt().coerceAtLeast(64)
        if (totalSkinPx < minContiguousPx) return null

        // BFS to locate the largest 4-connected contiguous skin region
        val visited = BooleanArray(totalPx)
        val queue = IntArray(totalPx)
        var bestCount = 0
        var bestSeed = -1
        var bestMinLuma = 255
        var bestMaxLuma = 0

        for (start in 0 until totalPx) {
            if (!isSkin[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var compCount = 0
            var minLuma = 255
            var maxLuma = 0

            while (head < tail) {
                val cur = queue[head++]
                compCount++
                val luma = pixelLuma(pixels[cur])
                if (luma < minLuma) minLuma = luma
                if (luma > maxLuma) maxLuma = luma

                val cx = cur % w
                val cy = cur / w
                if (cx > 0) {
                    val left = cur - 1
                    if (isSkin[left] && !visited[left]) {
                        visited[left] = true
                        queue[tail++] = left
                    }
                }
                if (cx + 1 < w) {
                    val right = cur + 1
                    if (isSkin[right] && !visited[right]) {
                        visited[right] = true
                        queue[tail++] = right
                    }
                }
                if (cy > 0) {
                    val up = cur - w
                    if (isSkin[up] && !visited[up]) {
                        visited[up] = true
                        queue[tail++] = up
                    }
                }
                if (cy + 1 < h) {
                    val down = cur + w
                    if (isSkin[down] && !visited[down]) {
                        visited[down] = true
                        queue[tail++] = down
                    }
                }
            }

            if (compCount > bestCount) {
                bestCount = compCount
                bestSeed = start
                bestMinLuma = minLuma
                bestMaxLuma = maxLuma
            }
        }

        if (bestCount < minContiguousPx || bestSeed < 0) return null

        // Reject flat uniform solid-color logos/whiteboards unless SelfieSegmenter saw a weak human signal
        val hasPhotographicShading = (bestMaxLuma - bestMinLuma) >= 10
        if (!hasPhotographicShading && maxPersonConfidence < 0.18f) {
            return null
        }

        // Reconstruct exact mask & bounds for the largest contiguous skin component
        val mask = BooleanArray(totalPx)
        var head = 0
        var tail = 0
        queue[tail++] = bestSeed
        mask[bestSeed] = true
        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w
            if (cx < minX) minX = cx
            if (cx > maxX) maxX = cx
            if (cy < minY) minY = cy
            if (cy > maxY) maxY = cy

            if (cx > 0) {
                val left = cur - 1
                if (isSkin[left] && !mask[left]) {
                    mask[left] = true
                    queue[tail++] = left
                }
            }
            if (cx + 1 < w) {
                val right = cur + 1
                if (isSkin[right] && !mask[right]) {
                    mask[right] = true
                    queue[tail++] = right
                }
            }
            if (cy > 0) {
                val up = cur - w
                if (isSkin[up] && !mask[up]) {
                    mask[up] = true
                    queue[tail++] = up
                }
            }
            if (cy + 1 < h) {
                val down = cur + w
                if (isSkin[down] && !mask[down]) {
                    mask[down] = true
                    queue[tail++] = down
                }
            }
        }

        val fracPct = ((bestCount.toFloat() / totalPx.toFloat()) * 100f).toInt()
        return AnatomyEvaluationResult(
            isQuestionable = true,
            profile = profile,
            violatingSkinMask = mask,
            violatingSkinPixels = bestCount,
            forbiddenZonePixels = totalPx,
            personMinX = minX,
            personMinY = minY,
            personMaxX = maxX,
            personMaxY = maxY,
            skinMinX = minX,
            skinMinY = minY,
            skinMaxX = maxX,
            skinMaxY = maxY,
            reason = "Headless close-up torso skin detected ($fracPct% contiguous skin)"
        )
    }

    /**
     * Populates exact Halachic / Tznius anatomical forbidden zones & explicitly allowed lower limbs
     * directly from 33 ML Kit Pose landmarks.
     */
    private fun populatePoseAnatomicalZones(
        pose: PoseSnapshot,
        profile: SubjectModestyProfile,
        w: Int,
        h: Int,
        forbiddenMask: BooleanArray,
        allowedLimbMask: BooleanArray
    ) {
        val ls = pose.leftShoulder?.takeIf { it.isConfident() }
        val rs = pose.rightShoulder?.takeIf { it.isConfident() }
        val lh = pose.leftHip?.takeIf { it.isConfident() }
        val rh = pose.rightHip?.takeIf { it.isConfident() }
        val lk = pose.leftKnee?.takeIf { it.isConfident() }
        val rk = pose.rightKnee?.takeIf { it.isConfident() }
        val la = pose.leftAnkle?.takeIf { it.isConfident() }
        val ra = pose.rightAnkle?.takeIf { it.isConfident() }
        val le = pose.leftElbow?.takeIf { it.isConfident() }
        val re = pose.rightElbow?.takeIf { it.isConfident() }
        val lw = pose.leftWrist?.takeIf { it.isConfident() }
        val rw = pose.rightWrist?.takeIf { it.isConfident() }

        val shoulderW = if (ls != null && rs != null) hypot(ls.x - rs.x, ls.y - rs.y) else 0f
        val hipW = if (lh != null && rh != null) hypot(lh.x - rh.x, lh.y - rh.y) else shoulderW * 0.85f
        val shoulderMidY = when {
            ls != null && rs != null -> (ls.y + rs.y) * 0.5f
            ls != null -> ls.y
            rs != null -> rs.y
            else -> null
        }
        val hipMidY = when {
            lh != null && rh != null -> (lh.y + rh.y) * 0.5f
            lh != null -> lh.y
            rh != null -> rh.y
            else -> null
        }
        val torsoH = when {
            shoulderMidY != null && hipMidY != null -> max(16f, hipMidY - shoulderMidY)
            shoulderW > 0f -> shoulderW * 1.35f
            hipW > 0f -> hipW * 1.55f
            else -> h * 0.30f
        }

        // === MALE RULE: ONLY underwear / pelvic zone is forbidden ===
        if (profile == SubjectModestyProfile.CLEARLY_MALE) {
            if (lh == null && rh == null) return
            val hMidX = when {
                lh != null && rh != null -> (lh.x + rh.x) * 0.5f
                lh != null -> lh.x
                else -> rh!!.x
            }
            val hMidY = hipMidY ?: return
            val effHipW = max(hipW, max(torsoH * 0.55f, w * 0.14f))
            val thighLen = when {
                lh != null && lk != null -> hypot(lh.x - lk.x, lh.y - lk.y)
                rh != null && rk != null -> hypot(rh.x - rk.x, rh.y - rk.y)
                else -> torsoH * 0.80f
            }.coerceAtLeast(18f)

            val leftX = (hMidX - effHipW * 0.72f).toInt().coerceIn(0, w - 1)
            val rightX = (hMidX + effHipW * 0.72f).toInt().coerceIn(0, w - 1)
            val topY = (hMidY - thighLen * 0.16f).toInt().coerceIn(0, h - 1)
            val bottomY = (hMidY + thighLen * 0.36f).toInt().coerceIn(0, h - 1)
            fillRectMask(forbiddenMask, w, h, leftX, topY, rightX, bottomY)
            return
        }

        // === FEMALE / UNKNOWN RULES ===
        // 1. BELOW NECKLINE (collarbone, shoulders, chest, torso, midriff, back)
        if (ls != null && rs != null) {
            val topY = min(ls.y, rs.y) - torsoH * 0.08f
            val bottomY = if (hipMidY != null) {
                hipMidY + torsoH * 0.14f
            } else {
                max(ls.y, rs.y) + torsoH * 1.05f
            }
            val topMinX = min(ls.x, rs.x) - shoulderW * 0.22f
            val topMaxX = max(ls.x, rs.x) + shoulderW * 0.22f
            val botMinX = if (lh != null && rh != null) {
                min(lh.x, rh.x) - hipW * 0.24f
            } else {
                topMinX
            }
            val botMaxX = if (lh != null && rh != null) {
                max(lh.x, rh.x) + hipW * 0.24f
            } else {
                topMaxX
            }
            fillTrapezoidMask(
                mask = forbiddenMask,
                w = w,
                h = h,
                topY = topY,
                bottomY = bottomY,
                topLeftX = topMinX,
                topRightX = topMaxX,
                botLeftX = botMinX,
                botRightX = botMaxX
            )
        } else if ((ls != null || rs != null) && (lh != null || rh != null)) {
            // Side-profile view with one shoulder & one hip visible
            val s = ls ?: rs!!
            val hp = lh ?: rh!!
            val radius = max(12f, torsoH * 0.30f)
            fillCapsuleMask(forbiddenMask, w, h, s.x, s.y, hp.x, hp.y, radius)
        }

        // 2. UPPER ARMS ABOVE ELBOW (shoulder -> elbow ONLY; forearm elbow -> wrist is ALLOWED)
        if (ls != null && le != null) {
            val upperArmLen = hypot(ls.x - le.x, ls.y - le.y)
            val armRadius = max(6f, upperArmLen * 0.22f)
            // Stop at 94% toward elbow so elbow crease/forearm stay clean
            val endX = ls.x + (le.x - ls.x) * 0.94f
            val endY = ls.y + (le.y - ls.y) * 0.94f
            fillCapsuleMask(forbiddenMask, w, h, ls.x, ls.y, endX, endY, armRadius)
        }
        if (rs != null && re != null) {
            val upperArmLen = hypot(rs.x - re.x, rs.y - re.y)
            val armRadius = max(6f, upperArmLen * 0.22f)
            val endX = rs.x + (re.x - rs.x) * 0.94f
            val endY = rs.y + (re.y - rs.y) * 0.94f
            fillCapsuleMask(forbiddenMask, w, h, rs.x, rs.y, endX, endY, armRadius)
        }

        // Explicitly exempt forearms & hands below elbows (so hands/forearms resting near body stay OK)
        if (le != null && lw != null) {
            val foreLen = hypot(le.x - lw.x, le.y - lw.y)
            val startX = le.x + (lw.x - le.x) * 0.14f
            val startY = le.y + (lw.y - le.y) * 0.14f
            val foreRadius = max(5f, foreLen * 0.18f)
            fillCapsuleMask(allowedLimbMask, w, h, startX, startY, lw.x, lw.y, foreRadius)
        }
        if (re != null && rw != null) {
            val foreLen = hypot(re.x - rw.x, re.y - rw.y)
            val startX = re.x + (rw.x - re.x) * 0.14f
            val startY = re.y + (rw.y - re.y) * 0.14f
            val foreRadius = max(5f, foreLen * 0.18f)
            fillCapsuleMask(allowedLimbMask, w, h, startX, startY, rw.x, rw.y, foreRadius)
        }

        // 3. LEGS ABOVE MID-CALF (hip -> knee -> mid-calf ONLY; lower calf/ankle/foot are ALLOWED)
        addForbiddenLegZone(lh, lk, la, torsoH, w, h, forbiddenMask, allowedLimbMask)
        addForbiddenLegZone(rh, rk, ra, torsoH, w, h, forbiddenMask, allowedLimbMask)

        // Also bridge pelvic/upper-thigh region between left & right hip when both hips are visible
        if (lh != null && rh != null) {
            val pelvisDepth = when {
                lk != null -> hypot(lh.x - lk.x, lh.y - lk.y) * 0.30f
                rk != null -> hypot(rh.x - rk.x, rh.y - rk.y) * 0.30f
                else -> torsoH * 0.24f
            }.coerceAtLeast(10f)
            fillRectMask(
                mask = forbiddenMask,
                w = w,
                h = h,
                left = (min(lh.x, rh.x) - hipW * 0.22f).toInt(),
                top = (min(lh.y, rh.y) - pelvisDepth * 0.2f).toInt(),
                right = (max(lh.x, rh.x) + hipW * 0.22f).toInt(),
                bottom = (max(lh.y, rh.y) + pelvisDepth).toInt()
            )
        }
    }

    private fun addForbiddenLegZone(
        hip: BodyPoint?,
        knee: BodyPoint?,
        ankle: BodyPoint?,
        torsoH: Float,
        w: Int,
        h: Int,
        forbiddenMask: BooleanArray,
        allowedLimbMask: BooleanArray
    ) {
        if (hip != null && knee != null) {
            val thighLen = hypot(hip.x - knee.x, hip.y - knee.y)
            val thighRadius = max(8f, thighLen * 0.25f)
            fillCapsuleMask(forbiddenMask, w, h, hip.x, hip.y, knee.x, knee.y, thighRadius)

            if (ankle != null) {
                // Exact anatomical mid-calf = midpoint between knee and ankle
                val midCalfX = (knee.x + ankle.x) * 0.5f
                val midCalfY = (knee.y + ankle.y) * 0.5f
                val shinLen = hypot(knee.x - ankle.x, knee.y - ankle.y)
                val upperCalfRadius = max(6f, shinLen * 0.18f)
                fillCapsuleMask(forbiddenMask, w, h, knee.x, knee.y, midCalfX, midCalfY, upperCalfRadius)

                // Explicitly exempt lower calf & ankle (below mid-calf)
                val lowerStartX = knee.x + (ankle.x - knee.x) * 0.56f
                val lowerStartY = knee.y + (ankle.y - knee.y) * 0.56f
                fillCapsuleMask(allowedLimbMask, w, h, lowerStartX, lowerStartY, ankle.x, ankle.y, upperCalfRadius)
            } else {
                // Ankle cropped out of bottom of frame: cover upper calf below knee
                val dx = knee.x - hip.x
                val dy = knee.y - hip.y
                val norm = hypot(dx, dy).coerceAtLeast(1f)
                val extLen = thighLen * 0.42f
                val upperCalfRadius = max(6f, thighLen * 0.19f)
                fillCapsuleMask(
                    forbiddenMask,
                    w,
                    h,
                    knee.x,
                    knee.y,
                    knee.x + (dx / norm) * extLen,
                    knee.y + (dy / norm) * extLen,
                    upperCalfRadius
                )
            }
        } else if (knee != null && ankle != null) {
            // Photo cropped below hips showing knees + calves
            val midCalfX = (knee.x + ankle.x) * 0.5f
            val midCalfY = (knee.y + ankle.y) * 0.5f
            val shinLen = hypot(knee.x - ankle.x, knee.y - ankle.y)
            val upperCalfRadius = max(6f, shinLen * 0.19f)
            fillCapsuleMask(forbiddenMask, w, h, knee.x, knee.y, midCalfX, midCalfY, upperCalfRadius)
        } else if (hip != null && torsoH > 20f && hip.y < h * 0.85f) {
            // Hips visible near bottom of frame, knees just cropped below
            val thighRadius = max(8f, torsoH * 0.22f)
            fillCapsuleMask(
                forbiddenMask,
                w,
                h,
                hip.x,
                hip.y,
                hip.x,
                min(h - 1f, hip.y + torsoH * 0.65f),
                thighRadius
            )
        }
    }

    /**
     * Conservative on-device subject modesty profile estimator.
     * Defaults to FEMALE_OR_UNKNOWN unless strong unambiguous male evidence is present for
     * ALL visible people in the frame:
     * - Multi-person frames (`faceRects.size > 1`): ONLY returns CLEARLY_MALE when EVERY
     *   detected face is confirmed male (facial hair cue). A man standing next to a woman
     *   or an unverified person NEVER downgrades Tznius rules for the frame.
     * - Single-person frames (`faceRects.size == 1`): confirmed by visible beard / dark facial hair
     *   OR broad male shoulder-to-hip ratio (>= 1.28) combined with short-hair neck profile.
     */
    internal fun estimateSubjectProfile(
        pixels: IntArray,
        w: Int,
        h: Int,
        personMask: FloatArray?,
        maskW: Int,
        maskH: Int,
        faceRects: List<Rect>,
        pose: PoseSnapshot?
    ): SubjectModestyProfile {
        if (faceRects.isEmpty()) {
            return SubjectModestyProfile.FEMALE_OR_UNKNOWN
        }

        // Multi-person fail-safe: EVERY detected face must independently confirm male!
        if (faceRects.size > 1) {
            val allFacesConfirmedMale = faceRects.all { face ->
                face.width() >= 22 &&
                    face.height() >= 22 &&
                    hasFacialHairBeardCue(pixels, w, h, face)
            }
            return if (allFacesConfirmedMale) {
                SubjectModestyProfile.CLEARLY_MALE
            } else {
                SubjectModestyProfile.FEMALE_OR_UNKNOWN
            }
        }

        // Single detected face: Cue 1 (beard / facial hair check)
        val primaryFace = faceRects.first()
        if (primaryFace.width() >= 22 &&
            primaryFace.height() >= 22 &&
            hasFacialHairBeardCue(pixels, w, h, primaryFace)
        ) {
            return SubjectModestyProfile.CLEARLY_MALE
        }

        // Single detected face: Cue 2 (broad male shoulder-to-hip ratio + short hair)
        val ls = pose?.leftShoulder?.takeIf { it.isConfident(STRONG_LANDMARK_CONF) }
        val rs = pose?.rightShoulder?.takeIf { it.isConfident(STRONG_LANDMARK_CONF) }
        val lh = pose?.leftHip?.takeIf { it.isConfident(STRONG_LANDMARK_CONF) }
        val rh = pose?.rightHip?.takeIf { it.isConfident(STRONG_LANDMARK_CONF) }
        if (ls != null && rs != null && lh != null && rh != null) {
            val shoulderW = hypot(ls.x - rs.x, ls.y - rs.y)
            val hipW = hypot(lh.x - rh.x, lh.y - rh.y)
            if (hipW >= 10f && (shoulderW / hipW) >= 1.28f) {
                if (personMask != null && maskW > 0 && maskH > 0) {
                    if (hasShortHairNeckProfile(personMask, maskW, maskH, w, h, primaryFace, min(ls.y, rs.y).toInt())) {
                        return SubjectModestyProfile.CLEARLY_MALE
                    }
                }
            }
        }

        return SubjectModestyProfile.FEMALE_OR_UNKNOWN
    }

    private fun hasFacialHairBeardCue(pixels: IntArray, w: Int, h: Int, face: Rect): Boolean {
        val left = (face.left + (face.width() * 0.20f)).toInt().coerceIn(0, w - 1)
        val right = (face.right - (face.width() * 0.20f)).toInt().coerceIn(0, w - 1)
        if (right - left < 8) return false

        val upperTop = (face.top + (face.height() * 0.20f)).toInt().coerceIn(0, h - 1)
        val upperBot = (face.top + (face.height() * 0.52f)).toInt().coerceIn(0, h - 1)
        val lowerTop = (face.top + (face.height() * 0.68f)).toInt().coerceIn(0, h - 1)
        val lowerBot = (face.top + (face.height() * 0.96f)).toInt().coerceIn(0, h - 1)
        if (upperBot <= upperTop || lowerBot <= lowerTop) return false

        var upperCount = 0
        var upperSkin = 0
        var upperLumaSum = 0L
        for (y in upperTop..upperBot) {
            val rowOff = y * w
            for (x in left..right) {
                val c = pixels[rowOff + x]
                upperCount++
                if (isSkinTonePixel(c)) upperSkin++
                upperLumaSum += pixelLuma(c)
            }
        }
        if (upperCount == 0) return false
        val upperSkinRatio = upperSkin.toFloat() / upperCount
        if (upperSkinRatio < 0.35f) return false
        val upperAvgLuma = (upperLumaSum / upperCount).toInt()

        var lowerCount = 0
        var lowerSkin = 0
        var lowerDarkHair = 0
        for (y in lowerTop..lowerBot) {
            val rowOff = y * w
            for (x in left..right) {
                val c = pixels[rowOff + x]
                lowerCount++
                val isSkin = isSkinTonePixel(c)
                if (isSkin) lowerSkin++
                val luma = pixelLuma(c)
                if (!isSkin && luma < upperAvgLuma - 28 && luma < 115) {
                    lowerDarkHair++
                }
            }
        }
        if (lowerCount == 0) return false
        val lowerSkinRatio = lowerSkin.toFloat() / lowerCount
        val beardFrac = lowerDarkHair.toFloat() / lowerCount
        return beardFrac >= 0.42f && lowerSkinRatio <= upperSkinRatio * 0.55f
    }

    private fun hasShortHairNeckProfile(
        personMask: FloatArray,
        maskW: Int,
        maskH: Int,
        w: Int,
        h: Int,
        face: Rect,
        shoulderTopY: Int
    ): Boolean {
        val neckTop = (face.bottom - (face.height() * 0.05f)).toInt().coerceIn(0, h - 1)
        val neckBot = min(shoulderTopY, face.bottom + (face.height() * 0.45f).toInt()).coerceIn(0, h - 1)
        if (neckBot - neckTop < 4) return true

        val sidePad = (face.width() * 0.45f).toInt().coerceAtLeast(6)
        val leftStart = (face.left - sidePad).coerceIn(0, w - 1)
        val leftEnd = (face.left - (face.width() * 0.08f).toInt()).coerceIn(0, w - 1)
        val rightStart = (face.right + (face.width() * 0.08f).toInt()).coerceIn(0, w - 1)
        val rightEnd = (face.right + sidePad).coerceIn(0, w - 1)

        var totalSide = 0
        var hairOccupied = 0
        for (y in neckTop..neckBot) {
            val my = (y * maskH) / h
            val mRow = my * maskW
            for (x in leftStart..leftEnd) {
                totalSide++
                if (personMask[mRow + (x * maskW) / w] >= PERSON_CONFIDENCE_THRESHOLD) hairOccupied++
            }
            for (x in rightStart..rightEnd) {
                totalSide++
                if (personMask[mRow + (x * maskW) / w] >= PERSON_CONFIDENCE_THRESHOLD) hairOccupied++
            }
        }
        if (totalSide == 0) return false
        return (hairOccupied.toFloat() / totalSide) < 0.22f
    }

    private fun buildAllowedFaceBoxes(
        faceRects: List<Rect>,
        pose: PoseSnapshot?,
        w: Int,
        h: Int
    ): List<Rect> {
        val out = mutableListOf<Rect>()
        for (f in faceRects) {
            val padX = (f.width() * 0.12f).toInt()
            val padTop = (f.height() * 0.14f).toInt()
            val padBot = (f.height() * 0.08f).toInt()
            out.add(
                Rect(
                    (f.left - padX).coerceIn(0, w),
                    (f.top - padTop).coerceIn(0, h),
                    (f.right + padX).coerceIn(0, w),
                    (f.bottom + padBot).coerceIn(0, h)
                )
            )
        }
        // Also derive a head box from Pose facial landmarks (protects profile/tilted faces FaceDetector may miss)
        if (pose != null) {
            val headPts = listOfNotNull(
                pose.nose, pose.leftEye, pose.rightEye,
                pose.leftEar, pose.rightEar, pose.leftMouth, pose.rightMouth
            ).filter { it.isConfident() }
            if (headPts.size >= 2) {
                val minX = headPts.minOf { it.x }
                val maxX = headPts.maxOf { it.x }
                val minY = headPts.minOf { it.y }
                val maxY = headPts.maxOf { it.y }
                val span = max(maxX - minX, maxY - minY).coerceAtLeast(10f)
                val shoulderLimitY = listOfNotNull(
                    pose.leftShoulder?.takeIf { it.isConfident() }?.y,
                    pose.rightShoulder?.takeIf { it.isConfident() }?.y
                ).minOrNull() ?: h.toFloat()

                val top = (minY - span * 0.65f).toInt().coerceIn(0, h)
                val bottom = min(maxY + span * 0.35f, shoulderLimitY - span * 0.12f).toInt().coerceIn(top, h)
                out.add(
                    Rect(
                        (minX - span * 0.45f).toInt().coerceIn(0, w),
                        top,
                        (maxX + span * 0.45f).toInt().coerceIn(0, w),
                        bottom
                    )
                )
            }
        }
        return out
    }

    private fun fillRectMask(mask: BooleanArray, w: Int, h: Int, left: Int, top: Int, right: Int, bottom: Int) {
        val x0 = left.coerceIn(0, w - 1)
        val x1 = right.coerceIn(0, w - 1)
        val y0 = top.coerceIn(0, h - 1)
        val y1 = bottom.coerceIn(0, h - 1)
        if (x1 < x0 || y1 < y0) return
        for (y in y0..y1) {
            val rowOff = y * w
            for (x in x0..x1) {
                mask[rowOff + x] = true
            }
        }
    }

    private fun fillTrapezoidMask(
        mask: BooleanArray,
        w: Int,
        h: Int,
        topY: Float,
        bottomY: Float,
        topLeftX: Float,
        topRightX: Float,
        botLeftX: Float,
        botRightX: Float
    ) {
        val y0 = topY.toInt().coerceIn(0, h - 1)
        val y1 = bottomY.toInt().coerceIn(0, h - 1)
        if (y1 <= y0) return
        val spanY = (y1 - y0).toFloat().coerceAtLeast(1f)
        for (y in y0..y1) {
            val t = (y - y0) / spanY
            val lx = (topLeftX + (botLeftX - topLeftX) * t).toInt().coerceIn(0, w - 1)
            val rx = (topRightX + (botRightX - topRightX) * t).toInt().coerceIn(0, w - 1)
            if (rx < lx) continue
            val rowOff = y * w
            for (x in lx..rx) {
                mask[rowOff + x] = true
            }
        }
    }

    private fun fillCapsuleMask(
        mask: BooleanArray,
        w: Int,
        h: Int,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float
    ) {
        val r = radius.coerceAtLeast(3f)
        val rSq = r * r
        val minX = (min(x1, x2) - r).toInt().coerceIn(0, w - 1)
        val maxX = (max(x1, x2) + r).toInt().coerceIn(0, w - 1)
        val minY = (min(y1, y2) - r).toInt().coerceIn(0, h - 1)
        val maxY = (max(y1, y2) + r).toInt().coerceIn(0, h - 1)
        val dx = x2 - x1
        val dy = y2 - y1
        val segLenSq = dx * dx + dy * dy

        for (y in minY..maxY) {
            val rowOff = y * w
            for (x in minX..maxX) {
                val px = x.toFloat()
                val py = y.toFloat()
                val distSq = if (segLenSq < 1e-3f) {
                    (px - x1) * (px - x1) + (py - y1) * (py - y1)
                } else {
                    val t = (((px - x1) * dx + (py - y1) * dy) / segLenSq).coerceIn(0f, 1f)
                    val cx = x1 + t * dx
                    val cy = y1 + t * dy
                    (px - cx) * (px - cx) + (py - cy) * (py - cy)
                }
                if (distSq <= rSq) {
                    mask[rowOff + x] = true
                }
            }
        }
    }

    /**
     * Multi-tone human skin detector covering fair, sunlit, olive, tan, brown, and deep skin tones
     * while rejecting whiteboards, blue/green/black clothing, and saturated red/orange UI logos.
     */
    fun isSkinTonePixel(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        if (r < 54 || g < 26 || b < 14) return false
        if (r <= g || r <= b) return false
        if (r - g < 6 || r - b < 12) return false
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val chroma = maxC - minC
        if (chroma < 12) return false
        if (chroma * 100 < maxC * 9 || chroma * 100 > maxC * 78) return false

        val y = (299 * r + 587 * g + 114 * b) / 1000
        val cb = 128 + (-169 * r - 331 * g + 500 * b) / 1000
        val cr = 128 + (500 * r - 419 * g - 81 * b) / 1000
        return y in 36..249 && cb in 74..131 && cr in 129..180
    }

    private fun pixelLuma(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000
    }

    private fun cleanResult(
        emptyMask: BooleanArray,
        profile: SubjectModestyProfile,
        reason: String
    ): AnatomyEvaluationResult = AnatomyEvaluationResult(
        isQuestionable = false,
        profile = profile,
        violatingSkinMask = emptyMask,
        violatingSkinPixels = 0,
        forbiddenZonePixels = 0,
        personMinX = 0,
        personMinY = 0,
        personMaxX = 0,
        personMaxY = 0,
        skinMinX = 0,
        skinMinY = 0,
        skinMaxX = 0,
        skinMaxY = 0,
        reason = reason
    )
}
