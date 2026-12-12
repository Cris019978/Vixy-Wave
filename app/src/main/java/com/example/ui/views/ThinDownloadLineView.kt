package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.annotation.ColorInt

/**
 * Thin horizontal progress bar placed directly underneath download buttons
 * or track rows to display active offline download progress cleanly.
 */
class ThinDownloadLineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var progress: Float = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x38FFFFFF
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFF2F4F3.toInt()
    }

    private val trackRect = RectF()
    private val fillRect = RectF()

    fun setProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (kotlin.math.abs(progress - clamped) < 0.002f) return
        progress = clamped
        invalidate()
    }

    fun setColors(@ColorInt trackColor: Int, @ColorInt fillColor: Int) {
        if (trackPaint.color == trackColor && fillPaint.color == fillColor) return
        trackPaint.color = trackColor
        fillPaint.color = fillColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h * 0.5f
        trackRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        val fillWidth = (w * progress).coerceIn(if (progress > 0f) h else 0f, w)
        if (fillWidth > 0f) {
            fillRect.set(0f, 0f, fillWidth, h)
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint)
        }
    }
}
