package com.example.data.source.innertube

import com.example.data.model.AudioSourceType
import com.example.data.model.CatalogSearchResult
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteCollectionKind
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Pure-Kotlin InnerTube (YouTube Music) **Catalog** client (`search` / `browse`), powered by
 * OkHttp + kotlinx.serialization (zero Rhino/QuickJS, zero JNI).
 *
 * Playback stream extraction (`/youtubei/v1/player` + multi-client fallback) is cleanly decoupled
 * into [AudioStreamResolver] ([InnerTubeStreamResolver]) so changes in playback client profiles
 * or stream parameters never break search or home discovery.
 */
class YouTubeMusicInnerTubeClient(
    private val httpClient: OkHttpClient = defaultClient(),
    private val providerId: String = DEFAULT_PROVIDER_ID,
    private val streamResolver: AudioStreamResolver = InnerTubeStreamResolver(httpClient = httpClient)
) {

    private val fallbackSearchClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
    }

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

        val params = when (filter) {
            RemoteSearchFilter.ALL -> null
            RemoteSearchFilter.SONGS -> SEARCH_PARAM_SONGS
            RemoteSearchFilter.ALBUMS -> SEARCH_PARAM_ALBUMS
            RemoteSearchFilter.ARTISTS -> SEARCH_PARAM_ARTISTS
            RemoteSearchFilter.PLAYLISTS -> SEARCH_PARAM_PLAYLISTS
        }

        val requestPayload = InnerTubeSearchRequest(
            context = webRemixContext(),
            query = if (continuationToken.isNullOrBlank()) trimmed else null,
            params = if (continuationToken.isNullOrBlank()) params else null,
            continuation = continuationToken
        )

        val (responseBody, parallelArtistShelf) = kotlinx.coroutines.coroutineScope {
            val mainCall = async {
                runCatching {
                    withRetry(maxAttempts = 2) {
                        postYouTubeMusic(
                            endpoint = "search",
                            bodyJson = json.encodeToString(requestPayload)
                        )
                    }
                }
            }
            val artistsCall = if (filter == RemoteSearchFilter.ALL &&
                continuationToken.isNullOrBlank() &&
                trimmed.length >= 2
            ) {
                async {
                    val artistPayload = InnerTubeSearchRequest(
                        context = webRemixContext(),
                        query = trimmed,
                        params = SEARCH_PARAM_ARTISTS,
                        continuation = null
                    )
                    runCatching {
                        val artistBody = postYouTubeMusic(
                            endpoint = "search",
                            bodyJson = json.encodeToString(artistPayload)
                        )
                        parseMusicSearchCatalog(
                            jsonText = artistBody,
                            query = trimmed,
                            filter = RemoteSearchFilter.ARTISTS
                        ).artists
                    }.getOrDefault(emptyList())
                }
            } else {
                null
            }
            mainCall.await() to (artistsCall?.await() ?: emptyList())
        }

        responseBody.onSuccess { body ->
            val parsed = parseMusicSearchCatalog(
                jsonText = body,
                query = trimmed,
                filter = filter
            )
            val mergedArtists = (parsed.artists + parallelArtistShelf)
                .distinctBy {
                    it.browseId?.takeIf(String::isNotBlank)
                        ?: com.example.data.source.ArtistSearchMatcher.normalize(it.name)
                }
            if (parsed.songs.isNotEmpty() ||
                parsed.collections.isNotEmpty() ||
                mergedArtists.isNotEmpty() ||
                !continuationToken.isNullOrBlank()
            ) {
                return@withContext parsed.copy(artists = mergedArtists)
            }
        }

        val primaryFailure = responseBody.exceptionOrNull()
        if (primaryFailure is CancellationException) throw primaryFailure

        // Resilient Piped fallback when page 1 search cannot reach YouTube Music directly
        if (continuationToken.isNullOrBlank() &&
            (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.SONGS)
        ) {
            val fallbackTracks = searchViaPipedFallback(trimmed)
            if (fallbackTracks.isNotEmpty()) {
                return@withContext CatalogSearchResult(
                    query = trimmed,
                    filter = filter,
                    songs = fallbackTracks,
                    collections = emptyList(),
                    artists = emptyList(),
                    nextPageToken = null,
                    providerId = providerId
                )
            }
        }

        if (primaryFailure != null) {
            throw mapNetworkError(primaryFailure)
        }
        CatalogSearchResult(query = trimmed, filter = filter, providerId = providerId)
    }

    suspend fun browseArtistProfile(
        browseId: String?,
        artistName: String
    ): com.example.data.model.RemoteArtistProfile = withContext(Dispatchers.IO) {
        val cleanName = com.example.data.source.ArtistSearchMatcher.cleanArtistDisplayName(artistName)
        var resolvedBrowseId = normalizeArtistBrowseId(browseId)

        if (resolvedBrowseId.isNullOrBlank() && cleanName.isNotBlank()) {
            val artistSearch = runCatching {
                searchMusic(cleanName, RemoteSearchFilter.ARTISTS, continuationToken = null)
            }.getOrNull()
            val bestRemote = artistSearch?.artists
                ?.maxByOrNull { com.example.data.source.ArtistSearchMatcher.scoreArtistMatch(cleanName, it.name) }
            if (bestRemote != null &&
                com.example.data.source.ArtistSearchMatcher.scoreArtistMatch(cleanName, bestRemote.name) >= 480
            ) {
                resolvedBrowseId = normalizeArtistBrowseId(bestRemote.browseId)
            }
        }

        if (!resolvedBrowseId.isNullOrBlank()) {
            val payload = InnerTubeBrowseRequest(
                context = webRemixContext(),
                browseId = resolvedBrowseId
            )
            val body = runCatching {
                postYouTubeMusic("browse", json.encodeToString(payload))
            }.getOrNull()
            if (!body.isNullOrBlank()) {
                val parsed = parseArtistProfile(
                    jsonText = body,
                    artistName = cleanName,
                    browseId = resolvedBrowseId
                )
                if (parsed.topSongs.isNotEmpty() || parsed.releases.isNotEmpty() || !parsed.artworkUri.isNullOrBlank()) {
                    return@withContext parsed
                }
            }
        }

        com.example.data.model.RemoteArtistProfile(
            name = cleanName.ifBlank { artistName },
            browseId = resolvedBrowseId
        )
    }

    suspend fun fetchExploreMixes(maxCollections: Int = 6): List<RecommendedPlaylist> =
        withContext(Dispatchers.IO) {
            val browseIds = listOf("FEmusic_explore", "FEmusic_home")
            val discovered = mutableListOf<RemoteMusicCollection>()

            for (browseId in browseIds) {
                val payload = InnerTubeBrowseRequest(
                    context = webRemixContext(),
                    browseId = browseId
                )
                val body = runCatching {
                    postYouTubeMusic("browse", json.encodeToString(payload))
                }.getOrNull() ?: continue

                discovered += parseExploreMixCollections(body)
                if (discovered.distinctBy { it.browseId }.size >= maxCollections) break
            }

            val unique = discovered.distinctBy { it.browseId }.take(maxCollections)
            if (unique.isEmpty()) return@withContext emptyList()

            coroutineScope {
                unique.map { collection ->
                    async {
                        val tracks = runCatching {
                            browseCollectionTracks(collection.browseId, fallbackArtwork = collection.artworkUri)
                        }.getOrDefault(emptyList())
                        if (tracks.isNotEmpty()) {
                            RecommendedPlaylist(
                                id = collection.id,
                                title = collection.title,
                                subtitle = collection.subtitle.ifBlank { collection.kind.labelEs },
                                badge = "${tracks.size} PISTAS",
                                artworkUri = collection.artworkUri
                                    ?: tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                                tracks = tracks,
                                isLocal = false
                            )
                        } else {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }

    suspend fun browseAllArtistSongs(
        artistName: String,
        browseId: String? = null,
        songsBrowseId: String? = null,
        songsBrowseParams: String? = null,
        releases: List<RemoteMusicCollection> = emptyList(),
        seedTracks: List<Track> = emptyList()
    ): List<Track> = withContext(Dispatchers.IO) {
        val cleanName = com.example.data.source.ArtistSearchMatcher.cleanArtistDisplayName(artistName)
            .ifBlank { artistName.trim() }

        var resolvedSongsBrowseId = songsBrowseId?.takeIf { it.isNotBlank() }
        var resolvedSongsParams = songsBrowseParams?.takeIf { it.isNotBlank() }
        var resolvedReleases = releases
        var resolvedProfileSongs = emptyList<Track>()

        if ((resolvedSongsBrowseId == null || resolvedReleases.isEmpty()) && !browseId.isNullOrBlank()) {
            val refreshedProfile = runCatching {
                browseArtistProfile(browseId = browseId, artistName = cleanName)
            }.getOrNull()
            if (refreshedProfile != null) {
                if (resolvedSongsBrowseId == null) {
                    resolvedSongsBrowseId = refreshedProfile.songsBrowseId
                    resolvedSongsParams = refreshedProfile.songsBrowseParams
                }
                if (resolvedReleases.isEmpty()) {
                    resolvedReleases = refreshedProfile.releases
                }
                resolvedProfileSongs = refreshedProfile.topSongs
            }
        }

        coroutineScope {
            val shelfSongsDeferred = async {
                if (!resolvedSongsBrowseId.isNullOrBlank()) {
                    runCatching {
                        browseSongsShelfPaginated(
                            browseId = resolvedSongsBrowseId,
                            params = resolvedSongsParams,
                            defaultArtist = cleanName,
                            maxPages = 12
                        )
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }

            val releaseSongsDeferred = async {
                val targetReleases = resolvedReleases.distinctBy { it.browseId }.take(16)
                val collected = mutableListOf<Track>()
                for (batch in targetReleases.chunked(4)) {
                    val batchTracks = batch.map { release ->
                        async {
                            runCatching {
                                browseCollectionTracks(
                                    rawBrowseId = release.browseId,
                                    fallbackArtwork = release.artworkUri
                                ).map { track ->
                                    if (track.artist == "YouTube Music") {
                                        track.copy(artist = cleanName)
                                    } else {
                                        track
                                    }
                                }
                            }.getOrDefault(emptyList())
                        }
                    }.awaitAll().flatten()
                    collected += batchTracks
                }
                collected
            }

            val searchSongsDeferred = async {
                if (cleanName.isBlank()) return@async emptyList()
                val collected = mutableListOf<Track>()
                var token: String? = null
                for (pageIndex in 0 until 4) {
                    val page = runCatching {
                        searchMusic(
                            query = cleanName,
                            filter = RemoteSearchFilter.SONGS,
                            continuationToken = token
                        )
                    }.getOrNull() ?: break
                    collected += page.songs.filter { track ->
                        com.example.data.source.ArtistSearchMatcher.isSameArtist(track.artist, cleanName) ||
                            com.example.data.source.ArtistSearchMatcher.scoreArtistMatch(cleanName, track.artist) >= 650
                    }
                    token = page.nextPageToken
                    if (token.isNullOrBlank()) break
                }
                collected
            }

            com.example.data.source.ArtistSearchMatcher.deduplicateArtistTracks(
                tracks = seedTracks +
                    resolvedProfileSongs +
                    shelfSongsDeferred.await() +
                    releaseSongsDeferred.await() +
                    searchSongsDeferred.await(),
                maxTracks = 300
            )
        }
    }

    private fun browseSongsShelfPaginated(
        browseId: String,
        params: String?,
        defaultArtist: String,
        maxPages: Int = 12
    ): List<Track> {
        val collected = mutableListOf<Track>()
        var nextToken: String? = null

        for (page in 0 until maxPages) {
            val payload = if (page == 0) {
                InnerTubeBrowseRequest(
                    context = webRemixContext(),
                    browseId = normalizeCollectionBrowseId(browseId),
                    params = params
                )
            } else {
                InnerTubeBrowseRequest(
                    context = webRemixContext(),
                    continuation = nextToken
                )
            }
            val body = runCatching {
                postYouTubeMusic("browse", json.encodeToString(payload))
            }.getOrNull() ?: break

            val (pageTracks, continuation) = parseBrowseTracksWithContinuation(
                jsonText = body,
                fallbackArtwork = null,
                defaultArtist = defaultArtist
            )
            if (pageTracks.isEmpty()) break
            collected += pageTracks
            nextToken = continuation
            if (nextToken.isNullOrBlank()) break
        }
        return collected.distinctBy { it.id }
    }

    suspend fun browseCollectionTracks(
        rawBrowseId: String,
        fallbackArtwork: String? = null
    ): List<Track> = withContext(Dispatchers.IO) {
        val browseId = normalizeCollectionBrowseId(rawBrowseId)
        if (browseId.isBlank()) return@withContext emptyList()

        val collected = mutableListOf<Track>()
        var nextToken: String? = null
        for (page in 0 until 8) {
            val payload = if (page == 0) {
                InnerTubeBrowseRequest(
                    context = webRemixContext(),
                    browseId = browseId
                )
            } else {
                InnerTubeBrowseRequest(
                    context = webRemixContext(),
                    continuation = nextToken
                )
            }
            val body = if (page == 0) {
                postYouTubeMusic("browse", json.encodeToString(payload))
            } else {
                runCatching {
                    postYouTubeMusic("browse", json.encodeToString(payload))
                }.getOrNull() ?: break
            }
            val (pageTracks, continuation) = parseBrowseTracksWithContinuation(
                jsonText = body,
                fallbackArtwork = fallbackArtwork,
                defaultArtist = null
            )
            collected += pageTracks
            nextToken = continuation
            if (nextToken.isNullOrBlank() || pageTracks.isEmpty()) break
        }
        collected.distinctBy { it.id }
    }

    /**
     * Delegates stream resolution to the decoupled [AudioStreamResolver].
     */
    fun resolveAudioStream(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String> = emptySet()
    ): ResolvedAudioStream = streamResolver.resolveStream(
        videoId = videoId,
        trackId = trackId,
        excludedUrls = excludedUrls
    )

    private fun postYouTubeMusic(endpoint: String, bodyJson: String): String {
        val request = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-YouTube-Client-Name", WEB_REMIX_CLIENT_ID)
            .header("X-YouTube-Client-Version", WEB_REMIX_CLIENT_VERSION)
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
            .header("Content-Type", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (response.code == 429) {
                throw RemoteSourceError.RateLimited()
            }
            if (!response.isSuccessful) {
                throw IOException("InnerTube HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            (streamResolver as? InnerTubeStreamResolver)?.cacheVisitorDataFromResponse(body)
            return body
        }
    }

    private fun searchViaPipedFallback(query: String): List<Track> {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        for (baseUrl in InnerTubeStreamResolver.PIPED_INSTANCES.take(3)) {
            for (filter in listOf("music_songs", "videos")) {
                try {
                    val request = Request.Builder()
                        .url("$baseUrl/search?q=$encoded&filter=$filter")
                        .header("User-Agent", WEB_USER_AGENT)
                        .header("Accept", "application/json")
                        .get()
                        .build()

                    fallbackSearchClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use
                        val body = response.body?.string().orEmpty()
                        val tracks = parsePipedSearchTracks(body)
                        if (tracks.isNotEmpty()) return tracks
                    }
                } catch (_: Throwable) {
                    // Try next filter / instance
                }
            }
        }
        return emptyList()
    }

    // --- Testable Delegation Wrappers for Stream Parsers ---

    private fun resolverForParsing(): InnerTubeStreamResolver =
        (streamResolver as? InnerTubeStreamResolver) ?: InnerTubeStreamResolver(httpClient, json)

    internal fun extractPlayabilityFailure(jsonText: String): String? =
        resolverForParsing().extractPlayabilityFailure(jsonText)

    internal fun parseInnerTubeAudioStream(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): ResolvedAudioStream? =
        resolverForParsing().parseInnerTubeAudioStream(jsonText, trackId, requiredUserAgent)

    internal fun parseInnerTubeAudioCandidates(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): List<ResolvedAudioStream> =
        resolverForParsing().parseInnerTubeAudioCandidates(jsonText, trackId, requiredUserAgent)

    internal fun parsePipedAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? =
        resolverForParsing().parsePipedAudioStream(jsonText, trackId)

    internal fun parseInvidiousAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? =
        resolverForParsing().parseInvidiousAudioStream(jsonText, trackId)

    internal fun parseInvidiousAudioCandidates(jsonText: String, trackId: String): List<ResolvedAudioStream> =
        resolverForParsing().parseInvidiousAudioCandidates(jsonText, trackId)

    // --- Pure kotlinx.serialization Catalog Parsers (Testable Offline) ---

    internal fun parseMusicSearchCatalog(
        jsonText: String,
        query: String,
        filter: RemoteSearchFilter
    ): CatalogSearchResult {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull()
            ?: return CatalogSearchResult(query = query, filter = filter, providerId = providerId)

        val songs = mutableListOf<Track>()
        val collections = mutableListOf<RemoteMusicCollection>()
        val artists = mutableListOf<com.example.data.model.RemoteArtistResult>()
        var nextToken: String? = null

        val shelfRenderers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicShelfRenderer", shelfRenderers)
        collectObjectsByKey(root, "musicShelfContinuation", shelfRenderers)

        for (shelf in shelfRenderers) {
            if (nextToken == null) {
                nextToken = extractNextContinuation(shelf)
            }
            val items = shelf["contents"] as? JsonArray ?: continue
            for (entry in items) {
                val itemRenderer = entry.objOrNull("musicResponsiveListItemRenderer") ?: continue
                parseResponsiveMusicItem(itemRenderer, fallbackArtwork = null)?.let { parsed ->
                    when (parsed) {
                        is ParsedMusicEntry.SongEntry -> {
                            if (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.SONGS) {
                                songs += parsed.track
                            }
                        }
                        is ParsedMusicEntry.CollectionEntry -> {
                            val matchesFilter = when (filter) {
                                RemoteSearchFilter.ALL -> true
                                RemoteSearchFilter.ALBUMS -> parsed.collection.kind == RemoteCollectionKind.ALBUM
                                RemoteSearchFilter.PLAYLISTS -> parsed.collection.kind == RemoteCollectionKind.PLAYLIST
                                RemoteSearchFilter.SONGS,
                                RemoteSearchFilter.ARTISTS -> false
                            }
                            if (matchesFilter) {
                                collections += parsed.collection
                            }
                        }
                        is ParsedMusicEntry.ArtistEntry -> {
                            if (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.ARTISTS) {
                                artists += parsed.artist
                            }
                        }
                    }
                }
            }
        }

        if (filter == RemoteSearchFilter.ALL || filter == RemoteSearchFilter.ARTISTS) {
            val cardShelves = mutableListOf<JsonObject>()
            collectObjectsByKey(root, "musicCardShelfRenderer", cardShelves)
            for (card in cardShelves) {
                parseCardShelfTopResult(card)?.let { top ->
                    when (top) {
                        is ParsedMusicEntry.SongEntry -> if (filter == RemoteSearchFilter.ALL && songs.none { it.id == top.track.id }) {
                            songs.add(0, top.track)
                        }
                        is ParsedMusicEntry.CollectionEntry -> if (filter == RemoteSearchFilter.ALL && collections.none { it.browseId == top.collection.browseId }) {
                            collections.add(0, top.collection)
                        }
                        is ParsedMusicEntry.ArtistEntry -> if (artists.none { it.browseId == top.artist.browseId && it.name.equals(top.artist.name, ignoreCase = true) }) {
                            artists.add(0, top.artist)
                        }
                    }
                }
            }
        }

        return CatalogSearchResult(
            query = query,
            filter = filter,
            songs = songs.distinctBy { it.id },
            collections = collections.distinctBy { it.browseId },
            artists = artists.distinctBy { it.browseId ?: it.name.lowercase(Locale.ROOT) },
            nextPageToken = nextToken,
            providerId = providerId
        )
    }

    internal fun parseArtistProfile(
        jsonText: String,
        artistName: String,
        browseId: String? = null
    ): com.example.data.model.RemoteArtistProfile {
        val cleanFallbackName = com.example.data.source.ArtistSearchMatcher.cleanArtistDisplayName(artistName)
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull()
            ?: return com.example.data.model.RemoteArtistProfile(name = cleanFallbackName, browseId = browseId)

        val headers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicImmersiveHeaderRenderer", headers)
        collectObjectsByKey(root, "musicVisualHeaderRenderer", headers)
        collectObjectsByKey(root, "musicDetailHeaderRenderer", headers)
        collectObjectsByKey(root, "musicResponsiveHeaderRenderer", headers)

        val headerTitle = headers.firstNotNullOfOrNull { h ->
            extractRunsText(h.objOrNull("title")).takeIf { it.isNotBlank() }
        }?.let(com.example.data.source.ArtistSearchMatcher::cleanArtistDisplayName)
            ?.ifBlank { cleanFallbackName }
            ?: cleanFallbackName

        val headerArtwork = headers.firstNotNullOfOrNull { h ->
            extractSquareThumbnailUrl(
                h.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer")
            ) ?: extractSquareThumbnailUrl(
                h.objOrNull("foregroundThumbnail")?.objOrNull("musicThumbnailRenderer")
            )
        }

        val topSongs = mutableListOf<Track>()
        val rowRenderers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicResponsiveListItemRenderer", rowRenderers)
        for (row in rowRenderers) {
            val parsed = parseResponsiveMusicItem(row, fallbackArtwork = headerArtwork, defaultAlbum = headerTitle)
            if (parsed is ParsedMusicEntry.SongEntry) {
                val track = parsed.track
                val fixedArtist = if (track.artist == "YouTube Music") headerTitle else track.artist
                topSongs += track.copy(artist = fixedArtist)
            }
        }

        val releases = mutableListOf<RemoteMusicCollection>()
        val twoRowItems = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicTwoRowItemRenderer", twoRowItems)
        for (item in twoRowItems) {
            val colBrowseId = item.objOrNull("navigationEndpoint")
                ?.objOrNull("browseEndpoint")
                ?.strOrNull("browseId")
                ?.takeIf { it.isNotBlank() }
                ?: continue
            val kind = classifyCollectionKind(colBrowseId) ?: continue
            if (kind != RemoteCollectionKind.ALBUM) continue
            val title = extractRunsText(item.objOrNull("title")).ifBlank { continue }
            val subtitle = extractRunsText(item.objOrNull("subtitle")).ifBlank { headerTitle }
            val art = extractSquareThumbnailUrl(
                item.objOrNull("thumbnailRenderer")?.objOrNull("musicThumbnailRenderer")
            )
            releases += RemoteMusicCollection(
                id = "ytm_${colBrowseId.hashCode()}",
                browseId = colBrowseId,
                title = title,
                subtitle = subtitle,
                artworkUri = art,
                kind = RemoteCollectionKind.ALBUM,
                providerId = providerId
            )
        }

        val songShelves = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicShelfRenderer", songShelves)
        var songsBrowseId: String? = null
        var songsBrowseParams: String? = null
        for (shelf in songShelves) {
            val shelfRows = shelf["contents"] as? JsonArray
            val hasSongRows = shelfRows?.any { entry ->
                val renderer = entry.objOrNull("musicResponsiveListItemRenderer") ?: return@any false
                parseResponsiveMusicItem(renderer, fallbackArtwork = headerArtwork, defaultAlbum = headerTitle) is ParsedMusicEntry.SongEntry
            } == true
            val titleText = extractRunsText(shelf.objOrNull("title")).lowercase(Locale.ROOT)
            val isSongsShelf = hasSongRows ||
                titleText.contains("cancion") ||
                titleText.contains("song")
            if (!isSongsShelf) continue

            val bottomBrowse = shelf.objOrNull("bottomEndpoint")?.objOrNull("browseEndpoint")
            val titleBrowse = shelf.objOrNull("title")?.let(::findFirstBrowseEndpoint)
            val candidate = bottomBrowse ?: titleBrowse
            val candBrowseId = candidate?.strOrNull("browseId")?.takeIf { it.isNotBlank() }
            if (candBrowseId != null && !isArtistBrowseId(candBrowseId)) {
                songsBrowseId = candBrowseId
                songsBrowseParams = candidate.strOrNull("params")?.takeIf { it.isNotBlank() }
                break
            }
        }

        val resolvedAvatar = headerArtwork
            ?: topSongs.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            ?: releases.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri

        return com.example.data.model.RemoteArtistProfile(
            name = headerTitle,
            browseId = browseId,
            artworkUri = resolvedAvatar,
            bannerUri = headerArtwork ?: resolvedAvatar,
            topSongs = topSongs.distinctBy { it.id }.take(50),
            releases = releases.distinctBy { it.browseId }.take(30),
            songsBrowseId = songsBrowseId,
            songsBrowseParams = songsBrowseParams
        )
    }

    internal fun parseExploreMixCollections(jsonText: String): List<RemoteMusicCollection> {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull() ?: return emptyList()
        val twoRowItems = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicTwoRowItemRenderer", twoRowItems)

        val result = mutableListOf<RemoteMusicCollection>()
        for (item in twoRowItems) {
            val browseId = item.objOrNull("navigationEndpoint")
                ?.objOrNull("browseEndpoint")
                ?.strOrNull("browseId")
                ?.takeIf { it.isNotBlank() }
                ?: continue

            val kind = classifyCollectionKind(browseId) ?: continue
            val title = extractRunsText(item.objOrNull("title")).ifBlank { continue }
            val subtitle = extractRunsText(item.objOrNull("subtitle"))
            val artwork = extractSquareThumbnailUrl(
                item.objOrNull("thumbnailRenderer")?.objOrNull("musicThumbnailRenderer")
            )

            result += RemoteMusicCollection(
                id = "ytm_${browseId.hashCode()}",
                browseId = browseId,
                title = title,
                subtitle = subtitle.ifBlank { kind.labelEs },
                artworkUri = artwork,
                kind = kind,
                providerId = providerId
            )
        }
        return result.distinctBy { it.browseId }
    }

    internal fun parseBrowseCollectionTracks(
        jsonText: String,
        fallbackArtwork: String? = null
    ): List<Track> = parseBrowseTracksWithContinuation(
        jsonText = jsonText,
        fallbackArtwork = fallbackArtwork,
        defaultArtist = null
    ).first

    internal fun parseBrowseTracksWithContinuation(
        jsonText: String,
        fallbackArtwork: String? = null,
        defaultArtist: String? = null
    ): Pair<List<Track>, String?> {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull()
            ?: return emptyList<Track>() to null

        val headerThumbs = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicThumbnailRenderer", headerThumbs)
        val albumCover = headerThumbs.firstNotNullOfOrNull { extractSquareThumbnailUrl(it) }
            ?: fallbackArtwork

        val albumTitle = run {
            val headers = mutableListOf<JsonObject>()
            collectObjectsByKey(root, "musicDetailHeaderRenderer", headers)
            collectObjectsByKey(root, "musicResponsiveHeaderRenderer", headers)
            headers.firstNotNullOfOrNull { h -> extractRunsText(h.objOrNull("title")).takeIf { it.isNotBlank() } }
                ?: "YouTube Music"
        }

        val itemRenderers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicResponsiveListItemRenderer", itemRenderers)

        val tracks = mutableListOf<Track>()
        for (row in itemRenderers) {
            val parsed = parseResponsiveMusicItem(row, fallbackArtwork = albumCover, defaultAlbum = albumTitle)
            if (parsed is ParsedMusicEntry.SongEntry) {
                val track = parsed.track
                val finalArtist = if (!defaultArtist.isNullOrBlank() && track.artist == "YouTube Music") {
                    defaultArtist
                } else {
                    track.artist
                }
                tracks += track.copy(artist = finalArtist)
            }
        }

        val shelfContainers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicPlaylistShelfRenderer", shelfContainers)
        collectObjectsByKey(root, "musicPlaylistShelfContinuation", shelfContainers)
        collectObjectsByKey(root, "musicShelfRenderer", shelfContainers)
        collectObjectsByKey(root, "musicShelfContinuation", shelfContainers)
        collectObjectsByKey(root, "sectionListContinuation", shelfContainers)
        val nextToken = shelfContainers.firstNotNullOfOrNull(::extractNextContinuation)

        return tracks.distinctBy { it.id } to nextToken
    }

    internal fun parsePipedSearchTracks(jsonText: String): List<Track> {
        val decoded = runCatching {
            json.decodeFromString<PipedSearchResponse>(jsonText)
        }.getOrNull() ?: return emptyList()

        return decoded.items.mapNotNull { item ->
            val rawUrl = item.url.orEmpty()
            if (rawUrl.isBlank() || item.duration <= 0L) return@mapNotNull null

            val videoId = extractVideoId(
                if (rawUrl.startsWith("/")) "https://www.youtube.com$rawUrl" else rawUrl
            )
            val title = item.title.orEmpty().ifBlank { "Untitled Audio" }
            val artist = item.uploaderName.orEmpty().ifBlank { "YouTube Music" }
            val thumb = item.thumbnail?.takeIf { it.isNotBlank() }?.let(::upgradeSquareArtworkUrl)

            Track(
                id = "yt_$videoId",
                title = title,
                artist = artist,
                album = "YouTube Music",
                durationMs = item.duration * 1000L,
                uri = "$VIXY_YT_SCHEME://$videoId",
                artworkUri = thumb,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "OPUS/M4A",
                bitrateKbps = 128,
                sampleRateHz = 44100,
                providerId = providerId,
                isCachedOffline = false
            )
        }
    }

    private sealed interface ParsedMusicEntry {
        data class SongEntry(val track: Track) : ParsedMusicEntry
        data class CollectionEntry(val collection: RemoteMusicCollection) : ParsedMusicEntry
        data class ArtistEntry(val artist: com.example.data.model.RemoteArtistResult) : ParsedMusicEntry
    }

    private fun parseCardShelfTopResult(card: JsonObject): ParsedMusicEntry? {
        val title = extractRunsText(card.objOrNull("title")).ifBlank { return null }
        val subtitle = extractRunsText(card.objOrNull("subtitle"))
        val artwork = extractSquareThumbnailUrl(
            card.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer")
        )
        val onTap = card.objOrNull("onTap")
        val watchVideoId = onTap?.objOrNull("watchEndpoint")?.strOrNull("videoId")
        if (!watchVideoId.isNullOrBlank()) {
            val resolvedArtwork = artwork ?: "https://i.ytimg.com/vi/$watchVideoId/hqdefault.jpg"
            val parts = splitBulletParts(subtitle)
            val artist = parts.firstOrNull { !isDurationToken(it) && !isMediaTypeLabel(it) }
                ?: "YouTube Music"
            val durationMs = parts.firstNotNullOfOrNull(::parseDurationMs) ?: 180_000L
            return ParsedMusicEntry.SongEntry(
                Track(
                    id = "yt_$watchVideoId",
                    title = title,
                    artist = artist,
                    album = "YouTube Music",
                    durationMs = durationMs,
                    uri = "$VIXY_YT_SCHEME://$watchVideoId",
                    artworkUri = resolvedArtwork,
                    sourceType = AudioSourceType.REMOTE_FREE,
                    codec = "OPUS/M4A",
                    bitrateKbps = 128,
                    sampleRateHz = 44100,
                    providerId = providerId,
                    isCachedOffline = false
                )
            )
        }

        val browseId = onTap?.objOrNull("browseEndpoint")?.strOrNull("browseId")
        if (!browseId.isNullOrBlank() && isArtistBrowseId(browseId)) {
            return ParsedMusicEntry.ArtistEntry(
                com.example.data.model.RemoteArtistResult(
                    id = "ytm_art_${browseId.hashCode()}",
                    browseId = normalizeArtistBrowseId(browseId),
                    name = com.example.data.source.ArtistSearchMatcher.cleanArtistDisplayName(title),
                    subtitle = subtitle.ifBlank { "Artista" },
                    artworkUri = artwork,
                    providerId = providerId
                )
            )
        }
        val kind = browseId?.let(::classifyCollectionKind)
        if (!browseId.isNullOrBlank() && kind != null) {
            return ParsedMusicEntry.CollectionEntry(
                RemoteMusicCollection(
                    id = "ytm_${browseId.hashCode()}",
                    browseId = browseId,
                    title = title,
                    subtitle = subtitle.ifBlank { kind.labelEs },
                    artworkUri = artwork,
                    kind = kind,
                    providerId = providerId
                )
            )
        }
        return null
    }

    private fun parseResponsiveMusicItem(
        row: JsonObject,
        fallbackArtwork: String?,
        defaultAlbum: String = "YouTube Music"
    ): ParsedMusicEntry? {
        val flexColumns = row["flexColumns"] as? JsonArray ?: return null
        val titleObj = flexColumns.getOrNull(0)
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
        val title = extractRunsText(titleObj).ifBlank { return null }

        val subObj = flexColumns.getOrNull(1)
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
        val subtitleRuns = extractRunsList(subObj)
        val subtitleFull = subtitleRuns.joinToString("")

        val artwork = extractSquareThumbnailUrl(
            row.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer")
        ) ?: fallbackArtwork

        val videoId = row.objOrNull("playlistItemData")?.strOrNull("videoId")
            ?: titleObj?.let(::findFirstWatchVideoId)
            ?: row.objOrNull("navigationEndpoint")?.objOrNull("watchEndpoint")?.strOrNull("videoId")
            ?: findOverlayWatchVideoId(row)

        if (!videoId.isNullOrBlank()) {
            val resolvedArtwork = artwork ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            val parts = splitBulletParts(subtitleFull)
            val durationMs = parts.firstNotNullOfOrNull(::parseDurationMs)
                ?: extractDurationFromFixedColumns(row)
                ?: 180_000L
            val cleanTokens = parts.filterNot { isDurationToken(it) || isMediaTypeLabel(it) }
            val artist = cleanTokens.getOrNull(0).orEmpty().ifBlank { "YouTube Music" }
            val album = cleanTokens.getOrNull(1).orEmpty().ifBlank { defaultAlbum }

            return ParsedMusicEntry.SongEntry(
                Track(
                    id = "yt_$videoId",
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    uri = "$VIXY_YT_SCHEME://$videoId",
                    artworkUri = resolvedArtwork,
                    sourceType = AudioSourceType.REMOTE_FREE,
                    codec = "OPUS/M4A",
                    bitrateKbps = 128,
                    sampleRateHz = 44100,
                    providerId = providerId,
                    isCachedOffline = false
                )
            )
        }

        val browseId = row.objOrNull("navigationEndpoint")
            ?.objOrNull("browseEndpoint")
            ?.strOrNull("browseId")
            ?: return null
        if (isArtistBrowseId(browseId)) {
            return ParsedMusicEntry.ArtistEntry(
                com.example.data.model.RemoteArtistResult(
                    id = "ytm_art_${browseId.hashCode()}",
                    browseId = normalizeArtistBrowseId(browseId),
                    name = com.example.data.source.ArtistSearchMatcher.cleanArtistDisplayName(title),
                    subtitle = subtitleFull.ifBlank { "Artista" },
                    artworkUri = artwork,
                    providerId = providerId
                )
            )
        }
        val kind = classifyCollectionKind(browseId) ?: return null

        return ParsedMusicEntry.CollectionEntry(
            RemoteMusicCollection(
                id = "ytm_${browseId.hashCode()}",
                browseId = browseId,
                title = title,
                subtitle = subtitleFull.ifBlank { kind.labelEs },
                artworkUri = artwork,
                kind = kind,
                providerId = providerId
            )
        )
    }

    private fun extractNextContinuation(shelf: JsonObject): String? {
        val continuations = shelf["continuations"] as? JsonArray ?: return null
        return continuations.firstNotNullOfOrNull { elem ->
            elem.objOrNull("nextContinuationData")?.strOrNull("continuation")
        }
    }

    private fun extractSquareThumbnailUrl(renderer: JsonObject?): String? {
        val thumbs = renderer
            ?.objOrNull("thumbnail")
            ?.get("thumbnails") as? JsonArray ?: return null
        val raw = thumbs.mapNotNull { it as? JsonObject }
            .maxByOrNull { obj -> obj["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0 }
            ?.strOrNull("url")
            ?: return null
        return upgradeSquareArtworkUrl(raw)
    }

    private fun findFirstWatchVideoId(textObj: JsonObject): String? {
        val runs = textObj["runs"] as? JsonArray ?: return null
        for (run in runs) {
            val id = (run as? JsonObject)
                ?.objOrNull("navigationEndpoint")
                ?.objOrNull("watchEndpoint")
                ?.strOrNull("videoId")
            if (!id.isNullOrBlank()) return id
        }
        return null
    }

    private fun findFirstBrowseEndpoint(textObj: JsonObject): JsonObject? {
        val runs = textObj["runs"] as? JsonArray ?: return null
        for (run in runs) {
            val ep = (run as? JsonObject)
                ?.objOrNull("navigationEndpoint")
                ?.objOrNull("browseEndpoint")
            if (ep != null && !ep.strOrNull("browseId").isNullOrBlank()) {
                return ep
            }
        }
        return null
    }

    private fun findOverlayWatchVideoId(row: JsonObject): String? {
        val playButton = row.objOrNull("overlay")
            ?.objOrNull("musicItemThumbnailOverlayRenderer")
            ?.objOrNull("content")
            ?.objOrNull("musicPlayButtonRenderer")
        return playButton?.objOrNull("playNavigationEndpoint")
            ?.objOrNull("watchEndpoint")
            ?.strOrNull("videoId")
    }

    private fun extractDurationFromFixedColumns(row: JsonObject): Long? {
        val fixed = row["fixedColumns"] as? JsonArray ?: return null
        for (col in fixed) {
            val text = extractRunsText(
                col.objOrNull("musicResponsiveListItemFixedColumnRenderer")?.objOrNull("text")
            )
            val parsed = parseDurationMs(text)
            if (parsed != null) return parsed
        }
        return null
    }

    private fun collectObjectsByKey(
        element: JsonElement,
        targetKey: String,
        results: MutableList<JsonObject>
    ) {
        when (element) {
            is JsonObject -> {
                for ((key, value) in element) {
                    if (key == targetKey && value is JsonObject) {
                        results += value
                    }
                    collectObjectsByKey(value, targetKey, results)
                }
            }
            is JsonArray -> {
                for (child in element) {
                    collectObjectsByKey(child, targetKey, results)
                }
            }
            else -> Unit
        }
    }

    private fun extractRunsList(textObj: JsonObject?): List<String> {
        val runs = textObj?.get("runs") as? JsonArray ?: return emptyList()
        return runs.mapNotNull { (it as? JsonObject)?.strOrNull("text") }
    }

    private fun extractRunsText(textObj: JsonObject?): String =
        extractRunsList(textObj).joinToString("").trim()

    private fun splitBulletParts(subtitle: String): List<String> =
        subtitle.split("•", "·")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    private fun isDurationToken(token: String): Boolean = parseDurationMs(token) != null

    private fun isMediaTypeLabel(token: String): Boolean {
        val normalized = token.lowercase(Locale.ROOT)
        return normalized in setOf(
            "song", "canción", "video", "vídeo", "album", "álbum",
            "ep", "single", "sencillo", "playlist", "lista", "artist", "artista"
        )
    }

    private fun isArtistBrowseId(browseId: String): Boolean =
        browseId.startsWith("UC") || browseId.startsWith("MPLAUC")

    private fun normalizeArtistBrowseId(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("MPLA")) trimmed.removePrefix("MPLA") else trimmed
    }

    private fun classifyCollectionKind(browseId: String): RemoteCollectionKind? {
        return when {
            browseId.startsWith("MPREb_") || browseId.startsWith("OLAK5uy_") ->
                RemoteCollectionKind.ALBUM
            browseId.startsWith("VL") || browseId.startsWith("PL") ||
                browseId.startsWith("RDCLAK") ->
                RemoteCollectionKind.PLAYLIST
            else -> null
        }
    }

    private fun normalizeCollectionBrowseId(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("VL") || trimmed.startsWith("MPREb_") -> trimmed
            trimmed.startsWith("PL") || trimmed.startsWith("RD") || trimmed.startsWith("OL") ->
                "VL$trimmed"
            else -> trimmed
        }
    }

    private fun parseDurationMs(raw: String): Long? {
        val trimmed = raw.trim()
        if (!trimmed.matches(Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$"))) return null
        val segments = trimmed.split(':').mapNotNull { it.toLongOrNull() }
        val seconds = when (segments.size) {
            2 -> segments[0] * 60L + segments[1]
            3 -> segments[0] * 3600L + segments[1] * 60L + segments[2]
            else -> return null
        }
        return (seconds * 1000L).takeIf { it > 0L }
    }

    private fun webRemixContext(): InnerTubeContextDto = InnerTubeContextDto(
        client = InnerTubeClientDto(
            clientName = WEB_REMIX_CLIENT_NAME,
            clientVersion = WEB_REMIX_CLIENT_VERSION,
            hl = "es",
            gl = "ES"
        )
    )

    private suspend fun <T> withRetry(
        maxAttempts: Int,
        initialDelayMs: Long = 300L,
        block: suspend () -> T
    ): T {
        var attempt = 0
        var delayMs = initialDelayMs
        while (true) {
            try {
                return block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: IOException) {
                attempt++
                if (attempt >= maxAttempts) throw e
                delay(delayMs)
                delayMs *= 2
            }
        }
    }

    private fun mapNetworkError(throwable: Throwable): RemoteSourceError = when (throwable) {
        is RemoteSourceError -> throwable
        is IOException -> RemoteSourceError.NetworkUnavailable(throwable)
        else -> RemoteSourceError.ExtractionChanged(throwable)
    }

    private fun JsonElement.objOrNull(key: String): JsonObject? =
        (this as? JsonObject)?.get(key) as? JsonObject

    private fun JsonObject.strOrNull(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    companion object {
        const val DEFAULT_PROVIDER_ID = "youtube_opensource"
        const val VIXY_YT_SCHEME = "vixy-yt"

        private const val WEB_REMIX_CLIENT_ID = "67"
        private const val WEB_REMIX_CLIENT_NAME = "WEB_REMIX"
        private const val WEB_REMIX_CLIENT_VERSION = "1.20250310.01.00"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

        private const val SEARCH_PARAM_SONGS = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"
        private const val SEARCH_PARAM_ALBUMS = "EgWKAQIYAWoKEAMQBBAJEAoQBQ%3D%3D"
        private const val SEARCH_PARAM_ARTISTS = "EgWKAQIgAWoKEAMQBBAJEAoQBQ%3D%3D"
        private const val SEARCH_PARAM_PLAYLISTS = "EgWKAQIoAWoKEAMQBBAJEAoQBQ%3D%3D"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun upgradeSquareArtworkUrl(rawUrl: String): String {
            if (rawUrl.contains("googleusercontent.com") || rawUrl.contains("ggpht.com")) {
                val replacedWh = rawUrl.replace(Regex("=w\\d+-h\\d+[^&?]*"), "=w544-h544-l90-rj")
                if (replacedWh != rawUrl) return replacedWh
                val replacedSize = rawUrl.replace(Regex("=s\\d+[^&?]*"), "=s544-c")
                if (replacedSize != rawUrl) return replacedSize
                return "$rawUrl=w544-h544-l90-rj"
            }
            if (rawUrl.contains("i.ytimg.com/vi/")) {
                return rawUrl.replace(Regex("/(default|mqdefault)\\.jpg"), "/hqdefault.jpg")
            }
            return rawUrl
        }

        fun extractVideoId(uriOrUrl: String): String {
            if (uriOrUrl.startsWith("$VIXY_YT_SCHEME://")) {
                return uriOrUrl.removePrefix("$VIXY_YT_SCHEME://")
            }
            val parsed = runCatching { URI(uriOrUrl) }.getOrNull()
            val query = parsed?.rawQuery.orEmpty()
            if (query.isNotBlank()) {
                val vParam = query.split('&')
                    .firstOrNull { it.startsWith("v=") }
                    ?.removePrefix("v=")
                    ?.takeIf { it.isNotBlank() }
                if (vParam != null) return vParam
            }
            val lastSegment = parsed?.path
                ?.trimEnd('/')
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotBlank() && it != "watch" }
            if (lastSegment != null) return lastSegment
            return uriOrUrl.hashCode().toString()
        }
    }
}
