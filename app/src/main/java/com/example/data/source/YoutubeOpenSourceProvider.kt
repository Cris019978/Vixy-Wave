package com.example.data.source

import com.example.data.model.AudioSourceType
import com.example.data.model.CatalogSearchResult
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import com.example.data.source.innertube.YouTubeMusicInnerTubeClient
import com.example.data.source.newpipe.NewPipeCatalogClient
import com.example.data.source.newpipe.NewPipeStreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    private val client: YouTubeMusicInnerTubeClient = YouTubeMusicInnerTubeClient()
) : AudioSourceProvider {

    override val providerId: String = PROVIDER_ID
    override val displayName: String = "NewPipeExtractor · YouTube Music"
    override val sourceType: AudioSourceType = AudioSourceType.REMOTE_FREE
    override val supportsRemoteSearch: Boolean = true

    private val resolvedUrlCache = ConcurrentHashMap<String, ResolvedAudioStream>()
    private val failedUrlsByTrack = ConcurrentHashMap<String, MutableSet<String>>()

    override fun invalidateCachedStream(trackId: String, failedStreamUrl: String?) {
        resolvedUrlCache.remove(trackId)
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
            collections = catalog.collections
        )
    }

    override suspend fun searchCatalog(
        query: String,
        filter: RemoteSearchFilter,
        pageToken: String?
    ): CatalogSearchResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        newPipeClient.searchMusic(
            query = query,
            filter = filter,
            continuationToken = pageToken
        )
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

    override suspend fun resolvePlayableStream(track: Track): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            val videoId = extractVideoId(track.uri)
            val excluded = failedUrlsByTrack[track.id]?.toSet().orEmpty()
            val cached = resolvedUrlCache[track.id]
            if (cached != null && !cached.isExpired() && cached.streamUrl !in excluded) {
                return@withContext cached
            }

            coroutineContext.ensureActive()
            try {
                newPipeClient.resolveAudioStream(
                    videoId = videoId,
                    trackId = track.id,
                    excludedUrls = excluded
                ).also {
                    resolvedUrlCache[track.id] = it
                }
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
        val excluded = failedUrlsByTrack[trackId]?.toSet().orEmpty()
        val cached = resolvedUrlCache[trackId]
        if (cached != null && !cached.isExpired() && cached.streamUrl !in excluded) {
            return cached
        }

        return try {
            newPipeClient.resolveAudioStream(
                videoId = videoId,
                trackId = trackId,
                excludedUrls = excluded
            ).also {
                resolvedUrlCache[trackId] = it
            }
        } catch (e: IOException) {
            throw e
        } catch (e: RemoteSourceError) {
            throw IOException(e.userMessage, e)
        } catch (e: Exception) {
            throw IOException("Failed to resolve remote audio stream: ${e.message}", e)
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
