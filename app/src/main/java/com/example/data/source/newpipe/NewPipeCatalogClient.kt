package com.example.data.source.newpipe

import com.example.data.model.AudioSourceType
import com.example.data.model.CatalogSearchResult
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteCollectionKind
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.Track
import com.example.data.preferences.AudioQualityTier
import com.example.data.source.AudioQualitySelector
import com.example.data.source.innertube.AudioStreamResolver
import com.example.data.source.innertube.StreamResolutionResult
import com.example.data.source.innertube.YouTubeMusicInnerTubeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * YouTube Music / YouTube catalog client powered by TeamNewPipe **NewPipeExtractor**
 * (`SearchInfo`, `PlaylistInfo`, `KioskList`) and decoupled from stream extraction via [AudioStreamResolver].
 */
class NewPipeCatalogClient(
    private val httpClient: OkHttpClient = YouTubeMusicInnerTubeClient.defaultClient(),
    private val providerId: String = DEFAULT_PROVIDER_ID,
    private val streamResolver: AudioStreamResolver = NewPipeStreamResolver(httpClient = httpClient)
) {

    private data class CachedSearchPage(
        val query: String,
        val contentFilters: List<String>,
        val filter: RemoteSearchFilter,
        val page: Page
    )

    private val continuationPages = ConcurrentHashMap<String, CachedSearchPage>()

    suspend fun searchMusic(
        query: String,
        filter: RemoteSearchFilter = RemoteSearchFilter.ALL,
        continuationToken: String? = null
    ): CatalogSearchResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext CatalogSearchResult(
                query = trimmed,
                filter = filter,
                providerId = providerId
            )
        }

        NewPipeOkHttpDownloader.ensureInitialized(httpClient)
        val youtube = ServiceList.YouTube

        try {
            if (!continuationToken.isNullOrBlank()) {
                val cached = continuationPages.remove(continuationToken)
                if (cached != null) {
                    val qh = youtube.searchQHFactory.fromQuery(
                        cached.query,
                        cached.contentFilters,
                        ""
                    )
                    val more = SearchInfo.getMoreItems(youtube, qh, cached.page)
                    val nextToken = storeNextPage(
                        query = cached.query,
                        contentFilters = cached.contentFilters,
                        filter = cached.filter,
                        nextPage = more.nextPage
                    )
                    return@withContext mapItemsToCatalog(
                        query = trimmed,
                        filter = filter,
                        items = more.items,
                        nextPageToken = nextToken
                    )
                }
            }

            val contentFilters = when (filter) {
                RemoteSearchFilter.ALL -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
                RemoteSearchFilter.SONGS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
                RemoteSearchFilter.ALBUMS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS)
                RemoteSearchFilter.ARTISTS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
                RemoteSearchFilter.PLAYLISTS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS)
            }

            val qh = youtube.searchQHFactory.fromQuery(trimmed, contentFilters, "")
            val searchInfo = SearchInfo.getInfo(youtube, qh)
            val collectedItems = searchInfo.relatedItems.toMutableList()
            val nextToken = storeNextPage(
                query = trimmed,
                contentFilters = contentFilters,
                filter = filter,
                nextPage = searchInfo.nextPage
            )

            // When filter is ALL, also fetch a quick batch of matching playlists/albums if available
            if (filter == RemoteSearchFilter.ALL) {
                runCatching {
                    val plQh = youtube.searchQHFactory.fromQuery(
                        trimmed,
                        listOf(YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS),
                        ""
                    )
                    val plInfo = SearchInfo.getInfo(youtube, plQh)
                    collectedItems += plInfo.relatedItems.take(4)
                }
            }

            mapItemsToCatalog(
                query = trimmed,
                filter = filter,
                items = collectedItems,
                nextPageToken = nextToken
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (recaptcha: ReCaptchaException) {
            throw RemoteSourceError.RateLimited()
        } catch (io: IOException) {
            throw RemoteSourceError.NetworkUnavailable(io)
        } catch (extraction: ExtractionException) {
            throw RemoteSourceError.ExtractionChanged(extraction)
        }
    }

    suspend fun fetchExploreMixes(): List<RecommendedPlaylist> = withContext(Dispatchers.IO) {
        NewPipeOkHttpDownloader.ensureInitialized(httpClient)
        val youtube = ServiceList.YouTube
        val mixes = mutableListOf<RecommendedPlaylist>()

        runCatching {
            val playlistQh = youtube.searchQHFactory.fromQuery(
                "top music mix chill hits",
                listOf(YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS),
                ""
            )
            val plSearch = SearchInfo.getInfo(youtube, playlistQh)
            val topPlaylists = plSearch.relatedItems
                .filterIsInstance<PlaylistInfoItem>()
                .take(3)

            for (item in topPlaylists) {
                val tracks = runCatching {
                    browseCollectionTracks(item.url)
                }.getOrDefault(emptyList())
                if (tracks.isNotEmpty()) {
                    mixes += RecommendedPlaylist(
                        id = "np_mix_${item.url.hashCode()}",
                        title = item.name.orEmpty().ifBlank { "Mix YouTube Music" },
                        subtitle = item.uploaderName.orEmpty().ifBlank { "YouTube Music" },
                        badge = "${tracks.size} PISTAS",
                        artworkUri = bestThumbnailUrl(item.thumbnails)
                            ?: tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                        tracks = tracks,
                        isLocal = false
                    )
                }
            }
        }

        if (mixes.isEmpty()) {
            runCatching {
                val kiosk = youtube.kioskList.defaultKioskExtractor
                kiosk.fetchPage()
                val trendingTracks = kiosk.initialPage.items
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull(::toTrack)
                    .take(10)
                if (trendingTracks.isNotEmpty()) {
                    mixes += RecommendedPlaylist(
                        id = "np_kiosk_trending",
                        title = "Tendencias Musicales",
                        subtitle = "NewPipe · YouTube",
                        badge = "${trendingTracks.size} PISTAS",
                        artworkUri = trendingTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                        tracks = trendingTracks,
                        isLocal = false
                    )
                }
            }
        }

        mixes.distinctBy { it.id }
    }

    suspend fun browseCollectionTracks(browseIdOrUrl: String): List<Track> = withContext(Dispatchers.IO) {
        NewPipeOkHttpDownloader.ensureInitialized(httpClient)
        val youtube = ServiceList.YouTube
        val playlistUrl = normalizePlaylistUrl(browseIdOrUrl) ?: return@withContext emptyList()
        val info = PlaylistInfo.getInfo(youtube, playlistUrl)
        val fallbackArt = bestThumbnailUrl(info.thumbnails)

        val allTracks = mutableListOf<Track>()
        info.relatedItems.mapNotNullTo(allTracks) { item ->
            toTrack(item, fallbackArt)
        }

        var nextPage = info.nextPage
        var pageCount = 1
        while (nextPage != null && Page.isValid(nextPage) && pageCount < 30) {
            pageCount++
            val more = runCatching {
                PlaylistInfo.getMoreItems(youtube, playlistUrl, nextPage)
            }.getOrNull() ?: break
            more.items.mapNotNullTo(allTracks) { item ->
                toTrack(item, fallbackArt)
            }
            nextPage = more.nextPage
        }

        allTracks.distinctBy { it.id }
    }

    fun resolveAudioStream(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String> = emptySet(),
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH
    ): ResolvedAudioStream = resolveAudioStreamWithCandidates(
        videoId = videoId,
        trackId = trackId,
        excludedUrls = excludedUrls,
        qualityTier = qualityTier
    ).selectedStream

    fun resolveAudioStreamWithCandidates(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String> = emptySet(),
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH
    ): StreamResolutionResult = streamResolver.resolveStreamWithCandidates(
        videoId = videoId,
        trackId = trackId,
        excludedUrls = excludedUrls,
        qualityTier = qualityTier
    )

    fun selectStreamFromCandidates(
        candidates: List<ResolvedAudioStream>,
        qualityTier: AudioQualityTier,
        excludedUrls: Set<String>
    ): ResolvedAudioStream? {
        return if (streamResolver is NewPipeStreamResolver) {
            streamResolver.selectReachableFromCandidates(candidates, qualityTier, excludedUrls)
        } else {
            AudioQualitySelector.selectBestStream(candidates, qualityTier, excludedUrls)
        }
    }

    private fun mapItemsToCatalog(
        query: String,
        filter: RemoteSearchFilter,
        items: List<InfoItem>,
        nextPageToken: String?
    ): CatalogSearchResult {
        val songs = mutableListOf<Track>()
        val collections = mutableListOf<RemoteMusicCollection>()

        for (item in items) {
            when (item) {
                is StreamInfoItem -> {
                    if (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.SONGS) {
                        toTrack(item)?.let(songs::add)
                    }
                }
                is PlaylistInfoItem -> {
                    if (filter != RemoteSearchFilter.SONGS) {
                        val kind = if (filter == RemoteSearchFilter.ALBUMS) {
                            RemoteCollectionKind.ALBUM
                        } else {
                            RemoteCollectionKind.PLAYLIST
                        }
                        val countLabel = item.streamCount.takeIf { it > 0L }?.let { " · $it pistas" } ?: ""
                        collections += RemoteMusicCollection(
                            id = "np_col_${item.url.hashCode()}",
                            browseId = item.url,
                            title = item.name.orEmpty().ifBlank { "Playlist" },
                            subtitle = (item.uploaderName.orEmpty().ifBlank { "YouTube Music" }) + countLabel,
                            artworkUri = bestThumbnailUrl(item.thumbnails),
                            kind = kind,
                            providerId = providerId
                        )
                    }
                }
            }
        }

        return CatalogSearchResult(
            query = query,
            filter = filter,
            songs = songs.distinctBy { it.id },
            collections = collections.distinctBy { it.browseId },
            nextPageToken = nextPageToken,
            providerId = providerId
        )
    }

    private fun toTrack(item: StreamInfoItem, fallbackArtwork: String? = null): Track? {
        val url = item.url ?: return null
        val videoId = YouTubeMusicInnerTubeClient.extractVideoId(url)
        if (videoId.isBlank()) return null
        val title = item.name.orEmpty().trim()
        if (title.isBlank()) return null
        val artist = item.uploaderName.orEmpty().trim().ifBlank { "YouTube Music" }
        val durationMs = item.duration.takeIf { it > 0L }?.times(1000L) ?: 0L
        val art = bestThumbnailUrl(item.thumbnails)
            ?: fallbackArtwork
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return Track(
            id = "yt_$videoId",
            title = title,
            artist = artist,
            album = "YouTube Music",
            durationMs = durationMs,
            uri = "$VIXY_YT_SCHEME://$videoId",
            artworkUri = art,
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "AUDIO",
            bitrateKbps = null,
            sampleRateHz = null,
            providerId = providerId
        )
    }

    private fun bestThumbnailUrl(images: List<Image>?): String? {
        if (images.isNullOrEmpty()) return null
        val best = images.maxByOrNull { it.width * it.height }?.url
            ?: images.lastOrNull()?.url
            ?: return null
        return YouTubeMusicInnerTubeClient.upgradeSquareArtworkUrl(best)
    }

    private fun normalizePlaylistUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        val listId = if (trimmed.startsWith("VL")) trimmed.removePrefix("VL") else trimmed
        if (listId.isBlank()) return null
        return "https://www.youtube.com/playlist?list=$listId"
    }

    private fun storeNextPage(
        query: String,
        contentFilters: List<String>,
        filter: RemoteSearchFilter,
        nextPage: Page?
    ): String? {
        if (nextPage == null || !Page.isValid(nextPage)) return null
        if (continuationPages.size > 24) continuationPages.clear()
        val token = UUID.randomUUID().toString()
        continuationPages[token] = CachedSearchPage(query, contentFilters, filter, nextPage)
        return token
    }

    companion object {
        const val DEFAULT_PROVIDER_ID = YouTubeMusicInnerTubeClient.DEFAULT_PROVIDER_ID
        const val VIXY_YT_SCHEME = YouTubeMusicInnerTubeClient.VIXY_YT_SCHEME
    }
}
