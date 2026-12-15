package com.example.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Dual-deck equal-power crossfade engine for [VixyPlaybackService].
 *
 * Shares [mainPlayer]'s active `audioSessionId` onto the secondary [ExoPlayer] deck so the
 * 5-band equalizer, BassBoost, Normalizer, and Limiter process both decks continuously through
 * Android AudioFlinger without clicks, tonal shifts, or session teardown during transitions.
 *
 * Supports both automatic end-of-track transitions and manual track-change crossfades, falling
 * back immediately and cleanly if crossfade is disabled or the next track is not preloaded/ready.
 */
@OptIn(UnstableApi::class)
class VixyCrossfadeEngine(
    private val context: Context,
    private val mainPlayer: ExoPlayer,
    private val mediaSourceFactory: MediaSource.Factory,
    private val audioAttributes: AudioAttributes,
    private val onPreparingTargetMedia: ((String) -> Unit)? = null
) {

    private enum class Phase {
        IDLE,
        PREPARED,
        CROSSFADING,
        HANDOFF
    }

    internal enum class TransitionAction {
        RESET_AND_RESCHEDULE,
        ENTER_HANDOFF,
        KEEP_HANDOFF,
        CANCEL
    }

    private val handler = Handler(Looper.getMainLooper())
    private var auxPlayer: ExoPlayer? = null

    private var crossfadeEnabled = false
    private var crossfadeSeconds = 6
    private var focusVolumeMultiplier = 1f

    private var phase = Phase.IDLE
    private var preparedSourceMediaId: String? = null
    private var preparedTargetIndex = C.INDEX_UNSET
    private var preparedTargetMediaId: String? = null
    private var auxLoadFailed = false
    private var skippedPrepKey: Pair<String, String>? = null

    private var fadeStartRealtimeMs = 0L
    private var activeOverlapMs = 0L
    private var isManualCrossfadeActive = false
    private var handoffStartRealtimeMs = 0L
    private var handoffAuxTargetPosMs = 0L
    private var handoffSyncedOnce = false
    private var microBlendStartMs = 0L

    private var pendingManualTargetIdx = C.INDEX_UNSET
    private var pendingManualTargetMediaId: String? = null
    private var pendingManualOverlapMs = 0L

    private val manualWaitTimeoutRunnable = Runnable {
        val fallbackIdx = pendingManualTargetIdx
        if (pendingManualTargetMediaId == null) return@Runnable
        clearPendingManualState()
        cancelActiveCrossfadeAndKeepAuxStopped()
        if (fallbackIdx in 0 until mainPlayer.mediaItemCount) {
            mainPlayer.seekTo(fallbackIdx, 0L)
            mainPlayer.play()
        }
    }

    private val auxListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && !auxLoadFailed) {
                val pendingId = pendingManualTargetMediaId
                if (pendingId != null &&
                    pendingId == preparedTargetMediaId &&
                    phase == Phase.PREPARED
                ) {
                    val overlap = pendingManualOverlapMs
                    clearPendingManualState()
                    startCrossfade(overlapMs = overlap, manual = true)
                    scheduleTickIfNeeded()
                    return
                }
            } else if (playbackState == Player.STATE_ENDED) {
                when (phase) {
                    Phase.CROSSFADING -> enterHandoffPhase(alreadyOnTargetItem = false)
                    Phase.HANDOFF -> finishHandoffCleanup()
                    else -> Unit
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            auxLoadFailed = true
            val pendingIdx = pendingManualTargetIdx
            val hadPendingManual = pendingManualTargetMediaId != null
            clearPendingManualState()

            if (hadPendingManual) {
                cancelActiveCrossfadeAndKeepAuxStopped()
                if (pendingIdx in 0 until mainPlayer.mediaItemCount) {
                    mainPlayer.seekTo(pendingIdx, 0L)
                    mainPlayer.play()
                }
                return
            }

            if (phase == Phase.PREPARED) {
                val src = preparedSourceMediaId
                val dst = preparedTargetMediaId
                if (src != null && dst != null) {
                    skippedPrepKey = src to dst
                }
                cancelActiveCrossfadeAndKeepAuxStopped()
            } else if (phase == Phase.CROSSFADING || phase == Phase.HANDOFF) {
                cancelActiveCrossfadeAndKeepAuxStopped()
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!crossfadeEnabled) return
            step()
            if (crossfadeEnabled &&
                (mainPlayer.isPlaying || phase == Phase.CROSSFADING || phase == Phase.HANDOFF)
            ) {
                handler.postDelayed(this, TICK_INTERVAL_MS)
            }
        }
    }

    fun setConfig(enabled: Boolean, seconds: Int) {
        val clamped = clampSeconds(seconds)
        val changed = crossfadeEnabled != enabled || crossfadeSeconds != clamped
        crossfadeEnabled = enabled
        crossfadeSeconds = clamped

        if (!enabled) {
            clearPendingManualState()
            cancelActiveCrossfadeAndReleaseAux()
            return
        }
        if (changed) {
            scheduleTickIfNeeded()
        }
    }

    fun syncAudioSessionId(audioSessionId: Int) {
        val aux = auxPlayer ?: return
        if (!VixyAudioEffectsManager.isValidSessionId(audioSessionId)) return
        if (phase == Phase.IDLE && aux.playbackState == Player.STATE_IDLE && aux.audioSessionId != audioSessionId) {
            runCatching { aux.audioSessionId = audioSessionId }
        }
    }

    fun setFocusVolumeMultiplier(multiplier: Float) {
        focusVolumeMultiplier = multiplier.coerceIn(0f, 1f)
        when (phase) {
            Phase.IDLE, Phase.PREPARED -> {
                mainPlayer.volume = focusVolumeMultiplier
            }
            Phase.CROSSFADING -> {
                val progress = currentFadeProgress()
                val (outVol, inVol) = computeEqualPowerVolumes(progress)
                mainPlayer.volume = outVol * focusVolumeMultiplier
                auxPlayer?.volume = inVol * focusVolumeMultiplier
            }
            Phase.HANDOFF -> {
                if (microBlendStartMs > 0L) {
                    val p = ((SystemClock.elapsedRealtime() - microBlendStartMs).toFloat() / MICRO_BLEND_MS)
                        .coerceIn(0f, 1f)
                    val (auxOutVol, mainInVol) = computeEqualPowerVolumes(p)
                    mainPlayer.volume = mainInVol * focusVolumeMultiplier
                    auxPlayer?.volume = auxOutVol * focusVolumeMultiplier
                } else {
                    mainPlayer.volume = 0f
                    auxPlayer?.volume = focusVolumeMultiplier
                }
            }
        }
    }

    /**
     * Attempts a smooth equal-power crossfade when the user triggers "Next track".
     * Returns `true` if handled (either crossfading now, waiting briefly for a preloaded track,
     * or resolving rapid skip during an active fade), or `false` if caller should perform
     * an immediate standard `seekToNextMediaItem()`.
     */
    fun triggerManualCrossfadeNext(): Boolean {
        val currentIdx = mainPlayer.currentMediaItemIndex
        val effectiveRepeat = if (mainPlayer.repeatMode == Player.REPEAT_MODE_ONE) {
            Player.REPEAT_MODE_OFF
        } else {
            mainPlayer.repeatMode
        }
        val timeline = mainPlayer.currentTimeline
        if (timeline.isEmpty || currentIdx !in 0 until timeline.windowCount) {
            return false
        }
        val nextIdx = timeline.getNextWindowIndex(
            currentIdx,
            effectiveRepeat,
            mainPlayer.shuffleModeEnabled
        )
        if (nextIdx == C.INDEX_UNSET || nextIdx == currentIdx) {
            return false
        }
        return triggerManualCrossfadeTo(nextIdx)
    }

    fun triggerManualCrossfadeTo(targetIdx: Int): Boolean {
        if (!crossfadeEnabled) return false
        clearPendingManualState()

        if (phase == Phase.CROSSFADING) {
            val activeTargetIdx = preparedTargetIndex
            cancelActiveCrossfadeAndKeepAuxStopped()
            if (activeTargetIdx in 0 until mainPlayer.mediaItemCount) {
                val nextAfterActive = resolveNextWindowIndex(
                    currentIndex = activeTargetIdx,
                    treatRepeatOneAsOff = true
                )
                val finalIdx = if (targetIdx == activeTargetIdx &&
                    nextAfterActive != C.INDEX_UNSET &&
                    nextAfterActive != activeTargetIdx
                ) {
                    nextAfterActive
                } else {
                    targetIdx
                }
                if (finalIdx in 0 until mainPlayer.mediaItemCount) {
                    mainPlayer.seekTo(finalIdx, 0L)
                    mainPlayer.play()
                    return true
                }
            }
            return false
        }

        if (phase == Phase.HANDOFF) {
            finishHandoffCleanup()
            return false
        }

        if (!mainPlayer.isPlaying || mainPlayer.playbackState != Player.STATE_READY) {
            return false
        }
        val currentIdx = mainPlayer.currentMediaItemIndex
        if (targetIdx !in 0 until mainPlayer.mediaItemCount || targetIdx == currentIdx) {
            return false
        }

        val currentItemId = mainPlayer.currentMediaItem?.mediaId ?: return false
        val targetItem = mainPlayer.getMediaItemAt(targetIdx)
        val targetUri = targetItem.localConfiguration?.uri?.toString().orEmpty()

        val durationMs = mainPlayer.duration.takeIf { it > 0L } ?: C.TIME_UNSET
        val posMs = mainPlayer.currentPosition.coerceAtLeast(0L)
        val remainingMs = if (durationMs != C.TIME_UNSET) (durationMs - posMs).coerceAtLeast(0L) else Long.MAX_VALUE
        val manualOverlapMs = computeManualCrossfadeWindowMs(
            durationMs = durationMs,
            remainingMs = remainingMs,
            crossfadeSeconds = crossfadeSeconds
        )
        if (manualOverlapMs < MIN_MANUAL_FADE_MS) {
            return false
        }

        val alreadyPreparedSameTarget = phase == Phase.PREPARED &&
            preparedTargetIndex == targetIdx &&
            preparedTargetMediaId == targetItem.mediaId &&
            !auxLoadFailed

        if (alreadyPreparedSameTarget && auxPlayer?.playbackState == Player.STATE_READY) {
            startCrossfade(overlapMs = manualOverlapMs, manual = true)
            scheduleTickIfNeeded()
            return true
        }

        val trackAlreadyWarmOrLocal = alreadyPreparedSameTarget ||
            CacheManager.hasTempPreloadedOrCachedTrack(context, targetItem.mediaId, targetUri)

        if (!trackAlreadyWarmOrLocal) {
            // Next track is neither preloaded nor cached yet -> avoid stalling user skip
            return false
        }

        if (!alreadyPreparedSameTarget) {
            prepareAuxDeck(
                sourceId = currentItemId,
                targetIdx = targetIdx,
                targetItem = targetItem
            )
        }

        val aux = auxPlayer
        if (aux != null && aux.playbackState == Player.STATE_READY && !auxLoadFailed) {
            startCrossfade(overlapMs = manualOverlapMs, manual = true)
            scheduleTickIfNeeded()
            return true
        }

        pendingManualTargetIdx = targetIdx
        pendingManualTargetMediaId = targetItem.mediaId
        pendingManualOverlapMs = manualOverlapMs
        handler.postDelayed(manualWaitTimeoutRunnable, MANUAL_READY_WAIT_MS)
        return true
    }

    fun onMainPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (!crossfadeEnabled) return
        if (phase == Phase.CROSSFADING || phase == Phase.HANDOFF) {
            if (playWhenReady) {
                auxPlayer?.play()
                scheduleTickIfNeeded()
            } else {
                auxPlayer?.pause()
                handler.removeCallbacks(tickRunnable)
            }
        } else if (playWhenReady) {
            scheduleTickIfNeeded()
        }
    }

    fun onMainPlaybackStateChanged(playbackState: Int) {
        if (!crossfadeEnabled) return
        if (playbackState == Player.STATE_READY && mainPlayer.isPlaying) {
            scheduleTickIfNeeded()
        } else if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            if (phase == Phase.IDLE || phase == Phase.PREPARED) {
                clearPendingManualState()
                resetPreparedState()
            }
        }
    }

    fun onMainPositionDiscontinuity(reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK ||
            reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
        ) {
            if (phase == Phase.CROSSFADING) {
                cancelActiveCrossfadeAndKeepAuxStopped()
            } else if (phase == Phase.PREPARED) {
                clearPendingManualState()
                resetPreparedState()
            }
        }
    }

    fun onMainMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val action = resolveTransitionAction(
            isCrossfading = phase == Phase.CROSSFADING,
            isHandoff = phase == Phase.HANDOFF,
            reason = reason,
            transitionedMediaId = mediaItem?.mediaId,
            preparedTargetMediaId = preparedTargetMediaId
        )
        when (action) {
            TransitionAction.KEEP_HANDOFF -> {
                scheduleTickIfNeeded()
            }
            TransitionAction.ENTER_HANDOFF -> {
                val aux = auxPlayer
                if (aux != null) {
                    enterHandoffPhase(alreadyOnTargetItem = true)
                } else {
                    cancelActiveCrossfadeAndKeepAuxStopped()
                }
            }
            TransitionAction.CANCEL -> {
                clearPendingManualState()
                cancelActiveCrossfadeAndKeepAuxStopped()
            }
            TransitionAction.RESET_AND_RESCHEDULE -> {
                clearPendingManualState()
                resetPreparedState()
                if (crossfadeEnabled) {
                    scheduleTickIfNeeded()
                }
            }
        }
    }

    fun onTimelineChanged() {
        if (phase == Phase.PREPARED) {
            clearPendingManualState()
            resetPreparedState()
        }
    }

    fun release() {
        clearPendingManualState()
        handler.removeCallbacks(tickRunnable)
        auxPlayer?.run {
            removeListener(auxListener)
            release()
        }
        auxPlayer = null
        phase = Phase.IDLE
        mainPlayer.volume = focusVolumeMultiplier
    }

    private fun scheduleTickIfNeeded() {
        handler.removeCallbacks(tickRunnable)
        if (crossfadeEnabled &&
            (mainPlayer.isPlaying || phase == Phase.CROSSFADING || phase == Phase.HANDOFF)
        ) {
            handler.post(tickRunnable)
        }
    }

    private fun step() {
        if (!crossfadeEnabled) return
        val durationMs = mainPlayer.duration.takeIf { it > 0L } ?: C.TIME_UNSET
        val posMs = mainPlayer.currentPosition.coerceAtLeast(0L)

        when (phase) {
            Phase.IDLE, Phase.PREPARED -> {
                if (!mainPlayer.isPlaying || mainPlayer.playbackState != Player.STATE_READY) return
                if (durationMs == C.TIME_UNSET || durationMs <= MIN_TRACK_DURATION_FOR_CROSSFADE_MS) return
                if (mainPlayer.repeatMode == Player.REPEAT_MODE_ONE) return

                val currentIdx = mainPlayer.currentMediaItemIndex
                val currentItemId = mainPlayer.currentMediaItem?.mediaId ?: return
                val nextIdx = resolveNextWindowIndex(currentIdx, treatRepeatOneAsOff = false)
                if (nextIdx == C.INDEX_UNSET) return

                val overlapMs = computeCrossfadeWindowMs(durationMs, crossfadeSeconds)
                if (overlapMs <= 0L) return

                val nextItem = mainPlayer.getMediaItemAt(nextIdx)
                if (skippedPrepKey == (currentItemId to nextItem.mediaId)) return

                val remainingMs = (durationMs - posMs).coerceAtLeast(0L)
                val prerollThresholdMs = overlapMs + PREROLL_LEAD_MS

                if (remainingMs <= prerollThresholdMs) {
                    if (phase == Phase.IDLE ||
                        preparedSourceMediaId != currentItemId ||
                        preparedTargetMediaId != nextItem.mediaId ||
                        preparedTargetIndex != nextIdx
                    ) {
                        prepareAuxDeck(
                            sourceId = currentItemId,
                            targetIdx = nextIdx,
                            targetItem = nextItem
                        )
                    }
                }

                if (remainingMs in 1L..overlapMs && phase == Phase.PREPARED) {
                    val aux = auxPlayer
                    if (aux != null && aux.playbackState == Player.STATE_READY && !auxLoadFailed) {
                        val safeOverlapMs = minOf(overlapMs, remainingMs)
                            .coerceAtLeast(MIN_EFFECTIVE_FADE_MS)
                        startCrossfade(overlapMs = safeOverlapMs, manual = false)
                    } else if (auxLoadFailed || remainingMs <= HANDOFF_SAFETY_MARGIN_MS + 220L) {
                        // Next track is not preloaded/ready before EOF -> abort cleanly so mainPlayer advances smoothly
                        skippedPrepKey = currentItemId to nextItem.mediaId
                        cancelActiveCrossfadeAndKeepAuxStopped()
                    }
                }
            }

            Phase.CROSSFADING -> {
                if (!mainPlayer.playWhenReady) return
                val progress = currentFadeProgress()
                val (outVol, inVol) = computeEqualPowerVolumes(progress)
                mainPlayer.volume = outVol * focusVolumeMultiplier
                auxPlayer?.volume = inVol * focusVolumeMultiplier

                val remainingMs = if (durationMs != C.TIME_UNSET) {
                    (durationMs - posMs).coerceAtLeast(0L)
                } else {
                    Long.MAX_VALUE
                }
                if (progress >= 1f || remainingMs <= HANDOFF_SAFETY_MARGIN_MS) {
                    enterHandoffPhase(alreadyOnTargetItem = false)
                }
            }

            Phase.HANDOFF -> {
                val now = SystemClock.elapsedRealtime()
                val aux = auxPlayer
                if (aux == null) {
                    finishHandoffCleanup()
                    return
                }

                if (microBlendStartMs == 0L) {
                    val mainReadyOnTarget = mainPlayer.currentMediaItemIndex == preparedTargetIndex &&
                        mainPlayer.playbackState == Player.STATE_READY &&
                        mainPlayer.isPlaying
                    val timedOut = (now - handoffStartRealtimeMs) >= HANDOFF_READY_TIMEOUT_MS

                    if (mainReadyOnTarget) {
                        val driftMs = abs(mainPlayer.currentPosition - aux.currentPosition)
                        if (!handoffSyncedOnce && driftMs > HANDOFF_MAX_DRIFT_MS) {
                            handoffSyncedOnce = true
                            mainPlayer.seekTo((aux.currentPosition + 70L).coerceAtLeast(0L))
                            return
                        }
                        microBlendStartMs = now
                    } else if (timedOut) {
                        microBlendStartMs = now
                    }
                }

                if (microBlendStartMs > 0L) {
                    val p = ((now - microBlendStartMs).toFloat() / MICRO_BLEND_MS).coerceIn(0f, 1f)
                    val (auxOutVol, mainInVol) = computeEqualPowerVolumes(p)
                    mainPlayer.volume = mainInVol * focusVolumeMultiplier
                    aux.volume = auxOutVol * focusVolumeMultiplier
                    if (p >= 1f) {
                        finishHandoffCleanup()
                    }
                }
            }
        }
    }

    private fun resolveNextWindowIndex(currentIndex: Int, treatRepeatOneAsOff: Boolean): Int {
        val timeline = mainPlayer.currentTimeline
        if (timeline.isEmpty || currentIndex !in 0 until timeline.windowCount) {
            return C.INDEX_UNSET
        }
        val mode = if (treatRepeatOneAsOff && mainPlayer.repeatMode == Player.REPEAT_MODE_ONE) {
            Player.REPEAT_MODE_OFF
        } else {
            mainPlayer.repeatMode
        }
        return timeline.getNextWindowIndex(
            currentIndex,
            mode,
            mainPlayer.shuffleModeEnabled
        )
    }

    private fun ensureAuxPlayer(): ExoPlayer {
        val existing = auxPlayer
        if (existing != null) return existing
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, false)
            .build()
            .also { created ->
                created.repeatMode = Player.REPEAT_MODE_OFF
                created.volume = 0f
                val mainSessionId = mainPlayer.audioSessionId
                if (VixyAudioEffectsManager.isValidSessionId(mainSessionId)) {
                    runCatching { created.audioSessionId = mainSessionId }
                }
                created.addListener(auxListener)
                auxPlayer = created
            }
    }

    private fun prepareAuxDeck(sourceId: String, targetIdx: Int, targetItem: MediaItem) {
        onPreparingTargetMedia?.invoke(targetItem.mediaId)
        auxLoadFailed = false
        val aux = ensureAuxPlayer()
        val mainSessionId = mainPlayer.audioSessionId
        if (VixyAudioEffectsManager.isValidSessionId(mainSessionId) && aux.audioSessionId != mainSessionId) {
            runCatching { aux.audioSessionId = mainSessionId }
        }
        aux.repeatMode = Player.REPEAT_MODE_OFF
        aux.playWhenReady = false
        aux.volume = 0f
        aux.setMediaItem(targetItem, 0L)
        aux.prepare()
        preparedSourceMediaId = sourceId
        preparedTargetIndex = targetIdx
        preparedTargetMediaId = targetItem.mediaId
        phase = Phase.PREPARED
    }

    private fun startCrossfade(overlapMs: Long, manual: Boolean) {
        val aux = auxPlayer ?: return
        val margin = if (manual) 0L else HANDOFF_SAFETY_MARGIN_MS
        activeOverlapMs = (overlapMs - margin).coerceAtLeast(
            if (manual) MIN_MANUAL_FADE_MS else MIN_EFFECTIVE_FADE_MS
        )
        isManualCrossfadeActive = manual
        fadeStartRealtimeMs = SystemClock.elapsedRealtime()
        microBlendStartMs = 0L
        handoffSyncedOnce = false
        phase = Phase.CROSSFADING
        aux.volume = 0f
        aux.play()
        scheduleTickIfNeeded()
    }

    private fun currentFadeProgress(): Float {
        if (activeOverlapMs <= 0L) return 1f
        val elapsed = (SystemClock.elapsedRealtime() - fadeStartRealtimeMs).coerceAtLeast(0L)
        return (elapsed.toFloat() / activeOverlapMs.toFloat()).coerceIn(0f, 1f)
    }

    private fun enterHandoffPhase(alreadyOnTargetItem: Boolean) {
        val aux = auxPlayer
        if (aux == null || preparedTargetIndex !in 0 until mainPlayer.mediaItemCount) {
            finishHandoffCleanup()
            return
        }
        phase = Phase.HANDOFF
        handoffStartRealtimeMs = SystemClock.elapsedRealtime()
        microBlendStartMs = 0L
        handoffSyncedOnce = false
        handoffAuxTargetPosMs = (aux.currentPosition + HANDOFF_SEEK_LEAD_MS).coerceAtLeast(0L)

        mainPlayer.volume = 0f
        aux.volume = focusVolumeMultiplier

        if (alreadyOnTargetItem) {
            mainPlayer.seekTo(handoffAuxTargetPosMs)
        } else {
            mainPlayer.seekTo(preparedTargetIndex, handoffAuxTargetPosMs)
        }
        if (!mainPlayer.playWhenReady) {
            mainPlayer.play()
        }
    }

    private fun finishHandoffCleanup() {
        auxPlayer?.run {
            pause()
            stop()
            clearMediaItems()
            volume = 0f
        }
        mainPlayer.volume = focusVolumeMultiplier
        resetPreparedState()
    }

    private fun cancelActiveCrossfadeAndKeepAuxStopped() {
        auxPlayer?.run {
            pause()
            stop()
            clearMediaItems()
            volume = 0f
        }
        mainPlayer.volume = focusVolumeMultiplier
        resetPreparedState()
    }

    private fun cancelActiveCrossfadeAndReleaseAux() {
        handler.removeCallbacks(tickRunnable)
        auxPlayer?.run {
            removeListener(auxListener)
            release()
        }
        auxPlayer = null
        mainPlayer.volume = focusVolumeMultiplier
        resetPreparedState()
    }

    private fun clearPendingManualState() {
        handler.removeCallbacks(manualWaitTimeoutRunnable)
        pendingManualTargetIdx = C.INDEX_UNSET
        pendingManualTargetMediaId = null
        pendingManualOverlapMs = 0L
    }

    private fun resetPreparedState() {
        phase = Phase.IDLE
        preparedSourceMediaId = null
        preparedTargetIndex = C.INDEX_UNSET
        preparedTargetMediaId = null
        auxLoadFailed = false
        fadeStartRealtimeMs = 0L
        activeOverlapMs = 0L
        isManualCrossfadeActive = false
        handoffStartRealtimeMs = 0L
        handoffAuxTargetPosMs = 0L
        handoffSyncedOnce = false
        microBlendStartMs = 0L
    }

    companion object {
        const val MIN_CROSSFADE_SECONDS = 1
        const val MAX_CROSSFADE_SECONDS = 20
        private const val TICK_INTERVAL_MS = 24L
        private const val PREROLL_LEAD_MS = 6_500L
        private const val MIN_TRACK_DURATION_FOR_CROSSFADE_MS = 2_600L
        private const val HANDOFF_SAFETY_MARGIN_MS = 280L
        private const val MIN_EFFECTIVE_FADE_MS = 650L
        private const val MIN_MANUAL_FADE_MS = 450L
        private const val MANUAL_READY_WAIT_MS = 450L
        private const val HANDOFF_SEEK_LEAD_MS = 85L
        private const val HANDOFF_MAX_DRIFT_MS = 180L
        private const val HANDOFF_READY_TIMEOUT_MS = 2_000L
        private const val MICRO_BLEND_MS = 90L

        internal fun clampSeconds(seconds: Int): Int =
            seconds.coerceIn(MIN_CROSSFADE_SECONDS, MAX_CROSSFADE_SECONDS)

        /**
         * Computes the overlap window in milliseconds for [durationMs] and [crossfadeSeconds] (1..20s),
         * capping overlap on very short tracks so tracks don't skip mid-intro.
         */
        internal fun computeCrossfadeWindowMs(durationMs: Long, crossfadeSeconds: Int): Long {
            if (durationMs <= MIN_TRACK_DURATION_FOR_CROSSFADE_MS) return 0L
            val requestedMs = clampSeconds(crossfadeSeconds) * 1_000L
            val maxAllowedForTrack = (durationMs * 0.45f).toLong().coerceAtLeast(0L)
            return minOf(requestedMs, maxAllowedForTrack)
        }

        /**
         * Computes the overlap window for an immediate manual skip ("Next"), respecting track length
         * and clamping cleanly to the remaining time so the outgoing player doesn't hit EOF mid-fade.
         */
        internal fun computeManualCrossfadeWindowMs(
            durationMs: Long,
            remainingMs: Long,
            crossfadeSeconds: Int
        ): Long {
            val baseWindow = if (durationMs > 0L && durationMs != C.TIME_UNSET) {
                computeCrossfadeWindowMs(durationMs, crossfadeSeconds)
            } else {
                clampSeconds(crossfadeSeconds) * 1_000L
            }
            if (baseWindow <= 0L) return 0L
            val maxSafeRemaining = (remainingMs - HANDOFF_SAFETY_MARGIN_MS).coerceAtLeast(0L)
            val bounded = minOf(baseWindow, maxSafeRemaining)
            return if (bounded >= MIN_MANUAL_FADE_MS) bounded else 0L
        }

        /**
         * Equal-power crossfade curve preserving perceived loudness across the transition.
         * Returns Pair(outgoingVolume, incomingVolume) in [0f, 1f].
         */
        internal fun computeEqualPowerVolumes(progress: Float): Pair<Float, Float> {
            val p = progress.coerceIn(0f, 1f).toDouble()
            val angle = p * (PI / 2.0)
            val outVol = cos(angle).toFloat().coerceIn(0f, 1f)
            val inVol = sin(angle).toFloat().coerceIn(0f, 1f)
            return outVol to inVol
        }

        internal fun shouldTriggerCrossfade(
            enabled: Boolean,
            isPlaying: Boolean,
            repeatMode: Int,
            hasNextItem: Boolean,
            durationMs: Long,
            positionMs: Long,
            crossfadeSeconds: Int
        ): Boolean {
            if (!enabled || !isPlaying || !hasNextItem) return false
            if (repeatMode == Player.REPEAT_MODE_ONE) return false
            val overlapMs = computeCrossfadeWindowMs(durationMs, crossfadeSeconds)
            if (overlapMs <= 0L) return false
            val remainingMs = durationMs - positionMs.coerceAtLeast(0L)
            return remainingMs in 1L..overlapMs
        }

        internal fun resolveTransitionAction(
            isCrossfading: Boolean,
            isHandoff: Boolean,
            reason: Int,
            transitionedMediaId: String?,
            preparedTargetMediaId: String?
        ): TransitionAction {
            if (!isCrossfading && !isHandoff) {
                return TransitionAction.RESET_AND_RESCHEDULE
            }
            val matchesTarget = !transitionedMediaId.isNullOrBlank() &&
                transitionedMediaId == preparedTargetMediaId
            if (!matchesTarget) {
                return TransitionAction.CANCEL
            }
            if (isHandoff &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            ) {
                return TransitionAction.KEEP_HANDOFF
            }
            if (isCrossfading && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                return TransitionAction.ENTER_HANDOFF
            }
            return TransitionAction.CANCEL
        }
    }
}
