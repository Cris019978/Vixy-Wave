package com.example.ui.player

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.data.repository.SyncedLyricLine
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.databinding.BottomSheetAudioDevicesBinding
import com.example.databinding.BottomSheetStyle4OptionsBinding
import com.example.databinding.LayoutPlayerStyle4Binding
import com.example.theme.PlayerVisualStyle
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.PullDownConfig
import com.example.ui.views.PullDownGestureLogic
import com.example.ui.views.TopDragHandleLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import kotlin.math.abs

/**
 * Full-Player Style 4 ("Técnico" — strictly mirrors Video 1 & Video 2):
 * - Pure `#000000` canvas, top context header ("Reproduciendo ahora" + "<Track> radio").
 * - 1:1 swipeable artwork carousel with rounded 12dp corners & zero extra overlay chrome.
 * - Title / Artist + Heart / 3-dots (`⋮`) row.
 * - Thin progress bar with elapsed, centered codec/bitrate pill (`Opus · 132 kbps`), and `-remaining`.
 * - 5-button transport row with white rounded-square Play/Pause + MorphingLoaderView.
 * - Live hardware `AudioManager.STREAM_MUSIC` volume slider + Bluetooth device sheet button.
 * - Bottom 4-icon bar: Lyrics (inline stage + mini track bar), Queue overlay, Share, Sleep Timer.
 * - Synchronized 1:1 morph support (`applyMorphProgress`) for Video 2 pull-down & mini-player expand.
 */
class PlayerStyle4Controller(
    private val binding: LayoutPlayerStyle4Binding,
    private val pullDownListener: TopDragHandleLayout.OnPullDownListener,
    private val onTogglePlayPause: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onSkipNext: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onToggleShuffle: () -> Unit,
    private val onCycleRepeat: () -> Unit,
    private val onToggleFavorite: () -> Unit,
    private val onAddToQueue: (Track) -> Unit,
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
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    var isLyricsOpen: Boolean = false
        private set

    var isQueueOpen: Boolean = false
        private set

    private var isScrubbingLocally = false
    private var isVolumeScrubbing = false
    private var currentDurationMs: Long = 0L
    private var currentTrackRef: Track? = null
    private var latestState: PlayerUiState? = null
    private var latestPalette: VeyraResolvedColors? = null
    private var latestLyricsState: LyricsLoadState = LyricsLoadState.Idle
    private var latestDownloadingIds: Set<String> = emptySet()
    private var latestDownloadProgress: Map<String, Float> = emptyMap()
    private var latestTimerSeconds: Int? = null
    private var activeOptionsSheetUpdater: (() -> Unit)? = null

    private var lastArtworkKey: String? = null
    private var lastLyricsTrackId: String? = null
    private var lastActiveLyricIndex: Int = -1
    private var lastSubmittedQueueSource: List<Track>? = null
    private var lastSubmittedQueueIdx: Int = Int.MIN_VALUE
    private var lastSubmittedQueueTrackId: String? = null
    private var lastRenderedTrackId: String? = null

    private var baseMainPadLeft = 0
    private var baseMainPadTop = 0
    private var baseMainPadRight = 0
    private var baseMainPadBottom = 0
    private var baseQueuePadLeft = 0
    private var baseQueuePadTop = 0
    private var baseQueuePadRight = 0
    private var baseQueuePadBottom = 0

    private var currentPlayButtonColor: Int = ArtworkColorExtractor.DEFAULT_STYLE4_PLAY_BUTTON_COLOR
    private var currentPlayCornerRadiusPx: Float = 30f * density
    private var lastPlayBtnIsPlaying: Boolean? = null
    private var playShapeAnimator: ValueAnimator? = null
    private var playColorAnimator: ValueAnimator? = null
    private val playButtonDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = currentPlayCornerRadiusPx
        setColor(currentPlayButtonColor)
    }

    private var anchorPosMs: Long = 0L
    private var anchorRealtimeMs: Long = 0L
    private var anchorSpeed: Float = 1.0f
    private var isSweepLoopRunning: Boolean = false
    private val sweepFrameRunnable = object : Runnable {
        override fun run() {
            if (!isSweepLoopRunning) return
            if (!binding.playerStyleFourContainer.isAttachedToWindow ||
                binding.playerStyleFourContainer.visibility != View.VISIBLE ||
                latestState?.playback?.isPlaying != true
            ) {
                isSweepLoopRunning = false
                return
            }
            syncLiveLyricsWithPosition(computeInterpolatedPositionMs())
            binding.playerStyleFourContainer.postOnAnimation(this)
        }
    }

    private val queueAdapter = Style2QueueAdapter(
        onPlayItem = { row ->
            onPlayQueueIndex(row.originalIndex)
            setQueueOpen(false)
        },
        onMoveUpItem = { row -> onMoveQueueUp(row.originalIndex) },
        onRemoveItem = { row -> onRemoveQueueAt(row.originalIndex) }
    )

    private val lyricsAdapter = Style4LyricsAdapter { line ->
        onSeekTo(line.timeMs.coerceAtLeast(0L))
    }
    private val lyricsLayoutManager = LinearLayoutManager(context)

    init {
        baseMainPadLeft = binding.style4MainStage.paddingLeft
        baseMainPadTop = binding.style4MainStage.paddingTop
        baseMainPadRight = binding.style4MainStage.paddingRight
        baseMainPadBottom = binding.style4MainStage.paddingBottom
        baseQueuePadLeft = binding.style4QueueOverlay.paddingLeft
        baseQueuePadTop = binding.style4QueueOverlay.paddingTop
        baseQueuePadRight = binding.style4QueueOverlay.paddingRight
        baseQueuePadBottom = binding.style4QueueOverlay.paddingBottom

        binding.btnStyle4PlayPause.background = playButtonDrawable
        binding.tvStyle4InlineLyric.setSweepColors(0x66FFFFFF, Color.WHITE)
        binding.carouselStyle4Artwork.setCornerRadiusDp(12f)
        binding.carouselStyle4Artwork.onSwipeTrackListener = { toNext ->
            if (toNext) onSkipNext() else onSkipPrevious()
        }

        setupRecyclerViews()
        setupListeners()
        syncSystemVolume()
    }

    fun applyEdgeToEdgeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        binding.style4MainStage.updatePadding(
            left = baseMainPadLeft + left,
            top = baseMainPadTop + top,
            right = baseMainPadRight + right,
            bottom = baseMainPadBottom + bottom
        )
        binding.style4QueueOverlay.updatePadding(
            left = baseQueuePadLeft + left,
            top = baseQueuePadTop + top,
            right = baseQueuePadRight + right,
            bottom = baseQueuePadBottom + bottom
        )
    }

    fun applyArtworkPalette(palette: ArtworkAmbientPalette?) {
        val targetColor = ArtworkColorExtractor.extractStyle4PlayButtonColor(palette)
        if (targetColor == currentPlayButtonColor) return
        playColorAnimator?.cancel()
        if (reduceAnimations() || binding.playerStyleFourContainer.visibility != View.VISIBLE) {
            currentPlayButtonColor = targetColor
            playButtonDrawable.setColor(targetColor)
            binding.btnStyle4PlayPause.invalidate()
            return
        }
        val startColor = currentPlayButtonColor
        playColorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val blended = lerpColor(startColor, targetColor, f)
                currentPlayButtonColor = blended
                playButtonDrawable.setColor(blended)
            }
            start()
        }
    }

    private fun setupRecyclerViews() {
        binding.rvStyle4Queue.layoutManager = LinearLayoutManager(context)
        binding.rvStyle4Queue.adapter = queueAdapter
        binding.rvStyle4Lyrics.layoutManager = lyricsLayoutManager
        binding.rvStyle4Lyrics.adapter = lyricsAdapter
        binding.rvStyle4Lyrics.itemAnimator = null
    }

    private fun setupListeners() {
        // Video 2 Pull-Down anywhere except SeekBars / Bottom interactive buttons
        val pullConfig = PullDownConfig(
            touchSlopMultiplier = 1.6f,
            verticalBiasRatio = 1.45f
        )
        val seekExclusionPx = (16f * density).toInt()
        binding.playerStyleFourContainer.setPullDownConfig(pullConfig)
        binding.playerStyleFourContainer.setCanStartPullPredicate { localX, localY ->
            !isOverlayOpen() &&
                !binding.playerStyleFourContainer.isTouchInsideDescendant(
                    binding.seekStyle4Progress,
                    localX,
                    localY,
                    seekExclusionPx
                ) &&
                !binding.playerStyleFourContainer.isTouchInsideDescendant(
                    binding.seekStyle4Volume,
                    localX,
                    localY,
                    seekExclusionPx
                ) &&
                !binding.playerStyleFourContainer.isTouchInsideDescendant(
                    binding.style4BottomBar,
                    localX,
                    localY,
                    0
                )
        }
        binding.playerStyleFourContainer.setOnPullDownListener(pullDownListener)

        // Meta & Actions
        binding.tvStyle4Artist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }
        binding.tvStyle4InlineLyric.setOnClickListener {
            setLyricsOpen(true)
        }
        binding.tvStyle4LyricsArtist.setOnClickListener {
            currentTrackRef?.let(onOpenArtistProfile)
        }
        binding.btnStyle4Download.setOnClickListener {
            currentTrackRef?.let(onToggleDownloadTrack)
        }
        binding.btnStyle4Favorite.setOnClickListener { onToggleFavorite() }
        binding.btnStyle4More.setOnClickListener { showStyle4OptionsSheet() }
        binding.btnStyle4LyricsMore.setOnClickListener { showStyle4OptionsSheet() }
        binding.btnStyle4QueueCurMore.setOnClickListener { showStyle4OptionsSheet() }

        // Transport
        binding.btnStyle4Shuffle.setOnClickListener { onToggleShuffle() }
        binding.btnStyle4Previous.setOnClickListener { onSkipPrevious() }
        binding.btnStyle4PlayPause.setOnClickListener { onTogglePlayPause() }
        binding.btnStyle4Next.setOnClickListener { onSkipNext() }
        binding.btnStyle4Repeat.setOnClickListener { onCycleRepeat() }

        // Progress Scrubber
        binding.seekStyle4Progress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentDurationMs <= 0L) return
                val previewPos = ((progress / 1000.0) * currentDurationMs).toLong().coerceIn(0L, currentDurationMs)
                binding.tvStyle4Elapsed.text = VeyraTimeFormatter.formatElapsed(previewPos)
                binding.tvStyle4Remaining.text = VeyraTimeFormatter.formatRemaining(previewPos, currentDurationMs)
                syncLiveLyricsWithPosition(previewPos)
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
                anchorPosMs = targetMs
                anchorRealtimeMs = SystemClock.elapsedRealtime()
                syncLiveLyricsWithPosition(targetMs)
                onSeekTo(targetMs)
            }
        })

        // Hardware Volume Scrubber + Bluetooth Sheet
        binding.seekStyle4Volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val am = audioManager ?: return
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val targetVol = ((progress / 100f) * maxVol).toInt().coerceIn(0, maxVol)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isVolumeScrubbing = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isVolumeScrubbing = false
            }
        })
        binding.btnStyle4Bluetooth.setOnClickListener { showAudioOutputDevicesSheet() }

        // Bottom 4 Icons
        binding.btnStyle4Lyrics.setOnClickListener { setLyricsOpen(!isLyricsOpen) }
        binding.btnStyle4LyricsClose.setOnClickListener { setLyricsOpen(false) }
        binding.btnStyle4LyricsRetry.setOnClickListener {
            lastLyricsTrackId = currentTrackRef?.id
            onLoadLyrics()
        }
        binding.btnStyle4Queue.setOnClickListener { setQueueOpen(!isQueueOpen) }
        binding.btnStyle4Share.setOnClickListener {
            currentTrackRef?.let(::shareTrack)
        }
        binding.btnStyle4Timer.setOnClickListener { handleSleepTimerButtonClick() }

        // Queue Overlay Controls & Pull-Down
        binding.btnStyle4QueueClear.setOnClickListener { onClearUpcomingQueue() }
        binding.btnStyle4QueueShuffle.setOnClickListener { onToggleShuffle() }
        binding.btnStyle4QueueRepeat.setOnClickListener { onCycleRepeat() }

        val queuePullConfig = PullDownConfig(
            touchSlopMultiplier = 0.78f,
            verticalBiasRatio = 1.20f
        )
        binding.style4QueueOverlay.setPullDownConfig(queuePullConfig)
        binding.style4QueueOverlay.setCanStartPullPredicate { localX, localY ->
            isQueueOpen && (
                !binding.style4QueueOverlay.isTouchInsideDescendant(
                    binding.rvStyle4Queue,
                    localX,
                    localY
                ) || !binding.rvStyle4Queue.canScrollVertically(-1)
            )
        }
        binding.style4QueueOverlay.setOnPullDownListener(object : TopDragHandleLayout.OnPullDownListener {
            override fun onPullProgress(offsetY: Float) {
                val overlay = binding.style4QueueOverlay
                overlay.animate().cancel()
                overlay.translationY = offsetY
                val fadeDenominator = (overlay.height.toFloat() * 0.58f).coerceAtLeast(180f * density)
                val progress = (offsetY / fadeDenominator).coerceIn(0f, 1f)
                overlay.alpha = 1f - 0.22f * progress
            }

            override fun onPullReleased(offsetY: Float, velocityY: Float) {
                val overlay = binding.style4QueueOverlay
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
    }

    fun syncSystemVolume() {
        if (isVolumeScrubbing) return
        val am = audioManager ?: return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val pct = ((curVol.toFloat() / maxVol.toFloat()) * 100f).toInt().coerceIn(0, 100)
        if (binding.seekStyle4Volume.progress != pct) {
            binding.seekStyle4Volume.progress = pct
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
        syncSweepLoopState()
    }

    fun setLyricsOpen(open: Boolean, animate: Boolean = true) {
        if (isLyricsOpen == open && animate) return
        isLyricsOpen = open
        onOverlayVisibilityChanged()

        val shouldAnimate = animate && !reduceAnimations()
        val lyricsStage = binding.style4LyricsStage
        val topHeader = binding.style4TopContextHeader
        val artworkStage = binding.style4ArtworkStage
        val metaRow = binding.style4MetaRow

        lyricsStage.animate().cancel()
        topHeader.animate().cancel()
        artworkStage.animate().cancel()
        metaRow.animate().cancel()

        if (open) {
            if (lyricsStage.visibility != View.VISIBLE) {
                lyricsStage.alpha = 0f
                lyricsStage.translationY = 18f * density
                lyricsStage.visibility = View.VISIBLE
            }
            if (shouldAnimate) {
                topHeader.animate().alpha(0f).setDuration(140L).withEndAction {
                    if (isLyricsOpen) topHeader.visibility = View.INVISIBLE
                }.start()
                artworkStage.animate().alpha(0f).setDuration(160L).withEndAction {
                    if (isLyricsOpen) artworkStage.visibility = View.INVISIBLE
                }.start()
                metaRow.animate().alpha(0f).setDuration(150L).withEndAction {
                    if (isLyricsOpen) metaRow.visibility = View.INVISIBLE
                }.start()
                lyricsStage.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(230L)
                    .setInterpolator(fluidInterpolator)
                    .start()
            } else {
                topHeader.visibility = View.INVISIBLE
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
            syncLiveLyricsWithPosition(computeInterpolatedPositionMs())
        } else {
            topHeader.visibility = View.VISIBLE
            artworkStage.visibility = View.VISIBLE
            metaRow.visibility = View.VISIBLE
            if (shouldAnimate) {
                topHeader.animate().alpha(1f).setDuration(200L).setInterpolator(fluidInterpolator).start()
                artworkStage.animate().alpha(1f).setDuration(220L).setInterpolator(fluidInterpolator).start()
                metaRow.animate().alpha(1f).setDuration(210L).setInterpolator(fluidInterpolator).start()
                if (lyricsStage.visibility == View.VISIBLE) {
                    lyricsStage.animate()
                        .alpha(0f)
                        .translationY(14f * density)
                        .setDuration(150L)
                        .withEndAction {
                            if (!isLyricsOpen) lyricsStage.visibility = View.GONE
                        }
                        .start()
                }
            } else {
                topHeader.alpha = 1f
                artworkStage.alpha = 1f
                metaRow.alpha = 1f
                lyricsStage.visibility = View.GONE
            }
        }
        syncLyricsButtonHighlight()
        syncSweepLoopState()
    }

    fun setQueueOpen(open: Boolean, animate: Boolean = true) {
        if (isQueueOpen == open && animate) return
        isQueueOpen = open
        onOverlayVisibilityChanged()

        val overlay = binding.style4QueueOverlay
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
                    .setDuration(250L)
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
                    .setDuration(180L)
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

    /**
     * Drives the 1:1 Video 2 pull-down / expand morph on Style 4's internal layers without
     * squishing the 1:1 album cover vertically. [progress] goes from 0f (full player) to 1f (mini-player).
     */
    fun applyMorphProgress(
        progress: Float,
        targetArtCenterXInOverlay: Float,
        targetArtCenterYInOverlay: Float,
        targetArtSizePx: Float
    ) {
        val p = progress.coerceIn(0f, 1f)
        val fadeAlpha = computeStyle4ControlsFadeAlpha(p)
        val slideDown = p * 20f * density

        if (!isLyricsOpen) {
            binding.style4TopContextHeader.alpha = fadeAlpha
            binding.style4TopContextHeader.translationY = slideDown * 0.5f
            binding.style4MetaRow.alpha = fadeAlpha
            binding.style4MetaRow.translationY = slideDown
        } else {
            binding.style4LyricsStage.alpha = fadeAlpha
        }
        binding.style4ScrubberSection.alpha = fadeAlpha
        binding.style4ScrubberSection.translationY = slideDown
        binding.style4TransportRow.alpha = fadeAlpha
        binding.style4TransportRow.translationY = slideDown
        binding.style4VolumeRow.alpha = fadeAlpha
        binding.style4VolumeRow.translationY = slideDown
        binding.style4BottomBar.alpha = fadeAlpha
        binding.style4BottomBar.translationY = slideDown

        val art = binding.carouselStyle4Artwork
        val stage = binding.style4ArtworkStage
        val artW = art.width.toFloat()
        val artH = art.height.toFloat()
        if (artW > 0f && artH > 0f && !isLyricsOpen) {
            val artCenterX = stage.left + art.left + artW * 0.5f
            val artCenterY = stage.top + art.top + artH * 0.5f
            val targetScale = (targetArtSizePx / artW).coerceIn(0.08f, 1f)
            val uniformScale = lerp(1f, targetScale, p)
            art.scaleX = uniformScale
            art.scaleY = uniformScale
            art.translationX = lerp(0f, targetArtCenterXInOverlay - artCenterX, p)
            art.translationY = lerp(0f, targetArtCenterYInOverlay - artCenterY, p)
            art.setCornerRadiusDp(lerp(12f, 10f, p))
            art.isSwipeEnabled = p < 0.02f
        }
    }

    fun resetMorphVisuals() {
        val headerAlpha = if (isLyricsOpen) 0f else 1f
        binding.style4TopContextHeader.alpha = headerAlpha
        binding.style4TopContextHeader.translationY = 0f
        binding.style4MetaRow.alpha = headerAlpha
        binding.style4MetaRow.translationY = 0f
        binding.style4LyricsStage.alpha = if (isLyricsOpen) 1f else 0f
        binding.style4ScrubberSection.alpha = 1f
        binding.style4ScrubberSection.translationY = 0f
        binding.style4TransportRow.alpha = 1f
        binding.style4TransportRow.translationY = 0f
        binding.style4VolumeRow.alpha = 1f
        binding.style4VolumeRow.translationY = 0f
        binding.style4BottomBar.alpha = 1f
        binding.style4BottomBar.translationY = 0f

        binding.carouselStyle4Artwork.apply {
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            setCornerRadiusDp(12f)
            isSwipeEnabled = true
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
        anchorPosMs = positionMs
        anchorRealtimeMs = SystemClock.elapsedRealtime()
        anchorSpeed = state.playback.playbackSpeed

        // Cover-adapted Circle (paused) <-> Rounded-Square (playing) Play/Pause + Loader
        val loading = state.showMorphingLoader
        val isPlaying = state.playback.isPlaying
        syncPlayButtonShape(isPlaying)
        if (loading) {
            if (binding.ivStyle4PlayPauseIcon.visibility != View.GONE) {
                binding.ivStyle4PlayPauseIcon.visibility = View.GONE
            }
            if (binding.style4PlayMorphLoader.visibility != View.VISIBLE) {
                binding.style4PlayMorphLoader.visibility = View.VISIBLE
            }
            binding.style4PlayMorphLoader.setLoading(true)
            binding.style4PlayMorphLoader.setAccentColor(Color.BLACK)
        } else {
            binding.style4PlayMorphLoader.setLoading(false)
            if (binding.style4PlayMorphLoader.visibility != View.GONE) {
                binding.style4PlayMorphLoader.visibility = View.GONE
            }
            if (binding.ivStyle4PlayPauseIcon.visibility != View.VISIBLE) {
                binding.ivStyle4PlayPauseIcon.visibility = View.VISIBLE
            }
            binding.ivStyle4PlayPauseIcon.setImageResource(
                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )
        }

        // Progress & Timestamps (-remaining)
        if (!isScrubbingLocally) {
            binding.seekStyle4Progress.progress = if (durationMs > 0L) {
                ((positionMs.toDouble() / durationMs.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
            } else {
                0
            }
            val elapsedStr = VeyraTimeFormatter.formatElapsed(positionMs)
            if (binding.tvStyle4Elapsed.text?.toString() != elapsedStr) {
                binding.tvStyle4Elapsed.text = elapsedStr
            }
            val remainingStr = VeyraTimeFormatter.formatRemaining(positionMs, durationMs)
            if (binding.tvStyle4Remaining.text?.toString() != remainingStr) {
                binding.tvStyle4Remaining.text = remainingStr
            }
        }

        // Codec pill ("Opus · 132 kbps")
        val specText = formatStyle4CodecSpec(track)
        if (binding.tvStyle4CodecPill.text?.toString() != specText) {
            binding.tvStyle4CodecPill.text = specText
        }

        // Shuffle, Repeat & Queue Bottom Pills
        val shuffleActive = state.playback.shuffleEnabled
        val repeatMode = state.playback.repeatMode
        binding.btnStyle4Shuffle.imageTintList = ColorStateList.valueOf(
            if (shuffleActive) Color.WHITE else 0x88FFFFFF.toInt()
        )
        binding.btnStyle4Repeat.setImageResource(
            if (repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        binding.btnStyle4Repeat.imageTintList = ColorStateList.valueOf(
            if (repeatMode != Player.REPEAT_MODE_OFF) Color.WHITE else 0x88FFFFFF.toInt()
        )
        syncQueueTransportPills(shuffleActive, repeatMode)

        syncLyricsButtonHighlight()
        renderTimerBadge(sleepTimerSeconds)
        syncSystemVolume()

        // Swipeable Cover Carousel (lock previous swipe while playing)
        binding.carouselStyle4Artwork.reduceAnimations = state.theme.reduceAnimations
        binding.carouselStyle4Artwork.allowPreviousSwipe = !isPlaying
        val prevTrack = state.previousTrack
        val nextTrack = state.nextTrack
        if (!deferHeavyWork) {
            binding.carouselStyle4Artwork.bindTracks(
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

            val cleanAlbum = track.album.takeIf {
                it.isNotBlank() &&
                    !it.equals("YouTube Music", ignoreCase = true) &&
                    !it.equals("<unknown>", ignoreCase = true) &&
                    !it.equals("unknown", ignoreCase = true)
            }
            val contextTitle = cleanAlbum ?: context.getString(R.string.style4_radio_suffix_fmt, track.title)
            if (binding.tvStyle4ContextTitle.text?.toString() != contextTitle) {
                binding.tvStyle4ContextTitle.text = contextTitle
            }
            if (cleanAlbum != null) {
                if (binding.tvStyle4Album.text?.toString() != cleanAlbum) {
                    binding.tvStyle4Album.text = cleanAlbum
                }
                if (binding.tvStyle4Album.visibility != View.VISIBLE) {
                    binding.tvStyle4Album.visibility = View.VISIBLE
                }
                if (binding.tvStyle4LyricsAlbum.text?.toString() != cleanAlbum) {
                    binding.tvStyle4LyricsAlbum.text = cleanAlbum
                }
                if (binding.tvStyle4LyricsAlbum.visibility != View.VISIBLE) {
                    binding.tvStyle4LyricsAlbum.visibility = View.VISIBLE
                }
            } else {
                if (binding.tvStyle4Album.visibility != View.GONE) {
                    binding.tvStyle4Album.visibility = View.GONE
                }
                if (binding.tvStyle4LyricsAlbum.visibility != View.GONE) {
                    binding.tvStyle4LyricsAlbum.visibility = View.GONE
                }
            }

            val titleChanged = binding.tvStyle4Title.text?.toString() != track.title
            if (trackChanged && !state.theme.reduceAnimations) {
                binding.tvStyle4Title.animate().cancel()
                binding.tvStyle4Title.alpha = 0.25f
                if (titleChanged) {
                    binding.tvStyle4Title.text = track.title
                }
                binding.tvStyle4Title.animate().alpha(1f).setDuration(200L).start()
            } else if (titleChanged) {
                binding.tvStyle4Title.text = track.title
            }
            if (!binding.tvStyle4Title.isSelected) {
                binding.tvStyle4Title.isSelected = true
            }
            if (binding.tvStyle4Artist.text?.toString() != track.artist) {
                binding.tvStyle4Artist.text = track.artist
            }
            if (binding.tvStyle4LyricsTitle.text?.toString() != track.title) {
                binding.tvStyle4LyricsTitle.text = track.title
            }
            if (!binding.tvStyle4LyricsTitle.isSelected) {
                binding.tvStyle4LyricsTitle.isSelected = true
            }
            if (binding.tvStyle4LyricsArtist.text?.toString() != track.artist) {
                binding.tvStyle4LyricsArtist.text = track.artist
            }
            if (binding.tvStyle4QueueCurTitle.text?.toString() != track.title) {
                binding.tvStyle4QueueCurTitle.text = track.title
            }
            if (binding.tvStyle4QueueCurArtist.text?.toString() != track.artist) {
                binding.tvStyle4QueueCurArtist.text = track.artist
            }

            binding.btnStyle4Favorite.isEnabled = true
            binding.btnStyle4Favorite.setImageResource(
                if (track.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
            )
            binding.btnStyle4Favorite.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else Color.WHITE
            )
            renderInlineDownloadButton(track, palette.accent)

            val artKey = track.artworkUri ?: "__placeholder__"
            if (!deferHeavyWork && lastArtworkKey != artKey) {
                lastArtworkKey = artKey
                val artUri = track.parsedArtworkUri()
                binding.ivStyle4LyricsArt.load(artUri) {
                    size(128, 128)
                    crossfade(160)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivStyle4QueueCurArt.load(artUri) {
                    size(128, 128)
                    crossfade(160)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }

            val isStyle4Selected = state.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL
            if ((isLyricsOpen || (isStyle4Selected && state.theme.syncLyricsEnabled)) &&
                lastLyricsTrackId != track.id
            ) {
                lastLyricsTrackId = track.id
                lastActiveLyricIndex = -1
                if (binding.tvStyle4InlineLyric.visibility != View.GONE) {
                    binding.tvStyle4InlineLyric.visibility = View.GONE
                }
                onLoadLyrics()
            }
        } else {
            lastRenderedTrackId = null
            lastLyricsTrackId = null
            val emptyTitle = context.getString(R.string.empty_track_title)
            val emptyArtist = context.getString(R.string.empty_track_artist)
            if (binding.tvStyle4ContextTitle.text?.toString() != emptyTitle) {
                binding.tvStyle4ContextTitle.text = emptyTitle
            }
            binding.tvStyle4Album.visibility = View.GONE
            binding.tvStyle4LyricsAlbum.visibility = View.GONE
            binding.tvStyle4InlineLyric.visibility = View.GONE
            if (binding.tvStyle4Title.text?.toString() != emptyTitle) {
                binding.tvStyle4Title.text = emptyTitle
            }
            if (binding.tvStyle4Artist.text?.toString() != emptyArtist) {
                binding.tvStyle4Artist.text = emptyArtist
            }
            if (binding.tvStyle4QueueCurTitle.text?.toString() != emptyTitle) {
                binding.tvStyle4QueueCurTitle.text = emptyTitle
            }
            if (binding.tvStyle4QueueCurArtist.text?.toString() != emptyArtist) {
                binding.tvStyle4QueueCurArtist.text = emptyArtist
            }
            binding.btnStyle4Favorite.isEnabled = false
            binding.btnStyle4Favorite.setImageResource(R.drawable.ic_heart_outline)
            binding.btnStyle4Favorite.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            renderInlineDownloadButton(null, palette.accent)
            if (!deferHeavyWork && lastArtworkKey != "__empty__") {
                lastArtworkKey = "__empty__"
                binding.ivStyle4LyricsArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivStyle4QueueCurArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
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
            binding.tvStyle4QueueEmpty.visibility = if (upcomingRows.isEmpty()) View.VISIBLE else View.GONE
            val totalDurationMs = baseQueue.sumOf { it.durationMs.coerceAtLeast(0L) }
            binding.tvStyle4QueueSummary.text = context.getString(
                R.string.style3_queue_header_fmt,
                baseQueue.size,
                VeyraTimeFormatter.formatElapsed(totalDurationMs)
            )
        }

        if (state.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL || isLyricsOpen) {
            syncLiveLyricsWithPosition(positionMs)
        }
        syncSweepLoopState()
        activeOptionsSheetUpdater?.invoke()
    }

    private fun renderInlineDownloadButton(track: Track?, accent: Int) {
        if (track == null) {
            binding.btnStyle4Download.isEnabled = false
            binding.btnStyle4Download.setImageResource(R.drawable.ic_download)
            binding.btnStyle4Download.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.thinStyle4DownloadProgress.visibility = View.GONE
            return
        }
        binding.btnStyle4Download.isEnabled = true
        val progress = latestDownloadProgress[track.id]
        val isDownloading = track.id in latestDownloadingIds || progress != null
        when {
            track.sourceType == AudioSourceType.LOCAL -> {
                binding.btnStyle4Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle4Download.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                binding.thinStyle4DownloadProgress.visibility = View.GONE
            }
            isDownloading -> {
                val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                binding.btnStyle4Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle4Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle4DownloadProgress.visibility = View.VISIBLE
                binding.thinStyle4DownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = accent)
                binding.thinStyle4DownloadProgress.setProgress(fraction)
            }
            track.isCachedOffline -> {
                binding.btnStyle4Download.setImageResource(R.drawable.ic_check)
                binding.btnStyle4Download.imageTintList = ColorStateList.valueOf(accent)
                binding.thinStyle4DownloadProgress.visibility = View.GONE
            }
            else -> {
                binding.btnStyle4Download.setImageResource(R.drawable.ic_download)
                binding.btnStyle4Download.imageTintList = ColorStateList.valueOf(Color.WHITE)
                binding.thinStyle4DownloadProgress.visibility = View.GONE
            }
        }
    }

    private fun syncQueueTransportPills(shuffleActive: Boolean, repeatMode: Int) {
        val activeBg = ColorStateList.valueOf(Color.WHITE)
        val inactiveBg = ColorStateList.valueOf(0xFF1A1A1A.toInt())

        binding.btnStyle4QueueShuffle.backgroundTintList = if (shuffleActive) activeBg else inactiveBg
        val shuffleTint = if (shuffleActive) Color.BLACK else Color.WHITE
        binding.ivStyle4QueueShuffleIcon.imageTintList = ColorStateList.valueOf(shuffleTint)
        binding.tvStyle4QueueShuffle.setTextColor(shuffleTint)

        val repeatActive = repeatMode != Player.REPEAT_MODE_OFF
        binding.btnStyle4QueueRepeat.backgroundTintList = if (repeatActive) activeBg else inactiveBg
        val repeatTint = if (repeatActive) Color.BLACK else Color.WHITE
        binding.ivStyle4QueueRepeatIcon.setImageResource(
            if (repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        binding.ivStyle4QueueRepeatIcon.imageTintList = ColorStateList.valueOf(repeatTint)
        binding.tvStyle4QueueRepeat.setTextColor(repeatTint)
    }

    private fun renderTimerBadge(remainingSec: Int?) {
        if (remainingSec != null && remainingSec > 0) {
            binding.ivStyle4TimerIcon.visibility = View.GONE
            binding.tvStyle4TimerBadge.visibility = View.VISIBLE
            binding.tvStyle4TimerBadge.text = PlayerStyle3Controller.formatTimerCountdown(remainingSec)
            binding.btnStyle4Timer.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 100f * density
                setColor(Color.WHITE)
            }
        } else {
            binding.ivStyle4TimerIcon.visibility = View.VISIBLE
            binding.tvStyle4TimerBadge.visibility = View.GONE
            binding.btnStyle4Timer.background = null
        }
    }

    private fun syncLyricsButtonHighlight() {
        if (isLyricsOpen) {
            binding.btnStyle4Lyrics.setBackgroundResource(R.drawable.bg_style4_lyrics_active)
            binding.btnStyle4Lyrics.imageTintList = ColorStateList.valueOf(Color.WHITE)
        } else {
            binding.btnStyle4Lyrics.background = null
            binding.btnStyle4Lyrics.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
        }
    }

    fun renderLyrics(lyricsState: LyricsLoadState) {
        latestLyricsState = lyricsState
        lastActiveLyricIndex = -1

        when (lyricsState) {
            LyricsLoadState.Idle -> {
                binding.style4LyricsLoader.visibility = View.GONE
                binding.style4LyricsLoader.setLoading(false)
                binding.rvStyle4Lyrics.visibility = View.GONE
                binding.scrollStyle4LyricsPlain.visibility = View.GONE
                binding.style4LyricsEmptyGroup.visibility = View.GONE
                binding.tvStyle4InlineLyric.visibility = View.GONE
            }
            LyricsLoadState.Loading -> {
                binding.style4LyricsLoader.visibility = View.VISIBLE
                binding.style4LyricsLoader.setLoading(true)
                binding.rvStyle4Lyrics.visibility = View.GONE
                binding.scrollStyle4LyricsPlain.visibility = View.GONE
                binding.style4LyricsEmptyGroup.visibility = View.GONE
                binding.tvStyle4InlineLyric.visibility = View.GONE
            }
            is LyricsLoadState.Loaded -> {
                binding.style4LyricsLoader.visibility = View.GONE
                binding.style4LyricsLoader.setLoading(false)
                binding.style4LyricsEmptyGroup.visibility = View.GONE
                val synced = lyricsState.lyrics.syncedLines
                if (synced.isNotEmpty()) {
                    binding.rvStyle4Lyrics.visibility = View.VISIBLE
                    binding.scrollStyle4LyricsPlain.visibility = View.GONE
                    lyricsAdapter.submitList(synced)
                    syncLiveLyricsWithPosition(computeInterpolatedPositionMs())
                } else {
                    binding.rvStyle4Lyrics.visibility = View.GONE
                    binding.scrollStyle4LyricsPlain.visibility = View.VISIBLE
                    binding.tvStyle4LyricsPlain.text = lyricsState.lyrics.plainLyrics.orEmpty()
                    binding.scrollStyle4LyricsPlain.scrollTo(0, 0)
                    binding.tvStyle4InlineLyric.visibility = View.GONE
                }
            }
            is LyricsLoadState.Empty -> {
                binding.style4LyricsLoader.visibility = View.GONE
                binding.style4LyricsLoader.setLoading(false)
                binding.rvStyle4Lyrics.visibility = View.GONE
                binding.scrollStyle4LyricsPlain.visibility = View.GONE
                binding.style4LyricsEmptyGroup.visibility = View.VISIBLE
                binding.tvStyle4InlineLyric.visibility = View.GONE
            }
        }
        syncSweepLoopState()
    }

    private fun syncLiveLyricsWithPosition(positionMs: Long = latestState?.playback?.positionMs ?: 0L) {
        val loaded = latestLyricsState as? LyricsLoadState.Loaded
        val lines = loaded?.lyrics?.syncedLines.orEmpty()
        if (lines.isEmpty() || latestState?.theme?.syncLyricsEnabled != true) {
            if (binding.tvStyle4InlineLyric.visibility != View.GONE) {
                binding.tvStyle4InlineLyric.visibility = View.GONE
            }
            lyricsAdapter.resetActiveState()
            return
        }

        val safePosMs = positionMs.coerceAtLeast(0L)
        val activeIdx = PlayerStyle2Controller.findActiveLyricIndex(lines, safePosMs)
        val sweepFrac = computeLineSweepFraction(lines, activeIdx, safePosMs)

        // Single-line live preview directly below artist on main screen
        val previewLine = if (activeIdx in lines.indices) lines[activeIdx].text else lines.first().text
        if (previewLine.isNotBlank()) {
            if (binding.tvStyle4InlineLyric.visibility != View.VISIBLE) {
                binding.tvStyle4InlineLyric.visibility = View.VISIBLE
            }
            if (binding.tvStyle4InlineLyric.text?.toString() != previewLine) {
                binding.tvStyle4InlineLyric.text = previewLine
            }
            binding.tvStyle4InlineLyric.setSweepState(
                enabled = activeIdx in lines.indices,
                fraction = if (activeIdx in lines.indices) sweepFrac else 0f
            )
        } else if (binding.tvStyle4InlineLyric.visibility != View.GONE) {
            binding.tvStyle4InlineLyric.visibility = View.GONE
        }

        // Expanded progressive lyrics stage
        lyricsAdapter.updateActiveSweep(activeIdx, sweepFrac)
        if (activeIdx >= 0 && activeIdx != lastActiveLyricIndex) {
            lastActiveLyricIndex = activeIdx
            if (isLyricsOpen && binding.rvStyle4Lyrics.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                val targetOffset = (binding.rvStyle4Lyrics.height * 0.24f).toInt().coerceAtLeast(0)
                val firstVisible = lyricsLayoutManager.findFirstVisibleItemPosition()
                if (!reduceAnimations() && firstVisible >= 0 && abs(activeIdx - firstVisible) <= 5) {
                    val smoothScroller = object : LinearSmoothScroller(context) {
                        override fun calculateDtToFit(
                            viewStart: Int,
                            viewEnd: Int,
                            boxStart: Int,
                            boxEnd: Int,
                            snapPreference: Int
                        ): Int = (boxStart + targetOffset) - viewStart

                        override fun calculateSpeedPerPixel(displayMetrics: android.util.DisplayMetrics): Float =
                            115f / displayMetrics.densityDpi
                    }
                    smoothScroller.targetPosition = activeIdx
                    lyricsLayoutManager.startSmoothScroll(smoothScroller)
                } else {
                    lyricsLayoutManager.scrollToPositionWithOffset(activeIdx, targetOffset)
                }
            }
        }
    }

    private fun computeInterpolatedPositionMs(): Long {
        val state = latestState ?: return 0L
        if (!state.playback.isPlaying || isScrubbingLocally) {
            return state.playback.positionMs.coerceAtLeast(0L)
        }
        val elapsed = (SystemClock.elapsedRealtime() - anchorRealtimeMs).coerceIn(0L, 1_000L)
        val estimated = anchorPosMs + (elapsed * anchorSpeed).toLong()
        val cap = currentDurationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        return estimated.coerceIn(0L, cap)
    }

    private fun syncSweepLoopState() {
        val state = latestState
        val syncedAvailable = (latestLyricsState as? LyricsLoadState.Loaded)?.lyrics?.syncedLines?.isNotEmpty() == true
        val shouldRun = state != null &&
            state.playback.isPlaying &&
            state.theme.syncLyricsEnabled &&
            state.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL &&
            syncedAvailable &&
            binding.playerStyleFourContainer.isAttachedToWindow &&
            binding.playerStyleFourContainer.visibility == View.VISIBLE
        if (shouldRun && !isSweepLoopRunning) {
            isSweepLoopRunning = true
            binding.playerStyleFourContainer.postOnAnimation(sweepFrameRunnable)
        } else if (!shouldRun && isSweepLoopRunning) {
            isSweepLoopRunning = false
            binding.playerStyleFourContainer.removeCallbacks(sweepFrameRunnable)
        }
    }

    private fun syncPlayButtonShape(isPlaying: Boolean) {
        val targetRadiusPx = (if (isPlaying) 16f else 30f) * density
        val prev = lastPlayBtnIsPlaying
        lastPlayBtnIsPlaying = isPlaying
        if (prev == null || reduceAnimations()) {
            playShapeAnimator?.cancel()
            currentPlayCornerRadiusPx = targetRadiusPx
            playButtonDrawable.cornerRadius = targetRadiusPx
            return
        }
        if (prev == isPlaying) return
        playShapeAnimator?.cancel()
        val startRadius = currentPlayCornerRadiusPx
        playShapeAnimator = ValueAnimator.ofFloat(startRadius, targetRadiusPx).apply {
            duration = 190L
            interpolator = fluidInterpolator
            addUpdateListener { anim ->
                val radius = anim.animatedValue as Float
                currentPlayCornerRadiusPx = radius
                playButtonDrawable.cornerRadius = radius
            }
            start()
        }
    }

    private fun lerpColor(start: Int, end: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * t).toInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * t).toInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * t).toInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun handleSleepTimerButtonClick() {
        val activeSeconds = latestTimerSeconds
        if (activeSeconds != null && activeSeconds > 0) {
            val formatted = PlayerStyle3Controller.formatTimerCountdown(activeSeconds)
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

    private fun showStyle4OptionsSheet() {
        val track = currentTrackRef ?: return
        val dialog = BottomSheetDialog(context, R.style.Theme_Vixy_BottomSheetDialog)
        val sheet = BottomSheetStyle4OptionsBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(sheet.root)

        sheet.ivStyle4OptArt.load(track.parsedArtworkUri()) {
            size(128, 128)
            crossfade(160)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        sheet.tvStyle4OptTitle.text = track.title
        sheet.tvStyle4OptArtist.text = track.artist
        sheet.tvStyle4OptExtArtistSub.text = track.artist

        val accent = latestPalette?.accent ?: Color.WHITE
        var favState = track.isFavorite
        fun renderSheetFav() {
            sheet.btnStyle4OptFav.setImageResource(
                if (favState) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
            )
            sheet.btnStyle4OptFav.imageTintList = ColorStateList.valueOf(
                if (favState) accent else Color.WHITE
            )
        }
        renderSheetFav()
        sheet.btnStyle4OptFav.setOnClickListener {
            favState = !favState
            renderSheetFav()
            onToggleFavorite()
        }

        val speed = latestState?.playback?.playbackSpeed ?: 1.0f
        sheet.tvStyle4OptSpeedVal.text = String.format(Locale.US, "%.2fx", speed).replace(".00x", ".0x")

        val timerSec = latestTimerSeconds
        sheet.tvStyle4OptTimerLabel.text = if (timerSec != null && timerSec > 0) {
            PlayerStyle3Controller.formatTimerCountdown(timerSec)
        } else {
            context.getString(R.string.style4_opt_timer)
        }

        fun renderSheetDownloadRow() {
            val activeTrack = currentTrackRef?.takeIf { it.id == track.id } ?: track
            val currentAccent = latestPalette?.accent ?: Color.WHITE
            val progress = latestDownloadProgress[activeTrack.id]
            val isDownloading = activeTrack.id in latestDownloadingIds || progress != null
            when {
                activeTrack.sourceType == AudioSourceType.LOCAL -> {
                    sheet.tvStyle4OptDownloadTitle.text = context.getString(R.string.style2_menu_local_available)
                    sheet.tvStyle4OptDownloadSub.visibility = View.GONE
                    sheet.ivStyle4OptDownload.setImageResource(R.drawable.ic_check)
                    sheet.ivStyle4OptDownload.imageTintList = ColorStateList.valueOf(0xB8FFFFFF.toInt())
                    sheet.thinStyle4OptDownloadProgress.visibility = View.GONE
                }
                isDownloading -> {
                    val fraction = (progress ?: 0.02f).coerceIn(0.02f, 0.99f)
                    val pct = (fraction * 100f).toInt().coerceIn(0, 99)
                    sheet.tvStyle4OptDownloadTitle.text = context.getString(R.string.style5_menu_download_progress_fmt, pct)
                    sheet.tvStyle4OptDownloadSub.visibility = View.VISIBLE
                    sheet.ivStyle4OptDownload.setImageResource(R.drawable.ic_download)
                    sheet.ivStyle4OptDownload.imageTintList = ColorStateList.valueOf(currentAccent)
                    sheet.thinStyle4OptDownloadProgress.visibility = View.VISIBLE
                    sheet.thinStyle4OptDownloadProgress.setColors(trackColor = 0x44FFFFFF, fillColor = currentAccent)
                    sheet.thinStyle4OptDownloadProgress.setProgress(fraction)
                }
                activeTrack.isCachedOffline -> {
                    sheet.tvStyle4OptDownloadTitle.text = context.getString(R.string.style2_menu_downloaded_remove)
                    sheet.tvStyle4OptDownloadSub.visibility = View.GONE
                    sheet.ivStyle4OptDownload.setImageResource(R.drawable.ic_check)
                    sheet.ivStyle4OptDownload.imageTintList = ColorStateList.valueOf(currentAccent)
                    sheet.thinStyle4OptDownloadProgress.visibility = View.GONE
                }
                else -> {
                    sheet.tvStyle4OptDownloadTitle.text = context.getString(R.string.style4_download)
                    sheet.tvStyle4OptDownloadSub.visibility = View.VISIBLE
                    sheet.ivStyle4OptDownload.setImageResource(R.drawable.ic_download)
                    sheet.ivStyle4OptDownload.imageTintList = ColorStateList.valueOf(0xBAFFFFFF.toInt())
                    sheet.thinStyle4OptDownloadProgress.visibility = View.GONE
                }
            }
        }
        renderSheetDownloadRow()
        activeOptionsSheetUpdater = {
            if (dialog.isShowing) renderSheetDownloadRow()
        }
        dialog.setOnDismissListener { activeOptionsSheetUpdater = null }

        // 4 Top Tiles
        sheet.tileStyle4OptPlaylist.setOnClickListener {
            dialog.dismiss()
            onAddToPlaylist(track)
        }
        sheet.tileStyle4OptShare.setOnClickListener {
            dialog.dismiss()
            shareTrack(track)
        }
        sheet.tileStyle4OptRadio.setOnClickListener {
            dialog.dismiss()
            onStartSimilarWave()
        }
        sheet.tileStyle4OptTimer.setOnClickListener {
            dialog.dismiss()
            handleSleepTimerButtonClick()
        }

        // Page 1 Actions
        sheet.rowStyle4OptArtist.setOnClickListener {
            dialog.dismiss()
            onOpenArtistProfile(track)
        }
        sheet.rowStyle4OptCopyLink.setOnClickListener {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val url = YoutubeOpenSourceProvider.extractVideoId(track.uri)?.let { vid ->
                "https://music.youtube.com/watch?v=$vid"
            } ?: "${track.title} — ${track.artist}"
            clipboard?.setPrimaryClip(ClipData.newPlainText("Vixy Link", url))
            Toast.makeText(context, R.string.style4_link_copied, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        sheet.rowStyle4OptEq.setOnClickListener {
            dialog.dismiss()
            onOpenAudioEffects(true)
        }
        sheet.rowStyle4OptSpeed.setOnClickListener {
            dialog.dismiss()
            onOpenAudioEffects(false)
        }

        // Page 1 <-> Page 2 Toggle
        sheet.rowStyle4OptMoreActions.setOnClickListener {
            if (!reduceAnimations()) {
                val rootGroup = sheet.root.getChildAt(0) as? ViewGroup
                if (rootGroup != null) {
                    TransitionManager.beginDelayedTransition(
                        rootGroup,
                        TransitionSet().addTransition(Fade()).setDuration(180L)
                    )
                }
            }
            sheet.style4OptPageMain.visibility = View.GONE
            sheet.style4OptPageExtended.visibility = View.VISIBLE
        }
        sheet.rowStyle4OptLessActions.setOnClickListener {
            if (!reduceAnimations()) {
                val rootGroup = sheet.root.getChildAt(0) as? ViewGroup
                if (rootGroup != null) {
                    TransitionManager.beginDelayedTransition(
                        rootGroup,
                        TransitionSet().addTransition(Fade()).setDuration(180L)
                    )
                }
            }
            sheet.style4OptPageExtended.visibility = View.GONE
            sheet.style4OptPageMain.visibility = View.VISIBLE
        }

        // Page 2 Actions
        sheet.rowStyle4OptAddQueue.setOnClickListener {
            dialog.dismiss()
            onAddToQueue(track)
        }
        sheet.rowStyle4OptDownload.setOnClickListener {
            dialog.dismiss()
            onToggleDownloadTrack(track)
        }
        sheet.rowStyle4OptExtArtist.setOnClickListener {
            dialog.dismiss()
            onOpenArtistProfile(track)
        }
        sheet.rowStyle4OptDetails.setOnClickListener {
            dialog.dismiss()
            onOpenSongInfo()
        }

        dialog.show()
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

    private fun reduceAnimations(): Boolean = latestState?.theme?.reduceAnimations == true

    companion object {
        internal fun formatStyle4CodecSpec(track: Track?): String {
            if (track == null) return "AUDIO"
            val rawCodec = track.codec.trim().ifBlank { "AUDIO" }
            val codecLabel = when {
                rawCodec.equals("OPUS", ignoreCase = true) -> "Opus"
                rawCodec.equals("FLAC", ignoreCase = true) -> "FLAC"
                rawCodec.equals("M4A", ignoreCase = true) -> "M4A"
                rawCodec.equals("AAC", ignoreCase = true) -> "AAC"
                rawCodec.equals("MP3", ignoreCase = true) -> "MP3"
                rawCodec.equals("OGG", ignoreCase = true) -> "Ogg"
                rawCodec.equals("WAV", ignoreCase = true) -> "WAV"
                else -> rawCodec.uppercase(Locale.US)
            }
            val kbps = track.bitrateKbps?.takeIf { it > 0 }
            return if (kbps != null) "$codecLabel · $kbps kbps" else codecLabel
        }

        internal fun computeLineSweepFraction(
            lines: List<SyncedLyricLine>,
            activeIdx: Int,
            positionMs: Long
        ): Float {
            if (activeIdx !in lines.indices) return 0f
            val line = lines[activeIdx]
            val currentStart = line.timeMs
            val nextGap = (lines.getOrNull(activeIdx + 1)?.timeMs?.minus(currentStart) ?: 4_000L)
                .coerceAtLeast(500L)
            val textCap = (line.text.length * 105L).coerceIn(1_800L, 6_500L)
            val effectiveSpan = minOf(nextGap, textCap) * 0.94f
            return ((positionMs - currentStart).toFloat() / effectiveSpan.coerceAtLeast(350f))
                .coerceIn(0f, 1f)
        }

        internal fun computeStyle4ControlsFadeAlpha(progress: Float): Float {
            return (1f - progress.coerceIn(0f, 1f) * 2.5f).coerceIn(0f, 1f)
        }

        internal fun computeStyle4OverlayAlpha(progress: Float): Float {
            val p = progress.coerceIn(0f, 1f)
            return if (p <= 0.78f) 1f else (1f - ((p - 0.78f) / 0.22f)).coerceIn(0f, 1f)
        }

        internal fun lerp(start: Float, end: Float, fraction: Float): Float {
            return start + (end - start) * fraction.coerceIn(0f, 1f)
        }
    }
}
