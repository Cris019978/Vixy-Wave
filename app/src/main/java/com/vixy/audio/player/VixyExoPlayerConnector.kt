package com.vixy.audio.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.vixy.audio.resolver.CascadingAudioResolver
import com.vixy.core.model.ResolvedAudio
import com.vixy.core.model.VixyTrack
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * High-level Media3 ExoPlayer connector for [CascadingAudioResolver].
 *
 * Supports two complementary flows:
 * - Lazy queue playback (`playTrack`, `setQueue`, `enqueueTrack`): resolves each item on demand
 *   when ExoPlayer buffers/plays it via [CascadingResolvingDataSource] without stalling the queue.
 * - Eager single-track playback (`resolveAndPlay`): runs [CascadingAudioResolver.resolveForTrack]
 *   before loading ExoPlayer so callers can inspect [ResolvedAudio.Ready] or [ResolvedAudio.Unavailable]
 *   immediately, while warming [ResolvedAudioMemoryCache] to avoid double resolution.
 */
@OptIn(UnstableApi::class)
class VixyExoPlayerConnector private constructor(
    val player: ExoPlayer,
    private val cascadingResolver: CascadingAudioResolver,
    private val trackRegistry: VixyTrackRegistry,
    private val resolutionCache: ResolvedAudioMemoryCache,
    private val resolutionFlow: MutableStateFlow<Map<String, ResolvedAudio>>,
    private val ioDispatcher: CoroutineDispatcher,
    private val ownsPlayer: Boolean
) {

    private val _currentTrack = MutableStateFlow<VixyTrack?>(null)
    val currentTrack: StateFlow<VixyTrack?> = _currentTrack.asStateFlow()

    private val _currentResolution = MutableStateFlow<ResolvedAudio?>(null)
    val currentResolution: StateFlow<ResolvedAudio?> = _currentResolution.asStateFlow()

    val resolutionsByTrackId: StateFlow<Map<String, ResolvedAudio>> = resolutionFlow.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncActiveMetadata(mediaItem)
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            syncActiveMetadata(player.currentMediaItem)
        }
    }

    init {
        player.addListener(playerListener)
        syncActiveMetadata(player.currentMediaItem)
    }

    /**
     * Queues and plays [track] immediately using lazy resolution on ExoPlayer's loader thread.
     */
    fun playTrack(track: VixyTrack, autoPlay: Boolean = true) {
        setQueue(tracks = listOf(track), startIndex = 0, startPositionMs = 0L, autoPlay = autoPlay)
    }

    /**
     * Resolves [track] via [CascadingAudioResolver] before passing it to ExoPlayer, returning the
     * exact [ResolvedAudio] outcome (`Ready` with quality label or `Unavailable`).
     */
    suspend fun resolveAndPlay(
        track: VixyTrack,
        autoPlay: Boolean = true
    ): ResolvedAudio {
        trackRegistry.put(track)
        val resolved = withContext(ioDispatcher) {
            cascadingResolver.resolveForTrack(track)
        }
        recordResolution(track.id, resolved)

        if (resolved is ResolvedAudio.Ready) {
            resolutionCache.put(track.id, resolved)
            playTrack(track, autoPlay = autoPlay)
        }
        return resolved
    }

    /**
     * Replaces the current ExoPlayer playlist with [tracks]. Each track resolves lazily only when
     * ExoPlayer prepares or pre-buffers it.
     */
    fun setQueue(
        tracks: List<VixyTrack>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
        autoPlay: Boolean = true
    ) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        val mediaItems = VixyMediaItemMapper.toMediaItems(tracks, trackRegistry)
        player.setMediaItems(mediaItems, safeIndex, startPositionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = autoPlay
        syncActiveMetadata(player.currentMediaItem)
    }

    /**
     * Appends [tracks] to the active ExoPlayer queue without interrupting current playback.
     */
    fun enqueueTracks(tracks: List<VixyTrack>) {
        if (tracks.isEmpty()) return
        val mediaItems = VixyMediaItemMapper.toMediaItems(tracks, trackRegistry)
        player.addMediaItems(mediaItems)
        if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        }
    }

    fun enqueueTrack(track: VixyTrack) = enqueueTracks(listOf(track))

    /**
     * Hot-swaps the active track's resolved quality (e.g., user switches tier) while preserving
     * exact playback position in milliseconds and play/pause state.
     */
    fun reloadCurrentTrackPreservingPosition() {
        val currentItem = player.currentMediaItem ?: return
        val trackId = currentItem.mediaId
        val idx = player.currentMediaItemIndex
        if (idx < 0) return

        val exactPositionMs = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.isPlaying || player.playWhenReady

        resolutionCache.invalidate(trackId)
        player.seekTo(idx, exactPositionMs)
        player.prepare()
        player.playWhenReady = wasPlaying
    }

    fun getTrackForMediaItem(mediaItem: MediaItem?): VixyTrack? =
        VixyMediaItemMapper.fromMediaItem(mediaItem, trackRegistry)

    fun invalidateResolution(trackId: String) {
        resolutionCache.invalidate(trackId)
        resolutionFlow.update { it - trackId }
        if (_currentTrack.value?.id == trackId) {
            _currentResolution.value = null
        }
    }

    fun release() {
        player.removeListener(playerListener)
        if (ownsPlayer) {
            player.release()
        }
    }

    private fun recordResolution(trackId: String, resolved: ResolvedAudio) {
        resolutionFlow.update { current -> current + (trackId to resolved) }
        if (_currentTrack.value?.id == trackId) {
            _currentResolution.value = resolved
        }
    }

    private fun syncActiveMetadata(mediaItem: MediaItem?) {
        val activeTrack = getTrackForMediaItem(mediaItem)
        _currentTrack.value = activeTrack
        _currentResolution.value = activeTrack?.let { resolutionFlow.value[it.id] }
    }

    companion object {
        /**
         * Creates a Media3 [DataSource.Factory] wired with [CascadingAudioResolver].
         * Useful when integrating directly into a custom [androidx.media3.session.MediaSessionService]
         * or wrapping with `CacheDataSource.Factory`.
         */
        fun createResolvingDataSourceFactory(
            context: Context,
            cascadingResolver: CascadingAudioResolver,
            trackRegistry: VixyTrackRegistry = VixyTrackRegistry(),
            resolutionCache: ResolvedAudioMemoryCache = ResolvedAudioMemoryCache(),
            upstreamFactory: DataSource.Factory? = null,
            onResolved: ((trackId: String, result: ResolvedAudio) -> Unit)? = null,
            onFailedUri: ((trackId: String, failedUri: Uri) -> Unit)? = null,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO
        ): CascadingResolvingDataSource.Factory {
            val lookup: (String) -> VixyTrack? = { trackId -> trackRegistry.get(trackId) }
            return if (upstreamFactory != null) {
                CascadingResolvingDataSource.Factory(
                    upstreamFactory = upstreamFactory,
                    cascadingResolver = cascadingResolver,
                    trackLookup = lookup,
                    resolutionCache = resolutionCache,
                    onResolved = onResolved,
                    onFailedUri = onFailedUri,
                    ioDispatcher = ioDispatcher
                )
            } else {
                CascadingResolvingDataSource.Factory(
                    context = context,
                    cascadingResolver = cascadingResolver,
                    trackLookup = lookup,
                    resolutionCache = resolutionCache,
                    onResolved = onResolved,
                    onFailedUri = onFailedUri,
                    ioDispatcher = ioDispatcher
                )
            }
        }

        /**
         * Creates a Media3 [MediaSource.Factory] backed by [CascadingResolvingDataSource].
         */
        fun createMediaSourceFactory(
            context: Context,
            cascadingResolver: CascadingAudioResolver,
            trackRegistry: VixyTrackRegistry = VixyTrackRegistry(),
            resolutionCache: ResolvedAudioMemoryCache = ResolvedAudioMemoryCache(),
            upstreamFactory: DataSource.Factory? = null,
            onResolved: ((trackId: String, result: ResolvedAudio) -> Unit)? = null,
            onFailedUri: ((trackId: String, failedUri: Uri) -> Unit)? = null,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO
        ): MediaSource.Factory {
            val dataSourceFactory = createResolvingDataSourceFactory(
                context = context,
                cascadingResolver = cascadingResolver,
                trackRegistry = trackRegistry,
                resolutionCache = resolutionCache,
                upstreamFactory = upstreamFactory,
                onResolved = onResolved,
                onFailedUri = onFailedUri,
                ioDispatcher = ioDispatcher
            )
            return DefaultMediaSourceFactory(context.applicationContext)
                .setDataSourceFactory(dataSourceFactory)
        }

        /**
         * Builds a ready-to-use [VixyExoPlayerConnector] owning a configured [ExoPlayer] instance
         * with music [AudioAttributes], audio focus, and noisy-headphone handling enabled.
         */
        fun create(
            context: Context,
            cascadingResolver: CascadingAudioResolver,
            upstreamFactory: DataSource.Factory? = null,
            handleAudioFocus: Boolean = true,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            onFailedUri: ((trackId: String, failedUri: Uri) -> Unit)? = null
        ): VixyExoPlayerConnector {
            val appContext = context.applicationContext
            val registry = VixyTrackRegistry()
            val cache = ResolvedAudioMemoryCache()
            val resolutionMap = MutableStateFlow<Map<String, ResolvedAudio>>(emptyMap())

            var connectorRef: VixyExoPlayerConnector? = null
            val mediaSourceFactory = createMediaSourceFactory(
                context = appContext,
                cascadingResolver = cascadingResolver,
                trackRegistry = registry,
                resolutionCache = cache,
                upstreamFactory = upstreamFactory,
                onResolved = { trackId, resolved ->
                    resolutionMap.update { it + (trackId to resolved) }
                    connectorRef?.let { conn ->
                        if (conn.currentTrack.value?.id == trackId) {
                            conn._currentResolution.value = resolved
                        }
                    }
                },
                onFailedUri = onFailedUri,
                ioDispatcher = ioDispatcher
            )

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()

            val exoPlayer = ExoPlayer.Builder(appContext)
                .setMediaSourceFactory(mediaSourceFactory)
                .setAudioAttributes(audioAttributes, handleAudioFocus)
                .setHandleAudioBecomingNoisy(true)
                .build()

            return VixyExoPlayerConnector(
                player = exoPlayer,
                cascadingResolver = cascadingResolver,
                trackRegistry = registry,
                resolutionCache = cache,
                resolutionFlow = resolutionMap,
                ioDispatcher = ioDispatcher,
                ownsPlayer = true
            ).also { connectorRef = it }
        }

        /**
         * Attaches [VixyExoPlayerConnector] to an existing [ExoPlayer] instance that was already
         * built with [createMediaSourceFactory] / [createResolvingDataSourceFactory].
         */
        fun attachToExistingPlayer(
            existingPlayer: ExoPlayer,
            cascadingResolver: CascadingAudioResolver,
            trackRegistry: VixyTrackRegistry,
            resolutionCache: ResolvedAudioMemoryCache = ResolvedAudioMemoryCache(),
            resolutionFlow: MutableStateFlow<Map<String, ResolvedAudio>> = MutableStateFlow(emptyMap()),
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO
        ): VixyExoPlayerConnector {
            return VixyExoPlayerConnector(
                player = existingPlayer,
                cascadingResolver = cascadingResolver,
                trackRegistry = trackRegistry,
                resolutionCache = resolutionCache,
                resolutionFlow = resolutionFlow,
                ioDispatcher = ioDispatcher,
                ownsPlayer = false
            )
        }
    }
}
