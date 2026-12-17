package com.example.accessibility

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import com.example.data.model.PatchStyle
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

data class OverlayMaskPatch(
    val screenRect: Rect,
    val fillColor: Int,
    val isFullPhotoRemoval: Boolean = false,
    val isSolidBlackout: Boolean = false,
    val label: String? = null,
    val subRects: List<Rect> = emptyList(),
    val containerRect: Rect = screenRect
) {
    fun shifted(dx: Int, dy: Int): OverlayMaskPatch {
        if (dx == 0 && dy == 0) return this
        val movedRect = Rect(screenRect).apply { offset(dx, dy) }
        val movedContainer = Rect(containerRect).apply { offset(dx, dy) }
        val movedSubs = if (subRects.isEmpty()) {
            emptyList()
        } else {
            subRects.map { Rect(it).apply { offset(dx, dy) } }
        }
        return copy(screenRect = movedRect, subRects = movedSubs, containerRect = movedContainer)
    }

    fun snappedToContainer(freshContainer: Rect): OverlayMaskPatch {
        val dx = freshContainer.left - containerRect.left
        val dy = freshContainer.top - containerRect.top
        if (isFullPhotoRemoval) {
            return copy(
                screenRect = Rect(freshContainer),
                containerRect = Rect(freshContainer),
                subRects = emptyList()
            )
        }
        val movedRect = Rect(screenRect).apply { offset(dx, dy) }
        val movedSubs = subRects.map { Rect(it).apply { offset(dx, dy) } }
        return copy(
            screenRect = movedRect,
            subRects = movedSubs,
            containerRect = Rect(freshContainer)
        )
    }

    fun isVisibleWithin(screenWidth: Int, screenHeight: Int): Boolean {
        return screenRect.right > 0 &&
            screenRect.left < screenWidth &&
            screenRect.bottom > 0 &&
            screenRect.top < screenHeight
    }
}

/**
 * 100% solid opaque overlay attached via TYPE_ACCESSIBILITY_OVERLAY (zero screen-share timer,
 * zero SYSTEM_ALERT_WINDOW permission required).
 *
 * Keeps three independent layers:
 * - photoMasks: ML Kit verified photo/skin covers (glide smoothly in lockstep with scrolling via [shiftMasksBy])
 * - pendingPhotoMasks: instant solid pre-covers for newly scrolling-in unverified photo frames until ML finishes
 * - uiMasks: instant UI-tree covers (WhatsApp Muse AI buttons, non-Jewish text, custom words)
 */
class AccessibilityOverlayView(context: Context) : View(context) {

    @Volatile
    private var photoMasks: List<OverlayMaskPatch> = emptyList()

    @Volatile
    private var pendingPhotoMasks: List<OverlayMaskPatch> = emptyList()

    @Volatile
    private var uiMasks: List<OverlayMaskPatch> = emptyList()

    @Volatile
    private var patchStyle: PatchStyle = PatchStyle.COLOR_MATCHED_SOLID

    @Volatile
    var onMasksDrawnListener: ((Int) -> Unit)? = null

    private val maskRevision = AtomicLong(0L)
    private var lastDrawnRevision = 0L

    private val windowLocation = IntArray(2)
    private val tempRectF = RectF()

    // Standard SRC_OVER with strictly opaque alpha=255 fill guarantees zero bleed-through
    // while avoiding hardware-accelerated PorterDuff.SRC surface artifacts on OEM GPUs.
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updatePhotoMasks(masks: List<OverlayMaskPatch>, style: PatchStyle) {
        photoMasks = masks
        pendingPhotoMasks = emptyList()
        patchStyle = style
        if (masks.isNotEmpty()) {
            maskRevision.incrementAndGet()
        }
        postInvalidate()
    }

    fun updatePendingPhotoMasks(masks: List<OverlayMaskPatch>, style: PatchStyle) {
        pendingPhotoMasks = masks
        patchStyle = style
        if (masks.isNotEmpty()) {
            maskRevision.incrementAndGet()
        }
        postInvalidate()
    }

    fun updateUiMasks(masks: List<OverlayMaskPatch>) {
        uiMasks = masks
        if (masks.isNotEmpty()) {
            maskRevision.incrementAndGet()
        }
        postInvalidate()
    }

    /**
     * Smoothly translates all active masks in real time during scrolling so covers stay locked
     * onto their scrolling photos instead of disappearing or lagging behind.
     */
    fun shiftMasksBy(dx: Int, dy: Int, screenWidth: Int, screenHeight: Int) {
        if (dx == 0 && dy == 0) return
        var changed = false
        if (photoMasks.isNotEmpty()) {
            photoMasks = photoMasks
                .map { it.shifted(dx, dy) }
                .filter { it.isVisibleWithin(screenWidth, screenHeight) }
            changed = true
        }
        if (pendingPhotoMasks.isNotEmpty()) {
            pendingPhotoMasks = pendingPhotoMasks
                .map { it.shifted(dx, dy) }
                .filter { it.isVisibleWithin(screenWidth, screenHeight) }
            changed = true
        }
        if (uiMasks.isNotEmpty()) {
            uiMasks = uiMasks
                .map { it.shifted(dx, dy) }
                .filter { it.isVisibleWithin(screenWidth, screenHeight) }
            changed = true
        }
        if (changed) {
            postInvalidate()
        }
    }

    /**
     * Snaps active photo masks directly onto freshly queried getBoundsInScreen() container rects
     * during scrolling so covers never drift upward or lag behind scrolling ImageViews.
     */
    fun snapPhotoMasksToBounds(
        freshBounds: List<Rect>,
        screenWidth: Int,
        screenHeight: Int
    ) {
        val current = photoMasks
        if (current.isEmpty() || freshBounds.isEmpty()) return

        var changed = false
        val updated = current.map { patch ->
            val best = findBestMatchingContainer(patch.containerRect, freshBounds)
            if (best != null && (best != patch.containerRect)) {
                changed = true
                patch.snappedToContainer(best)
            } else {
                patch
            }
        }.filter { it.isVisibleWithin(screenWidth, screenHeight) }

        if (changed || updated.size != current.size) {
            photoMasks = updated
            postInvalidate()
        }
    }

    private fun findBestMatchingContainer(target: Rect, candidates: List<Rect>): Rect? {
        var bestRect: Rect? = null
        var bestScore = 0f
        val targetW = target.width().coerceAtLeast(1)
        val targetH = target.height().coerceAtLeast(1)
        for (c in candidates) {
            // Require similar horizontal span & width so we match the same ImageView as it scrolls vertically
            val dxLeft = kotlin.math.abs(c.left - target.left)
            val dWidth = kotlin.math.abs(c.width() - targetW)
            if (dxLeft > maxOf(48, targetW / 4) || dWidth > maxOf(48, targetW / 4)) continue

            val interL = maxOf(target.left, c.left)
            val interT = maxOf(target.top, c.top)
            val interR = min(target.right, c.right)
            val interB = min(target.bottom, c.bottom)
            val overlap = if (interR > interL && interB > interT) {
                val interArea = (interR - interL).toFloat() * (interB - interT).toFloat()
                val minArea = min(targetW * targetH, c.width() * c.height()).coerceAtLeast(1).toFloat()
                interArea / minArea
            } else {
                0f
            }
            val dy = kotlin.math.abs(c.centerY() - target.centerY())
            val score = if (overlap > 0.25f) {
                overlap + 1f
            } else if (dy < maxOf(targetH, 280)) {
                1f - (dy.toFloat() / maxOf(targetH, 280).toFloat())
            } else {
                0f
            }
            if (score > bestScore) {
                bestScore = score
                bestRect = c
            }
        }
        return if (bestScore >= 0.45f) bestRect else null
    }

    fun currentPhotoMaskRects(): List<Rect> = photoMasks.map { it.screenRect }

    fun currentPhotoPatches(): List<OverlayMaskPatch> = photoMasks

    fun fullPhotoRemovalPatches(): List<OverlayMaskPatch> = photoMasks.filter { it.isFullPhotoRemoval }

    fun clearPhotoMasks() {
        if (photoMasks.isNotEmpty() || pendingPhotoMasks.isNotEmpty()) {
            photoMasks = emptyList()
            pendingPhotoMasks = emptyList()
            postInvalidate()
        }
    }

    fun clearPendingPhotoMasks() {
        if (pendingPhotoMasks.isNotEmpty()) {
            pendingPhotoMasks = emptyList()
            postInvalidate()
        }
    }

    fun clearAll() {
        if (photoMasks.isNotEmpty() || pendingPhotoMasks.isNotEmpty() || uiMasks.isNotEmpty()) {
            photoMasks = emptyList()
            pendingPhotoMasks = emptyList()
            uiMasks = emptyList()
            postInvalidate()
        }
    }

    fun totalMaskCount(): Int = photoMasks.size + pendingPhotoMasks.size + uiMasks.size

    fun hasAnyMasks(): Boolean =
        photoMasks.isNotEmpty() || pendingPhotoMasks.isNotEmpty() || uiMasks.isNotEmpty()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val currentPhotos = photoMasks
        val currentPending = pendingPhotoMasks
        val currentUi = uiMasks
        if (currentPhotos.isEmpty() && currentPending.isEmpty() && currentUi.isEmpty()) return

        getLocationOnScreen(windowLocation)
        val offX = windowLocation[0].toFloat()
        val offY = windowLocation[1].toFloat()

        for (patch in currentPending) {
            drawPatch(canvas, patch, offX, offY)
        }
        for (patch in currentPhotos) {
            drawPatch(canvas, patch, offX, offY)
        }
        for (patch in currentUi) {
            drawPatch(canvas, patch, offX, offY)
        }

        val currentRev = maskRevision.get()
        if (currentRev != lastDrawnRevision) {
            lastDrawnRevision = currentRev
            val count = currentPending.size + currentPhotos.size + currentUi.size
            if (count > 0) {
                onMasksDrawnListener?.invoke(count)
            }
        }
    }

    private fun drawPatch(canvas: Canvas, patch: OverlayMaskPatch, offX: Float, offY: Float) {
        if (patch.isSolidBlackout) {
            toLocalRectF(patch.screenRect, offX, offY, tempRectF)
            if (tempRectF.width() <= 1f || tempRectF.height() <= 1f) return
            solidPaint.color = Color.BLACK // 100% opaque alpha=255
            canvas.drawRoundRect(tempRectF, 8f, 8f, solidPaint)
            return
        }

        val opaqueColor = when (patchStyle) {
            PatchStyle.SOLID_BLACK -> Color.BLACK
            PatchStyle.COLOR_MATCHED_SOLID -> (patch.fillColor and 0x00FFFFFF) or (0xFF shl 24)
            PatchStyle.FROSTED_BLUR -> Color.rgb(22, 28, 40)
        }

        if (patch.isFullPhotoRemoval || patch.subRects.isEmpty()) {
            toLocalRectF(patch.screenRect, offX, offY, tempRectF)
            if (tempRectF.width() <= 1f || tempRectF.height() <= 1f) return

            val radius = if (patch.isFullPhotoRemoval) {
                min(22f, min(tempRectF.width(), tempRectF.height()) * 0.08f)
            } else {
                12f
            }

            if (patchStyle == PatchStyle.FROSTED_BLUR) {
                drawOpaqueTileBlock(canvas, tempRectF)
            } else {
                solidPaint.color = opaqueColor
                canvas.drawRoundRect(tempRectF, radius, radius, solidPaint)
            }

            if (patch.isFullPhotoRemoval) {
                borderPaint.color = if (patchStyle == PatchStyle.SOLID_BLACK) {
                    Color.rgb(48, 54, 64)
                } else {
                    Color.rgb(64, 78, 102)
                }
                canvas.drawRoundRect(tempRectF, radius, radius, borderPaint)

                val badgeText = patch.label ?: "Photo Hidden"
                if (tempRectF.width() >= 150f && tempRectF.height() >= 76f) {
                    textPaint.color = Color.rgb(188, 200, 218)
                    textPaint.textSize = (tempRectF.width() / 16f).coerceIn(22f, 34f)
                    val baseline = tempRectF.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f)
                    canvas.drawText(badgeText, tempRectF.centerX(), baseline, textPaint)
                }
            }
        } else {
            // Tight fitted 100% opaque skin patches inside anatomical forbidden zone
            solidPaint.color = opaqueColor
            for (sub in patch.subRects) {
                toLocalRectF(sub, offX, offY, tempRectF)
                if (tempRectF.width() <= 1f || tempRectF.height() <= 1f) continue
                if (patchStyle == PatchStyle.FROSTED_BLUR) {
                    drawOpaqueTileBlock(canvas, tempRectF)
                } else {
                    canvas.drawRoundRect(tempRectF, 6f, 6f, solidPaint)
                }
            }
        }
    }

    private fun drawOpaqueTileBlock(canvas: Canvas, rect: RectF) {
        val step = 18f
        var y = rect.top
        var row = 0
        while (y < rect.bottom) {
            val yEnd = min(y + step, rect.bottom)
            var x = rect.left
            var col = 0
            while (x < rect.right) {
                val xEnd = min(x + step, rect.right)
                solidPaint.color = if ((row + col) % 2 == 0) {
                    Color.rgb(28, 36, 50)
                } else {
                    Color.rgb(16, 22, 34)
                }
                canvas.drawRect(x, y, xEnd, yEnd, solidPaint)
                x += step
                col++
            }
            y += step
            row++
        }
    }

    private fun toLocalRectF(screenRect: Rect, offX: Float, offY: Float, out: RectF) {
        out.set(
            screenRect.left - offX,
            screenRect.top - offY,
            screenRect.right - offX,
            screenRect.bottom - offY
        )
    }
}
