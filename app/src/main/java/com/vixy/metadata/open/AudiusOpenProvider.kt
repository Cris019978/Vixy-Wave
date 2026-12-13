package com.vixy.metadata.open

import com.vixy.audio.codec.CodecDetector
import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.MetadataProvider
import com.vixy.core.model.ResolvedAudio
import com.vixy.core.model.VixyTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * Key-free Audius Open API client supporting dynamic host discovery via https://api.audius.co,
 * in-memory host caching with automatic fallback across hosts, trending discovery, track search,
 * modular [VixyTrack] registry mapping (`aud_{id}`), and direct stream probing.
 */
class AudiusOpenProvider(
    private val httpClient: OkHttpClient,
    private val discoveryUrl: String = DEFAULT_DISCOVERY_URL,
    private val appName: String = DEFAULT_APP_NAME,
    private val hostCacheTtlMs: Long = DEFAULT_HOST_CACHE_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onTrackMapped: ((VixyTrack) -> Unit)? = null
) : MetadataProvider {

    private val hostLock = Any()
    private var cachedHosts: List<String> = emptyList()
    private var cacheExpiresAtMs: Long = 0L
    private var preferredHostIndex: Int = 0

    suspend fun fetchTrendingTracks(limit: Int = 20): List<VixyTrack> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 50)
        executeWithHostFallback { host ->
            val url = "$host/v1/tracks/trending?app_name=${encode(appName)}"
            val raw = executeGet(url)
            parseAudiusTracksJson(raw, safeLimit)
        }
    }

    suspend fun fetchTrendingPlaylists(limit: Int = 10): List<VixyPlaylist> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 25)
        executeWithHostFallback { host ->
            val trendingUrl = "$host/v1/playlists/trending?app_name=${encode(appName)}"
            val trendingRaw = executeGet(trendingUrl)
            val parsed = parseAudiusPlaylistsJson(trendingRaw, safeLimit, host)
            if (parsed.isNotEmpty()) {
                parsed
            } else {
                val searchUrl = "$host/v1/playlists/search?query=trending&app_name=${encode(appName)}"
                val searchRaw = runCatching { executeGet(searchUrl) }.getOrNull().orEmpty()
                parseAudiusPlaylistsJson(searchRaw, safeLimit, host)
            }
        }
    }

    override suspend fun searchTracks(query: String, limit: Int): List<VixyTrack> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 50)
        executeWithHostFallback { host ->
            val url = "$host/v1/tracks/search?query=${encode(trimmed)}&app_name=${encode(appName)}"
            val raw = executeGet(url)
            parseAudiusTracksJson(raw, safeLimit)
        }
    }

    suspend fun resolveDirectStream(track: VixyTrack): ResolvedAudio? = withContext(Dispatchers.IO) {
        if (!track.id.startsWith(AUDIUS_ID_PREFIX)) return@withContext null
        val rawId = track.id.removePrefix(AUDIUS_ID_PREFIX).trim()
        if (rawId.isEmpty()) return@withContext null

        runCatching {
            executeWithHostFallback { host ->
                probeDirectStream(host, rawId)
            }
        }.getOrNull()
    }

    internal fun buildDirectStreamUrl(host: String, rawTrackId: String): String {
        val cleanHost = host.trimEnd('/')
        val cleanId = rawTrackId.removePrefix(AUDIUS_ID_PREFIX).trim()
        return "$cleanHost/v1/tracks/$cleanId/stream?app_name=${encode(appName)}"
    }

    private fun probeDirectStream(host: String, rawTrackId: String): ResolvedAudio.Ready {
        val streamUrl = buildDirectStreamUrl(host, rawTrackId)
        val headReq = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", CLIENT_USER_AGENT)
            .head()
            .build()

        httpClient.newCall(headReq).execute().use { headResp ->
            if (headResp.isSuccessful) {
                return validateAndBuildReadyAudio(
                    streamUrl = streamUrl,
                    finalUrl = headResp.request.url.toString(),
                    contentType = headResp.header("Content-Type")
                )
            }
            if (headResp.code != 405 && headResp.code != 501) {
                throw IOException("Audius direct stream HEAD failed (HTTP ${headResp.code})")
            }
        }

        val rangeReq = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", CLIENT_USER_AGENT)
            .header("Range", "bytes=0-0")
            .get()
            .build()

        httpClient.newCall(rangeReq).execute().use { rangeResp ->
            if (!rangeResp.isSuccessful && rangeResp.code != 206) {
                throw IOException("Audius direct stream GET failed (HTTP ${rangeResp.code})")
            }
            return validateAndBuildReadyAudio(
                streamUrl = streamUrl,
                finalUrl = rangeResp.request.url.toString(),
                contentType = rangeResp.header("Content-Type")
            )
        }
    }

    private fun validateAndBuildReadyAudio(
        streamUrl: String,
        finalUrl: String,
        contentType: String?
    ): ResolvedAudio.Ready {
        val normalizedMime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (normalizedMime.startsWith("text/") || normalizedMime == "application/json") {
            throw IOException("Audius stream returned non-audio content type: $normalizedMime")
        }
        val detected = CodecDetector.detect(
            mimeType = contentType,
            urlOrExtension = finalUrl
        )
        val codecLabel = if (detected.isKnown) detected.canonicalName else "MP3"
        return ResolvedAudio.Ready(
            uriOrUrl = streamUrl,
            qualityLabel = "$codecLabel (Audius)",
            isLossless = detected.isLossless
        )
    }

    internal fun getAvailableHosts(forceRefresh: Boolean = false): List<String> {
        val now = clockMs()
        synchronized(hostLock) {
            if (!forceRefresh && cachedHosts.isNotEmpty() && now < cacheExpiresAtMs) {
                return cachedHosts
            }
        }
        val discovered = fetchDiscoveryHosts()
        synchronized(hostLock) {
            cachedHosts = discovered
            cacheExpiresAtMs = now + hostCacheTtlMs
            if (preferredHostIndex >= discovered.size) {
                preferredHostIndex = 0
            }
            return discovered
        }
    }

    internal fun clearHostCache() {
        synchronized(hostLock) {
            cachedHosts = emptyList()
            cacheExpiresAtMs = 0L
            preferredHostIndex = 0
        }
    }

    private fun <T> executeWithHostFallback(block: (String) -> T): T {
        val initialHosts = getAvailableHosts(forceRefresh = false)
        val attempted = LinkedHashSet<String>()
        var lastError: Throwable? = null

        val orderedInitial = orderedFromPreferred(initialHosts)
        for (host in orderedInitial) {
            attempted += host
            try {
                val result = block(host)
                markHostHealthy(host)
                return result
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                lastError = t
            }
        }

        // Refresh discovery list once if all cached hosts failed
        val refreshedHosts = runCatching { getAvailableHosts(forceRefresh = true) }.getOrDefault(emptyList())
        for (host in refreshedHosts) {
            if (!attempted.add(host)) continue
            try {
                val result = block(host)
                markHostHealthy(host)
                return result
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw (lastError ?: IOException("No se encontró ningún host disponible de Audius"))
    }

    private fun orderedFromPreferred(hosts: List<String>): List<String> {
        if (hosts.isEmpty()) return emptyList()
        val start = synchronized(hostLock) { preferredHostIndex.coerceIn(0, hosts.lastIndex) }
        return List(hosts.size) { offset -> hosts[(start + offset) % hosts.size] }
    }

    private fun markHostHealthy(host: String) {
        synchronized(hostLock) {
            val idx = cachedHosts.indexOf(host)
            if (idx >= 0) {
                preferredHostIndex = idx
            }
        }
    }

    private fun fetchDiscoveryHosts(): List<String> {
        val raw = executeGet(discoveryUrl)
        val hosts = parseDiscoveryHostsJson(raw)
        if (hosts.isEmpty()) {
            throw IOException("Audius discovery endpoint returned no hosts")
        }
        return hosts
    }

    private fun executeGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", CLIENT_USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Audius request failed (HTTP ${response.code}): ${raw.trim().take(200)}")
            }
            return raw
        }
    }

    internal fun parseDiscoveryHostsJson(rawJson: String): List<String> {
        if (rawJson.isBlank()) return emptyList()
        val root = JSONObject(rawJson)
        val data = root.optJSONArray("data") ?: return emptyList()
        val hosts = ArrayList<String>(data.length())
        for (i in 0 until data.length()) {
            val host = data.optString(i).trim().trimEnd('/')
            if (host.startsWith("http://") || host.startsWith("https://")) {
                if (host !in hosts) hosts += host
            }
        }
        return hosts
    }

    internal fun parseAudiusPlaylistsJson(
        rawJson: String,
        limit: Int = 10,
        hostForLazyTracks: String? = null
    ): List<VixyPlaylist> {
        if (rawJson.isBlank()) return emptyList()
        val root = JSONObject(rawJson)
        val items = root.optJSONArray("data") ?: return emptyList()
        val results = ArrayList<VixyPlaylist>(minOf(items.length(), limit))
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            val rawId = item.optString("id").trim()
            val title = item.optString("playlist_name").trim()
                .ifBlank { item.optString("title").trim() }
            if (rawId.isBlank() || title.isBlank()) continue

            val userObj = item.optJSONObject("user")
            val curator = listOf("name", "handle")
                .firstNotNullOfOrNull { key ->
                    userObj?.optString(key)?.trim()?.takeIf {
                        it.isNotBlank() && !it.equals("null", ignoreCase = true)
                    }
                }
            val subtitle = if (!curator.isNullOrBlank()) {
                "Audius · $curator"
            } else {
                "Playlist en Audius"
            }

            val inlineTracks = parseAudiusTracksArray(item.optJSONArray("tracks"), limit = 25)
            val resolvedTracks = if (inlineTracks.isNotEmpty() || hostForLazyTracks.isNullOrBlank()) {
                inlineTracks
            } else {
                runCatching {
                    val url = "${hostForLazyTracks.trimEnd('/')}/v1/playlists/$rawId/tracks?app_name=${encode(appName)}"
                    parseAudiusTracksJson(executeGet(url), limit = 25)
                }.getOrDefault(emptyList())
            }
            if (resolvedTracks.isEmpty()) continue

            val playlistArt = extractArtworkUrl(item.optJSONObject("artwork"))
                ?: resolvedTracks.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl

            results += VixyPlaylist(
                id = "${AUDIUS_PLAYLIST_ID_PREFIX}$rawId",
                title = title,
                subtitle = subtitle,
                artworkUrl = playlistArt,
                tracks = resolvedTracks
            )
        }
        return results
    }

    internal fun parseAudiusTracksJson(rawJson: String, limit: Int = 20): List<VixyTrack> {
        if (rawJson.isBlank()) return emptyList()
        val root = JSONObject(rawJson)
        return parseAudiusTracksArray(root.optJSONArray("data"), limit)
    }

    private fun parseAudiusTracksArray(items: org.json.JSONArray?, limit: Int): List<VixyTrack> {
        items ?: return emptyList()
        val results = ArrayList<VixyTrack>(minOf(items.length(), limit))
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            parseAudiusTrackObject(item)?.let { results += it }
        }
        return results
    }

    private fun parseAudiusTrackObject(item: JSONObject): VixyTrack? {
        val rawId = item.optString("id").trim()
        val title = item.optString("title").trim()
        if (rawId.isBlank() || title.isBlank()) return null
        if (item.has("is_streamable") && !item.optBoolean("is_streamable", true)) return null

        val userObj = item.optJSONObject("user")
        val artist = listOf("name", "handle")
            .firstNotNullOfOrNull { key ->
                userObj?.optString(key)?.trim()?.takeIf {
                    it.isNotBlank() && !it.equals("null", ignoreCase = true)
                }
            } ?: "Artista desconocido"

        val durationSec = item.optLong("duration", 0L).coerceAtLeast(0L)
        val artworkUrl = extractArtworkUrl(item.optJSONObject("artwork"))

        val vixyTrack = VixyTrack(
            id = "$AUDIUS_ID_PREFIX$rawId",
            spotifyId = null,
            isrc = item.optString("isrc").trim().takeIf {
                it.isNotBlank() && !it.equals("null", ignoreCase = true)
            },
            title = title,
            artist = artist,
            album = "Audius",
            durationMs = durationSec * 1000L,
            artworkUrl = artworkUrl,
            sourceType = AudioSourceType.STREAM
        )
        onTrackMapped?.invoke(vixyTrack)
        return vixyTrack
    }

    private fun extractArtworkUrl(artworkObj: JSONObject?): String? {
        artworkObj ?: return null
        return listOf(
            "_480x480",
            "480x480",
            "_1000x1000",
            "1000x1000",
            "_150x150",
            "150x150"
        ).firstNotNullOfOrNull { key ->
            artworkObj.optString(key).trim().takeIf {
                it.isNotBlank() && !it.equals("null", ignoreCase = true)
            }
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    data class VixyPlaylist(
        val id: String,
        val title: String,
        val subtitle: String,
        val artworkUrl: String?,
        val tracks: List<VixyTrack>
    )

    companion object {
        const val DEFAULT_DISCOVERY_URL = "https://api.audius.co"
        const val DEFAULT_APP_NAME = "Vixy"
        const val AUDIUS_ID_PREFIX = "aud_"
        const val AUDIUS_PLAYLIST_ID_PREFIX = "aud_pl_"
        const val DEFAULT_HOST_CACHE_TTL_MS = 15L * 60L * 1000L
        const val CLIENT_USER_AGENT = "Vixy/1.0 (open-source-music-client)"
    }
}
