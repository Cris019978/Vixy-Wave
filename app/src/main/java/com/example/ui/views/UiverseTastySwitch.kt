/*
 * From Uiverse.io by vihstorck - https://uiverse.io/vihstorck/tasty-dodo-27
 * MIT License, Copyright (c) Galahhad (Galahad), vihstorck (Viviane Storck)
 */
package com.example.ui.views

import android.animation.AnimatorSet
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.Checkable
import android.widget.Switch
import androidx.annotation.ColorInt
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.withSave
import androidx.core.view.ViewCompat
import com.example.R
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Native Android adaptation of the Uiverse.io toggle switch (vihstorck/tasty-dodo-27).
 * Enhanced for Vixy dark/light surfaces with safe tap debouncing, zero ghost callbacks during
 * programmatic state sync, and smooth 180ms morphing animations.
 */
class UiverseTastySwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Checkable {

    private val density = resources.displayMetrics.density

    private val trackWidthPx = 46f * density
    private val trackHeightPx = 24f * density
    private val circleDiameterPx = 18f * density
    private val circleRadiusPx = circleDiameterPx * 0.5f
    private val circleOffsetPx = (trackHeightPx - circleDiameterPx) * 0.5f // 3dp

    private val effectWidthPx = 9f * density
    private val effectHeightPx = 3.5f * density
    private val effectCornerPx = 1f * density
    private val effectStartLeftPx = (circleDiameterPx * 0.5f) - (effectWidthPx * 0.5f) + circleOffsetPx // 7.5dp
    private val effectEndLeftPx = trackWidthPx - effectWidthPx - effectStartLeftPx // 29.5dp

    @ColorInt
    private var uncheckedBgColor: Int = DEFAULT_DARK_UNCHECKED_BG
    @ColorInt
    private var checkedBgColor: Int = DEFAULT_CHECKED_BG
    @ColorInt
    private var trackBorderColor: Int = DEFAULT_DARK_BORDER
    @ColorInt
    private var circleColor: Int = Color.WHITE

    private var checkedState: Boolean = false
    private var reduceAnimations: Boolean = false
    private var lastUserTapElapsedMs: Long = 0L

    private var circleProgress: Float = 0f
    private var effectProgress: Float = 0f
    private var trackColorProgress: Float = 0f

    private var activeAnimator: AnimatorSet? = null
    private var checkedChangeListener: ((UiverseTastySwitch, Boolean) -> Unit)? = null

    private val argbEvaluator = ArgbEvaluator()
    private val springInterpolator = PathInterpolator(0.27f, 0.2f, 0.25f, 1.51f)
    private val easeInOutInterpolator = AccelerateDecelerateInterpolator()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val trackBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = trackBorderColor
    }
    private val effectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val shadowOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x1A000000
    }
    private val shadowInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26000000
    }
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = circleColor
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.35f * density
        color = uncheckedBgColor
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.55f * density
        color = checkedBgColor
    }

    private val trackRect = RectF()
    private val effectRect = RectF()
    private val crossPath = Path()
    private val checkPath = Path()

    init {
        isClickable = true
        isFocusable = true

        context.withStyledAttributes(attrs, R.styleable.UiverseTastySwitch) {
            checkedState = getBoolean(R.styleable.UiverseTastySwitch_tastyChecked, false)
            uncheckedBgColor = getColor(R.styleable.UiverseTastySwitch_tastyUncheckedBg, DEFAULT_DARK_UNCHECKED_BG)
            checkedBgColor = getColor(R.styleable.UiverseTastySwitch_tastyCheckedBg, DEFAULT_CHECKED_BG)
            circleColor = getColor(R.styleable.UiverseTastySwitch_tastyCircleColor, Color.WHITE)
        }

        val initial = if (checkedState) 1f else 0f
        circleProgress = initial
        effectProgress = initial
        trackColorProgress = initial
        updatePaints()
        syncAccessibilityState()
    }

    fun setOnCheckedChangeListener(listener: ((UiverseTastySwitch, Boolean) -> Unit)?) {
        checkedChangeListener = listener
    }

    fun setReduceAnimations(reduce: Boolean) {
        reduceAnimations = reduce
    }

    fun setAdaptiveSurface(isLightTheme: Boolean, @ColorInt accentColor: Int) {
        uncheckedBgColor = if (isLightTheme) DEFAULT_LIGHT_UNCHECKED_BG else DEFAULT_DARK_UNCHECKED_BG
        trackBorderColor = if (isLightTheme) DEFAULT_LIGHT_BORDER else DEFAULT_DARK_BORDER
        // Keep cohesive Vixy accent while maintaining clear ON contrast on dark surfaces
        checkedBgColor = if (accentColor == 0xFFF2F4F3.toInt() && !isLightTheme) {
            DEFAULT_CHECKED_BG
        } else {
            accentColor
        }
        updatePaints()
        invalidate()
    }

    override fun isChecked(): Boolean = checkedState

    override fun setChecked(checked: Boolean) {
        setChecked(checked, animate = isAttachedToWindow && !reduceAnimations)
    }

    /**
     * Programmatic state synchronization (does NOT notify [checkedChangeListener], preventing
     * ghost callbacks when UI binds to confirmed ViewModel/SharedPreferences state).
     */
    fun setChecked(checked: Boolean, animate: Boolean) {
        if (checkedState == checked) return
        checkedState = checked
        syncAccessibilityState()

        if (animate && isAttachedToWindow && !reduceAnimations) {
            animateToState(checked)
        } else {
            activeAnimator?.cancel()
            val target = if (checked) 1f else 0f
            circleProgress = target
            effectProgress = target
            trackColorProgress = target
            invalidate()
        }
    }

    override fun toggle() {
        val next = !checkedState
        setChecked(next, animate = !reduceAnimations)
        checkedChangeListener?.invoke(this, next)
    }

    override fun performClick(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastUserTapElapsedMs < TAP_DEBOUNCE_MS) {
            return true
        }
        lastUserTapElapsedMs = now
        toggle()
        return super.performClick()
    }

    override fun getAccessibilityClassName(): CharSequence = Switch::class.java.name

    private fun syncAccessibilityState() {
        val stateText = if (checkedState) {
            context.getString(R.string.sound_switch_on)
        } else {
            context.getString(R.string.sound_switch_off)
        }
        ViewCompat.setStateDescription(this, stateText)
    }

    private fun updatePaints() {
        circlePaint.color = circleColor
        trackBorderPaint.color = trackBorderColor
        crossPaint.color = uncheckedBgColor
        checkPaint.color = checkedBgColor
    }

    private fun animateToState(targetChecked: Boolean) {
        activeAnimator?.cancel()
        val startCircle = circleProgress
        val startLinear = trackColorProgress
        val endVal = if (targetChecked) 1f else 0f

        val circleAnim = ValueAnimator.ofFloat(startCircle, endVal).apply {
            duration = TRANSITION_DURATION_MS
            interpolator = springInterpolator
            addUpdateListener { anim ->
                circleProgress = anim.animatedValue as Float
                invalidate()
            }
        }

        val linearAnim = ValueAnimator.ofFloat(startLinear, endVal).apply {
            duration = TRANSITION_DURATION_MS
            interpolator = easeInOutInterpolator
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                effectProgress = v
                trackColorProgress = v
                invalidate()
            }
        }

        activeAnimator = AnimatorSet().apply {
            playTogether(circleAnim, linearAnim)
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minTouchPx = (48f * density).roundToInt()
        val desiredW = max(minTouchPx, (trackWidthPx + 4f * density).roundToInt())
        val desiredH = minTouchPx
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onDetachedFromWindow() {
        activeAnimator?.cancel()
        activeAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val left = (width - trackWidthPx) * 0.5f
        val top = (height - trackHeightPx) * 0.5f
        val trackRadius = trackHeightPx * 0.5f

        // 1. Track pill background + subtle cohesive border
        val bgFraction = trackColorProgress.coerceIn(0f, 1f)
        trackPaint.color = argbEvaluator.evaluate(bgFraction, uncheckedBgColor, checkedBgColor) as Int
        trackRect.set(left, top, left + trackWidthPx, top + trackHeightPx)
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackPaint)
        if (bgFraction < 0.99f) {
            trackBorderPaint.alpha = ((1f - bgFraction) * Color.alpha(trackBorderColor)).roundToInt()
            canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackBorderPaint)
        }

        // 2. Under-thumb horizontal white pill effect (z-index: 1)
        val effectLeft = left + effectStartLeftPx + (effectEndLeftPx - effectStartLeftPx) * effectProgress.coerceIn(0f, 1f)
        val effectTop = top + (trackHeightPx - effectHeightPx) * 0.5f
        effectRect.set(effectLeft, effectTop, effectLeft + effectWidthPx, effectTop + effectHeightPx)
        canvas.drawRoundRect(effectRect, effectCornerPx, effectCornerPx, effectPaint)

        // 3. Sliding white circle thumb (z-index: 2)
        val startCx = left + circleOffsetPx + circleRadiusPx
        val endCx = left + trackWidthPx - circleOffsetPx - circleRadiusPx
        val circleCx = startCx + (endCx - startCx) * circleProgress
        val circleCy = top + trackHeightPx * 0.5f

        canvas.drawCircle(circleCx, circleCy + 1.4f * density, circleRadiusPx + 0.9f * density, shadowOuterPaint)
        canvas.drawCircle(circleCx, circleCy + 0.9f * density, circleRadiusPx + 0.2f * density, shadowInnerPaint)
        canvas.drawCircle(circleCx, circleCy, circleRadiusPx, circlePaint)

        // 4. Cross (unchecked) -> Checkmark (checked) morph inside circle
        val iconT = circleProgress.coerceAtLeast(0f)
        val crossScale = (1f - iconT).coerceAtLeast(0f)
        val checkScale = iconT.coerceAtLeast(0f)

        if (crossScale > 0.01f) {
            val halfCross = 3f * density
            crossPath.reset()
            crossPath.moveTo(circleCx - halfCross, circleCy - halfCross)
            crossPath.lineTo(circleCx + halfCross, circleCy + halfCross)
            crossPath.moveTo(circleCx + halfCross, circleCy - halfCross)
            crossPath.lineTo(circleCx - halfCross, circleCy + halfCross)

            canvas.withSave {
                scale(crossScale, crossScale, circleCx, circleCy)
                drawPath(crossPath, crossPaint)
            }
        }

        if (checkScale > 0.01f) {
            val size = 10f * density
            val x0 = circleCx - size * 0.34f
            val y0 = circleCy + size * 0.02f
            val x1 = circleCx - size * 0.06f
            val y1 = circleCy + size * 0.28f
            val x2 = circleCx + size * 0.36f
            val y2 = circleCy - size * 0.24f

            checkPath.reset()
            checkPath.moveTo(x0, y0)
            checkPath.lineTo(x1, y1)
            checkPath.lineTo(x2, y2)

            canvas.withSave {
                scale(checkScale, checkScale, circleCx, circleCy)
                drawPath(checkPath, checkPaint)
            }
        }
    }

    companion object {
        private const val TRANSITION_DURATION_MS = 180L
        private const val TAP_DEBOUNCE_MS = 220L
        private const val DEFAULT_DARK_UNCHECKED_BG = 0xFF4B4E57.toInt()
        private const val DEFAULT_LIGHT_UNCHECKED_BG = 0xFF838383.toInt()
        private const val DEFAULT_DARK_BORDER = 0x29FFFFFF
        private const val DEFAULT_LIGHT_BORDER = 0x1F000000
        private const val DEFAULT_CHECKED_BG = 0xFF1676DF.toInt()
    }
}
