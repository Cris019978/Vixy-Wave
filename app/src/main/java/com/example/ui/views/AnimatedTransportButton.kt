package com.example.ui.views

import android.animation.Keyframe
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.withSave
import androidx.media3.common.Player
import com.example.R
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Custom Canvas + ValueAnimator transport control matching Vixy's outlined glass aesthetic.
 * Replaces static ImageButtons for Shuffle, Previous, Next, and Repeat with cohesive,
 * tactile Uiverse-inspired keyframe animations adapted to each control's motion semantics:
 * - PREVIOUS / NEXT: directional horizontal glide-pop + trailing ghost echo.
 * - SHUFFLE: interlaced twist-pop + expanding soft halo ring.
 * - REPEAT: 180-degree loop spin-pop + expanding soft halo ring + crisp "1" indicator.
 */
class AnimatedTransportButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class TransportType {
        SHUFFLE,
        PREVIOUS,
        NEXT,
        REPEAT
    }

    private val density = resources.displayMetrics.density

    private var transportType: TransportType = TransportType.NEXT

    @ColorInt
    private var activeColor: Int = Color.WHITE

    @ColorInt
    private var inactiveColor: Int = 0x8CFFFFFF.toInt()

    @ColorInt
    private var accentColor: Int = Color.WHITE

    private var iconSizePx: Float = 24f * density

    private var isTransportActive: Boolean = true
    private var repeatMode: Int = Player.REPEAT_MODE_OFF

    // Animation state driven by keyframe ValueAnimator
    private var animScale: Float = 1f
    private var animTranslateX: Float = 0f
    private var animRotation: Float = 0f
    private var animAlpha: Float = 1f
    private var echoOffsetX: Float = 0f
    private var echoAlpha: Float = 0f
    private var haloProgress: Float = 0f
    private var haloAlpha: Float = 0f

    private var keyframeAnimator: ValueAnimator? = null

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.75f * density
        color = activeColor
    }

    private val echoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.6f * density
        color = activeColor
    }

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        color = activeColor
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * density
        isFakeBoldText = true
        color = activeColor
    }

    private val primaryPath = Path()
    private val secondaryPath = Path()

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

        context.withStyledAttributes(attrs, R.styleable.AnimatedTransportButton) {
            val typeIdx = getInt(R.styleable.AnimatedTransportButton_vixyTransportType, 2)
            transportType = TransportType.entries.getOrElse(typeIdx) { TransportType.NEXT }
            activeColor = getColor(R.styleable.AnimatedTransportButton_vixyTransportColor, activeColor)
            inactiveColor = getColor(
                R.styleable.AnimatedTransportButton_vixyTransportInactiveColor,
                inactiveColor
            )
            accentColor = getColor(
                R.styleable.AnimatedTransportButton_vixyTransportAccentColor,
                accentColor
            )
            iconSizePx = getDimension(
                R.styleable.AnimatedTransportButton_vixyTransportIconSize,
                iconSizePx
            )
        }

        // Prev / Next default to active white; Shuffle / Repeat start inactive until enabled
        isTransportActive = transportType == TransportType.PREVIOUS || transportType == TransportType.NEXT
    }

    fun setColors(
        @ColorInt active: Int,
        @ColorInt inactive: Int,
        @ColorInt accent: Int
    ) {
        activeColor = active
        inactiveColor = inactive
        accentColor = accent
        invalidate()
    }

    fun setTransportActive(active: Boolean) {
        if (isTransportActive != active) {
            isTransportActive = active
            invalidate()
        }
    }

    fun setRepeatModeState(mode: Int) {
        if (repeatMode != mode) {
            repeatMode = mode
            isTransportActive = mode != Player.REPEAT_MODE_OFF
            invalidate()
        }
    }

    override fun performClick(): Boolean {
        playAdaptedAnimation()
        return super.performClick()
    }

    fun playAdaptedAnimation() {
        if (!isAttachedToWindow) return
        keyframeAnimator?.cancel()

        when (transportType) {
            TransportType.PREVIOUS -> startDirectionalKickAnimation(direction = -1f)
            TransportType.NEXT -> startDirectionalKickAnimation(direction = +1f)
            TransportType.SHUFFLE -> startTwistPopAnimation()
            TransportType.REPEAT -> startLoopSpinPopAnimation()
        }
    }

    private fun startDirectionalKickAnimation(direction: Float) {
        val kickPx = 6.5f * density * direction
        val reboundPx = -1.8f * density * direction
        val echoTargetPx = 14f * density * direction

        val scaleHolder = PropertyValuesHolder.ofKeyframe(
            PROP_SCALE,
            Keyframe.ofFloat(0f, 1f),
            Keyframe.ofFloat(0.28f, 0.82f),
            Keyframe.ofFloat(0.65f, 1.14f),
            Keyframe.ofFloat(1f, 1f)
        )
        val txHolder = PropertyValuesHolder.ofKeyframe(
            PROP_TX,
            Keyframe.ofFloat(0f, 0f),
            Keyframe.ofFloat(0.35f, kickPx),
            Keyframe.ofFloat(0.72f, reboundPx),
            Keyframe.ofFloat(1f, 0f)
        )
        val echoTxHolder = PropertyValuesHolder.ofKeyframe(
            PROP_ECHO_TX,
            Keyframe.ofFloat(0f, 0f),
            Keyframe.ofFloat(1f, echoTargetPx)
        )
        val echoAlphaHolder = PropertyValuesHolder.ofKeyframe(
            PROP_ECHO_ALPHA,
            Keyframe.ofFloat(0f, 0.55f),
            Keyframe.ofFloat(0.4f, 0.35f),
            Keyframe.ofFloat(1f, 0f)
        )

        animRotation = 0f
        animAlpha = 1f
        haloAlpha = 0f

        keyframeAnimator = ValueAnimator.ofPropertyValuesHolder(
            scaleHolder,
            txHolder,
            echoTxHolder,
            echoAlphaHolder
        ).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                animScale = anim.getAnimatedValue(PROP_SCALE) as Float
                animTranslateX = anim.getAnimatedValue(PROP_TX) as Float
                echoOffsetX = anim.getAnimatedValue(PROP_ECHO_TX) as Float
                echoAlpha = anim.getAnimatedValue(PROP_ECHO_ALPHA) as Float
                invalidate()
            }
            start()
        }
    }

    private fun startTwistPopAnimation() {
        val scaleHolder = PropertyValuesHolder.ofKeyframe(
            PROP_SCALE,
            Keyframe.ofFloat(0f, 0.68f),
            Keyframe.ofFloat(0.5f, 1.16f),
            Keyframe.ofFloat(1f, 1f)
        )
        val rotHolder = PropertyValuesHolder.ofKeyframe(
            PROP_ROT,
            Keyframe.ofFloat(0f, -18f),
            Keyframe.ofFloat(0.55f, 9f),
            Keyframe.ofFloat(1f, 0f)
        )
        val alphaHolder = PropertyValuesHolder.ofKeyframe(
            PROP_ALPHA,
            Keyframe.ofFloat(0f, 0.35f),
            Keyframe.ofFloat(0.45f, 1f),
            Keyframe.ofFloat(1f, 1f)
        )
        val haloHolder = PropertyValuesHolder.ofKeyframe(
            PROP_HALO,
            Keyframe.ofFloat(0f, 0.32f),
            Keyframe.ofFloat(1f, 0.94f)
        )
        val haloAlphaHolder = PropertyValuesHolder.ofKeyframe(
            PROP_HALO_ALPHA,
            Keyframe.ofFloat(0f, 0.45f),
            Keyframe.ofFloat(1f, 0f)
        )

        animTranslateX = 0f
        echoAlpha = 0f

        keyframeAnimator = ValueAnimator.ofPropertyValuesHolder(
            scaleHolder,
            rotHolder,
            alphaHolder,
            haloHolder,
            haloAlphaHolder
        ).apply {
            duration = 330L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                animScale = anim.getAnimatedValue(PROP_SCALE) as Float
                animRotation = anim.getAnimatedValue(PROP_ROT) as Float
                animAlpha = anim.getAnimatedValue(PROP_ALPHA) as Float
                haloProgress = anim.getAnimatedValue(PROP_HALO) as Float
                haloAlpha = anim.getAnimatedValue(PROP_HALO_ALPHA) as Float
                invalidate()
            }
            start()
        }
    }

    private fun startLoopSpinPopAnimation() {
        val scaleHolder = PropertyValuesHolder.ofKeyframe(
            PROP_SCALE,
            Keyframe.ofFloat(0f, 0.76f),
            Keyframe.ofFloat(0.52f, 1.14f),
            Keyframe.ofFloat(1f, 1f)
        )
        val rotHolder = PropertyValuesHolder.ofKeyframe(
            PROP_ROT,
            Keyframe.ofFloat(0f, 0f),
            Keyframe.ofFloat(0.72f, 192f),
            Keyframe.ofFloat(1f, 180f)
        )
        val haloHolder = PropertyValuesHolder.ofKeyframe(
            PROP_HALO,
            Keyframe.ofFloat(0f, 0.34f),
            Keyframe.ofFloat(1f, 0.94f)
        )
        val haloAlphaHolder = PropertyValuesHolder.ofKeyframe(
            PROP_HALO_ALPHA,
            Keyframe.ofFloat(0f, 0.45f),
            Keyframe.ofFloat(1f, 0f)
        )

        animTranslateX = 0f
        animAlpha = 1f
        echoAlpha = 0f

        keyframeAnimator = ValueAnimator.ofPropertyValuesHolder(
            scaleHolder,
            rotHolder,
            haloHolder,
            haloAlphaHolder
        ).apply {
            duration = 340L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                animScale = anim.getAnimatedValue(PROP_SCALE) as Float
                animRotation = anim.getAnimatedValue(PROP_ROT) as Float
                haloProgress = anim.getAnimatedValue(PROP_HALO) as Float
                haloAlpha = anim.getAnimatedValue(PROP_HALO_ALPHA) as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val minTouchPx = (48f * density).roundToInt()
        val desiredPx = (iconSizePx + 28f * density).roundToInt().coerceAtLeast(minTouchPx)
        setMeasuredDimension(
            resolveSize(desiredPx, widthMeasureSpec),
            resolveSize(desiredPx, heightMeasureSpec)
        )
    }

    override fun onDetachedFromWindow() {
        keyframeAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f

        val baseColor = when (transportType) {
            TransportType.PREVIOUS, TransportType.NEXT -> activeColor
            TransportType.SHUFFLE, TransportType.REPEAT ->
                if (isTransportActive) activeColor else inactiveColor
        }

        // Expanding soft halo ring for Shuffle & Repeat
        if (haloAlpha > 0.01f) {
            val maxR = min(width, height) * 0.45f
            haloPaint.color = if (isTransportActive) accentColor else activeColor
            haloPaint.alpha = (255f * haloAlpha).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, maxR * haloProgress, haloPaint)
        }

        // Trailing ghost echo for Previous / Next directional skip
        if (echoAlpha > 0.01f &&
            (transportType == TransportType.PREVIOUS || transportType == TransportType.NEXT)
        ) {
            echoPaint.color = baseColor
            echoPaint.alpha = (255f * echoAlpha).roundToInt().coerceIn(0, 255)
            canvas.withSave {
                translate(echoOffsetX, 0f)
                drawTransportIcon(this, cx, cy, echoPaint, drawRepeatOne = false)
            }
        }

        strokePaint.color = baseColor
        val resolvedAlpha = (Color.alpha(baseColor) * animAlpha).roundToInt().coerceIn(0, 255)
        strokePaint.alpha = resolvedAlpha

        canvas.withSave {
            translate(animTranslateX, 0f)
            scale(animScale, animScale, cx, cy)
            rotate(animRotation, cx, cy)
            drawTransportIcon(this, cx, cy, strokePaint, drawRepeatOne = false)
        }

        // Draw crisp unrotated "1" badge for REPEAT_MODE_ONE
        if (transportType == TransportType.REPEAT && repeatMode == Player.REPEAT_MODE_ONE) {
            badgeTextPaint.color = baseColor
            badgeTextPaint.alpha = resolvedAlpha
            val textOffset = (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
            canvas.withSave {
                scale(animScale, animScale, cx, cy)
                drawText("1", cx, cy - textOffset, badgeTextPaint)
            }
        }

        // Subtle glowing dot under active Shuffle or Repeat
        if ((transportType == TransportType.SHUFFLE || transportType == TransportType.REPEAT) &&
            isTransportActive
        ) {
            dotPaint.color = accentColor
            canvas.drawCircle(cx, cy + iconSizePx * 0.56f, 2f * density, dotPaint)
        }
    }

    private fun drawTransportIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        paint: Paint,
        drawRepeatOne: Boolean
    ) {
        val s = iconSizePx
        primaryPath.reset()
        secondaryPath.reset()

        when (transportType) {
            TransportType.PREVIOUS -> {
                // Outlined left bar + hollow left-pointing triangle
                val barX = cx - 0.34f * s
                val topY = cy - 0.31f * s
                val bottomY = cy + 0.31f * s
                canvas.drawLine(barX, topY, barX, bottomY, paint)

                primaryPath.moveTo(cx - 0.19f * s, cy)
                primaryPath.lineTo(cx + 0.34f * s, topY)
                primaryPath.lineTo(cx + 0.34f * s, bottomY)
                primaryPath.close()
                canvas.drawPath(primaryPath, paint)
            }

            TransportType.NEXT -> {
                // Hollow right-pointing triangle + outlined right bar
                val topY = cy - 0.31f * s
                val bottomY = cy + 0.31f * s
                primaryPath.moveTo(cx + 0.19f * s, cy)
                primaryPath.lineTo(cx - 0.34f * s, topY)
                primaryPath.lineTo(cx - 0.34f * s, bottomY)
                primaryPath.close()
                canvas.drawPath(primaryPath, paint)

                val barX = cx + 0.34f * s
                canvas.drawLine(barX, topY, barX, bottomY, paint)
            }

            TransportType.SHUFFLE -> {
                // Smooth interlaced crossing curves + sleek open chevrons
                primaryPath.moveTo(cx - 0.42f * s, cy + 0.24f * s)
                primaryPath.cubicTo(
                    cx - 0.10f * s, cy + 0.24f * s,
                    cx + 0.08f * s, cy - 0.24f * s,
                    cx + 0.39f * s, cy - 0.24f * s
                )
                primaryPath.moveTo(cx + 0.26f * s, cy - 0.37f * s)
                primaryPath.lineTo(cx + 0.41f * s, cy - 0.24f * s)
                primaryPath.lineTo(cx + 0.26f * s, cy - 0.11f * s)
                canvas.drawPath(primaryPath, paint)

                secondaryPath.moveTo(cx - 0.42f * s, cy - 0.24f * s)
                secondaryPath.cubicTo(
                    cx - 0.10f * s, cy - 0.24f * s,
                    cx + 0.08f * s, cy + 0.24f * s,
                    cx + 0.39f * s, cy + 0.24f * s
                )
                secondaryPath.moveTo(cx + 0.26f * s, cy + 0.11f * s)
                secondaryPath.lineTo(cx + 0.41f * s, cy + 0.24f * s)
                secondaryPath.lineTo(cx + 0.26f * s, cy + 0.37f * s)
                canvas.drawPath(secondaryPath, paint)
            }

            TransportType.REPEAT -> {
                // Rounded twin-arc repeat loop + directional chevrons
                primaryPath.moveTo(cx - 0.36f * s, cy - 0.04f * s)
                primaryPath.lineTo(cx - 0.36f * s, cy - 0.16f * s)
                primaryPath.quadTo(
                    cx - 0.36f * s, cy - 0.28f * s,
                    cx - 0.22f * s, cy - 0.28f * s
                )
                primaryPath.lineTo(cx + 0.34f * s, cy - 0.28f * s)
                primaryPath.moveTo(cx + 0.21f * s, cy - 0.40f * s)
                primaryPath.lineTo(cx + 0.36f * s, cy - 0.28f * s)
                primaryPath.lineTo(cx + 0.21f * s, cy - 0.16f * s)
                canvas.drawPath(primaryPath, paint)

                secondaryPath.moveTo(cx + 0.36f * s, cy + 0.04f * s)
                secondaryPath.lineTo(cx + 0.36f * s, cy + 0.16f * s)
                secondaryPath.quadTo(
                    cx + 0.36f * s, cy + 0.28f * s,
                    cx + 0.22f * s, cy + 0.28f * s
                )
                secondaryPath.lineTo(cx - 0.34f * s, cy + 0.28f * s)
                secondaryPath.moveTo(cx - 0.21f * s, cy + 0.16f * s)
                secondaryPath.lineTo(cx - 0.36f * s, cy + 0.28f * s)
                secondaryPath.lineTo(cx - 0.21f * s, cy + 0.40f * s)
                canvas.drawPath(secondaryPath, paint)
            }
        }
        if (drawRepeatOne) {
            // Reserved hook if needed for unrotated overlays
        }
    }

    companion object {
        private const val PROP_SCALE = "scale"
        private const val PROP_TX = "tx"
        private const val PROP_ROT = "rot"
        private const val PROP_ALPHA = "alpha"
        private const val PROP_ECHO_TX = "echoTx"
        private const val PROP_ECHO_ALPHA = "echoAlpha"
        private const val PROP_HALO = "halo"
        private const val PROP_HALO_ALPHA = "haloAlpha"
    }
}
