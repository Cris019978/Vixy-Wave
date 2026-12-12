package com.example.ui.player

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.databinding.BottomSheetAudioDevicesBinding
import com.example.databinding.BottomSheetStyle3OptionsBinding
import com.example.databinding.LayoutPlayerStyle3Binding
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
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Full-Player Style 3 ("Cápsula", Video 1 behavior):
 * - Top pill toggle [Canción | Visual] smoothly morphing the swipeable artwork between 1:1 and 16:9.
 * - Real Android AudioManager output devices inspector sheet on top-right.
 * - Swipeable album cover carousel (Video 2 horizontal peeking covers + spring snap).
 * - Thick capsule progress bar with vertical pill thumb.
 * - Wide light-tinted hero Play/Pause pill ("Reproducir" / "Pausar") that morphs into
 *   a scalloped MorphingLoaderView while resolving/buffering.
 * - 5-button bottom dock (Queue sheet, live ticking Sleep Timer badge, Shuffle, Synced Lyrics
 *   with floating mini track bar, and Repeat).
 */
class PlayerStyle3Controller(
    private val binding: LayoutPlayerStyle3Binding,
    private val onCollapsePlayer: () -> Unit,
    private val pullDownListener: TopDragHandleLayout.OnPullDownListener,
    private val onTogglePlayPause: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onSkipNext: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onToggleShuffle: () -> Unit,
    private val onCycleRepeat: () -> Unit,
    private val onToggleFavorite: () -> Unit,
    private val onPlayQueueIndex: (Int) -> Unit,
    private val onMoveQueueUp: (Int) -> Unit,
    private val onRemoveQueueAt: (Int) -> Unit,
    private val onClearUpcomingQueue: () -> Unit,
    private val onLoadLyrics: () -> Unit,
    private val onOpenSleepTimer: () -> Unit,
    private val onCancelSleepTimer: () -> Unit,
    private val onOpenAudioEffects: (startOnEqualizer: Boolean) -> Unit,
    private val onToggleDownloadTrack: (Track) -> Unit,
    private val onAddToPlaylist: (Track) -> Unit,
    private val onStartSimilarWave: () -> Unit,
    private val onOverlayVisibilityChanged: () -> Unit,
    private val onOpenSongInfo: () -> Unit,
    private val onOpenArtistProfile: (Track) -> Unit
) {

    private val context = binding.root.context
    private val density = context.resources.displayMetrics.density
    private val fluidInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val springInterpolator = OvershootInterpolator(1.05f)

    var isVisualMode: Boolean = false
        private set

    var isLyricsOpen: Boolean = false
        private set

    var isQueueOpen: Boolean = false
        private set

    private var isScrubbingLocally = false
    private var currentDurationMs: Long = 0L
    private var currentTrackRef: Track? = null
    private var latestState: PlayerUiState? = null
    private var latestPalette: VeyraResolvedColors? = null
    private var latestLyricsState: LyricsLoadState = LyricsLoadState.Idle
    private var latestDownloadingIds: Set<String> = emptySet()
    private var latestDownloadProgress: Map<String, Float> = emptyMap()
    private var latestTimerSeconds: Int? = null
    private var activeOptionsSheetUpdater: (() -> Unit)? = null
    private var currentArtworkStyle: ArtworkDisplayStyle = ArtworkDisplayStyle.PHOTO_AMBIENT
    private var latestAmbientPalette: ArtworkAmbientPalette = ArtworkColorExtractor.DEFAULT_PALETTE

    private var lastArtworkKey: String? = null
    private var lastLyricsTrackId: String? = null
    private var lastActiveLyricIndex: Int = -1
    private var lastSubmittedQueueSource: List<Track>? = null
    private var lastSubmittedQueueIdx: Int = Int.MIN_VALUE
    private var lastSubmittedQueueTrackId: String? = null
    private var lastRenderedTrackId: String? = null

    private val queueAdapter = Style2QueueAdapter(
        onPlayItem = { row ->
            onPlayQueueIndex(row.originalIndex)
            setQueueOpen(false)
        },
        onMoveUpItem = { row -> onMoveQueueUp(row.originalIndex) },
        onRemoveItem = { row -> onRemoveQueueAt(row.originalIndex) }
    )

    private val lyricsAdapter = Style2LyricsAdapter { line ->
        onSeekTo(line.timeMs.coerceAtLeast(0L))
    }
    private val lyricsLayoutManager = LinearLayoutManager(context)

    init {
        binding.carouselStyle3Artwork.setCornerRadiusDp(16f)
        binding.carouselStyle3Artwork.onSwipeTrackListener = { toNext ->
            if (toNext) onSkipNext() else onSkipPrevious()
        }
        setupRecyclerViews()
        setupListeners()
        updateTopModePill(visual = false, animate = false)
        syncArtworkDisplayMode()
    }

    fun applyEdgeToEdgeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        val pad16 = (16f * density).toInt()
        val pad18 = (18f * density).toInt()
        val padTop = (8f * density).toInt()
        val padBottom = (12f * density).toInt()

        binding.style3TopBar.updatePadding(
            left = pad16 + left,
            top = padTop + top,
            right = pad16 + right
        )
        binding.style3MainStage.updatePadding(
            left = pad18 + left,
            right = pad18 + right,
            bottom = padBottom + bottom
        )
        binding.style3QueueOverlay.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            leftMargin = (14f * density).toInt() + left
            rightMargin = (14f * density).toInt() + right
            bottomMargin = (10f * density).toInt() + bottom
        }
    }

    private fun setupRecyclerViews() {
        binding.rvStyle3Queue.layoutManager = LinearLayoutManager(context)
        binding.rvStyle3Queue.adapter = queueAdapter
        binding.rvStyle3Lyrics.layoutManager = lyricsLayoutManager
        binding.rvStyle3Lyrics.adapter = lyricsAdapter
    }

    private fun setupListeners() {
        val intentionalPullConfig = PullDownConfig(
            touchSlopMultiplier = 2.35f,
            verticalBiasRatio = 1.75f
        )
        binding.style3TopBar.setPullDownConfig(intentionalPullConfig)
        binding.style3TopBar.setCanStartPullPredicate { _, _ -> !isOverlayOpen() }
        binding.style3TopBar.setOnPullDownListener(pullDownListener)

        binding.style3MainStage.setPullDownConfig(intentionalPullConfig)
        binding.style3MainStage.setCanStartPullPredicate { _, localY ->
            !isOverlayOpen() && isInsideUpperPullZone(localY)
        }
        binding.style3MainStage.setOnPullDownListener(pullDownListener)

        val seekExclusionPadPx = (18f * density).toInt()
        binding.style3MainStage.setSwipeUpConfig(SwipeUpConfig())
        binding.style3MainStage.setCanStartSwipeUpPredicate { localX, localY ->
            !isOverlayOpen() &&
                !binding.style3MainStage.isTouchInsideDescendant(
                    binding.seekStyle3Progress,
                    localX,
                    localY,
                    seekExclusionPadPx
                )
        }
        binding.style3MainStage.setOnSwipeUpListener(object : SwipeUpTouchController.OnSwipeUpListener {
            override fun onSwipeUpProgress(upwardOffsetY: Float) {
                binding.style3MainStage.animate().cancel()
                binding.style3MainStage.translationY = -(upwardOffsetY * 0.14f).coerceAtMost(24f * density)
            }

            override fun onSwipeUpReleased(upwardOffsetY: Float, velocityY: Float) {
                binding.style3MainStage.animate()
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

        binding.btnStyle3Collapse.setOnClickListener { onCollapsePlayer() }
        binding.tabStyle3Song.setOnClickListener { setVisualMode(false) }
        binding.tabStyle3Visual.setOnClickListener { setVisualMode(true) }
        binding.btnStyle3VisualExpand.setOnClickListener { setVisualMode(!isVisualMode) }
        binding.btnStyle3Devices.setOnClickListener { showAudioOutputDevicesSheet() }

        binding.btnStyle3Download.setOnClickListener {
            currentTrackRef?.let(onToggleDownloadTrack)
        }
        binding.btnStyle3Share.setOnClickListener {
            currentTrackRef?.let(::shareTrack)
        }
        binding.btnStyle3Favorite.setOnClickListener { onToggleFavorite() }
        binding.tvStyle3Artist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }
        binding.tvStyle3LyricsArtist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }

        binding.btnStyle3PlayPausePill.setOnClickListener { onTogglePlayPause() }
        binding.btnStyle3Previous.setOnClickListener { onSkipPrevious() }
        binding.btnStyle3Next.setOnClickListener { onSkipNext() }

        binding.btnStyle3Queue.setOnClickListener { setQueueOpen(!isQueueOpen) }
        binding.btnStyle3QueueClose.setOnClickListener { setQueueOpen(false) }
        binding.btnStyle3QueueClear.setOnClickListener { onClearUpcomingQueue() }
        binding.btnStyle3QueueTimer.setOnClickListener {
            handleSleepTimerButtonClick()
        }

        val queuePullConfig = PullDownConfig(
            touchSlopMultiplier = 0.78f,
            verticalBiasRatio = 1.20f
        )
        binding.style3QueueOverlay.setPullDownConfig(queuePullConfig)
        binding.style3QueueOverlay.setCanStartPullPredicate { localX, localY ->
            isQueueOpen && (
                !binding.style3QueueOverlay.isTouchInsideDescendant(
                    binding.rvStyle3Queue,
                    localX,
                    localY
                ) || !binding.rvStyle3Queue.canScrollVertically(-1)
            )
        }
        binding.style3QueueOverlay.setOnPullDownListener(object : TopDragHandleLayout.OnPullDownListener {
            override fun onPullProgress(offsetY: Float) {
                val overlay = binding.style3QueueOverlay
                overlay.animate().cancel()
                overlay.translationY = offsetY
                val fadeDenominator = (overlay.height.toFloat() * 0.58f).coerceAtLeast(180f * density)
                val progress = (offsetY / fadeDenominator).coerceIn(0f, 1f)
                overlay.alpha = 1f - 0.22f * progress
            }

            override fun onPullReleased(offsetY: Float, velocityY: Float) {
                val overlay = binding.style3QueueOverlay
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
                if (commit) {
                    isQueueOpen = false
                    onOverlayVisibilityChanged()
                    syncArtworkDisplayMode()
                    overlay.animate()
                        .translationY(heightPx)
                        .alpha(0f)
                        .setDuration(if (reduceAnimations()) 40L else 190L)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction {
                            if (!isQueueOpen) {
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
                        .setDuration(if (reduceAnimations()) 40L else 170L)
                        .setInterpolator(fluidInterpolator)
                        .start()
                }
            }
        })

        binding.btnStyle3Timer.setOnClickListener { handleSleepTimerButtonClick() }
        binding.btnStyle3Shuffle.setOnClickListener { onToggleShuffle() }
        binding.btnStyle3Lyrics.setOnClickListener { setLyricsOpen(!isLyricsOpen) }
        binding.btnStyle3LyricsExit.setOnClickListener { setLyricsOpen(false) }
        binding.btnStyle3LyricsMore.setOnClickListener { showStyle3OptionsSheet() }
        binding.btnStyle3More.setOnClickListener { showStyle3OptionsSheet() }
        binding.btnStyle3Repeat.setOnClickListener { onCycleRepeat() }

        binding.seekStyle3Progress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentDurationMs <= 0L) return
                val previewPos = ((progress / 1000.0) * currentDurationMs).toLong().coerceIn(0L, currentDurationMs)
                binding.tvStyle3Elapsed.text = VeyraTimeFormatter.formatElapsed(previewPos)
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
    }

    private fun handleSleepTimerButtonClick() {
        val activeSeconds = latestTimerSeconds
        if (activeSeconds != null && activeSeconds > 0) {
            val formatted = formatTimerCountdown(activeSeconds)
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.sleep_timer_dialog_title)
                .setMessage(context.getString(R.string.style3_timer_remaining_fmt, formatted))
                .setNegativeButton(R.string.song_info_close, null)
                .setPositiveButton(R.string.style3_timer_cancel_cta) { _, _ ->
                    onCancelSleepTimer()
                }
                .show()
        } else {
            onOpenSleepTimer()
        }
    }

    fun isOverlayOpen(): Boolean = isQueueOpen || isLyricsOpen

    fun handleBack(): Boolean {
        if (isQueueOpen) {
            setQueueOpen(false)
            return true
        }
        if (isLyricsOpen) {
            setLyricsOpen(false)
            return true
        }
        return false
    }

    fun resetSubModes() {
        setQueueOpen(false, animate = false)
        setLyricsOpen(false, animate = false)
    }

    fun setVisualMode(visual: Boolean, animate: Boolean = true) {
        if (isVisualMode == visual && animate) return
        isVisualMode = visual
        updateTopModePill(visual, animate = animate && !reduceAnimations())

        if (isLyricsOpen) {
            setLyricsOpen(false, animate = animate)
        }

        val shouldAnimate = animate && !reduceAnimations()
        if (shouldAnimate) {
            val transition = TransitionSet().apply {
                ordering = TransitionSet.ORDERING_TOGETHER
                addTransition(ChangeBounds())
                addTransition(Fade())
                duration = 280L
                interpolator = fluidInterpolator
            }
            TransitionManager.beginDelayedTransition(binding.style3ArtworkStage, transition)
        }

        val lp = binding.carouselStyle3Artwork.layoutParams as? ConstraintLayout.LayoutParams
        if (lp != null) {
            if (visual) {
                lp.dimensionRatio = "16:9"
                lp.matchConstraintMaxHeight = (220f * density).toInt()
                lp.matchConstraintMaxWidth = (420f * density).toInt()
                lp.marginStart = 0
                lp.marginEnd = 0
            } else {
                lp.dimensionRatio = "1:1"
                lp.matchConstraintMaxHeight = (336f * density).toInt()
                lp.matchConstraintMaxWidth = (336f * density).toInt()
                val margin = (6f * density).toInt()
                lp.marginStart = margin
                lp.marginEnd = margin
            }
            binding.carouselStyle3Artwork.layoutParams = lp
        }
        binding.carouselStyle3Artwork.setCornerRadiusDp(if (visual) 18f else 16f)
        binding.style3VisualBadges.visibility = if (visual) View.VISIBLE else View.GONE
    }

    private fun updateTopModePill(visual: Boolean, animate: Boolean) {
        binding.tabStyle3Song.imageTintList = ColorStateList.valueOf(
            if (!visual) Color.BLACK else 0xD6FFFFFF.toInt()
        )
        binding.tabStyle3Visual.imageTintList = ColorStateList.valueOf(
            if (visual) Color.BLACK else 0xD6FFFFFF.toInt()
        )

        val capsule = binding.style3ModeCapsule
        val thumb = binding.viewStyle3ModeThumb
        thumb.animate().cancel()

        val positionThumb = Runnable {
            val innerW = (capsule.width - capsule.paddingLeft - capsule.paddingRight).coerceAtLeast(0)
            if (innerW <= 0) return@Runnable
            val tabW = innerW / 2f
            val lp = thumb.layoutParams
            if (lp.width != tabW.toInt()) {
                lp.width = tabW.toInt()
                thumb.layoutParams = lp
            }
            val destX = if (visual) tabW else 0f
            if (animate) {
                thumb.animate()
                    .translationX(destX)
                    .setDuration(250L)
                    .setInterpolator(springInterpolator)
                    .start()
            } else {
                thumb.translationX = destX
            }
        }
        if (capsule.width > 0) {
            positionThumb.run()
        } else {
            capsule.post(positionThumb)
        }
    }

    fun setLyricsOpen(open: Boolean, animate: Boolean = true) {
        if (isLyricsOpen == open && animate) return
        isLyricsOpen = open
        onOverlayVisibilityChanged()

        val shouldAnimate = animate && !reduceAnimations()
        val lyricsStage = binding.style3LyricsStage
        val artworkStage = binding.style3ArtworkStage
        val metaRow = binding.style3MetaRow

        lyricsStage.animate().cancel()
        artworkStage.animate().cancel()
        metaRow.animate().cancel()

        if (open) {
            if (lyricsStage.visibility != View.VISIBLE) {
                lyricsStage.alpha = 0f
                lyricsStage.translationY = 18f * density
                lyricsStage.visibility = View.VISIBLE
            }
            if (shouldAnimate) {
                artworkStage.animate().alpha(0f).setDuration(170L).withEndAction {
                    if (isLyricsOpen) artworkStage.visibility = View.INVISIBLE
                }.start()
                metaRow.animate().alpha(0f).setDuration(150L).withEndAction {
                    if (isLyricsOpen) metaRow.visibility = View.INVISIBLE
                }.start()
                lyricsStage.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                artworkStage.visibility = View.INVISIBLE
                metaRow.visibility = View.INVISIBLE
                lyricsStage.alpha = 1f
                lyricsStage.translationY = 0f
            }

            val trackId = currentTrackRef?.id
            if (trackId != null && (lastLyricsTrackId != trackId || latestLyricsState is LyricsLoadState.Idle)) {
                lastLyricsTrackId = trackId
                onLoadLyrics()
            }
            syncLiveLyricsWithPosition()
        } else {
            artworkStage.visibility = View.VISIBLE
            metaRow.visibility = View.VISIBLE
            if (shouldAnimate) {
                artworkStage.animate().alpha(1f).setDuration(220L).setInterpolator(fluidInterpolator).start()
                metaRow.animate().alpha(1f).setDuration(220L).setInterpolator(fluidInterpolator).start()
                if (lyricsStage.visibility == View.VISIBLE) {
                    lyricsStage.animate()
                        .alpha(0f)
                        .translationY(14f * density)
                        .setDuration(160L)
                        .withEndAction {
                            if (!isLyricsOpen) lyricsStage.visibility = View.GONE
                        }
                        .start()
                }
            } else {
                artworkStage.alpha = 1f
                metaRow.alpha = 1f
                lyricsStage.visibility = View.GONE
            }
        }
        syncLyricsButtonHighlight()
        syncArtworkDisplayMode()
    }

    fun setQueueOpen(open: Boolean, animate: Boolean = true) {
        if (isQueueOpen == open && animate) return
        isQueueOpen = open
        onOverlayVisibilityChanged()
        syncArtworkDisplayMode()

        val overlay = binding.style3QueueOverlay
        val shouldAnimate = animate && !reduceAnimations()
        overlay.animate().cancel()
        if (open) {
            overlay.visibility = View.VISIBLE
            if (shouldAnimate) {
                overlay.alpha = 0f
                overlay.translationY = 64f * density
                overlay.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                overlay.alpha = 1f
                overlay.translationY = 0f
            }
        } else if (overlay.visibility == View.VISIBLE) {
            if (shouldAnimate) {
                overlay.animate()
                    .alpha(0f)
                    .translationY(56f * density)
                    .setDuration(190L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if (!isQueueOpen) {
                            overlay.visibility = View.GONE
                            overlay.alpha = 1f
                            overlay.translationY = 0f
                        }
                    }
                    .start()
            } else {
                overlay.visibility = View.GONE
                overlay.alpha = 1f
                overlay.translationY = 0f
            }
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
        binding.viewStyle3Artwork75Fade.background = GradientDrawable(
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
                binding.style3Artwork75Stage.visibility = View.GONE
                binding.carouselStyle3Artwork.visibility = View.VISIBLE
            }
            ArtworkDisplayStyle.EXPANDED_75_FADE -> {
                binding.style3Artwork75Stage.visibility = View.VISIBLE
                binding.style3Artwork75Stage.alpha = when {
                    isLyricsOpen -> 0.14f
                    isQueueOpen -> 0.18f
                    else -> 1f
                }
                binding.carouselStyle3Artwork.visibility = View.INVISIBLE
            }
        }
    }

    fun render(
        state: PlayerUiState,
        palette: VeyraResolvedColors,
        downloadingIds: Set<String>,
        sleepTimerSeconds: Int?,
        deferHeavyWork: Boolean = false,
        downloadProgress: Map<String, Float> = emptyMap()
    ) {
        latestState = state
        latestPalette = palette
        latestDownloadingIds = downloadingIds
        latestDownloadProgress = downloadProgress
        latestTimerSeconds = sleepTimerSeconds

        val track = state.currentTrack
        currentTrackRef = track

        val durationMs = state.playback.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L
        currentDurationMs = durationMs
        val positionMs = state.playback.positionMs.coerceAtMost(durationMs.coerceAtLeast(0L))

        val loading = state.showMorphingLoader
        val isPlaying = state.playback.isPlaying
        if (loading) {
            if (binding.style3PlayNormalContent.visibility != View.GONE) {
                binding.style3PlayNormalContent.visibility = View.GONE
            }
            if (binding.style3PlayMorphLoader.visibility != View.VISIBLE) {
                binding.style3PlayMorphLoader.visibility = View.VISIBLE
            }
            binding.style3PlayMorphLoader.setLoading(true)
            binding.style3PlayMorphLoader.setAccentColor(Color.BLACK)
        } else {
            binding.style3PlayMorphLoader.setLoading(false)
            if (binding.style3PlayMorphLoader.visibility != View.GONE) {
                binding.style3PlayMorphLoader.visibility = View.GONE
            }
            if (binding.style3PlayNormalContent.visibility != View.VISIBLE) {
                binding.style3PlayNormalContent.visibility = View.VISIBLE
            }
            binding.ivStyle3PlayIcon.setImageResource(
                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )
            val playLabel = context.getString(
                if (isPlaying) R.string.style3_pause else R.string.style3_play
            )
            if (binding.tvStyle3PlayLabel.text?.toString() != playLabel) {
                binding.tvStyle3PlayLabel.text = playLabel
            }
        }

        // Progress & Timestamps
        if (!isScrubbingLocally) {
            binding.seekStyle3Progress.progress = if (durationMs > 0L) {
                ((positionMs.toDouble() / durationMs.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
            } else {
                0
            }
            val elapsedStr = VeyraTimeFormatter.formatElapsed(positionMs)
            if (binding.tvStyle3Elapsed.text?.toString() != elapsedStr) {
                binding.tvStyle3Elapsed.text = elapsedStr
            }
        }
        val durationStr = VeyraTimeFormatter.formatElapsed(durationMs)
        if (binding.tvStyle3Duration.text?.toString() != durationStr) {
            binding.tvStyle3Duration.text = durationStr
        }

        // Shuffle, Repeat & Lyrics highlight
        binding.btnStyle3Shuffle.imageTintList = ColorStateList.valueOf(
            if (state.playback.shuffleEnabled) Color.WHITE else 0x88FFFFFF.toInt()
        )
        binding.btnStyle3Repeat.setImageResource(
            if (state.playback.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one
            else R.drawable.ic_repeat
        )
        binding.btnStyle3Repeat.imageTintList = ColorStateList.valueOf(
            if (state.playback.repeatMode != Player.REPEAT_MODE_OFF) Color.WHITE else 0x88FFFFFF.toInt()
        )
        syncLyricsButtonHighlight()
        renderTimerBadge(sleepTimerSeconds)

        // Swipeable Cover Carousel
        binding.carouselStyle3Artwork.reduceAnimations = state.theme.reduceAnimations
        val prevTrack = state.previousTrack
        val nextTrack = state.nextTrack
        if (!deferHeavyWork) {
            binding.carouselStyle3Artwork.bindTracks(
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
            val trackChanged = lastRenderedTrackId != track.id
            lastRenderedTrackId = track.id
            val titleChanged = binding.tvStyle3Title.text?.toString() != track.title
            if (trackChanged && !state.theme.reduceAnimations) {
                binding.tvStyle3Title.animate().cancel()
                binding.tvStyle3Title.alpha = 0.25f
                if (titleChanged) {
                    binding.tvStyle3Title.text = track.title
                }
                binding.tvStyle3Title.animate().alpha(1f).setDuration(200L).start()
            } else if (titleChanged) {
                binding.tvStyle3Title.text = track.title
            }
            if (!binding.tvStyle3Title.isSelected) {
                binding.tvStyle3Title.isSelected = true
            }
            if (binding.tvStyle3Artist.text?.toString() != track.artist) {
                binding.tvStyle3Artist.text = track.artist
            }
            if (binding.tvStyle3LyricsTitle.text?.toString() != track.title) {
                binding.tvStyle3LyricsTitle.text = track.title
            }
            if (binding.tvStyle3LyricsArtist.text?.toString() != track.artist) {
                binding.tvStyle3LyricsArtist.text = track.artist
            }
            if (binding.tvStyle3QueueTitle.text?.toString() != track.title) {
                binding.tvStyle3QueueTitle.text = track.title
            }

            binding.btnStyle3Favorite.isEnabled = true
            binding.btnStyle3Favorite.setImageResource(
                if (track.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
            )
            binding.btnStyle3Favorite.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else Color.WHITE
            )
            renderInlineDownloadButton(track, palette.accent)

            val artKey = track.artworkUri ?: "__placeholder__"
            if (!deferHeavyWork && lastArtworkKey != artKey) {
                lastArtworkKey = artKey
                val artUri = track.parsedArtworkUri()
                binding.ivStyle3Artwork75.load(artUri) {
                    crossfade(220)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivStyle3LyricsArt.load(artUri) {
                    size(128, 128)
                    crossfade(180)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }

            if (isLyricsOpen && lastLyricsTrackId != track.id) {
                lastLyricsTrackId = track.id
                lastActiveLyricIndex = -1
                onLoadLyrics()
            }
        } else {
            lastRenderedTrackId = null
            val emptyTitle = context.getString(R.string.empty_track_title)
            val emptyArtist = context.getString(R.string.empty_track_artist)
            val queueTabLabel = context.getString(R.string.style2_tab_queue)
            if (binding.tvStyle3Title.text?.toString() != emptyTitle) {
                binding.tvStyle3Title.text = emptyTitle
            }
            if (binding.tvStyle3Artist.text?.toString() != emptyArtist) {
                binding.tvStyle3Artist.text = emptyArtist
            }
            if (binding.tvStyle3QueueTitle.text?.toString() != queueTabLabel) {
                binding.tvStyle3QueueTitle.text = queueTabLabel
            }
            binding.btnStyle3Favorite.isEnabled = false
            binding.btnStyle3Favorite.setImageResource(R.drawable.ic_heart_outline)
            binding.btnStyle3Favorite.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            renderInlineDownloadButton(null, palette.accent)
            if (!deferHeavyWork && lastArtworkKey != "__empty__") {
                lastArtworkKey = "__empty__"
                binding.ivStyle3Artwork75.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivStyle3LyricsArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
        }

        // Queue list update (memoized across 200ms ticks)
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
            binding.tvStyle3QueueEmpty.visibility = if (upcomingRows.isEmpty()) View.VISIBLE else View.GONE
            val totalDurationMs = baseQueue.sumOf { it.durationMs.coerceAtLeast(0L) }
            binding.tvStyle3QueueSub.text = context.getString(
                R.string.style3_queue_header_fmt,
                baseQueue.size,
                VeyraTimeFormatter.formatElapsed(totalDurationMs)
            )
        }

        if (isLyricsOpen) {
            syncLiveLyricsWithPosition()
        }
        activeOptionsSheetUpdater?.invoke()
    }

    private fun renderInlineDownloadButton(track: Track?, accent: Int) {
        if (track == null) {
            binding.btnStyle3Download.isEnabled = false
            binding.btnStyle3Download.setImageResource(R.drawable.ic_download)
            binding.btnStyle3Download.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.thinStyle3DownloadProgress.visibility = View.GONE
            return
        }
        binding.btnStyle3Download.isEnabled = true
        val progress = latestDownloadProgress[track.id]
        val isDownloading = track.id in latestDownloadingIds || progress != null
        when {
            track.sourceType == AudioSourceType.LOCAL -> {
                binding.btnStyle3Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle3Download.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                binding.thinStyle3DownloadProgress.visibility = View.GONE
            }
            isDownloading -> {
                val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                binding.btnStyle3Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle3Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle3DownloadProgress.visibility = View.VISIBLE
                binding.thinStyle3DownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = accent)
                binding.thinStyle3DownloadProgress.setProgress(fraction)
            }
            track.isCachedOffline -> {
                binding.btnStyle3Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle3Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle3DownloadProgress.visibility = View.GONE
            }
            else -> {
                binding.btnStyle3Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle3Download.imageTintList = ColorStateList.valueOf(Color.WHITE)
                binding.thinStyle3DownloadProgress.visibility = View.GONE
            }
        }
    }

    private fun renderTimerBadge(remainingSec: Int?) {
        if (remainingSec != null && remainingSec > 0) {
            binding.ivStyle3TimerIcon.visibility = View.GONE
            binding.tvStyle3TimerBadge.visibility = View.VISIBLE
            binding.tvStyle3TimerBadge.text = formatTimerCountdown(remainingSec)
            binding.btnStyle3Timer.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 100f * density
                setColor(0xFFE1E7E4.toInt())
            }
        } else {
            binding.ivStyle3TimerIcon.visibility = View.VISIBLE
            binding.tvStyle3TimerBadge.visibility = View.GONE
            binding.btnStyle3Timer.background = null
        }
    }

    private fun syncLyricsButtonHighlight() {
        if (isLyricsOpen) {
            binding.btnStyle3Lyrics.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFE1E7E4.toInt())
            }
            binding.btnStyle3Lyrics.imageTintList = ColorStateList.valueOf(Color.BLACK)
        } else {
            binding.btnStyle3Lyrics.background = null
            binding.btnStyle3Lyrics.imageTintList = ColorStateList.valueOf(Color.WHITE)
        }
    }

    fun renderLyrics(lyricsState: LyricsLoadState) {
        latestLyricsState = lyricsState
        lastActiveLyricIndex = -1

        when (lyricsState) {
            LyricsLoadState.Idle -> {
                binding.style3LyricsLoader.visibility = View.GONE
                binding.style3LyricsLoader.setLoading(false)
                binding.rvStyle3Lyrics.visibility = View.GONE
                binding.scrollStyle3LyricsPlain.visibility = View.GONE
                binding.tvStyle3LyricsEmpty.visibility = View.GONE
            }
            LyricsLoadState.Loading -> {
                binding.style3LyricsLoader.visibility = View.VISIBLE
                binding.style3LyricsLoader.setLoading(true)
                binding.rvStyle3Lyrics.visibility = View.GONE
                binding.scrollStyle3LyricsPlain.visibility = View.GONE
                binding.tvStyle3LyricsEmpty.visibility = View.GONE
            }
            is LyricsLoadState.Loaded -> {
                binding.style3LyricsLoader.visibility = View.GONE
                binding.style3LyricsLoader.setLoading(false)
                binding.tvStyle3LyricsEmpty.visibility = View.GONE
                val synced = lyricsState.lyrics.syncedLines
                if (synced.isNotEmpty()) {
                    binding.rvStyle3Lyrics.visibility = View.VISIBLE
                    binding.scrollStyle3LyricsPlain.visibility = View.GONE
                    lyricsAdapter.submitList(synced)
                    syncLiveLyricsWithPosition()
                } else {
                    binding.rvStyle3Lyrics.visibility = View.GONE
                    binding.scrollStyle3LyricsPlain.visibility = View.VISIBLE
                    binding.tvStyle3LyricsPlain.text = lyricsState.lyrics.plainLyrics.orEmpty()
                    binding.scrollStyle3LyricsPlain.scrollTo(0, 0)
                }
            }
            is LyricsLoadState.Empty -> {
                binding.style3LyricsLoader.visibility = View.GONE
                binding.style3LyricsLoader.setLoading(false)
                binding.rvStyle3Lyrics.visibility = View.GONE
                binding.scrollStyle3LyricsPlain.visibility = View.GONE
                binding.tvStyle3LyricsEmpty.visibility = View.VISIBLE
                binding.tvStyle3LyricsEmpty.text = lyricsState.reason
            }
        }
    }

    private fun syncLiveLyricsWithPosition() {
        val loaded = latestLyricsState as? LyricsLoadState.Loaded ?: return
        val lines = loaded.lyrics.syncedLines
        if (lines.isEmpty()) return

        val posMs = latestState?.playback?.positionMs ?: 0L
        val activeIdx = PlayerStyle2Controller.findActiveLyricIndex(lines, posMs.coerceAtLeast(0L))
        lyricsAdapter.setActiveLine(activeIdx, Color.WHITE)

        if (activeIdx >= 0 && activeIdx != lastActiveLyricIndex) {
            lastActiveLyricIndex = activeIdx
            if (isLyricsOpen && binding.rvStyle3Lyrics.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                val targetOffset = (binding.rvStyle3Lyrics.height / 3).coerceAtLeast(0)
                lyricsLayoutManager.scrollToPositionWithOffset(activeIdx, targetOffset)
            }
        }
    }

    private fun showAudioOutputDevicesSheet() {
        val dialog = BottomSheetDialog(context, R.style.Theme_Vixy_BottomSheetDialog)
        val sheet = BottomSheetAudioDevicesBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(sheet.root)

        sheet.btnDevicesClose.setOnClickListener { dialog.dismiss() }
        sheet.btnOpenBluetoothSettings.setOnClickListener {
            dialog.dismiss()
            runCatching {
                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        }

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val outputDevices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.filter { info ->
                info.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                    info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    info.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    info.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    info.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            ?.distinctBy { "${it.type}_${it.productName}" }
            .orEmpty()

        val hasExternalRoute = outputDevices.any { it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        sheet.devicesListContainer.removeAllViews()

        if (outputDevices.isEmpty()) {
            val emptyTv = TextView(context).apply {
                text = context.getString(R.string.style3_devices_empty)
                setTextColor(0xB8FFFFFF.toInt())
                textSize = 14f
                setPadding((4f * density).toInt(), (10f * density).toInt(), 0, (10f * density).toInt())
            }
            sheet.devicesListContainer.addView(emptyTv)
        } else {
            outputDevices.forEach { dev ->
                val isExternal = dev.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                val isActive = if (hasExternalRoute) isExternal else dev.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                val label = resolveAudioDeviceLabel(dev)
                val row = LinearLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (8f * density).toInt()
                    }
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14f * density).toInt(), (14f * density).toInt(), (14f * density).toInt(), (14f * density).toInt())
                    setBackgroundResource(R.drawable.bg_soft_card)
                }
                val icon = ImageView(context).apply {
                    val size = (22f * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(size, size)
                    setImageResource(
                        when {
                            dev.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> R.drawable.ic_cast_devices
                            else -> R.drawable.ic_headphones
                        }
                    )
                    imageTintList = ColorStateList.valueOf(
                        if (isActive) (latestPalette?.accent ?: Color.WHITE) else Color.WHITE
                    )
                }
                val tvName = TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (12f * density).toInt()
                    }
                    text = label
                    setTextColor(Color.WHITE)
                    textSize = 14.5f
                }
                row.addView(icon)
                row.addView(tvName)
                if (isActive) {
                    val badge = TextView(context).apply {
                        text = context.getString(R.string.style3_device_active_badge)
                        setTextColor(Color.BLACK)
                        textSize = 11f
                        setPadding((10f * density).toInt(), (4f * density).toInt(), (10f * density).toInt(), (4f * density).toInt())
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = 100f * density
                            setColor(0xFFE1E7E4.toInt())
                        }
                    }
                    row.addView(badge)
                }
                sheet.devicesListContainer.addView(row)
            }
        }

        dialog.show()
    }

    private fun resolveAudioDeviceLabel(info: AudioDeviceInfo): String {
        val product = info.productName?.toString()?.trim().orEmpty()
        val typeName = when (info.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> context.getString(R.string.style3_device_speaker)
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> context.getString(R.string.style3_device_wired)
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> context.getString(R.string.style3_device_bluetooth)
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET -> context.getString(R.string.style3_device_usb)
            else -> product.ifBlank { context.getString(R.string.style3_device_speaker) }
        }
        return if (product.isNotBlank() && info.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            "$product · $typeName"
        } else {
            typeName
        }
    }

    private fun showStyle3OptionsSheet() {
        val track = currentTrackRef ?: return
        val dialog = BottomSheetDialog(context, R.style.Theme_Vixy_BottomSheetDialog)
        val sheet = BottomSheetStyle3OptionsBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(sheet.root)

        sheet.ivStyle3OptArt.load(track.parsedArtworkUri()) {
            size(128, 128)
            crossfade(160)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        sheet.tvStyle3OptTitle.text = track.title
        sheet.tvStyle3OptArtist.text = track.artist
        sheet.tvStyle3OptArtistSub.text = track.artist

        // Live Media Stream Volume Control
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
        val curVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: maxVol
        val pct = ((curVol.toFloat() / maxVol.toFloat()) * 100f).toInt().coerceIn(0, 100)
        sheet.seekStyle3Volume.progress = pct
        sheet.tvStyle3VolumePercent.text = "$pct%"
        sheet.seekStyle3Volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                sheet.tvStyle3VolumePercent.text = "$progress%"
                val targetVol = ((progress / 100f) * maxVol).toInt().coerceIn(0, maxVol)
                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        // Download state
        fun renderSheetDownloadRow() {
            val activeTrack = currentTrackRef?.takeIf { it.id == track.id } ?: track
            val accent = latestPalette?.accent ?: 0xFFA32D44.toInt()
            val progress = latestDownloadProgress[activeTrack.id]
            val isDownloading = activeTrack.id in latestDownloadingIds || progress != null
            when {
                activeTrack.sourceType == AudioSourceType.LOCAL -> {
                    sheet.tvStyle3OptDownload.text = context.getString(R.string.style2_menu_local_available)
                    sheet.ivStyle3OptDownload.setImageResource(R.drawable.ic_check)
                    sheet.ivStyle3OptDownload.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                    sheet.thinStyle3OptDownloadProgress.visibility = View.GONE
                }
                isDownloading -> {
                    val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                    val pct = (fraction * 100f).toInt().coerceIn(0, 99)
                    sheet.tvStyle3OptDownload.text = context.getString(R.string.style5_menu_download_progress_fmt, pct)
                    sheet.ivStyle3OptDownload.setImageResource(R.drawable.ic_download)
                    sheet.ivStyle3OptDownload.imageTintList = ColorStateList.valueOf(accent)
                    sheet.thinStyle3OptDownloadProgress.visibility = View.VISIBLE
                    sheet.thinStyle3OptDownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = accent)
                    sheet.thinStyle3OptDownloadProgress.setProgress(fraction)
                }
                activeTrack.isCachedOffline -> {
                    sheet.tvStyle3OptDownload.text = context.getString(R.string.style2_menu_downloaded_remove)
                    sheet.ivStyle3OptDownload.setImageResource(R.drawable.ic_check)
                    sheet.ivStyle3OptDownload.imageTintList = ColorStateList.valueOf(accent)
                    sheet.thinStyle3OptDownloadProgress.visibility = View.GONE
                }
                else -> {
                    sheet.tvStyle3OptDownload.text = context.getString(R.string.style2_menu_download_track)
                    sheet.ivStyle3OptDownload.setImageResource(R.drawable.ic_download)
                    sheet.ivStyle3OptDownload.imageTintList = ColorStateList.valueOf(Color.WHITE)
                    sheet.thinStyle3OptDownloadProgress.visibility = View.GONE
                }
            }
        }
        renderSheetDownloadRow()
        activeOptionsSheetUpdater = {
            if (dialog.isShowing) renderSheetDownloadRow()
        }
        dialog.setOnDismissListener { activeOptionsSheetUpdater = null }

        val timerSec = latestTimerSeconds
        sheet.tvStyle3OptTimerSub.text = if (timerSec != null && timerSec > 0) {
            formatTimerCountdown(timerSec)
        } else {
            context.getString(R.string.player_option_sleep_timer_off)
        }

        sheet.tileStyle3OptMix.setOnClickListener {
            dialog.dismiss()
            onStartSimilarWave()
        }
        sheet.tileStyle3OptAddPlaylist.setOnClickListener {
            dialog.dismiss()
            onAddToPlaylist(track)
        }
        sheet.tileStyle3OptShare.setOnClickListener {
            dialog.dismiss()
            shareTrack(track)
        }
        sheet.rowStyle3OptArtist.setOnClickListener {
            dialog.dismiss()
            onOpenArtistProfile(track)
        }
        sheet.rowStyle3OptInfo.setOnClickListener {
            dialog.dismiss()
            onOpenSongInfo()
        }
        sheet.rowStyle3OptDownload.setOnClickListener {
            dialog.dismiss()
            onToggleDownloadTrack(track)
        }
        sheet.rowStyle3OptEq.setOnClickListener {
            dialog.dismiss()
            onOpenAudioEffects(true)
        }
        sheet.rowStyle3OptSpeed.setOnClickListener {
            dialog.dismiss()
            onOpenAudioEffects(false)
        }
        sheet.rowStyle3OptTimer.setOnClickListener {
            dialog.dismiss()
            handleSleepTimerButtonClick()
        }

        dialog.show()
    }

    private fun shareTrack(track: Track) {
        val watchUrl = YoutubeOpenSourceProvider.extractVideoId(track.uri)?.let { vid ->
            "https://music.youtube.com/watch?v=$vid"
        }
        val shareText = buildString {
            append("${track.title} — ${track.artist}")
            if (!watchUrl.isNullOrBlank()) {
                append("\n$watchUrl")
            }
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, track.title)
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        context.startActivity(
            Intent.createChooser(shareIntent, context.getString(R.string.player_option_share))
        )
    }

    private fun isInsideUpperPullZone(localY: Float): Boolean {
        val playerHeight = binding.playerStyleThreeContainer.height
        val metaBottomInMain = binding.style3MetaRow.bottom.takeIf { it > 0 }?.toFloat()
        val scrubberTopInMain = binding.style3ScrubberSection.top.takeIf { it > 0 }?.toFloat()
        val percent70InMain = if (playerHeight > 0) {
            (playerHeight * 0.70f - binding.style3MainStage.top).coerceAtLeast(0f)
        } else {
            0f
        }
        var maxLimit = maxOf(metaBottomInMain ?: 0f, percent70InMain)
        if (scrubberTopInMain != null && scrubberTopInMain > 0f) {
            maxLimit = minOf(maxLimit, scrubberTopInMain)
        }
        return PullDownGestureLogic.isInsideUpperZone(
            localY = localY,
            containerHeightPx = binding.style3MainStage.height,
            maxFraction = 0.70f,
            explicitMaxYPx = maxLimit.takeIf { it > 0f }
        )
    }

    private fun reduceAnimations(): Boolean = latestState?.theme?.reduceAnimations == true

    companion object {
        internal fun formatTimerCountdown(totalSeconds: Int): String {
            val clamped = totalSeconds.coerceAtLeast(0)
            val mins = clamped / 60
            val secs = clamped % 60
            return String.format(java.util.Locale.US, "%d:%02d", mins, secs)
        }
    }
}
