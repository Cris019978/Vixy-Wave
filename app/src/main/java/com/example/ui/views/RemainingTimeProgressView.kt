package com.example.ui.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Interactive native Custom View showing track progress, buffered cache progress,
 * and remaining track fraction across multiple Veyra Team visual styles:
 * - MINIMAL_LINE: Precision Nothing-inspired hairline + animated scrubber thumb
 * - DOT_MATRIX: Discrete LED dot-matrix acoustic bar
 * - ORGANIC_WAVE: Material You fluid waveform for played portion + flat remaining line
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
    private var visualStyle: ProgressVisualStyle = ProgressVisualStyle.MINIMAL_LINE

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
        strokeWidth = 3f * density
    }

    private val bufferPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * density
    }

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.5f * density
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val wavePath = Path()

    private val waveAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 1800L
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
            val styleIdx = getInt(R.styleable.RemainingTimeProgressView_vixyProgressStyle, 0)
            visualStyle = when (styleIdx) {
                1 -> ProgressVisualStyle.DOT_MATRIX
                2 -> ProgressVisualStyle.ORGANIC_WAVE
                else -> ProgressVisualStyle.MINIMAL_LINE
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
        activePaint.color = accentColor
        thumbPaint.color = accentColor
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
        val minHeightPx = (48f * density).roundToInt()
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
        val cy = height * 0.5f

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

        when (visualStyle) {
            ProgressVisualStyle.MINIMAL_LINE -> drawMinimalLine(canvas, startX, endX, cy, activeX, bufferX)
            ProgressVisualStyle.DOT_MATRIX -> drawDotMatrix(canvas, startX, endX, cy, activeX, bufferX)
            ProgressVisualStyle.ORGANIC_WAVE -> drawOrganicWave(canvas, startX, endX, cy, activeX, bufferX)
        }

        // Precision scrubber handle
        val thumbRadius = (5.5f * density) * thumbScale
        canvas.drawCircle(activeX, cy, thumbRadius, thumbPaint)
    }

    private fun drawMinimalLine(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        cy: Float,
        activeX: Float,
        bufferX: Float
    ) {
        inactivePaint.strokeWidth = 2.5f * density
        bufferPaint.strokeWidth = 2.5f * density
        activePaint.strokeWidth = 3.5f * density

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

    private fun drawOrganicWave(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        cy: Float,
        activeX: Float,
        bufferX: Float
    ) {
        inactivePaint.strokeWidth = 2f * density
        bufferPaint.strokeWidth = 2f * density
        activePaint.strokeWidth = 3f * density

        // Flat remaining track
        if (endX > activeX) {
            canvas.drawLine(activeX, cy, endX, cy, inactivePaint)
        }
        if (bufferX > activeX) {
            canvas.drawLine(activeX, cy, bufferX, cy, bufferPaint)
        }

        // Organic sinusoidal wave for played portion
        if (activeX > startX + 2f) {
            wavePath.reset()
            val amplitude = 4.5f * density
            val wavelength = 24f * density
            val step = 3f * density
            var x = startX
            wavePath.moveTo(x, cy + amplitude * sin((x / wavelength) * (2f * PI.toFloat()) - wavePhase))
            while (x < activeX) {
                x = (x + step).coerceAtMost(activeX)
                val y = cy + amplitude * sin((x / wavelength) * (2f * PI.toFloat()) - wavePhase)
                wavePath.lineTo(x, y)
            }
            canvas.drawPath(wavePath, activePaint)
        }
    }
}
