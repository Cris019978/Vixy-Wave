package com.example.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.example.data.model.Track
import com.google.common.util.concurrent.ListenableFuture
import com.vixy.audio.dsp.AudioDspConfig
import com.vixy.audio.dsp.VixyDspPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackStateSnapshot(
    val isConnected: Boolean = false,
    val isPlaying: Boolean = false,
    val isReady: Boolean = false,
    val isBuffering: Boolean = false,
    val currentMediaId: String? = null,
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val playbackSpeed: Float = 1.0f,
    val eqPresetIndex: Int = 0,
    val queueTracks: List<Track> = emptyList(),
    val queueTimelineIndices: List<Int> = emptyList(),
    val audioEffectsState: AudioEffectsAppliedState = AudioEffectsAppliedState(),
    val errorMessage: String? = null
) {
    fun resolveTimelineIndex(displayIndex: Int): Int =
        queueTimelineIndices.getOrNull(displayIndex) ?: displayIndex
}

/**
 * UI-lifecycle-aware bridge between ViewModel/Activity and VixyPlaybackService.
 * Uses Media3 MediaController so background audio continues uninterrupted when
 * the UI is minimized or screen turns off.
 */
class PlaybackController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(PlaybackStateSnapshot())
    val state: StateFlow<PlaybackStateSnapshot> = _state.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var tickerJob: Job? = null
    private var pendingDspConfig: AudioDspConfig? = null
    private var pendingCrossfadeConfig: Pair<Boolean, Int>? = null
    private var pendingPreloadEnabled: Boolean? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val queueChanged = events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED
            )
            syncFromPlayer(player, refreshQueue = queueChanged)
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isReady = false,
                    isBuffering = false,
                    isPlaying = false,
                    errorMessage = mapPlaybackError(error)
                )
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun mapPlaybackError(error: PlaybackException): String {
        var current: Throwable? = error.cause
        var depth = 0
        var invalidCode: Int? = null
        while (current != null && depth < 6) {
            if (current is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                invalidCode = current.responseCode
                break
            }
            if (current is java.net.SocketTimeoutException) {
                return "Tiempo de espera agotado al cargar el audio. Reintenta."
            }
            if (current is java.net.UnknownHostException || current is java.net.ConnectException) {
                return "Sin conexión a internet para cargar esta pista."
            }
            current = current.cause
            depth++
        }

        return when {
            invalidCode == 404 || invalidCode == 410 ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "El stream no está disponible o expiró (404). Toca de nuevo para reintentar."
            invalidCode == 403 ->
                "La fuente rechazó temporalmente el acceso (403). Reintenta."
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Tiempo de espera agotado al conectar con la fuente de audio. Reintenta."
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                "Sin conexión o red inestable. Reintenta."
            else -> error.localizedMessage ?: "No se pudo reproducir este audio."
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            val applied = AudioEffectsAppliedState.fromBundle(extras) ?: return
            _state.update { it.copy(audioEffectsState = applied) }
        }
    }

    fun connect() {
        if (controllerFuture != null) return
        val token = SessionToken(
            context,
            ComponentName(context, VixyPlaybackService::class.java)
        )
        val future = MediaController.Builder(context, token)
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture = future

        scope.launch(Dispatchers.Main.immediate) {
            runCatching { future.await() }
                .onSuccess { mediaController ->
                    controller = mediaController
                    mediaController.addListener(playerListener)
                    syncFromPlayer(mediaController)
                    AudioEffectsAppliedState.fromBundle(mediaController.sessionExtras)?.let { initialFx ->
                        _state.update { it.copy(audioEffectsState = initialFx) }
                    }
                    pendingDspConfig?.let { config ->
                        sendDspConfigCommand(mediaController, config)
                    }
                    pendingCrossfadeConfig?.let { (enabled, seconds) ->
                        sendCrossfadeConfigCommand(mediaController, enabled, seconds)
                    }
                    pendingPreloadEnabled?.let { enabled ->
                        sendPreloadConfigCommand(mediaController, enabled)
                    }
                }
                .onFailure { throwable ->
                    _state.update {
                        it.copy(
                            isConnected = false,
                            errorMessage = throwable.localizedMessage
                        )
                    }
                }
        }
    }

    fun disconnect() {
        stopTicker()
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        _state.update { it.copy(audioEffectsState = AudioEffectsAppliedState()) }
    }

    fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long = 0L, autoPlay: Boolean = true) {
        val mediaController = controller ?: return
        if (tracks.isEmpty()) return
        setFullMediaItemsChunked(
            mediaController = mediaController,
            tracks = tracks,
            startIndex = startIndex.coerceIn(0, tracks.lastIndex),
            startPositionMs = startPositionMs.coerceAtLeast(0L),
            autoPlay = autoPlay
        )
        if (mediaController.shuffleModeEnabled && tracks.size > 1) {
            mediaController.sendCustomCommand(
                SessionCommand(VixyPlaybackService.CMD_RESHUFFLE_KEEP_CURRENT, Bundle.EMPTY),
                Bundle.EMPTY
            )
        }
        syncFromPlayer(mediaController, refreshQueue = true)
    }

    private fun setFullMediaItemsChunked(
        mediaController: MediaController,
        tracks: List<Track>,
        startIndex: Int,
        startPositionMs: Long,
        autoPlay: Boolean
    ) {
        if (tracks.size <= MAX_BINDER_BATCH_SIZE) {
            val items = PlaybackQueueManager.toMediaItems(tracks)
            mediaController.setMediaItems(items, startIndex, startPositionMs)
            mediaController.prepare()
            mediaController.playWhenReady = autoPlay
            return
        }
        val initialWindow = PlaybackQueueManager.buildQueueWindow(
            tracks = tracks,
            targetIndex = startIndex,
            maxItems = MAX_BINDER_BATCH_SIZE
        )
        val initialItems = PlaybackQueueManager.toMediaItems(initialWindow.windowTracks)
        mediaController.setMediaItems(initialItems, initialWindow.targetIndexInWindow, startPositionMs)
        mediaController.prepare()
        mediaController.playWhenReady = autoPlay

        val headEnd = initialWindow.windowStartIndex
        var insertedHead = 0
        if (headEnd > 0) {
            val headTracks = tracks.subList(0, headEnd)
            for (chunk in headTracks.chunked(MAX_BINDER_BATCH_SIZE)) {
                mediaController.addMediaItems(insertedHead, PlaybackQueueManager.toMediaItems(chunk))
                insertedHead += chunk.size
            }
        }
        val tailStart = headEnd + initialWindow.windowTracks.size
        if (tailStart < tracks.size) {
            val tailTracks = tracks.subList(tailStart, tracks.size)
            for (chunk in tailTracks.chunked(MAX_BINDER_BATCH_SIZE)) {
                mediaController.addMediaItems(PlaybackQueueManager.toMediaItems(chunk))
            }
        }
    }

    /**
     * Plays [track] immediately while ensuring upcoming tracks are queued right behind it
     * so "Up Next / Siguientes canciones" always displays both the playing song and following tracks.
     */
    fun playTrackWithUpcoming(track: Track, upcomingTracks: List<Track>) {
        val mediaController = controller ?: return
        val existingIdx = (0 until mediaController.mediaItemCount).indexOfFirst { idx ->
            mediaController.getMediaItemAt(idx).mediaId == track.id
        }
        if (existingIdx >= 0 && mediaController.mediaItemCount > 1 && upcomingTracks.isEmpty()) {
            mediaController.replaceMediaItem(existingIdx, PlaybackQueueManager.toMediaItem(track))
            mediaController.seekTo(existingIdx, 0L)
            mediaController.prepare()
            mediaController.play()
            syncFromPlayer(mediaController)
            return
        }

        val combined = if (upcomingTracks.isNotEmpty()) {
            (listOf(track) + upcomingTracks.filter { it.id != track.id }).distinctBy { it.id }
        } else {
            val currentList = (0 until mediaController.mediaItemCount)
                .mapNotNull { PlaybackQueueManager.toTrack(mediaController.getMediaItemAt(it)) }
                .filter { it.id != track.id }
            listOf(track) + currentList
        }
        setQueueAndPlay(combined, startIndex = 0, startPositionMs = 0L, autoPlay = true)
    }

    fun playImmediateTrack(track: Track) {
        playTrackWithUpcoming(track, emptyList())
    }

    fun jumpToQueueIndex(index: Int, updatedTrack: Track? = null) {
        val mediaController = controller ?: return
        if (index !in 0 until mediaController.mediaItemCount) return
        if (updatedTrack != null) {
            mediaController.replaceMediaItem(index, PlaybackQueueManager.toMediaItem(updatedTrack))
        } else if (pendingCrossfadeConfig?.first == true &&
            mediaController.isPlaying &&
            index != mediaController.currentMediaItemIndex
        ) {
            val args = Bundle().apply {
                putInt(VixyPlaybackService.ARG_TARGET_INDEX, index)
            }
            mediaController.sendCustomCommand(
                SessionCommand(VixyPlaybackService.CMD_CROSSFADE_JUMP_TO_INDEX, Bundle.EMPTY),
                args
            )
            return
        }
        mediaController.seekTo(index, 0L)
        mediaController.prepare()
        mediaController.play()
        syncFromPlayer(mediaController)
    }

    /**
     * Hot-swaps the currently playing item (e.g. after switching streaming audio quality)
     * while preserving its exact millisecond position, queue context, and play/pause state.
     */
    fun reloadCurrentTrackAtCurrentPosition(updatedTrack: Track? = null) {
        val mediaController = controller ?: return
        val currentIdx = mediaController.currentMediaItemIndex
        val count = mediaController.mediaItemCount
        if (currentIdx !in 0 until count) return

        val exactPositionMs = mediaController.currentPosition.coerceAtLeast(0L)
        val wasPlaying = mediaController.isPlaying || mediaController.playWhenReady

        val currentQueue = (0 until count).mapNotNull { idx ->
            if (idx == currentIdx && updatedTrack != null) {
                updatedTrack
            } else {
                PlaybackQueueManager.toTrack(mediaController.getMediaItemAt(idx))
            }
        }
        if (currentQueue.isEmpty()) return

        setFullMediaItemsChunked(
            mediaController = mediaController,
            tracks = currentQueue,
            startIndex = currentIdx.coerceIn(0, currentQueue.lastIndex),
            startPositionMs = exactPositionMs,
            autoPlay = wasPlaying
        )
        syncFromPlayer(mediaController, refreshQueue = true)
    }

    fun enqueueTrack(track: Track) {
        enqueueTracks(listOf(track))
    }

    fun enqueueTracks(tracks: List<Track>) {
        val mediaController = controller ?: return
        if (tracks.isEmpty()) return
        val existingIds = (0 until mediaController.mediaItemCount)
            .map { mediaController.getMediaItemAt(it).mediaId }
            .toHashSet()
        val toAdd = tracks.asSequence()
            .filter { existingIds.add(it.id) }
            .map { PlaybackQueueManager.toMediaItem(it) }
            .toList()
        if (toAdd.isNotEmpty()) {
            for (chunk in toAdd.chunked(MAX_BINDER_BATCH_SIZE)) {
                mediaController.addMediaItems(chunk)
            }
            if (mediaController.playbackState == Player.STATE_IDLE) {
                mediaController.prepare()
            }
            syncFromPlayer(mediaController, refreshQueue = true)
        }
    }

    fun togglePlayPause() {
        val mediaController = controller ?: return
        if (mediaController.isPlaying) {
            mediaController.pause()
        } else {
            if (mediaController.playbackState == Player.STATE_IDLE && mediaController.mediaItemCount > 0) {
                mediaController.prepare()
            }
            mediaController.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val mediaController = controller ?: return
        val duration = mediaController.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val clamped = positionMs.coerceIn(0L, duration)
        mediaController.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        val mediaController = controller ?: return
        val duration = mediaController.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = (mediaController.currentPosition + deltaMs).coerceIn(0L, duration)
        mediaController.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun moveQueueItem(fromDisplayIndex: Int, toDisplayIndex: Int) {
        val mediaController = controller ?: return
        val count = mediaController.mediaItemCount
        if (fromDisplayIndex !in 0 until count || toDisplayIndex !in 0 until count || fromDisplayIndex == toDisplayIndex) return
        if (mediaController.shuffleModeEnabled) {
            val args = Bundle().apply {
                putInt(VixyPlaybackService.ARG_FROM_ORDER_POS, fromDisplayIndex)
                putInt(VixyPlaybackService.ARG_TO_ORDER_POS, toDisplayIndex)
            }
            mediaController.sendCustomCommand(
                SessionCommand(VixyPlaybackService.CMD_MOVE_SHUFFLE_ITEM, Bundle.EMPTY),
                args
            )
        } else {
            mediaController.moveMediaItem(fromDisplayIndex, toDisplayIndex)
            syncFromPlayer(mediaController, refreshQueue = true)
        }
    }

    fun removeQueueItemAt(displayIndex: Int) {
        val mediaController = controller ?: return
        val count = mediaController.mediaItemCount
        val timelineIdx = _state.value.resolveTimelineIndex(displayIndex)
        if (timelineIdx !in 0 until count) return
        if (timelineIdx == mediaController.currentMediaItemIndex && count == 1) return
        mediaController.removeMediaItem(timelineIdx)
        syncFromPlayer(mediaController, refreshQueue = true)
    }

    fun clearUpcomingQueue() {
        val mediaController = controller ?: return
        val currentIdx = mediaController.currentMediaItemIndex
        val count = mediaController.mediaItemCount
        if (count <= 1) return
        if (currentIdx in 0 until count) {
            if (currentIdx + 1 < count) {
                mediaController.removeMediaItems(currentIdx + 1, count)
            }
            if (currentIdx > 0) {
                mediaController.removeMediaItems(0, currentIdx)
            }
        }
        syncFromPlayer(mediaController)
    }

    fun skipNext() {
        val mediaController = controller ?: return
        if (!mediaController.hasNextMediaItem()) return
        if (pendingCrossfadeConfig?.first == true && mediaController.isPlaying) {
            mediaController.sendCustomCommand(
                SessionCommand(VixyPlaybackService.CMD_CROSSFADE_SKIP_NEXT, Bundle.EMPTY),
                Bundle.EMPTY
            )
        } else {
            mediaController.seekToNextMediaItem()
        }
    }

    fun skipPrevious() {
        val mediaController = controller ?: return
        if (!shouldAllowRewindOrPrevious(mediaController.isPlaying)) {
            return
        }
        if (mediaController.currentPosition > 3_500L || !mediaController.hasPreviousMediaItem()) {
            mediaController.seekTo(0L)
        } else {
            mediaController.seekToPreviousMediaItem()
        }
    }

    companion object {
        const val MAX_BINDER_BATCH_SIZE = 80

        internal fun shouldAllowRewindOrPrevious(isPlaying: Boolean): Boolean = !isPlaying

        internal fun computeOrderedTimelineIndices(
            itemCount: Int,
            currentIndex: Int,
            shuffleEnabled: Boolean,
            nextProvider: (Int) -> Int,
            prevProvider: (Int) -> Int
        ): List<Int> {
            if (itemCount <= 0) return emptyList()
            if (!shuffleEnabled || currentIndex !in 0 until itemCount) {
                return (0 until itemCount).toList()
            }
            val visited = HashSet<Int>(itemCount)
            val prevChain = ArrayList<Int>()
            var cursor = prevProvider(currentIndex)
            while (cursor in 0 until itemCount && cursor != currentIndex && visited.add(cursor)) {
                prevChain.add(cursor)
                cursor = prevProvider(cursor)
            }
            prevChain.reverse()

            val ordered = ArrayList<Int>(itemCount)
            ordered.addAll(prevChain)
            if (visited.add(currentIndex)) {
                ordered.add(currentIndex)
            }
            cursor = nextProvider(currentIndex)
            while (cursor in 0 until itemCount && visited.add(cursor)) {
                ordered.add(cursor)
                cursor = nextProvider(cursor)
            }
            for (i in 0 until itemCount) {
                if (visited.add(i)) {
                    ordered.add(i)
                }
            }
            return ordered
        }
    }

    fun toggleShuffle() {
        val mediaController = controller ?: return
        mediaController.shuffleModeEnabled = !mediaController.shuffleModeEnabled
    }

    fun cycleRepeatMode() {
        val mediaController = controller ?: return
        val nextMode = when (mediaController.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        mediaController.repeatMode = nextMode
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        val mediaController = controller ?: return
        mediaController.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
    }

    fun setEqualizerPreset(presetIndex: Int) {
        val clamped = presetIndex.coerceIn(0, 4)
        _state.update { it.copy(eqPresetIndex = clamped) }
        val mediaController = controller ?: return
        val args = Bundle().apply {
            putInt(VixyPlaybackService.ARG_PRESET_INDEX, clamped)
        }
        mediaController.sendCustomCommand(
            SessionCommand(VixyPlaybackService.CMD_SET_EQ_PRESET, Bundle.EMPTY),
            args
        )
    }

    fun setAudioEffects(smartNormalizationEnabled: Boolean, bassBoostEnabled: Boolean) {
        val current = pendingDspConfig ?: AudioDspConfig()
        setDspConfig(
            current.copy(
                normalizerEnabled = smartNormalizationEnabled,
                bassBoostEnabled = bassBoostEnabled
            )
        )
    }

    fun setDspConfig(config: AudioDspConfig) {
        pendingDspConfig = config
        val mediaController = controller ?: return
        sendDspConfigCommand(mediaController, config)
    }

    private fun sendDspConfigCommand(
        mediaController: MediaController,
        config: AudioDspConfig
    ) {
        val args = Bundle().apply {
            putBoolean(VixyPlaybackService.ARG_NORMALIZATION_ENABLED, config.normalizerEnabled)
            putBoolean(VixyPlaybackService.ARG_BASS_ENABLED, config.bassBoostEnabled)
            putInt(VixyPlaybackService.ARG_BASS_STRENGTH, config.bassBoostStrength.toInt())
            putString(VixyPlaybackService.ARG_DSP_PRESET_KEY, config.preset.key)
            putBoolean(VixyPlaybackService.ARG_DSP_ENHANCER_ENABLED, config.enhancerEnabled)
            putFloatArray(VixyPlaybackService.ARG_CUSTOM_BAND_GAINS_DB, config.customBandGainsDb)
        }
        val future = mediaController.sendCustomCommand(
            SessionCommand(VixyPlaybackService.CMD_SET_AUDIO_EFFECTS, Bundle.EMPTY),
            args
        )
        scope.launch(Dispatchers.Main.immediate) {
            runCatching { future.await() }
                .getOrNull()
                ?.let { result ->
                    AudioEffectsAppliedState.fromBundle(result.extras)?.let { applied ->
                        _state.update { it.copy(audioEffectsState = applied) }
                    }
                }
        }
    }

    fun setCrossfadeConfig(enabled: Boolean, seconds: Int) {
        val clamped = seconds.coerceIn(1, 20)
        pendingCrossfadeConfig = enabled to clamped
        val mediaController = controller ?: return
        sendCrossfadeConfigCommand(mediaController, enabled, clamped)
    }

    private fun sendCrossfadeConfigCommand(
        mediaController: MediaController,
        enabled: Boolean,
        seconds: Int
    ) {
        val args = Bundle().apply {
            putBoolean(VixyPlaybackService.ARG_CROSSFADE_ENABLED, enabled)
            putInt(VixyPlaybackService.ARG_CROSSFADE_SECONDS, seconds.coerceIn(1, 20))
        }
        mediaController.sendCustomCommand(
            SessionCommand(VixyPlaybackService.CMD_SET_CROSSFADE_CONFIG, Bundle.EMPTY),
            args
        )
    }

    fun setPreloadConfig(enabled: Boolean) {
        pendingPreloadEnabled = enabled
        val mediaController = controller ?: return
        sendPreloadConfigCommand(mediaController, enabled)
    }

    private fun sendPreloadConfigCommand(
        mediaController: MediaController,
        enabled: Boolean
    ) {
        val args = Bundle().apply {
            putBoolean(VixyPlaybackService.ARG_PRELOAD_ENABLED, enabled)
        }
        mediaController.sendCustomCommand(
            SessionCommand(VixyPlaybackService.CMD_SET_PRELOAD_CONFIG, Bundle.EMPTY),
            args
        )
    }

    fun currentQueueCount(): Int = controller?.mediaItemCount ?: 0

    private fun syncFromPlayer(player: Player, refreshQueue: Boolean = true) {
        val playing = player.isPlaying
        val ready = player.playbackState == Player.STATE_READY
        val buffering = player.playbackState == Player.STATE_BUFFERING
        val duration = player.duration.takeIf { it > 0L } ?: 0L
        val position = player.currentPosition.coerceAtLeast(0L)
        val buffered = player.bufferedPosition.coerceAtLeast(0L)
        val count = player.mediaItemCount
        val rawCurrentIdx = player.currentMediaItemIndex
        val shuffleEnabled = player.shuffleModeEnabled
        val needsQueueRefresh = refreshQueue ||
            _state.value.queueTracks.size != count ||
            _state.value.queueTimelineIndices.size != count

        val orderedIndices = if (needsQueueRefresh) {
            val timeline = player.currentTimeline
            if (shuffleEnabled && !timeline.isEmpty && timeline.windowCount == count && rawCurrentIdx in 0 until count) {
                computeOrderedTimelineIndices(
                    itemCount = count,
                    currentIndex = rawCurrentIdx,
                    shuffleEnabled = true,
                    nextProvider = { idx -> timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true) },
                    prevProvider = { idx -> timeline.getPreviousWindowIndex(idx, Player.REPEAT_MODE_OFF, true) }
                )
            } else {
                (0 until count).toList()
            }
        } else {
            _state.value.queueTimelineIndices
        }

        val liveQueue = if (needsQueueRefresh) {
            orderedIndices.mapNotNull { idx ->
                PlaybackQueueManager.toTrack(player.getMediaItemAt(idx))
            }
        } else {
            _state.value.queueTracks
        }

        val displayCurrentIndex = if (rawCurrentIdx in 0 until count) {
            orderedIndices.indexOf(rawCurrentIdx).let { if (it >= 0) it else rawCurrentIdx }
        } else {
            rawCurrentIdx
        }

        _state.update {
            it.copy(
                isConnected = true,
                isPlaying = playing,
                isReady = ready,
                isBuffering = buffering,
                currentMediaId = player.currentMediaItem?.mediaId,
                currentIndex = displayCurrentIndex,
                positionMs = position,
                durationMs = duration,
                bufferedPositionMs = buffered,
                shuffleEnabled = shuffleEnabled,
                repeatMode = player.repeatMode,
                playbackSpeed = player.playbackParameters.speed,
                queueTracks = liveQueue,
                queueTimelineIndices = orderedIndices,
                errorMessage = null
            )
        }

        if (playing) {
            startTicker()
        } else {
            stopTicker()
        }
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch(Dispatchers.Main.immediate) {
            while (isActive) {
                val player = controller
                if (player != null && player.isPlaying) {
                    _state.update {
                        it.copy(
                            isReady = player.playbackState == Player.STATE_READY,
                            positionMs = player.currentPosition.coerceAtLeast(0L),
                            durationMs = player.duration.takeIf { d -> d > 0L } ?: it.durationMs,
                            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L)
                        )
                    }
                }
                delay(200L)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }
}
