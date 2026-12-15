package com.example.data.source

import com.example.data.model.AudioSourceType
import com.example.data.model.CatalogSearchResult
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteArtistProfile
import com.example.data.model.RemoteArtistResult
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import com.example.data.preferences.AudioQualityTier
import com.example.data.source.innertube.YouTubeMusicInnerTubeClient
import com.example.data.source.newpipe.NewPipeCatalogClient
import com.example.data.source.newpipe.NewPipeStreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Decoupled [AudioSourceProvider] backed by **NewPipeExtractor** ([NewPipeCatalogClient] +
 * [NewPipeStreamResolver]), completely independent from UI and Media3/ExoPlayer.
 */
class YoutubeOpenSourceProvider(
    private val newPipeClient: NewPipeCatalogClient = NewPipeCatalogClient(),
    private val client: YouTubeMusicInnerTubeClient = YouTubeMusicInnerTubeClient(),
    private val qualityProvider: () -> AudioQualityTier = { AudioQualityTier.HIGH }
) : AudioSourceProvider {

    private data class CachedCandidateList(
        val candidates: List<ResolvedAudioStream>,
        val expiresAtMs: Long
    ) {
        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
    }

    override val providerId: String = PROVIDER_ID
    override val displayName: String = "NewPipeExtractor · YouTube Music"
    override val sourceType: AudioSourceType = AudioSourceType.REMOTE_FREE
    override val supportsRemoteSearch: Boolean = true

    private val resolvedUrlCache = ConcurrentHashMap<String, ResolvedAudioStream>()
    private val extractedCandidatesCache = ConcurrentHashMap<String, CachedCandidateList>()
    private val failedUrlsByTrack = ConcurrentHashMap<String, MutableSet<String>>()
    private val inFlightVideoLocks = ConcurrentHashMap<String, Any>()

    private fun cacheKey(trackId: String, tier: AudioQualityTier): String = "${trackId}:${tier.key}"

    override fun invalidateCachedStream(trackId: String, failedStreamUrl: String?) {
        val prefix = "${trackId}:"
        resolvedUrlCache.keys.removeIf { it == trackId || it.startsWith(prefix) }
        if (!failedStreamUrl.isNullOrBlank()) {
            val failedSet = failedUrlsByTrack.getOrPut(trackId) {
                java.util.Collections.synchronizedSet(LinkedHashSet())
            }
            if (failedSet.size >= 16) {
                failedSet.clear()
            }
            failedSet.add(failedStreamUrl)
        }
    }

    override suspend fun fetchTracks(): List<Track> = emptyList()

    override suspend fun search(query: String, pageToken: String?): SearchResultPage {
        val catalog = searchCatalog(query = query, filter = RemoteSearchFilter.ALL, pageToken = pageToken)
        return SearchResultPage(
            query = catalog.query,
            items = catalog.songs,
            nextPageToken = catalog.nextPageToken,
            providerId = providerId,
            collections = catalog.collections,
            artists = catalog.artists
        )
    }

    override suspend fun searchCatalog(
        query: String,
        filter: RemoteSearchFilter,
        pageToken: String?
    ): CatalogSearchResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        when {
            filter == RemoteSearchFilter.ARTISTS -> {
                val innerTubeArtists = runCatching {
                    client.searchMusic(
                        query = query,
                        filter = RemoteSearchFilter.ARTISTS,
                        continuationToken = pageToken
                    )
                }.getOrNull()

                val directArtists = innerTubeArtists?.artists.orEmpty()
                if (directArtists.isNotEmpty() || !pageToken.isNullOrBlank()) {
                    return@withContext CatalogSearchResult(
                        query = query,
                        filter = filter,
                        songs = emptyList(),
                        collections = emptyList(),
                        artists = ArtistSearchMatcher.rankRemoteArtists(query, directArtists),
                        nextPageToken = innerTubeArtists?.nextPageToken,
                        providerId = providerId
                    )
                }

                // Fallback: derive artist entries from NewPipe song results when InnerTube is unreachable
                val songSearch = newPipeClient.searchMusic(
                    query = query,
                    filter = RemoteSearchFilter.SONGS,
                    continuationToken = null
                )
                val derivedArtists = songSearch.songs
                    .flatMap { track ->
                        ArtistSearchMatcher.splitArtistCredits(track.artist).map { name ->
                            RemoteArtistResult(
                                id = "np_art_${ArtistSearchMatcher.normalize(name).hashCode()}",
                                browseId = null,
                                name = name,
                                subtitle = "Artista",
                                artworkUri = track.artworkUri,
                                providerId = providerId
                            )
                        }
                    }
                    .let { ArtistSearchMatcher.rankRemoteArtists(query, it) }
                    .filter { ArtistSearchMatcher.scoreArtistMatch(query, it.name) >= 380 }

                CatalogSearchResult(
                    query = query,
                    filter = filter,
                    songs = songSearch.songs.take(8),
                    collections = emptyList(),
                    artists = derivedArtists,
                    nextPageToken = null,
                    providerId = providerId
                )
            }
            filter == RemoteSearchFilter.ALL && pageToken == null -> coroutineScope {
                val mainDeferred = async {
                    newPipeClient.searchMusic(query = query, filter = filter, continuationToken = null)
                }
                val artistDeferred = async {
                    runCatching {
                        client.searchMusic(
                            query = query,
                            filter = RemoteSearchFilter.ARTISTS,
                            continuationToken = null
                        ).artists
                    }.getOrDefault(emptyList())
                }
                val main = mainDeferred.await()
                val artists = ArtistSearchMatcher.rankRemoteArtists(query, artistDeferred.await())
                main.copy(artists = artists)
            }
            else -> newPipeClient.searchMusic(
                query = query,
                filter = filter,
                continuationToken = pageToken
            )
        }
    }

    override suspend fun fetchExploreMixes(): List<RecommendedPlaylist> = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        newPipeClient.fetchExploreMixes()
    }

    override suspend fun fetchCollectionTracks(browseId: String): List<Track> =
        withContext(Dispatchers.IO) {
            coroutineContext.ensureActive()
            newPipeClient.browseCollectionTracks(browseId)
        }

    override suspend fun fetchArtistProfile(
        browseId: String?,
        artistName: String
    ): RemoteArtistProfile = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val cleanName = ArtistSearchMatcher.cleanArtistDisplayName(artistName).ifBlank { artistName.trim() }

        val innerTubeProfile = runCatching {
            client.browseArtistProfile(browseId = browseId, artistName = cleanName)
        }.getOrNull()

        val hasEnoughSongs = (innerTubeProfile?.topSongs?.size ?: 0) >= 6
        val hasReleases = innerTubeProfile?.releases?.isNotEmpty() == true

        if (hasEnoughSongs && hasReleases && innerTubeProfile != null) {
            return@withContext innerTubeProfile
        }

        coroutineScope {
            val songsFallbackDeferred = if (!hasEnoughSongs) {
                async {
                    runCatching {
                        newPipeClient.searchMusic(cleanName, RemoteSearchFilter.SONGS, null).songs
                    }.getOrDefault(emptyList())
                }
            } else null

            val albumsFallbackDeferred = if (!hasReleases) {
                async {
                    runCatching {
                        newPipeClient.searchMusic(cleanName, RemoteSearchFilter.ALBUMS, null).collections
                    }.getOrDefault(emptyList())
                }
            } else null

            val fallbackSongs = songsFallbackDeferred?.await().orEmpty()
                .filter { ArtistSearchMatcher.isSameArtist(it.artist, cleanName) ||
                    ArtistSearchMatcher.scoreArtistMatch(cleanName, it.artist) >= 500
                }
                .ifEmpty { songsFallbackDeferred?.await().orEmpty() }

            val fallbackAlbums = albumsFallbackDeferred?.await().orEmpty()
                .filter {
                    ArtistSearchMatcher.scoreArtistMatch(cleanName, it.subtitle) >= 420 ||
                        it.subtitle.contains(cleanName, ignoreCase = true) ||
                        it.title.contains(cleanName, ignoreCase = true)
                }
                .ifEmpty { albumsFallbackDeferred?.await().orEmpty().take(6) }

            val mergedSongs = ((innerTubeProfile?.topSongs.orEmpty()) + fallbackSongs)
                .distinctBy { it.id }
                .take(20)
            val mergedReleases = ((innerTubeProfile?.releases.orEmpty()) + fallbackAlbums)
                .distinctBy { ArtistSearchMatcher.normalize(it.title).ifBlank { it.browseId } }
                .take(15)

            val resolvedArtwork = innerTubeProfile?.artworkUri
                ?: mergedReleases.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
                ?: mergedSongs.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri

            RemoteArtistProfile(
                name = innerTubeProfile?.name?.ifBlank { cleanName } ?: cleanName,
                browseId = innerTubeProfile?.browseId ?: browseId,
                artworkUri = resolvedArtwork,
                bannerUri = innerTubeProfile?.bannerUri ?: resolvedArtwork,
                topSongs = mergedSongs,
                releases = mergedReleases,
                songsBrowseId = innerTubeProfile?.songsBrowseId,
                songsBrowseParams = innerTubeProfile?.songsBrowseParams
            )
        }
    }

    override suspend fun fetchAllArtistSongs(
        artistName: String,
        browseId: String?,
        songsBrowseId: String?,
        songsBrowseParams: String?,
        releases: List<RemoteMusicCollection>,
        seedTracks: List<Track>
    ): List<Track> = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val cleanName = ArtistSearchMatcher.cleanArtistDisplayName(artistName).ifBlank { artistName.trim() }

        coroutineScope {
            val innerTubeAllDeferred = async {
                runCatching {
                    client.browseAllArtistSongs(
                        artistName = cleanName,
                        browseId = browseId,
                        songsBrowseId = songsBrowseId,
                        songsBrowseParams = songsBrowseParams,
                        releases = releases,
                        seedTracks = seedTracks
                    )
                }.getOrDefault(emptyList())
            }

            val newPipeSearchDeferred = async {
                if (cleanName.isBlank()) return@async emptyList()
                val collected = mutableListOf<Track>()
                var token: String? = null
                for (pageIndex in 0 until 4) {
                    val page = runCatching {
                        newPipeClient.searchMusic(cleanName, RemoteSearchFilter.SONGS, token)
                    }.getOrNull() ?: break
                    collected += page.songs.filter { track ->
                        ArtistSearchMatcher.isSameArtist(track.artist, cleanName) ||
                            ArtistSearchMatcher.scoreArtistMatch(cleanName, track.artist) >= 650
                    }
                    token = page.nextPageToken
                    if (token.isNullOrBlank()) break
                }
                collected
            }

            val innerTubeAll = innerTubeAllDeferred.await()
            val newPipeSongs = newPipeSearchDeferred.await()
            ArtistSearchMatcher.deduplicateArtistTracks(
                tracks = seedTracks + innerTubeAll + newPipeSongs,
                maxTracks = 300
            )
        }
    }

    override suspend fun resolvePlayableStream(track: Track): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            val videoId = extractVideoId(track.uri)
            val tier = qualityProvider()
            val excluded = failedUrlsByTrack[track.id]?.toSet().orEmpty()
            val tierKey = cacheKey(track.id, tier)
            val cached = resolvedUrlCache[tierKey]
            if (cached != null && !cached.isExpired() && cached.streamUrl !in excluded) {
                return@withContext cached
            }

            coroutineContext.ensureActive()
            try {
                resolveForTierUsingCandidateCache(
                    videoId = videoId,
                    trackId = track.id,
                    tier = tier,
                    excluded = excluded
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (remote: RemoteSourceError) {
                throw remote
            } catch (io: IOException) {
                throw RemoteSourceError.NetworkUnavailable(io)
            } catch (t: Throwable) {
                throw RemoteSourceError.ExtractionChanged(t)
            }
        }

    /**
     * Synchronous bridge called on Media3's background ResolvingDataSource loader thread.
     */
    @Throws(IOException::class)
    fun resolveStreamBlocking(vixyUri: String): ResolvedAudioStream {
        val videoId = extractVideoId(vixyUri)
        val trackId = "yt_$videoId"
        val tier = qualityProvider()
        val excluded = failedUrlsByTrack[trackId]?.toSet().orEmpty()
        val tierKey = cacheKey(trackId, tier)
        val cached = resolvedUrlCache[tierKey]
        if (cached != null && !cached.isExpired() && cached.streamUrl !in excluded) {
            return cached
        }

        return try {
            resolveForTierUsingCandidateCache(
                videoId = videoId,
                trackId = trackId,
                tier = tier,
                excluded = excluded
            )
        } catch (e: IOException) {
            throw e
        } catch (e: RemoteSourceError) {
            throw IOException(e.userMessage, e)
        } catch (e: Exception) {
            throw IOException("Failed to resolve remote audio stream: ${e.message}", e)
        }
    }

    private fun resolveForTierUsingCandidateCache(
        videoId: String,
        trackId: String,
        tier: AudioQualityTier,
        excluded: Set<String>
    ): ResolvedAudioStream {
        val lock = inFlightVideoLocks.getOrPut(videoId) { Any() }
        synchronized(lock) {
            val tierKey = cacheKey(trackId, tier)
            val resolvedCached = resolvedUrlCache[tierKey]
            if (resolvedCached != null && !resolvedCached.isExpired() && resolvedCached.streamUrl !in excluded) {
                return resolvedCached
            }

            val candidateSnapshot = extractedCandidatesCache[videoId]
            if (candidateSnapshot != null && !candidateSnapshot.isExpired()) {
                val reselected = newPipeClient.selectStreamFromCandidates(
                    candidates = candidateSnapshot.candidates.map { it.copy(trackId = trackId) },
                    qualityTier = tier,
                    excludedUrls = excluded
                )
                if (reselected != null) {
                    resolvedUrlCache[tierKey] = reselected
                    return reselected
                }
            }

            val result = newPipeClient.resolveAudioStreamWithCandidates(
                videoId = videoId,
                trackId = trackId,
                excludedUrls = excluded,
                qualityTier = tier
            )
            if (result.allCandidates.isNotEmpty()) {
                extractedCandidatesCache[videoId] = CachedCandidateList(
                    candidates = result.allCandidates,
                    expiresAtMs = result.selectedStream.expiresAtMs
                )
            }
            resolvedUrlCache[tierKey] = result.selectedStream
            return result.selectedStream
        }
    }

    @Throws(IOException::class)
    fun resolveUriBlocking(vixyUri: String): String = resolveStreamBlocking(vixyUri).streamUrl

    // --- Testable delegation wrappers ---

    internal fun parseInnerTubeAudioStream(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): ResolvedAudioStream? = client.parseInnerTubeAudioStream(jsonText, trackId, requiredUserAgent)

    internal fun parseInnerTubeAudioCandidates(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): List<ResolvedAudioStream> =
        client.parseInnerTubeAudioCandidates(jsonText, trackId, requiredUserAgent)

    internal fun extractPlayabilityFailure(jsonText: String): String? =
        client.extractPlayabilityFailure(jsonText)

    internal fun parsePipedAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? =
        client.parsePipedAudioStream(jsonText, trackId)

    internal fun parseInvidiousAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? =
        client.parseInvidiousAudioStream(jsonText, trackId)

    internal fun parseInvidiousAudioCandidates(jsonText: String, trackId: String): List<ResolvedAudioStream> =
        client.parseInvidiousAudioCandidates(jsonText, trackId)

    internal fun parsePipedSearchTracks(jsonText: String): List<Track> =
        client.parsePipedSearchTracks(jsonText)

    internal fun parseMusicSearchCatalog(
        jsonText: String,
        query: String,
        filter: RemoteSearchFilter = RemoteSearchFilter.ALL
    ): CatalogSearchResult = client.parseMusicSearchCatalog(jsonText, query, filter)

    internal fun parseExploreMixCollections(jsonText: String): List<RemoteMusicCollection> =
        client.parseExploreMixCollections(jsonText)

    companion object {
        const val PROVIDER_ID = YouTubeMusicInnerTubeClient.DEFAULT_PROVIDER_ID
        const val VIXY_YT_SCHEME = YouTubeMusicInnerTubeClient.VIXY_YT_SCHEME

        fun isVixyYoutubeUri(uriString: String): Boolean =
            uriString.startsWith("$VIXY_YT_SCHEME://")

        fun extractVideoId(uriOrUrl: String): String =
            YouTubeMusicInnerTubeClient.extractVideoId(uriOrUrl)

        fun toWatchUrl(uriOrUrl: String): String {
            return if (uriOrUrl.startsWith("$VIXY_YT_SCHEME://")) {
                "https://www.youtube.com/watch?v=${extractVideoId(uriOrUrl)}"
            } else {
                uriOrUrl
            }
        }
    }
}
