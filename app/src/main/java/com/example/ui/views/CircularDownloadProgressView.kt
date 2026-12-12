package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.annotation.ColorInt

/**
 * Grayish circular progress overlay rendered over album artwork in Descargas
 * and queues while a track is actively downloading offline.
 */
class CircularDownloadProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var progress: Float = 0f
    private val density = resources.displayMetrics.density
    private val cornerRadiusPx = 8f * density

    private val clipPath = Path()
    private val boundsRect = RectF()
    private val arcRect = RectF()

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x9924272B.toInt()
    }

    private val remainingPiePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x558B9098
    }

    private val ringTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
        color = 0x66B0B5BC
    }

    private val ringProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
        color = 0xFFF0F2F5.toInt()
    }

    fun setProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (kotlin.math.abs(progress - clamped) < 0.002f) return
        progress = clamped
        invalidate()
    }

    fun setRingColors(
        @ColorInt trackColor: Int,
        @ColorInt progressColor: Int,
        @ColorInt scrimColor: Int = 0x9924272B.toInt()
    ) {
        scrimPaint.color = scrimColor
        ringTrackPaint.color = trackColor
        ringProgressPaint.color = progressColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        boundsRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(boundsRect, scrimPaint)

        val minDim = minOf(w, h)
        val radius = minDim * 0.31f
        val cx = w * 0.5f
        val cy = h * 0.5f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // Grayish inner pie wedge showing the remaining portion yet to download
        val completedSweep = (360f * progress).coerceIn(0f, 360f)
        val remainingSweep = (360f - completedSweep).coerceAtLeast(0f)
        if (remainingSweep > 0.5f) {
            canvas.drawArc(arcRect, -90f + completedSweep, remainingSweep, true, remainingPiePaint)
        }

        // Grayish background ring + bright completed arc
        canvas.drawOval(arcRect, ringTrackPaint)
        if (completedSweep > 0.5f) {
            canvas.drawArc(arcRect, -90f, completedSweep, false, ringProgressPaint)
        }
        canvas.restore()
    }
}
