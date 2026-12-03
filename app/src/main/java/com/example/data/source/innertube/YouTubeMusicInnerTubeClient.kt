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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
 * Minimalist, pure-Kotlin InnerTube (YouTube Music) client powered by OkHttp + kotlinx.serialization.
 *
 * Zero JavaScript engines (no Rhino/QuickJS) and zero JNI native libraries.
 * Supports:
 * - Music catalog search (songs, albums, playlists) with square 544x544 cover art.
 * - Home "Explorar" mixes & recommended playlists via `/youtubei/v1/browse` (`FEmusic_explore`).
 * - Collection tracklist expansion for albums & playlists.
 * - Direct audio-only stream resolution (Opus / M4A) with HTTP byte-range verification.
 */
class YouTubeMusicInnerTubeClient(
    private val httpClient: OkHttpClient = defaultClient(),
    private val providerId: String = DEFAULT_PROVIDER_ID
) {

    data class InnerTubePlayerProfile(
        val clientId: String,
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val androidSdkVersion: Int? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val embedUrl: String? = null
    )

    private val probeClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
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
            RemoteSearchFilter.PLAYLISTS -> SEARCH_PARAM_PLAYLISTS
        }

        val requestPayload = InnerTubeSearchRequest(
            context = webRemixContext(),
            query = if (continuationToken.isNullOrBlank()) trimmed else null,
            params = if (continuationToken.isNullOrBlank()) params else null,
            continuation = continuationToken
        )

        val responseBody = runCatching {
            withRetry(maxAttempts = 2) {
                postYouTubeMusic(
                    endpoint = "search",
                    bodyJson = json.encodeToString(requestPayload)
                )
            }
        }

        responseBody.onSuccess { body ->
            val parsed = parseMusicSearchCatalog(
                jsonText = body,
                query = trimmed,
                filter = filter
            )
            if (parsed.songs.isNotEmpty() || parsed.collections.isNotEmpty() || !continuationToken.isNullOrBlank()) {
                return@withContext parsed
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

    suspend fun browseCollectionTracks(
        rawBrowseId: String,
        fallbackArtwork: String? = null
    ): List<Track> = withContext(Dispatchers.IO) {
        val browseId = normalizeCollectionBrowseId(rawBrowseId)
        if (browseId.isBlank()) return@withContext emptyList()

        val payload = InnerTubeBrowseRequest(
            context = webRemixContext(),
            browseId = browseId
        )
        val body = postYouTubeMusic("browse", json.encodeToString(payload))
        parseBrowseCollectionTracks(
            jsonText = body,
            fallbackArtwork = fallbackArtwork
        )
    }

    fun resolveAudioStream(videoId: String, trackId: String): ResolvedAudioStream {
        var lastError: Throwable? = null

        // Layer 1: Pure-Kotlin direct InnerTube player clients (no JS signature cipher needed)
        for (client in PLAYER_CLIENTS) {
            try {
                val resolved = resolveViaInnerTubePlayer(videoId, trackId, client)
                if (resolved != null && verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                    return resolved
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        // Layer 2: Open-source Piped instances
        for (baseUrl in PIPED_INSTANCES) {
            try {
                val resolved = resolveViaPiped(baseUrl, videoId, trackId)
                if (resolved != null && verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                    return resolved
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        // Layer 3: Open-source Invidious instances (direct + &local=true proxy fallback)
        for (baseUrl in INVIDIOUS_INSTANCES) {
            try {
                val resolved = resolveViaInvidious(baseUrl, videoId, trackId)
                if (resolved != null) {
                    if (verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                        return resolved
                    }
                    val proxied = buildInvidiousLocalProxyStream(baseUrl, videoId, trackId, resolved)
                    if (proxied != null && verifyStreamReachable(proxied.streamUrl, null)) {
                        return proxied
                    }
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw (lastError ?: RemoteSourceError.NoPlayableStream())
    }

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
            return response.body?.string().orEmpty()
        }
    }

    private fun resolveViaInnerTubePlayer(
        videoId: String,
        trackId: String,
        client: InnerTubePlayerProfile
    ): ResolvedAudioStream? {
        val requestDto = InnerTubePlayerRequest(
            context = InnerTubeContextDto(
                client = InnerTubeClientDto(
                    clientName = client.clientName,
                    clientVersion = client.clientVersion,
                    androidSdkVersion = client.androidSdkVersion,
                    deviceMake = client.deviceMake,
                    deviceModel = client.deviceModel,
                    osName = client.osName,
                    osVersion = client.osVersion
                ),
                thirdParty = client.embedUrl?.let { InnerTubeThirdPartyDto(it) }
            ),
            videoId = videoId
        )

        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", client.userAgent)
            .header("X-YouTube-Client-Name", client.clientId)
            .header("X-YouTube-Client-Version", client.clientVersion)
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
            .post(json.encodeToString(requestDto).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            return parseInnerTubeAudioStream(
                jsonText = body,
                trackId = trackId,
                requiredUserAgent = client.userAgent
            )
        }
    }

    private fun resolveViaPiped(
        baseUrl: String,
        videoId: String,
        trackId: String
    ): ResolvedAudioStream? {
        val request = Request.Builder()
            .url("$baseUrl/streams/$videoId")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            return parsePipedAudioStream(body, trackId)
        }
    }

    private fun resolveViaInvidious(
        baseUrl: String,
        videoId: String,
        trackId: String
    ): ResolvedAudioStream? {
        val request = Request.Builder()
            .url("$baseUrl/api/v1/videos/$videoId?fields=adaptiveFormats,formatStreams")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            return parseInvidiousAudioStream(body, trackId)
        }
    }

    private fun buildInvidiousLocalProxyStream(
        baseUrl: String,
        videoId: String,
        trackId: String,
        original: ResolvedAudioStream
    ): ResolvedAudioStream? {
        val parsed = runCatching { URI(original.streamUrl) }.getOrNull()
        val itag = parsed?.rawQuery
            ?.split('&')
            ?.firstOrNull { it.startsWith("itag=") }
            ?.removePrefix("itag=")
            ?.takeIf { it.isNotBlank() }
            ?: "140"
        return original.copy(
            trackId = trackId,
            streamUrl = "$baseUrl/latest_version?id=$videoId&itag=$itag&local=true",
            requiredUserAgent = null
        )
    }

    private fun searchViaPipedFallback(query: String): List<Track> {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        for (baseUrl in PIPED_INSTANCES) {
            for (filter in listOf("music_songs", "videos")) {
                try {
                    val request = Request.Builder()
                        .url("$baseUrl/search?q=$encoded&filter=$filter")
                        .header("User-Agent", WEB_USER_AGENT)
                        .header("Accept", "application/json")
                        .get()
                        .build()

                    httpClient.newCall(request).execute().use { response ->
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

    private fun verifyStreamReachable(url: String, userAgent: String?): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return false
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent ?: WEB_USER_AGENT)
                .header("Range", "bytes=0-511")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty()
                val okStatus = resp.code in 200..299 || resp.code == 206
                val notHtml = !contentType.contains("text/html", ignoreCase = true)
                okStatus && notHtml
            }
        }.getOrDefault(false)
    }

    // --- Pure kotlinx.serialization Parsers (Testable Offline) ---

    internal fun parseMusicSearchCatalog(
        jsonText: String,
        query: String,
        filter: RemoteSearchFilter
    ): CatalogSearchResult {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull()
            ?: return CatalogSearchResult(query = query, filter = filter, providerId = providerId)

        val songs = mutableListOf<Track>()
        val collections = mutableListOf<RemoteMusicCollection>()
        var nextToken: String? = null

        val shelfRenderers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicShelfRenderer", shelfRenderers)
        collectObjectsByKey(root, "musicResponsiveListItemRenderer", mutableListOf()).also { _ ->
            // Also inspect continuation shelves if paginated
            collectObjectsByKey(root, "musicShelfContinuation", shelfRenderers)
        }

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
                                RemoteSearchFilter.SONGS -> false
                            }
                            if (matchesFilter) {
                                collections += parsed.collection
                            }
                        }
                    }
                }
            }
        }

        // Also include Top Result card if present on initial search
        if (filter == RemoteSearchFilter.ALL) {
            val cardShelves = mutableListOf<JsonObject>()
            collectObjectsByKey(root, "musicCardShelfRenderer", cardShelves)
            for (card in cardShelves) {
                parseCardShelfTopResult(card)?.let { top ->
                    when (top) {
                        is ParsedMusicEntry.SongEntry -> if (songs.none { it.id == top.track.id }) {
                            songs.add(0, top.track)
                        }
                        is ParsedMusicEntry.CollectionEntry -> if (collections.none { it.browseId == top.collection.browseId }) {
                            collections.add(0, top.collection)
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
            nextPageToken = nextToken,
            providerId = providerId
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
    ): List<Track> {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull() ?: return emptyList()

        // Try extracting collection-level cover art (important for Albums whose tracks omit per-row thumbnails)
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
                tracks += parsed.track
            }
        }
        return tracks.distinctBy { it.id }
    }

    internal fun parseInnerTubeAudioStream(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): ResolvedAudioStream? {
        val decoded = runCatching {
            json.decodeFromString<InnerTubePlayerResponse>(jsonText)
        }.getOrNull() ?: return null

        val status = decoded.playabilityStatus?.status.orEmpty()
        if (status.isNotEmpty() && !status.equals("OK", ignoreCase = true)) {
            return null
        }

        val streamingData = decoded.streamingData ?: return null
        val allFormats = streamingData.adaptiveFormats + streamingData.formats

        val audioFormats = allFormats.filter { fmt ->
            val mime = fmt.mimeType.orEmpty()
            val url = fmt.url.orEmpty()
            mime.startsWith("audio/", ignoreCase = true) && url.startsWith("http", ignoreCase = true)
        }.ifEmpty {
            allFormats.filter { fmt ->
                val mime = fmt.mimeType.orEmpty()
                val url = fmt.url.orEmpty()
                mime.startsWith("video/mp4", ignoreCase = true) && url.startsWith("http", ignoreCase = true)
            }
        }
        if (audioFormats.isEmpty()) return null

        val best = audioFormats.maxByOrNull { fmt ->
            val mime = fmt.mimeType.orEmpty()
            val bps = fmt.bitrate?.takeIf { it > 0L } ?: fmt.averageBitrate ?: 128_000L
            scoreAudioCandidate(mimeType = mime, bitrateKbps = (bps / 1000L).toInt())
        } ?: return null

        val url = best.url ?: return null
        val mime = best.mimeType.orEmpty()
        val bps = best.bitrate?.takeIf { it > 0L } ?: best.averageBitrate ?: 128_000L
        val sampleRate = best.audioSampleRate?.toIntOrNull()?.takeIf { it > 0 } ?: 44100

        return ResolvedAudioStream(
            trackId = trackId,
            streamUrl = url,
            codec = codecFromMime(mime),
            bitrateKbps = (bps / 1000L).toInt().coerceAtLeast(48),
            sampleRateHz = sampleRate,
            requiredUserAgent = requiredUserAgent
        )
    }

    internal fun parsePipedAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? {
        val decoded = runCatching {
            json.decodeFromString<PipedStreamResponse>(jsonText)
        }.getOrNull() ?: return null

        val valid = decoded.audioStreams.filter { stream ->
            val url = stream.url.orEmpty()
            url.startsWith("http", ignoreCase = true) && !stream.videoOnly
        }
        if (valid.isEmpty()) return null

        val best = valid.maxByOrNull { stream ->
            val mime = stream.mimeType.orEmpty().ifBlank { stream.format.orEmpty() }
            val raw = stream.bitrate ?: 128_000L
            val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()
            scoreAudioCandidate(mimeType = mime, bitrateKbps = kbps)
        } ?: return null

        val url = best.url ?: return null
        val mime = best.mimeType.orEmpty().ifBlank { best.codec.orEmpty() }
        val raw = best.bitrate ?: 128_000L
        val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()

        return ResolvedAudioStream(
            trackId = trackId,
            streamUrl = url,
            codec = codecFromMime(mime),
            bitrateKbps = kbps.coerceAtLeast(48),
            sampleRateHz = 44100,
            requiredUserAgent = null
        )
    }

    internal fun parseInvidiousAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? {
        val decoded = runCatching {
            json.decodeFromString<InvidiousVideoResponse>(jsonText)
        }.getOrNull() ?: return null

        val valid = decoded.adaptiveFormats.filter { fmt ->
            val type = fmt.type.orEmpty()
            val url = fmt.url.orEmpty()
            type.startsWith("audio/", ignoreCase = true) && url.startsWith("http", ignoreCase = true)
        }
        if (valid.isEmpty()) return null

        val best = valid.maxByOrNull { fmt ->
            val raw = fmt.bitrate?.toLongOrNull() ?: 128_000L
            val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()
            scoreAudioCandidate(mimeType = fmt.type.orEmpty(), bitrateKbps = kbps)
        } ?: return null

        val url = best.url ?: return null
        val type = best.type.orEmpty()
        val raw = best.bitrate?.toLongOrNull() ?: 128_000L
        val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()

        return ResolvedAudioStream(
            trackId = trackId,
            streamUrl = url,
            codec = codecFromMime(type),
            bitrateKbps = kbps.coerceAtLeast(48),
            sampleRateHz = 44100,
            requiredUserAgent = null
        )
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

    // --- InnerTube JSON Traversal Helpers ---

    private sealed interface ParsedMusicEntry {
        data class SongEntry(val track: Track) : ParsedMusicEntry
        data class CollectionEntry(val collection: RemoteMusicCollection) : ParsedMusicEntry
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
                    artworkUri = artwork,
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
                    artworkUri = artwork,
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

    private fun scoreAudioCandidate(mimeType: String, bitrateKbps: Int): Int {
        // Prioritizes Opus & M4A audio-only streams cleanly for Media3 SimpleCache
        var score = when {
            mimeType.contains("opus", ignoreCase = true) ||
                mimeType.contains("audio/webm", ignoreCase = true) -> 2_100
            mimeType.contains("audio/mp4", ignoreCase = true) ||
                mimeType.contains("m4a", ignoreCase = true) -> 2_000
            mimeType.startsWith("audio/", ignoreCase = true) -> 1_200
            else -> 200
        }
        score += when {
            bitrateKbps in 120..192 -> 600
            bitrateKbps in 96..119 -> 450
            bitrateKbps in 193..320 -> 400
            bitrateKbps in 48..95 -> 200
            else -> 50
        }
        return score
    }

    private fun codecFromMime(mimeType: String): String {
        return when {
            mimeType.contains("opus", ignoreCase = true) -> "OPUS"
            mimeType.contains("mp4", ignoreCase = true) ||
                mimeType.contains("m4a", ignoreCase = true) -> "M4A"
            mimeType.contains("webm", ignoreCase = true) -> "WEBM"
            else -> "AAC"
        }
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

        // InnerTube search filter params (YouTube Music proto-encoded search tabs)
        private const val SEARCH_PARAM_SONGS = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"
        private const val SEARCH_PARAM_ALBUMS = "EgWKAQIYAWoKEAMQBBAJEAoQBQ%3D%3D"
        private const val SEARCH_PARAM_PLAYLISTS = "EgWKAQIoAWoKEAMQBBAJEAoQBQ%3D%3D"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val PLAYER_CLIENTS = listOf(
            InnerTubePlayerProfile(
                clientId = "28",
                clientName = "ANDROID_VR",
                clientVersion = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1) gzip",
                androidSdkVersion = 32,
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12"
            ),
            InnerTubePlayerProfile(
                clientId = "5",
                clientName = "IOS",
                clientVersion = "20.10.4",
                userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82"
            ),
            InnerTubePlayerProfile(
                clientId = "85",
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                embedUrl = "https://www.youtube.com/"
            ),
            InnerTubePlayerProfile(
                clientId = "30",
                clientName = "ANDROID_TESTSUITE",
                clientVersion = "1.9",
                userAgent = "com.google.android.youtube/1.9 (Linux; U; Android 13; en_US) gzip",
                androidSdkVersion = 33,
                osName = "Android",
                osVersion = "13"
            )
        )

        private val PIPED_INSTANCES = listOf(
            "https://api.piped.private.coffee",
            "https://pipedapi.kavin.rocks",
            "https://pipedapi.adminforge.de",
            "https://pipedapi.leptons.xyz",
            "https://pipedapi.nosebs.ru"
        )

        private val INVIDIOUS_INSTANCES = listOf(
            "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de",
            "https://inv.tux.pizza",
            "https://yewtu.be"
        )

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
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
