package com.example.data.source.innertube

import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.preferences.AudioQualityTier
import com.example.data.source.AudioQualitySelector
import com.vixy.audio.codec.CodecDetector
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Isolated, pure-Kotlin InnerTube `/youtubei/v1/player` stream resolver (OkHttp + kotlinx.serialization).
 *
 * Strictly decoupled from search/browse catalog parsing and from Media3/ExoPlayer.
 * Implements:
 * - Client-aligned headers (`X-YouTube-Client-Name`, `X-YouTube-Client-Version`, `X-Goog-Visitor-Id`)
 *   omitting web-only `Origin`/`Referer` on native mobile clients to avoid signature/origin mismatches.
 * - Automatic multi-profile fallback when a client returns HTTP 403, empty formats, `LOGIN_REQUIRED`,
 *   or `UNPLAYABLE` (`ANDROID_VR` -> `IOS` -> `TVHTML5` -> `ANDROID_MUSIC` -> `WEB_EMBEDDED_PLAYER` ->
 *   `ANDROID_TESTSUITE`), followed by concurrent Piped/Invidious local-proxied fallback.
 * - Real 1 KB unranged GET stream probing before handing URLs to ExoPlayer.
 */
class InnerTubeStreamResolver(
    httpClient: OkHttpClient = defaultPlayerHttpClient(),
    private val json: Json = defaultJson()
) : AudioStreamResolver {

    @Volatile
    private var cachedVisitorData: String? = null

    private val playerClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fallbackClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val probeClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private enum class ProbeStatus {
        PLAYABLE,
        FORBIDDEN,
        UNREACHABLE
    }

    private data class PlayerAttemptResult(
        val candidates: List<ResolvedAudioStream> = emptyList(),
        val restrictionReason: String? = null,
        val rejectedByHttpOrPlayability: Boolean = false
    )

    override fun resolveStream(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String>
    ): ResolvedAudioStream {
        return resolveStreamWithCandidates(
            videoId = videoId,
            trackId = trackId,
            excludedUrls = excludedUrls,
            qualityTier = AudioQualityTier.HIGH
        ).selectedStream
    }

    override fun resolveStreamWithCandidates(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String>,
        qualityTier: AudioQualityTier
    ): StreamResolutionResult {
        var networkError: Throwable? = null
        var restrictionReason: String? = null
        var rateLimited = false

        // Layer 1A: Fast-path primary profile (direct mobile audio-only M4A/Opus without blocking on visitor_id)
        val primary = PLAYER_CLIENTS.first()
        try {
            val primaryAttempt = resolveViaInnerTubePlayerCandidates(videoId, trackId, primary, cachedVisitorData)
            if (primaryAttempt.restrictionReason != null && restrictionReason == null) {
                restrictionReason = primaryAttempt.restrictionReason
            }
            if (!primaryAttempt.rejectedByHttpOrPlayability) {
                val ordered = AudioQualitySelector.orderByQuality(primaryAttempt.candidates, qualityTier)
                pickFirstReachable(ordered, excludedUrls)?.let { chosen ->
                    return StreamResolutionResult(chosen, primaryAttempt.candidates)
                }
            }
        } catch (t: Throwable) {
            if (t is RemoteSourceError.RateLimited) rateLimited = true
            if (isNetworkOrTimeout(t) && networkError == null) networkError = t
        }

        val visitorData = ensureVisitorData()

        // Layer 1B: Fallback across distinct client profiles in parallel (IOS, TVHTML5, ANDROID_MUSIC, etc.)
        val secondaryClients = PLAYER_CLIENTS.drop(1)
        if (secondaryClients.isNotEmpty()) {
            val secondaryResult = raceTasks(
                tasks = secondaryClients.map { client ->
                    Callable {
                        val attempt = resolveViaInnerTubePlayerCandidates(videoId, trackId, client, visitorData)
                        if (attempt.restrictionReason != null && restrictionReason == null) {
                            restrictionReason = attempt.restrictionReason
                        }
                        if (attempt.rejectedByHttpOrPlayability) {
                            null
                        } else {
                            val ordered = AudioQualitySelector.orderByQuality(attempt.candidates, qualityTier)
                            pickFirstReachable(ordered, excludedUrls)?.let { chosen ->
                                StreamResolutionResult(chosen, attempt.candidates)
                            }
                        }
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

        // Layer 2: Race Piped + Invidious local-proxied public mirrors concurrently
        val mirrorTasks = PIPED_INSTANCES.map { baseUrl ->
            Callable {
                val candidates = resolveViaPipedCandidates(baseUrl, videoId, trackId)
                val ordered = AudioQualitySelector.orderByQuality(candidates, qualityTier)
                pickFirstReachable(ordered, excludedUrls)?.let { chosen ->
                    StreamResolutionResult(chosen, candidates)
                }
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
                        codec = CodecDetector.detect(mimeType = "audio/mp4; codecs=\"mp4a.40.2\"").canonicalName,
                        bitrateKbps = 128,
                        sampleRateHz = 44100,
                        requiredUserAgent = null
                    )
                )
                val distinctProxied = proxiedCandidates.distinctBy { it.streamUrl }
                val orderedProxied = AudioQualitySelector.orderByQuality(distinctProxied, qualityTier)
                val orderedRaw = AudioQualitySelector.orderByQuality(candidates, qualityTier)
                val chosen = pickFirstReachable(orderedProxied, excludedUrls)
                    ?: pickFirstReachable(orderedRaw, excludedUrls)
                chosen?.let { StreamResolutionResult(it, distinctProxied + candidates) }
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

    internal fun cacheVisitorDataFromResponse(jsonText: String): String? {
        if (jsonText.isBlank()) return cachedVisitorData
        val match = VISITOR_DATA_REGEX.find(jsonText)?.groupValues?.getOrNull(1)
        if (!match.isNullOrBlank()) {
            cachedVisitorData = match
        }
        return cachedVisitorData
    }

    private fun ensureVisitorData(): String? {
        cachedVisitorData?.let { return it }
        val payload = json.encodeToString(
            InnerTubeBrowseRequest(
                context = InnerTubeContextDto(
                    client = InnerTubeClientDto(
                        clientName = "ANDROID_VR",
                        clientVersion = VERSION_ANDROID_VR_PRIMARY,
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
                    cacheVisitorDataFromResponse(body)
                }
            }.getOrNull()
            if (!obtained.isNullOrBlank()) return obtained
        }
        return cachedVisitorData
    }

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
        // Only send web Origin/Referer headers on browser/embedded clients; sending them
        // on native mobile profiles (ANDROID_VR, IOS, ANDROID_MUSIC) triggers 403 mismatches.
        if (!client.isNativeMobile) {
            reqBuilder.header("Origin", client.playerHost)
            reqBuilder.header("Referer", "${client.playerHost}/")
        }

        playerClient.newCall(reqBuilder.build()).execute().use { response ->
            if (response.code == 429) throw RemoteSourceError.RateLimited()
            if (response.code == 401 || response.code == 403) {
                return PlayerAttemptResult(
                    restrictionReason = "HTTP ${response.code} (${client.clientName})",
                    rejectedByHttpOrPlayability = true
                )
            }
            if (!response.isSuccessful) {
                return PlayerAttemptResult(rejectedByHttpOrPlayability = true)
            }

            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return PlayerAttemptResult(rejectedByHttpOrPlayability = true)
            cacheVisitorDataFromResponse(body)

            val playabilityFailure = extractPlayabilityFailure(body)
            if (playabilityFailure != null) {
                return PlayerAttemptResult(
                    restrictionReason = playabilityFailure,
                    rejectedByHttpOrPlayability = true
                )
            }

            val candidates = parseInnerTubeAudioCandidates(
                jsonText = body,
                trackId = trackId,
                requiredUserAgent = client.userAgent
            )
            return PlayerAttemptResult(
                candidates = candidates,
                restrictionReason = null,
                rejectedByHttpOrPlayability = candidates.isEmpty()
            )
        }
    }

    private fun resolveViaPipedCandidates(
        baseUrl: String,
        videoId: String,
        trackId: String
    ): List<ResolvedAudioStream> {
        val request = Request.Builder()
            .url("$baseUrl/streams/$videoId")
            .header("User-Agent", FALLBACK_WEB_USER_AGENT)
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
            .header("User-Agent", FALLBACK_WEB_USER_AGENT)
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

    private fun pickFirstReachable(
        candidates: List<ResolvedAudioStream>,
        excludedUrls: Set<String>
    ): ResolvedAudioStream? {
        var probedCount = 0
        for (candidate in candidates) {
            if (candidate.streamUrl in excludedUrls) continue
            if (probedCount >= 3) break
            probedCount++
            when (probeStream(candidate.streamUrl, candidate.requiredUserAgent)) {
                ProbeStatus.PLAYABLE -> return candidate
                ProbeStatus.FORBIDDEN -> {
                    // All URLs returned by the same InnerTube client share its PoToken/signature policy.
                    // Bail early to rotate immediately to the next fallback profile.
                    return null
                }
                ProbeStatus.UNREACHABLE -> Unit
            }
        }
        return null
    }

    private fun probeStream(url: String, userAgent: String?): ProbeStatus {
        if (!url.startsWith("http", ignoreCase = true)) return ProbeStatus.UNREACHABLE
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains(".m3u8") || lower.contains("/manifest/hls")) return ProbeStatus.UNREACHABLE

        val effectiveUa = userAgent ?: FALLBACK_WEB_USER_AGENT
        val rangedResult = executeProbeGet(url, effectiveUa, rangeHeader = "bytes=0-1023")
        if (rangedResult != null) return rangedResult
        return executeProbeGet(url, effectiveUa, rangeHeader = null) ?: ProbeStatus.UNREACHABLE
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
                if (rangeHeader != null && (resp.code == 416 || resp.code == 405)) {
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

    // --- Pure kotlinx.serialization Stream Parsers (Testable Offline) ---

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
                scoreAudioCandidate(mimeType = mime, bitrateKbps = (bps / 1000L).toInt(), url = fmt.url)
            }

        return ordered.mapNotNull { fmt ->
            val url = fmt.url ?: return@mapNotNull null
            val mime = fmt.mimeType.orEmpty()
            val bps = fmt.bitrate?.takeIf { it > 0L } ?: fmt.averageBitrate ?: 128_000L
            val sampleRate = fmt.audioSampleRate?.toIntOrNull()?.takeIf { it > 0 } ?: 44100

            ResolvedAudioStream(
                trackId = trackId,
                streamUrl = url,
                codec = codecFromMime(mime, url = url),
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
            scoreAudioCandidate(mimeType = mime, bitrateKbps = kbps, explicitCodec = stream.codec, url = stream.url)
        }.mapNotNull { best ->
            val url = best.url ?: return@mapNotNull null
            val mime = best.mimeType.orEmpty().ifBlank { best.format.orEmpty() }
            val raw = best.bitrate ?: 128_000L
            val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()

            ResolvedAudioStream(
                trackId = trackId,
                streamUrl = url,
                codec = codecFromMime(mimeType = mime, explicitCodec = best.codec, url = url),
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
                scoreAudioCandidate(mimeType = fmt.type.orEmpty(), bitrateKbps = kbps, url = fmt.url)
            }
            .mapNotNull { best ->
                val url = best.url ?: return@mapNotNull null
                val type = best.type.orEmpty()
                val raw = best.bitrate?.toLongOrNull() ?: 128_000L
                val kbps = if (raw > 1000L) (raw / 1000L).toInt() else raw.toInt()

                ResolvedAudioStream(
                    trackId = trackId,
                    streamUrl = url,
                    codec = codecFromMime(mimeType = type, url = url),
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

    private fun scoreAudioCandidate(
        mimeType: String,
        bitrateKbps: Int,
        explicitCodec: String? = null,
        url: String? = null
    ): Int {
        val detected = CodecDetector.detect(
            explicitCodec = explicitCodec,
            mimeType = mimeType,
            urlOrExtension = url
        )
        var score = when {
            detected.isLossless || detected.canonicalName.equals("FLAC", ignoreCase = true) -> 2_500
            detected.canonicalName.equals("Opus", ignoreCase = true) -> 2_100
            detected.canonicalName.equals("AAC", ignoreCase = true) -> 2_000
            detected.canonicalName.equals("MP3", ignoreCase = true) -> 1_600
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

    private fun codecFromMime(
        mimeType: String,
        explicitCodec: String? = null,
        url: String? = null
    ): String {
        return CodecDetector.detect(
            explicitCodec = explicitCodec,
            mimeType = mimeType,
            urlOrExtension = url
        ).canonicalName
    }

    companion object {
        // --- Central version & client configuration (only spot to update if YouTube rotates versions) ---
        const val VERSION_ANDROID_VR_PRIMARY = "1.65.10"
        const val VERSION_ANDROID_VR_FALLBACK = "1.71.26"
        const val VERSION_IOS = "20.11.6"
        const val VERSION_TVHTML5 = "7.20250312.16.00"
        const val VERSION_ANDROID_MUSIC = "7.29.52"
        const val VERSION_WEB_EMBEDDED = "1.20250310.01.00"
        const val VERSION_ANDROID_TESTSUITE = "1.9"

        private const val FALLBACK_WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VISITOR_DATA_REGEX = Regex(""""visitorData"\s*:\s*"([^"]+)"""")

        private val parallelExecutor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "vixy-stream-pool").apply { isDaemon = true }
        }

        internal val PLAYER_CLIENTS: List<InnerTubePlayerProfile> = listOf(
            InnerTubePlayerProfile(
                clientId = "28",
                clientName = "ANDROID_VR",
                clientVersion = VERSION_ANDROID_VR_PRIMARY,
                userAgent = "com.google.android.apps.youtube.vr.oculus/$VERSION_ANDROID_VR_PRIMARY (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                androidSdkVersion = 32,
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L"
            ),
            InnerTubePlayerProfile(
                clientId = "5",
                clientName = "IOS",
                clientVersion = VERSION_IOS,
                userAgent = "com.google.ios.youtube/$VERSION_IOS (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                osName = "iPhone",
                osVersion = "18.3.2.22D82"
            ),
            InnerTubePlayerProfile(
                clientId = "7",
                clientName = "TVHTML5",
                clientVersion = VERSION_TVHTML5,
                userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                playerHost = "https://www.youtube.com",
                isNativeMobile = false
            ),
            InnerTubePlayerProfile(
                clientId = "21",
                clientName = "ANDROID_MUSIC",
                clientVersion = VERSION_ANDROID_MUSIC,
                userAgent = "com.google.android.apps.youtube.music/$VERSION_ANDROID_MUSIC (Linux; U; Android 14; en_US; Pixel 8; Build/AP2A.240805.005) gzip",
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
                clientVersion = VERSION_ANDROID_VR_FALLBACK,
                userAgent = "com.google.android.apps.youtube.vr.oculus/$VERSION_ANDROID_VR_FALLBACK (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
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
                clientVersion = VERSION_WEB_EMBEDDED,
                userAgent = FALLBACK_WEB_USER_AGENT,
                playerHost = "https://www.youtube.com",
                isNativeMobile = false,
                embedUrl = "https://www.youtube.com/"
            ),
            InnerTubePlayerProfile(
                clientId = "30",
                clientName = "ANDROID_TESTSUITE",
                clientVersion = VERSION_ANDROID_TESTSUITE,
                userAgent = "com.google.android.youtube/$VERSION_ANDROID_TESTSUITE (Linux; U; Android 13; en_US) gzip",
                playerHost = "https://www.youtube.com",
                isNativeMobile = true,
                androidSdkVersion = 33,
                osName = "Android",
                osVersion = "13"
            )
        )

        internal val PIPED_INSTANCES = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.private.coffee",
            "https://pipedapi.adminforge.de",
            "https://api.piped.yt",
            "https://pipedapi.ducks.party"
        )

        internal val INVIDIOUS_INSTANCES = listOf(
            "https://inv.nadeko.net",
            "https://yewtu.be",
            "https://invidious.nerdvpn.de",
            "https://invidious.privacydev.net"
        )

        fun defaultPlayerHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }
    }
}
