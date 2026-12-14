package com.example.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Dual-deck equal-power crossfade engine for [VixyPlaybackService].
 *
 * Pre-buffers the upcoming timeline item (respecting ShuffleOrder and RepeatMode) on a secondary
 * [ExoPlayer] deck and smoothly blends outgoing -> incoming audio over 1..20 seconds before handing
 * control back to the primary session player with zero silence gap.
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

    private val handler = Handler(Looper.getMainLooper())
    private var auxPlayer: ExoPlayer? = null

    private var crossfadeEnabled = false
    private var crossfadeSeconds = 6
    private var focusVolumeMultiplier = 1f

    private var phase = Phase.IDLE
    private var preparedSourceMediaId: String? = null
    private var preparedTargetIndex = C.INDEX_UNSET
    private var preparedTargetMediaId: String? = null

    private var fadeStartRealtimeMs = 0L
    private var activeOverlapMs = 0L
    private var handoffStartRealtimeMs = 0L
    private var handoffAuxTargetPosMs = 0L
    private var microBlendStartMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!crossfadeEnabled) return
            step()
            if (crossfadeEnabled && (mainPlayer.isPlaying || phase == Phase.CROSSFADING || phase == Phase.HANDOFF)) {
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
            cancelActiveCrossfadeAndReleaseAux()
            return
        }
        if (changed) {
            scheduleTickIfNeeded()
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
                    mainPlayer.volume = p * focusVolumeMultiplier
                    auxPlayer?.volume = (1f - p) * focusVolumeMultiplier
                } else {
                    mainPlayer.volume = 0f
                    auxPlayer?.volume = focusVolumeMultiplier
                }
            }
        }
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
                resetPreparedState()
            }
        }
    }

    fun onMainMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (phase == Phase.CROSSFADING || phase == Phase.HANDOFF) {
            val transitionedId = mediaItem?.mediaId
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                transitionedId != null &&
                transitionedId == preparedTargetMediaId
            ) {
                // Main player naturally advanced into the target track; sync it silently to aux position
                val aux = auxPlayer
                if (aux != null && phase == Phase.CROSSFADING) {
                    enterHandoffPhase(alreadyOnTargetItem = true)
                    return
                }
                if (aux != null && mainPlayer.currentPosition < (aux.currentPosition - 400L).coerceAtLeast(0L)) {
                    mainPlayer.seekTo((aux.currentPosition + 100L).coerceAtLeast(0L))
                }
                return
            }
            cancelActiveCrossfadeAndKeepAuxStopped()
            return
        }
        resetPreparedState()
        if (crossfadeEnabled) {
            scheduleTickIfNeeded()
        }
    }

    fun onTimelineChanged() {
        if (phase == Phase.PREPARED) {
            resetPreparedState()
        }
    }

    fun release() {
        handler.removeCallbacks(tickRunnable)
        auxPlayer?.release()
        auxPlayer = null
        phase = Phase.IDLE
        mainPlayer.volume = focusVolumeMultiplier
    }

    private fun scheduleTickIfNeeded() {
        handler.removeCallbacks(tickRunnable)
        if (crossfadeEnabled && (mainPlayer.isPlaying || phase == Phase.CROSSFADING || phase == Phase.HANDOFF)) {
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
                val nextIdx = resolveNextWindowIndex(currentIdx)
                if (nextIdx == C.INDEX_UNSET) return

                val overlapMs = computeCrossfadeWindowMs(durationMs, crossfadeSeconds)
                if (overlapMs <= 0L) return

                val remainingMs = (durationMs - posMs).coerceAtLeast(0L)
                val prerollThresholdMs = overlapMs + PREROLL_LEAD_MS

                if (remainingMs <= prerollThresholdMs) {
                    val nextItem = mainPlayer.getMediaItemAt(nextIdx)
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
                    startCrossfade(overlapMs)
                }
            }

            Phase.CROSSFADING -> {
                if (!mainPlayer.playWhenReady) return
                val progress = currentFadeProgress()
                val (outVol, inVol) = computeEqualPowerVolumes(progress)
                mainPlayer.volume = outVol * focusVolumeMultiplier
                auxPlayer?.volume = inVol * focusVolumeMultiplier

                val remainingMs = if (durationMs != C.TIME_UNSET) (durationMs - posMs).coerceAtLeast(0L) else Long.MAX_VALUE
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

                    if (mainReadyOnTarget || timedOut) {
                        microBlendStartMs = now
                    }
                }

                if (microBlendStartMs > 0L) {
                    val p = ((now - microBlendStartMs).toFloat() / MICRO_BLEND_MS).coerceIn(0f, 1f)
                    mainPlayer.volume = p * focusVolumeMultiplier
                    aux.volume = (1f - p) * focusVolumeMultiplier
                    if (p >= 1f) {
                        finishHandoffCleanup()
                    }
                }
            }
        }
    }

    private fun resolveNextWindowIndex(currentIndex: Int): Int {
        val timeline = mainPlayer.currentTimeline
        if (timeline.isEmpty || currentIndex !in 0 until timeline.windowCount) {
            return C.INDEX_UNSET
        }
        return timeline.getNextWindowIndex(
            currentIndex,
            mainPlayer.repeatMode,
            mainPlayer.shuffleModeEnabled
        )
    }

    private fun ensureAuxPlayer(): ExoPlayer {
        return auxPlayer ?: ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, false)
            .build()
            .also {
                it.volume = 0f
                auxPlayer = it
            }
    }

    private fun prepareAuxDeck(sourceId: String, targetIdx: Int, targetItem: MediaItem) {
        onPreparingTargetMedia?.invoke(targetItem.mediaId)
        val aux = ensureAuxPlayer()
        aux.playWhenReady = false
        aux.volume = 0f
        aux.setMediaItem(targetItem, 0L)
        aux.prepare()
        preparedSourceMediaId = sourceId
        preparedTargetIndex = targetIdx
        preparedTargetMediaId = targetItem.mediaId
        phase = Phase.PREPARED
    }

    private fun startCrossfade(overlapMs: Long) {
        val aux = auxPlayer ?: return
        activeOverlapMs = (overlapMs - HANDOFF_SAFETY_MARGIN_MS).coerceAtLeast(MIN_EFFECTIVE_FADE_MS)
        fadeStartRealtimeMs = SystemClock.elapsedRealtime()
        microBlendStartMs = 0L
        phase = Phase.CROSSFADING
        aux.volume = 0f
        aux.play()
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
        handoffAuxTargetPosMs = (aux.currentPosition + 110L).coerceAtLeast(0L)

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
        auxPlayer?.release()
        auxPlayer = null
        mainPlayer.volume = focusVolumeMultiplier
        resetPreparedState()
    }

    private fun resetPreparedState() {
        phase = Phase.IDLE
        preparedSourceMediaId = null
        preparedTargetIndex = C.INDEX_UNSET
        preparedTargetMediaId = null
        fadeStartRealtimeMs = 0L
        activeOverlapMs = 0L
        handoffStartRealtimeMs = 0L
        handoffAuxTargetPosMs = 0L
        microBlendStartMs = 0L
    }

    companion object {
        const val MIN_CROSSFADE_SECONDS = 1
        const val MAX_CROSSFADE_SECONDS = 20
        private const val TICK_INTERVAL_MS = 32L
        private const val PREROLL_LEAD_MS = 4_500L
        private const val MIN_TRACK_DURATION_FOR_CROSSFADE_MS = 2_600L
        private const val HANDOFF_SAFETY_MARGIN_MS = 280L
        private const val MIN_EFFECTIVE_FADE_MS = 650L
        private const val HANDOFF_READY_TIMEOUT_MS = 1_100L
        private const val MICRO_BLEND_MS = 75L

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
    }
}
