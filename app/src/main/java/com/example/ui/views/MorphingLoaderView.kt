package com.example.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.content.withStyledAttributes
import com.example.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Native Canvas + ValueAnimator organic Material You morphing loader.
 * Smoothly morphs a closed Bezier harmonic ring when buffering/scanning
 * and pauses its animator cleanly when idle to preserve battery and frame budget.
 * Zero object allocations occur inside onDraw().
 */
class MorphingLoaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var accentColor: Int = ContextCompat.getColor(context, R.color.veyra_accent_signal_red)
    private var trackColor: Int = ContextCompat.getColor(context, R.color.vixy_hairline_border)
    private var lobeCount: Int = 7
    private var strokeWidthPx: Float = resources.displayMetrics.density * 2.75f

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val morphPath = Path()
    private val sampleCount = 72
    private val pointsX = FloatArray(sampleCount)
    private val pointsY = FloatArray(sampleCount)

    private var phaseRad: Float = 0f
    private var activeWeight: Float = 0f // 0f = idle circle, 1f = full organic morph
    private var isLoadingActive: Boolean = false

    private val phaseAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 2600L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            phaseRad = anim.animatedValue as Float
            invalidate()
        }
    }

    private var weightAnimator: ValueAnimator? = null

    init {
        context.withStyledAttributes(attrs, R.styleable.MorphingLoaderView) {
            accentColor = getColor(R.styleable.MorphingLoaderView_vixyAccentColor, accentColor)
            trackColor = getColor(R.styleable.MorphingLoaderView_vixyTrackColor, trackColor)
            lobeCount = getInt(R.styleable.MorphingLoaderView_vixyLobeCount, lobeCount).coerceIn(4, 12)
            strokeWidthPx = getDimension(R.styleable.MorphingLoaderView_vixyStrokeWidth, strokeWidthPx)
        }
        applyPaintColors()
    }

    fun setAccentColor(@ColorInt color: Int) {
        if (accentColor != color) {
            accentColor = color
            applyPaintColors()
            invalidate()
        }
    }

    fun setTrackColor(@ColorInt color: Int) {
        if (trackColor != color) {
            trackColor = color
            invalidate()
        }
    }

    fun setLoading(loading: Boolean) {
        if (isLoadingActive == loading) return
        isLoadingActive = loading

        weightAnimator?.cancel()
        val targetWeight = if (loading) 1f else 0f
        weightAnimator = ValueAnimator.ofFloat(activeWeight, targetWeight).apply {
            duration = 280L
            addUpdateListener { anim ->
                activeWeight = anim.animatedValue as Float
                if (activeWeight == 0f && !isLoadingActive) {
                    phaseAnimator.cancel()
                }
                invalidate()
            }
            start()
        }

        if (loading && isAttachedToWindow && !phaseAnimator.isRunning) {
            phaseAnimator.start()
        }
    }

    private fun applyPaintColors() {
        ringPaint.color = accentColor
        ringPaint.strokeWidth = strokeWidthPx
        fillGlowPaint.color = (accentColor and 0x00FFFFFF) or 0x24000000
        centerDotPaint.color = accentColor
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isLoadingActive && !phaseAnimator.isRunning) {
            phaseAnimator.start()
        }
    }

    override fun onDetachedFromWindow() {
        phaseAnimator.cancel()
        weightAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (activeWeight <= 0.01f && !isLoadingActive) return

        val cx = width * 0.5f
        val cy = height * 0.5f
        val availableRadius = (min(width, height) * 0.5f) - strokeWidthPx * 2f
        if (availableRadius <= 0f) return

        val baseRadius = availableRadius * (0.72f + 0.08f * activeWeight)
        val primaryAmp = availableRadius * 0.16f * activeWeight
        val secondaryAmp = availableRadius * 0.07f * activeWeight

        for (i in 0 until sampleCount) {
            val theta = (i.toFloat() / sampleCount) * (2f * PI.toFloat())
            val wave1 = sin(lobeCount * theta + phaseRad)
            val wave2 = cos((lobeCount - 2) * theta - phaseRad * 1.35f)
            val r = baseRadius + primaryAmp * wave1 + secondaryAmp * wave2
            val rotTheta = theta + phaseRad * 0.25f
            pointsX[i] = cx + r * cos(rotTheta)
            pointsY[i] = cy + r * sin(rotTheta)
        }

        morphPath.reset()
        val firstMidX = (pointsX[sampleCount - 1] + pointsX[0]) * 0.5f
        val firstMidY = (pointsY[sampleCount - 1] + pointsY[0]) * 0.5f
        morphPath.moveTo(firstMidX, firstMidY)

        for (i in 0 until sampleCount) {
            val next = (i + 1) % sampleCount
            val midX = (pointsX[i] + pointsX[next]) * 0.5f
            val midY = (pointsY[i] + pointsY[next]) * 0.5f
            morphPath.quadTo(pointsX[i], pointsY[i], midX, midY)
        }
        morphPath.close()

        val alpha = (255 * activeWeight).toInt().coerceIn(0, 255)
        fillGlowPaint.alpha = (42 * activeWeight).toInt().coerceIn(0, 255)
        ringPaint.alpha = alpha
        centerDotPaint.alpha = alpha

        canvas.drawPath(morphPath, fillGlowPaint)
        canvas.drawPath(morphPath, ringPaint)

        // Precision industrial pulse core dot
        val dotRadius = (strokeWidthPx * 1.45f) * (0.7f + 0.3f * sin(phaseRad * 2f))
        canvas.drawCircle(cx, cy, dotRadius.coerceAtLeast(1f), centerDotPaint)
    }
}
