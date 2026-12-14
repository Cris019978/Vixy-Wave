package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.ColorInt
import com.vixy.audio.dsp.AudioDspConfig
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Multi-touch vertical equalizer view for Landscape Ambient Mode.
 * Allows moving multiple frequency faders (and Bass Boost) simultaneously with multiple fingers.
 */
class AmbientVerticalEqualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onEqBandsChanged: ((gainsDb: List<Float>, isFinal: Boolean) -> Unit)? = null
    var onBassStrengthChanged: ((strength: Int, isFinal: Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private val bandLabels = AudioDspConfig.DEFAULT_BAND_LABELS
    private val bandGainsDb = FloatArray(5) { 0f }
    private var bassStrength: Int = AudioDspConfig.DEFAULT_BASS_BOOST_STRENGTH.toInt()
    private var bassEnabled: Boolean = false
    private var bassLabelText: String = "Graves"

    @ColorInt
    private var accentColor: Int = 0xFFFFFFFF.toInt()
    @ColorInt
    private var primaryTextColor: Int = Color.WHITE
    @ColorInt
    private var secondaryTextColor: Int = 0xAAFFFFFF.toInt()

    private val activePointers = mutableMapOf<Int, Int>() // pointerId -> column index (0..5)
    private val columnCenterX = FloatArray(6)
    private var trackTopY = 0f
    private var trackBottomY = 0f
    private var trackCenterY = 0f

    private var lastEqDispatchMs = 0L
    private var lastBassDispatchMs = 0L

    val isInteracting: Boolean
        get() = activePointers.isNotEmpty()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x2EFFFFFF
        style = Paint.Style.FILL
    }
    private val zeroLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * sp
        typeface = Typeface.MONOSPACE
        isFakeBoldText = true
    }
    private val freqPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11.5f * sp
        typeface = Typeface.MONOSPACE
        isFakeBoldText = true
    }
    private val rect = RectF()

    fun setLabels(bassLabel: String) {
        bassLabelText = bassLabel
        invalidate()
    }

    fun setThemeColors(
        @ColorInt accent: Int,
        @ColorInt textPrimary: Int,
        @ColorInt textSecondary: Int
    ) {
        accentColor = accent
        primaryTextColor = textPrimary
        secondaryTextColor = textSecondary
        invalidate()
    }

    fun setState(gainsDb: List<Float>, bassStrength: Int, bassEnabled: Boolean) {
        if (isInteracting) return
        for (i in 0 until 5) {
            bandGainsDb[i] = gainsDb.getOrElse(i) { 0f }.coerceIn(
                AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB,
                AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB
            )
        }
        this.bassStrength = bassStrength.coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
        this.bassEnabled = bassEnabled
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeGeometry()
    }

    private fun computeGeometry() {
        val left = paddingLeft.toFloat() + 12f * density
        val right = width - paddingRight.toFloat() - 12f * density
        val availW = (right - left).coerceAtLeast(1f)
        // 5 EQ columns + small gap + 1 Bass column => 6.35 weight slots
        val unit = availW / 6.35f
        for (i in 0 until 5) {
            columnCenterX[i] = left + unit * (i + 0.5f)
        }
        columnCenterX[5] = left + unit * 5.85f

        trackTopY = paddingTop + 28f * density
        trackBottomY = (height - paddingBottom - 30f * density).coerceAtLeast(trackTopY + 40f * density)
        trackCenterY = (trackTopY + trackBottomY) * 0.5f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width <= 0 || height <= 0) return false
        if (trackBottomY <= trackTopY) computeGeometry()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val idx = event.actionIndex
                val pointerId = event.getPointerId(idx)
                val col = findColumnForX(event.getX(idx))
                if (col in 0..5) {
                    activePointers[pointerId] = col
                    val changedType = applyTouchY(col, event.getY(idx))
                    dispatchChanged(changedType, isFinal = false)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                var eqTouched = false
                var bassTouched = false
                for (p in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(p)
                    val col = activePointers[pointerId] ?: continue
                    val changed = applyTouchY(col, event.getY(p))
                    if (changed == 1) eqTouched = true
                    if (changed == 2) bassTouched = true
                }
                if (eqTouched) dispatchChanged(1, isFinal = false)
                if (bassTouched) dispatchChanged(2, isFinal = false)
                if (eqTouched || bassTouched) invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pointerId = event.getPointerId(idx)
                val col = activePointers.remove(pointerId)
                if (col != null) {
                    val changed = applyTouchY(col, event.getY(idx))
                    dispatchChanged(changed, isFinal = true)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val idx = event.actionIndex
                val pointerId = event.getPointerId(idx)
                val col = activePointers.remove(pointerId)
                var hasEq = col in 0..4
                var hasBass = col == 5
                if (col != null && event.actionMasked == MotionEvent.ACTION_UP) {
                    applyTouchY(col, event.getY(idx))
                }
                activePointers.values.forEach { remainingCol ->
                    if (remainingCol in 0..4) hasEq = true
                    if (remainingCol == 5) hasBass = true
                }
                activePointers.clear()
                if (hasEq) dispatchChanged(1, isFinal = true)
                if (hasBass) dispatchChanged(2, isFinal = true)
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun findColumnForX(x: Float): Int {
        var bestCol = 0
        var bestDist = Float.MAX_VALUE
        for (i in 0..5) {
            val d = abs(x - columnCenterX[i])
            if (d < bestDist) {
                bestDist = d
                bestCol = i
            }
        }
        return bestCol
    }

    private fun applyTouchY(col: Int, y: Float): Int {
        val ratioFromBottom = ((trackBottomY - y) / (trackBottomY - trackTopY)).coerceIn(0f, 1f)
        return if (col in 0..4) {
            val minDb = AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB
            val maxDb = AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB
            val rawDb = minDb + ratioFromBottom * (maxDb - minDb)
            val snapped = if (abs(rawDb) <= 0.25f) 0f else (rawDb * 10f).roundToInt() / 10f
            bandGainsDb[col] = snapped.coerceIn(minDb, maxDb)
            1
        } else {
            val strength = (ratioFromBottom * AudioDspConfig.MAX_BASS_BOOST_STRENGTH).roundToInt()
                .coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
            bassStrength = strength
            if (strength > 0) bassEnabled = true
            2
        }
    }

    private fun dispatchChanged(type: Int, isFinal: Boolean) {
        val now = SystemClock.elapsedRealtime()
        when (type) {
            1 -> {
                if (isFinal || now - lastEqDispatchMs >= 32L) {
                    lastEqDispatchMs = now
                    onEqBandsChanged?.invoke(bandGainsDb.toList(), isFinal)
                }
            }
            2 -> {
                if (isFinal || now - lastBassDispatchMs >= 32L) {
                    lastBassDispatchMs = now
                    onBassStrengthChanged?.invoke(bassStrength, isFinal)
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (trackBottomY <= trackTopY) computeGeometry()

        val trackWidth = 6.5f * density
        val halfTrack = trackWidth * 0.5f
        val trackHeight = trackBottomY - trackTopY

        // 0 dB horizontal reference line across the 5 EQ bands
        val eqLeft = columnCenterX[0] - 16f * density
        val eqRight = columnCenterX[4] + 16f * density
        canvas.drawLine(eqLeft, trackCenterY, eqRight, trackCenterY, zeroLinePaint)

        // Subtle vertical divider between 5 EQ bands and Bass Boost fader
        val divX = (columnCenterX[4] + columnCenterX[5]) * 0.5f
        canvas.drawLine(divX, trackTopY + 4f * density, divX, trackBottomY - 4f * density, dividerPaint)

        // Draw 5 EQ band faders
        for (i in 0 until 5) {
            val cx = columnCenterX[i]
            val gain = bandGainsDb[i]
            val isTouched = activePointers.containsValue(i)

            // Background rail
            rect.set(cx - halfTrack, trackTopY, cx + halfTrack, trackBottomY)
            canvas.drawRoundRect(rect, halfTrack, halfTrack, trackPaint)

            // Normalized position: 0 = bottom (-8 dB), 0.5 = center (0 dB), 1 = top (+8 dB)
            val norm = ((gain - AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB) /
                (AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB - AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB)).coerceIn(0f, 1f)
            val thumbY = trackBottomY - norm * trackHeight

            // Active fill from 0 dB center toward thumb
            fillPaint.color = if (abs(gain) >= 0.05f) accentColor else 0x55FFFFFF
            val fillTop = minOf(trackCenterY, thumbY)
            val fillBottom = maxOf(trackCenterY, thumbY)
            if (fillBottom - fillTop > 1f) {
                rect.set(cx - halfTrack, fillTop, cx + halfTrack, fillBottom)
                canvas.drawRoundRect(rect, halfTrack, halfTrack, fillPaint)
            }

            // Finger halo + thumb
            if (isTouched) {
                thumbHaloPaint.color = Color.argb(
                    85,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
                canvas.drawCircle(cx, thumbY, 17f * density, thumbHaloPaint)
            }
            val thumbR = if (isTouched) 9.5f * density else 7.8f * density
            canvas.drawCircle(cx, thumbY, thumbR, thumbPaint)

            // Live dB label above rail
            valuePaint.color = if (abs(gain) >= 0.05f) accentColor else secondaryTextColor
            val gainText = if (abs(gain) < 0.05f) {
                "0.0"
            } else {
                String.format(java.util.Locale.US, "%+.1f", gain)
            }
            canvas.drawText(gainText, cx, trackTopY - 10f * density, valuePaint)

            // Frequency label below rail
            freqPaint.color = if (isTouched) primaryTextColor else secondaryTextColor
            canvas.drawText(bandLabels[i], cx, trackBottomY + 20f * density, freqPaint)
        }

        // Draw Bass Boost vertical fader (column 5)
        run {
            val cx = columnCenterX[5]
            val isTouched = activePointers.containsValue(5)
            val norm = (bassStrength.toFloat() / AudioDspConfig.MAX_BASS_BOOST_STRENGTH.toFloat()).coerceIn(0f, 1f)
            val thumbY = trackBottomY - norm * trackHeight

            rect.set(cx - halfTrack, trackTopY, cx + halfTrack, trackBottomY)
            canvas.drawRoundRect(rect, halfTrack, halfTrack, trackPaint)

            fillPaint.color = if (bassEnabled && bassStrength > 0) accentColor else 0x55FFFFFF
            if (trackBottomY - thumbY > 1f) {
                rect.set(cx - halfTrack, thumbY, cx + halfTrack, trackBottomY)
                canvas.drawRoundRect(rect, halfTrack, halfTrack, fillPaint)
            }

            if (isTouched) {
                thumbHaloPaint.color = Color.argb(
                    85,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
                canvas.drawCircle(cx, thumbY, 17f * density, thumbHaloPaint)
            }
            val thumbR = if (isTouched) 9.5f * density else 7.8f * density
            canvas.drawCircle(cx, thumbY, thumbR, thumbPaint)

            val pct = (norm * 100f).roundToInt()
            valuePaint.color = if (bassEnabled && bassStrength > 0) accentColor else secondaryTextColor
            canvas.drawText("$pct%", cx, trackTopY - 10f * density, valuePaint)

            freqPaint.color = if (isTouched || (bassEnabled && bassStrength > 0)) primaryTextColor else secondaryTextColor
            canvas.drawText(bassLabelText, cx, trackBottomY + 20f * density, freqPaint)
        }
    }
}
