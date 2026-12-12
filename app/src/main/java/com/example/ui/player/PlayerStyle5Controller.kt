package com.example.ui.player

import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import androidx.core.view.updatePadding
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.databinding.BottomSheetStyle5OptionsBinding
import com.example.databinding.LayoutPlayerStyle5Binding
import com.example.theme.HarmoniaVisualizerStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.HarmoniaVisualizerView
import com.example.ui.views.PullDownConfig
import com.example.ui.views.PullDownGestureLogic
import com.example.ui.views.SimpleAdaptiveTheme
import com.example.ui.views.TopDragHandleLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlin.math.abs

/**
 * Full-Player Style 5 ("Harmonia" — mirrors Reference Video 1):
 * - Simple matte cover-tinted adaptive backdrop.
 * - Clean 1:1 rounded artwork carousel (`16dp` radius).
 * - Title / Artist + Favorite Heart + 3-dots options menu.
 * - Real-time FFT audio-reactive visualizer scrubber (Armonía, Rebote, Ascenso, Flujo) + Minimal line fallback.
 * - Clean 3-button core transport ([⏮] [▶/⏸] [⏭]).
 * - Bottom row: [Equalizer/Effects] + [2-line synced lyric ticker] + [Queue].
 * - Inline visualizer bottom drawer with master switch & 4 live preview cards (persisted in DataStore).
 * - Expanded lyrics overlay with mini header, chevron handle, auto-scroll lock pill & capsule banner.
 */
class PlayerStyle5Controller(
    private val binding: LayoutPlayerStyle5Binding,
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
    private val onOpenAudioEffects: (startOnEqualizer: Boolean) -> Unit,
    private val onAddToPlaylist: (Track) -> Unit,
    private val onOpenSongInfo: () -> Unit,
    private val onOpenArtistProfile: (Track) -> Unit,
    private val onSetVisualizerEnabled: (Boolean) -> Unit,
    private val onSetVisualizerStyle: (HarmoniaVisualizerStyle) -> Unit,
    private val onSetLyricsAutoScroll: (Boolean) -> Unit,
    private val onOverlayVisibilityChanged: () -> Unit,
    private val onToggleDownloadTrack: (Track) -> Unit = {}
) {

    private val context = binding.root.context
    private val density = context.resources.displayMetrics.density
    private val fluidInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    var isLyricsOpen: Boolean = false
        private set
    var isQueueOpen: Boolean = false
        private set
    var isVisualizerSheetOpen: Boolean = false
        private set

    private var isScrubbingLocally = false
    private var isSyncingVisualizerUi = false
    private var currentDurationMs: Long = 0L
    private var currentTrackRef: Track? = null
    private var latestState: PlayerUiState? = null
    private var latestPalette: VeyraResolvedColors? = null
    private var latestLyricsState: LyricsLoadState = LyricsLoadState.Idle
    private var latestDownloadingIds: Set<String> = emptySet()
    private var latestDownloadProgress: Map<String, Float> = emptyMap()
    private var activeOptionsSheetUpdater: (() -> Unit)? = null
    private var adaptiveTheme: SimpleAdaptiveTheme = ArtworkColorExtractor.DEFAULT_HARMONIA_THEME
    private var bgAnimator: ValueAnimator? = null

    private var lastArtworkKey: String? = null
    private var lastLyricsTrackId: String? = null
    private var lastActiveLyricIndex: Int = -1
    private var lastTickerText: String? = null
    private var lastSubmittedQueueSource: List<Track>? = null
    private var lastSubmittedQueueIdx: Int = Int.MIN_VALUE
    private var lastSubmittedQueueTrackId: String? = null

    private val baseMainPadLeft = binding.style5MainStage.paddingLeft
    private val baseMainPadTop = binding.style5MainStage.paddingTop
    private val baseMainPadRight = binding.style5MainStage.paddingRight
    private val baseMainPadBottom = binding.style5MainStage.paddingBottom

    private val baseLyricsPadLeft = binding.style5LyricsStage.paddingLeft
    private val baseLyricsPadTop = binding.style5LyricsStage.paddingTop
    private val baseLyricsPadRight = binding.style5LyricsStage.paddingRight
    private val baseLyricsPadBottom = binding.style5LyricsStage.paddingBottom

    private val baseQueuePadLeft = binding.style5QueueOverlay.paddingLeft
    private val baseQueuePadTop = binding.style5QueueOverlay.paddingTop
    private val baseQueuePadRight = binding.style5QueueOverlay.paddingRight
    private val baseQueuePadBottom = binding.style5QueueOverlay.paddingBottom

    private val hideBannerRunnable = Runnable {
        binding.tvStyle5LyricsBanner.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction { binding.tvStyle5LyricsBanner.visibility = View.GONE }
            .start()
    }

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
        binding.carouselStyle5Artwork.setCornerRadiusDp(16f)
        binding.carouselStyle5Artwork.onSwipeTrackListener = { toNext ->
            if (toNext) onSkipNext() else onSkipPrevious()
        }

        binding.previewStyle5VisArmonia.setStyle(HarmoniaVisualizerStyle.ARMONIA)
        binding.previewStyle5VisRebote.setStyle(HarmoniaVisualizerStyle.REBOTE)
        binding.previewStyle5VisAscenso.setStyle(HarmoniaVisualizerStyle.ASCENSO)
        binding.previewStyle5VisFlujo.setStyle(HarmoniaVisualizerStyle.FLUJO)

        setupRecyclerViews()
        setupListeners()
        applyAdaptiveTheme(adaptiveTheme, animate = false)
    }

    fun applyEdgeToEdgeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        binding.style5MainStage.updatePadding(
            left = baseMainPadLeft + left,
            top = baseMainPadTop + top,
            right = baseMainPadRight + right,
            bottom = baseMainPadBottom + bottom
        )
        binding.style5LyricsStage.updatePadding(
            left = baseLyricsPadLeft + left,
            top = baseLyricsPadTop + top,
            right = baseLyricsPadRight + right,
            bottom = baseLyricsPadBottom + bottom
        )
        binding.style5QueueOverlay.updatePadding(
            left = baseQueuePadLeft + left,
            top = baseQueuePadTop + top,
            right = baseQueuePadRight + right,
            bottom = baseQueuePadBottom + bottom
        )
        binding.style5VisualizerCard.updatePadding(bottom = (22 * density).toInt() + bottom)
    }

    fun applyArtworkPalette(palette: ArtworkAmbientPalette?) {
        val nextTheme = ArtworkColorExtractor.extractSimpleAdaptiveTheme(palette, isAmbientMode = false)
        applyAdaptiveTheme(nextTheme, animate = !reduceAnimations())
    }

    private fun applyAdaptiveTheme(target: SimpleAdaptiveTheme, animate: Boolean) {
        val startBg = adaptiveTheme.background
        adaptiveTheme = target

        bgAnimator?.cancel()
        if (!animate || binding.playerStyleFiveContainer.visibility != View.VISIBLE) {
            setBackgroundTintColors(target.background)
        } else {
            bgAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 320L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    setBackgroundTintColors(lerpColor(startBg, target.background, f))
                }
                start()
            }
        }

        binding.tvStyle5Title.setTextColor(target.textPrimary)
        binding.tvStyle5Artist.setTextColor(target.textSecondary)
        binding.tvStyle5Elapsed.setTextColor(target.textSecondary)
        binding.tvStyle5Duration.setTextColor(target.textSecondary)
        binding.tvStyle5LyricCurrent.setTextColor(target.textPrimary)
        binding.tvStyle5LyricPrev.setTextColor(Color.argb(120, Color.red(target.textPrimary), Color.green(target.textPrimary), Color.blue(target.textPrimary)))
        binding.tvStyle5LyricsHeaderTitle.setTextColor(target.textPrimary)
        binding.tvStyle5LyricsHeaderArtist.setTextColor(target.textSecondary)

        val fgTint = ColorStateList.valueOf(target.textPrimary)
        val dimFgTint = ColorStateList.valueOf(target.textSecondary)
        binding.btnStyle5More.imageTintList = fgTint
        binding.btnStyle5Previous.imageTintList = fgTint
        binding.btnStyle5PlayPause.imageTintList = fgTint
        binding.btnStyle5Next.imageTintList = fgTint
        binding.btnStyle5Equalizer.imageTintList = dimFgTint
        binding.btnStyle5Queue.imageTintList = dimFgTint
        binding.btnStyle5LyricsPlayPause.imageTintList = fgTint
        binding.btnStyle5LyricsCollapse.imageTintList = dimFgTint
        renderInlineDownloadButton(currentTrackRef, latestPalette?.accent ?: target.textPrimary)
        binding.style5Visualizer.setTintColors(
            active = target.textPrimary,
            inactive = Color.argb(82, Color.red(target.textPrimary), Color.green(target.textPrimary), Color.blue(target.textPrimary))
        )
        val dimLyric = Color.argb(110, Color.red(target.textPrimary), Color.green(target.textPrimary), Color.blue(target.textPrimary))
        lyricsAdapter.setActiveLine(lastActiveLyricIndex, target.textPrimary, dimLyric)
    }

    private fun setBackgroundTintColors(color: Int) {
        binding.playerStyleFiveContainer.setBackgroundColor(color)
        binding.style5LyricsStage.setBackgroundColor(color)
        val queueDark = lerpColor(color, Color.BLACK, 0.28f)
        binding.style5QueueOverlay.setBackgroundColor(queueDark)
    }

    private fun setupRecyclerViews() {
        binding.rvStyle5Queue.layoutManager = LinearLayoutManager(context)
        binding.rvStyle5Queue.adapter = queueAdapter
        binding.rvStyle5Lyrics.layoutManager = lyricsLayoutManager
        binding.rvStyle5Lyrics.adapter = lyricsAdapter
        binding.rvStyle5Lyrics.itemAnimator = null
    }

    private fun setupListeners() {
        val pullConfig = PullDownConfig(touchSlopMultiplier = 1.55f, verticalBiasRatio = 1.45f)
        val excludePad = (16f * density).toInt()
        binding.playerStyleFiveContainer.setPullDownConfig(pullConfig)
        binding.playerStyleFiveContainer.setCanStartPullPredicate { localX, localY ->
            !isOverlayOpen() &&
                !binding.playerStyleFiveContainer.isTouchInsideDescendant(binding.style5Visualizer, localX, localY, excludePad) &&
                !binding.playerStyleFiveContainer.isTouchInsideDescendant(binding.style5BottomRow, localX, localY, 0)
        }
        binding.playerStyleFiveContainer.setOnPullDownListener(pullDownListener)

        binding.tvStyle5Artist.setOnClickListener { currentTrackRef?.let(onOpenArtistProfile) }
        binding.btnStyle5Download.setOnClickListener { currentTrackRef?.let(onToggleDownloadTrack) }
        binding.btnStyle5Favorite.setOnClickListener { onToggleFavorite() }
        binding.btnStyle5More.setOnClickListener { showOptionsSheet() }

        binding.style5Visualizer.onSeekListener = object : HarmoniaVisualizerView.OnSeekListener {
            override fun onSeekStarted() {
                isScrubbingLocally = true
            }

            override fun onSeekChanged(positionMs: Long) {
                binding.tvStyle5Elapsed.text = formatShortTime(positionMs)
                syncLyricsAndTicker(positionMs)
            }

            override fun onSeekFinished(positionMs: Long) {
                isScrubbingLocally = false
                onSeekTo(positionMs)
                syncLyricsAndTicker(positionMs)
            }
        }

        binding.btnStyle5Previous.setOnClickListener { onSkipPrevious() }
        binding.btnStyle5PlayPause.setOnClickListener { onTogglePlayPause() }
        binding.btnStyle5Next.setOnClickListener { onSkipNext() }
        binding.btnStyle5Equalizer.setOnClickListener { onOpenAudioEffects(true) }
        binding.btnStyle5Queue.setOnClickListener { setQueueOpen(!isQueueOpen) }

        // Lyric ticker -> expanded lyrics view
        binding.style5LyricTickerCard.setOnClickListener { setLyricsOpen(true) }
        binding.btnStyle5LyricsCollapse.setOnClickListener { setLyricsOpen(false) }
        binding.btnStyle5LyricsClose.setOnClickListener { setLyricsOpen(false) }
        binding.btnStyle5LyricsPlayPause.setOnClickListener { onTogglePlayPause() }
        binding.btnStyle5LyricsInfo.setOnClickListener { onOpenSongInfo() }
        binding.btnStyle5LyricsRetry.setOnClickListener {
            lastLyricsTrackId = currentTrackRef?.id
            onLoadLyrics()
        }
        binding.btnStyle5LyricsAutoScroll.setOnClickListener {
            val currentAuto = latestState?.theme?.harmoniaLyricsAutoScroll ?: true
            val next = !currentAuto
            onSetLyricsAutoScroll(next)
            showAutoScrollBanner(next)
        }

        // Visualizer drawer
        binding.style5VisualizerScrim.setOnClickListener { setVisualizerSheetOpen(false) }
        binding.switchStyle5Visualizer.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingVisualizerUi) {
                onSetVisualizerEnabled(isChecked)
            }
        }
        binding.cardStyle5VisArmonia.setOnClickListener { onSetVisualizerStyle(HarmoniaVisualizerStyle.ARMONIA) }
        binding.cardStyle5VisRebote.setOnClickListener { onSetVisualizerStyle(HarmoniaVisualizerStyle.REBOTE) }
        binding.cardStyle5VisAscenso.setOnClickListener { onSetVisualizerStyle(HarmoniaVisualizerStyle.ASCENSO) }
        binding.cardStyle5VisFlujo.setOnClickListener { onSetVisualizerStyle(HarmoniaVisualizerStyle.FLUJO) }

        // Queue overlay controls & pull-down
        binding.btnStyle5QueueClear.setOnClickListener { onClearUpcomingQueue() }
        binding.btnStyle5QueueShuffle.setOnClickListener { onToggleShuffle() }
        binding.btnStyle5QueueRepeat.setOnClickListener { onCycleRepeat() }

        val queuePullConfig = PullDownConfig(touchSlopMultiplier = 0.78f, verticalBiasRatio = 1.20f)
        binding.style5QueueOverlay.setPullDownConfig(queuePullConfig)
        binding.style5QueueOverlay.setCanStartPullPredicate { localX, localY ->
            isQueueOpen && (
                !binding.style5QueueOverlay.isTouchInsideDescendant(binding.rvStyle5Queue, localX, localY) ||
                    !binding.rvStyle5Queue.canScrollVertically(-1)
                )
        }
        binding.style5QueueOverlay.setOnPullDownListener(object : TopDragHandleLayout.OnPullDownListener {
            override fun onPullProgress(offsetY: Float) {
                val overlay = binding.style5QueueOverlay
                overlay.animate().cancel()
                overlay.translationY = offsetY
                val fadeDenom = (overlay.height.toFloat() * 0.58f).coerceAtLeast(180f * density)
                overlay.alpha = 1f - 0.22f * (offsetY / fadeDenom).coerceIn(0f, 1f)
            }

            override fun onPullReleased(offsetY: Float, velocityY: Float) {
                val overlay = binding.style5QueueOverlay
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
                    setQueueOpen(false)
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
    }

    fun isOverlayOpen(): Boolean = isQueueOpen || isVisualizerSheetOpen || isLyricsOpen

    fun handleBack(): Boolean {
        if (isVisualizerSheetOpen) {
            setVisualizerSheetOpen(false)
            return true
        }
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
        setVisualizerSheetOpen(false, animate = false)
        setQueueOpen(false, animate = false)
        setLyricsOpen(false, animate = false)
    }

    fun setVisualizerSheetOpen(open: Boolean, animate: Boolean = true) {
        if (isVisualizerSheetOpen == open && animate) return
        isVisualizerSheetOpen = open
        onOverlayVisibilityChanged()

        val overlay = binding.style5VisualizerOverlay
        val card = binding.style5VisualizerCard
        overlay.animate().cancel()
        card.animate().cancel()

        if (open) {
            overlay.visibility = View.VISIBLE
            if (animate && !reduceAnimations()) {
                overlay.alpha = 0f
                card.translationY = 140f * density
                overlay.animate().alpha(1f).setDuration(180L).start()
                card.animate().translationY(0f).setDuration(240L).setInterpolator(fluidInterpolator).start()
            } else {
                overlay.alpha = 1f
                card.translationY = 0f
            }
        } else {
            if (animate && !reduceAnimations() && overlay.visibility == View.VISIBLE) {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(170L)
                    .withEndAction {
                        if (!isVisualizerSheetOpen) {
                            overlay.visibility = View.GONE
                            overlay.alpha = 1f
                        }
                    }
                    .start()
                card.animate().translationY(140f * density).setDuration(170L).start()
            } else {
                overlay.visibility = View.GONE
                overlay.alpha = 1f
                card.translationY = 0f
            }
        }
    }

    fun setLyricsOpen(open: Boolean, animate: Boolean = true) {
        if (isLyricsOpen == open && animate) return
        isLyricsOpen = open
        onOverlayVisibilityChanged()

        val stage = binding.style5LyricsStage
        stage.animate().cancel()
        if (open) {
            lastLyricsTrackId = currentTrackRef?.id
            onLoadLyrics()
            stage.visibility = View.VISIBLE
            if (animate && !reduceAnimations()) {
                stage.alpha = 0f
                stage.translationY = 48f * density
                stage.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                stage.alpha = 1f
                stage.translationY = 0f
            }
            syncLyricsAndTicker(latestState?.playback?.positionMs ?: 0L)
        } else {
            if (animate && !reduceAnimations() && stage.visibility == View.VISIBLE) {
                stage.animate()
                    .alpha(0f)
                    .translationY(42f * density)
                    .setDuration(190L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if (!isLyricsOpen) {
                            stage.visibility = View.GONE
                            stage.alpha = 1f
                            stage.translationY = 0f
                        }
                    }
                    .start()
            } else {
                stage.visibility = View.GONE
                stage.alpha = 1f
                stage.translationY = 0f
            }
        }
    }

    fun setQueueOpen(open: Boolean, animate: Boolean = true) {
        if (isQueueOpen == open && animate) return
        isQueueOpen = open
        onOverlayVisibilityChanged()

        val overlay = binding.style5QueueOverlay
        overlay.animate().cancel()
        if (open) {
            overlay.visibility = View.VISIBLE
            if (animate && !reduceAnimations()) {
                overlay.translationY = overlay.height.toFloat().coerceAtLeast(360f * density)
                overlay.alpha = 0.7f
                overlay.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                overlay.translationY = 0f
                overlay.alpha = 1f
            }
        } else {
            if (animate && !reduceAnimations() && overlay.visibility == View.VISIBLE) {
                val h = overlay.height.toFloat().coerceAtLeast(360f * density)
                overlay.animate()
                    .translationY(h)
                    .alpha(0f)
                    .setDuration(190L)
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
                overlay.visibility = View.GONE
                overlay.translationY = 0f
                overlay.alpha = 1f
            }
        }
    }

    fun render(
        state: PlayerUiState,
        palette: VeyraResolvedColors,
        deferHeavyWork: Boolean = false,
        downloadingIds: Set<String> = emptySet(),
        downloadProgress: Map<String, Float> = emptyMap()
    ) {
        latestState = state
        latestPalette = palette
        latestDownloadingIds = downloadingIds
        latestDownloadProgress = downloadProgress

        val track = state.currentTrack
        currentTrackRef = track

        val durationMs = state.playback.durationMs.takeIf { it > 0L }
            ?: track?.durationMs
            ?: 0L
        currentDurationMs = durationMs
        val positionMs = state.playback.positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))

        // Sync visualizer settings from cached theme state
        binding.style5Visualizer.setVisualizerEnabled(state.theme.harmoniaVisualizerEnabled)
        binding.style5Visualizer.setVisualizerStyle(state.theme.harmoniaVisualizerStyle)
        binding.style5Visualizer.updatePlayback(positionMs, durationMs, state.playback.isPlaying)
        syncVisualizerDrawerSelection(
            enabled = state.theme.harmoniaVisualizerEnabled,
            style = state.theme.harmoniaVisualizerStyle
        )

        // Sync auto-scroll icon tint
        val autoScroll = state.theme.harmoniaLyricsAutoScroll
        binding.btnStyle5LyricsAutoScroll.imageTintList = ColorStateList.valueOf(
            if (autoScroll) adaptiveTheme.textPrimary else palette.accent
        )
        binding.btnStyle5LyricsAutoScroll.alpha = if (autoScroll) 1f else 0.78f

        val fxActive = state.playback.playbackSpeed != 1.0f ||
            state.playback.audioEffectsState.isAnyEffectApplied
        binding.btnStyle5Equalizer.imageTintList = ColorStateList.valueOf(
            if (fxActive) palette.accent else adaptiveTheme.textSecondary
        )

        if (!isScrubbingLocally) {
            binding.tvStyle5Elapsed.text = formatShortTime(positionMs)
            binding.tvStyle5Duration.text = formatShortTime(durationMs)
        }

        // Play/Pause icons & loader
        val playIcon = if (state.playback.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        binding.btnStyle5PlayPause.setImageResource(playIcon)
        binding.btnStyle5LyricsPlayPause.setImageResource(playIcon)
        val loading = state.showMorphingLoader
        binding.style5PlayLoader.visibility = if (loading) View.VISIBLE else View.GONE
        binding.style5PlayLoader.setLoading(loading)

        // Artwork carousel
        binding.carouselStyle5Artwork.reduceAnimations = state.theme.reduceAnimations
        binding.carouselStyle5Artwork.allowPreviousSwipe = !state.playback.isPlaying
        val prevTrack = state.previousTrack
        val nextTrack = state.nextTrack
        if (!deferHeavyWork) {
            binding.carouselStyle5Artwork.bindTracks(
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

        syncQueueTransportPills(state.playback.shuffleEnabled, state.playback.repeatMode)

        if (track != null) {
            if (binding.tvStyle5Title.text?.toString() != track.title) {
                binding.tvStyle5Title.text = track.title
            }
            if (!binding.tvStyle5Title.isSelected) {
                binding.tvStyle5Title.isSelected = true
            }
            if (binding.tvStyle5Artist.text?.toString() != track.artist) {
                binding.tvStyle5Artist.text = track.artist
            }
            if (binding.tvStyle5LyricsHeaderTitle.text?.toString() != track.title) {
                binding.tvStyle5LyricsHeaderTitle.text = track.title
            }
            if (binding.tvStyle5LyricsHeaderArtist.text?.toString() != track.artist) {
                binding.tvStyle5LyricsHeaderArtist.text = track.artist
            }

            binding.btnStyle5Favorite.isEnabled = true
            binding.btnStyle5Favorite.setImageResource(
                if (track.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
            )
            binding.btnStyle5Favorite.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else adaptiveTheme.textPrimary
            )
            renderInlineDownloadButton(track, palette.accent)

            val artKey = track.artworkUri ?: "__placeholder__"
            if (!deferHeavyWork && lastArtworkKey != artKey) {
                lastArtworkKey = artKey
                binding.ivStyle5LyricsArt.load(track.parsedArtworkUri()) {
                    size(128, 128)
                    crossfade(160)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }

            val isStyle5Active = state.theme.playerStyle == PlayerVisualStyle.STYLE_FIVE_HARMONIA
            if ((isLyricsOpen || (isStyle5Active && state.theme.syncLyricsEnabled)) &&
                lastLyricsTrackId != track.id
            ) {
                lastLyricsTrackId = track.id
                lastActiveLyricIndex = -1
                onLoadLyrics()
            }
        } else {
            lastLyricsTrackId = null
            binding.tvStyle5Title.text = context.getString(R.string.empty_track_title)
            binding.tvStyle5Artist.text = context.getString(R.string.empty_track_artist)
            binding.tvStyle5LyricsHeaderTitle.text = context.getString(R.string.empty_track_title)
            binding.tvStyle5LyricsHeaderArtist.text = ""
            binding.btnStyle5Favorite.isEnabled = false
            binding.btnStyle5Favorite.setImageResource(R.drawable.ic_heart_outline)
            binding.btnStyle5Favorite.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            renderInlineDownloadButton(null, palette.accent)
            if (!deferHeavyWork && lastArtworkKey != "__empty__") {
                lastArtworkKey = "__empty__"
                binding.ivStyle5LyricsArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
        }

        // Queue list update (memoized)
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
            binding.tvStyle5QueueEmpty.visibility = if (upcomingRows.isEmpty()) View.VISIBLE else View.GONE
            val totalDurationMs = baseQueue.sumOf { it.durationMs.coerceAtLeast(0L) }
            binding.tvStyle5QueueSummary.text = context.getString(
                R.string.style3_queue_header_fmt,
                baseQueue.size,
                VeyraTimeFormatter.formatElapsed(totalDurationMs)
            )
        }

        if (state.theme.playerStyle == PlayerVisualStyle.STYLE_FIVE_HARMONIA || isLyricsOpen) {
            syncLyricsAndTicker(positionMs)
        }
        activeOptionsSheetUpdater?.invoke()
    }

    private fun renderInlineDownloadButton(track: Track?, accent: Int) {
        if (track == null) {
            binding.btnStyle5Download.isEnabled = false
            binding.btnStyle5Download.setImageResource(R.drawable.ic_download)
            binding.btnStyle5Download.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.thinStyle5DownloadProgress.visibility = View.GONE
            return
        }
        binding.btnStyle5Download.isEnabled = true
        val progress = latestDownloadProgress[track.id]
        val isDownloading = track.id in latestDownloadingIds || progress != null
        val trackBg = Color.argb(
            68,
            Color.red(adaptiveTheme.textPrimary),
            Color.green(adaptiveTheme.textPrimary),
            Color.blue(adaptiveTheme.textPrimary)
        )
        when {
            track.sourceType == AudioSourceType.LOCAL -> {
                binding.btnStyle5Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle5Download.imageTintList = ColorStateList.valueOf(adaptiveTheme.textSecondary)
                binding.thinStyle5DownloadProgress.visibility = View.GONE
            }
            isDownloading -> {
                val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                binding.btnStyle5Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle5Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle5DownloadProgress.visibility = View.VISIBLE
                binding.thinStyle5DownloadProgress.setColors(trackColor = trackBg, fillColor = accent)
                binding.thinStyle5DownloadProgress.setProgress(fraction)
            }
            track.isCachedOffline -> {
                binding.btnStyle5Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle5Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle5DownloadProgress.visibility = View.GONE
            }
            else -> {
                binding.btnStyle5Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle5Download.imageTintList = ColorStateList.valueOf(adaptiveTheme.textPrimary)
                binding.thinStyle5DownloadProgress.visibility = View.GONE
            }
        }
    }

    fun renderLyrics(lyricsState: LyricsLoadState) {
        latestLyricsState = lyricsState
        lastActiveLyricIndex = -1
        lastTickerText = null

        when (lyricsState) {
            LyricsLoadState.Idle -> {
                binding.style5LyricsLoader.visibility = View.GONE
                binding.style5LyricsLoader.setLoading(false)
                binding.rvStyle5Lyrics.visibility = View.GONE
                binding.scrollStyle5LyricsPlain.visibility = View.GONE
                binding.style5LyricsEmptyGroup.visibility = View.GONE
            }
            LyricsLoadState.Loading -> {
                binding.style5LyricsLoader.visibility = View.VISIBLE
                binding.style5LyricsLoader.setLoading(true)
                binding.rvStyle5Lyrics.visibility = View.GONE
                binding.scrollStyle5LyricsPlain.visibility = View.GONE
                binding.style5LyricsEmptyGroup.visibility = View.GONE
            }
            is LyricsLoadState.Loaded -> {
                binding.style5LyricsLoader.visibility = View.GONE
                binding.style5LyricsLoader.setLoading(false)
                binding.style5LyricsEmptyGroup.visibility = View.GONE
                val synced = lyricsState.lyrics.syncedLines
                if (synced.isNotEmpty()) {
                    binding.rvStyle5Lyrics.visibility = View.VISIBLE
                    binding.scrollStyle5LyricsPlain.visibility = View.GONE
                    lyricsAdapter.submitList(synced)
                    syncLyricsAndTicker(latestState?.playback?.positionMs ?: 0L)
                } else {
                    binding.rvStyle5Lyrics.visibility = View.GONE
                    binding.scrollStyle5LyricsPlain.visibility = View.VISIBLE
                    binding.tvStyle5LyricsPlain.text = lyricsState.lyrics.plainLyrics.orEmpty()
                    binding.tvStyle5LyricsPlain.setTextColor(adaptiveTheme.textPrimary)
                    binding.scrollStyle5LyricsPlain.scrollTo(0, 0)
                }
            }
            is LyricsLoadState.Empty -> {
                binding.style5LyricsLoader.visibility = View.GONE
                binding.style5LyricsLoader.setLoading(false)
                binding.rvStyle5Lyrics.visibility = View.GONE
                binding.scrollStyle5LyricsPlain.visibility = View.GONE
                binding.style5LyricsEmptyGroup.visibility = View.VISIBLE
            }
        }
    }

    private fun syncLyricsAndTicker(positionMs: Long) {
        val loaded = latestLyricsState as? LyricsLoadState.Loaded
        val lines = loaded?.lyrics?.syncedLines.orEmpty()
        val syncEnabled = latestState?.theme?.syncLyricsEnabled ?: true

        if (lines.isEmpty() || !syncEnabled) {
            binding.tvStyle5LyricPrev.text = ""
            binding.tvStyle5LyricCurrent.text = if (loaded != null) {
                context.getString(R.string.style5_lyrics_tap_hint)
            } else {
                ""
            }
            val dim = Color.argb(110, Color.red(adaptiveTheme.textPrimary), Color.green(adaptiveTheme.textPrimary), Color.blue(adaptiveTheme.textPrimary))
            lyricsAdapter.setActiveLine(-1, adaptiveTheme.textPrimary, dim)
            return
        }

        val activeIdx = PlayerStyle2Controller.findActiveLyricIndex(lines, positionMs)
        val currentText = if (activeIdx in lines.indices) lines[activeIdx].text else lines.first().text
        val prevText = if (activeIdx - 1 in lines.indices) lines[activeIdx - 1].text else ""

        if (lastTickerText != "$prevText|$currentText") {
            lastTickerText = "$prevText|$currentText"
            binding.tvStyle5LyricPrev.text = prevText
            if (!reduceAnimations()) {
                binding.tvStyle5LyricCurrent.animate().cancel()
                binding.tvStyle5LyricCurrent.alpha = 0.25f
                binding.tvStyle5LyricCurrent.text = currentText
                binding.tvStyle5LyricCurrent.animate().alpha(1f).setDuration(180L).start()
            } else {
                binding.tvStyle5LyricCurrent.text = currentText
            }
        }

        val dimColor = Color.argb(
            115,
            Color.red(adaptiveTheme.textPrimary),
            Color.green(adaptiveTheme.textPrimary),
            Color.blue(adaptiveTheme.textPrimary)
        )
        lyricsAdapter.setActiveLine(activeIdx, adaptiveTheme.textPrimary, dimColor)

        val autoScroll = latestState?.theme?.harmoniaLyricsAutoScroll ?: true
        if (autoScroll && activeIdx >= 0 && activeIdx != lastActiveLyricIndex) {
            lastActiveLyricIndex = activeIdx
            if (isLyricsOpen && binding.rvStyle5Lyrics.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                val targetOffset = (binding.rvStyle5Lyrics.height * 0.25f).toInt().coerceAtLeast(0)
                val firstVisible = lyricsLayoutManager.findFirstVisibleItemPosition()
                if (!reduceAnimations() && firstVisible >= 0 && abs(activeIdx - firstVisible) <= 5) {
                    val scroller = object : LinearSmoothScroller(context) {
                        override fun calculateDtToFit(
                            viewStart: Int,
                            viewEnd: Int,
                            boxStart: Int,
                            boxEnd: Int,
                            snapPreference: Int
                        ): Int = (boxStart + targetOffset) - viewStart

                        override fun calculateSpeedPerPixel(dm: android.util.DisplayMetrics): Float =
                            110f / dm.densityDpi
                    }
                    scroller.targetPosition = activeIdx
                    lyricsLayoutManager.startSmoothScroll(scroller)
                } else {
                    lyricsLayoutManager.scrollToPositionWithOffset(activeIdx, targetOffset)
                }
            }
        } else if (activeIdx >= 0) {
            lastActiveLyricIndex = activeIdx
        }
    }

    private fun syncVisualizerDrawerSelection(enabled: Boolean, style: HarmoniaVisualizerStyle) {
        isSyncingVisualizerUi = true
        if (binding.switchStyle5Visualizer.isChecked != enabled) {
            binding.switchStyle5Visualizer.isChecked = enabled
        }
        isSyncingVisualizerUi = false

        val cards = listOf(
            HarmoniaVisualizerStyle.ARMONIA to binding.cardStyle5VisArmonia,
            HarmoniaVisualizerStyle.REBOTE to binding.cardStyle5VisRebote,
            HarmoniaVisualizerStyle.ASCENSO to binding.cardStyle5VisAscenso,
            HarmoniaVisualizerStyle.FLUJO to binding.cardStyle5VisFlujo
        )
        cards.forEach { (itemStyle, cardView) ->
            val selected = itemStyle == style
            cardView.setBackgroundResource(
                if (selected) R.drawable.bg_style5_card_selected else R.drawable.bg_style5_card_normal
            )
            cardView.alpha = if (enabled) 1f else 0.55f
        }
    }

    private fun syncQueueTransportPills(shuffleActive: Boolean, repeatMode: Int) {
        val activeBg = ColorStateList.valueOf(Color.WHITE)
        val inactiveBg = ColorStateList.valueOf(0x20FFFFFF)

        binding.btnStyle5QueueShuffle.backgroundTintList = if (shuffleActive) activeBg else inactiveBg
        val shuffleTint = if (shuffleActive) Color.BLACK else Color.WHITE
        binding.ivStyle5QueueShuffleIcon.imageTintList = ColorStateList.valueOf(shuffleTint)
        binding.tvStyle5QueueShuffle.setTextColor(shuffleTint)

        val repeatActive = repeatMode != Player.REPEAT_MODE_OFF
        binding.btnStyle5QueueRepeat.backgroundTintList = if (repeatActive) activeBg else inactiveBg
        val repeatTint = if (repeatActive) Color.BLACK else Color.WHITE
        binding.ivStyle5QueueRepeatIcon.setImageResource(
            if (repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        binding.ivStyle5QueueRepeatIcon.imageTintList = ColorStateList.valueOf(repeatTint)
        binding.tvStyle5QueueRepeat.setTextColor(repeatTint)
    }

    private fun showAutoScrollBanner(enabled: Boolean) {
        val banner = binding.tvStyle5LyricsBanner
        banner.removeCallbacks(hideBannerRunnable)
        banner.animate().cancel()
        banner.text = context.getString(
            if (enabled) R.string.style5_lyrics_autoscroll_on else R.string.style5_lyrics_autoscroll_off
        )
        banner.alpha = 0f
        banner.visibility = View.VISIBLE
        banner.animate().alpha(1f).setDuration(180L).start()
        banner.postDelayed(hideBannerRunnable, 2300L)
    }

    private fun showOptionsSheet() {
        val track = currentTrackRef ?: return
        val dialog = BottomSheetDialog(context)
        val optBinding = BottomSheetStyle5OptionsBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(optBinding.root)
        (optBinding.root.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)

        optBinding.ivStyle5OptArt.load(track.parsedArtworkUri()) {
            size(128, 128)
            crossfade(160)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        optBinding.tvStyle5OptTitle.text = track.title
        optBinding.tvStyle5OptArtist.text = track.artist

        optBinding.rowStyle5OptPlaylist.setOnClickListener {
            dialog.dismiss()
            onAddToPlaylist(track)
        }
        optBinding.rowStyle5OptShare.setOnClickListener {
            dialog.dismiss()
            shareTrack(track)
        }
        optBinding.rowStyle5OptVisualizer.setOnClickListener {
            dialog.dismiss()
            setVisualizerSheetOpen(true)
        }

        fun renderSheetDownloadRow() {
            val activeTrack = currentTrackRef?.takeIf { it.id == track.id } ?: track
            val accent = latestPalette?.accent ?: 0xFFA32D44.toInt()
            val progress = latestDownloadProgress[activeTrack.id]
            val isDownloading = activeTrack.id in latestDownloadingIds || progress != null
            when {
                activeTrack.sourceType == AudioSourceType.LOCAL -> {
                    optBinding.tvStyle5OptDownload.text = context.getString(R.string.style2_menu_local_available)
                    optBinding.ivStyle5OptDownload.setImageResource(R.drawable.ic_check)
                    optBinding.ivStyle5OptDownload.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                    optBinding.thinStyle5OptDownloadProgress.visibility = View.GONE
                }
                isDownloading -> {
                    val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                    val pct = (fraction * 100f).toInt().coerceIn(0, 99)
                    optBinding.tvStyle5OptDownload.text = context.getString(R.string.style5_menu_download_progress_fmt, pct)
                    optBinding.ivStyle5OptDownload.setImageResource(R.drawable.ic_download)
                    optBinding.ivStyle5OptDownload.imageTintList = ColorStateList.valueOf(accent)
                    optBinding.thinStyle5OptDownloadProgress.visibility = View.VISIBLE
                    optBinding.thinStyle5OptDownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = accent)
                    optBinding.thinStyle5OptDownloadProgress.setProgress(fraction)
                }
                activeTrack.isCachedOffline -> {
                    optBinding.tvStyle5OptDownload.text = context.getString(R.string.style2_menu_downloaded_remove)
                    optBinding.ivStyle5OptDownload.setImageResource(R.drawable.ic_check)
                    optBinding.ivStyle5OptDownload.imageTintList = ColorStateList.valueOf(accent)
                    optBinding.thinStyle5OptDownloadProgress.visibility = View.GONE
                }
                else -> {
                    optBinding.tvStyle5OptDownload.text = context.getString(R.string.style2_menu_download_track)
                    optBinding.ivStyle5OptDownload.setImageResource(R.drawable.ic_download)
                    optBinding.ivStyle5OptDownload.imageTintList = ColorStateList.valueOf(Color.WHITE)
                    optBinding.thinStyle5OptDownloadProgress.visibility = View.GONE
                }
            }
        }
        renderSheetDownloadRow()
        activeOptionsSheetUpdater = {
            if (dialog.isShowing) renderSheetDownloadRow()
        }
        dialog.setOnDismissListener { activeOptionsSheetUpdater = null }

        optBinding.rowStyle5OptDownload.setOnClickListener {
            dialog.dismiss()
            onToggleDownloadTrack(track)
        }
        optBinding.rowStyle5OptEffects.setOnClickListener {
            dialog.dismiss()
            onOpenAudioEffects(false)
        }
        optBinding.rowStyle5OptTimer.setOnClickListener {
            dialog.dismiss()
            onOpenSleepTimer()
        }
        optBinding.rowStyle5OptDetails.setOnClickListener {
            dialog.dismiss()
            onOpenSongInfo()
        }

        dialog.show()
    }

    private fun shareTrack(track: Track) {
        val watchUrl = YoutubeOpenSourceProvider.extractVideoId(track.uri)?.let { vid ->
            "https://music.youtube.com/watch?v=$vid"
        }
        val message = if (!watchUrl.isNullOrBlank()) {
            "${track.title} — ${track.artist}\n$watchUrl"
        } else {
            "${track.title} — ${track.artist}"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, message)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.player_option_share)))
        }
    }

    private fun formatShortTime(ms: Long): String {
        val safeSec = (ms.coerceAtLeast(0L) / 1000L)
        val hours = safeSec / 3600L
        val minutes = (safeSec % 3600L) / 60L
        val seconds = safeSec % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    private fun reduceAnimations(): Boolean = latestState?.theme?.reduceAnimations == true

    private fun lerpColor(start: Int, end: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * f).toInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * f).toInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * f).toInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * f).toInt()
        return Color.argb(a, r, g, b)
    }
}
