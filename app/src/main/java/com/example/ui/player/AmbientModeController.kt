package com.example.ui.player

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.request.ImageRequest
import com.example.R
import com.example.data.model.Track
import com.example.databinding.LayoutAmbientVinylModeBinding
import com.example.theme.VeyraResolvedColors
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.SimpleAdaptiveTheme
import kotlin.math.abs

/**
 * Controller for Landscape Vinyl Ambient Mode (Reference Video 2):
 * - Left pane: grooved spinning vinyl disc + circular artwork + pivoting tonearm + orbital dot.
 * - Right pane: track title, artist, smoothly synced scrolling lyrics, and clean transport bar.
 * - Simple luminance-adaptive background tint extracted from track cover art.
 */
class AmbientModeController(
    private val binding: LayoutAmbientVinylModeBinding,
    private val onTogglePlayPause: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onSkipNext: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onToggleFavorite: () -> Unit,
    private val onRequestLyrics: () -> Unit,
    private val onExitAmbientMode: () -> Unit
) {

    private val context = binding.root.context
    private val basePadLeft = binding.ambientModeRoot.paddingLeft
    private val basePadTop = binding.ambientModeRoot.paddingTop
    private val basePadRight = binding.ambientModeRoot.paddingRight
    private val basePadBottom = binding.ambientModeRoot.paddingBottom

    private var currentDurationMs: Long = 0L
    private var latestState: PlayerUiState? = null
    private var latestLyricsState: LyricsLoadState = LyricsLoadState.Idle
    private var adaptiveTheme: SimpleAdaptiveTheme = ArtworkColorExtractor.DEFAULT_AMBIENT_THEME
    private var bgAnimator: ValueAnimator? = null
    private var lastArtKey: String? = null
    private var lastLyricsTrackId: String? = null
    private var lastActiveLyricIndex: Int = -1

    private val lyricsAdapter = Style2LyricsAdapter { line ->
        onSeekTo(line.timeMs.coerceAtLeast(0L))
    }
    private val lyricsLayoutManager = LinearLayoutManager(context)

    init {
        binding.rvAmbientLyrics.layoutManager = lyricsLayoutManager
        binding.rvAmbientLyrics.adapter = lyricsAdapter
        binding.rvAmbientLyrics.itemAnimator = null

        binding.btnAmbientExit.setOnClickListener { onExitAmbientMode() }
        binding.btnAmbientFavorite.setOnClickListener { onToggleFavorite() }
        binding.btnAmbientPrevious.setOnClickListener { onSkipPrevious() }
        binding.btnAmbientPlayPause.setOnClickListener { onTogglePlayPause() }
        binding.btnAmbientNext.setOnClickListener { onSkipNext() }
        binding.ambientTurntable.onSeekProgress = { fraction ->
            if (currentDurationMs > 0L) {
                onSeekTo((fraction * currentDurationMs).toLong().coerceIn(0L, currentDurationMs))
            }
        }

        applyAdaptiveTheme(adaptiveTheme, animate = false)
    }

    fun applyEdgeToEdgeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        binding.ambientModeRoot.updatePadding(
            left = basePadLeft + left,
            top = basePadTop + top,
            right = basePadRight + right,
            bottom = basePadBottom + bottom
        )
    }

    fun applyArtworkPalette(palette: ArtworkAmbientPalette?) {
        val nextTheme = ArtworkColorExtractor.extractSimpleAdaptiveTheme(palette, isAmbientMode = true)
        val reduceAnim = latestState?.theme?.reduceAnimations == true
        applyAdaptiveTheme(nextTheme, animate = !reduceAnim)
    }

    private fun applyAdaptiveTheme(target: SimpleAdaptiveTheme, animate: Boolean) {
        val startBg = adaptiveTheme.background
        adaptiveTheme = target

        bgAnimator?.cancel()
        if (!animate || binding.ambientModeRoot.visibility != View.VISIBLE) {
            binding.ambientModeRoot.setBackgroundColor(target.background)
        } else {
            bgAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 320L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    binding.ambientModeRoot.setBackgroundColor(lerpColor(startBg, target.background, f))
                }
                start()
            }
        }

        binding.tvAmbientTitle.setTextColor(target.textPrimary)
        binding.tvAmbientArtist.setTextColor(target.textSecondary)
        binding.tvAmbientLyricsEmpty.setTextColor(target.textSecondary)
        binding.tvAmbientLyricsPlain.setTextColor(target.textPrimary)

        val fgTint = ColorStateList.valueOf(target.textPrimary)
        binding.btnAmbientPrevious.imageTintList = fgTint
        binding.btnAmbientPlayPause.imageTintList = fgTint
        binding.btnAmbientNext.imageTintList = fgTint
        binding.btnAmbientExit.imageTintList = fgTint
        binding.btnAmbientExit.backgroundTintList = ColorStateList.valueOf(target.pillSurface)
        binding.btnAmbientPlayPause.backgroundTintList = ColorStateList.valueOf(target.pillSurface)

        val dimTrack = Color.argb(
            80,
            Color.red(target.textPrimary),
            Color.green(target.textPrimary),
            Color.blue(target.textPrimary)
        )
        binding.ambientTurntable.setToneColors(target.textPrimary, dimTrack)

        val dimLyric = Color.argb(
            115,
            Color.red(target.textPrimary),
            Color.green(target.textPrimary),
            Color.blue(target.textPrimary)
        )
        lyricsAdapter.setActiveLine(lastActiveLyricIndex, target.textPrimary, dimLyric)
    }

    fun render(
        state: PlayerUiState,
        palette: VeyraResolvedColors,
        isAmbientVisible: Boolean
    ) {
        latestState = state
        val track = state.currentTrack
        val durationMs = state.playback.durationMs.takeIf { it > 0L }
            ?: track?.durationMs
            ?: 0L
        currentDurationMs = durationMs
        val positionMs = state.playback.positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

        binding.ambientTurntable.updatePlayback(state.playback.isPlaying, progress)

        binding.btnAmbientPlayPause.setImageResource(
            if (state.playback.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        val loading = state.showMorphingLoader
        binding.ambientPlayLoader.visibility = if (loading) View.VISIBLE else View.GONE
        binding.ambientPlayLoader.setLoading(loading)

        if (track != null) {
            if (binding.tvAmbientTitle.text?.toString() != track.title) {
                binding.tvAmbientTitle.text = track.title
            }
            if (!binding.tvAmbientTitle.isSelected) {
                binding.tvAmbientTitle.isSelected = true
            }
            if (binding.tvAmbientArtist.text?.toString() != track.artist) {
                binding.tvAmbientArtist.text = track.artist
            }
            binding.btnAmbientFavorite.isEnabled = true
            binding.btnAmbientFavorite.setImageResource(
                if (track.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
            )
            binding.btnAmbientFavorite.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else adaptiveTheme.textPrimary
            )

            loadVinylArtworkIfNeeded(track)
            if (isAmbientVisible && lastLyricsTrackId != track.id) {
                lastLyricsTrackId = track.id
                lastActiveLyricIndex = -1
                onRequestLyrics()
            }
        } else {
            lastLyricsTrackId = null
            binding.tvAmbientTitle.text = context.getString(R.string.empty_track_title)
            binding.tvAmbientArtist.text = context.getString(R.string.empty_track_artist)
            binding.btnAmbientFavorite.isEnabled = false
            binding.btnAmbientFavorite.setImageResource(R.drawable.ic_heart_outline)
            binding.btnAmbientFavorite.imageTintList = ColorStateList.valueOf(adaptiveTheme.textSecondary)
            if (lastArtKey != "__empty__") {
                lastArtKey = "__empty__"
                binding.ambientTurntable.setArtworkBitmap(null)
            }
        }

        if (isAmbientVisible) {
            syncLyricsPosition(positionMs)
        }
    }

    fun renderLyrics(lyricsState: LyricsLoadState, isAmbientVisible: Boolean) {
        latestLyricsState = lyricsState
        lastActiveLyricIndex = -1

        when (lyricsState) {
            LyricsLoadState.Idle -> {
                binding.ambientLyricsLoader.visibility = View.GONE
                binding.ambientLyricsLoader.setLoading(false)
                binding.rvAmbientLyrics.visibility = View.GONE
                binding.scrollAmbientLyricsPlain.visibility = View.GONE
                binding.tvAmbientLyricsEmpty.visibility = View.GONE
            }
            LyricsLoadState.Loading -> {
                binding.ambientLyricsLoader.visibility = View.VISIBLE
                binding.ambientLyricsLoader.setLoading(true)
                binding.rvAmbientLyrics.visibility = View.GONE
                binding.scrollAmbientLyricsPlain.visibility = View.GONE
                binding.tvAmbientLyricsEmpty.visibility = View.GONE
            }
            is LyricsLoadState.Loaded -> {
                binding.ambientLyricsLoader.visibility = View.GONE
                binding.ambientLyricsLoader.setLoading(false)
                binding.tvAmbientLyricsEmpty.visibility = View.GONE
                val synced = lyricsState.lyrics.syncedLines
                if (synced.isNotEmpty()) {
                    binding.rvAmbientLyrics.visibility = View.VISIBLE
                    binding.scrollAmbientLyricsPlain.visibility = View.GONE
                    lyricsAdapter.submitList(synced)
                    if (isAmbientVisible) {
                        syncLyricsPosition(latestState?.playback?.positionMs ?: 0L)
                    }
                } else {
                    binding.rvAmbientLyrics.visibility = View.GONE
                    binding.scrollAmbientLyricsPlain.visibility = View.VISIBLE
                    binding.tvAmbientLyricsPlain.text = lyricsState.lyrics.plainLyrics.orEmpty()
                    binding.scrollAmbientLyricsPlain.scrollTo(0, 0)
                }
            }
            is LyricsLoadState.Empty -> {
                binding.ambientLyricsLoader.visibility = View.GONE
                binding.ambientLyricsLoader.setLoading(false)
                binding.rvAmbientLyrics.visibility = View.GONE
                binding.scrollAmbientLyricsPlain.visibility = View.GONE
                binding.tvAmbientLyricsEmpty.visibility = View.VISIBLE
            }
        }
    }

    private fun syncLyricsPosition(positionMs: Long) {
        val loaded = latestLyricsState as? LyricsLoadState.Loaded ?: return
        val lines = loaded.lyrics.syncedLines
        if (lines.isEmpty()) return

        val activeIdx = PlayerStyle2Controller.findActiveLyricIndex(lines, positionMs)
        val dimColor = Color.argb(
            115,
            Color.red(adaptiveTheme.textPrimary),
            Color.green(adaptiveTheme.textPrimary),
            Color.blue(adaptiveTheme.textPrimary)
        )
        lyricsAdapter.setActiveLine(activeIdx, adaptiveTheme.textPrimary, dimColor)

        if (activeIdx >= 0 && activeIdx != lastActiveLyricIndex) {
            lastActiveLyricIndex = activeIdx
            if (binding.rvAmbientLyrics.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                val targetOffset = (binding.rvAmbientLyrics.height * 0.28f).toInt().coerceAtLeast(0)
                val firstVisible = lyricsLayoutManager.findFirstVisibleItemPosition()
                val reduceAnim = latestState?.theme?.reduceAnimations == true
                if (!reduceAnim && firstVisible >= 0 && abs(activeIdx - firstVisible) <= 5) {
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
        }
    }

    private fun loadVinylArtworkIfNeeded(track: Track) {
        val key = track.artworkUri ?: "__placeholder__"
        if (lastArtKey == key) return
        lastArtKey = key
        val request = ImageRequest.Builder(context)
            .data(track.parsedArtworkUri() ?: R.drawable.artwork_vixy_placeholder_1796229770135)
            .size(512, 512)
            .allowHardware(false)
            .target(
                onSuccess = { drawable ->
                    val bmp = (drawable as? BitmapDrawable)?.bitmap
                    binding.ambientTurntable.setArtworkBitmap(bmp)
                },
                onError = { _ ->
                    binding.ambientTurntable.setArtworkBitmap(null)
                }
            )
            .build()
        context.imageLoader.enqueue(request)
    }

    private fun lerpColor(start: Int, end: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * f).toInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * f).toInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * f).toInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * f).toInt()
        return Color.argb(a, r, g, b)
    }
}
