package com.example.data.repository

import com.example.data.local.TrackDao
import com.example.data.local.TrackEntity
import com.example.data.model.AudioSourceType
import com.example.data.model.RemoteLoadState
import com.example.data.model.RemoteSourceError
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import com.example.data.source.AudioSourceProvider
import com.example.data.source.LocalMediaStoreProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

enum class RecommendationTopic(val label: String) {
    FOR_YOU("Para ti"),
    LOFI_FOCUS("Lo-Fi"),
    SYNTH_ELECTRO("Synth"),
    ACOUSTIC_SESSION("Acústico"),
    LOCAL_MIX("Local")
}

/**
 * Offline-first repository unifying device-local MediaStore tracks, listening telemetry
 * (most-played ranking), and decoupled SearchExtractor recommendations/streams.
 */
class TrackRepository(
    private val trackDao: TrackDao,
    private val localProvider: LocalMediaStoreProvider,
    private val remoteProviders: List<AudioSourceProvider>,
    private val isTrackCached: (cacheKey: String, uri: String) -> Boolean
) {

    fun observeAllTracks(): Flow<List<Track>> =
        trackDao.observeAllTracks().map { entities ->
            entities.map(::hydrateCacheFlag)
        }

    fun observeMostPlayed(limit: Int = 12): Flow<List<Track>> =
        trackDao.observeMostPlayed(limit).map { entities ->
            entities.map(::hydrateCacheFlag)
        }

    fun hasLocalAudioPermission(): Boolean = localProvider.hasAudioPermission()

    suspend fun refreshLocalLibrary(): Int {
        if (!localProvider.hasAudioPermission()) return 0
        val existingMap = trackDao.getTracksBySourceSnapshot(AudioSourceType.LOCAL.name)
            .associateBy { it.id }

        val localTracks = localProvider.fetchTracks().map { track ->
            val prev = existingMap[track.id]
            if (prev != null) {
                track.copy(playCount = prev.playCount, lastPlayedAtMs = prev.lastPlayedAtMs)
            } else {
                track
            }
        }

        trackDao.deleteBySourceType(AudioSourceType.LOCAL.name)
        if (localTracks.isNotEmpty()) {
            trackDao.upsertTracks(localTracks.map(TrackEntity::fromDomain))
        }
        return localTracks.size
    }

    suspend fun refreshRemoteProviders(): Int {
        val existingMap = trackDao.getTracksBySourceSnapshot(AudioSourceType.REMOTE_FREE.name)
            .associateBy { it.id }

        val remoteTracks = remoteProviders.flatMap { provider ->
            runCatching { provider.fetchTracks() }.getOrDefault(emptyList())
        }.map { track ->
            val prev = existingMap[track.id]
            track.copy(
                isCachedOffline = isTrackCached(track.id, track.uri),
                playCount = prev?.playCount ?: track.playCount,
                lastPlayedAtMs = prev?.lastPlayedAtMs ?: track.lastPlayedAtMs
            )
        }
        if (remoteTracks.isNotEmpty()) {
            trackDao.upsertTracks(remoteTracks.map(TrackEntity::fromDomain))
        }
        return remoteTracks.size
    }

    suspend fun recordTrackPlay(trackId: String) {
        trackDao.incrementPlayCount(trackId, System.currentTimeMillis())
    }

    /**
     * Generates app recommendations dynamically using the active SearchExtractor provider
     * ([AudioSourceProvider.supportsRemoteSearch]), seeded from the user's most-played
     * artists/tracks or local library, with curated acoustic/electronic fallback queries.
     */
    suspend fun fetchRecommendations(
        topic: RecommendationTopic = RecommendationTopic.FOR_YOU
    ): RemoteLoadState<List<Track>> = withContext(Dispatchers.IO) {
        if (topic == RecommendationTopic.LOCAL_MIX) {
            val locals = trackDao.getTracksBySourceSnapshot(AudioSourceType.LOCAL.name)
                .map(::hydrateCacheFlag)
                .sortedWith(compareByDescending<Track> { it.playCount }.thenBy { it.title })
            return@withContext if (locals.isEmpty()) {
                RemoteLoadState.Empty("local")
            } else {
                RemoteLoadState.Success(locals)
            }
        }

        val searchProvider = remoteProviders.firstOrNull { it.supportsRemoteSearch }
            ?: return@withContext RemoteLoadState.Empty(topic.label)

        val topPlayed = trackDao.getMostPlayedSnapshot(limit = 4)
        val localSamples = trackDao.getLocalSampleSnapshot(limit = 4)
        val seedArtists = (topPlayed + localSamples)
            .map { it.artist.trim() }
            .filter {
                it.isNotBlank() &&
                    !it.equals("Unknown Artist", ignoreCase = true) &&
                    !it.equals("YouTube Creator", ignoreCase = true)
            }
            .distinct()

        val queries = when (topic) {
            RecommendationTopic.FOR_YOU -> {
                if (seedArtists.isNotEmpty()) {
                    seedArtists.take(2).map { artist -> "$artist official audio" }
                } else {
                    listOf("lofi hip hop instrumental beats", "synthwave chill electronic music")
                }
            }
            RecommendationTopic.LOFI_FOCUS -> listOf("lofi chill beats instrumental study")
            RecommendationTopic.SYNTH_ELECTRO -> listOf("synthwave ambient electronic audio")
            RecommendationTopic.ACOUSTIC_SESSION -> listOf("acoustic indie live session audio")
            RecommendationTopic.LOCAL_MIX -> emptyList()
        }

        val playedIds = topPlayed.map { it.id }.toSet()

        try {
            val collected = mutableListOf<Track>()
            for (query in queries) {
                val page = searchProvider.search(query, pageToken = null)
                collected += page.items.map { track ->
                    track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
                }
            }

            val deduplicated = collected
                .distinctBy { it.id }
                .filterNot { it.id in playedIds }
                .ifEmpty { collected.distinctBy { it.id } }
                .take(18)

            if (deduplicated.isNotEmpty()) {
                RemoteLoadState.Success(deduplicated)
            } else {
                // Offline fallback to cached remote archive if SearchExtractor returned nothing
                val cachedFallback = trackDao.getTracksBySourceSnapshot(AudioSourceType.REMOTE_FREE.name)
                    .map(::hydrateCacheFlag)
                if (cachedFallback.isNotEmpty()) {
                    RemoteLoadState.Success(cachedFallback)
                } else {
                    RemoteLoadState.Empty(topic.label)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (remoteError: RemoteSourceError) {
            val offlineFallback = trackDao.getTracksBySourceSnapshot(AudioSourceType.REMOTE_FREE.name)
                .map(::hydrateCacheFlag)
            if (offlineFallback.isNotEmpty()) {
                RemoteLoadState.Success(offlineFallback)
            } else {
                RemoteLoadState.Error(remoteError)
            }
        } catch (t: Throwable) {
            RemoteLoadState.Error(RemoteSourceError.ExtractionChanged(t))
        }
    }

    /**
     * Executes a paginated, cancellable search across the primary online search provider.
     */
    suspend fun searchOnline(
        query: String,
        pageToken: String? = null
    ): RemoteLoadState<SearchResultPage> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return RemoteLoadState.Idle

        val searchProvider = remoteProviders.firstOrNull { it.supportsRemoteSearch }
            ?: return RemoteLoadState.Empty(trimmed)

        return try {
            val page = searchProvider.search(trimmed, pageToken)
            val hydrated = page.items.map { track ->
                track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
            }
            if (hydrated.isEmpty() && pageToken == null) {
                RemoteLoadState.Empty(trimmed)
            } else {
                RemoteLoadState.Success(page.copy(items = hydrated))
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (remoteError: RemoteSourceError) {
            RemoteLoadState.Error(remoteError)
        } catch (t: Throwable) {
            RemoteLoadState.Error(RemoteSourceError.ExtractionChanged(t))
        }
    }

    suspend fun prepareTrackForPlayback(track: Track): Result<Track> {
        return try {
            val existing = trackDao.getTrackById(track.id)
            val cached = isTrackCached(track.id, track.uri)
            val updatedTrack = if (track.isLazyResolvable() && !cached) {
                val provider = remoteProviders.firstOrNull { it.providerId == track.providerId }
                if (provider != null) {
                    val resolved = provider.resolvePlayableStream(track)
                    track.copy(
                        codec = resolved.codec,
                        bitrateKbps = resolved.bitrateKbps,
                        sampleRateHz = resolved.sampleRateHz,
                        isCachedOffline = isTrackCached(track.id, track.uri),
                        playCount = existing?.playCount ?: track.playCount,
                        lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs
                    )
                } else {
                    track.copy(
                        playCount = existing?.playCount ?: track.playCount,
                        lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs
                    )
                }
            } else {
                track.copy(
                    isCachedOffline = cached,
                    playCount = existing?.playCount ?: track.playCount,
                    lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs
                )
            }
            trackDao.upsertTracks(listOf(TrackEntity.fromDomain(updatedTrack)))
            Result.success(updatedTrack)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun saveRemoteTrackToLibrary(track: Track) {
        val existing = trackDao.getTrackById(track.id)
        val cached = isTrackCached(track.id, track.uri)
        val merged = track.copy(
            isCachedOffline = cached,
            playCount = existing?.playCount ?: track.playCount,
            lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs
        )
        trackDao.upsertTracks(listOf(TrackEntity.fromDomain(merged)))
    }

    suspend fun markTrackCached(trackId: String, cached: Boolean) {
        trackDao.updateCachedState(trackId, cached)
    }

    suspend fun clearRemoteCacheFlags() {
        trackDao.clearRemoteCachedFlags()
    }

    private fun hydrateCacheFlag(entity: TrackEntity): Track {
        val domain = entity.toDomain()
        return if (domain.sourceType == AudioSourceType.REMOTE_FREE) {
            domain.copy(
                isCachedOffline = domain.isCachedOffline || isTrackCached(domain.id, domain.uri)
            )
        } else {
            domain
        }
    }
}
