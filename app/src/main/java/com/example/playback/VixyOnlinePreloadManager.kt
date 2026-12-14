package com.example.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.data.model.AudioSourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure policy engine deciding when online song preloading should run and which
 * temporary cache keys should be retained vs deleted on rolling track transitions.
 */
object OnlinePreloadPolicy {

    data class PreloadTrackDescriptor(
        val mediaId: String,
        val uriString: String,
        val sourceType: AudioSourceType
    )

    sealed interface PreloadDecision {
        /** Preload disabled, playback stopped/ended, or playing a local track -> clear temp cache. */
        data object DisabledAndClear : PreloadDecision

        /** Do not start a new download right now, but retain [retainKeys] and prune stale entries. */
        data class HoldAndRetain(val retainKeys: Set<String>) : PreloadDecision

        /** Activating/playing online track -> retain [retainKeys], prune older entries, preload [target]. */
        data class PreloadNext(
            val target: PreloadTrackDescriptor,
            val retainKeys: Set<String>
        ) : PreloadDecision
    }

    fun isOnlineUriString(uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        return uriString.startsWith("http://", ignoreCase = true) ||
            uriString.startsWith("https://", ignoreCase = true) ||
            uriString.startsWith("vixy-yt://", ignoreCase = true) ||
            uriString.startsWith("vixy-track://", ignoreCase = true)
    }

    fun isOnlineTrack(track: PreloadTrackDescriptor?): Boolean {
        if (track == null || track.mediaId.isBlank()) return false
        return track.sourceType == AudioSourceType.REMOTE_FREE && isOnlineUriString(track.uriString)
    }

    fun evaluate(
        preloadEnabled: Boolean,
        isPlaying: Boolean,
        playbackState: Int,
        currentTrack: PreloadTrackDescriptor?,
        currentIndex: Int,
        repeatMode: Int,
        nextIndex: Int,
        nextTrack: PreloadTrackDescriptor?,
        isNextAlreadyOffline: Boolean
    ): PreloadDecision {
        if (!preloadEnabled) {
            return PreloadDecision.DisabledAndClear
        }
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            return PreloadDecision.DisabledAndClear
        }
        // Core requirement: preloading ONLY works when the currently playing track is online.
        if (!isOnlineTrack(currentTrack)) {
            return PreloadDecision.DisabledAndClear
        }

        val currentId = currentTrack!!.mediaId
        val validNextCandidate = nextTrack?.takeIf {
            repeatMode != Player.REPEAT_MODE_ONE &&
                nextIndex != C.INDEX_UNSET &&
                nextIndex != currentIndex &&
                it.mediaId != currentId &&
                isOnlineTrack(it) &&
                !isNextAlreadyOffline
        }

        // While buffering or paused, keep current + planned next temp cache intact, don't start new download yet.
        if (!isPlaying || playbackState != Player.STATE_READY) {
            val retain = buildSet {
                add(currentId)
                if (validNextCandidate != null) add(validNextCandidate.mediaId)
            }
            return PreloadDecision.HoldAndRetain(retainKeys = retain)
        }

        if (validNextCandidate == null) {
            return PreloadDecision.HoldAndRetain(retainKeys = setOf(currentId))
        }

        return PreloadDecision.PreloadNext(
            target = validNextCandidate,
            retainKeys = setOf(currentId, validNextCandidate.mediaId)
        )
    }
}

/**
 * Coordinates rolling temporary preloading of the next online track while the current online track
 * plays, ensuring [VixyCrossfadeEngine] and track advances start cleanly without buffering stalls
 * and deleting consumed temporary cache entries immediately once playback moves on.
 */
@OptIn(UnstableApi::class)
class VixyOnlinePreloadManager(
    context: Context,
    private val mainPlayer: ExoPlayer
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var preloadEnabled = true
    private var activePreloadJob: Job? = null
    private var activeTargetMediaId: String? = null
    private var activeTargetUri: String? = null
    private var lastRetainedKeys: Set<String> = emptySet()

    private val evaluateRunnable = Runnable { evaluateAndScheduleNow() }

    fun setEnabled(enabled: Boolean) {
        if (preloadEnabled == enabled) return
        preloadEnabled = enabled
        onPlaybackStateDirty(immediate = true)
    }

    fun onPlaybackStateDirty(immediate: Boolean = false) {
        mainHandler.removeCallbacks(evaluateRunnable)
        if (immediate) {
            evaluateAndScheduleNow()
        } else {
            mainHandler.post(evaluateRunnable)
        }
    }

    /**
     * Called right before [VixyCrossfadeEngine] prepares aux deck or when [mainPlayer] transitions
     * onto [mediaId] so any active writer immediately yields its span lock while keeping all
     * preloaded fragments intact on disk.
     */
    fun onPlaybackAboutToPrepareTrack(mediaId: String?) {
        if (mediaId.isNullOrBlank()) return
        if (activeTargetMediaId == mediaId) {
            CacheManager.cancelPreloadForPlayback(mediaId)
        }
    }

    fun release() {
        mainHandler.removeCallbacks(evaluateRunnable)
        cancelActiveDownload(forEarlyPlayback = false)
        ioScope.launch {
            CacheManager.clearTempPreloadCache(appContext)
        }.invokeOnCompletion {
            ioScope.cancel()
        }
    }

    private fun evaluateAndScheduleNow() {
        val currentIdx = mainPlayer.currentMediaItemIndex
        val currentItem = mainPlayer.currentMediaItem
        val currentDesc = toDescriptor(currentItem)

        val nextIdx = resolveNextWindowIndex(currentIdx)
        val nextItem = if (nextIdx in 0 until mainPlayer.mediaItemCount) {
            mainPlayer.getMediaItemAt(nextIdx)
        } else {
            null
        }
        val nextDesc = toDescriptor(nextItem)
        val isNextOffline = nextDesc != null && CacheManager.isTrackCached(
            context = appContext,
            cacheKey = nextDesc.mediaId,
            uri = nextDesc.uriString
        )

        val decision = OnlinePreloadPolicy.evaluate(
            preloadEnabled = preloadEnabled,
            isPlaying = mainPlayer.isPlaying,
            playbackState = mainPlayer.playbackState,
            currentTrack = currentDesc,
            currentIndex = currentIdx,
            repeatMode = mainPlayer.repeatMode,
            nextIndex = nextIdx,
            nextTrack = nextDesc,
            isNextAlreadyOffline = isNextOffline
        )

        when (decision) {
            OnlinePreloadPolicy.PreloadDecision.DisabledAndClear -> {
                cancelActiveDownload(forEarlyPlayback = false)
                if (lastRetainedKeys.isNotEmpty() || !preloadEnabled) {
                    lastRetainedKeys = emptySet()
                    ioScope.launch {
                        CacheManager.clearTempPreloadCache(appContext)
                    }
                }
            }

            is OnlinePreloadPolicy.PreloadDecision.HoldAndRetain -> {
                val targetIsStillRelevant = activeTargetMediaId != null && activeTargetMediaId in decision.retainKeys
                if (activePreloadJob?.isActive == true) {
                    cancelActiveDownload(forEarlyPlayback = targetIsStillRelevant)
                }
                pruneTempCacheIfNeeded(decision.retainKeys)
            }

            is OnlinePreloadPolicy.PreloadDecision.PreloadNext -> {
                pruneTempCacheIfNeeded(decision.retainKeys)

                val target = decision.target
                val sameTargetInFlight = activePreloadJob?.isActive == true &&
                    activeTargetMediaId == target.mediaId &&
                    activeTargetUri == target.uriString
                if (sameTargetInFlight) return

                // If previous preload target is now the current playing track, preserve its cached bytes
                val preservePreviousForCurrent = activeTargetMediaId != null &&
                    activeTargetMediaId == currentDesc?.mediaId
                cancelActiveDownload(forEarlyPlayback = preservePreviousForCurrent)

                activeTargetMediaId = target.mediaId
                activeTargetUri = target.uriString
                val jobTargetId = target.mediaId
                val jobTargetUri = target.uriString
                val retainAtLaunch = decision.retainKeys

                lateinit var launchedJob: Job
                launchedJob = ioScope.launch {
                    // Brief settle debounce so rapid track-skipping doesn't churn network requests
                    delay(PRELOAD_SETTLE_DELAY_MS)
                    if (!launchedJob.isActive) return@launch

                    // Always prune older finished temp entries before writing the next online song
                    CacheManager.retainOnlyTempPreloadedKeys(appContext, retainAtLaunch)
                    if (!launchedJob.isActive) return@launch

                    runCatching {
                        CacheManager.preloadTrackToTempCache(
                            context = appContext,
                            cacheKey = jobTargetId,
                            uri = jobTargetUri.toUri(),
                            isCancelled = { !launchedJob.isActive }
                        )
                    }
                }
                launchedJob.invokeOnCompletion {
                    mainHandler.post {
                        if (activePreloadJob === launchedJob) {
                            activePreloadJob = null
                            activeTargetMediaId = null
                            activeTargetUri = null
                        }
                    }
                }
                activePreloadJob = launchedJob
            }
        }
    }

    private fun cancelActiveDownload(forEarlyPlayback: Boolean) {
        val currentTargetId = activeTargetMediaId
        if (forEarlyPlayback && !currentTargetId.isNullOrBlank()) {
            CacheManager.cancelPreloadForPlayback(currentTargetId)
        } else {
            CacheManager.cancelActivePreloadAsSuperseded()
        }
        activePreloadJob?.cancel()
        activePreloadJob = null
        activeTargetMediaId = null
        activeTargetUri = null
    }

    private fun pruneTempCacheIfNeeded(retainKeys: Set<String>) {
        if (retainKeys == lastRetainedKeys) return
        lastRetainedKeys = retainKeys
        ioScope.launch {
            CacheManager.retainOnlyTempPreloadedKeys(appContext, retainKeys)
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

    private fun toDescriptor(mediaItem: MediaItem?): OnlinePreloadPolicy.PreloadTrackDescriptor? {
        mediaItem ?: return null
        val id = mediaItem.mediaId.ifBlank { return null }
        val track = PlaybackQueueManager.toTrack(mediaItem)
        val uri = track?.uri
            ?: mediaItem.localConfiguration?.uri?.toString()
            ?: return null
        val sourceType = track?.sourceType ?: PlaybackQueueManager.extractSourceType(mediaItem)
        return OnlinePreloadPolicy.PreloadTrackDescriptor(
            mediaId = id,
            uriString = uri,
            sourceType = sourceType
        )
    }

    companion object {
        private const val PRELOAD_SETTLE_DELAY_MS = 450L
    }
}
