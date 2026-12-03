package com.example.data.source

import com.example.data.model.AudioSourceType
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Open-source YouTube audio search and stream resolution adapter backed by NewPipeExtractor
 * with HTTP-verified InnerTube + Piped/Invidious fallbacks.
 *
 * Completely encapsulated behind [AudioSourceProvider] so VixyPlaybackService, CacheManager,
 * and UI remain agnostic to YouTube extraction details.
 */
class YoutubeOpenSourceProvider(
    private val downloader: OkHttpDownloader = OkHttpDownloader(),
    private val httpClient: OkHttpClient = OkHttpDownloader.defaultClient()
) : AudioSourceProvider {

    override val providerId: String = PROVIDER_ID
    override val displayName: String = "YouTube Open Audio"
    override val sourceType: AudioSourceType = AudioSourceType.REMOTE_FREE
    override val supportsRemoteSearch: Boolean = true

    private data class CachedPageRef(
        val query: String,
        val page: Page
    )

    private data class InnerTubeClientConfig(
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

    private val pageRegistry = ConcurrentHashMap<String, CachedPageRef>()
    private val resolvedUrlCache = ConcurrentHashMap<String, ResolvedAudioStream>()

    private fun ensureInitialized() {
        if (!isNewPipeInitialized) {
            synchronized(initLock) {
                if (!isNewPipeInitialized) {
                    val locale = Locale.getDefault()
                    val localization = Localization.fromLocale(locale) ?: Localization("es", "ES")
                    NewPipe.init(downloader, localization)
                    isNewPipeInitialized = true
                }
            }
        }
    }

    override fun invalidateCachedStream(trackId: String) {
        resolvedUrlCache.remove(trackId)
    }

    override suspend fun fetchTracks(): List<Track> = emptyList()

    override suspend fun search(query: String, pageToken: String?): SearchResultPage =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withContext SearchResultPage(
                    query = trimmed,
                    items = emptyList(),
                    nextPageToken = null,
                    providerId = providerId
                )
            }

            ensureInitialized()
            coroutineContext.ensureActive()

            try {
                withRetry(maxAttempts = 2) {
                    coroutineContext.ensureActive()
                    val youtube = ServiceList.YouTube
                    val extractor = youtube.getSearchExtractor(trimmed)

                    val infoItemsPage = if (pageToken == null) {
                        extractor.fetchPage()
                        extractor.initialPage
                    } else {
                        val ref = pageRegistry.remove(pageToken)
                            ?: return@withRetry SearchResultPage(
                                query = trimmed,
                                items = emptyList(),
                                nextPageToken = null,
                                providerId = providerId
                            )
                        extractor.getPage(ref.page)
                    }

                    coroutineContext.ensureActive()

                    val tracks = infoItemsPage.items
                        .filterIsInstance<StreamInfoItem>()
                        .filter { item ->
                            item.streamType != StreamType.LIVE_STREAM && item.duration > 0L
                        }
                        .map { item -> mapStreamItemToTrack(item) }

                    val nextToken = infoItemsPage.nextPage?.let { nextPage ->
                        val token = UUID.randomUUID().toString()
                        if (pageRegistry.size > MAX_PAGE_TOKENS) {
                            pageRegistry.clear()
                        }
                        pageRegistry[token] = CachedPageRef(trimmed, nextPage)
                        token
                    }

                    SearchResultPage(
                        query = trimmed,
                        items = tracks,
                        nextPageToken = nextToken,
                        providerId = providerId
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (primaryError: Throwable) {
                if (pageToken == null) {
                    val fallbackTracks = searchViaPipedFallback(trimmed)
                    if (fallbackTracks.isNotEmpty()) {
                        return@withContext SearchResultPage(
                            query = trimmed,
                            items = fallbackTracks,
                            nextPageToken = null,
                            providerId = providerId
                        )
                    }
                }
                throw mapToRemoteSourceError(primaryError)
            }
        }

    override suspend fun resolvePlayableStream(track: Track): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            val videoId = extractVideoId(track.uri)
            val cached = resolvedUrlCache[track.id]
            if (cached != null && !cached.isExpired()) {
                return@withContext cached
            }

            coroutineContext.ensureActive()
            try {
                resolveStreamInternal(videoId = videoId, trackId = track.id)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                throw mapToRemoteSourceError(t)
            }
        }

    /**
     * Synchronous helper invoked on Media3's background ResolvingDataSource loader thread.
     */
    @Throws(IOException::class)
    fun resolveStreamBlocking(vixyUri: String): ResolvedAudioStream {
        val videoId = extractVideoId(vixyUri)
        val trackId = "yt_$videoId"
        val cached = resolvedUrlCache[trackId]
        if (cached != null && !cached.isExpired()) {
            return cached
        }

        return try {
            resolveStreamInternal(videoId = videoId, trackId = trackId)
        } catch (e: IOException) {
            throw e
        } catch (e: RemoteSourceError) {
            throw IOException(e.userMessage, e)
        } catch (e: Exception) {
            throw IOException("Failed to resolve remote audio stream: ${e.message}", e)
        }
    }

    /**
     * Legacy string wrapper kept for compatibility.
     */
    @Throws(IOException::class)
    fun resolveUriBlocking(vixyUri: String): String = resolveStreamBlocking(vixyUri).streamUrl

    /**
     * 3-layer HTTP-verified stream resolution pipeline:
     * 1. NewPipeExtractor (StreamInfo.getInfo) verified against 403/HTML blocks
     * 2. Direct YouTube InnerTube clients (ANDROID_VR, IOS, TVHTML5_SIMPLY_EMBEDDED_PLAYER, ANDROID_TESTSUITE)
     * 3. Public open-source Piped & Invidious (direct + &local=true proxy) instances
     */
    private fun resolveStreamInternal(videoId: String, trackId: String): ResolvedAudioStream {
        ensureInitialized()
        var lastError: Throwable? = null

        // Layer 1: NewPipeExtractor
        try {
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            val streamInfo = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
            val ranked = rankAudioStreams(streamInfo.audioStreams)
            for (candidate in ranked.take(3)) {
                val resolved = ResolvedAudioStream(
                    trackId = trackId,
                    streamUrl = candidate.content,
                    codec = candidate.format?.name ?: "M4A",
                    bitrateKbps = candidate.averageBitrate.takeIf { it > 0 } ?: 128,
                    sampleRateHz = 44100,
                    requiredUserAgent = null
                )
                if (verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                    resolvedUrlCache[trackId] = resolved
                    return resolved
                }
            }
        } catch (t: Throwable) {
            lastError = t
        }

        // Layer 2: Direct InnerTube clients with explicit client headers + HTTP verification
        for (client in INNERTUBE_CLIENTS) {
            try {
                val resolved = resolveViaInnerTube(videoId, trackId, client)
                if (resolved != null && verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                    resolvedUrlCache[trackId] = resolved
                    return resolved
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        // Layer 3a: Piped public instances
        for (baseUrl in PIPED_INSTANCES) {
            try {
                val resolved = resolveViaPiped(baseUrl, videoId, trackId)
                if (resolved != null && verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                    resolvedUrlCache[trackId] = resolved
                    return resolved
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        // Layer 3b: Invidious public instances (with &local=true proxy fallback if IP-bound)
        for (baseUrl in INVIDIOUS_INSTANCES) {
            try {
                val resolved = resolveViaInvidious(baseUrl, videoId, trackId)
                if (resolved != null) {
                    if (verifyStreamReachable(resolved.streamUrl, resolved.requiredUserAgent)) {
                        resolvedUrlCache[trackId] = resolved
                        return resolved
                    }
                    val proxied = buildInvidiousLocalProxyStream(baseUrl, videoId, trackId, resolved)
                    if (proxied != null && verifyStreamReachable(proxied.streamUrl, null)) {
                        resolvedUrlCache[trackId] = proxied
                        return proxied
                    }
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw (lastError ?: RemoteSourceError.NoPlayableStream())
    }

    /**
     * Probes bytes 0..511 using the exact same User-Agent ExoPlayer/CacheManager will send,
     * rejecting HTTP 403/404 or HTML bot-check pages before caching or handing off to Media3.
     */
    private fun verifyStreamReachable(url: String, userAgent: String?): Boolean {
        if (!url.startsWith("http", ignoreCase = true)) return false
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent ?: BROWSER_USER_AGENT)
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

    private fun resolveViaInnerTube(
        videoId: String,
        trackId: String,
        client: InnerTubeClientConfig
    ): ResolvedAudioStream? {
        val clientJson = JSONObject().apply {
            put("clientName", client.clientName)
            put("clientVersion", client.clientVersion)
            put("hl", "es")
            put("gl", "ES")
            client.androidSdkVersion?.let { put("androidSdkVersion", it) }
            client.deviceMake?.let { put("deviceMake", it) }
            client.deviceModel?.let { put("deviceModel", it) }
            client.osName?.let { put("osName", it) }
            client.osVersion?.let { put("osVersion", it) }
        }
        val contextJson = JSONObject().put("client", clientJson)
        if (!client.embedUrl.isNullOrBlank()) {
            contextJson.put("thirdParty", JSONObject().put("embedUrl", client.embedUrl))
        }
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", contextJson)
        }.toString()

        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", client.userAgent)
            .header("X-YouTube-Client-Name", client.clientId)
            .header("X-YouTube-Client-Version", client.clientVersion)
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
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
            .header("User-Agent", BROWSER_USER_AGENT)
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
            .header("User-Agent", BROWSER_USER_AGENT)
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
        val parsed = runCatching { java.net.URI(original.streamUrl) }.getOrNull()
        val itag = parsed?.rawQuery
            ?.split('&')
            ?.firstOrNull { it.startsWith("itag=") }
            ?.removePrefix("itag=")
            ?.takeIf { it.isNotBlank() }
            ?: "140"
        val proxyUrl = "$baseUrl/latest_version?id=$videoId&itag=$itag&local=true"
        return original.copy(
            trackId = trackId,
            streamUrl = proxyUrl,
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
                        .header("User-Agent", BROWSER_USER_AGENT)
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

    internal fun parseInnerTubeAudioStream(
        jsonText: String,
        trackId: String,
        requiredUserAgent: String? = null
    ): ResolvedAudioStream? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty()
        if (status.isNotEmpty() && !status.equals("OK", ignoreCase = true)) {
            return null
        }

        val streamingData = root.optJSONObject("streamingData") ?: return null
        val candidates = mutableListOf<JSONObject>()
        collectJsonObjects(streamingData.optJSONArray("adaptiveFormats"), candidates)
        collectJsonObjects(streamingData.optJSONArray("formats"), candidates)

        val audioFormats = candidates.filter { fmt ->
            val mime = fmt.optString("mimeType")
            val url = fmt.optString("url")
            mime.startsWith("audio/", ignoreCase = true) && url.startsWith("http", ignoreCase = true)
        }.ifEmpty {
            // Progressive mp4 fallback if audio-only formats are encrypted/empty
            candidates.filter { fmt ->
                val mime = fmt.optString("mimeType")
                val url = fmt.optString("url")
                mime.startsWith("video/mp4", ignoreCase = true) && url.startsWith("http", ignoreCase = true)
            }
        }
        if (audioFormats.isEmpty()) return null

        val best = audioFormats.maxByOrNull { fmt ->
            val mime = fmt.optString("mimeType")
            val bitrateBps = fmt.optLong("bitrate", -1L).takeIf { it > 0L }
                ?: fmt.optLong("averageBitrate", 128_000L)
            val kbps = (bitrateBps / 1000L).toInt()
            scoreAudioCandidate(mimeType = mime, bitrateKbps = kbps)
        } ?: return null

        val url = best.optString("url")
        val mime = best.optString("mimeType")
        val bitrateBps = best.optLong("bitrate", -1L).takeIf { it > 0L }
            ?: best.optLong("averageBitrate", 128_000L)
        val sampleRate = best.optString("audioSampleRate").toIntOrNull()
            ?: best.optInt("audioSampleRate", 44100).takeIf { it > 0 }
            ?: 44100

        return ResolvedAudioStream(
            trackId = trackId,
            streamUrl = url,
            codec = codecFromMime(mime),
            bitrateKbps = (bitrateBps / 1000L).toInt().coerceAtLeast(48),
            sampleRateHz = sampleRate,
            requiredUserAgent = requiredUserAgent
        )
    }

    internal fun parsePipedAudioStream(jsonText: String, trackId: String): ResolvedAudioStream? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val audioArray = root.optJSONArray("audioStreams") ?: return null
        val candidates = mutableListOf<JSONObject>()
        collectJsonObjects(audioArray, candidates)

        val valid = candidates.filter { obj ->
            val url = obj.optString("url")
            val videoOnly = obj.optBoolean("videoOnly", false)
            url.startsWith("http", ignoreCase = true) && !videoOnly
        }
        if (valid.isEmpty()) return null

        val best = valid.maxByOrNull { obj ->
            val mime = obj.optString("mimeType").ifBlank { obj.optString("format") }
            val rawBitrate = obj.optLong("bitrate", 128_000L)
            val kbps = if (rawBitrate > 1000L) (rawBitrate / 1000L).toInt() else rawBitrate.toInt()
            scoreAudioCandidate(mimeType = mime, bitrateKbps = kbps)
        } ?: return null

        val url = best.optString("url")
        val mime = best.optString("mimeType").ifBlank { best.optString("codec") }
        val rawBitrate = best.optLong("bitrate", 128_000L)
        val kbps = if (rawBitrate > 1000L) (rawBitrate / 1000L).toInt() else rawBitrate.toInt()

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
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val candidates = mutableListOf<JSONObject>()
        collectJsonObjects(root.optJSONArray("adaptiveFormats"), candidates)

        val valid = candidates.filter { obj ->
            val type = obj.optString("type")
            val url = obj.optString("url")
            type.startsWith("audio/", ignoreCase = true) && url.startsWith("http", ignoreCase = true)
        }
        if (valid.isEmpty()) return null

        val best = valid.maxByOrNull { obj ->
            val type = obj.optString("type")
            val rawBitrate = obj.optString("bitrate").toLongOrNull()
                ?: obj.optLong("bitrate", 128_000L)
            val kbps = if (rawBitrate > 1000L) (rawBitrate / 1000L).toInt() else rawBitrate.toInt()
            scoreAudioCandidate(mimeType = type, bitrateKbps = kbps)
        } ?: return null

        val url = best.optString("url")
        val type = best.optString("type")
        val rawBitrate = best.optString("bitrate").toLongOrNull()
            ?: best.optLong("bitrate", 128_000L)
        val kbps = if (rawBitrate > 1000L) (rawBitrate / 1000L).toInt() else rawBitrate.toInt()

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
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val items = root.optJSONArray("items") ?: return emptyList()
        val objects = mutableListOf<JSONObject>()
        collectJsonObjects(items, objects)

        return objects.mapNotNull { obj ->
            val rawUrl = obj.optString("url")
            val durationSec = obj.optLong("duration", 0L)
            if (rawUrl.isBlank() || durationSec <= 0L) return@mapNotNull null

            val videoId = extractVideoId(
                if (rawUrl.startsWith("/")) "https://www.youtube.com$rawUrl" else rawUrl
            )
            val title = obj.optString("title").ifBlank { "Untitled Audio" }
            val uploader = obj.optString("uploaderName").ifBlank { "YouTube Creator" }
            val thumb = obj.optString("thumbnail").takeIf { it.isNotBlank() }

            Track(
                id = "yt_$videoId",
                title = title,
                artist = uploader,
                album = "YouTube Open Source",
                durationMs = durationSec * 1000L,
                uri = "$VIXY_YT_SCHEME://$videoId",
                artworkUri = thumb,
                sourceType = AudioSourceType.REMOTE_FREE,
                codec = "AAC/OPUS",
                bitrateKbps = 128,
                sampleRateHz = 44100,
                providerId = providerId,
                isCachedOffline = false
            )
        }
    }

    private fun collectJsonObjects(array: JSONArray?, target: MutableList<JSONObject>) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i)
            if (item != null) {
                target.add(item)
            }
        }
    }

    private fun scoreAudioCandidate(mimeType: String, bitrateKbps: Int): Int {
        var score = when {
            mimeType.contains("audio/mp4", ignoreCase = true) ||
                mimeType.contains("m4a", ignoreCase = true) -> 2_000
            mimeType.contains("opus", ignoreCase = true) ||
                mimeType.contains("audio/webm", ignoreCase = true) -> 1_700
            mimeType.startsWith("audio/", ignoreCase = true) -> 1_100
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
            mimeType.contains("mp4", ignoreCase = true) ||
                mimeType.contains("m4a", ignoreCase = true) -> "M4A"
            mimeType.contains("opus", ignoreCase = true) -> "OPUS"
            mimeType.contains("webm", ignoreCase = true) -> "WEBM"
            else -> "AAC"
        }
    }

    /**
     * Selects the cleanest audio-only stream compatible with ExoPlayer + SimpleCache:
     * 1. Rejects non-HTTP/manifest streams and torrent streams.
     * 2. Prefers PROGRESSIVE_HTTP streams (cacheable byte-for-byte by SimpleCache).
     * 3. Prefers M4A (AAC-LC) and WEBMA/OPUS formats around 96–192 kbps.
     */
    internal fun selectOptimalAudioStream(streams: List<AudioStream>): AudioStream? =
        rankAudioStreams(streams).firstOrNull()

    internal fun rankAudioStreams(streams: List<AudioStream>): List<AudioStream> {
        val candidates = streams.filter { stream ->
            stream.isUrl &&
                !stream.content.isNullOrBlank() &&
                stream.content.startsWith("http", ignoreCase = true) &&
                stream.deliveryMethod != DeliveryMethod.TORRENT
        }
        return candidates.sortedByDescending { stream ->
            var score = 0
            if (stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP) {
                score += 10_000
            }
            score += when (stream.format) {
                MediaFormat.M4A -> 1_500
                MediaFormat.WEBMA_OPUS, MediaFormat.WEBMA -> 1_200
                MediaFormat.MP3 -> 900
                else -> 300
            }
            val kbps = stream.averageBitrate
            score += when {
                kbps in 120..192 -> 600
                kbps in 96..119 -> 450
                kbps in 193..320 -> 400
                kbps in 48..95 -> 200
                else -> 50
            }
            score
        }
    }

    private fun mapStreamItemToTrack(item: StreamInfoItem): Track {
        val videoId = extractVideoId(item.url)
        val bestThumb = item.thumbnails.maxByOrNull { it.width }?.url
        return Track(
            id = "yt_$videoId",
            title = item.name.orEmpty().ifBlank { "Untitled Audio" },
            artist = item.uploaderName.orEmpty().ifBlank { "YouTube Creator" },
            album = "YouTube Open Source",
            durationMs = (item.duration * 1000L).coerceAtLeast(0L),
            uri = "$VIXY_YT_SCHEME://$videoId",
            artworkUri = bestThumb,
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "AAC/OPUS",
            bitrateKbps = 128,
            sampleRateHz = 44100,
            providerId = providerId,
            isCachedOffline = false
        )
    }

    private suspend fun <T> withRetry(
        maxAttempts: Int,
        initialDelayMs: Long = 350L,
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

    private fun mapToRemoteSourceError(throwable: Throwable): RemoteSourceError {
        return when (throwable) {
            is RemoteSourceError -> throwable
            is ReCaptchaException -> RemoteSourceError.RateLimited(throwable)
            is ContentNotAvailableException -> {
                val msg = throwable.message.orEmpty().lowercase(Locale.ROOT)
                if (msg.contains("geo") || msg.contains("country")) {
                    RemoteSourceError.RestrictedContent(throwable)
                } else {
                    RemoteSourceError.ExtractionChanged(throwable)
                }
            }
            is ParsingException, is ExtractionException ->
                RemoteSourceError.ExtractionChanged(throwable)
            is IOException -> RemoteSourceError.NetworkUnavailable(throwable)
            else -> RemoteSourceError.ExtractionChanged(throwable)
        }
    }

    companion object {
        const val PROVIDER_ID = "youtube_opensource"
        const val VIXY_YT_SCHEME = "vixy-yt"
        private const val MAX_PAGE_TOKENS = 24
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

        private val INNERTUBE_CLIENTS = listOf(
            InnerTubeClientConfig(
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
            InnerTubeClientConfig(
                clientId = "5",
                clientName = "IOS",
                clientVersion = "20.10.4",
                userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82"
            ),
            InnerTubeClientConfig(
                clientId = "85",
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                embedUrl = "https://www.youtube.com/"
            ),
            InnerTubeClientConfig(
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

        private val initLock = Any()
        @Volatile
        private var isNewPipeInitialized = false

        fun isVixyYoutubeUri(uriString: String): Boolean =
            uriString.startsWith("$VIXY_YT_SCHEME://")

        fun extractVideoId(uriOrUrl: String): String {
            if (uriOrUrl.startsWith("$VIXY_YT_SCHEME://")) {
                return uriOrUrl.removePrefix("$VIXY_YT_SCHEME://")
            }
            val parsed = runCatching { java.net.URI(uriOrUrl) }.getOrNull()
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

        fun toWatchUrl(uriOrUrl: String): String {
            return if (uriOrUrl.startsWith("$VIXY_YT_SCHEME://")) {
                "https://www.youtube.com/watch?v=${extractVideoId(uriOrUrl)}"
            } else {
                uriOrUrl
            }
        }
    }
}
