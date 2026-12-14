package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.annotation.ColorInt

/**
 * Live diagnostic/visual overlay rendered inside Ambient Mode when "Mostrar touchboxes" is active.
 * Mirrors the exact real hit rects of every View button and Canvas vinyl disc so users can verify
 * that each touchbox moves 1:1 with its widget.
 */
class AmbientTouchboxOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class BoxItem(
        val label: String,
        val rect: RectF
    )

    private val density = resources.displayMetrics.density
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10f * density
        textAlign = Paint.Align.LEFT
    }

    @ColorInt
    private var boxColor: Int = Color.CYAN
    private var boxes: List<BoxItem> = emptyList()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setBoxes(items: List<BoxItem>, @ColorInt accent: Int) {
        boxes = items
        boxColor = accent
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (boxes.isEmpty()) return
        fillPaint.color = boxColor
        fillPaint.alpha = 26
        strokePaint.color = boxColor
        strokePaint.alpha = 210
        labelPaint.color = Color.WHITE
        boxes.forEach { box ->
            canvas.drawRoundRect(box.rect, 10f * density, 10f * density, fillPaint)
            canvas.drawRoundRect(box.rect, 10f * density, 10f * density, strokePaint)
            canvas.drawText(box.label, box.rect.left + 6f * density, box.rect.top + 13f * density, labelPaint)
        }
    }
}
