package com.example.ui.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.SeekBar
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.request.ImageRequest
import com.example.R
import com.example.data.model.Track
import com.example.data.preferences.AmbientAction
import com.example.data.preferences.AmbientCustomConfig
import com.example.data.preferences.AmbientElementId
import com.example.data.preferences.VixySoundPreferencesState
import com.example.databinding.LayoutAmbientVinylModeBinding
import com.example.playback.AudioEffectsAppliedState
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.AmbientTouchboxOverlayView
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.SimpleAdaptiveTheme
import com.vixy.audio.dsp.AudioDspConfig
import com.vixy.audio.dsp.VixyDspPreset
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Controller for Landscape Vinyl Ambient Mode:
 * - Dual/triple vinyl turntable + customizable element layout where every touchbox moves 1:1.
 * - Supports remappable button/gesture actions, ring mode, and live custom drawn gestures.
 */
class AmbientModeController(
    private val binding: LayoutAmbientVinylModeBinding,
    private val onTogglePlayPause: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onSkipNext: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onToggleFavorite: () -> Unit,
    private val onRequestLyrics: () -> Unit,
    private val onExitAmbientMode: () -> Unit,
    private val onExecuteAction: (AmbientAction) -> Unit,
    private val onAdjustVolumeSteps: (Int) -> Unit,
    private val onSelectDspPreset: (VixyDspPreset) -> Unit,
    private val onSetEqBandGains: (List<Float>) -> Unit,
    private val onSetBassStrength: (Int, Boolean) -> Unit,
    private val onSetNormalizerEnabled: (Boolean) -> Unit,
    private val onResetEqualizer: () -> Unit,
    private val onSetCrossfadeEnabled: (Boolean) -> Unit,
    private val onSetCrossfadeSeconds: (Int, Boolean) -> Unit
) {

    private val context = binding.root.context
    private val baseTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val smoothInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private val basePadLeft = binding.ambientModeRoot.paddingLeft
    private val basePadTop = binding.ambientModeRoot.paddingTop
    private val basePadRight = binding.ambientModeRoot.paddingRight
    private val basePadBottom = binding.ambientModeRoot.paddingBottom

    private var currentDurationMs: Long = 0L
    private var latestState: PlayerUiState? = null
    private var latestLyricsState: LyricsLoadState = LyricsLoadState.Idle
    private var latestPaletteAccent: Int = 0xFFFFFFFF.toInt()
    private var adaptiveTheme: SimpleAdaptiveTheme = ArtworkColorExtractor.DEFAULT_AMBIENT_THEME
    private var customConfig: AmbientCustomConfig = AmbientCustomConfig()

    private var bgAnimator: ValueAnimator? = null
    private var plainSizeAnimator: ValueAnimator? = null
    private val hideHudRunnable = Runnable {
        binding.tvAmbientGestureHud.visibility = View.GONE
    }

    private var lastCurrentTrackId: String? = null
    private var lastCurrentArtKey: String? = null
    private var lastNextArtKey: String? = null
    private var lastPrevArtKey: String? = null
    private var currentArtBitmap: Bitmap? = null
    private var nextArtBitmap: Bitmap? = null
    private var prevArtBitmap: Bitmap? = null

    private var lastLyricsTrackId: String? = null
    private var lastActiveLyricIndex: Int = -1

    private var isUserScrubbingSeekBar: Boolean = false
    private var isVinylScrubbing: Boolean = false
    private var isLyricsExpanded: Boolean = false
    private var isEqOverlayVisible: Boolean = false
    private var isSyncingEqUi: Boolean = false
    private var isDraggingCrossfadeSeekBar: Boolean = false

    private val lyricsAdapter = AmbientLyricsAdapter(onLyricsTapped = {
        dispatchAction(customConfig.lyricsTapAction, AmbientAction.TOGGLE_LYRICS)
    })
    private val lyricsLayoutManager = LinearLayoutManager(context)

    init {
        binding.rvAmbientLyrics.layoutManager = lyricsLayoutManager
        binding.rvAmbientLyrics.adapter = lyricsAdapter
        binding.rvAmbientLyrics.itemAnimator = null

        binding.btnAmbientExit.setOnClickListener {
            dispatchAction(
                customConfig.element(AmbientElementId.EXIT_BTN).primaryAction,
                AmbientAction.EXIT_AMBIENT
            )
        }
        binding.btnAmbientExit.setOnLongClickListener {
            val sec = customConfig.element(AmbientElementId.EXIT_BTN).secondaryAction
            if (sec != AmbientAction.NONE) {
                dispatchAction(sec, AmbientAction.NONE)
                true
            } else {
                false
            }
        }

        binding.btnAmbientFavorite.setOnClickListener {
            dispatchAction(
                customConfig.element(AmbientElementId.FAVORITE_BTN).primaryAction,
                AmbientAction.TOGGLE_FAVORITE
            )
        }
        binding.btnAmbientFavorite.setOnLongClickListener {
            val sec = customConfig.element(AmbientElementId.FAVORITE_BTN).secondaryAction
            if (sec != AmbientAction.NONE) {
                dispatchAction(sec, AmbientAction.NONE)
                true
            } else {
                false
            }
        }

        binding.btnAmbientQuickAction.setOnClickListener {
            val act = customConfig.element(AmbientElementId.EXTRA_ACTION_BTN).primaryAction
            if (act != AmbientAction.NONE) dispatchAction(act, act)
        }
        binding.btnAmbientQuickAction.setOnLongClickListener {
            val sec = customConfig.element(AmbientElementId.EXTRA_ACTION_BTN).secondaryAction
            if (sec != AmbientAction.NONE) {
                dispatchAction(sec, AmbientAction.NONE)
                true
            } else {
                false
            }
        }

        binding.ambientStageGestureView.onGestureMatched = { match ->
            val pct = (match.confidence * 100f).roundToInt()
            showGestureHud(context.getString(R.string.ambient_gesture_detected_fmt, match.gesture.name, pct))
            dispatchAction(match.gesture.action, AmbientAction.NONE)
        }

        binding.ambientModeRoot.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                binding.ambientModeRoot.post { applyCustomConfigToViews() }
            }
        }

        setupTurntableInteractions()
        setupSeekBarInteractions()
        setupLyricsExpandInteractions()
        setupEqualizerGesturesAndControls()

        applyAdaptiveTheme(adaptiveTheme, animate = false)
        applyCustomConfig(customConfig)
    }

    private fun setupTurntableInteractions() {
        binding.ambientTurntable.onCenterDiscTap = {
            dispatchAction(
                customConfig.element(AmbientElementId.CURRENT_DISC).primaryAction,
                AmbientAction.PLAY_PAUSE
            )
        }
        binding.ambientTurntable.onNextDiscTap = {
            dispatchAction(
                customConfig.element(AmbientElementId.NEXT_DISC).primaryAction,
                AmbientAction.NEXT_TRACK
            )
        }
        binding.ambientTurntable.onSkipNext = {
            dispatchAction(customConfig.discSwipeLeftAction, AmbientAction.NEXT_TRACK)
        }
        binding.ambientTurntable.onSkipPrevious = {
            dispatchAction(customConfig.discSwipeRightAction, AmbientAction.PREV_TRACK)
        }
        binding.ambientTurntable.onPeekDiscTappedWhileExpanded = {
            if (isLyricsExpanded) toggleLyricsExpanded()
        }
        binding.ambientTurntable.onScrubStateChanged = { scrubbing ->
            isVinylScrubbing = scrubbing
        }
        binding.ambientTurntable.onSeekPreview = { fraction ->
            if (currentDurationMs > 0L) {
                val previewMs = (fraction * currentDurationMs).toLong().coerceIn(0L, currentDurationMs)
                updateSeekBarDisplay(previewMs, currentDurationMs)
            }
        }
        binding.ambientTurntable.onSeekProgress = { fraction ->
            if (currentDurationMs > 0L) {
                val targetMs = (fraction * currentDurationMs).toLong().coerceIn(0L, currentDurationMs)
                updateSeekBarDisplay(targetMs, currentDurationMs)
                onSeekTo(targetMs)
            }
        }
        binding.ambientTurntable.onVolumeDeltaSteps = { steps ->
            onAdjustVolumeSteps(steps)
        }
        binding.ambientTurntable.onDiscSafeAreaChanged = { leftSafePx, rightSafePx ->
            val centerViews = listOf(
                binding.ambientTopHeader,
                binding.ambientSeekContainer,
                binding.ambientLyricsContainer
            )
            centerViews.forEach { view ->
                view.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    if (marginStart != leftSafePx || marginEnd != rightSafePx) {
                        marginStart = leftSafePx
                        marginEnd = rightSafePx
                    }
                }
            }
            binding.ambientModeRoot.post { applyCustomConfigToViews() }
        }
    }

    private fun setupSeekBarInteractions() {
        binding.seekAmbientProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentDurationMs <= 0L) return
                val fraction = (progress / 1000f).coerceIn(0f, 1f)
                val posMs = (fraction * currentDurationMs).toLong().coerceIn(0L, currentDurationMs)
                binding.tvAmbientElapsedTime.text = VeyraTimeFormatter.formatElapsed(posMs)
                binding.ambientTurntable.updatePlayback(
                    isPlaying = latestState?.playback?.isPlaying == true,
                    progress = fraction,
                    durationMs = currentDurationMs
                )
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserScrubbingSeekBar = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserScrubbingSeekBar = false
                if (currentDurationMs > 0L) {
                    val fraction = ((seekBar?.progress ?: 0) / 1000f).coerceIn(0f, 1f)
                    onSeekTo((fraction * currentDurationMs).toLong().coerceIn(0L, currentDurationMs))
                }
            }
        })
    }

    private fun setupLyricsExpandInteractions() {
        val lyricsTapDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    dispatchAction(customConfig.lyricsTapAction, AmbientAction.TOGGLE_LYRICS)
                    return true
                }
            }
        )
        binding.rvAmbientLyrics.setOnTouchListener { _, event ->
            lyricsTapDetector.onTouchEvent(event)
            false
        }
        binding.ambientLyricsContainer.setOnClickListener {
            dispatchAction(customConfig.lyricsTapAction, AmbientAction.TOGGLE_LYRICS)
        }
        binding.tvAmbientLyricsPlain.setOnClickListener {
            dispatchAction(customConfig.lyricsTapAction, AmbientAction.TOGGLE_LYRICS)
        }
        binding.tvAmbientLyricsEmpty.setOnClickListener {
            dispatchAction(customConfig.lyricsTapAction, AmbientAction.TOGGLE_LYRICS)
        }
    }

    private fun setupEqualizerGesturesAndControls() {
        binding.ambientVerticalEqualizer.setLabels(context.getString(R.string.ambient_eq_bass_label))

        val headerDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    dispatchAction(customConfig.headerDoubleTapAction, AmbientAction.TOGGLE_EQ)
                    return true
                }
            }
        )

        var headerDownX = 0f
        var headerDownY = 0f
        var headerSwiped = false
        binding.ambientTopHeader.setOnTouchListener { _, event ->
            headerDetector.onTouchEvent(event)
            val slop = baseTouchSlop * customConfig.gestureSensitivity.touchSlopMultiplier
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    headerDownX = event.x
                    headerDownY = event.y
                    headerSwiped = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - headerDownX
                    val dy = event.y - headerDownY
                    if (!headerSwiped && dy > slop * 1.4f && abs(dy) > abs(dx) * 1.15f) {
                        headerSwiped = true
                        dispatchAction(customConfig.headerSwipeDownAction, AmbientAction.TOGGLE_EQ)
                        return@setOnTouchListener true
                    }
                }
            }
            true
        }

        // Swipe up or double-tap on EQ overlay header closes it smoothly
        val eqHeaderDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    setEqualizerOverlayVisible(false)
                    return true
                }
            }
        )
        var eqDownX = 0f
        var eqDownY = 0f
        var eqSwiped = false
        binding.ambientEqHeader.setOnTouchListener { _, event ->
            eqHeaderDetector.onTouchEvent(event)
            val slop = baseTouchSlop * customConfig.gestureSensitivity.touchSlopMultiplier
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    eqDownX = event.x
                    eqDownY = event.y
                    eqSwiped = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - eqDownX
                    val dy = event.y - eqDownY
                    if (!eqSwiped && dy < -slop * 1.4f && abs(dy) > abs(dx) * 1.15f) {
                        eqSwiped = true
                        setEqualizerOverlayVisible(false)
                        return@setOnTouchListener true
                    }
                }
            }
            true
        }

        binding.ambientEqOverlay.setOnClickListener { setEqualizerOverlayVisible(false) }
        binding.btnAmbientEqClose.setOnClickListener { setEqualizerOverlayVisible(false) }
        binding.btnAmbientEqReset.setOnClickListener { onResetEqualizer() }

        binding.chipGroupAmbientEqPresets.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingEqUi) return@setOnCheckedStateChangeListener
            val preset = when (checkedIds.firstOrNull()) {
                R.id.chipAmbEqEquilibrado -> VixyDspPreset.EQUILIBRADO
                R.id.chipAmbEqActitud -> VixyDspPreset.ACTITUD
                R.id.chipAmbEqClaridad -> VixyDspPreset.CLARIDAD
                R.id.chipAmbEqPop -> VixyDspPreset.POP
                R.id.chipAmbEqRock -> VixyDspPreset.ROCK
                R.id.chipAmbEqElectronica -> VixyDspPreset.ELECTRONICA
                R.id.chipAmbEqCustom -> VixyDspPreset.CUSTOM
                else -> VixyDspPreset.NEUTRO
            }
            onSelectDspPreset(preset)
        }

        binding.chipAmbientNormalizer.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingEqUi) return@setOnCheckedChangeListener
            onSetNormalizerEnabled(isChecked)
        }

        binding.ambientVerticalEqualizer.onEqBandsChanged = { gains, _ ->
            isSyncingEqUi = true
            if (binding.chipGroupAmbientEqPresets.checkedChipId != R.id.chipAmbEqCustom) {
                binding.chipGroupAmbientEqPresets.check(R.id.chipAmbEqCustom)
            }
            isSyncingEqUi = false
            onSetEqBandGains(gains)
        }

        binding.ambientVerticalEqualizer.onBassStrengthChanged = { strength, _ ->
            onSetBassStrength(strength, strength > 0)
        }

        binding.chipAmbientCrossfade.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingEqUi) return@setOnCheckedChangeListener
            onSetCrossfadeEnabled(isChecked)
        }

        var lastCrossfadeDispatchMs = 0L
        binding.seekAmbientCrossfade.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingEqUi) return
                val sec = (progress + 1).coerceIn(1, 20)
                binding.tvAmbientCrossfadeValue.text = context.getString(R.string.crossfade_seconds_fmt, sec)
                binding.tvAmbientCrossfadeValue.setTextColor(latestPaletteAccent)
                if (!binding.chipAmbientCrossfade.isChecked) {
                    isSyncingEqUi = true
                    binding.chipAmbientCrossfade.isChecked = true
                    isSyncingEqUi = false
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastCrossfadeDispatchMs >= 40L) {
                    lastCrossfadeDispatchMs = now
                    onSetCrossfadeSeconds(sec, true)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isDraggingCrossfadeSeekBar = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isDraggingCrossfadeSeekBar = false
                val sec = ((seekBar?.progress ?: 5) + 1).coerceIn(1, 20)
                onSetCrossfadeSeconds(sec, true)
            }
        })
    }

    fun toggleLyricsExpanded() {
        setLyricsExpanded(!isLyricsExpanded)
    }

    fun setLyricsExpanded(expanded: Boolean, animate: Boolean = true) {
        if (isLyricsExpanded == expanded) return
        isLyricsExpanded = expanded
        val reduceAnim = latestState?.theme?.reduceAnimations == true
        val doAnimate = animate && !reduceAnim

        binding.ambientTurntable.setLyricsExpanded(expanded, animate = doAnimate)
        lyricsAdapter.setExpanded(expanded)

        val targetPlainSp = if (expanded) 22f else 17f
        plainSizeAnimator?.cancel()
        if (!doAnimate) {
            binding.tvAmbientLyricsPlain.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetPlainSp)
        } else {
            val startSp = binding.tvAmbientLyricsPlain.textSize / context.resources.displayMetrics.scaledDensity
            plainSizeAnimator = ValueAnimator.ofFloat(startSp, targetPlainSp).apply {
                duration = 280L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    binding.tvAmbientLyricsPlain.setTextSize(
                        TypedValue.COMPLEX_UNIT_SP,
                        anim.animatedValue as Float
                    )
                }
                start()
            }
        }

        if (binding.rvAmbientLyrics.visibility == View.VISIBLE) {
            val idx = lastActiveLyricIndex
            lastActiveLyricIndex = -1
            if (idx >= 0) {
                binding.rvAmbientLyrics.post {
                    syncLyricsPosition(latestState?.playback?.positionMs ?: 0L)
                }
            }
        }
    }

    fun setEqualizerOverlayVisible(visible: Boolean, animate: Boolean = true) {
        if (isEqOverlayVisible == visible) return
        isEqOverlayVisible = visible
        val reduceAnim = latestState?.theme?.reduceAnimations == true
        val doAnimate = animate && !reduceAnim

        val overlay = binding.ambientEqOverlay
        val card = binding.ambientEqCard
        overlay.animate().cancel()
        card.animate().cancel()

        if (visible) {
            overlay.visibility = View.VISIBLE
            if (!doAnimate) {
                overlay.alpha = 1f
                card.translationY = 0f
                card.scaleX = 1f
                card.scaleY = 1f
            } else {
                overlay.alpha = 0f
                card.translationY = -48f * context.resources.displayMetrics.density
                card.scaleX = 0.96f
                card.scaleY = 0.96f
                overlay.animate()
                    .alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(smoothInterpolator)
                    .setListener(null)
                    .start()
                card.animate()
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(280L)
                    .setInterpolator(smoothInterpolator)
                    .start()
            }
        } else {
            if (!doAnimate) {
                overlay.visibility = View.GONE
                overlay.alpha = 1f
                card.translationY = 0f
            } else {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(200L)
                    .setInterpolator(DecelerateInterpolator())
                    .setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (!isEqOverlayVisible) {
                                overlay.visibility = View.GONE
                                overlay.alpha = 1f
                            }
                        }
                    })
                    .start()
                card.animate()
                    .translationY(-36f * context.resources.displayMetrics.density)
                    .scaleX(0.97f)
                    .scaleY(0.97f)
                    .setDuration(200L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    fun handleBackPress(): Boolean {
        if (isEqOverlayVisible) {
            setEqualizerOverlayVisible(false)
            return true
        }
        if (isLyricsExpanded) {
            setLyricsExpanded(false)
            return true
        }
        return false
    }

    fun onExitCleanup() {
        setEqualizerOverlayVisible(false, animate = false)
        setLyricsExpanded(false, animate = false)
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
        binding.tvAmbientElapsedTime.setTextColor(target.textSecondary)
        binding.tvAmbientTotalTime.setTextColor(target.textSecondary)
        binding.tvAmbientLyricsEmpty.setTextColor(target.textSecondary)
        binding.tvAmbientLyricsPlain.setTextColor(target.textPrimary)

        val fgTint = ColorStateList.valueOf(target.textPrimary)
        binding.btnAmbientExit.imageTintList = fgTint
        binding.btnAmbientExit.backgroundTintList = ColorStateList.valueOf(target.pillSurface)
        binding.btnAmbientQuickAction.imageTintList = ColorStateList.valueOf(latestPaletteAccent)
        binding.btnAmbientQuickAction.backgroundTintList = ColorStateList.valueOf(target.pillSurface)
        binding.btnAmbientFavorite.backgroundTintList = ColorStateList.valueOf(target.pillSurface)
        binding.ambientStageGestureView.setAccentColor(latestPaletteAccent)
        binding.seekAmbientProgress.thumbTintList = fgTint
        binding.seekAmbientProgress.progressTintList = ColorStateList.valueOf(latestPaletteAccent)

        val dimTrack = Color.argb(
            80,
            Color.red(target.textPrimary),
            Color.green(target.textPrimary),
            Color.blue(target.textPrimary)
        )
        binding.seekAmbientProgress.progressBackgroundTintList = ColorStateList.valueOf(dimTrack)
        binding.ambientTurntable.setToneColors(target.textPrimary, dimTrack)

        val dimLyric = Color.argb(
            115,
            Color.red(target.textPrimary),
            Color.green(target.textPrimary),
            Color.blue(target.textPrimary)
        )
        lyricsAdapter.setActiveLine(lastActiveLyricIndex, target.textPrimary, dimLyric)
        binding.ambientVerticalEqualizer.setThemeColors(
            accent = latestPaletteAccent,
            textPrimary = target.textPrimary,
            textSecondary = target.textSecondary
        )
    }

    fun applyCustomConfig(config: AmbientCustomConfig) {
        customConfig = config
        binding.ambientTurntable.applyCustomLayout(config)
        binding.ambientStageGestureView.customGestures = config.customGestures
        binding.ambientStageGestureView.sensitivity = config.gestureSensitivity

        val extraEl = config.element(AmbientElementId.EXTRA_ACTION_BTN)
        binding.btnAmbientQuickAction.setImageResource(extraEl.primaryAction.iconRes)
        binding.btnAmbientQuickAction.contentDescription = context.getString(extraEl.primaryAction.labelRes)

        applyCustomConfigToViews()
    }

    private fun applyCustomConfigToViews() {
        val root = binding.ambientModeRoot
        val rootW = root.width.toFloat()
        val rootH = root.height.toFloat()
        if (rootW <= 0f || rootH <= 0f) {
            root.post { applyCustomConfigToViews() }
            return
        }

        val padL = root.paddingLeft.toFloat()
        val padT = root.paddingTop.toFloat()
        val availW = (rootW - padL - root.paddingRight.toFloat()).coerceAtLeast(1f)
        val availH = (rootH - padT - root.paddingBottom.toFloat()).coerceAtLeast(1f)

        val viewEntries = listOf(
            AmbientElementId.TOP_HEADER to binding.ambientTopHeader,
            AmbientElementId.TIME_BAR to binding.ambientSeekContainer,
            AmbientElementId.LYRICS to binding.ambientLyricsContainer,
            AmbientElementId.FAVORITE_BTN to binding.btnAmbientFavorite,
            AmbientElementId.EXIT_BTN to binding.btnAmbientExit,
            AmbientElementId.EXTRA_ACTION_BTN to binding.btnAmbientQuickAction
        )

        val overlayBoxes = mutableListOf<AmbientTouchboxOverlayView.BoxItem>()
        val defaults = AmbientCustomConfig.defaultElements()

        viewEntries.forEach { (id, view) ->
            val el = customConfig.element(id)
            view.visibility = if (el.visible) View.VISIBLE else View.GONE
            if (!el.visible) {
                view.translationX = 0f
                view.translationY = 0f
                view.scaleX = 1f
                view.scaleY = 1f
                return@forEach
            }

            view.scaleX = el.scale
            view.scaleY = el.scale

            val def = defaults.getValue(id)
            val isDefaultPos = abs(el.xNorm - def.xNorm) < 0.008f && abs(el.yNorm - def.yNorm) < 0.008f
            val isCenterColumnBlock = id == AmbientElementId.TOP_HEADER ||
                id == AmbientElementId.TIME_BAR ||
                id == AmbientElementId.LYRICS

            if (isCenterColumnBlock && isDefaultPos) {
                view.translationX = 0f
                view.translationY = 0f
            } else if (view.width > 0 && view.height > 0) {
                val baseCx = (view.left + view.right) * 0.5f
                val baseCy = (view.top + view.bottom) * 0.5f
                val targetCx = padL + availW * el.xNorm
                val targetCy = padT + availH * el.yNorm
                view.translationX = (targetCx - baseCx).coerceIn(-baseCx + 12f, rootW - baseCx - 12f)
                view.translationY = (targetCy - baseCy).coerceIn(-baseCy + 12f, rootH - baseCy - 12f)
            }

            if (customConfig.showTouchboxesInAmbient && view.width > 0 && view.height > 0) {
                val cx = (view.left + view.right) * 0.5f + view.translationX
                val cy = (view.top + view.bottom) * 0.5f + view.translationY
                val hw = view.width * 0.5f * view.scaleX
                val hh = view.height * 0.5f * view.scaleY
                val label = when (id) {
                    AmbientElementId.TOP_HEADER -> "Título"
                    AmbientElementId.TIME_BAR -> "Tiempo"
                    AmbientElementId.LYRICS -> "Letras"
                    AmbientElementId.FAVORITE_BTN -> "Fav"
                    AmbientElementId.EXIT_BTN -> "Salir"
                    AmbientElementId.EXTRA_ACTION_BTN -> "DJ"
                    else -> ""
                }
                overlayBoxes.add(
                    AmbientTouchboxOverlayView.BoxItem(
                        label = label,
                        rect = RectF(cx - hw, cy - hh, cx + hw, cy + hh)
                    )
                )
            }
        }

        if (customConfig.showTouchboxesInAmbient) {
            overlayBoxes.addAll(binding.ambientTurntable.getDiscTouchboxes())
            binding.ambientTouchboxOverlay.visibility = View.VISIBLE
            binding.ambientTouchboxOverlay.setBoxes(overlayBoxes, latestPaletteAccent)
        } else {
            binding.ambientTouchboxOverlay.visibility = View.GONE
        }
    }

    private fun dispatchAction(action: AmbientAction, fallback: AmbientAction) {
        val effective = if (action == AmbientAction.NONE && fallback == AmbientAction.NONE) {
            return
        } else {
            action
        }
        when (effective) {
            AmbientAction.NONE -> Unit
            AmbientAction.PLAY_PAUSE -> onTogglePlayPause()
            AmbientAction.NEXT_TRACK -> onSkipNext()
            AmbientAction.PREV_TRACK -> onSkipPrevious()
            AmbientAction.TOGGLE_EQ -> setEqualizerOverlayVisible(!isEqOverlayVisible)
            AmbientAction.TOGGLE_LYRICS -> toggleLyricsExpanded()
            AmbientAction.TOGGLE_FAVORITE -> onToggleFavorite()
            AmbientAction.EXIT_AMBIENT -> onExitAmbientMode()
            else -> onExecuteAction(effective)
        }
    }

    private fun showGestureHud(message: String) {
        val hud = binding.tvAmbientGestureHud
        hud.removeCallbacks(hideHudRunnable)
        hud.text = message
        hud.visibility = View.VISIBLE
        hud.alpha = 0f
        hud.animate().cancel()
        hud.animate().alpha(1f).setDuration(140L).start()
        hud.postDelayed(hideHudRunnable, 1400L)
    }

    fun render(
        state: PlayerUiState,
        palette: VeyraResolvedColors,
        isAmbientVisible: Boolean
    ) {
        latestState = state
        if (latestPaletteAccent != palette.accent) {
            latestPaletteAccent = palette.accent
            binding.seekAmbientProgress.progressTintList = ColorStateList.valueOf(palette.accent)
            binding.seekAmbientCrossfade.progressTintList = ColorStateList.valueOf(palette.accent)
            binding.seekAmbientCrossfade.thumbTintList = ColorStateList.valueOf(Color.WHITE)
            binding.btnAmbientEqReset.setTextColor(palette.accent)
            binding.btnAmbientQuickAction.imageTintList = ColorStateList.valueOf(palette.accent)
            binding.ambientStageGestureView.setAccentColor(palette.accent)
            binding.ambientVerticalEqualizer.setThemeColors(
                accent = palette.accent,
                textPrimary = adaptiveTheme.textPrimary,
                textSecondary = adaptiveTheme.textSecondary
            )
        }

        val track = state.currentTrack
        val nextTrack = state.nextTrack
        val prevTrack = state.previousTrack

        if (track?.id != lastCurrentTrackId) {
            lastCurrentTrackId = track?.id
            isUserScrubbingSeekBar = false
            isVinylScrubbing = false
        }

        val durationMs = state.playback.durationMs.takeIf { it > 0L }
            ?: track?.durationMs
            ?: 0L
        currentDurationMs = durationMs
        val positionMs = state.playback.positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

        binding.ambientTurntable.setQueueAvailability(
            hasPrevious = prevTrack != null,
            hasNext = nextTrack != null
        )
        if (!isUserScrubbingSeekBar) {
            binding.ambientTurntable.updatePlayback(state.playback.isPlaying, progress, durationMs)
        }
        if (!isUserScrubbingSeekBar && !isVinylScrubbing) {
            updateSeekBarDisplay(positionMs, durationMs)
        }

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

            loadSlotArtworkIfNeeded(track, slot = 0)
            loadSlotArtworkIfNeeded(nextTrack, slot = 1)
            loadSlotArtworkIfNeeded(prevTrack, slot = -1)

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
            loadSlotArtworkIfNeeded(null, slot = 0)
            loadSlotArtworkIfNeeded(null, slot = 1)
            loadSlotArtworkIfNeeded(null, slot = -1)
        }

        if (isAmbientVisible) {
            syncLyricsPosition(positionMs)
        }
    }

    fun renderAudioEffects(
        sound: VixySoundPreferencesState,
        fx: AudioEffectsAppliedState
    ) {
        val activePreset = if (fx.hasValidSession) fx.enhancerPresetApplied else sound.dspPreset
        val bandGains = if (fx.hasValidSession && fx.enhancerApplied && fx.bandGainsDbApplied.size == 5) {
            fx.bandGainsDbApplied
        } else {
            sound.effectiveBandGainsDb()
        }
        val bassChecked = if (fx.hasValidSession) fx.bassBoostApplied else sound.bassBoostEnabled
        val bassStrength = sound.bassBoostStrength.coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
        val normChecked = if (fx.hasValidSession) fx.normalizerApplied else sound.smartNormalizationEnabled

        binding.ambientVerticalEqualizer.setState(
            gainsDb = bandGains,
            bassStrength = bassStrength,
            bassEnabled = bassChecked
        )

        if (!binding.ambientVerticalEqualizer.isInteracting) {
            isSyncingEqUi = true
            val chipId = when (activePreset) {
                VixyDspPreset.EQUILIBRADO -> R.id.chipAmbEqEquilibrado
                VixyDspPreset.ACTITUD -> R.id.chipAmbEqActitud
                VixyDspPreset.CLARIDAD -> R.id.chipAmbEqClaridad
                VixyDspPreset.POP -> R.id.chipAmbEqPop
                VixyDspPreset.ROCK -> R.id.chipAmbEqRock
                VixyDspPreset.ELECTRONICA -> R.id.chipAmbEqElectronica
                VixyDspPreset.CUSTOM -> R.id.chipAmbEqCustom
                VixyDspPreset.NEUTRO -> R.id.chipAmbEqNeutro
            }
            if (binding.chipGroupAmbientEqPresets.checkedChipId != chipId) {
                binding.chipGroupAmbientEqPresets.check(chipId)
            }
            if (binding.chipAmbientNormalizer.isChecked != normChecked) {
                binding.chipAmbientNormalizer.isChecked = normChecked
            }
            if (binding.chipAmbientCrossfade.isChecked != sound.crossfadeEnabled) {
                binding.chipAmbientCrossfade.isChecked = sound.crossfadeEnabled
            }
            isSyncingEqUi = false
        }

        if (!isDraggingCrossfadeSeekBar) {
            val sec = sound.crossfadeSeconds.coerceIn(1, 20)
            val targetProgress = (sec - 1).coerceIn(0, 19)
            isSyncingEqUi = true
            if (binding.seekAmbientCrossfade.progress != targetProgress) {
                binding.seekAmbientCrossfade.progress = targetProgress
            }
            isSyncingEqUi = false
            binding.seekAmbientCrossfade.alpha = if (sound.crossfadeEnabled) 1f else 0.55f
            binding.tvAmbientCrossfadeValue.text = if (sound.crossfadeEnabled) {
                context.getString(R.string.crossfade_seconds_fmt, sec)
            } else {
                context.getString(R.string.crossfade_off_badge)
            }
            binding.tvAmbientCrossfadeValue.setTextColor(
                if (sound.crossfadeEnabled) latestPaletteAccent else adaptiveTheme.textSecondary
            )
        }
    }

    private fun updateSeekBarDisplay(positionMs: Long, durationMs: Long) {
        val safeDur = durationMs.coerceAtLeast(0L)
        val safePos = positionMs.coerceIn(0L, safeDur)
        val progressVal = if (safeDur > 0L) ((safePos.toFloat() / safeDur.toFloat()) * 1000f).roundToInt() else 0
        if (binding.seekAmbientProgress.progress != progressVal) {
            binding.seekAmbientProgress.progress = progressVal.coerceIn(0, 1000)
        }
        binding.tvAmbientElapsedTime.text = VeyraTimeFormatter.formatElapsed(safePos)
        binding.tvAmbientTotalTime.text = VeyraTimeFormatter.formatElapsed(safeDur)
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

    private fun loadSlotArtworkIfNeeded(track: Track?, slot: Int) {
        val key = track?.let { "${it.id}_${it.artworkUri.orEmpty()}" } ?: "__empty__"
        val matches = when (slot) {
            0 -> lastCurrentArtKey == key
            1 -> lastNextArtKey == key
            else -> lastPrevArtKey == key
        }
        if (matches) return
        when (slot) {
            0 -> lastCurrentArtKey = key
            1 -> lastNextArtKey = key
            else -> lastPrevArtKey = key
        }

        if (track == null) {
            when (slot) {
                0 -> {
                    currentArtBitmap = null
                    binding.ambientTurntable.setArtworkBitmap(null)
                }
                1 -> {
                    nextArtBitmap = null
                    binding.ambientTurntable.setAdjacentArtworks(prevArtBitmap, nextArtBitmap)
                }
                else -> {
                    prevArtBitmap = null
                    binding.ambientTurntable.setAdjacentArtworks(prevArtBitmap, nextArtBitmap)
                }
            }
            return
        }

        val request = ImageRequest.Builder(context)
            .data(track.parsedArtworkUri() ?: R.drawable.artwork_vixy_placeholder_1796229770135)
            .size(512, 512)
            .allowHardware(false)
            .target(
                onSuccess = { drawable ->
                    val bmp = (drawable as? BitmapDrawable)?.bitmap
                    when (slot) {
                        0 -> {
                            currentArtBitmap = bmp
                            binding.ambientTurntable.setArtworkBitmap(bmp)
                        }
                        1 -> {
                            nextArtBitmap = bmp
                            binding.ambientTurntable.setAdjacentArtworks(prevArtBitmap, nextArtBitmap)
                        }
                        else -> {
                            prevArtBitmap = bmp
                            binding.ambientTurntable.setAdjacentArtworks(prevArtBitmap, nextArtBitmap)
                        }
                    }
                },
                onError = { _ ->
                    when (slot) {
                        0 -> {
                            currentArtBitmap = null
                            binding.ambientTurntable.setArtworkBitmap(null)
                        }
                        1 -> {
                            nextArtBitmap = null
                            binding.ambientTurntable.setAdjacentArtworks(prevArtBitmap, nextArtBitmap)
                        }
                        else -> {
                            prevArtBitmap = null
                            binding.ambientTurntable.setAdjacentArtworks(prevArtBitmap, nextArtBitmap)
                        }
                    }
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
