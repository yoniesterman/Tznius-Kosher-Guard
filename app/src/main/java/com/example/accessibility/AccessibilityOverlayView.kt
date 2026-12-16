package com.example.accessibility

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import com.example.data.model.PatchStyle
import kotlin.math.min

data class OverlayMaskPatch(
    val screenRect: Rect,
    val fillColor: Int,
    val isFullPhotoRemoval: Boolean = false,
    val isSolidBlackout: Boolean = false,
    val label: String? = null,
    val subRects: List<Rect> = emptyList()
)

/**
 * 100% solid opaque overlay attached via TYPE_ACCESSIBILITY_OVERLAY (zero screen-share timer,
 * zero SYSTEM_ALERT_WINDOW permission required).
 *
 * Keeps two independent layers:
 * - photoMasks: ML Kit verified photo/skin covers (cleared immediately during active scroll so
 *   zero stale covers ever drift across the screen, then snapped cleanly when scrolling pauses)
 * - uiMasks: instant UI-tree covers (WhatsApp Muse AI buttons, non-Jewish text, custom words)
 */
class AccessibilityOverlayView(context: Context) : View(context) {

    @Volatile
    private var photoMasks: List<OverlayMaskPatch> = emptyList()

    @Volatile
    private var uiMasks: List<OverlayMaskPatch> = emptyList()

    @Volatile
    private var patchStyle: PatchStyle = PatchStyle.COLOR_MATCHED_SOLID

    private val windowLocation = IntArray(2)
    private val tempRectF = RectF()

    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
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
        patchStyle = style
        postInvalidate()
    }

    fun updateUiMasks(masks: List<OverlayMaskPatch>) {
        uiMasks = masks
        postInvalidate()
    }

    fun clearPhotoMasks() {
        if (photoMasks.isNotEmpty()) {
            photoMasks = emptyList()
            postInvalidate()
        }
    }

    fun clearAll() {
        if (photoMasks.isNotEmpty() || uiMasks.isNotEmpty()) {
            photoMasks = emptyList()
            uiMasks = emptyList()
            postInvalidate()
        }
    }

    fun totalMaskCount(): Int = photoMasks.size + uiMasks.size

    fun hasAnyMasks(): Boolean = photoMasks.isNotEmpty() || uiMasks.isNotEmpty()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val currentPhotos = photoMasks
        val currentUi = uiMasks
        if (currentPhotos.isEmpty() && currentUi.isEmpty()) return

        getLocationOnScreen(windowLocation)
        val offX = windowLocation[0].toFloat()
        val offY = windowLocation[1].toFloat()

        for (patch in currentPhotos) {
            drawPatch(canvas, patch, offX, offY)
        }
        for (patch in currentUi) {
            drawPatch(canvas, patch, offX, offY)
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
            // Tight fitted 100% opaque skin patches inside ML person silhouette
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
