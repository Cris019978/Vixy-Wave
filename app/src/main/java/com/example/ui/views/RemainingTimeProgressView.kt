package com.example.ui.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.content.withStyledAttributes
import com.example.R
import com.example.theme.ProgressVisualStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Interactive native Custom View showing track progress, buffered cache progress,
 * and remaining track fraction across multiple Veyra Team visual styles:
 * - ORGANIC_WAVE (default): Symmetric acoustic bar waveform (matching Screen 3) + precision scrubber track
 * - MINIMAL_LINE: Precision clean hairline + animated scrubber thumb
 * - DOT_MATRIX: Discrete LED dot-matrix acoustic bar
 */
class RemainingTimeProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface OnSeekListener {
        fun onSeekPreview(positionMs: Long, remainingMs: Long)
        fun onSeekCommitted(positionMs: Long)
    }

    private val density = resources.displayMetrics.density

    private var accentColor: Int = ContextCompat.getColor(context, R.color.veyra_accent_signal_red)
    private var inactiveTrackColor: Int = ContextCompat.getColor(context, R.color.vixy_track_inactive)
    private var bufferTrackColor: Int = ContextCompat.getColor(context, R.color.vixy_track_buffer)
    private var visualStyle: ProgressVisualStyle = ProgressVisualStyle.ORGANIC_WAVE

    private var durationMs: Long = 0L
    private var positionMs: Long = 0L
    private var bufferedMs: Long = 0L
    private var isPlaying: Boolean = false

    private var isDragging: Boolean = false
    private var dragFraction: Float = 0f
    private var thumbScale: Float = 1f
    private var wavePhase: Float = 0f

    private var seekListener: OnSeekListener? = null

    private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
    }

    private val bufferPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f * density
    }

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.2f * density
    }

    private val waveBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.4f * density
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val waveAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 2000L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            wavePhase = anim.animatedValue as Float
            invalidate()
        }
    }

    private var thumbAnimator: ValueAnimator? = null

    init {
        context.withStyledAttributes(attrs, R.styleable.RemainingTimeProgressView) {
            accentColor = getColor(R.styleable.RemainingTimeProgressView_vixyProgressAccentColor, accentColor)
            inactiveTrackColor = getColor(R.styleable.RemainingTimeProgressView_vixyProgressTrackColor, inactiveTrackColor)
            bufferTrackColor = getColor(R.styleable.RemainingTimeProgressView_vixyProgressBufferColor, bufferTrackColor)
            val styleIdx = getInt(R.styleable.RemainingTimeProgressView_vixyProgressStyle, 2)
            visualStyle = when (styleIdx) {
                0 -> ProgressVisualStyle.MINIMAL_LINE
                1 -> ProgressVisualStyle.DOT_MATRIX
                3 -> ProgressVisualStyle.PILL_CAPSULE
                else -> ProgressVisualStyle.ORGANIC_WAVE
            }
        }
        applyColors()
    }

    fun setOnSeekListener(listener: OnSeekListener?) {
        seekListener = listener
    }

    fun setVisualStyle(style: ProgressVisualStyle) {
        if (visualStyle != style) {
            visualStyle = style
            syncWaveAnimator()
            invalidate()
        }
    }

    fun setColors(
        @ColorInt accent: Int,
        @ColorInt inactiveTrack: Int,
        @ColorInt bufferTrack: Int
    ) {
        accentColor = accent
        inactiveTrackColor = inactiveTrack
        bufferTrackColor = bufferTrack
        applyColors()
        invalidate()
    }

    fun updatePlaybackProgress(
        positionMs: Long,
        durationMs: Long,
        bufferedMs: Long,
        isPlaying: Boolean
    ) {
        this.durationMs = durationMs.coerceAtLeast(0L)
        if (!isDragging) {
            this.positionMs = positionMs.coerceAtLeast(0L)
        }
        this.bufferedMs = bufferedMs.coerceAtLeast(0L)
        if (this.isPlaying != isPlaying) {
            this.isPlaying = isPlaying
            syncWaveAnimator()
        }
        invalidate()
    }

    private fun applyColors() {
        inactivePaint.color = inactiveTrackColor
        bufferPaint.color = bufferTrackColor
        activePaint.color = 0xFFF2F4F3.toInt()
        thumbPaint.color = 0xFFF2F4F3.toInt()
    }

    private fun syncWaveAnimator() {
        val shouldAnimate = visualStyle == ProgressVisualStyle.ORGANIC_WAVE &&
            isPlaying && isAttachedToWindow
        if (shouldAnimate && !waveAnimator.isRunning) {
            waveAnimator.start()
        } else if (!shouldAnimate && waveAnimator.isRunning) {
            waveAnimator.cancel()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncWaveAnimator()
    }

    override fun onDetachedFromWindow() {
        waveAnimator.cancel()
        thumbAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minHeightPx = (56f * density).roundToInt()
        val desiredHeight = resolveSize(minHeightPx, heightMeasureSpec)
        val desiredWidth = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(desiredWidth, desiredHeight.coerceAtLeast(minHeightPx))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs <= 0L) return false
        val startX = paddingLeft + 10f * density
        val endX = (width - paddingRight - 10f * density).coerceAtLeast(startX + 1f)
        val trackWidth = endX - startX

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                animateThumbScale(1.45f)
                dragFraction = ((event.x - startX) / trackWidth).coerceIn(0f, 1f)
                notifyPreview()
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                dragFraction = ((event.x - startX) / trackWidth).coerceIn(0f, 1f)
                notifyPreview()
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                isDragging = false
                animateThumbScale(1f)
                val targetMs = (dragFraction * durationMs).toLong()
                positionMs = targetMs
                seekListener?.onSeekCommitted(targetMs)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun notifyPreview() {
        val previewPos = (dragFraction * durationMs).toLong()
        val remaining = (durationMs - previewPos).coerceAtLeast(0L)
        seekListener?.onSeekPreview(previewPos, remaining)
    }

    private fun animateThumbScale(target: Float) {
        thumbAnimator?.cancel()
        thumbAnimator = ValueAnimator.ofFloat(thumbScale, target).apply {
            duration = 140L
            addUpdateListener { anim ->
                thumbScale = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val startX = paddingLeft + 10f * density
        val endX = (width - paddingRight - 10f * density).coerceAtLeast(startX + 1f)
        val trackWidth = endX - startX

        val progressFraction = if (isDragging) {
            dragFraction
        } else if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        val bufferFraction = if (durationMs > 0L) {
            (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        val activeX = startX + trackWidth * progressFraction
        val bufferX = startX + trackWidth * bufferFraction

        val scrubberCy = if (visualStyle == ProgressVisualStyle.ORGANIC_WAVE) {
            height * 0.80f
        } else {
            height * 0.50f
        }

        when (visualStyle) {
            ProgressVisualStyle.MINIMAL_LINE -> {
                activePaint.color = accentColor
                thumbPaint.color = accentColor
                drawMinimalLine(canvas, startX, endX, scrubberCy, activeX, bufferX)
            }
            ProgressVisualStyle.DOT_MATRIX -> {
                thumbPaint.color = accentColor
                drawDotMatrix(canvas, startX, endX, scrubberCy, activeX, bufferX)
            }
            ProgressVisualStyle.ORGANIC_WAVE -> {
                activePaint.color = 0xFFF2F4F3.toInt()
                thumbPaint.color = 0xFFF2F4F3.toInt()
                drawSymmetricWaveformBars(canvas, startX, endX, activeX)
                drawMinimalLine(canvas, startX, endX, scrubberCy, activeX, bufferX)
            }
            ProgressVisualStyle.PILL_CAPSULE -> {
                val isLightTrack = Color.alpha(inactiveTrackColor) > 0 &&
                    Color.red(inactiveTrackColor) < 40 &&
                    Color.green(inactiveTrackColor) < 40
                val capsuleActiveColor = if (isLightTrack) 0xFF141816.toInt() else 0xFFFFFFFF.toInt()
                activePaint.color = capsuleActiveColor
                thumbPaint.color = capsuleActiveColor
                drawPillCapsule(canvas, startX, endX, scrubberCy, activeX, bufferX)
            }
        }

        val baseThumbRadius = if (visualStyle == ProgressVisualStyle.PILL_CAPSULE) 6.2f * density else 4.8f * density
        val thumbRadius = baseThumbRadius * thumbScale
        canvas.drawCircle(activeX, scrubberCy, thumbRadius, thumbPaint)
    }

    private fun drawSymmetricWaveformBars(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        activeX: Float
    ) {
        val waveCenterY = height * 0.34f
        val maxHalfHeight = (height * 0.27f).coerceAtLeast(10f * density)
        val barSpacing = 5.2f * density
        val totalBars = ((endX - startX) / barSpacing).toInt().coerceAtLeast(12)
        val playedWarm = 0xFFD65A6E.toInt()
        val unplayedDim = 0x4CF2F4F3

        for (i in 0 until totalBars) {
            val bx = startX + i * barSpacing + barSpacing * 0.5f
            if (bx > endX) break
            val norm = i.toFloat() / totalBars.toFloat()
            // Multi-harmonic acoustic envelope matching Screen 3 waveform silhouette
            val baseEnv = (0.28f +
                0.36f * abs(sin(norm * 19f + 0.5f)) +
                0.24f * abs(cos(norm * 33f + 1.3f)) +
                0.18f * abs(sin(norm * 53f))).coerceIn(0.16f, 1.0f)
            val motion = if (isPlaying) {
                (0.84f + 0.24f * sin(wavePhase * 2f + i * 0.65f))
            } else {
                1.0f
            }
            val barHalfH = (maxHalfHeight * baseEnv * motion).coerceAtLeast(2.2f * density)

            val isPlayed = bx <= activeX
            waveBarPaint.color = if (isPlayed) {
                blendColors(accentColor, playedWarm, norm)
            } else {
                unplayedDim
            }
            canvas.drawLine(bx, waveCenterY - barHalfH, bx, waveCenterY + barHalfH, waveBarPaint)
        }
    }

    private fun drawPillCapsule(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        cy: Float,
        activeX: Float,
        bufferX: Float
    ) {
        val pillThickness = 5.2f * density
        inactivePaint.strokeWidth = pillThickness
        bufferPaint.strokeWidth = pillThickness
        activePaint.strokeWidth = pillThickness

        canvas.drawLine(startX, cy, endX, cy, inactivePaint)
        if (bufferX > activeX) {
            canvas.drawLine(activeX, cy, bufferX, cy, bufferPaint)
        }
        if (activeX > startX) {
            canvas.drawLine(startX, cy, activeX, cy, activePaint)
        }
    }

    private fun drawMinimalLine(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        cy: Float,
        activeX: Float,
        bufferX: Float
    ) {
        inactivePaint.strokeWidth = 2.2f * density
        bufferPaint.strokeWidth = 2.2f * density
        activePaint.strokeWidth = 3.0f * density

        canvas.drawLine(startX, cy, endX, cy, inactivePaint)
        if (bufferX > activeX) {
            canvas.drawLine(activeX, cy, bufferX, cy, bufferPaint)
        }
        if (activeX > startX) {
            canvas.drawLine(startX, cy, activeX, cy, activePaint)
        }
    }

    private fun drawDotMatrix(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        cy: Float,
        activeX: Float,
        bufferX: Float
    ) {
        val spacing = 8f * density
        val dotRadius = 2.1f * density
        var x = startX
        while (x <= endX) {
            dotPaint.color = when {
                x <= activeX -> accentColor
                x <= bufferX -> bufferTrackColor
                else -> inactiveTrackColor
            }
            canvas.drawCircle(x, cy, dotRadius, dotPaint)
            x += spacing
        }
    }

    private fun blendColors(@ColorInt a: Int, @ColorInt b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val inv = 1f - k
        return Color.argb(
            245,
            (Color.red(a) * inv + Color.red(b) * k).toInt().coerceIn(0, 255),
            (Color.green(a) * inv + Color.green(b) * k).toInt().coerceIn(0, 255),
            (Color.blue(a) * inv + Color.blue(b) * k).toInt().coerceIn(0, 255)
        )
    }
}
