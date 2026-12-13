package com.example.data.repository

import com.example.data.local.TrackDao
import com.example.data.local.TrackEntity
import com.example.data.local.UserPlaylistCodec
import com.example.data.local.UserPlaylistDao
import com.example.data.local.UserPlaylistEntity
import com.example.data.model.ArtistOriginKind
import com.example.data.model.AudioSourceType
import com.example.data.model.CatalogSearchResult
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteArtistProfile
import com.example.data.model.RemoteLoadState
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.SearchSourceMode
import com.example.data.model.Track
import com.example.data.model.UserPlaylist
import com.example.data.source.ArtistSearchMatcher
import com.example.data.source.AudioSourceProvider
import com.example.data.source.LocalMediaStoreProvider
import com.vixy.audio.player.VixyMediaItemMapper
import com.vixy.core.model.MetadataProvider
import com.vixy.core.model.VixyTrack
import com.vixy.metadata.open.AudiusOpenProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID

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
    private val isTrackCached: (cacheKey: String, uri: String) -> Boolean,
    private val downloadTrackToCache: suspend (track: Track, onProgress: (Float) -> Unit) -> Unit = { _, _ -> },
    private val removeTrackFromCache: (cacheKey: String) -> Unit = {},
    private val userPlaylistDao: UserPlaylistDao? = null,
    private val openMetadataProvider: MetadataProvider? = null,
    private val audiusProvider: AudiusOpenProvider? = null,
    private val virtualTrackRegistrar: (VixyTrack) -> Unit = {},
    private val virtualTrackEnricher: (suspend (String) -> Unit)? = null,
    private val virtualStreamResolver: (suspend (Track) -> ResolvedAudioStream)? = null,
    private val virtualStreamInvalidator: (String) -> Unit = {}
) {

    fun observeAllTracks(): Flow<List<Track>> =
        trackDao.observeAllTracks()
            .map { entities -> entities.map(::hydrateCacheFlag) }
            .flowOn(Dispatchers.IO)

    fun observeMostPlayed(limit: Int = 12): Flow<List<Track>> =
        trackDao.observeMostPlayed(limit)
            .map { entities -> entities.map(::hydrateCacheFlag) }
            .flowOn(Dispatchers.IO)

    fun observeUserPlaylists(): Flow<List<UserPlaylist>> {
        val dao = userPlaylistDao ?: return flowOf(emptyList())
        return combine(
            dao.observeAllPlaylists(),
            trackDao.observeAllTracks()
        ) { playlistEntities, trackEntities ->
            val tracksById = trackEntities.associate { entity ->
                val domain = hydrateCacheFlag(entity)
                domain.id to domain
            }
            playlistEntities.map { entity ->
                val ids = UserPlaylistCodec.decodeTrackIds(entity.trackIdsJson)
                val resolvedTracks = ids.mapNotNull { id -> tracksById[id] }
                UserPlaylist(
                    id = entity.id,
                    name = entity.name,
                    tracks = resolvedTracks,
                    createdAtMs = entity.createdAtMs,
                    updatedAtMs = entity.updatedAtMs
                )
            }
        }.flowOn(Dispatchers.IO)
    }

    suspend fun createUserPlaylist(
        name: String,
        initialTracks: List<Track> = emptyList()
    ): UserPlaylist = withContext(Dispatchers.IO) {
        val dao = userPlaylistDao
            ?: throw IllegalStateException("UserPlaylistDao not configured")
        val trimmed = name.trim().ifBlank { "Mi playlist" }
        val remoteTracks = initialTracks.filter { it.sourceType == AudioSourceType.REMOTE_FREE }
        if (remoteTracks.isNotEmpty()) {
            saveRemoteTracksToLibrary(remoteTracks)
        }
        val now = System.currentTimeMillis()
        val id = "upl_${UUID.randomUUID().toString().take(12)}"
        val uniqueTracks = initialTracks.distinctBy { it.id }
        val entity = UserPlaylistEntity(
            id = id,
            name = trimmed,
            trackIdsJson = UserPlaylistCodec.encodeTrackIds(uniqueTracks.map { it.id }),
            createdAtMs = now,
            updatedAtMs = now
        )
        dao.upsertPlaylist(entity)
        UserPlaylist(
            id = id,
            name = trimmed,
            tracks = uniqueTracks,
            createdAtMs = now,
            updatedAtMs = now
        )
    }

    suspend fun addTracksToUserPlaylist(
        playlistId: String,
        tracksToAdd: List<Track>
    ) = withContext(Dispatchers.IO) {
        val dao = userPlaylistDao ?: return@withContext
        val existing = dao.getPlaylistById(playlistId) ?: return@withContext
        val remoteTracks = tracksToAdd.filter { it.sourceType == AudioSourceType.REMOTE_FREE }
        if (remoteTracks.isNotEmpty()) {
            saveRemoteTracksToLibrary(remoteTracks)
        }
        val mergedIds = (UserPlaylistCodec.decodeTrackIds(existing.trackIdsJson) +
            tracksToAdd.map { it.id }).distinct()
        dao.upsertPlaylist(
            existing.copy(
                trackIdsJson = UserPlaylistCodec.encodeTrackIds(mergedIds),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeTrackFromUserPlaylist(
        playlistId: String,
        trackId: String
    ) = withContext(Dispatchers.IO) {
        val dao = userPlaylistDao ?: return@withContext
        val existing = dao.getPlaylistById(playlistId) ?: return@withContext
        val updatedIds = UserPlaylistCodec.decodeTrackIds(existing.trackIdsJson)
            .filterNot { it == trackId }
        dao.upsertPlaylist(
            existing.copy(
                trackIdsJson = UserPlaylistCodec.encodeTrackIds(updatedIds),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun renameUserPlaylist(
        playlistId: String,
        newName: String
    ) = withContext(Dispatchers.IO) {
        val dao = userPlaylistDao ?: return@withContext
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return@withContext
        val existing = dao.getPlaylistById(playlistId) ?: return@withContext
        dao.upsertPlaylist(
            existing.copy(
                name = trimmed,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteUserPlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        userPlaylistDao?.deletePlaylistById(playlistId)
    }

    fun hasLocalAudioPermission(): Boolean = localProvider.hasAudioPermission()

    suspend fun refreshLocalLibrary(): Int = withContext(Dispatchers.IO) {
        if (!localProvider.hasAudioPermission()) return@withContext 0
        val existingMap = trackDao.getTracksBySourceSnapshot(AudioSourceType.LOCAL.name)
            .associateBy { it.id }

        val localTracks = localProvider.fetchTracks().map { track ->
            val prev = existingMap[track.id]
            if (prev != null) {
                track.copy(
                    playCount = prev.playCount,
                    lastPlayedAtMs = prev.lastPlayedAtMs,
                    isFavorite = prev.isFavorite
                )
            } else {
                track
            }
        }

        trackDao.deleteBySourceType(AudioSourceType.LOCAL.name)
        if (localTracks.isNotEmpty()) {
            trackDao.upsertTracks(localTracks.map(TrackEntity::fromDomain))
        }
        localTracks.size
    }

    suspend fun refreshRemoteProviders(): Int = withContext(Dispatchers.IO) {
        trackDao.deleteLegacyDemoTracks()
        val existingMap = trackDao.getTracksBySourceSnapshot(AudioSourceType.REMOTE_FREE.name)
            .associateBy { it.id }

        val remoteTracks = remoteProviders.flatMap { provider ->
            runCatching { provider.fetchTracks() }.getOrDefault(emptyList())
        }.map { track ->
            val prev = existingMap[track.id]
            track.copy(
                isCachedOffline = isTrackCached(track.id, track.uri),
                playCount = prev?.playCount ?: track.playCount,
                lastPlayedAtMs = prev?.lastPlayedAtMs ?: track.lastPlayedAtMs,
                isFavorite = prev?.isFavorite ?: track.isFavorite
            )
        }
        if (remoteTracks.isNotEmpty()) {
            trackDao.upsertTracks(remoteTracks.map(TrackEntity::fromDomain))
        }
        remoteTracks.size
    }

    suspend fun recordTrackPlay(trackId: String) = withContext(Dispatchers.IO) {
        trackDao.incrementPlayCount(trackId, System.currentTimeMillis())
    }

    suspend fun toggleFavorite(track: Track): Boolean = withContext(Dispatchers.IO) {
        val existing = trackDao.getTrackById(track.id)
        val nextFavorite = !(existing?.isFavorite ?: track.isFavorite)
        if (existing == null) {
            trackDao.upsertTracks(listOf(TrackEntity.fromDomain(track.copy(isFavorite = nextFavorite))))
        } else {
            trackDao.setFavorite(track.id, nextFavorite)
        }
        nextFavorite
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

    private data class PlaylistSeed(
        val id: String,
        val title: String,
        val subtitle: String,
        val query: String
    )

    /**
     * Builds an ordered list of system-recommended playlists powered by [AudioSourceProvider.search]
     * (SearchExtractor) and the user's listening history / local MediaStore library.
     */
    suspend fun fetchRecommendedPlaylists(
        topic: RecommendationTopic = RecommendationTopic.FOR_YOU
    ): RemoteLoadState<List<RecommendedPlaylist>> = withContext(Dispatchers.IO) {
        val localTracks = trackDao.getTracksBySourceSnapshot(AudioSourceType.LOCAL.name)
            .map(::hydrateCacheFlag)
            .sortedWith(compareByDescending<Track> { it.playCount }.thenBy { it.title })

        if (topic == RecommendationTopic.LOCAL_MIX) {
            if (localTracks.isEmpty()) {
                return@withContext RemoteLoadState.Empty("local")
            }
            val playlists = buildLocalPlaylists(localTracks)
            return@withContext RemoteLoadState.Success(playlists)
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

        val seeds = buildSeedsForTopic(topic, seedArtists)
        val playedIds = topPlayed.map { it.id }.toSet()

        var firstError: RemoteSourceError? = null
        val generated = coroutineScope {
            val exploreFuture = if (topic == RecommendationTopic.FOR_YOU) {
                async {
                    runCatching { searchProvider.fetchExploreMixes() }.getOrDefault(emptyList())
                }
            } else {
                null
            }
            val audiusTrendingFuture = if (topic == RecommendationTopic.FOR_YOU && audiusProvider != null) {
                async {
                    runCatching { fetchAudiusTrendingTracks(limit = 15) }.getOrDefault(emptyList())
                }
            } else {
                null
            }

            val seedCount = if (topic == RecommendationTopic.FOR_YOU) 2 else seeds.size
            val seedPlaylists = seeds.take(seedCount).map { seed ->
                async {
                    try {
                        val page = searchProvider.search(seed.query, pageToken = null)
                        val hydrated = page.items.map { track ->
                            track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
                        }
                        val orderedTracks = hydrated
                            .distinctBy { it.id }
                            .sortedBy { it.id in playedIds }
                        if (orderedTracks.isNotEmpty()) {
                            RecommendedPlaylist(
                                id = seed.id,
                                title = seed.title,
                                subtitle = seed.subtitle,
                                badge = "${orderedTracks.size} PISTAS",
                                artworkUri = orderedTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                                tracks = orderedTracks,
                                isLocal = false
                            )
                        } else {
                            null
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (remoteError: RemoteSourceError) {
                        if (firstError == null) firstError = remoteError
                        null
                    } catch (t: Throwable) {
                        if (firstError == null) firstError = RemoteSourceError.ExtractionChanged(t)
                        null
                    }
                }
            }.awaitAll().filterNotNull()

            val exploreMixes = exploreFuture?.await().orEmpty().map { playlist ->
                playlist.copy(
                    tracks = playlist.tracks.map { track ->
                        track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
                    }
                )
            }

            val audiusTrending = audiusTrendingFuture?.await().orEmpty()
            val audiusPlaylist = if (audiusTrending.isNotEmpty()) {
                listOf(
                    RecommendedPlaylist(
                        id = "pl_audius_trending",
                        title = "Audius · Tendencias",
                        subtitle = "Música abierta en tendencia",
                        badge = "AUDIUS · ${audiusTrending.size}",
                        artworkUri = audiusTrending.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                        tracks = audiusTrending,
                        isLocal = false
                    )
                )
            } else {
                emptyList()
            }

            (audiusPlaylist + exploreMixes + seedPlaylists)
                .distinctBy { it.id }
                .take(6)
                .toMutableList()
        }

        if (topic == RecommendationTopic.FOR_YOU && localTracks.isNotEmpty()) {
            generated += RecommendedPlaylist(
                id = "pl_local_mix",
                title = "Mix Local",
                subtitle = "Tu biblioteca offline",
                badge = "LOCAL · ${localTracks.size}",
                artworkUri = localTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                tracks = localTracks,
                isLocal = true
            )
        }

        if (generated.isNotEmpty()) {
            val balanced = if (generated.size >= 4 && generated.size % 2 == 1) {
                generated.dropLast(1)
            } else {
                generated
            }
            return@withContext RemoteLoadState.Success(balanced)
        }

        // Offline fallback using previously cached/saved remote tracks in Room
        val cachedRemote = trackDao.getTracksBySourceSnapshot(AudioSourceType.REMOTE_FREE.name)
            .map(::hydrateCacheFlag)
        if (cachedRemote.isNotEmpty()) {
            val fallbackPlaylists = cachedRemote.chunked(6).mapIndexed { index, chunk ->
                RecommendedPlaylist(
                    id = "pl_offline_$index",
                    title = if (index == 0) "Sesión Offline" else "Archivo Mix ${index + 1}",
                    subtitle = "Guardado en Vixy",
                    badge = "OFFLINE · ${chunk.size}",
                    artworkUri = chunk.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                    tracks = chunk,
                    isLocal = false
                )
            }
            return@withContext RemoteLoadState.Success(fallbackPlaylists)
        }

        val errorToReport = firstError
        if (errorToReport != null) {
            RemoteLoadState.Error(errorToReport)
        } else {
            RemoteLoadState.Empty(topic.label)
        }
    }

    private fun buildSeedsForTopic(
        topic: RecommendationTopic,
        seedArtists: List<String>
    ): List<PlaylistSeed> {
        return when (topic) {
            RecommendationTopic.FOR_YOU -> {
                val personal = seedArtists.take(2).mapIndexed { index, artist ->
                    PlaylistSeed(
                        id = "pl_for_you_artist_$index",
                        title = "Mix · $artist",
                        subtitle = "Según tu historial",
                        query = "$artist official audio"
                    )
                }
                val curated = listOf(
                    PlaylistSeed(
                        id = "pl_for_you_lofi",
                        title = "Lo-Fi Nocturno",
                        subtitle = "Beats para fluir",
                        query = "lofi chill beats instrumental study"
                    ),
                    PlaylistSeed(
                        id = "pl_for_you_synth",
                        title = "Synth Suave",
                        subtitle = "Atmósfera electrónica",
                        query = "synthwave chill ambient electronic"
                    ),
                    PlaylistSeed(
                        id = "pl_for_you_acoustic",
                        title = "Sesión Acústica",
                        subtitle = "Indie & estudio",
                        query = "acoustic indie live session audio"
                    ),
                    PlaylistSeed(
                        id = "pl_for_you_focus",
                        title = "Focus Profundo",
                        subtitle = "Instrumental continuo",
                        query = "deep focus ambient instrumental music"
                    )
                )
                (personal + curated).take(4)
            }
            RecommendationTopic.LOFI_FOCUS -> listOf(
                PlaylistSeed("pl_lofi_study", "Lo-Fi Study Tape", "Concentración suave", "lofi hip hop study beats"),
                PlaylistSeed("pl_lofi_jazz", "Jazzhop Suave", "Acordes cálidos", "chill jazzhop instrumental beats"),
                PlaylistSeed("pl_lofi_rain", "Lluvia & Vinilo", "Texturas lo-fi", "rainy lofi chill beats"),
                PlaylistSeed("pl_lofi_night", "Late Night Beats", "Sesión nocturna", "late night lofi chillhop mix")
            )
            RecommendationTopic.SYNTH_ELECTRO -> listOf(
                PlaylistSeed("pl_synth_chill", "Synthwave Chill", "Retrowave melódico", "chill synthwave retrowave instrumental"),
                PlaylistSeed("pl_synth_modular", "Ambient Modular", "Capas analógicas", "ambient modular synth electronic"),
                PlaylistSeed("pl_synth_down", "Downtempo Pulse", "Electrónica calma", "downtempo electronic chill music"),
                PlaylistSeed("pl_synth_garage", "Future Garage", "Groove atmosférico", "chill future garage electronic")
            )
            RecommendationTopic.ACOUSTIC_SESSION -> listOf(
                PlaylistSeed("pl_ac_intimate", "Acústico Íntimo", "Voces y guitarra", "acoustic indie live session"),
                PlaylistSeed("pl_ac_piano", "Piano & Cuerdas", "Neoclásico suave", "modern classical piano ambient"),
                PlaylistSeed("pl_ac_folk", "Folk Nocturno", "Calma orgánica", "indie folk acoustic chill"),
                PlaylistSeed("pl_ac_unplugged", "Unplugged Studio", "Sesiones en vivo", "unplugged studio acoustic audio")
            )
            RecommendationTopic.LOCAL_MIX -> emptyList()
        }
    }

    private fun buildLocalPlaylists(localTracks: List<Track>): List<RecommendedPlaylist> {
        val playlists = mutableListOf<RecommendedPlaylist>()
        playlists += RecommendedPlaylist(
            id = "pl_local_top",
            title = "Favoritas Locales",
            subtitle = "Tus pistas más oídas",
            badge = "${localTracks.size} PISTAS",
            artworkUri = localTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
            tracks = localTracks,
            isLocal = true
        )
        localTracks
            .groupBy { it.album.ifBlank { it.artist }.ifBlank { "Biblioteca Local" } }
            .entries
            .filter { it.value.isNotEmpty() }
            .take(5)
            .forEachIndexed { idx, (collectionName, items) ->
                playlists += RecommendedPlaylist(
                    id = "pl_local_group_$idx",
                    title = collectionName,
                    subtitle = items.firstOrNull()?.artist ?: "Archivo local",
                    badge = "LOCAL · ${items.size}",
                    artworkUri = items.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                    tracks = items,
                    isLocal = true
                )
            }
        return playlists
    }

    /**
     * Executes a paginated, cancellable **online-only** search across songs, artists, albums,
     * and playlists using the active remote [AudioSourceProvider].
     *
     * Local device files and downloaded/cached offline tracks are intentionally excluded here so
     * online search results never mix with offline library content (which lives in Biblioteca).
     */
    suspend fun searchOnline(
        query: String,
        filter: RemoteSearchFilter = RemoteSearchFilter.ALL,
        pageToken: String? = null,
        sourceMode: SearchSourceMode = SearchSourceMode.YOUTUBE
    ): RemoteLoadState<SearchResultPage> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext RemoteLoadState.Idle

        when (sourceMode) {
            SearchSourceMode.OPEN_CATALOG -> {
                return@withContext searchMetadataProviderOnline(
                    provider = openMetadataProvider,
                    providerId = Track.PROVIDER_OPEN_METADATA,
                    query = trimmed,
                    filter = filter
                )
            }
            SearchSourceMode.AUDIUS -> {
                return@withContext searchMetadataProviderOnline(
                    provider = audiusProvider,
                    providerId = Track.PROVIDER_AUDIUS,
                    query = trimmed,
                    filter = filter
                )
            }
            SearchSourceMode.YOUTUBE -> Unit
        }

        val searchProvider = remoteProviders.firstOrNull { it.supportsRemoteSearch }
            ?: return@withContext RemoteLoadState.Error(RemoteSourceError.NoPlayableStream())

        return@withContext try {
            val catalog = searchProvider.searchCatalog(trimmed, filter, pageToken)
            buildPureOnlineSearchState(
                query = trimmed,
                filter = filter,
                pageToken = pageToken,
                catalog = catalog
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (remoteError: RemoteSourceError) {
            RemoteLoadState.Error(remoteError)
        } catch (t: Throwable) {
            RemoteLoadState.Error(RemoteSourceError.ExtractionChanged(t))
        }
    }

    suspend fun fetchAudiusTrendingTracks(limit: Int = 15): List<Track> = withContext(Dispatchers.IO) {
        val provider = audiusProvider ?: return@withContext emptyList()
        try {
            provider.fetchTrendingTracks(limit = limit).map { vixyTrack ->
                mapVirtualVixyTrackToDomain(vixyTrack, Track.PROVIDER_AUDIUS)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun fetchAudiusRecommendedPlaylists(limit: Int = 10): List<RecommendedPlaylist> =
        withContext(Dispatchers.IO) {
            val provider = audiusProvider ?: return@withContext emptyList()
            try {
                provider.fetchTrendingPlaylists(limit = limit).mapNotNull { playlist ->
                    val domainTracks = playlist.tracks
                        .map { vixyTrack -> mapVirtualVixyTrackToDomain(vixyTrack, Track.PROVIDER_AUDIUS) }
                        .distinctBy { it.id }
                    if (domainTracks.isEmpty()) {
                        null
                    } else {
                        RecommendedPlaylist(
                            id = playlist.id,
                            title = playlist.title,
                            subtitle = playlist.subtitle,
                            badge = "AUDIUS · ${domainTracks.size}",
                            artworkUri = playlist.artworkUrl
                                ?: domainTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                            tracks = domainTracks,
                            isLocal = false
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                emptyList()
            }
        }

    suspend fun fetchHomeRecommendedSongs(limit: Int = 18): List<Track> = withContext(Dispatchers.IO) {
        try {
            coroutineScope {
                val personalDeferred = async {
                    (fetchRecommendations(RecommendationTopic.FOR_YOU) as? RemoteLoadState.Success)
                        ?.data
                        .orEmpty()
                }
                val audiusDeferred = async {
                    fetchAudiusTrendingTracks(limit = 10)
                }
                val personal = personalDeferred.await()
                val audius = audiusDeferred.await()
                interleaveDistinctTracks(personal, audius, limit = limit)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun fetchYearMixesAndHits(
        year: Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR),
        limit: Int = 6
    ): List<RecommendedPlaylist> = withContext(Dispatchers.IO) {
        try {
            val searchProvider = remoteProviders.firstOrNull { it.supportsRemoteSearch }
            val yearSeeds = listOf(
                PlaylistSeed(
                    id = "pl_hits_${year}_global",
                    title = "Top Hits $year",
                    subtitle = "Éxitos globales del año",
                    query = "top hits $year music"
                ),
                PlaylistSeed(
                    id = "pl_hits_${year}_latino",
                    title = "Hits Latinos $year",
                    subtitle = "Mix urbano & pop $year",
                    query = "mix exitos latinos $year"
                ),
                PlaylistSeed(
                    id = "pl_hits_${year}_electro",
                    title = "Electro Mix $year",
                    subtitle = "Beats y remixes $year",
                    query = "electronic dance mix $year"
                ),
                PlaylistSeed(
                    id = "pl_hits_${year}_indie",
                    title = "Indie & Pop $year",
                    subtitle = "Lo nuevo de $year",
                    query = "new indie pop hits $year"
                )
            )
            coroutineScope {
                val audiusHitsDeferred = if (audiusProvider != null) {
                    async {
                        runCatching {
                            val queried = audiusProvider.searchTracks("hits $year", limit = 15)
                                .ifEmpty { audiusProvider.searchTracks("$year", limit = 15) }
                            val domainTracks = queried
                                .map { vixyTrack -> mapVirtualVixyTrackToDomain(vixyTrack, Track.PROVIDER_AUDIUS) }
                                .distinctBy { it.id }
                            if (domainTracks.isNotEmpty()) {
                                RecommendedPlaylist(
                                    id = "pl_audius_hits_$year",
                                    title = "Audius Hits $year",
                                    subtitle = "Lo más sonado en Audius",
                                    badge = "AUDIUS · ${domainTracks.size}",
                                    artworkUri = domainTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                                    tracks = domainTracks,
                                    isLocal = false
                                )
                            } else {
                                null
                            }
                        }.getOrNull()
                    }
                } else {
                    null
                }

                val ytMixesDeferred = if (searchProvider != null) {
                    yearSeeds.map { seed ->
                        async {
                            runCatching {
                                val page = searchProvider.search(seed.query, pageToken = null)
                                val tracks = page.items
                                    .map { track ->
                                        track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
                                    }
                                    .distinctBy { it.id }
                                if (tracks.isNotEmpty()) {
                                    RecommendedPlaylist(
                                        id = seed.id,
                                        title = seed.title,
                                        subtitle = seed.subtitle,
                                        badge = "MIX $year · ${tracks.size}",
                                        artworkUri = tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                                        tracks = tracks,
                                        isLocal = false
                                    )
                                } else {
                                    null
                                }
                            }.getOrNull()
                        }
                    }
                } else {
                    emptyList()
                }

                val ytMixes = ytMixesDeferred.awaitAll().filterNotNull()
                val audiusHits = audiusHitsDeferred?.await()
                (ytMixes.take(2) + listOfNotNull(audiusHits) + ytMixes.drop(2))
                    .distinctBy { it.id }
                    .take(limit)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun interleaveDistinctTracks(
        first: List<Track>,
        second: List<Track>,
        limit: Int
    ): List<Track> {
        val out = ArrayList<Track>(minOf(limit, first.size + second.size))
        val seen = HashSet<String>()
        var i = 0
        var j = 0
        while (out.size < limit && (i < first.size || j < second.size)) {
            if (i < first.size) {
                val track = first[i++]
                if (seen.add(track.id)) out += track
            }
            if (out.size >= limit) break
            if (j < second.size) {
                val track = second[j++]
                if (seen.add(track.id)) out += track
            }
        }
        return out
    }

    private fun mapVirtualVixyTrackToDomain(vixyTrack: VixyTrack, providerId: String): Track {
        virtualTrackRegistrar(vixyTrack)
        val virtualUri = VixyMediaItemMapper.toVirtualUriString(vixyTrack.id)
        return Track(
            id = vixyTrack.id,
            title = vixyTrack.title,
            artist = vixyTrack.artist,
            album = vixyTrack.album,
            durationMs = vixyTrack.durationMs,
            uri = virtualUri,
            artworkUri = vixyTrack.artworkUrl,
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "AUDIO",
            bitrateKbps = null,
            sampleRateHz = null,
            providerId = providerId,
            isCachedOffline = isTrackCached(vixyTrack.id, virtualUri)
        )
    }

    private suspend fun searchMetadataProviderOnline(
        provider: MetadataProvider?,
        providerId: String,
        query: String,
        filter: RemoteSearchFilter
    ): RemoteLoadState<SearchResultPage> {
        val activeProvider = provider
            ?: return RemoteLoadState.Error(
                RemoteSourceError.NoPlayableStream()
            )
        return try {
            val vixyTracks = activeProvider.searchTracks(query = query, limit = 20)
            val songs = if (filter == RemoteSearchFilter.ALBUMS || filter == RemoteSearchFilter.PLAYLISTS) {
                emptyList()
            } else {
                vixyTracks.map { vixyTrack ->
                    mapVirtualVixyTrackToDomain(vixyTrack, providerId)
                }
            }
            val catalog = CatalogSearchResult(
                query = query,
                filter = filter,
                songs = songs,
                collections = emptyList(),
                artists = emptyList(),
                nextPageToken = null,
                providerId = providerId
            )
            buildPureOnlineSearchState(
                query = query,
                filter = filter,
                pageToken = null,
                catalog = catalog
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (remoteError: RemoteSourceError) {
            RemoteLoadState.Error(remoteError)
        } catch (t: Throwable) {
            RemoteLoadState.Error(RemoteSourceError.NetworkUnavailable(t))
        }
    }

    /**
     * Separate offline/local library search helper (never called from [searchOnline]).
     */
    suspend fun searchOfflineLibrary(
        query: String,
        filter: RemoteSearchFilter = RemoteSearchFilter.ALL
    ): RemoteLoadState<SearchResultPage> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext RemoteLoadState.Idle
        val localTracks = trackDao.getTracksBySourceSnapshot(AudioSourceType.LOCAL.name)
            .map(::hydrateCacheFlag)
        val cachedRemoteTracks = trackDao.getTracksBySourceSnapshot(AudioSourceType.REMOTE_FREE.name)
            .map(::hydrateCacheFlag)
            .filter { it.isCachedOffline }
        val offlinePool = (localTracks + cachedRemoteTracks).distinctBy { it.id }
        buildOfflineSearchResult(trimmed, filter, offlinePool)
    }

    private fun buildOfflineSearchResult(
        query: String,
        filter: RemoteSearchFilter,
        offlinePool: List<Track>
    ): RemoteLoadState<SearchResultPage> {
        val normQuery = ArtistSearchMatcher.normalize(query)
        val shortcuts = if (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.ARTISTS) {
            ArtistSearchMatcher.resolveMatchingArtists(
                query = query,
                localTracks = offlinePool,
                remoteSongs = emptyList(),
                maxResults = 6
            )
        } else {
            emptyList()
        }
        val shortcutNames = shortcuts.map { it.name }
        val matchingTracks = offlinePool.filter { track ->
            shortcutNames.any { name -> ArtistSearchMatcher.isSameArtist(track.artist, name) } ||
                ArtistSearchMatcher.scoreArtistMatch(query, track.artist) >= 420 ||
                ArtistSearchMatcher.normalize(track.title).contains(normQuery) ||
                ArtistSearchMatcher.normalize(track.album).contains(normQuery)
        }.let { list ->
            if (shortcutNames.isNotEmpty()) {
                ArtistSearchMatcher.prioritizeSongsForArtists(list, shortcutNames, query)
            } else {
                list
            }
        }

        val finalTracks = if (filter == RemoteSearchFilter.ALBUMS || filter == RemoteSearchFilter.PLAYLISTS) {
            emptyList()
        } else {
            matchingTracks
        }

        return if (finalTracks.isEmpty() && shortcuts.isEmpty()) {
            RemoteLoadState.Empty(query)
        } else {
            RemoteLoadState.Success(
                SearchResultPage(
                    query = query,
                    items = finalTracks,
                    nextPageToken = null,
                    providerId = "local_mediastore",
                    collections = emptyList(),
                    artists = emptyList(),
                    artistShortcut = shortcuts.firstOrNull(),
                    artistShortcuts = shortcuts
                )
            )
        }
    }

    suspend fun fetchArtistProfile(
        artistName: String,
        browseId: String? = null
    ): Result<RemoteArtistProfile> = withContext(Dispatchers.IO) {
        val searchProvider = remoteProviders.firstOrNull { it.supportsRemoteSearch }
            ?: return@withContext Result.failure(RemoteSourceError.NoPlayableStream())
        return@withContext try {
            val profile = searchProvider.fetchArtistProfile(browseId, artistName)
            if (profile == null) {
                Result.failure(RemoteSourceError.ExtractionChanged())
            } else {
                val hydratedSongs = profile.topSongs.map { track ->
                    track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
                }
                Result.success(profile.copy(topSongs = hydratedSongs))
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun fetchAllArtistSongs(
        artistName: String,
        browseId: String? = null,
        songsBrowseId: String? = null,
        songsBrowseParams: String? = null,
        releases: List<RemoteMusicCollection> = emptyList(),
        seedTracks: List<Track> = emptyList()
    ): Result<List<Track>> = withContext(Dispatchers.IO) {
        val searchProvider = remoteProviders.firstOrNull { it.supportsRemoteSearch }
            ?: return@withContext Result.failure(RemoteSourceError.NoPlayableStream())
        return@withContext try {
            val allSongs = searchProvider.fetchAllArtistSongs(
                artistName = artistName,
                browseId = browseId,
                songsBrowseId = songsBrowseId,
                songsBrowseParams = songsBrowseParams,
                releases = releases,
                seedTracks = seedTracks
            ).map { track ->
                track.copy(isCachedOffline = isTrackCached(track.id, track.uri))
            }
            Result.success(allSongs)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun fetchCollectionTracks(collection: RemoteMusicCollection): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            val provider = remoteProviders.firstOrNull { it.providerId == collection.providerId }
                ?: remoteProviders.firstOrNull { it.supportsRemoteSearch }
                ?: return@withContext Result.failure(RemoteSourceError.NoPlayableStream())
            return@withContext try {
                val tracks = provider.fetchCollectionTracks(collection.browseId).map { track ->
                    track.copy(
                        artworkUri = track.artworkUri ?: collection.artworkUri,
                        isCachedOffline = isTrackCached(track.id, track.uri)
                    )
                }
                if (tracks.isEmpty()) {
                    Result.failure(RemoteSourceError.NoPlayableStream())
                } else {
                    Result.success(tracks)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    suspend fun prepareTrackForPlayback(track: Track): Result<Track> = withContext(Dispatchers.IO) {
        return@withContext try {
            val existing = trackDao.getTrackById(track.id)
            val cached = isTrackCached(track.id, track.uri)
            val updatedTrack = if (track.isLazyResolvable() && !cached) {
                val resolved = if (track.uri.startsWith("vixy-track://") && virtualStreamResolver != null) {
                    runCatching { virtualTrackEnricher?.invoke(track.id) }
                    virtualStreamResolver.invoke(track)
                } else {
                    val provider = remoteProviders.firstOrNull { it.providerId == track.providerId }
                        ?: remoteProviders.firstOrNull { it.supportsRemoteSearch }
                    provider?.resolvePlayableStream(track)
                }
                if (resolved != null) {
                    track.copy(
                        codec = resolved.codec,
                        bitrateKbps = resolved.bitrateKbps,
                        sampleRateHz = resolved.sampleRateHz,
                        isCachedOffline = isTrackCached(track.id, track.uri),
                        playCount = existing?.playCount ?: track.playCount,
                        lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs,
                        isFavorite = existing?.isFavorite ?: track.isFavorite
                    )
                } else {
                    track.copy(
                        playCount = existing?.playCount ?: track.playCount,
                        lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs,
                        isFavorite = existing?.isFavorite ?: track.isFavorite
                    )
                }
            } else {
                track.copy(
                    isCachedOffline = cached,
                    playCount = existing?.playCount ?: track.playCount,
                    lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs,
                    isFavorite = existing?.isFavorite ?: track.isFavorite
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

    fun invalidateStreamCache(trackId: String) {
        remoteProviders.forEach { it.invalidateCachedStream(trackId) }
        virtualStreamInvalidator(trackId)
    }

    suspend fun saveRemoteTrackToLibrary(track: Track) {
        saveRemoteTracksToLibrary(listOf(track))
    }

    suspend fun saveRemoteTracksToLibrary(tracks: List<Track>) = withContext(Dispatchers.IO) {
        val remoteOnly = tracks.filter { it.sourceType == AudioSourceType.REMOTE_FREE }.distinctBy { it.id }
        if (remoteOnly.isEmpty()) return@withContext
        val existingById = remoteOnly.chunked(250)
            .flatMap { chunk -> trackDao.getTracksByIds(chunk.map { it.id }) }
            .associateBy { it.id }
        val entities = remoteOnly.map { track ->
            val existing = existingById[track.id]
            val cached = isTrackCached(track.id, track.uri)
            val merged = track.copy(
                isCachedOffline = cached,
                playCount = existing?.playCount ?: track.playCount,
                lastPlayedAtMs = existing?.lastPlayedAtMs ?: track.lastPlayedAtMs,
                isFavorite = existing?.isFavorite ?: track.isFavorite
            )
            TrackEntity.fromDomain(merged)
        }
        trackDao.upsertTracks(entities)
    }

    suspend fun markTrackCached(trackId: String, cached: Boolean) = withContext(Dispatchers.IO) {
        trackDao.updateCachedState(trackId, cached)
    }

    suspend fun downloadTrackForOffline(
        track: Track,
        onProgress: (Float) -> Unit = {}
    ): Result<Track> = withContext(Dispatchers.IO) {
        if (track.sourceType == AudioSourceType.LOCAL) {
            onProgress(1f)
            return@withContext Result.success(track.copy(isCachedOffline = true))
        }
        try {
            onProgress(0.02f)
            val preExisting = trackDao.getTrackById(track.id)
            if (preExisting == null) {
                trackDao.upsertTracks(listOf(TrackEntity.fromDomain(track)))
            }
            val preparedTrack = if (track.isLazyResolvable() && !isTrackCached(track.id, track.uri)) {
                prepareTrackForPlayback(track).getOrElse { track }
            } else {
                track
            }
            downloadTrackToCache(preparedTrack, onProgress)
            val existing = trackDao.getTrackById(preparedTrack.id)
            val cachedTrack = preparedTrack.copy(
                isCachedOffline = true,
                playCount = existing?.playCount ?: preparedTrack.playCount,
                lastPlayedAtMs = existing?.lastPlayedAtMs ?: preparedTrack.lastPlayedAtMs,
                isFavorite = existing?.isFavorite ?: preparedTrack.isFavorite
            )
            trackDao.upsertTracks(listOf(TrackEntity.fromDomain(cachedTrack)))
            Result.success(cachedTrack)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun removeTrackFromOfflineCache(track: Track) = withContext(Dispatchers.IO) {
        if (track.sourceType == AudioSourceType.LOCAL) return@withContext
        removeTrackFromCache(track.id)
        trackDao.updateCachedState(track.id, false)
    }

    suspend fun clearRemoteCacheFlags() = withContext(Dispatchers.IO) {
        trackDao.clearRemoteCachedFlags()
    }

    private fun hydrateCacheFlag(entity: TrackEntity): Track {
        val domain = entity.toDomain()
        return if (domain.sourceType == AudioSourceType.REMOTE_FREE) {
            domain.copy(
                isCachedOffline = isTrackCached(domain.id, domain.uri)
            )
        } else {
            domain
        }
    }

    companion object {
        /**
         * Transforms a remote [CatalogSearchResult] into a strictly online [RemoteLoadState]
         * without injecting local device tracks or downloaded/offline library items.
         */
        internal fun buildPureOnlineSearchState(
            query: String,
            filter: RemoteSearchFilter,
            pageToken: String?,
            catalog: CatalogSearchResult
        ): RemoteLoadState<SearchResultPage> {
            val remoteSongs = catalog.songs
                .filter { it.sourceType == AudioSourceType.REMOTE_FREE }
                .distinctBy { it.id }

            val shortcuts = if (pageToken == null &&
                (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.ARTISTS)
            ) {
                ArtistSearchMatcher.resolveMatchingArtists(
                    query = query,
                    localTracks = emptyList(),
                    remoteSongs = remoteSongs,
                    remoteCollections = catalog.collections,
                    remoteArtists = catalog.artists,
                    maxResults = 6
                )
            } else {
                emptyList()
            }
            val shortcutNames = shortcuts.map { it.name }

            val orderedSongs = if (shortcutNames.isNotEmpty()) {
                ArtistSearchMatcher.prioritizeSongsForArtists(remoteSongs, shortcutNames, query)
            } else {
                remoteSongs
            }

            val rankedArtists = ArtistSearchMatcher.rankRemoteArtists(query, catalog.artists)

            return if (orderedSongs.isEmpty() &&
                catalog.collections.isEmpty() &&
                rankedArtists.isEmpty() &&
                shortcuts.isEmpty() &&
                pageToken == null
            ) {
                RemoteLoadState.Empty(query)
            } else {
                RemoteLoadState.Success(
                    SearchResultPage(
                        query = catalog.query,
                        items = orderedSongs,
                        nextPageToken = catalog.nextPageToken,
                        providerId = catalog.providerId,
                        collections = catalog.collections,
                        artists = rankedArtists,
                        artistShortcut = shortcuts.firstOrNull(),
                        artistShortcuts = shortcuts
                    )
                )
            }
        }
    }
}
