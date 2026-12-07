package com.example.ui.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.example.databinding.LayoutHomeWireframeBinding
import com.example.theme.MiniPlayerVisualStyle
import com.example.theme.VeyraResolvedColors
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.MiniPlayerDynamicPalette
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import kotlin.math.max

/**
 * Coordinates Vixy's Mini-Player visual skins ([MiniPlayerVisualStyle.CLASSIC_BAR] vs
 * [MiniPlayerVisualStyle.CAPSULE_TRANSPORT]), smooth Dynamic Color Palette color morphing
 * extracted from track artwork, marquee song title scrolling, circular vinyl rotation,
 * and swipe-to-skip transport gestures.
 */
class MiniPlayerStyleController(
    private val homeUi: LayoutHomeWireframeBinding,
    private val onExpandPlayer: () -> Unit,
    private val onTogglePlayPause: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onSkipNext: () -> Unit
) {

    private val density = homeUi.root.context.resources.displayMetrics.density

    private val circleShapeModel: ShapeAppearanceModel = ShapeAppearanceModel.builder()
        .setAllCornerSizes(RelativeCornerSize(0.5f))
        .build()

    private val softThumbShapeModel: ShapeAppearanceModel = ShapeAppearanceModel.builder()
        .setAllCornerSizes(14f * density)
        .build()

    private var currentStyle: MiniPlayerVisualStyle = MiniPlayerVisualStyle.CAPSULE_TRANSPORT
    private var dynamicPaletteEnabled: Boolean = true
    private var isPlaying: Boolean = false
    private var isMiniVisible: Boolean = false
    private var isCompactedAlongsideNav: Boolean = false
    private var reduceAnimations: Boolean = false
    private var appPalette: VeyraResolvedColors? = null
    private var extractedArtPaletteDark: MiniPlayerDynamicPalette = ArtworkColorExtractor.DEFAULT_MINI_PALETTE_DARK
    private var extractedArtPaletteLight: MiniPlayerDynamicPalette = ArtworkColorExtractor.DEFAULT_MINI_PALETTE_LIGHT

    private var activeRenderedColors: MiniPlayerDynamicPalette? = null
    private var colorAnimator: ValueAnimator? = null
    private var vinylAnimator: ObjectAnimator? = null
    private var lastAppliedStyle: MiniPlayerVisualStyle? = null
    private var lastAppliedCompact: Boolean? = null

    init {
        installListeners()
    }

    private fun installListeners() {
        homeUi.miniPlayerBar.setOnClickListener { onExpandPlayer() }
        homeUi.btnMiniPlayPause.setOnClickListener { onTogglePlayPause() }
        homeUi.btnMiniPrevious.setOnClickListener {
            homeUi.miniPlayerBar.pulseTrackChange(toNext = false)
            onSkipPrevious()
        }
        homeUi.btnMiniNext.setOnClickListener {
            homeUi.miniPlayerBar.pulseTrackChange(toNext = true)
            onSkipNext()
        }
        homeUi.miniPlayerBar.onSwipeSkipListener = { toNext ->
            if (toNext) onSkipNext() else onSkipPrevious()
        }
    }

    fun updateState(
        style: MiniPlayerVisualStyle = currentStyle,
        dynamicPalette: Boolean = dynamicPaletteEnabled,
        isPlaying: Boolean = this.isPlaying,
        isVisible: Boolean = isMiniVisible,
        isCompactedAlongsideNav: Boolean = this.isCompactedAlongsideNav,
        reduceAnimations: Boolean = this.reduceAnimations,
        palette: VeyraResolvedColors? = appPalette
    ) {
        currentStyle = style
        dynamicPaletteEnabled = dynamicPalette
        this.isPlaying = isPlaying
        isMiniVisible = isVisible
        this.isCompactedAlongsideNav = isCompactedAlongsideNav
        this.reduceAnimations = reduceAnimations
        if (palette != null) {
            appPalette = palette
        }

        homeUi.miniPlayerBar.reduceAnimations = reduceAnimations
        homeUi.miniPlayerBar.isSwipeEnabled = style == MiniPlayerVisualStyle.CAPSULE_TRANSPORT

        if (lastAppliedStyle != style || lastAppliedCompact != isCompactedAlongsideNav) {
            applySkinLayout(style, isCompactedAlongsideNav)
            lastAppliedStyle = style
            lastAppliedCompact = isCompactedAlongsideNav
        }

        val resolvedAppPalette = appPalette
        if (resolvedAppPalette != null) {
            applyPalette(targetPaletteFor(resolvedAppPalette), animate = !reduceAnimations)
        }
        syncVinylSpinAnimation()
    }

    fun updateArtworkPalettes(
        darkPalette: MiniPlayerDynamicPalette,
        lightPalette: MiniPlayerDynamicPalette
    ) {
        extractedArtPaletteDark = darkPalette
        extractedArtPaletteLight = lightPalette
        val resolvedAppPalette = appPalette ?: return
        applyPalette(targetPaletteFor(resolvedAppPalette), animate = !reduceAnimations)
    }

    private fun targetPaletteFor(palette: VeyraResolvedColors): MiniPlayerDynamicPalette {
        if (dynamicPaletteEnabled) {
            return if (palette.isLightTheme) extractedArtPaletteLight else extractedArtPaletteDark
        }
        return if (currentStyle == MiniPlayerVisualStyle.CAPSULE_TRANSPORT) {
            val start = palette.elevatedSurface
            val end = ColorUtils.blendARGB(palette.elevatedSurface, palette.cardElevated, 0.55f)
            val circleFill = if (palette.isLightTheme) palette.textPrimary else 0xFFE6EAE8.toInt()
            val circleIcon = if (palette.isLightTheme) palette.background else 0xFF101211.toInt()
            MiniPlayerDynamicPalette(
                containerStart = start,
                containerEnd = end,
                borderColor = palette.hairline,
                titleColor = palette.textPrimary,
                subtitleColor = palette.textSecondary,
                controlIconColor = palette.textPrimary,
                playCircleFill = circleFill,
                playCircleIcon = circleIcon
            )
        } else {
            MiniPlayerDynamicPalette(
                containerStart = palette.elevatedSurface,
                containerEnd = palette.elevatedSurface,
                borderColor = palette.hairline,
                titleColor = palette.textPrimary,
                subtitleColor = palette.textSecondary,
                controlIconColor = palette.textPrimary,
                playCircleFill = palette.cardElevated,
                playCircleIcon = palette.textPrimary
            )
        }
    }

    private fun applySkinLayout(style: MiniPlayerVisualStyle, compactWithNav: Boolean) {
        if (style == MiniPlayerVisualStyle.CAPSULE_TRANSPORT) {
            val hPad = dp(if (compactWithNav) 8f else 10f)
            homeUi.miniPlayerBar.updatePadding(left = hPad, top = 0, right = hPad, bottom = 0)

            val artSize = dp(if (compactWithNav) 40f else 44f)
            homeUi.miniArtworkFrame.updateLayoutParams {
                width = artSize
                height = artSize
            }
            homeUi.ivMiniArtwork.shapeAppearanceModel = circleShapeModel
            homeUi.miniArtworkSpindle.visibility = View.GONE

            homeUi.miniTextGroup.updateLayoutParams<android.widget.LinearLayout.LayoutParams> {
                marginStart = dp(if (compactWithNav) 8f else 10f)
                marginEnd = dp(4f)
            }

            homeUi.tvMiniTitle.apply {
                ellipsize = TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isSingleLine = true
                setHorizontallyScrolling(true)
                isSelected = true
                textSize = if (compactWithNav) 13f else 14f
            }
            homeUi.tvMiniSubtitle.apply {
                setTypeface(typeface, Typeface.ITALIC)
                textSize = if (compactWithNav) 11f else 12f
            }

            val skipW = dp(if (compactWithNav) 34f else 40f)
            homeUi.btnMiniPrevious.visibility = View.VISIBLE
            homeUi.btnMiniNext.visibility = View.VISIBLE
            homeUi.btnMiniPrevious.updateLayoutParams { width = skipW }
            homeUi.btnMiniNext.updateLayoutParams { width = skipW }

            val playCircleSize = dp(if (compactWithNav) 40f else 42f)
            homeUi.miniPlayPauseCircle.updateLayoutParams<android.widget.LinearLayout.LayoutParams> {
                width = playCircleSize
                height = playCircleSize
                marginStart = dp(2f)
                marginEnd = dp(2f)
            }
        } else {
            homeUi.miniPlayerBar.updatePadding(left = dp(12f), top = 0, right = dp(10f), bottom = 0)
            val artSize = dp(44f)
            homeUi.miniArtworkFrame.updateLayoutParams {
                width = artSize
                height = artSize
            }
            homeUi.ivMiniArtwork.shapeAppearanceModel = softThumbShapeModel
            homeUi.miniArtworkSpindle.visibility = View.GONE
            homeUi.ivMiniArtwork.rotation = 0f

            homeUi.miniTextGroup.updateLayoutParams<android.widget.LinearLayout.LayoutParams> {
                marginStart = dp(12f)
                marginEnd = dp(6f)
            }

            homeUi.tvMiniTitle.apply {
                ellipsize = TextUtils.TruncateAt.END
                isSelected = false
                setHorizontallyScrolling(false)
                textSize = 14f
            }
            homeUi.tvMiniSubtitle.apply {
                setTypeface(typeface, Typeface.NORMAL)
                textSize = 12f
            }

            homeUi.btnMiniPrevious.visibility = View.GONE
            homeUi.btnMiniNext.visibility = View.GONE

            val playCircleSize = dp(46f)
            homeUi.miniPlayPauseCircle.updateLayoutParams<android.widget.LinearLayout.LayoutParams> {
                width = playCircleSize
                height = playCircleSize
                marginStart = 0
                marginEnd = 0
            }
        }
        // Force immediate background radius refresh on next applyPalette pass
        activeRenderedColors?.let { renderColorsNow(it) }
    }

    private fun applyPalette(target: MiniPlayerDynamicPalette, animate: Boolean) {
        val previous = activeRenderedColors
        if (previous == target) {
            renderColorsNow(target)
            return
        }
        colorAnimator?.cancel()
        if (!animate || previous == null) {
            activeRenderedColors = target
            renderColorsNow(target)
            return
        }
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val blended = MiniPlayerDynamicPalette(
                    containerStart = lerpColor(previous.containerStart, target.containerStart, f),
                    containerEnd = lerpColor(previous.containerEnd, target.containerEnd, f),
                    borderColor = lerpColor(previous.borderColor, target.borderColor, f),
                    titleColor = lerpColor(previous.titleColor, target.titleColor, f),
                    subtitleColor = lerpColor(previous.subtitleColor, target.subtitleColor, f),
                    controlIconColor = lerpColor(previous.controlIconColor, target.controlIconColor, f),
                    playCircleFill = lerpColor(previous.playCircleFill, target.playCircleFill, f),
                    playCircleIcon = lerpColor(previous.playCircleIcon, target.playCircleIcon, f)
                )
                activeRenderedColors = blended
                renderColorsNow(blended)
            }
            start()
        }
    }

    private fun renderColorsNow(colors: MiniPlayerDynamicPalette) {
        val cornerPx = if (currentStyle == MiniPlayerVisualStyle.CAPSULE_TRANSPORT) {
            100f * density
        } else {
            20f * density
        }
        homeUi.miniPlayerBar.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(colors.containerStart, colors.containerEnd)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setStroke(max(1, (1f * density).toInt()), colors.borderColor)
        }

        homeUi.tvMiniTitle.setTextColor(colors.titleColor)
        homeUi.tvMiniSubtitle.setTextColor(colors.subtitleColor)

        val controlTint = ColorStateList.valueOf(colors.controlIconColor)
        homeUi.btnMiniPrevious.imageTintList = controlTint
        homeUi.btnMiniNext.imageTintList = controlTint

        homeUi.miniPlayPauseCircle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colors.playCircleFill)
            if (currentStyle == MiniPlayerVisualStyle.CLASSIC_BAR) {
                setStroke(max(1, (1f * density).toInt()), colors.borderColor)
            }
        }
        homeUi.btnMiniPlayPause.setIconColor(colors.playCircleIcon)
    }

    private fun syncVinylSpinAnimation() {
        val shouldSpin = currentStyle == MiniPlayerVisualStyle.CAPSULE_TRANSPORT &&
            isPlaying &&
            isMiniVisible &&
            !reduceAnimations
        if (shouldSpin) {
            val existing = vinylAnimator
            if (existing == null) {
                val startDeg = homeUi.ivMiniArtwork.rotation % 360f
                vinylAnimator = ObjectAnimator.ofFloat(
                    homeUi.ivMiniArtwork,
                    View.ROTATION,
                    startDeg,
                    startDeg + 360f
                ).apply {
                    duration = 16_000L
                    repeatCount = ObjectAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    start()
                }
            } else if (existing.isPaused) {
                existing.resume()
            } else if (!existing.isRunning) {
                val startDeg = homeUi.ivMiniArtwork.rotation % 360f
                existing.setFloatValues(startDeg, startDeg + 360f)
                existing.start()
            }
        } else {
            if (currentStyle != MiniPlayerVisualStyle.CAPSULE_TRANSPORT) {
                vinylAnimator?.cancel()
                vinylAnimator = null
                homeUi.ivMiniArtwork.rotation = 0f
            } else {
                vinylAnimator?.pause()
            }
        }
    }

    fun onLifecyclePause() {
        vinylAnimator?.pause()
    }

    fun onLifecycleResume() {
        syncVinylSpinAnimation()
    }

    fun onDestroy() {
        colorAnimator?.cancel()
        colorAnimator = null
        vinylAnimator?.cancel()
        vinylAnimator = null
    }

    @ColorInt
    private fun lerpColor(@ColorInt start: Int, @ColorInt end: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * t).toInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * t).toInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * t).toInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun dp(value: Float): Int = (value * density).toInt()
}
