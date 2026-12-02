/*
 * From Uiverse.io by bbaginuk - https://uiverse.io/bbaginuk/quiet-lionfish-18
 * MIT License, Copyright (c) bbaginuk
 */
package com.example.ui.views

import android.animation.Keyframe
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.withSave
import com.example.R
import kotlin.math.roundToInt

/**
 * Native Android adaptation of the Uiverse.io Play&Pause toggle ("quiet-lionfish-18").
 * Preserves the exact SVG silhouettes, white icon styling (--color: white, --size: 45dp),
 * and the 300ms keyframes-fill pop animation (scale 0 -> 1.1 -> 1.0, opacity 0 -> 1)
 * using Canvas + ValueAnimator with zero recomposition overhead.
 */
class UiversePlayPauseButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    @ColorInt
    private var iconColor: Int = Color.WHITE
    private var iconHeightPx: Float = 45f * density

    private val playDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_uiverse_play)?.mutate()
    private val pauseDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_uiverse_pause)?.mutate()

    private var isPlayingState: Boolean = false
    private var animScale: Float = 1f
    private var animAlpha: Float = 1f

    private var fillAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true

        // Apply borderless Material ripple feedback so taps feel responsive without changing look
        if (background == null) {
            val outValue = TypedValue()
            if (context.theme.resolveAttribute(
                    android.R.attr.selectableItemBackgroundBorderless,
                    outValue,
                    true
                )
            ) {
                setBackgroundResource(outValue.resourceId)
            }
        }

        context.withStyledAttributes(attrs, R.styleable.UiversePlayPauseButton) {
            iconColor = getColor(R.styleable.UiversePlayPauseButton_uiverseIconColor, iconColor)
            iconHeightPx = getDimension(
                R.styleable.UiversePlayPauseButton_uiverseIconSize,
                iconHeightPx
            )
        }

        applyIconTint()
    }

    fun setIconColor(@ColorInt color: Int) {
        if (iconColor != color) {
            iconColor = color
            applyIconTint()
            invalidate()
        }
    }

    /**
     * Maps checked/playing state:
     * - playing == false -> displays Play icon
     * - playing == true  -> displays Pause icon
     * Runs the 0.3s keyframes-fill animation on state changes.
     */
    fun setPlaying(playing: Boolean, animate: Boolean = true) {
        if (isPlayingState == playing) return
        isPlayingState = playing
        if (animate && isAttachedToWindow) {
            startKeyframesFillAnimation()
        } else {
            animScale = 1f
            animAlpha = 1f
            invalidate()
        }
    }

    fun isPlaying(): Boolean = isPlayingState

    private fun applyIconTint() {
        playDrawable?.let { DrawableCompat.setTint(it, iconColor) }
        pauseDrawable?.let { DrawableCompat.setTint(it, iconColor) }
    }

    private fun startKeyframesFillAnimation() {
        fillAnimator?.cancel()

        // Mirrors CSS @keyframes keyframes-fill: 0% scale(0) opacity(0) -> 50% scale(1.1) -> 100% scale(1)
        val scaleHolder = PropertyValuesHolder.ofKeyframe(
            PROP_SCALE,
            Keyframe.ofFloat(0f, 0f),
            Keyframe.ofFloat(0.5f, 1.1f),
            Keyframe.ofFloat(1f, 1f)
        )
        val alphaHolder = PropertyValuesHolder.ofKeyframe(
            PROP_ALPHA,
            Keyframe.ofFloat(0f, 0f),
            Keyframe.ofFloat(0.45f, 1f),
            Keyframe.ofFloat(1f, 1f)
        )

        fillAnimator = ValueAnimator.ofPropertyValuesHolder(scaleHolder, alphaHolder).apply {
            duration = 300L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                animScale = anim.getAnimatedValue(PROP_SCALE) as Float
                animAlpha = anim.getAnimatedValue(PROP_ALPHA) as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minTouchPx = (48f * density).roundToInt()
        val desiredPx = (iconHeightPx + 28f * density).roundToInt().coerceAtLeast(minTouchPx)
        setMeasuredDimension(
            resolveSize(desiredPx, widthMeasureSpec),
            resolveSize(desiredPx, heightMeasureSpec)
        )
    }

    override fun onDetachedFromWindow() {
        fillAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val activeDrawable = if (isPlayingState) pauseDrawable else playDrawable ?: return
        activeDrawable ?: return

        val intrinsicW = activeDrawable.intrinsicWidth.coerceAtLeast(1).toFloat()
        val intrinsicH = activeDrawable.intrinsicHeight.coerceAtLeast(1).toFloat()
        val aspect = intrinsicW / intrinsicH

        val drawHeight = iconHeightPx
        val drawWidth = drawHeight * aspect

        val cx = width * 0.5f
        val cy = height * 0.5f

        val halfW = drawWidth * 0.5f
        val halfH = drawHeight * 0.5f

        activeDrawable.setBounds(
            (cx - halfW).roundToInt(),
            (cy - halfH).roundToInt(),
            (cx + halfW).roundToInt(),
            (cy + halfH).roundToInt()
        )
        activeDrawable.alpha = (255f * animAlpha).roundToInt().coerceIn(0, 255)

        canvas.withSave {
            scale(animScale, animScale, cx, cy)
            activeDrawable.draw(this)
        }
    }

    companion object {
        private const val PROP_SCALE = "scale"
        private const val PROP_ALPHA = "alpha"
    }
}
