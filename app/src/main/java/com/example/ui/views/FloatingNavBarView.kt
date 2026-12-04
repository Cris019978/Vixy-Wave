package com.example.ui.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Floating Obsidian capsule navigation bar with expanding jelly pill for the active tab.
 *
 * Tab order (Settings swapped to the far right beside Search):
 *  0 -> Explorar (Home / Explore)
 *  1 -> Biblioteca (Library Grid)
 *  2 -> Buscar (Magnifying Glass)
 *  3 -> Ajustes (Gear — far right)
 *
 * Auto-collapses after 30 seconds without touch: the active tab's label fades out and the
 * capsule + inner pill shrink smoothly centered around the icons. Tapping the bar restores the
 * expanded capsule and active tab word immediately.
 */
class FloatingNavBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class NavTabItem(val label: String)

    private val tabs = listOf(
        NavTabItem(context.getString(R.string.nav_explore)),
        NavTabItem(context.getString(R.string.nav_library_short)),
        NavTabItem(context.getString(R.string.nav_search)),
        NavTabItem(context.getString(R.string.nav_settings))
    )

    private var selectedIndex = 0
    private val tabFocusWeights = FloatArray(tabs.size) { if (it == 0) 1f else 0f }
    private val startFocusSnapshot = FloatArray(tabs.size)
    private val slotLefts = FloatArray(tabs.size)
    private val slotRights = FloatArray(tabs.size)

    private var pillLeftX = 0f
    private var pillRightX = 0f
    private var jellyStretchFactor = 0f
    private var labelExpandFactor = 1f
    private var isLabelExpanded = true

    private var tabAnimator: ValueAnimator? = null
    private var expandCollapseAnimator: ValueAnimator? = null
    private var onTabSelectedListener: ((Int) -> Unit)? = null

    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleCollapseRunnable = Runnable { collapseToIconDock(animate = true) }

    @ColorInt
    private var accentColor: Int = 0xFF49111C.toInt()

    private val density = resources.displayMetrics.density
    private val outerRect = RectF()
    private val activePillRect = RectF()
    private val iconPath = Path()
    private val detailPath = Path()

    private val barBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFA0E0C0C.toInt()
    }

    private val barBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        color = 0x24F2F4F3
    }

    private val activePillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val activePillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * density
        color = 0x36F2F4F3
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
        textAlign = Paint.Align.LEFT
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            12.5f,
            resources.displayMetrics
        )
        typeface = runCatching {
            ResourcesCompat.getFont(context, R.font.space_grotesk)
        }.getOrNull() ?: Typeface.DEFAULT_BOLD
    }

    private val fluidNavInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val jellyInterpolator = OvershootInterpolator(1.15f)

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.cd_floating_navbar)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                if (outerRect.width() > 0f && outerRect.height() > 0f) {
                    outline.setRoundRect(
                        outerRect.left.toInt(),
                        outerRect.top.toInt(),
                        outerRect.right.toInt(),
                        outerRect.bottom.toInt(),
                        outerRect.height() / 2f
                    )
                } else if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                }
            }
        }

        attrs?.let {
            val ta = context.obtainStyledAttributes(it, R.styleable.FloatingNavBarView)
            accentColor = ta.getColor(R.styleable.FloatingNavBarView_vixyNavAccentColor, accentColor)
            selectedIndex = ta.getInt(R.styleable.FloatingNavBarView_vixyNavSelectedTab, 0)
                .coerceIn(0, tabs.lastIndex)
            for (i in tabs.indices) {
                tabFocusWeights[i] = if (i == selectedIndex) 1f else 0f
            }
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

    fun isLabelDockExpanded(): Boolean = isLabelExpanded

    fun setSelectedTab(index: Int, animate: Boolean = true, notifyListener: Boolean = false) {
        val clamped = index.coerceIn(0, tabs.lastIndex)
        val changed = clamped != selectedIndex
        selectedIndex = clamped

        if (!isLabelExpanded) {
            expandLabelDock(animate = animate)
        } else {
            scheduleIdleCollapse()
        }

        if (animate && width > 0) {
            animateToTab(clamped)
        } else {
            tabAnimator?.cancel()
            for (i in tabs.indices) {
                tabFocusWeights[i] = if (i == clamped) 1f else 0f
            }
            jellyStretchFactor = 0f
            recomputeSlotGeometry()
            invalidate()
        }

        if (notifyListener && changed) {
            onTabSelectedListener?.invoke(clamped)
        }
    }

    fun collapseToIconDock(animate: Boolean = true) {
        idleHandler.removeCallbacks(idleCollapseRunnable)
        if (!isLabelExpanded && labelExpandFactor == 0f) return
        isLabelExpanded = false
        animateLabelExpandFactor(target = 0f, animate = animate)
    }

    fun expandLabelDock(animate: Boolean = true) {
        scheduleIdleCollapse()
        if (isLabelExpanded && labelExpandFactor == 1f) return
        isLabelExpanded = true
        animateLabelExpandFactor(target = 1f, animate = animate)
    }

    private fun scheduleIdleCollapse() {
        idleHandler.removeCallbacks(idleCollapseRunnable)
        if (isAttachedToWindow && visibility == VISIBLE) {
            idleHandler.postDelayed(idleCollapseRunnable, IDLE_COLLAPSE_TIMEOUT_MS)
        }
    }

    private fun animateLabelExpandFactor(target: Float, animate: Boolean) {
        expandCollapseAnimator?.cancel()
        if (!animate || width <= 0) {
            labelExpandFactor = target
            recomputeSlotGeometry()
            invalidate()
            return
        }
        val start = labelExpandFactor
        expandCollapseAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = if (target > start) 340L else 380L
            interpolator = if (target > start) jellyInterpolator else fluidNavInterpolator
            addUpdateListener { anim ->
                labelExpandFactor = (anim.animatedValue as Float).coerceIn(0f, 1.06f)
                recomputeSlotGeometry()
                invalidate()
            }
            start()
        }
    }

    private fun animateToTab(targetIndex: Int) {
        tabAnimator?.cancel()
        System.arraycopy(tabFocusWeights, 0, startFocusSnapshot, 0, tabs.size)

        tabAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = jellyInterpolator
            addUpdateListener { anim ->
                val springT = anim.animatedValue as Float
                val linear = anim.animatedFraction
                for (i in tabs.indices) {
                    val endVal = if (i == targetIndex) 1f else 0f
                    tabFocusWeights[i] =
                        (startFocusSnapshot[i] + (endVal - startFocusSnapshot[i]) * springT)
                            .coerceIn(0f, 1.15f)
                }
                // Subtle jelly squash-and-stretch impulse peaking mid-glide
                jellyStretchFactor = sin(linear * PI).toFloat()
                recomputeSlotGeometry()
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isLabelExpanded) {
            scheduleIdleCollapse()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isLabelExpanded) {
            scheduleIdleCollapse()
        } else {
            idleHandler.removeCallbacks(idleCollapseRunnable)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeSlotGeometry()
    }

    private fun recomputeSlotGeometry() {
        if (width <= 0 || height <= 0) return
        val inset = 1.2f * density
        val fullBarWidth = (width - inset * 2f).coerceAtLeast(1f)
        val compactBarWidth = (212f * density).coerceAtMost(fullBarWidth)
        val expand = labelExpandFactor.coerceIn(0f, 1f)
        val currentBarWidth = compactBarWidth + (fullBarWidth - compactBarWidth) * expand
        val barLeft = (width - currentBarWidth) * 0.5f
        val barRight = barLeft + currentBarWidth
        outerRect.set(barLeft, inset, barRight, height - inset)
        invalidateOutline()

        val horizontalPad = (6f + 2f * expand) * density
        val usableWidth = (currentBarWidth - horizontalPad * 2f).coerceAtLeast(1f)

        val collapsedWeight = 1.0f
        val expandedExtra = 1.48f * expand
        var totalWeight = 0f
        val weights = FloatArray(tabs.size)
        for (i in tabs.indices) {
            val w = collapsedWeight + expandedExtra * tabFocusWeights[i].coerceAtLeast(0f)
            weights[i] = w
            totalWeight += w
        }

        var cursorX = barLeft + horizontalPad
        var weightedLeft = 0f
        var weightedRight = 0f
        var weightSum = 0f

        for (i in tabs.indices) {
            val slotW = (weights[i] / totalWeight.coerceAtLeast(0.1f)) * usableWidth
            slotLefts[i] = cursorX
            slotRights[i] = cursorX + slotW
            val focus = tabFocusWeights[i].coerceAtLeast(0f)
            if (focus > 0f) {
                weightedLeft += slotLefts[i] * focus
                weightedRight += slotRights[i] * focus
                weightSum += focus
            }
            cursorX += slotW
        }

        if (weightSum > 0f) {
            pillLeftX = weightedLeft / weightSum
            pillRightX = weightedRight / weightSum
        } else {
            pillLeftX = slotLefts[selectedIndex]
            pillRightX = slotRights[selectedIndex]
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (64f * density).toInt()
        val resolvedHeight = resolveSize(desiredHeight, heightMeasureSpec)
        val resolvedWidth = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(resolvedWidth, resolvedHeight)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width <= 0) return false
        val hitSlop = 10f * density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.x < outerRect.left - hitSlop || event.x > outerRect.right + hitSlop) {
                    return false
                }
                idleHandler.removeCallbacks(idleCollapseRunnable)
                animate().cancel()
                animate()
                    .scaleX(0.975f)
                    .scaleY(0.975f)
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
                    .setInterpolator(jellyInterpolator)
                    .start()
                if (isLabelExpanded) scheduleIdleCollapse()
                return true
            }
            MotionEvent.ACTION_UP -> {
                animate().cancel()
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(jellyInterpolator)
                    .start()

                val touchX = event.x
                var tappedIndex = selectedIndex
                for (i in tabs.indices) {
                    if (touchX >= slotLefts[i] && touchX <= slotRights[i]) {
                        tappedIndex = i
                        break
                    }
                }
                if (touchX < slotLefts[0]) tappedIndex = 0
                if (touchX > slotRights[tabs.lastIndex]) tappedIndex = tabs.lastIndex

                playSoundEffect(SoundEffectConstants.CLICK)
                val wasCollapsed = !isLabelExpanded
                if (wasCollapsed) {
                    expandLabelDock(animate = true)
                } else {
                    scheduleIdleCollapse()
                }

                if (tappedIndex != selectedIndex) {
                    setSelectedTab(tappedIndex, animate = true, notifyListener = true)
                } else {
                    animateToTab(tappedIndex)
                    if (!wasCollapsed) {
                        onTabSelectedListener?.invoke(tappedIndex)
                    }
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
        if (slotRights.lastOrNull() == 0f) recomputeSlotGeometry()

        val outerRadius = outerRect.height() / 2f
        val expand = labelExpandFactor.coerceIn(0f, 1f)

        // 1. Solid Obsidian pill container + subtle Alabaster border
        canvas.drawRoundRect(outerRect, outerRadius, outerRadius, barBackgroundPaint)
        canvas.drawRoundRect(outerRect, outerRadius, outerRadius, barBorderPaint)

        // 2. Jelly gliding inner pill behind active tab (shrinks smoothly around icon when idle)
        val vInset = 7f * density + (2.4f * density * jellyStretchFactor)
        val extraStretchX = 6f * density * jellyStretchFactor
        val pillCenterX = (pillLeftX + pillRightX) * 0.5f
        val expandedHalfW = ((pillRightX - pillLeftX) * 0.5f - 3f * density).coerceAtLeast(20f * density)
        val compactHalfW = ((height - vInset * 2f) * 0.5f).coerceAtLeast(21f * density)
        val currentHalfW = compactHalfW + (expandedHalfW - compactHalfW) * expand + extraStretchX

        activePillRect.set(
            (pillCenterX - currentHalfW).coerceAtLeast(outerRect.left + 5f * density),
            vInset,
            (pillCenterX + currentHalfW).coerceAtMost(outerRect.right - 5f * density),
            height - vInset
        )
        val pillRadius = activePillRect.height() / 2f

        val pillTopColor = blendColor(0xFF28191C.toInt(), accentColor, 0.35f)
        val pillBotColor = blendColor(0xFF191113.toInt(), accentColor, 0.25f)
        activePillFillPaint.shader = LinearGradient(
            0f,
            activePillRect.top,
            0f,
            activePillRect.bottom,
            intArrayOf(pillTopColor, pillBotColor),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(activePillRect, pillRadius, pillRadius, activePillFillPaint)
        canvas.drawRoundRect(activePillRect, pillRadius, pillRadius, activePillBorderPaint)

        // 3. Draw 4 tabs: inactive = centered outline icon only; active = [Icon + Label] or centered icon when idle
        val centerY = height * 0.5f
        val fontMetrics = labelPaint.fontMetrics
        val labelBaselineOffset = -(fontMetrics.ascent + fontMetrics.descent) * 0.5f

        for (i in tabs.indices) {
            val slotLeft = slotLefts[i]
            val slotRight = slotRights[i]
            val slotWidth = slotRight - slotLeft
            val focus = tabFocusWeights[i].coerceIn(0f, 1f)
            val labelFocus = (focus * expand).coerceIn(0f, 1f)

            val label = tabs[i].label
            val textWidth = labelPaint.measureText(label)
            val iconSize = 18.5f * density
            val gap = 7.5f * density

            // Center shifts smoothly from exact slot center (when idle/inactive) to icon+label pair center (when expanded)
            val collapsedIconCenterX = slotLeft + slotWidth * 0.5f
            val totalPairWidth = iconSize + gap + textWidth
            val expandedIconCenterX = slotLeft + (slotWidth - totalPairWidth) * 0.5f + iconSize * 0.5f
            val iconCenterX = collapsedIconCenterX + (expandedIconCenterX - collapsedIconCenterX) * labelFocus
            val iconScale = 1f + 0.08f * focus

            val iconAlpha = (165 + (90 * focus)).toInt().coerceIn(0, 255)
            val alabaster = 0xFFF2F4F3.toInt()
            iconStrokePaint.color = withAlpha(alabaster, iconAlpha)
            iconStrokePaint.strokeWidth = (1.65f + 0.3f * focus) * density
            iconFillPaint.color = withAlpha(alabaster, iconAlpha)

            canvas.save()
            canvas.translate(iconCenterX, centerY)
            canvas.scale(iconScale, iconScale)
            drawTabIcon(canvas, i, filled = focus > 0.6f)
            canvas.restore()

            if (labelFocus > 0.28f) {
                val textAlpha = (((labelFocus - 0.28f) / 0.72f).coerceIn(0f, 1f) * 255f).toInt()
                labelPaint.color = withAlpha(alabaster, textAlpha)
                val textStartX = iconCenterX + iconSize * 0.5f + gap
                canvas.save()
                canvas.clipRect(slotLeft + 4f * density, 0f, slotRight - 4f * density, height.toFloat())
                canvas.drawText(label, textStartX, centerY + labelBaselineOffset, labelPaint)
                canvas.restore()
            }
        }
    }

    private fun drawTabIcon(canvas: Canvas, index: Int, filled: Boolean) {
        val r = 8.4f * density
        when (index) {
            0 -> {
                // Explorar: Modern Home / Discovery Silhouette
                val w = r * 0.96f
                val roofTop = -r * 0.92f
                val eaveY = -r * 0.14f
                val bottomY = r * 0.90f
                iconPath.reset()
                iconPath.moveTo(0f, roofTop)
                iconPath.lineTo(w, eaveY)
                iconPath.lineTo(w * 0.80f, eaveY)
                iconPath.lineTo(w * 0.80f, bottomY)
                iconPath.lineTo(w * 0.24f, bottomY)
                iconPath.lineTo(w * 0.24f, r * 0.26f)
                iconPath.lineTo(-w * 0.24f, r * 0.26f)
                iconPath.lineTo(-w * 0.24f, bottomY)
                iconPath.lineTo(-w * 0.80f, bottomY)
                iconPath.lineTo(-w * 0.80f, eaveY)
                iconPath.lineTo(-w, eaveY)
                iconPath.close()
                canvas.drawPath(iconPath, if (filled) iconFillPaint else iconStrokePaint)
            }

            1 -> {
                // Biblioteca: 2x2 Rounded Category Grid (matching Image 2 aesthetic)
                val boxSize = r * 0.76f
                val gap = r * 0.24f
                val corner = 2.4f * density
                val paint = if (filled) iconFillPaint else iconStrokePaint

                val offsets = arrayOf(
                    -gap * 0.5f - boxSize to -gap * 0.5f - boxSize,
                    gap * 0.5f to -gap * 0.5f - boxSize,
                    -gap * 0.5f - boxSize to gap * 0.5f,
                    gap * 0.5f to gap * 0.5f
                )
                for ((lx, ty) in offsets) {
                    canvas.drawRoundRect(lx, ty, lx + boxSize, ty + boxSize, corner, corner, paint)
                }
            }

            2 -> {
                // Buscar: Crisp Magnifying Glass (moved left of Settings!)
                val lensCenter = -r * 0.14f
                val lensRadius = r * 0.64f
                canvas.drawCircle(lensCenter, lensCenter, lensRadius, iconStrokePaint)

                val offset = lensRadius * 0.72f
                canvas.drawLine(
                    lensCenter + offset,
                    lensCenter + offset,
                    r * 0.88f,
                    r * 0.88f,
                    iconStrokePaint
                )
            }

            else -> {
                // Ajustes: Precision 8-tooth Gear on the far right (matching Image 2 & Image 4!)
                val innerCircle = r * 0.34f
                val teeth = 8
                val outerR = r * 0.96f
                val valleyR = r * 0.70f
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
                if (filled) {
                    detailPath.reset()
                    detailPath.addCircle(0f, 0f, innerCircle, Path.Direction.CCW)
                    iconPath.op(detailPath, Path.Op.DIFFERENCE)
                    canvas.drawPath(iconPath, iconFillPaint)
                } else {
                    canvas.drawPath(iconPath, iconStrokePaint)
                    canvas.drawCircle(0f, 0f, innerCircle, iconStrokePaint)
                }
            }
        }
    }

    private fun blendColor(@ColorInt base: Int, @ColorInt tint: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(base) * inv + Color.red(tint) * ratio).toInt().coerceIn(0, 255)
        val g = (Color.green(base) * inv + Color.green(tint) * ratio).toInt().coerceIn(0, 255)
        val b = (Color.blue(base) * inv + Color.blue(tint) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun withAlpha(@ColorInt color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    override fun onDetachedFromWindow() {
        idleHandler.removeCallbacks(idleCollapseRunnable)
        tabAnimator?.cancel()
        expandCollapseAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        const val IDLE_COLLAPSE_TIMEOUT_MS = 30_000L
    }
}
