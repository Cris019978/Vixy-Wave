package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.ColorInt
import com.example.playback.VixyAudioSpectrumEngine
import com.example.theme.HarmoniaVisualizerStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Interactive seekable audio-reactive visualizer for Player Style 5 ("Harmonia").
 * Driven by real-time FFT Bass/Mid/Treble & beat impulse from VixyAudioSpectrumEngine.
 */
class HarmoniaVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface OnSeekListener {
        fun onSeekStarted()
        fun onSeekChanged(positionMs: Long)
        fun onSeekFinished(positionMs: Long)
    }

    var onSeekListener: OnSeekListener? = null

    private val density = resources.displayMetrics.density
    private var visualizerEnabled: Boolean = true
    private var visualizerStyle: HarmoniaVisualizerStyle = HarmoniaVisualizerStyle.REBOTE

    private var durationMs: Long = 0L
    private var positionMs: Long = 0L
    private var isPlaying: Boolean = false
    private var isScrubbing: Boolean = false
    private var scrubPositionMs: Long = 0L

    @ColorInt
    private var activeColor: Int = Color.WHITE
    @ColorInt
    private var inactiveColor: Int = 0x55FFFFFF

    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val unplayedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blockRect = RectF()
    private val wavePathTop = Path()
    private val wavePathBottom = Path()
    private val wavePathAlt = Path()

    private var animLoopRunning = false
    private var phaseTime = 0f
    private var lastFrameMs = 0L
    private val displayBands = FloatArray(VixyAudioSpectrumEngine.BAND_COUNT)
    private var displayBass = 0f
    private var displayMid = 0f
    private var displayTreble = 0f
    private var displayBeat = 0f

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animLoopRunning) return
            if (!isAttachedToWindow || visibility != VISIBLE) {
                animLoopRunning = false
                return
            }
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(4L, 64L)) / 1000f
            lastFrameMs = now

            val snapshot = VixyAudioSpectrumEngine.readSnapshot(now)
            var hasRemainingEnergy = false
            for (i in 0 until VixyAudioSpectrumEngine.BAND_COUNT) {
                displayBands[i] = snapshot.bands[i]
                if (displayBands[i] > 0.004f) hasRemainingEnergy = true
            }
            displayBass = snapshot.bass
            displayMid = snapshot.mid
            displayTreble = snapshot.treble
            displayBeat = snapshot.beatImpulse

            if (isPlaying || hasRemainingEnergy) {
                phaseTime += dt * (2.6f + displayMid * 2.4f + displayTreble * 1.8f)
                invalidate()
                postOnAnimation(this)
            } else {
                animLoopRunning = false
                invalidate()
            }
        }
    }

    fun setVisualizerEnabled(enabled: Boolean) {
        if (visualizerEnabled == enabled) return
        visualizerEnabled = enabled
        updateLoopState()
        invalidate()
    }

    fun setVisualizerStyle(style: HarmoniaVisualizerStyle) {
        if (visualizerStyle == style) return
        visualizerStyle = style
        invalidate()
    }

    fun setTintColors(@ColorInt active: Int, @ColorInt inactive: Int) {
        activeColor = active
        inactiveColor = inactive
        invalidate()
    }

    fun updatePlayback(positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        this.positionMs = positionMs.coerceAtLeast(0L)
        this.durationMs = durationMs.coerceAtLeast(0L)
        val playingChanged = this.isPlaying != isPlaying
        this.isPlaying = isPlaying
        if (playingChanged || isPlaying) {
            updateLoopState()
        }
        if (!animLoopRunning) {
            invalidate()
        }
    }

    private fun updateLoopState() {
        val shouldRun = visualizerEnabled && isAttachedToWindow && visibility == VISIBLE &&
            (isPlaying || displayBass > 0.01f || displayMid > 0.01f || displayTreble > 0.01f)
        if (shouldRun && !animLoopRunning) {
            animLoopRunning = true
            lastFrameMs = SystemClock.elapsedRealtime()
            postOnAnimation(frameRunnable)
        } else if (!shouldRun && animLoopRunning && !isPlaying) {
            // Allow frameRunnable to finish decaying gracefully to rest
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateLoopState()
    }

    override fun onDetachedFromWindow() {
        animLoopRunning = false
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            updateLoopState()
        } else {
            animLoopRunning = false
            removeCallbacks(frameRunnable)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || durationMs <= 0L) return false
        val padL = paddingLeft.toFloat()
        val usableW = (width - paddingLeft - paddingRight).toFloat().coerceAtLeast(1f)
        val fraction = ((event.x - padL) / usableW).coerceIn(0f, 1f)
        val mappedMs = (fraction * durationMs).toLong()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isScrubbing = true
                scrubPositionMs = mappedMs
                onSeekListener?.onSeekStarted()
                onSeekListener?.onSeekChanged(mappedMs)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isScrubbing) {
                    scrubPositionMs = mappedMs
                    onSeekListener?.onSeekChanged(mappedMs)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isScrubbing) {
                    isScrubbing = false
                    scrubPositionMs = mappedMs
                    onSeekListener?.onSeekFinished(mappedMs)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val top = paddingTop.toFloat()
        val bottom = (height - paddingBottom).toFloat()
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        val centerY = top + h * 0.5f

        val activePos = if (isScrubbing) scrubPositionMs else positionMs
        val progress = if (durationMs > 0L) (activePos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val progressX = left + w * progress

        if (!visualizerEnabled) {
            drawMinimalProgressLine(canvas, left, right, centerY, progressX)
            return
        }

        when (visualizerStyle) {
            HarmoniaVisualizerStyle.ARMONIA -> drawArmoniaWaves(canvas, left, right, top, bottom, w, h, progressX)
            HarmoniaVisualizerStyle.REBOTE -> drawReboteBlocks(canvas, left, top, bottom, w, h, progressX)
            HarmoniaVisualizerStyle.ASCENSO -> drawAscensoBars(canvas, left, centerY, w, h, progressX)
            HarmoniaVisualizerStyle.FLUJO -> drawFlujoWave(canvas, left, centerY, w, h, progressX)
        }
    }

    private fun drawMinimalProgressLine(
        canvas: Canvas,
        left: Float,
        right: Float,
        centerY: Float,
        progressX: Float
    ) {
        val trackH = 3.2f * density
        val halfH = trackH * 0.5f
        unplayedPaint.color = inactiveColor
        unplayedPaint.style = Paint.Style.FILL
        blockRect.set(left, centerY - halfH, right, centerY + halfH)
        canvas.drawRoundRect(blockRect, halfH, halfH, unplayedPaint)

        playedPaint.color = activeColor
        playedPaint.style = Paint.Style.FILL
        if (progressX > left + 1f) {
            blockRect.set(left, centerY - halfH, progressX, centerY + halfH)
            canvas.drawRoundRect(blockRect, halfH, halfH, playedPaint)
        }

        thumbPaint.color = activeColor
        val thumbR = if (isScrubbing) 6.5f * density else 4.5f * density
        canvas.drawCircle(progressX, centerY, thumbR, thumbPaint)
    }

    private fun drawReboteBlocks(
        canvas: Canvas,
        left: Float,
        top: Float,
        bottom: Float,
        w: Float,
        h: Float,
        progressX: Float
    ) {
        val cols = 26
        val colGap = 2.5f * density
        val colWidth = ((w - colGap * (cols - 1)) / cols).coerceAtLeast(2f * density)
        val blockH = 2.6f * density
        val blockGap = 2.0f * density
        val stepY = blockH + blockGap
        val maxRows = max(4, ((h - 2f * density) / stepY).toInt())
        val baseY = bottom - 2f * density

        playedPaint.style = Paint.Style.FILL
        unplayedPaint.style = Paint.Style.FILL
        playedPaint.color = activeColor
        unplayedPaint.color = inactiveColor

        for (c in 0 until cols) {
            val bandPos = (c.toFloat() / (cols - 1).coerceAtLeast(1)) * (displayBands.size - 1)
            val b0 = bandPos.toInt().coerceIn(0, displayBands.lastIndex)
            val b1 = min(displayBands.lastIndex, b0 + 1)
            val frac = bandPos - b0
            val bandEnergy = displayBands[b0] * (1f - frac) + displayBands[b1] * frac

            // Blend bass pulse on lower bands, treble sparkle on high bands
            val freqWeight = when {
                c < cols / 3 -> displayBass * 0.28f + displayBeat * 0.22f
                c < (cols * 2) / 3 -> displayMid * 0.24f + displayBeat * 0.10f
                else -> displayTreble * 0.28f
            }
            val level = if (isPlaying) {
                (0.10f + bandEnergy * 0.78f + freqWeight).coerceIn(0.08f, 1f)
            } else {
                (0.10f + bandEnergy * 0.55f).coerceIn(0.08f, 1f)
            }

            val litBlocks = max(1, (level * maxRows).toInt().coerceIn(1, maxRows))
            val x = left + c * (colWidth + colGap)
            val isPlayedCol = (x + colWidth * 0.5f) <= progressX
            val paint = if (isPlayedCol) playedPaint else unplayedPaint

            for (row in 0 until litBlocks) {
                val bBottom = baseY - row * stepY
                val bTop = bBottom - blockH
                blockRect.set(x, bTop, x + colWidth, bBottom)
                canvas.drawRoundRect(blockRect, 1.2f * density, 1.2f * density, paint)
            }
        }
    }

    private fun drawAscensoBars(
        canvas: Canvas,
        left: Float,
        centerY: Float,
        w: Float,
        h: Float,
        progressX: Float
    ) {
        val barCount = 36
        val gap = 2.0f * density
        val barW = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(1.8f * density)
        val maxHalfH = (h * 0.46f).coerceAtLeast(4f * density)
        val minHalfH = 2.2f * density

        playedPaint.style = Paint.Style.FILL
        unplayedPaint.style = Paint.Style.FILL
        playedPaint.color = activeColor
        unplayedPaint.color = inactiveColor

        for (i in 0 until barCount) {
            val bandPos = (i.toFloat() / (barCount - 1).coerceAtLeast(1)) * (displayBands.size - 1)
            val b0 = bandPos.toInt().coerceIn(0, displayBands.lastIndex)
            val b1 = min(displayBands.lastIndex, b0 + 1)
            val frac = bandPos - b0
            val bandEnergy = displayBands[b0] * (1f - frac) + displayBands[b1] * frac

            // Symmetrical harmonic envelope + real bass/mid/treble energy
            val normPos = i.toFloat() / (barCount - 1)
            val ripple = 0.5f + 0.5f * sin(normPos * 10f + phaseTime * 0.9f)
            val energy = (bandEnergy * 0.78f +
                displayBass * (1f - normPos) * 0.20f +
                displayTreble * normPos * 0.22f +
                displayBeat * 0.14f * ripple).coerceIn(0f, 1f)

            val halfH = minHalfH + (maxHalfH - minHalfH) * (if (isPlaying) energy else bandEnergy * 0.5f)
            val x = left + i * (barW + gap)
            val paint = if ((x + barW * 0.5f) <= progressX) playedPaint else unplayedPaint
            blockRect.set(x, centerY - halfH, x + barW, centerY + halfH)
            canvas.drawRoundRect(blockRect, barW * 0.5f, barW * 0.5f, paint)
        }
    }

    private fun drawArmoniaWaves(
        canvas: Canvas,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        w: Float,
        h: Float,
        progressX: Float
    ) {
        val baseY = bottom - 2f * density
        val maxAmp = (h * 0.86f).coerceAtLeast(8f * density)
        val steps = 48

        // Layer 1: Bass hill (broad, smooth)
        buildHillPath(
            path = wavePathTop,
            left = left,
            right = right,
            baseY = baseY,
            w = w,
            maxAmp = maxAmp * (0.28f + displayBass * 0.55f + displayBeat * 0.17f),
            freq = 1.6f,
            phase = phaseTime * 0.65f,
            steps = steps,
            bandBias = 0f
        )

        // Layer 2: Mid melody hill
        buildHillPath(
            path = wavePathAlt,
            left = left,
            right = right,
            baseY = baseY,
            w = w,
            maxAmp = maxAmp * (0.22f + displayMid * 0.62f),
            freq = 2.6f,
            phase = phaseTime * 1.15f + 1.4f,
            steps = steps,
            bandBias = 0.5f
        )

        // Layer 3: Treble shimmer crest
        buildHillPath(
            path = wavePathBottom,
            left = left,
            right = right,
            baseY = baseY,
            w = w,
            maxAmp = maxAmp * (0.14f + displayTreble * 0.64f),
            freq = 4.1f,
            phase = phaseTime * 1.7f + 2.8f,
            steps = steps,
            bandBias = 0.88f
        )

        // Unplayed full canvas
        glowPaint.style = Paint.Style.FILL
        glowPaint.color = withAlpha(activeColor, 46)
        canvas.drawPath(wavePathTop, glowPaint)
        glowPaint.color = withAlpha(activeColor, 64)
        canvas.drawPath(wavePathAlt, glowPaint)
        glowPaint.color = withAlpha(activeColor, 82)
        canvas.drawPath(wavePathBottom, glowPaint)

        // Played clipped portion
        if (progressX > left + 1f) {
            val save = canvas.save()
            canvas.clipRect(left, top, progressX, bottom)
            playedPaint.style = Paint.Style.FILL
            playedPaint.color = withAlpha(activeColor, 120)
            canvas.drawPath(wavePathTop, playedPaint)
            playedPaint.color = withAlpha(activeColor, 175)
            canvas.drawPath(wavePathAlt, playedPaint)
            playedPaint.color = withAlpha(activeColor, 235)
            canvas.drawPath(wavePathBottom, playedPaint)
            canvas.restoreToCount(save)
        }

        // Baseline & progress marker dot
        unplayedPaint.color = withAlpha(activeColor, 70)
        unplayedPaint.style = Paint.Style.FILL
        canvas.drawRect(left, baseY - 1f * density, right, baseY, unplayedPaint)
        thumbPaint.color = activeColor
        canvas.drawCircle(progressX, baseY - 1f * density, 3.2f * density, thumbPaint)
    }

    private fun buildHillPath(
        path: Path,
        left: Float,
        right: Float,
        baseY: Float,
        w: Float,
        maxAmp: Float,
        freq: Float,
        phase: Float,
        steps: Int,
        bandBias: Float
    ) {
        path.reset()
        path.moveTo(left, baseY)
        val bandIdxBase = (bandBias * (displayBands.size - 1)).toInt().coerceIn(0, displayBands.lastIndex)
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = left + w * t
            val envelope = sin(t * PI).toFloat().coerceAtLeast(0f)
            val bIdx = ((bandIdxBase + (t * 8f).toInt()) % displayBands.size)
            val bandFactor = 0.55f + displayBands[bIdx] * 0.75f
            val wave = 0.5f + 0.5f * sin((t * freq * 2f * PI.toFloat()) + phase)
            val y = baseY - (maxAmp * envelope * wave * bandFactor).coerceAtLeast(1.5f * density)
            path.lineTo(x, y)
        }
        path.lineTo(right, baseY)
        path.close()
    }

    private fun drawFlujoWave(
        canvas: Canvas,
        left: Float,
        centerY: Float,
        w: Float,
        h: Float,
        progressX: Float
    ) {
        val steps = 54
        val maxHalf = (h * 0.44f).coerceAtLeast(6f * density)
        val baseHalf = 2.4f * density

        wavePathTop.reset()
        wavePathBottom.reset()

        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val x = left + w * t
            val bIdx = (t * (displayBands.size - 1)).toInt().coerceIn(0, displayBands.lastIndex)
            val spectrum = displayBands[bIdx]
            val env = 0.35f + 0.65f * sin(t * PI).toFloat()
            val lowMod = sin(t * 2.2f * PI.toFloat() - phaseTime * 0.85f) * (0.35f + displayBass * 0.65f)
            val highMod = cos(t * 6.0f * PI.toFloat() + phaseTime * 1.6f) * (0.18f + displayTreble * 0.55f)
            val amp = baseHalf + maxHalf * env * (0.18f + spectrum * 0.65f + (lowMod + highMod) * 0.22f + displayBeat * 0.14f)
                .coerceIn(0.08f, 1f)

            val yTop = centerY - amp
            val yBot = centerY + amp
            if (i == 0) {
                wavePathTop.moveTo(x, yTop)
                wavePathBottom.moveTo(x, yBot)
            } else {
                wavePathTop.lineTo(x, yTop)
                wavePathBottom.lineTo(x, yBot)
            }
        }
        // Close mirrored organic body into wavePathTop
        for (i in steps downTo 0) {
            val t = i.toFloat() / steps.toFloat()
            val x = left + w * t
            val bIdx = (t * (displayBands.size - 1)).toInt().coerceIn(0, displayBands.lastIndex)
            val spectrum = displayBands[bIdx]
            val env = 0.35f + 0.65f * sin(t * PI).toFloat()
            val lowMod = sin(t * 2.2f * PI.toFloat() - phaseTime * 0.85f) * (0.35f + displayBass * 0.65f)
            val highMod = cos(t * 6.0f * PI.toFloat() + phaseTime * 1.6f) * (0.18f + displayTreble * 0.55f)
            val amp = baseHalf + maxHalf * env * (0.18f + spectrum * 0.65f + (lowMod + highMod) * 0.22f + displayBeat * 0.14f)
                .coerceIn(0.08f, 1f)
            wavePathTop.lineTo(x, centerY + amp)
        }
        wavePathTop.close()

        unplayedPaint.style = Paint.Style.FILL
        unplayedPaint.color = withAlpha(activeColor, 82)
        canvas.drawPath(wavePathTop, unplayedPaint)

        if (progressX > left + 1f) {
            val save = canvas.save()
            canvas.clipRect(left, centerY - maxHalf - 6f * density, progressX, centerY + maxHalf + 6f * density)
            playedPaint.style = Paint.Style.FILL
            playedPaint.color = activeColor
            canvas.drawPath(wavePathTop, playedPaint)
            canvas.restoreToCount(save)
        }
    }

    @ColorInt
    private fun withAlpha(@ColorInt color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
