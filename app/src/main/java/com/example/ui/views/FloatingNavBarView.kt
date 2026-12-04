package com.example.ui.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.annotation.ColorInt
import androidx.core.content.res.ResourcesCompat
import com.example.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Floating frosted-glass pill navigation bar for Vixy (Veyra Team).
 *
 * Features 4 minimalist white line-art tabs with clean typography:
 *  0 -> Explorar (Compass)
 *  1 -> Mi Biblioteca (Unified Folder + Download Arrow)
 *  2 -> Ajustes (Gear)
 *  3 -> Buscar (Magnifying Glass)
 *
 * Renders a smooth, fluid morphing light aura that glides and organically stretches
 * across tabs via ValueAnimator on Canvas.
 */
class FloatingNavBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class NavTabItem(
        val label: String
    )

    private val tabs = listOf(
        NavTabItem(context.getString(R.string.nav_explore)),
        NavTabItem(context.getString(R.string.nav_library)),
        NavTabItem(context.getString(R.string.nav_settings)),
        NavTabItem(context.getString(R.string.nav_search))
    )

    private var selectedIndex = 0
    private var animatedTabPosition = 0f
    private var morphStretchFactor = 0f
    private var tabAnimator: ValueAnimator? = null
    private var onTabSelectedListener: ((Int) -> Unit)? = null

    @ColorInt
    private var accentColor: Int = 0xFF4D88FF.toInt()

    private val density = resources.displayMetrics.density
    private val pillRect = RectF()
    private val innerHighlightRect = RectF()
    private val auraRect = RectF()
    private val iconPath = Path()
    private val arrowPath = Path()

    private val baseGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val blueAmbientGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val glassBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
    }

    private val topEdgeHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
        color = 0x24FFFFFF
    }

    private val morphAuraGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val morphAuraCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val morphAuraRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
    }

    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            10.5f,
            resources.displayMetrics
        )
        typeface = runCatching {
            ResourcesCompat.getFont(context, R.font.space_grotesk)
        }.getOrNull() ?: Typeface.DEFAULT_BOLD
    }

    private var lastGradientWidth = 0
    private var lastGradientHeight = 0

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.cd_floating_navbar)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                }
            }
        }

        attrs?.let {
            val ta = context.obtainStyledAttributes(it, R.styleable.FloatingNavBarView)
            accentColor = ta.getColor(R.styleable.FloatingNavBarView_vixyNavAccentColor, accentColor)
            selectedIndex = ta.getInt(R.styleable.FloatingNavBarView_vixyNavSelectedTab, 0)
                .coerceIn(0, tabs.lastIndex)
            animatedTabPosition = selectedIndex.toFloat()
            ta.recycle()
        }
    }

    fun setOnTabSelectedListener(listener: (Int) -> Unit) {
        onTabSelectedListener = listener
    }

    fun setAccentColor(@ColorInt color: Int) {
        if (accentColor != color) {
            accentColor = color
            invalidate()
        }
    }

    fun getSelectedTab(): Int = selectedIndex

    fun setSelectedTab(index: Int, animate: Boolean = true, notifyListener: Boolean = false) {
        val clamped = index.coerceIn(0, tabs.lastIndex)
        val changed = clamped != selectedIndex
        selectedIndex = clamped

        if (animate && width > 0) {
            animateToTab(clamped)
        } else {
            tabAnimator?.cancel()
            animatedTabPosition = clamped.toFloat()
            morphStretchFactor = 0f
            invalidate()
        }

        if (notifyListener && changed) {
            onTabSelectedListener?.invoke(clamped)
        }
    }

    private val fluidNavInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val bounceNavInterpolator = OvershootInterpolator(0.85f)

    private fun animateToTab(targetIndex: Int) {
        tabAnimator?.cancel()
        val startPos = animatedTabPosition
        val endPos = targetIndex.toFloat()
        if (startPos == endPos) {
            morphStretchFactor = 0f
            invalidate()
            return
        }

        tabAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = bounceNavInterpolator
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                animatedTabPosition = startPos + (endPos - startPos) * t
                val linearProgress = anim.animatedFraction
                // Organic liquid stretch peaking mid-flight
                morphStretchFactor = sin(linearProgress * PI).toFloat()
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateStaticShaders(w, h)
    }

    private fun updateStaticShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (lastGradientWidth == w && lastGradientHeight == h) return
        lastGradientWidth = w
        lastGradientHeight = h

        val inset = 1.5f * density
        pillRect.set(inset, inset, w - inset, h - inset)
        innerHighlightRect.set(inset + 2f * density, inset + 1.2f * density, w - inset - 2f * density, h - inset - 1.2f * density)

        baseGlassPaint.shader = LinearGradient(
            0f,
            pillRect.top,
            0f,
            pillRect.bottom,
            intArrayOf(0xF21D2434.toInt(), 0xF5111521.toInt()),
            null,
            Shader.TileMode.CLAMP
        )

        glassBorderPaint.shader = LinearGradient(
            0f,
            pillRect.top,
            0f,
            pillRect.bottom,
            intArrayOf(0x66FFFFFF, 0x28FFFFFF, 0x18FFFFFF),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (68f * density).toInt()
        val resolvedHeight = resolveSize(desiredHeight, heightMeasureSpec)
        val resolvedWidth = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(resolvedWidth, resolvedHeight)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().cancel()
                animate()
                    .scaleX(0.97f)
                    .scaleY(0.97f)
                    .setDuration(110L)
                    .setInterpolator(fluidNavInterpolator)
                    .start()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                animate().cancel()
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(bounceNavInterpolator)
                    .start()
                return true
            }
            MotionEvent.ACTION_UP -> {
                animate().cancel()
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(bounceNavInterpolator)
                    .start()

                val horizontalPad = 8f * density
                val usableWidth = (width - horizontalPad * 2f).coerceAtLeast(1f)
                val tabWidth = usableWidth / tabs.size
                val tappedIndex = ((event.x - horizontalPad) / tabWidth)
                    .toInt()
                    .coerceIn(0, tabs.lastIndex)

                playSoundEffect(SoundEffectConstants.CLICK)
                if (tappedIndex != selectedIndex) {
                    setSelectedTab(tappedIndex, animate = true, notifyListener = true)
                } else {
                    animateToTab(tappedIndex)
                    onTabSelectedListener?.invoke(tappedIndex)
                }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        updateStaticShaders(width, height)

        val cornerRadius = pillRect.height() / 2f

        // 1. Frosted dark glass pill body + top inner luminescence
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, baseGlassPaint)

        // Subtle atmospheric blue-tinted radial light anchored at the active tab
        val horizontalPad = 8f * density
        val usableWidth = (width - horizontalPad * 2f).coerceAtLeast(1f)
        val tabWidth = usableWidth / tabs.size
        val activeCenterX = horizontalPad + (animatedTabPosition + 0.5f) * tabWidth
        val centerY = height * 0.5f

        val diffusedBlue = blendWithCoolBlue(accentColor)
        blueAmbientGlowPaint.shader = RadialGradient(
            activeCenterX,
            centerY,
            tabWidth * 1.15f,
            intArrayOf(withAlpha(diffusedBlue, 76), withAlpha(diffusedBlue, 22), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.save()
        iconPath.reset()
        iconPath.addRoundRect(pillRect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(iconPath)
        canvas.drawRect(pillRect, blueAmbientGlowPaint)

        // 2. Soft morphing light aura pill behind selected icon
        val auraHalfWidth = (tabWidth * 0.44f) * (1f + 0.16f * morphStretchFactor)
        val auraHalfHeight = (pillRect.height() * 0.41f) * (1f - 0.06f * morphStretchFactor)
        auraRect.set(
            activeCenterX - auraHalfWidth,
            centerY - auraHalfHeight,
            activeCenterX + auraHalfWidth,
            centerY + auraHalfHeight
        )
        val auraRadius = auraRect.height() / 2f

        morphAuraGlowPaint.shader = RadialGradient(
            activeCenterX,
            centerY - 2f * density,
            auraHalfWidth * 1.1f,
            intArrayOf(0x38FFFFFF, 0x16B8D4FF, Color.TRANSPARENT),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(activeCenterX, centerY, auraHalfWidth * 1.1f, morphAuraGlowPaint)

        morphAuraCorePaint.shader = LinearGradient(
            0f,
            auraRect.top,
            0f,
            auraRect.bottom,
            intArrayOf(0x2EFFFFFF, 0x16FFFFFF),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(auraRect, auraRadius, auraRadius, morphAuraCorePaint)

        morphAuraRimPaint.shader = LinearGradient(
            0f,
            auraRect.top,
            0f,
            auraRect.bottom,
            intArrayOf(0x52FFFFFF, 0x14FFFFFF),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(auraRect, auraRadius, auraRadius, morphAuraRimPaint)
        canvas.restore()

        // Specular outer glass rim
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, glassBorderPaint)
        canvas.drawRoundRect(innerHighlightRect, cornerRadius - 1f, cornerRadius - 1f, topEdgeHighlightPaint)

        // 3. Draw 4 minimalist white line-art icons + labels
        val iconCenterY = height * 0.38f
        val labelBaselineY = height * 0.78f

        for (i in tabs.indices) {
            val tabCenterX = horizontalPad + (i + 0.5f) * tabWidth
            val dist = abs(animatedTabPosition - i.toFloat()).coerceIn(0f, 1f)
            val focus = 1f - dist // 1.0 when selected, 0.0 when unselected

            val iconAlpha = (132 + (123 * focus)).toInt().coerceIn(0, 255)
            val labelAlpha = (142 + (113 * focus)).toInt().coerceIn(0, 255)
            val iconScale = 1f + 0.14f * focus

            // Luminous circular radial halo behind active tab icon
            if (focus > 0.04f) {
                val iconGlowRadius = 21f * density
                morphAuraGlowPaint.shader = RadialGradient(
                    tabCenterX,
                    iconCenterY,
                    iconGlowRadius,
                    intArrayOf(
                        withAlpha(diffusedBlue, (92 * focus).toInt()),
                        withAlpha(Color.WHITE, (54 * focus).toInt()),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(tabCenterX, iconCenterY, iconGlowRadius, morphAuraGlowPaint)
            }

            iconStrokePaint.color = withAlpha(Color.WHITE, iconAlpha)
            iconStrokePaint.strokeWidth = (1.55f + 0.30f * focus) * density
            iconFillPaint.color = withAlpha(Color.WHITE, iconAlpha)

            canvas.save()
            canvas.translate(tabCenterX, iconCenterY)
            canvas.scale(iconScale, iconScale)
            drawTabIcon(canvas, i)
            canvas.restore()

            labelPaint.color = withAlpha(Color.WHITE, labelAlpha)
            canvas.drawText(tabs[i].label, tabCenterX, labelBaselineY, labelPaint)
        }
    }

    private fun drawTabIcon(canvas: Canvas, index: Int) {
        val r = 9.2f * density
        when (index) {
            0 -> {
                // Explorar: Compass circle + tilted diamond needle
                canvas.drawCircle(0f, 0f, r, iconStrokePaint)
                val needleTip = r * 0.56f
                val needleSide = r * 0.22f
                val angle = -Math.PI / 4.0 // 45 deg NE-SW
                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()

                val tipX = needleTip * cosA
                val tipY = needleTip * sinA
                val tailX = -tipX
                val tailY = -tipY
                val leftX = -needleSide * sinA
                val leftY = needleSide * cosA
                val rightX = -leftX
                val rightY = -leftY

                iconPath.reset()
                iconPath.moveTo(tipX, tipY)
                iconPath.lineTo(leftX, leftY)
                iconPath.lineTo(tailX, tailY)
                iconPath.lineTo(rightX, rightY)
                iconPath.close()
                canvas.drawPath(iconPath, iconStrokePaint)
                canvas.drawCircle(0f, 0f, 1.3f * density, iconFillPaint)
            }

            1 -> {
                // Mi Biblioteca: Unified Folder + Download Arrow
                val left = -r * 1.05f
                val right = r * 1.05f
                val top = -r * 0.82f
                val bottom = r * 0.85f
                val tabDrop = r * 0.28f

                iconPath.reset()
                iconPath.moveTo(left + 2f * density, top)
                iconPath.lineTo(-r * 0.25f, top)
                iconPath.lineTo(-r * 0.02f, top + tabDrop)
                iconPath.lineTo(right - 2f * density, top + tabDrop)
                iconPath.quadTo(right, top + tabDrop, right, top + tabDrop + 2f * density)
                iconPath.lineTo(right, bottom - 2.2f * density)
                iconPath.quadTo(right, bottom, right - 2.2f * density, bottom)
                iconPath.lineTo(left + 2.2f * density, bottom)
                iconPath.quadTo(left, bottom, left, bottom - 2.2f * density)
                iconPath.lineTo(left, top + 2f * density)
                iconPath.quadTo(left, top, left + 2f * density, top)
                canvas.drawPath(iconPath, iconStrokePaint)

                // Downward download arrow fused inside folder body
                val arrowTop = -r * 0.16f
                val arrowTip = r * 0.48f
                val wing = r * 0.28f
                arrowPath.reset()
                arrowPath.moveTo(0f, arrowTop)
                arrowPath.lineTo(0f, arrowTip)
                arrowPath.moveTo(-wing, arrowTip - wing)
                arrowPath.lineTo(0f, arrowTip)
                arrowPath.lineTo(wing, arrowTip - wing)
                canvas.drawPath(arrowPath, iconStrokePaint)
            }

            2 -> {
                // Ajustes: Minimalist 8-tooth precision gear outline
                val innerCircle = r * 0.34f
                canvas.drawCircle(0f, 0f, innerCircle, iconStrokePaint)

                val teeth = 8
                val outerR = r * 0.98f
                val valleyR = r * 0.72f
                iconPath.reset()
                val steps = teeth * 4
                for (s in 0 until steps) {
                    val theta = (s.toDouble() / steps.toDouble()) * 2.0 * PI
                    val phase = s % 4
                    val rad = if (phase == 0 || phase == 1) outerR else valleyR
                    val px = (rad * cos(theta)).toFloat()
                    val py = (rad * sin(theta)).toFloat()
                    if (s == 0) iconPath.moveTo(px, py) else iconPath.lineTo(px, py)
                }
                iconPath.close()
                canvas.drawPath(iconPath, iconStrokePaint)
            }

            else -> {
                // Buscar: Crisp Magnifying Glass
                val lensCenter = -r * 0.16f
                val lensRadius = r * 0.66f
                canvas.drawCircle(lensCenter, lensCenter, lensRadius, iconStrokePaint)

                val offset = lensRadius * 0.72f
                canvas.drawLine(
                    lensCenter + offset,
                    lensCenter + offset,
                    r * 0.92f,
                    r * 0.92f,
                    iconStrokePaint
                )
            }
        }
    }

    private fun blendWithCoolBlue(@ColorInt color: Int): Int {
        val coolBlue = 0xFF4D88FF.toInt()
        val r = ((Color.red(color) * 0.35f) + (Color.red(coolBlue) * 0.65f)).toInt().coerceIn(0, 255)
        val g = ((Color.green(color) * 0.35f) + (Color.green(coolBlue) * 0.65f)).toInt().coerceIn(0, 255)
        val b = ((Color.blue(color) * 0.35f) + (Color.blue(coolBlue) * 0.65f)).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun withAlpha(@ColorInt color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    override fun onDetachedFromWindow() {
        tabAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}
