package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.ColorInt
import com.example.data.preferences.AmbientCustomGesture
import com.example.data.preferences.AmbientGestureSensitivity
import com.example.data.preferences.AmbientPoint

/**
 * Full-screen stage gesture detector behind/alongside Ambient Mode controls.
 * Captures deliberate freehand strokes in open stage areas (unclaimed by buttons/discs/sliders)
 * and dispatches matched custom gestures via [AmbientGestureRecognizer].
 */
class AmbientStageGestureView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var customGestures: List<AmbientCustomGesture> = emptyList()
    var sensitivity: AmbientGestureSensitivity = AmbientGestureSensitivity.NORMAL
    var onGestureMatched: ((AmbientGestureRecognizer.MatchResult) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val strokePoints = mutableListOf<AmbientPoint>()
    private val strokePath = Path()
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3.5f * density
        alpha = 180
    }

    private val clearTrailRunnable = Runnable {
        strokePoints.clear()
        strokePath.reset()
        invalidate()
    }

    fun setAccentColor(@ColorInt color: Int) {
        trailPaint.color = color
        trailPaint.alpha = 185
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (strokePoints.size >= 2) {
            canvas.drawPath(strokePath, trailPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (customGestures.none { it.enabled }) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(clearTrailRunnable)
                strokePoints.clear()
                strokePath.reset()
                strokePoints.add(AmbientPoint(event.x, event.y))
                strokePath.moveTo(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                strokePoints.add(AmbientPoint(event.x, event.y))
                strokePath.lineTo(event.x, event.y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val match = AmbientGestureRecognizer.matchBestGesture(
                        rawStroke = strokePoints,
                        candidates = customGestures,
                        sensitivity = sensitivity
                    )
                    if (match != null) {
                        onGestureMatched?.invoke(match)
                    }
                }
                postDelayed(clearTrailRunnable, 220L)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
