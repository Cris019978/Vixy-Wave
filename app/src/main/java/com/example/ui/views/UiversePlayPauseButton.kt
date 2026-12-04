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
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native Android Play/Pause button preserving the 300ms keyframes-fill animation.
 * Supports:
 * - SOLID_COMPACT: filled glyph for Mini-Player.
 * - OUTLINED_GLASS_RING: frosted double circular ring.
 * - SOLID_ALABASTER_CIRCLE: Screen 3 solid #F2F4F3 circle with dark #0A0908 glyph.
 */
class UiversePlayPauseButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class VisualStyle {
        SOLID_COMPACT,
        OUTLINED_GLASS_RING,
        SOLID_ALABASTER_CIRCLE
    }

    private val density = resources.displayMetrics.density

    @ColorInt
    private var iconColor: Int = 0xFFF2F4F3.toInt()
    private var iconHeightPx: Float = 45f * density
    private var visualStyle: VisualStyle = VisualStyle.SOLID_COMPACT

    private val playDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_uiverse_play)?.mutate()
    private val pauseDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_uiverse_pause)?.mutate()

    private var isPlayingState: Boolean = false
    private var animScale: Float = 1f
    private var animAlpha: Float = 1f
    private var ringPulse: Float = 0f

    private var fillAnimator: ValueAnimator? = null

    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        color = 0x66F2F4F3
    }

    private val innerGlassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26F2F4F3
    }

    private val innerGlassBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
        color = 0x9EF2F4F3.toInt()
    }

    private val alabasterCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFF2F4F3.toInt()
    }

    private val outlineIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.9f * density
        color = iconColor
    }

    private val darkGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF0A0908.toInt()
    }

    private val playOutlinePath = Path()
    private val pauseLeftRect = RectF()
    private val pauseRightRect = RectF()

    init {
        isClickable = true
        isFocusable = true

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
            val styleIndex = getInt(R.styleable.UiversePlayPauseButton_uiverseVisualStyle, 0)
            visualStyle = when (styleIndex) {
                1 -> VisualStyle.OUTLINED_GLASS_RING
                2 -> VisualStyle.SOLID_ALABASTER_CIRCLE
                else -> VisualStyle.SOLID_COMPACT
            }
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

    fun setPlaying(playing: Boolean, animate: Boolean = true) {
        if (isPlayingState == playing) return
        isPlayingState = playing
        if (animate && isAttachedToWindow) {
            startKeyframesFillAnimation()
        } else {
            animScale = 1f
            animAlpha = 1f
            ringPulse = 0f
            invalidate()
        }
    }

    fun isPlaying(): Boolean = isPlayingState

    private fun applyIconTint() {
        playDrawable?.let { DrawableCompat.setTint(it, iconColor) }
        pauseDrawable?.let { DrawableCompat.setTint(it, iconColor) }
        outlineIconPaint.color = iconColor
    }

    private fun startKeyframesFillAnimation() {
        fillAnimator?.cancel()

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
                ringPulse = sin(anim.animatedFraction * PI).toFloat()
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minTouchPx = (48f * density).roundToInt()
        val extraPadding = when (visualStyle) {
            VisualStyle.OUTLINED_GLASS_RING -> 46f
            VisualStyle.SOLID_ALABASTER_CIRCLE -> 38f
            VisualStyle.SOLID_COMPACT -> 28f
        }
        val desiredPx = (iconHeightPx + extraPadding * density).roundToInt().coerceAtLeast(minTouchPx)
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
        when (visualStyle) {
            VisualStyle.OUTLINED_GLASS_RING -> drawOutlinedGlassRing(canvas)
            VisualStyle.SOLID_ALABASTER_CIRCLE -> drawSolidAlabasterCircle(canvas)
            VisualStyle.SOLID_COMPACT -> drawSolidCompact(canvas)
        }
    }

    private fun drawSolidCompact(canvas: Canvas) {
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

    private fun drawSolidAlabasterCircle(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = ((min(width, height) * 0.5f) - 2f * density) * (1f + 0.04f * ringPulse)

        alabasterCirclePaint.color = 0xFFF2F4F3.toInt()
        canvas.drawCircle(cx, cy, radius, alabasterCirclePaint)

        darkGlyphPaint.alpha = (255f * animAlpha).roundToInt().coerceIn(0, 255)
        canvas.withSave {
            scale(animScale, animScale, cx, cy)
            if (isPlayingState) {
                val barH = iconHeightPx * 0.88f
                val barW = iconHeightPx * 0.25f
                val gap = iconHeightPx * 0.22f
                val corner = 2.6f * density

                pauseLeftRect.set(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f)
                pauseRightRect.set(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f)
                drawRoundRect(pauseLeftRect, corner, corner, darkGlyphPaint)
                drawRoundRect(pauseRightRect, corner, corner, darkGlyphPaint)
            } else {
                val h = iconHeightPx * 0.92f
                val w = h * 0.84f
                val opticalShiftX = w * 0.10f
                val leftX = cx - w * 0.5f + opticalShiftX
                val rightX = cx + w * 0.5f + opticalShiftX
                val topY = cy - h * 0.5f
                val bottomY = cy + h * 0.5f

                playOutlinePath.reset()
                playOutlinePath.moveTo(leftX, topY)
                playOutlinePath.lineTo(rightX, cy)
                playOutlinePath.lineTo(leftX, bottomY)
                playOutlinePath.close()
                drawPath(playOutlinePath, darkGlyphPaint)
            }
        }
    }

    private fun drawOutlinedGlassRing(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val maxRadius = (min(width, height) * 0.5f) - (3f * density)
        val outerR = maxRadius * (1f + 0.03f * ringPulse)
        val innerR = (outerR - 6f * density).coerceAtLeast(iconHeightPx * 0.72f)

        outerRingPaint.alpha = (102 + (85 * ringPulse)).roundToInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, outerR, outerRingPaint)
        canvas.drawCircle(cx, cy, innerR, innerGlassFillPaint)
        canvas.drawCircle(cx, cy, innerR, innerGlassBorderPaint)

        outlineIconPaint.alpha = (255f * animAlpha).roundToInt().coerceIn(0, 255)

        canvas.withSave {
            scale(animScale, animScale, cx, cy)
            if (isPlayingState) {
                val barH = iconHeightPx * 0.92f
                val barW = iconHeightPx * 0.27f
                val gap = iconHeightPx * 0.22f
                val corner = 2.2f * density

                pauseLeftRect.set(
                    cx - gap * 0.5f - barW,
                    cy - barH * 0.5f,
                    cx - gap * 0.5f,
                    cy + barH * 0.5f
                )
                pauseRightRect.set(
                    cx + gap * 0.5f,
                    cy - barH * 0.5f,
                    cx + gap * 0.5f + barW,
                    cy + barH * 0.5f
                )
                drawRoundRect(pauseLeftRect, corner, corner, outlineIconPaint)
                drawRoundRect(pauseRightRect, corner, corner, outlineIconPaint)
            } else {
                val h = iconHeightPx * 0.92f
                val w = h * 0.84f
                val opticalShiftX = w * 0.08f
                val leftX = cx - w * 0.5f + opticalShiftX
                val rightX = cx + w * 0.5f + opticalShiftX
                val topY = cy - h * 0.5f
                val bottomY = cy + h * 0.5f

                playOutlinePath.reset()
                playOutlinePath.moveTo(leftX, topY)
                playOutlinePath.lineTo(rightX, cy)
                playOutlinePath.lineTo(leftX, bottomY)
                playOutlinePath.close()
                drawPath(playOutlinePath, outlineIconPaint)
            }
        }
    }

    companion object {
        private const val PROP_SCALE = "scale"
        private const val PROP_ALPHA = "alpha"
    }
}
