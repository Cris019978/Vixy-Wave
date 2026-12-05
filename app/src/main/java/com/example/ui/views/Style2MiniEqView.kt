package com.example.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

class Style2MiniEqView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        style = Paint.Style.FILL
    }

    private var phase = 0f
    private var playing = false
    private val barCount = 19

    private val animator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
        duration = 1500L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            phase = anim.animatedValue as Float
            invalidate()
        }
    }

    fun setPlaying(isPlaying: Boolean) {
        if (playing == isPlaying) return
        playing = isPlaying
        if (isPlaying) {
            if (!animator.isStarted) animator.start()
        } else {
            animator.cancel()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val barWidth = (2.2f * density).coerceAtLeast(2f)
        val step = w / barCount.toFloat()
        val cy = h * 0.5f
        val maxHalf = h * 0.44f
        val minHalf = 1.8f * density

        for (i in 0 until barCount) {
            val normPos = i.toFloat() / (barCount - 1).coerceAtLeast(1)
            val envelope = 0.45f + 0.55f * sin(normPos * Math.PI).toFloat()
            val wave = if (playing) {
                0.35f + 0.65f * ((sin(phase + i * 0.72f) + 1f) * 0.5f)
            } else {
                0.28f
            }
            val halfHeight = (minHalf + (maxHalf - minHalf) * envelope * wave).coerceAtMost(maxHalf)
            val cx = step * (i + 0.5f)
            barPaint.alpha = if (playing) 175 else 95
            canvas.drawRoundRect(
                cx - barWidth * 0.5f,
                cy - halfHeight,
                cx + barWidth * 0.5f,
                cy + halfHeight,
                barWidth * 0.5f,
                barWidth * 0.5f,
                barPaint
            )
        }
    }
}
