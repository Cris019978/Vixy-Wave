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
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Minimalist, pure-Kotlin InnerTube (YouTube Music) client powered by OkHttp + kotlinx.serialization.
 *
 * Zero JavaScript engines (no Rhino/QuickJS) and zero JNI native libraries.
 * Supports:
 * - Music catalog search (songs, albums, playlists) with square 544x544 cover art.
 * - Home "Explorar" mixes & recommended playlists via `/youtubei/v1/browse` (`FEmusic_explore`).
 * - Collection tracklist expansion for albums & playlists.
 * - Direct audio-only stream resolution (Opus / M4A / MP4 fallback) with parallel hedging and verification.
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
        val playerHost: String = "https://www.youtube.com",
        val isNativeMobile: Boolean = true,
        val androidSdkVersion: Int? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val embedUrl: String? = null
    )

    @Volatile
    private var cachedVisitorData: String? = null

    private val playerClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fallbackClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val probeClient: OkHttpClient = httpClient.newBuilder()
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

    private enum class ProbeStatus {
        PLAYABLE,
        FORBIDDEN,
        UNREACHABLE
    }

    fun resolveAudioStream(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String> = emptySet()
    ): ResolvedAudioStream {
        var networkError: Throwable? = null
        var restrictionReason: String? = null
        var rateLimited = false

        val visitorData = ensureVisitorData()

        // Layer 1A: Fast-path primary native InnerTube client (lowest latency, no JS needed)
        val primary = PLAYER_CLIENTS.first()
        try {
            val primaryAttempt = resolveViaInnerTubePlayerCandidates(videoId, trackId, primary, visitorData)
            if (primaryAttempt.restrictionReason != null && restrictionReason == null) {
                restrictionReason = primaryAttempt.restrictionReason
            }
            pickFirstReachable(primaryAttempt.candidates, excludedUrls)?.let { return it }
        } catch (t: Throwable) {
            if (t is RemoteSourceError.RateLimited) rateLimited = true
            if (isNetworkOrTimeout(t) && networkError == null) networkError = t
        }

        // Layer 1B: Race remaining InnerTube clients in parallel (capped at 8s total)
        val secondaryClients = PLAYER_CLIENTS.drop(1)
        if (secondaryClients.isNotEmpty()) {
            val secondaryResult = raceTasks(
                tasks = secondaryClients.map { client ->
                    Callable {
                        val attempt = resolveViaInnerTubePlayerCandidates(videoId, trackId, client, visitorData)
                        if (attempt.restrictionReason != null && restrictionReason == null) {
                            restrictionReason = attempt.restrictionReason
                        }
                        pickFirstReachable(attempt.candidates, excludedUrls)
                    }
                },
                budgetMs = 8_000L,
                onError = { err ->
                    if (err is RemoteSourceError.RateLimited) rateLimited = true
                    if (isNetworkOrTimeout(err) && networkError == null) networkError = err
                }
            )
            if (secondaryResult != null) return secondaryResult
        }

        // Layer 2: Race Piped + Invidious local-proxied public mirrors concurrently (bypasses IP-bound 403s)
        val mirrorTasks = PIPED_INSTANCES.map { baseUrl ->
            Callable {
                val candidates = resolveViaPipedCandidates(baseUrl, videoId, trackId)
                pickFirstReachable(candidates, excludedUrls)
            }
        } + INVIDIOUS_INSTANCES.map { baseUrl ->
            Callable {
                val candidates = resolveViaInvidiousCandidates(baseUrl, videoId, trackId)
                val proxiedCandidates = candidates.mapNotNull { cand ->
                    buildInvidiousLocalProxyStream(baseUrl, videoId, trackId, cand)
                } + listOf(
                    ResolvedAudioStream(
                        trackId = trackId,
                        streamUrl = "$baseUrl/latest_version?id=$videoId&itag=140&local=true",
                        codec = "M4A",
                        bitrateKbps = 128,
                        sampleRateHz = 44100,
                        requiredUserAgent = null
                    )
                )
                pickFirstReachable(proxiedCandidates.distinctBy { it.streamUrl }, excludedUrls)
                    ?: pickFirstReachable(candidates, excludedUrls)
            }
        }

        val mirrorResult = raceTasks(
            tasks = mirrorTasks,
            budgetMs = 8_000L,
            onError = { err ->
                if (isNetworkOrTimeout(err) && networkError == null) networkError = err
            }
        )
        if (mirrorResult != null) return mirrorResult

        if (rateLimited) throw RemoteSourceError.RateLimited()
        if (restrictionReason != null && networkError == null) {
            throw RemoteSourceError.RestrictedContent(IOException(restrictionReason))
        }
        if (networkError != null) {
            throw RemoteSourceError.NetworkUnavailable(networkError)
        }
        throw RemoteSourceError.NoPlayableStream()
    }

    private fun <T> raceTasks(
        tasks: List<Callable<T?>>,
        budgetMs: Long,
        onError: (Throwable) -> Unit
    ): T? {
        if (tasks.isEmpty()) return null
        val completion = ExecutorCompletionService<T?>(parallelExecutor)
        val futures = tasks.map { completion.submit(it) }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        var remaining = futures.size

        try {
            while (remaining > 0) {
                val leftNs = deadlineNs - System.nanoTime()
                if (leftNs <= 0L) break
                val done = completion.poll(leftNs, TimeUnit.NANOSECONDS) ?: break
                remaining--
                try {
                    val value = done.get()
                    if (value != null) {
                        return value
                    }
                } catch (e: Throwable) {
                    onError(e.cause ?: e)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            futures.forEach { it.cancel(true) }
        }
        return null
    }

    private fun pickFirstReachable(
        candidates: List<ResolvedAudioStream>,
        excludedUrls: Set<String> = emptySet()
    ): ResolvedAudioStream? {
        for (candidate in candidates) {
            if (candidate.streamUrl in excludedUrls) continue
            when (probeStream(candidate.streamUrl, candidate.requiredUserAgent)) {
                ProbeStatus.PLAYABLE -> return candidate
                ProbeStatus.FORBIDDEN -> {
                    // All URLs returned by the same InnerTube client share its signature/PoToken policy.
                    // Bail early to rotate to the next client/proxy immediately.
                    return null
                }
                ProbeStatus.UNREACHABLE -> Unit
            }
        }
        return null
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
            val body = response.body?.string().orEmpty()
            extractAndCacheVisitorData(body)
            return body
        }
    }

    private fun ensureVisitorData(): String? {
        cachedVisitorData?.let { return it }
        val payload = json.encodeToString(
            InnerTubeBrowseRequest(
                context = InnerTubeContextDto(
                    client = InnerTubeClientDto(
                        clientName = "ANDROID_VR",
                        clientVersion = "1.65.10",
                        hl = "es",
                        gl = "US"
                    )
                )
            )
        )
        for (host in listOf("https://www.youtube.com", "https://music.youtube.com")) {
            val obtained = runCatching {
                val req = Request.Builder()
                    .url("$host/youtubei/v1/visitor_id?prettyPrint=false")
                    .header("User-Agent", PLAYER_CLIENTS.first().userAgent)
                    .header("Content-Type", "application/json")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                fallbackClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    extractAndCacheVisitorData(body)
                }
            }.getOrNull()
            if (!obtained.isNullOrBlank()) return obtained
        }
        return cachedVisitorData
    }

    private fun extractAndCacheVisitorData(jsonText: String): String? {
        if (jsonText.isBlank()) return cachedVisitorData
        val match = VISITOR_DATA_REGEX.find(jsonText)?.groupValues?.getOrNull(1)
        if (!match.isNullOrBlank()) {
            cachedVisitorData = match
        }
        return cachedVisitorData
    }

    private data class PlayerAttemptResult(
        val candidates: List<ResolvedAudioStream> = emptyList(),
        val restrictionReason: String? = null
    )

    private fun resolveViaInnerTubePlayerCandidates(
        videoId: String,
        trackId: String,
        client: InnerTubePlayerProfile,
        visitorData: String?
    ): PlayerAttemptResult {
        val cpn = generateCpn()
        val requestDto = InnerTubePlayerRequest(
            context = InnerTubeContextDto(
                client = InnerTubeClientDto(
                    clientName = client.clientName,
                    clientVersion = client.clientVersion,
                    hl = "es",
                    gl = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US",
                    visitorData = visitorData,
                    androidSdkVersion = client.androidSdkVersion,
                    deviceMake = client.deviceMake,
                    deviceModel = client.deviceModel,
                    osName = client.osName,
                    osVersion = client.osVersion
                ),
                thirdParty = client.embedUrl?.let { InnerTubeThirdPartyDto(it) }
            ),
            videoId = videoId,
            playbackContext = if (!client.isNativeMobile) {
                InnerTubePlaybackContextDto(
                    contentPlaybackContext = ContentPlaybackContextDto()
                )
            } else {
                null
            }
        )

        val reqBuilder = Request.Builder()
            .url("${client.playerHost}/youtubei/v1/player?prettyPrint=false&cpn=$cpn")
            .header("User-Agent", client.userAgent)
            .header("X-YouTube-Client-Name", client.clientId)
            .header("X-YouTube-Client-Version", client.clientVersion)
            .header("X-Goog-Api-Format-Version", "2")
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
            .header("Content-Type", "application/json")
            .post(json.encodeToString(requestDto).toRequestBody(JSON_MEDIA_TYPE))

        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }
        if (!client.isNativeMobile) {
            reqBuilder.header("Origin", client.playerHost)
            reqBuilder.header("Referer", "${client.playerHost}/")
        }

        playerClient.newCall(reqBuilder.build()).execute().use { response ->
            if (response.code == 429) throw RemoteSourceError.RateLimited()
            if (!response.isSuccessful) return PlayerAttemptResult()
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return PlayerAttemptResult()
            extractAndCacheVisitorData(body)
            val candidates = parseInnerTubeAudioCandidates(
                jsonText = body,
                trackId = trackId,
                requiredUserAgent = client.userAgent
            )
            val restriction = if (candidates.isEmpty()) extractPlayabilityFailure(body) else null
            return PlayerAttemptResult(candidates = candidates, restrictionReason = restriction)
        }
    }

    private fun resolveViaPipedCandidates(
        baseUrl: String,
        videoId: String,
        trackId: String
    ): List<ResolvedAudioStream> {
        val request = Request.Builder()
            .url("$baseUrl/streams/$videoId")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        fallbackClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return parsePipedAudioCandidates(body, trackId)
        }
    }

    private fun resolveViaInvidiousCandidates(
        baseUrl: String,
        videoId: String,
        trackId: String
    ): List<ResolvedAudioStream> {
        val request = Request.Builder()
            .url("$baseUrl/api/v1/videos/$videoId?fields=adaptiveFormats,formatStreams")
            .header("User-Agent", WEB_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        fallbackClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return parseInvidiousAudioCandidates(body, trackId)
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
        for (baseUrl in PIPED_INSTANCES.take(3)) {
            for (filter in listOf("music_songs", "videos")) {
                try {
                    val request = Request.Builder()
                        .url("$baseUrl/search?q=$encoded&filter=$filter")
                        .header("User-Agent", WEB_USER_AGENT)
                        .header("Accept", "application/json")
                        .get()
                        .build()

                    fallbackClient.newCall(request).execute().use { response ->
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

    private fun probeStream(url: String, userAgent: String?): ProbeStatus {
        if (!url.startsWith("http", ignoreCase = true)) return ProbeStatus.UNREACHABLE
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains(".m3u8") || lower.contains("/manifest/hls")) return ProbeStatus.UNREACHABLE

        val effectiveUa = userAgent ?: WEB_USER_AGENT
        // Issue the exact same unranged GET request OkHttpStreamDataSource sends on initial open(),
        // and read a small 1 KB sample to catch late 403/empty responses before passing the URL to ExoPlayer.
        val directResult = executeProbeGet(url, effectiveUa, rangeHeader = null)
        if (directResult != null) return directResult

        // Some reverse proxies require an explicit Range header (416/405 on unranged GET)
        return executeProbeGet(url, effectiveUa, rangeHeader = "bytes=0-2047") ?: ProbeStatus.UNREACHABLE
    }

    private fun executeProbeGet(
        url: String,
        effectiveUa: String,
        rangeHeader: String?
    ): ProbeStatus? {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", effectiveUa)
                .header("Accept-Encoding", "identity")
            if (rangeHeader != null) {
                builder.header("Range", rangeHeader)
            }
            probeClient.newCall(builder.get().build()).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    return@use ProbeStatus.FORBIDDEN
                }
                if (rangeHeader == null && (resp.code == 416 || resp.code == 405)) {
                    return@use null
                }
                val contentType = resp.header("Content-Type").orEmpty()
                val okStatus = resp.code in 200..299 || resp.code == 206
                val notErrorDoc = !contentType.contains("text/html", ignoreCase = true) &&
                    !contentType.contains("application/json", ignoreCase = true) &&
                    !contentType.contains("text/plain", ignoreCase = true)
                if (!okStatus || !notErrorDoc || resp.body?.contentLength() == 0L) {
                    return@use ProbeStatus.UNREACHABLE
                }

                val sample = ByteArray(1024)
                val readBytes = resp.body?.byteStream()?.read(sample) ?: -1
                if (readBytes > 0) ProbeStatus.PLAYABLE else ProbeStatus.UNREACHABLE
            }
        }.getOrElse { ProbeStatus.UNREACHABLE }
    }

    private fun isNetworkOrTimeout(t: Throwable): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur is RemoteSourceError.NetworkUnavailable ||
                cur is SocketTimeoutException ||
                cur is ConnectException ||
                cur is UnknownHostException
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun generateCpn(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        return buildString(16) {
            repeat(16) { append(chars[Random.nextInt(chars.length)]) }
        }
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

    internal fun extractPlayabilityFailure(jsonText: String): String? {
        val decoded = runCatching {
            json.decodeFromString<InnerTubePlayerResponse>(jsonText)
        }.getOrNull() ?: return null
        val status = decoded.playabilityStatus?.status.orEmpty()
        if (status.isBlank() || status.equals("OK", ignoreCase = true)) return null
        return decoded.playabilityStatus?.reason?.takeIf { it.isNotBlank() } ?: status
    }

    internal fun parseInnerTubeAudioStream(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): ResolvedAudioStream? =
        parseInnerTubeAudioCandidates(jsonText, trackId, requiredUserAgent).firstOrNull()

    internal fun parseInnerTubeAudioCandidates(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): List<ResolvedAudioStream> {
        val decoded = runCatching {
            json.decodeFromString<InnerTubePlayerResponse>(jsonText)
        }.getOrNull() ?: return emptyList()

        val status = decoded.playabilityStatus?.status.orEmpty()
        if (status.isNotEmpty() && !status.equals("OK", ignoreCase = true)) {
            return emptyList()
        }

        val streamingData = decoded.streamingData ?: return emptyList()
        val allFormats = streamingData.adaptiveFormats + streamingData.formats
        val expiresMs = streamingData.expiresInSeconds
            ?.toLongOrNull()
            ?.takeIf { it > 120L }
            ?.let { secs -> System.currentTimeMillis() + (secs - 90L) * 1000L }
            ?: (System.currentTimeMillis() + ResolvedAudioStream.DEFAULT_STREAM_TTL_MS)

        val audioCandidates = allFormats.filter { fmt ->
            val mime = fmt.mimeType.orEmpty()
            val url = fmt.url.orEmpty()
            mime.startsWith("audio/", ignoreCase = true) && isDirectPlayableHttpUrl(url)
        }
        val progressiveFallback = allFormats.filter { fmt ->
            val mime = fmt.mimeType.orEmpty()
            val url = fmt.url.orEmpty()
            mime.startsWith("video/mp4", ignoreCase = true) && isDirectPlayableHttpUrl(url)
        }

        val ordered = (audioCandidates + progressiveFallback)
            .distinctBy { it.url }
            .sortedByDescending { fmt ->
                val mime = fmt.mimeType.orEmpty()
                val bps = fmt.bitrate?.takeIf { it > 0L } ?: fmt.averageBitrate ?: 128_000L
                scoreAudioCandidate(mimeType = mime, bitrateKbps = (bps / 1000L).toInt())
            }
            .take(4)

        return ordered.mapNotNull { fmt ->
            val url = fmt.url ?: return@mapNotNull null
            val mime = fmt.mimeType.orEmpty()
            val bps = fmt.bitrate?.takeIf { it > 0L } ?: fmt.averageBitrate ?: 128_000L
            val sampleRate = fmt.audioSampleRate?.toIntOrNull()?.takeIf { it > 0 } ?: 44100

            ResolvedAudioStream(
                trackId = trackId,
                streamUrl = url,
                codec = codecFromMime(mime),
                bitrateKbps = (bps / 1000L).toInt().coerceAtLeast(48),
                sampleRateHz = sampleRate,
                expiresAtMs = expiresMs,
                requiredUserAgent = requiredUserAgent
            )
        }
    }

    internal fun parsePipedAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? =
        parsePipedAudioCandidates(jsonText, trackId).firstOrNull()

    internal fun parsePipedAudioCandidates(jsonText: String, trackId: String): List<ResolvedAudioStream> {
        val decoded = runCatching {
            json.decodeFromString<PipedStreamResponse>(jsonText)
        }.getOrNull() ?: return emptyList()

        val valid = decoded.audioStreams.filter { stream ->
            val url = stream.url.orEmpty()
            isDirectPlayableHttpUrl(url) && !stream.videoOnly
        }
        if (valid.isEmpty()) return emptyList()

        return valid.sortedByDescending { stream ->
            val mime = stream.mimeType.orEmpty().ifBlank { stream.format.orEmpty() }
            val raw = stream.bitrate ?: 128_000L
            val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()
            scoreAudioCandidate(mimeType = mime, bitrateKbps = kbps)
        }.take(3).mapNotNull { best ->
            val url = best.url ?: return@mapNotNull null
            val mime = best.mimeType.orEmpty().ifBlank { best.codec.orEmpty() }
            val raw = best.bitrate ?: 128_000L
            val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()

            ResolvedAudioStream(
                trackId = trackId,
                streamUrl = url,
                codec = codecFromMime(mime),
                bitrateKbps = kbps.coerceAtLeast(48),
                sampleRateHz = 44100,
                requiredUserAgent = null
            )
        }
    }

    internal fun parseInvidiousAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? =
        parseInvidiousAudioCandidates(jsonText, trackId).firstOrNull()

    internal fun parseInvidiousAudioCandidates(jsonText: String, trackId: String): List<ResolvedAudioStream> {
        val decoded = runCatching {
            json.decodeFromString<InvidiousVideoResponse>(jsonText)
        }.getOrNull() ?: return emptyList()

        val audioOnly = decoded.adaptiveFormats.filter { fmt ->
            val type = fmt.type.orEmpty()
            val url = fmt.url.orEmpty()
            type.startsWith("audio/", ignoreCase = true) && isDirectPlayableHttpUrl(url)
        }
        val muxedFallback = decoded.formatStreams.filter { fmt ->
            val type = fmt.type.orEmpty()
            val url = fmt.url.orEmpty()
            type.startsWith("video/mp4", ignoreCase = true) && isDirectPlayableHttpUrl(url)
        }

        return (audioOnly + muxedFallback)
            .distinctBy { it.url }
            .sortedByDescending { fmt ->
                val raw = fmt.bitrate?.toLongOrNull() ?: 128_000L
                val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()
                scoreAudioCandidate(mimeType = fmt.type.orEmpty(), bitrateKbps = kbps)
            }
            .take(3)
            .mapNotNull { best ->
                val url = best.url ?: return@mapNotNull null
                val type = best.type.orEmpty()
                val raw = best.bitrate?.toLongOrNull() ?: 128_000L
                val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()

                ResolvedAudioStream(
                    trackId = trackId,
                    streamUrl = url,
                    codec = codecFromMime(type),
                    bitrateKbps = kbps.coerceAtLeast(48),
                    sampleRateHz = 44100,
                    requiredUserAgent = null
                )
            }
    }

    private fun isDirectPlayableHttpUrl(url: String): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return false
        val lower = url.lowercase(Locale.ROOT)
        return !lower.contains(".m3u8") && !lower.contains("/manifest/hls")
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

        private val VISITOR_DATA_REGEX = Regex(""""visitorData"\s*:\s*"([^"]+)"""")

        private val parallelExecutor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "vixy-innertube-pool").apply { isDaemon = true }
        }

        private val PLAYER_CLIENTS = listOf(
            InnerTubePlayerProfile(
                clientId = "5",
                clientName = "IOS",
                clientVersion = "20.11.6",
                userAgent = "com.google.ios.youtube/20.11.6 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82"
            ),
            InnerTubePlayerProfile(
                clientId = "28",
                clientName = "ANDROID_VR",
                clientVersion = "1.65.10",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                androidSdkVersion = 32,
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L"
            ),
            InnerTubePlayerProfile(
                clientId = "7",
                clientName = "TVHTML5",
                clientVersion = "7.20250312.16.00",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                playerHost = "https://www.youtube.com",
                isNativeMobile = false
            ),
            InnerTubePlayerProfile(
                clientId = "21",
                clientName = "ANDROID_MUSIC",
                clientVersion = "7.29.52",
                userAgent = "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14; en_US; Pixel 8; Build/AP2A.240805.005) gzip",
                playerHost = "https://music.youtube.com",
                isNativeMobile = true,
                androidSdkVersion = 34,
                deviceMake = "Google",
                deviceModel = "Pixel 8",
                osName = "Android",
                osVersion = "14"
            ),
            InnerTubePlayerProfile(
                clientId = "28",
                clientName = "ANDROID_VR",
                clientVersion = "1.71.26",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                androidSdkVersion = 32,
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L"
            ),
            InnerTubePlayerProfile(
                clientId = "56",
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20250310.01.00",
                userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0",
                playerHost = "https://www.youtube.com",
                isNativeMobile = false,
                embedUrl = "https://www.youtube.com/"
            ),
            InnerTubePlayerProfile(
                clientId = "30",
                clientName = "ANDROID_TESTSUITE",
                clientVersion = "1.9",
                userAgent = "com.google.android.youtube/1.9 (Linux; U; Android 13; en_US) gzip",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                androidSdkVersion = 33,
                osName = "Android",
                osVersion = "13"
            )
        )

        private val PIPED_INSTANCES = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.private.coffee",
            "https://pipedapi.adminforge.de",
            "https://api.piped.yt",
            "https://pipedapi.ducks.party"
        )

        private val INVIDIOUS_INSTANCES = listOf(
            "https://inv.nadeko.net",
            "https://yewtu.be",
            "https://invidious.nerdvpn.de",
            "https://invidious.privacydev.net"
        )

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
