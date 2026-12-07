package com.example.ui.player

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.example.R
import com.example.databinding.LayoutHomeWireframeBinding
import com.example.theme.NavBarVisualStyle
import com.example.theme.VeyraResolvedColors
import kotlin.math.max

/**
 * Manages Vixy's dual-skin bottom navigation dock:
 * 1) [NavBarVisualStyle.WIREFRAME_CLASSIC]: Classic 4-tab bottom bar with hairline divider.
 * 2) [NavBarVisualStyle.FLOATING_PILL]: Floating rounded capsule dock where the active tab expands
 *    horizontally with icon + label while inactive tabs stay icon-only, and auto-shrinks after
 *    30 seconds without touching the navigation bar (growing back out when tapped).
 */
class FloatingNavDockController(
    private val homeUi: LayoutHomeWireframeBinding,
    private val onCompactedChanged: (Boolean) -> Unit = {},
    private val onTabSelected: (Int) -> Unit
) {
    private val context = homeUi.root.context
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val smoothInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private data class NavTabRefs(
        val index: Int,
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    private val tabs = listOf(
        NavTabRefs(0, homeUi.navTabHome, homeUi.ivNavHome, homeUi.tvNavHome),
        NavTabRefs(1, homeUi.navTabExplore, homeUi.ivNavExplore, homeUi.tvNavExplore),
        NavTabRefs(2, homeUi.navTabLibrary, homeUi.ivNavLibrary, homeUi.tvNavLibrary),
        NavTabRefs(3, homeUi.navTabSettings, homeUi.ivNavSettings, homeUi.tvNavSettings)
    )

    private var currentStyle: NavBarVisualStyle = NavBarVisualStyle.FLOATING_PILL
    private var currentTabIndex: Int = 0
    private var currentNavVisible: Boolean = true
    private var currentMiniVisible: Boolean = false
    private var currentPlayerExpanded: Boolean = false
    private var currentReduceAnimations: Boolean = false
    private var currentPalette: VeyraResolvedColors? = null
    private var isCompacted: Boolean = false

    private var lastRenderedStyle: NavBarVisualStyle? = null
    private var lastRenderedCompacted: Boolean? = null
    private var lastRenderedTabIndex: Int = -1
    private var lastRenderedNavVisible: Boolean? = null
    private var lastRenderedMiniVisible: Boolean? = null
    private var lastRenderedPalette: VeyraResolvedColors? = null

    private val shrinkRunnable = Runnable {
        if (shouldAutoShrink()) {
            setCompacted(compacted = true, animate = true)
        }
    }

    init {
        installListeners()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installListeners() {
        val touchActivityListener = View.OnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                resetIdleTimer()
            }
            false
        }
        homeUi.bottomNavWireframe.setOnTouchListener(touchActivityListener)
        homeUi.bottomNavWireframe.setOnClickListener {
            if (currentStyle == NavBarVisualStyle.FLOATING_PILL && isCompacted) {
                setCompacted(compacted = false, animate = true)
            } else {
                resetIdleTimer()
            }
        }
        tabs.forEach { tab ->
            tab.container.setOnTouchListener(touchActivityListener)
            tab.container.setOnClickListener {
                if (currentStyle == NavBarVisualStyle.FLOATING_PILL && isCompacted) {
                    setCompacted(compacted = false, animate = true)
                    return@setOnClickListener
                }
                resetIdleTimer()
                onTabSelected(tab.index)
            }
        }
    }

    fun updateState(
        style: NavBarVisualStyle = currentStyle,
        tabIndex: Int = currentTabIndex,
        isNavVisible: Boolean = currentNavVisible,
        isMiniVisible: Boolean = currentMiniVisible,
        isPlayerExpanded: Boolean = currentPlayerExpanded,
        reduceAnimations: Boolean = currentReduceAnimations,
        palette: VeyraResolvedColors? = currentPalette,
        animateLayout: Boolean = true
    ) {
        val styleChanged = currentStyle != style
        val becameNavVisible = !currentNavVisible && isNavVisible
        val playerJustCollapsed = currentPlayerExpanded && !isPlayerExpanded

        currentStyle = style
        currentTabIndex = tabIndex.coerceIn(0, tabs.lastIndex)
        currentNavVisible = isNavVisible
        currentMiniVisible = isMiniVisible
        currentPlayerExpanded = isPlayerExpanded
        currentReduceAnimations = reduceAnimations
        if (palette != null) {
            currentPalette = palette
        }

        if (currentStyle == NavBarVisualStyle.WIREFRAME_CLASSIC) {
            isCompacted = false
            handler.removeCallbacks(shrinkRunnable)
        } else if (styleChanged) {
            isCompacted = false
        }

        if (!isNavVisible || isPlayerExpanded) {
            handler.removeCallbacks(shrinkRunnable)
        } else if (styleChanged || becameNavVisible || playerJustCollapsed) {
            resetIdleTimer()
        }

        render(animate = animateLayout && !reduceAnimations)
    }

    fun resetIdleTimer() {
        handler.removeCallbacks(shrinkRunnable)
        if (shouldAutoShrink()) {
            handler.postDelayed(shrinkRunnable, AUTO_SHRINK_DELAY_MS)
        }
    }

    fun onLifecycleResume() {
        resetIdleTimer()
    }

    fun onLifecyclePause() {
        handler.removeCallbacks(shrinkRunnable)
    }

    fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
    }

    private fun shouldAutoShrink(): Boolean =
        currentStyle == NavBarVisualStyle.FLOATING_PILL &&
            currentNavVisible &&
            !isCompacted &&
            !currentPlayerExpanded

    private fun setCompacted(compacted: Boolean, animate: Boolean) {
        if (isCompacted == compacted) return
        isCompacted = compacted
        if (compacted) {
            handler.removeCallbacks(shrinkRunnable)
        } else {
            resetIdleTimer()
        }
        render(animate = animate && !currentReduceAnimations)
    }

    private fun render(animate: Boolean) {
        val palette = currentPalette ?: return
        val styleChanged = lastRenderedStyle != currentStyle
        val compactedChanged = lastRenderedCompacted != isCompacted
        val tabChanged = lastRenderedTabIndex != currentTabIndex
        val navVisChanged = lastRenderedNavVisible != currentNavVisible
        val miniVisChanged = lastRenderedMiniVisible != currentMiniVisible
        val paletteChanged = lastRenderedPalette != palette

        if (!styleChanged &&
            !compactedChanged &&
            !tabChanged &&
            !navVisChanged &&
            !miniVisChanged &&
            !paletteChanged
        ) {
            return
        }

        if (animate) {
            if (styleChanged || compactedChanged || navVisChanged || miniVisChanged) {
                val dockTransition = TransitionSet().apply {
                    ordering = TransitionSet.ORDERING_TOGETHER
                    addTransition(ChangeBounds())
                    addTransition(Fade(Fade.IN or Fade.OUT))
                    duration = 280L
                    interpolator = smoothInterpolator
                }
                TransitionManager.beginDelayedTransition(homeUi.homeBottomDock, dockTransition)
            } else if (tabChanged && currentStyle == NavBarVisualStyle.FLOATING_PILL && !isCompacted) {
                val tabTransition = TransitionSet().apply {
                    ordering = TransitionSet.ORDERING_TOGETHER
                    addTransition(ChangeBounds())
                    addTransition(Fade(Fade.IN or Fade.OUT))
                    duration = 220L
                    interpolator = smoothInterpolator
                }
                TransitionManager.beginDelayedTransition(homeUi.bottomNavWireframe, tabTransition)
            }
        }

        lastRenderedStyle = currentStyle
        lastRenderedCompacted = isCompacted
        lastRenderedTabIndex = currentTabIndex
        lastRenderedNavVisible = currentNavVisible
        lastRenderedMiniVisible = currentMiniVisible
        lastRenderedPalette = palette

        applyDockConstraints()
        applyNavBarStyling(palette)
        applyMiniPlayerVisibility()
        if (compactedChanged || styleChanged) {
            onCompactedChanged(currentStyle == NavBarVisualStyle.FLOATING_PILL && isCompacted)
        }
    }

    private fun applyMiniPlayerVisibility() {
        homeUi.miniPlayerBar.visibility = if (currentMiniVisible) View.VISIBLE else View.GONE
    }

    private fun applyDockConstraints() {
        val set = ConstraintSet()
        set.clone(homeUi.homeBottomDock)

        val margin16 = dp(16f)
        val margin10 = dp(10f)
        val margin8 = dp(8f)
        val compactSize = dp(56f)
        val expandedPillHeight = dp(60f)
        val classicHeight = dp(62f)
        val miniHeight = dp(64f)

        val miniId = homeUi.miniPlayerBar.id
        val divId = homeUi.bottomNavDivider.id
        val navId = homeUi.bottomNavWireframe.id

        set.clear(miniId)
        set.clear(divId)
        set.clear(navId)

        if (!currentNavVisible) {
            homeUi.bottomNavDivider.visibility = View.GONE
            homeUi.bottomNavWireframe.visibility = View.GONE

            set.constrainWidth(miniId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(miniId, miniHeight)
            set.connect(miniId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, margin16)
            set.connect(miniId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, margin16)
            set.connect(miniId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, margin10)
        } else if (currentStyle == NavBarVisualStyle.WIREFRAME_CLASSIC) {
            homeUi.bottomNavDivider.visibility = View.VISIBLE
            homeUi.bottomNavWireframe.visibility = View.VISIBLE

            set.constrainWidth(navId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(navId, classicHeight)
            set.connect(navId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
            set.connect(navId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, 0)
            set.connect(navId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, 0)

            set.constrainWidth(divId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(divId, max(1, (1f * density).toInt()))
            set.connect(divId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
            set.connect(divId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, 0)
            set.connect(divId, ConstraintSet.BOTTOM, navId, ConstraintSet.TOP, 0)

            set.constrainWidth(miniId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(miniId, miniHeight)
            set.connect(miniId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, margin16)
            set.connect(miniId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, margin16)
            set.connect(miniId, ConstraintSet.BOTTOM, divId, ConstraintSet.TOP, margin8)
        } else if (!isCompacted) {
            // FLOATING_PILL Expanded
            homeUi.bottomNavDivider.visibility = View.GONE
            homeUi.bottomNavWireframe.visibility = View.VISIBLE

            set.constrainWidth(navId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(navId, expandedPillHeight)
            set.connect(navId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, margin16)
            set.connect(navId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, margin16)
            set.connect(navId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, margin10)

            set.constrainWidth(miniId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(miniId, miniHeight)
            set.connect(miniId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, margin16)
            set.connect(miniId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, margin16)
            set.connect(miniId, ConstraintSet.BOTTOM, navId, ConstraintSet.TOP, margin10)
        } else {
            // FLOATING_PILL Shrunk (30s idle -> compact bottom-right pill beside mini-player)
            homeUi.bottomNavDivider.visibility = View.GONE
            homeUi.bottomNavWireframe.visibility = View.VISIBLE

            set.constrainWidth(miniId, ConstraintSet.MATCH_CONSTRAINT)
            set.constrainHeight(miniId, miniHeight)
            set.connect(miniId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, margin16)
            set.connect(miniId, ConstraintSet.END, navId, ConstraintSet.START, margin10)
            set.connect(miniId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, margin10)

            set.constrainWidth(navId, compactSize)
            set.constrainHeight(navId, compactSize)
            set.connect(navId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, margin16)
            if (currentMiniVisible) {
                set.connect(navId, ConstraintSet.TOP, miniId, ConstraintSet.TOP, 0)
                set.connect(navId, ConstraintSet.BOTTOM, miniId, ConstraintSet.BOTTOM, 0)
            } else {
                set.connect(navId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, margin10)
            }
        }

        set.applyTo(homeUi.homeBottomDock)
    }

    private fun applyNavBarStyling(palette: VeyraResolvedColors) {
        if (currentStyle == NavBarVisualStyle.WIREFRAME_CLASSIC) {
            homeUi.bottomNavWireframe.setBackgroundColor(palette.background)
            homeUi.bottomNavWireframe.elevation = 0f
            homeUi.bottomNavWireframe.updatePadding(left = dp(8f), top = 0, right = dp(8f), bottom = 0)

            tabs.forEach { tab ->
                val selected = tab.index == currentTabIndex
                val tint = if (selected) palette.textPrimary else palette.textMuted
                tab.container.visibility = View.VISIBLE
                tab.container.orientation = LinearLayout.VERTICAL
                tab.container.gravity = Gravity.CENTER
                tab.container.background = createBorderlessRippleDrawable()
                tab.container.updatePadding(left = 0, top = 0, right = 0, bottom = 0)
                tab.container.updateLayoutParams<LinearLayout.LayoutParams> {
                    width = 0
                    weight = 1f
                    marginStart = 0
                    marginEnd = 0
                }
                tab.icon.imageTintList = ColorStateList.valueOf(tint)
                tab.label.visibility = View.VISIBLE
                tab.label.setTextColor(tint)
                tab.label.textSize = 11.5f
                tab.label.setTypeface(tab.label.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                tab.label.updateLayoutParams<LinearLayout.LayoutParams> {
                    marginStart = 0
                    topMargin = dp(3f)
                }
            }
            return
        }

        // FLOATING_PILL skin (using Vixy's current surface/accent tokens & icons)
        val surfaceColor = if (palette.isLightTheme) {
            ColorUtils.setAlphaComponent(palette.elevatedSurface, 244)
        } else {
            ColorUtils.setAlphaComponent(palette.elevatedSurface, 238)
        }
        val outerStroke = if (isCompacted) {
            ColorUtils.setAlphaComponent(palette.accent, if (palette.isLightTheme) 125 else 145)
        } else {
            palette.hairline
        }
        homeUi.bottomNavWireframe.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 100f * density
            setColor(surfaceColor)
            setStroke(max(1, (1.2f * density).toInt()), outerStroke)
        }
        homeUi.bottomNavWireframe.elevation = 10f * density

        if (isCompacted) {
            homeUi.bottomNavWireframe.updatePadding(left = dp(4f), top = dp(4f), right = dp(4f), bottom = dp(4f))
            tabs.forEach { tab ->
                val selected = tab.index == currentTabIndex
                tab.container.visibility = if (selected) View.VISIBLE else View.GONE
                if (selected) {
                    tab.container.orientation = LinearLayout.HORIZONTAL
                    tab.container.gravity = Gravity.CENTER
                    tab.container.updatePadding(left = 0, top = 0, right = 0, bottom = 0)
                    tab.container.updateLayoutParams<LinearLayout.LayoutParams> {
                        width = 0
                        weight = 1f
                        marginStart = 0
                        marginEnd = 0
                    }
                    tab.container.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(
                            ColorUtils.setAlphaComponent(
                                palette.accent,
                                if (palette.isLightTheme) 44 else 72
                            )
                        )
                    }
                    tab.icon.imageTintList = ColorStateList.valueOf(palette.textPrimary)
                    tab.label.visibility = View.GONE
                }
            }
        } else {
            homeUi.bottomNavWireframe.updatePadding(left = dp(6f), top = dp(6f), right = dp(6f), bottom = dp(6f))
            val pillFill = ColorUtils.setAlphaComponent(
                palette.accent,
                if (palette.isLightTheme) 42 else 68
            )
            val pillStroke = ColorUtils.setAlphaComponent(
                palette.accent,
                if (palette.isLightTheme) 115 else 140
            )
            tabs.forEach { tab ->
                val selected = tab.index == currentTabIndex
                tab.container.visibility = View.VISIBLE
                tab.container.orientation = LinearLayout.HORIZONTAL
                tab.container.gravity = Gravity.CENTER
                tab.container.updateLayoutParams<LinearLayout.LayoutParams> {
                    width = 0
                    weight = if (selected) 1.75f else 0.75f
                    marginStart = dp(2f)
                    marginEnd = dp(2f)
                }
                if (selected) {
                    tab.container.updatePadding(left = dp(10f), top = 0, right = dp(10f), bottom = 0)
                    tab.container.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 100f * density
                        setColor(pillFill)
                        setStroke(max(1, (1f * density).toInt()), pillStroke)
                    }
                    tab.icon.imageTintList = ColorStateList.valueOf(palette.textPrimary)
                    tab.label.visibility = View.VISIBLE
                    tab.label.setTextColor(palette.textPrimary)
                    tab.label.textSize = 12.5f
                    tab.label.setTypeface(tab.label.typeface, Typeface.BOLD)
                    tab.label.updateLayoutParams<LinearLayout.LayoutParams> {
                        marginStart = dp(6f)
                        topMargin = 0
                    }
                } else {
                    tab.container.updatePadding(left = dp(4f), top = 0, right = dp(4f), bottom = 0)
                    tab.container.background = createBorderlessRippleDrawable()
                    tab.icon.imageTintList = ColorStateList.valueOf(palette.textMuted)
                    tab.label.visibility = View.GONE
                }
            }
        }
    }

    private fun createBorderlessRippleDrawable(): Drawable? {
        val typedValue = TypedValue()
        val resolved = context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            typedValue,
            true
        )
        return if (resolved && typedValue.resourceId != 0) {
            ContextCompat.getDrawable(context, typedValue.resourceId)
        } else {
            null
        }
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    companion object {
        const val AUTO_SHRINK_DELAY_MS = 30_000L
    }
}
