package com.example.ui.player

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.SeekBar
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.data.repository.SyncedLyricLine
import com.example.databinding.LayoutPlayerStyle2Binding
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.PullDownConfig
import com.example.ui.views.PullDownGestureLogic
import com.example.ui.views.SwipeUpConfig
import com.example.ui.views.SwipeUpGestureLogic
import com.example.ui.views.SwipeUpTouchController
import com.example.ui.views.TopDragHandleLayout
import kotlin.math.abs

enum class Style2SubMode {
    MAIN,
    QUEUE,
    SING,
    LYRICS
}

/**
 * Modular Full-Player Style 2 controller ("Modular" variant: clean top segmented capsule
 * [Cola | Cantar | Letra], rounded artwork, 7-button transport with Prev/Next and +/-10s,
 * live EQ telemetry row, synced Cantar & Letra stages, and glass 4-item overflow menu).
 */
class PlayerStyle2Controller(
    private val binding: LayoutPlayerStyle2Binding,
    private val onCollapsePlayer: () -> Unit,
    private val pullDownListener: TopDragHandleLayout.OnPullDownListener,
    private val onTogglePlayPause: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onSkipNext: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onSeekBy: (Long) -> Unit,
    private val onToggleShuffle: () -> Unit,
    private val onCycleRepeat: () -> Unit,
    private val onToggleFavorite: () -> Unit,
    private val onDislikeCurrent: () -> Unit,
    private val onAddToQueue: (Track) -> Unit,
    private val onPlayQueueIndex: (Int) -> Unit,
    private val onMoveQueueUp: (Int) -> Unit,
    private val onRemoveQueueAt: (Int) -> Unit,
    private val onClearUpcomingQueue: () -> Unit,
    private val onLoadLyrics: () -> Unit,
    private val onAdjustLyricsOffset: (Long) -> Unit,
    private val onResetLyricsOffset: () -> Unit,
    private val onOpenSleepTimer: () -> Unit,
    private val onOpenAudioEffects: (startOnEqualizer: Boolean) -> Unit,
    private val onToggleDownloadTrack: (Track) -> Unit,
    private val onOverlayVisibilityChanged: () -> Unit,
    private val onOpenSongInfo: () -> Unit = {},
    private val onOpenArtistProfile: (Track) -> Unit = {}
) {

    private val context = binding.root.context
    private val fluidInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val springInterpolator = OvershootInterpolator(1.05f)

    var subMode: Style2SubMode = Style2SubMode.MAIN
        private set

    var isOptionsMenuVisible: Boolean = false
        private set

    private var isScrubbingLocally = false
    private var lastArtworkKey: String? = null
    private var lastQueueNowArtKey: String? = null
    private var lastLyricsTrackId: String? = null
    private var lastActiveLyricIndex: Int = -1
    private var lastSubmittedQueueSource: List<Track>? = null
    private var lastSubmittedQueueIdx: Int = Int.MIN_VALUE
    private var lastSubmittedQueueTrackId: String? = null
    private var currentDurationMs: Long = 0L
    private var currentTrackRef: Track? = null
    private var latestState: PlayerUiState? = null
    private var latestPalette: VeyraResolvedColors? = null
    private var latestLyricsState: LyricsLoadState = LyricsLoadState.Idle
    private var latestLyricsOffsetMs: Long = 0L
    private var latestDownloadingIds: Set<String> = emptySet()
    private var latestDownloadProgress: Map<String, Float> = emptyMap()
    private var latestSleepTimerMinutes: Int? = null
    private var currentArtworkStyle: ArtworkDisplayStyle = ArtworkDisplayStyle.PHOTO_AMBIENT
    private var latestAmbientPalette: ArtworkAmbientPalette = ArtworkColorExtractor.DEFAULT_PALETTE

    private val queueAdapter = Style2QueueAdapter(
        onPlayItem = { row ->
            onPlayQueueIndex(row.originalIndex)
            setSubMode(Style2SubMode.MAIN)
        },
        onMoveUpItem = { row -> onMoveQueueUp(row.originalIndex) },
        onRemoveItem = { row -> onRemoveQueueAt(row.originalIndex) }
    )

    private val lyricsAdapter = Style2LyricsAdapter { line ->
        val seekTarget = (line.timeMs - latestLyricsOffsetMs).coerceAtLeast(0L)
        onSeekTo(seekTarget)
    }

    private val lyricsLayoutManager = LinearLayoutManager(context)

    init {
        binding.carouselStyle2Artwork.setCornerRadiusDp(22f)
        binding.carouselStyle2Artwork.onSwipeTrackListener = { toNext ->
            if (toNext) onSkipNext() else onSkipPrevious()
        }
        setupRecyclerViews()
        setupListeners()
        syncArtworkDisplayMode()
    }

    fun applyEdgeToEdgeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        val density = context.resources.displayMetrics.density
        val padH = (16f * density).toInt()
        val pad8 = (8f * density).toInt()
        val padTop = (8f * density).toInt()
        val padBottom = (10f * density).toInt()

        // Keep playerStyleTwoContainer at 0 padding so style2Artwork75Stage stays full-bleed
        binding.style2TopBar.updatePadding(
            left = padH + left,
            top = padTop + top,
            right = padH + right
        )
        binding.style2MainStage.updatePadding(
            left = padH + left,
            right = padH + right,
            bottom = padBottom + bottom
        )
        binding.style2LyricsStage.updatePadding(
            left = padH + pad8 + left,
            right = padH + pad8 + right,
            bottom = padBottom + bottom
        )
        binding.style2SingOverlay.updatePadding(
            left = padH + pad8 + left,
            top = padTop + top,
            right = padH + pad8 + right,
            bottom = padBottom + bottom
        )
        binding.style2OptionsOverlay.updatePadding(
            left = padH + left,
            top = padTop + top,
            right = padH + right,
            bottom = padBottom + bottom
        )
        binding.style2QueueOverlay.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            leftMargin = padH + left
            rightMargin = padH + right
            bottomMargin = padBottom + bottom
        }
    }

    private fun setupRecyclerViews() {
        binding.rvStyle2Queue.layoutManager = LinearLayoutManager(context)
        binding.rvStyle2Queue.adapter = queueAdapter
        binding.rvStyle2Lyrics.layoutManager = lyricsLayoutManager
        binding.rvStyle2Lyrics.adapter = lyricsAdapter
    }

    private fun setupListeners() {
        val intentionalPullConfig = PullDownConfig(
            touchSlopMultiplier = 2.35f,
            verticalBiasRatio = 1.75f
        )
        binding.style2TopBar.setPullDownConfig(intentionalPullConfig)
        binding.style2TopBar.setCanStartPullPredicate { _, _ -> !isOverlayOpen() }
        binding.style2TopBar.setOnPullDownListener(pullDownListener)

        binding.style2MainStage.setPullDownConfig(intentionalPullConfig)
        binding.style2MainStage.setCanStartPullPredicate { _, localY ->
            !isOverlayOpen() && isInside70PercentTitleZone(localY)
        }
        binding.style2MainStage.setOnPullDownListener(pullDownListener)

        val density = context.resources.displayMetrics.density
        val seekExclusionPadPx = (18f * density).toInt()
        binding.style2MainStage.setSwipeUpConfig(SwipeUpConfig())
        binding.style2MainStage.setCanStartSwipeUpPredicate { localX, localY ->
            !isOverlayOpen() &&
                !binding.style2MainStage.isTouchInsideDescendant(
                    binding.seekStyle2Progress,
                    localX,
                    localY,
                    seekExclusionPadPx
                )
        }
        binding.style2MainStage.setOnSwipeUpListener(object : SwipeUpTouchController.OnSwipeUpListener {
            override fun onSwipeUpProgress(upwardOffsetY: Float) {
                binding.style2MainStage.animate().cancel()
                binding.style2MainStage.translationY = -(upwardOffsetY * 0.14f).coerceAtMost(24f * density)
            }

            override fun onSwipeUpReleased(upwardOffsetY: Float, velocityY: Float) {
                binding.style2MainStage.animate()
                    .translationY(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                if (SwipeUpGestureLogic.shouldCommitSwipeUp(
                        upwardDistancePx = upwardOffsetY,
                        velocityY = velocityY,
                        density = density
                    )
                ) {
                    onOpenSongInfo()
                }
            }
        })

        binding.btnStyle2Collapse.setOnClickListener { onCollapsePlayer() }

        binding.tabStyle2Cola.setOnClickListener {
            setSubMode(if (subMode == Style2SubMode.QUEUE) Style2SubMode.MAIN else Style2SubMode.QUEUE)
        }
        binding.tabStyle2Cantar.setOnClickListener {
            setSubMode(if (subMode == Style2SubMode.SING) Style2SubMode.MAIN else Style2SubMode.SING)
        }
        binding.tabStyle2Letra.setOnClickListener {
            setSubMode(if (subMode == Style2SubMode.LYRICS) Style2SubMode.MAIN else Style2SubMode.LYRICS)
        }
        binding.btnStyle2BottomCola.setOnClickListener { setSubMode(Style2SubMode.QUEUE) }
        binding.btnStyle2QueueClose.setOnClickListener { setSubMode(Style2SubMode.MAIN) }
        binding.btnStyle2QueueClear.setOnClickListener { onClearUpcomingQueue() }

        val queuePullConfig = PullDownConfig(
            touchSlopMultiplier = 0.78f,
            verticalBiasRatio = 1.20f
        )
        binding.style2QueueOverlay.setPullDownConfig(queuePullConfig)
        binding.style2QueueOverlay.setCanStartPullPredicate { localX, localY ->
            subMode == Style2SubMode.QUEUE &&
                !isOptionsMenuVisible &&
                (
                    !binding.style2QueueOverlay.isTouchInsideDescendant(
                        binding.rvStyle2Queue,
                        localX,
                        localY
                    ) || !binding.rvStyle2Queue.canScrollVertically(-1)
                )
        }
        binding.style2QueueOverlay.setOnPullDownListener(object : TopDragHandleLayout.OnPullDownListener {
            override fun onPullProgress(offsetY: Float) {
                val overlay = binding.style2QueueOverlay
                overlay.animate().cancel()
                binding.style2MainStage.animate().cancel()
                overlay.translationY = offsetY
                val fadeDenominator = (overlay.height.toFloat() * 0.58f).coerceAtLeast(180f * density)
                val progress = (offsetY / fadeDenominator).coerceIn(0f, 1f)
                overlay.alpha = 1f - 0.22f * progress
                binding.style2MainStage.alpha = 0.16f + (1f - 0.16f) * progress
            }

            override fun onPullReleased(offsetY: Float, velocityY: Float) {
                val overlay = binding.style2QueueOverlay
                val heightPx = overlay.height.toFloat().coerceAtLeast(360f * density)
                val commit = PullDownGestureLogic.shouldCommitCollapse(
                    offsetY = offsetY,
                    velocityY = velocityY,
                    containerHeightPx = heightPx,
                    thresholdDp = 88f,
                    maxFraction = 0.22f,
                    velocityThreshold = 620f,
                    minVelocityDistanceDp = 24f,
                    density = density
                )
                overlay.animate().cancel()
                binding.style2MainStage.animate().cancel()
                if (commit) {
                    subMode = Style2SubMode.MAIN
                    onOverlayVisibilityChanged()
                    updateSegmentIndicator(Style2SubMode.MAIN, animate = true)
                    syncArtworkDisplayMode()
                    binding.style2MainStage.visibility = View.VISIBLE
                    binding.style2MainStage.animate()
                        .alpha(1f)
                        .setDuration(190L)
                        .setInterpolator(fluidInterpolator)
                        .start()
                    overlay.animate()
                        .translationY(heightPx)
                        .alpha(0f)
                        .setDuration(190L)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction {
                            if (subMode != Style2SubMode.QUEUE) {
                                overlay.visibility = View.GONE
                                overlay.translationY = 0f
                                overlay.alpha = 1f
                            }
                        }
                        .start()
                } else {
                    overlay.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(170L)
                        .setInterpolator(fluidInterpolator)
                        .start()
                    binding.style2MainStage.animate()
                        .alpha(0.16f)
                        .setDuration(170L)
                        .setInterpolator(fluidInterpolator)
                        .start()
                }
            }
        })

        binding.btnStyle2SingDone.setOnClickListener { setSubMode(Style2SubMode.MAIN) }
        binding.style2SingTapStage.setOnClickListener { setSubMode(Style2SubMode.MAIN) }
        binding.btnStyle2SingEarlier.setOnClickListener { onAdjustLyricsOffset(-500L) }
        binding.btnStyle2SingLater.setOnClickListener { onAdjustLyricsOffset(500L) }
        binding.tvStyle2SingSyncLabel.setOnClickListener { onResetLyricsOffset() }

        binding.btnStyle2LyricsEarlier.setOnClickListener { onAdjustLyricsOffset(-500L) }
        binding.btnStyle2LyricsLater.setOnClickListener { onAdjustLyricsOffset(500L) }
        binding.tvStyle2LyricsOffset.setOnClickListener { onResetLyricsOffset() }

        // Transport
        binding.btnStyle2PlayPause.setOnClickListener { onTogglePlayPause() }
        binding.btnStyle2Previous.setOnClickListener { onSkipPrevious() }
        binding.btnStyle2Next.setOnClickListener { onSkipNext() }
        binding.btnStyle2Rewind10.setOnClickListener { onSeekBy(-10_000L) }
        binding.btnStyle2Forward10.setOnClickListener { onSeekBy(10_000L) }
        binding.btnStyle2Shuffle.setOnClickListener { onToggleShuffle() }
        binding.btnStyle2Repeat.setOnClickListener { onCycleRepeat() }

        binding.btnStyle2Favorite.setOnClickListener { onToggleFavorite() }
        binding.btnStyle2Download.setOnClickListener {
            currentTrackRef?.let(onToggleDownloadTrack)
        }
        binding.btnStyle2Like.setOnClickListener { onToggleFavorite() }
        binding.btnStyle2Dislike.setOnClickListener { onDislikeCurrent() }
        binding.btnStyle2AddQueue.setOnClickListener {
            currentTrackRef?.let(onAddToQueue)
        }
        binding.tvStyle2Artist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }
        binding.tvStyle2SingArtist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }
        binding.tvStyle2QueueNowArtist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }

        // Scrubber
        binding.seekStyle2Progress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentDurationMs <= 0L) return
                val previewPos = ((progress / 1000.0) * currentDurationMs).toLong().coerceIn(0L, currentDurationMs)
                binding.tvStyle2Elapsed.text = VeyraTimeFormatter.formatElapsed(previewPos)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isScrubbingLocally = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val targetMs = if (currentDurationMs > 0L) {
                    (((seekBar?.progress ?: 0) / 1000.0) * currentDurationMs).toLong()
                        .coerceIn(0L, currentDurationMs)
                } else {
                    0L
                }
                isScrubbingLocally = false
                onSeekTo(targetMs)
            }
        })

        // (···) Glass Overflow Menu
        binding.btnStyle2More.setOnClickListener {
            setOptionsMenuVisible(!isOptionsMenuVisible)
        }
        binding.style2OptionsOverlay.setOnClickListener {
            setOptionsMenuVisible(false)
        }
        binding.rowStyle2MenuTimer.setOnClickListener {
            setOptionsMenuVisible(false)
            onOpenSleepTimer()
        }
        binding.rowStyle2MenuSpeed.setOnClickListener {
            setOptionsMenuVisible(false)
            onOpenAudioEffects(false)
        }
        binding.rowStyle2MenuEq.setOnClickListener {
            setOptionsMenuVisible(false)
            onOpenAudioEffects(true)
        }
        binding.rowStyle2MenuDownload.setOnClickListener {
            val track = currentTrackRef
            setOptionsMenuVisible(false)
            if (track != null) {
                onToggleDownloadTrack(track)
            }
        }
    }

    fun isOverlayOpen(): Boolean = isOptionsMenuVisible || subMode != Style2SubMode.MAIN

    fun handleBack(): Boolean {
        if (isOptionsMenuVisible) {
            setOptionsMenuVisible(false)
            return true
        }
        if (subMode != Style2SubMode.MAIN) {
            setSubMode(Style2SubMode.MAIN)
            return true
        }
        return false
    }

    fun resetSubModes() {
        setOptionsMenuVisible(false, animate = false)
        setSubMode(Style2SubMode.MAIN, animate = false)
    }

    fun setSubMode(target: Style2SubMode, animate: Boolean = true) {
        if (subMode == target && animate) return
        subMode = target
        onOverlayVisibilityChanged()

        val showMain = target == Style2SubMode.MAIN || target == Style2SubMode.QUEUE || target == Style2SubMode.SING
        val showLyrics = target == Style2SubMode.LYRICS
        val showQueue = target == Style2SubMode.QUEUE
        val showSing = target == Style2SubMode.SING

        // Fade main stage slightly behind glass overlays for crisp depth
        animateStage(
            view = binding.style2MainStage,
            visible = !showLyrics,
            targetAlpha = if (showQueue || showSing) 0.16f else 1f,
            animate = animate
        )
        animateOverlay(binding.style2LyricsStage, showLyrics, animate)
        animateOverlay(binding.style2QueueOverlay, showQueue, animate)
        animateOverlay(binding.style2SingOverlay, showSing, animate)

        updateSegmentIndicator(target, animate)
        syncArtworkDisplayMode()

        if (target == Style2SubMode.LYRICS || target == Style2SubMode.SING) {
            val trackId = currentTrackRef?.id
            if (trackId != null && (lastLyricsTrackId != trackId || latestLyricsState is LyricsLoadState.Idle)) {
                lastLyricsTrackId = trackId
                onLoadLyrics()
            }
            syncLiveLyricsWithPosition()
        }
    }

    fun setArtworkDisplayStyle(style: ArtworkDisplayStyle) {
        if (currentArtworkStyle == style) return
        currentArtworkStyle = style
        syncArtworkDisplayMode()
    }

    fun applyAmbientPalette(palette: ArtworkAmbientPalette) {
        latestAmbientPalette = palette
        val bR = Color.red(palette.ambientBottom)
        val bG = Color.green(palette.ambientBottom)
        val bB = Color.blue(palette.ambientBottom)
        val bottomOpaque = Color.argb(255, bR, bG, bB)
        binding.viewStyle2Artwork75Fade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(90, bR, bG, bB),
                Color.argb(215, bR, bG, bB),
                bottomOpaque
            )
        )
    }

    private fun syncArtworkDisplayMode() {
        when (currentArtworkStyle) {
            ArtworkDisplayStyle.PHOTO_AMBIENT -> {
                binding.style2Artwork75Stage.visibility = View.GONE
                binding.carouselStyle2Artwork.visibility = View.VISIBLE
            }
            ArtworkDisplayStyle.EXPANDED_75_FADE -> {
                binding.style2Artwork75Stage.visibility = View.VISIBLE
                binding.style2Artwork75Stage.alpha = when (subMode) {
                    Style2SubMode.MAIN -> 1f
                    Style2SubMode.LYRICS -> 0.14f
                    Style2SubMode.QUEUE, Style2SubMode.SING -> 0.18f
                }
                binding.carouselStyle2Artwork.visibility = View.INVISIBLE
            }
        }
    }

    private fun isInside70PercentTitleZone(localY: Float): Boolean {
        val playerHeight = binding.playerStyleTwoContainer.height
        val metaBottomInMain = binding.style2MetaRow.bottom.takeIf { it > 0 }?.toFloat()
        val scrubberTopInMain = binding.style2ScrubberSection.top.takeIf { it > 0 }?.toFloat()
        val percent70InMain = if (playerHeight > 0) {
            (playerHeight * 0.70f - binding.style2MainStage.top).coerceAtLeast(0f)
        } else {
            0f
        }
        var maxLimit = maxOf(metaBottomInMain ?: 0f, percent70InMain)
        if (scrubberTopInMain != null && scrubberTopInMain > 0f) {
            maxLimit = minOf(maxLimit, scrubberTopInMain)
        }
        return PullDownGestureLogic.isInsideUpperZone(
            localY = localY,
            containerHeightPx = binding.style2MainStage.height,
            maxFraction = 0.70f,
            explicitMaxYPx = maxLimit.takeIf { it > 0f }
        )
    }

    fun setOptionsMenuVisible(visible: Boolean, animate: Boolean = true) {
        if (isOptionsMenuVisible == visible && animate) return
        isOptionsMenuVisible = visible
        onOverlayVisibilityChanged()

        val overlay = binding.style2OptionsOverlay
        val card = binding.style2OptionsCard
        overlay.animate().cancel()
        card.animate().cancel()

        if (visible) {
            syncMenuDownloadAndTimerLabels()
            overlay.visibility = View.VISIBLE
            if (animate) {
                overlay.alpha = 0f
                card.scaleX = 0.90f
                card.scaleY = 0.90f
                card.translationY = -14f
                card.pivotX = card.width.toFloat().coerceAtLeast(200f)
                card.pivotY = 0f
                overlay.animate().alpha(1f).setDuration(170L).setInterpolator(fluidInterpolator).start()
                card.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(springInterpolator)
                    .start()
            } else {
                overlay.alpha = 1f
                card.scaleX = 1f
                card.scaleY = 1f
                card.translationY = 0f
            }
        } else if (overlay.visibility == View.VISIBLE) {
            if (animate) {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(150L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if (!isOptionsMenuVisible) overlay.visibility = View.GONE
                    }
                    .start()
            } else {
                overlay.visibility = View.GONE
            }
        }
    }

    private fun animateStage(view: View, visible: Boolean, targetAlpha: Float, animate: Boolean) {
        view.animate().cancel()
        if (visible) {
            if (view.visibility != View.VISIBLE) {
                view.alpha = 0f
                view.visibility = View.VISIBLE
            }
            if (animate) {
                view.animate()
                    .alpha(targetAlpha)
                    .setDuration(230L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                view.alpha = targetAlpha
            }
        } else if (view.visibility == View.VISIBLE) {
            if (animate) {
                view.animate()
                    .alpha(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if (subMode == Style2SubMode.LYRICS) view.visibility = View.GONE
                    }
                    .start()
            } else {
                view.visibility = View.GONE
            }
        }
    }

    private fun animateOverlay(view: View, visible: Boolean, animate: Boolean) {
        view.animate().cancel()
        if (visible) {
            if (view.visibility != View.VISIBLE) {
                view.alpha = 0f
                view.translationY = 26f
                view.visibility = View.VISIBLE
            }
            if (animate) {
                view.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                view.alpha = 1f
                view.translationY = 0f
            }
        } else if (view.visibility == View.VISIBLE) {
            if (animate) {
                view.animate()
                    .alpha(0f)
                    .translationY(18f)
                    .setDuration(170L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        view.visibility = View.GONE
                        view.alpha = 1f
                        view.translationY = 0f
                    }
                    .start()
            } else {
                view.visibility = View.GONE
                view.alpha = 1f
                view.translationY = 0f
            }
        }
    }

    private fun updateSegmentIndicator(mode: Style2SubMode, animate: Boolean) {
        val targetIndex = when (mode) {
            Style2SubMode.QUEUE -> 0
            Style2SubMode.SING -> 1
            Style2SubMode.LYRICS -> 2
            Style2SubMode.MAIN -> -1
        }
        val activeColor = 0xFFFFFFFF.toInt()
        val inactiveColor = 0xD6FFFFFF.toInt()
        binding.tabStyle2Cola.setTextColor(if (targetIndex == 0) activeColor else inactiveColor)
        binding.tabStyle2Cantar.setTextColor(if (targetIndex == 1) activeColor else inactiveColor)
        binding.tabStyle2Letra.setTextColor(if (targetIndex == 2) activeColor else inactiveColor)

        val indicator = binding.viewStyle2TabIndicator
        val capsule = binding.style2SegmentCapsule
        indicator.animate().cancel()

        if (targetIndex < 0) {
            if (animate && indicator.visibility == View.VISIBLE) {
                indicator.animate()
                    .alpha(0f)
                    .setDuration(160L)
                    .withEndAction {
                        if (subMode == Style2SubMode.MAIN) indicator.visibility = View.INVISIBLE
                    }
                    .start()
            } else {
                indicator.alpha = 0f
                indicator.visibility = View.INVISIBLE
            }
            return
        }

        val positionIndicator = Runnable {
            val innerWidth = (capsule.width - capsule.paddingLeft - capsule.paddingRight).coerceAtLeast(0)
            if (innerWidth <= 0) return@Runnable
            val tabWidth = innerWidth / 3f
            val lp = indicator.layoutParams
            if (lp.width != tabWidth.toInt()) {
                lp.width = tabWidth.toInt()
                indicator.layoutParams = lp
            }
            val destX = targetIndex * tabWidth
            if (indicator.visibility != View.VISIBLE) {
                indicator.translationX = destX
                indicator.alpha = 0f
                indicator.visibility = View.VISIBLE
            }
            if (animate) {
                indicator.animate()
                    .translationX(destX)
                    .alpha(1f)
                    .setDuration(260L)
                    .setInterpolator(springInterpolator)
                    .start()
            } else {
                indicator.translationX = destX
                indicator.alpha = 1f
            }
        }

        if (capsule.width > 0) {
            positionIndicator.run()
        } else {
            capsule.post(positionIndicator)
        }
    }

    fun render(
        state: PlayerUiState,
        palette: VeyraResolvedColors,
        downloadingIds: Set<String>,
        sleepTimerMinutes: Int?,
        deferHeavyWork: Boolean = false,
        downloadProgress: Map<String, Float> = emptyMap()
    ) {
        latestState = state
        latestPalette = palette
        latestDownloadingIds = downloadingIds
        latestDownloadProgress = downloadProgress
        latestSleepTimerMinutes = sleepTimerMinutes

        val track = state.currentTrack
        currentTrackRef = track

        val durationMs = state.playback.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L
        currentDurationMs = durationMs
        val positionMs = state.playback.positionMs.coerceAtMost(durationMs.coerceAtLeast(0L))

        val loading = state.showMorphingLoader
        binding.style2LoaderOverlay.visibility = if (loading) View.VISIBLE else View.GONE
        binding.style2MorphingLoader.setLoading(loading)
        binding.style2MorphingLoader.setAccentColor(palette.accent)
        binding.style2LyricsLoader.setAccentColor(palette.accent)

        binding.btnStyle2PlayPause.setPlaying(state.playback.isPlaying)
        binding.style2MiniEqView.setPlaying(state.playback.isPlaying)

        // Progress & Timestamps
        binding.seekStyle2Progress.progressTintList = ColorStateList.valueOf(Color.WHITE)
        if (!isScrubbingLocally) {
            binding.seekStyle2Progress.progress = if (durationMs > 0L) {
                ((positionMs.toDouble() / durationMs.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
            } else {
                0
            }
            binding.tvStyle2Elapsed.text = VeyraTimeFormatter.formatElapsed(positionMs)
        }
        binding.tvStyle2Duration.text = VeyraTimeFormatter.formatElapsed(durationMs)

        // Shuffle & Repeat tints
        binding.btnStyle2Shuffle.imageTintList = ColorStateList.valueOf(
            if (state.playback.shuffleEnabled) Color.WHITE else 0x88FFFFFF.toInt()
        )
        binding.btnStyle2Repeat.setImageResource(
            if (state.playback.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one
            else R.drawable.ic_repeat
        )
        binding.btnStyle2Repeat.imageTintList = ColorStateList.valueOf(
            if (state.playback.repeatMode != Player.REPEAT_MODE_OFF) Color.WHITE else 0x88FFFFFF.toInt()
        )

        binding.carouselStyle2Artwork.reduceAnimations = state.theme.reduceAnimations
        val prevTrack = state.previousTrack
        val nextTrack = state.nextTrack
        if (!deferHeavyWork) {
            binding.carouselStyle2Artwork.bindTracks(
                previousArtworkUri = prevTrack?.parsedArtworkUri(),
                previousKey = prevTrack?.let { "${it.id}_${it.artworkUri.orEmpty()}" },
                currentArtworkUri = track?.parsedArtworkUri(),
                currentKey = track?.let { "${it.id}_${it.artworkUri.orEmpty()}" },
                nextArtworkUri = nextTrack?.parsedArtworkUri(),
                nextKey = nextTrack?.let { "${it.id}_${it.artworkUri.orEmpty()}" },
                hasPrevious = prevTrack != null,
                hasNext = nextTrack != null
            )
        }

        if (track != null) {
            if (binding.tvStyle2Title.text?.toString() != track.title) {
                binding.tvStyle2Title.text = track.title
            }
            if (binding.tvStyle2Artist.text?.toString() != track.artist) {
                binding.tvStyle2Artist.text = track.artist
            }
            if (binding.tvStyle2SingTitle.text?.toString() != track.title) {
                binding.tvStyle2SingTitle.text = track.title
            }
            if (binding.tvStyle2SingArtist.text?.toString() != track.artist) {
                binding.tvStyle2SingArtist.text = track.artist
            }
            if (binding.tvStyle2QueueNowTitle.text?.toString() != track.title) {
                binding.tvStyle2QueueNowTitle.text = track.title
            }
            binding.tvStyle2QueueNowTitle.setTextColor(palette.accent)
            if (binding.tvStyle2QueueNowArtist.text?.toString() != track.artist) {
                binding.tvStyle2QueueNowArtist.text = track.artist
            }

            binding.tvStyle2AudioSpec.text = formatStyle2AudioSpec(track)

            binding.btnStyle2Favorite.isEnabled = true
            binding.btnStyle2Favorite.setImageResource(
                if (track.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
            )
            binding.btnStyle2Favorite.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else Color.WHITE
            )
            binding.btnStyle2Like.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else 0xBDFFFFFF.toInt()
            )
            renderInlineDownloadButton(track, palette.accent)

            val artKey = track.artworkUri ?: "__placeholder__"
            if (!deferHeavyWork && lastArtworkKey != artKey) {
                lastArtworkKey = artKey
                val artUri = track.parsedArtworkUri()
                binding.ivStyle2Artwork75.load(artUri) {
                    crossfade(220)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivStyle2SingArt.load(artUri) {
                    crossfade(180)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }
            if (!deferHeavyWork && lastQueueNowArtKey != artKey) {
                lastQueueNowArtKey = artKey
                binding.ivStyle2QueueNowArt.load(track.parsedArtworkUri()) {
                    size(128, 128)
                    crossfade(180)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }

            if ((subMode == Style2SubMode.LYRICS || subMode == Style2SubMode.SING) &&
                lastLyricsTrackId != track.id
            ) {
                lastLyricsTrackId = track.id
                lastActiveLyricIndex = -1
                onLoadLyrics()
            }
        } else {
            binding.tvStyle2Title.text = context.getString(R.string.empty_track_title)
            binding.tvStyle2Artist.text = context.getString(R.string.empty_track_artist)
            binding.tvStyle2AudioSpec.text = "AUDIO"
            binding.btnStyle2Favorite.isEnabled = false
            binding.btnStyle2Favorite.setImageResource(R.drawable.ic_heart_outline)
            binding.btnStyle2Favorite.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.btnStyle2Like.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            renderInlineDownloadButton(null, palette.accent)
            if (lastArtworkKey != "__empty__") {
                lastArtworkKey = "__empty__"
                binding.ivStyle2Artwork75.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivStyle2SingArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
        }

        // Update upcoming queue rows (strictly tracks following current track, memoized across 200ms ticks)
        val baseQueue = state.activeQueueTracks.ifEmpty { state.filteredTracks }
        val currentIdx = state.currentQueueIndex.takeIf { it in baseQueue.indices }
            ?: baseQueue.indexOfFirst { it.id == track?.id }
        val trackId = track?.id
        if (!deferHeavyWork && (
                lastSubmittedQueueSource !== baseQueue ||
                    lastSubmittedQueueIdx != currentIdx ||
                    lastSubmittedQueueTrackId != trackId
            )
        ) {
            lastSubmittedQueueSource = baseQueue
            lastSubmittedQueueIdx = currentIdx
            lastSubmittedQueueTrackId = trackId
            val upcomingRows = if (currentIdx >= 0 && currentIdx + 1 < baseQueue.size) {
                (currentIdx + 1 until baseQueue.size).map { idx ->
                    Style2QueueRow(originalIndex = idx, track = baseQueue[idx])
                }
            } else if (currentIdx < 0 && baseQueue.isNotEmpty()) {
                baseQueue.mapIndexed { idx, item -> Style2QueueRow(originalIndex = idx, track = item) }
            } else {
                emptyList()
            }
            queueAdapter.submitList(upcomingRows)
            binding.tvStyle2QueueEmpty.visibility = if (upcomingRows.isEmpty()) View.VISIBLE else View.GONE
        }

        if (isOptionsMenuVisible) {
            syncMenuDownloadAndTimerLabels()
        }

        if (subMode == Style2SubMode.LYRICS || subMode == Style2SubMode.SING) {
            syncLiveLyricsWithPosition()
        }
    }

    fun renderLyrics(lyricsState: LyricsLoadState) {
        latestLyricsState = lyricsState
        lastActiveLyricIndex = -1

        when (lyricsState) {
            LyricsLoadState.Idle -> {
                binding.style2LyricsLoader.visibility = View.GONE
                binding.style2LyricsLoader.setLoading(false)
                binding.rvStyle2Lyrics.visibility = View.GONE
                binding.scrollStyle2LyricsPlain.visibility = View.GONE
                binding.tvStyle2LyricsEmpty.visibility = View.GONE
            }
            LyricsLoadState.Loading -> {
                binding.style2LyricsLoader.visibility = View.VISIBLE
                binding.style2LyricsLoader.setLoading(true)
                binding.rvStyle2Lyrics.visibility = View.GONE
                binding.scrollStyle2LyricsPlain.visibility = View.GONE
                binding.tvStyle2LyricsEmpty.visibility = View.GONE
                binding.tvStyle2SingActiveLine.text = context.getString(R.string.lyrics_loading)
            }
            is LyricsLoadState.Loaded -> {
                binding.style2LyricsLoader.visibility = View.GONE
                binding.style2LyricsLoader.setLoading(false)
                binding.tvStyle2LyricsEmpty.visibility = View.GONE
                val synced = lyricsState.lyrics.syncedLines
                if (synced.isNotEmpty()) {
                    binding.rvStyle2Lyrics.visibility = View.VISIBLE
                    binding.scrollStyle2LyricsPlain.visibility = View.GONE
                    lyricsAdapter.submitList(synced)
                    syncLiveLyricsWithPosition()
                } else {
                    binding.rvStyle2Lyrics.visibility = View.GONE
                    binding.scrollStyle2LyricsPlain.visibility = View.VISIBLE
                    val plain = lyricsState.lyrics.plainLyrics.orEmpty()
                    binding.tvStyle2LyricsPlain.text = plain
                    binding.scrollStyle2LyricsPlain.scrollTo(0, 0)
                    val firstLine = plain.lineSequence().firstOrNull { it.isNotBlank() }
                        ?: currentTrackRef?.title.orEmpty()
                    binding.tvStyle2SingActiveLine.text = firstLine
                }
            }
            is LyricsLoadState.Empty -> {
                binding.style2LyricsLoader.visibility = View.GONE
                binding.style2LyricsLoader.setLoading(false)
                binding.rvStyle2Lyrics.visibility = View.GONE
                binding.scrollStyle2LyricsPlain.visibility = View.GONE
                binding.tvStyle2LyricsEmpty.visibility = View.VISIBLE
                binding.tvStyle2LyricsEmpty.text = lyricsState.reason
                binding.tvStyle2SingActiveLine.text = lyricsState.reason
            }
        }
    }

    fun renderLyricsOffset(offsetMs: Long) {
        latestLyricsOffsetMs = offsetMs
        val offsetText = formatOffsetSeconds(offsetMs)
        binding.tvStyle2LyricsOffset.text = offsetText
        binding.tvStyle2SingSyncLabel.text = if (offsetMs == 0L) {
            context.getString(R.string.style2_sing_synced)
        } else {
            offsetText
        }
        syncLiveLyricsWithPosition()
    }

    private fun syncLiveLyricsWithPosition() {
        val loaded = latestLyricsState as? LyricsLoadState.Loaded ?: return
        val lines = loaded.lyrics.syncedLines
        if (lines.isEmpty()) return

        val posMs = latestState?.playback?.positionMs ?: 0L
        val effectivePos = (posMs + latestLyricsOffsetMs).coerceAtLeast(0L)
        val activeIdx = findActiveLyricIndex(lines, effectivePos)

        lyricsAdapter.setActiveLine(activeIdx, Color.WHITE)

        val displayLine = lines.getOrNull(activeIdx)?.text
            ?: lines.firstOrNull()?.text
            ?: currentTrackRef?.title.orEmpty()
        if (binding.tvStyle2SingActiveLine.text?.toString() != displayLine) {
            binding.tvStyle2SingActiveLine.animate().cancel()
            binding.tvStyle2SingActiveLine.alpha = 0.35f
            binding.tvStyle2SingActiveLine.text = displayLine
            binding.tvStyle2SingActiveLine.animate()
                .alpha(1f)
                .setDuration(190L)
                .setInterpolator(fluidInterpolator)
                .start()
        }

        if (activeIdx >= 0 && activeIdx != lastActiveLyricIndex) {
            lastActiveLyricIndex = activeIdx
            if (subMode == Style2SubMode.LYRICS &&
                binding.rvStyle2Lyrics.scrollState == RecyclerView.SCROLL_STATE_IDLE
            ) {
                val targetOffset = (binding.rvStyle2Lyrics.height / 3).coerceAtLeast(0)
                lyricsLayoutManager.scrollToPositionWithOffset(activeIdx, targetOffset)
            }
        }
    }

    private fun renderInlineDownloadButton(track: Track?, accent: Int) {
        if (track == null) {
            binding.btnStyle2Download.isEnabled = false
            binding.btnStyle2Download.setImageResource(R.drawable.ic_download)
            binding.btnStyle2Download.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.thinStyle2DownloadProgress.visibility = View.GONE
            return
        }
        binding.btnStyle2Download.isEnabled = true
        val progress = latestDownloadProgress[track.id]
        val isDownloading = track.id in latestDownloadingIds || progress != null
        when {
            track.sourceType == AudioSourceType.LOCAL -> {
                binding.btnStyle2Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle2Download.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                binding.thinStyle2DownloadProgress.visibility = View.GONE
            }
            isDownloading -> {
                val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                binding.btnStyle2Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle2Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle2DownloadProgress.visibility = View.VISIBLE
                binding.thinStyle2DownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = accent)
                binding.thinStyle2DownloadProgress.setProgress(fraction)
            }
            track.isCachedOffline -> {
                binding.btnStyle2Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle2Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle2DownloadProgress.visibility = View.GONE
            }
            else -> {
                binding.btnStyle2Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle2Download.imageTintList = ColorStateList.valueOf(Color.WHITE)
                binding.thinStyle2DownloadProgress.visibility = View.GONE
            }
        }
    }

    private fun syncMenuDownloadAndTimerLabels() {
        val track = currentTrackRef
        val accent = latestPalette?.accent ?: 0xFFA32D44.toInt()
        val timerMin = latestSleepTimerMinutes
        binding.tvStyle2MenuTimerSub.text = if (timerMin != null && timerMin > 0) {
            "${timerMin}m"
        } else {
            ""
        }

        if (track == null) {
            binding.rowStyle2MenuDownload.isEnabled = false
            binding.tvStyle2MenuDownloadLabel.text = context.getString(R.string.style2_menu_download_track)
            binding.ivStyle2MenuDownloadIcon.setImageResource(R.drawable.ic_download)
            binding.ivStyle2MenuDownloadIcon.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.thinStyle2MenuDownloadProgress.visibility = View.GONE
            return
        }

        binding.rowStyle2MenuDownload.isEnabled = true
        val progress = latestDownloadProgress[track.id]
        val isDownloading = track.id in latestDownloadingIds || progress != null
        when {
            track.sourceType == AudioSourceType.LOCAL -> {
                binding.tvStyle2MenuDownloadLabel.text = context.getString(R.string.style2_menu_local_available)
                binding.ivStyle2MenuDownloadIcon.setImageResource(R.drawable.ic_check)
                binding.ivStyle2MenuDownloadIcon.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                binding.thinStyle2MenuDownloadProgress.visibility = View.GONE
            }
            isDownloading -> {
                val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                val pct = (fraction * 100f).toInt().coerceIn(0, 99)
                binding.tvStyle2MenuDownloadLabel.text = context.getString(R.string.style5_menu_download_progress_fmt, pct)
                binding.ivStyle2MenuDownloadIcon.setImageResource(R.drawable.ic_download)
                binding.ivStyle2MenuDownloadIcon.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle2MenuDownloadProgress.visibility = View.VISIBLE
                binding.thinStyle2MenuDownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = accent)
                binding.thinStyle2MenuDownloadProgress.setProgress(fraction)
            }
            track.isCachedOffline -> {
                binding.tvStyle2MenuDownloadLabel.text = context.getString(R.string.style2_menu_downloaded_remove)
                binding.ivStyle2MenuDownloadIcon.setImageResource(R.drawable.ic_check)
                binding.ivStyle2MenuDownloadIcon.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle2MenuDownloadProgress.visibility = View.GONE
            }
            else -> {
                binding.tvStyle2MenuDownloadLabel.text = context.getString(R.string.style2_menu_download_track)
                binding.ivStyle2MenuDownloadIcon.setImageResource(R.drawable.ic_download)
                binding.ivStyle2MenuDownloadIcon.imageTintList = ColorStateList.valueOf(Color.WHITE)
                binding.thinStyle2MenuDownloadProgress.visibility = View.GONE
            }
        }
    }

    companion object {
        internal fun findActiveLyricIndex(
            lines: List<SyncedLyricLine>,
            effectivePositionMs: Long
        ): Int {
            if (lines.isEmpty()) return -1
            var active = -1
            for (i in lines.indices) {
                if (lines[i].timeMs <= effectivePositionMs) {
                    active = i
                } else {
                    break
                }
            }
            return active
        }

        internal fun formatOffsetSeconds(offsetMs: Long): String {
            if (offsetMs == 0L) return "0.0s"
            val sec = abs(offsetMs) / 1000.0
            val sign = if (offsetMs > 0L) "+" else "-"
            return String.format(java.util.Locale.US, "%s%.1fs", sign, sec)
        }

        internal fun formatStyle2AudioSpec(track: Track): String {
            val codecLabel = track.codec.uppercase().ifBlank { "AUDIO" }
            val kbps = track.bitrateKbps ?: 0
            val bitrateLabel = if (kbps > 0) "$kbps kbps" else ""
            return listOf(codecLabel, bitrateLabel)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        }
    }
}
