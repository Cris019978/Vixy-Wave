package com.example.data.repository

import com.example.playback.CacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class SyncedLyricLine(
    val timeMs: Long,
    val text: String
)

data class TrackLyrics(
    val trackId: String,
    val plainLyrics: String? = null,
    val syncedLines: List<SyncedLyricLine> = emptyList()
) {
    val isEmpty: Boolean get() = plainLyrics.isNullOrBlank() && syncedLines.isEmpty()
}

/**
 * Lightweight, zero-dependency lyrics fetcher backed by open-source LRCLIB API.
 */
class LyricsRepository(
    private val httpClient: OkHttpClient = CacheManager.sharedHttpClient
) {
    private val memoryCache = ConcurrentHashMap<String, TrackLyrics>()

    suspend fun fetchLyrics(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long
    ): TrackLyrics = withContext(Dispatchers.IO) {
        memoryCache[trackId]?.let { return@withContext it }

        val cleanTitle = cleanQueryPart(title)
        val cleanArtist = cleanQueryPart(artist)
        if (cleanTitle.isBlank()) {
            return@withContext TrackLyrics(trackId = trackId)
        }

        val direct = runCatching {
            val urlBuilder = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", cleanTitle)
                .addQueryParameter("artist_name", cleanArtist)
            if (durationMs > 1000L) {
                urlBuilder.addQueryParameter("duration", (durationMs / 1000L).toString())
            }
            executeGetJson(urlBuilder.build().toString())?.let { json ->
                parseSingleLyricsObject(trackId, json)
            }
        }.getOrNull()

        val result = if (direct != null && !direct.isEmpty) {
            direct
        } else {
            runCatching {
                val searchUrl = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", "$cleanTitle $cleanArtist".trim())
                    .build()
                    .toString()
                executeSearchJson(trackId, searchUrl)
            }.getOrNull() ?: TrackLyrics(trackId = trackId)
        }

        memoryCache[trackId] = result
        result
    }

    private fun executeGetJson(url: String): JSONObject? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "VixyMusic/1.0 (https://github.com/veyra)")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return null
            return JSONObject(body)
        }
    }

    private fun executeSearchJson(trackId: String, url: String): TrackLyrics? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "VixyMusic/1.0 (https://github.com/veyra)")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return null
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val parsed = parseSingleLyricsObject(trackId, item)
                if (!parsed.isEmpty) return parsed
            }
            return null
        }
    }

    private fun parseSingleLyricsObject(trackId: String, json: JSONObject): TrackLyrics {
        val syncedRaw = json.optString("syncedLyrics", "").takeIf { it != "null" }.orEmpty()
        val plainRaw = json.optString("plainLyrics", "").takeIf { it != "null" }.orEmpty().trim()
        val synced = parseLrcLines(syncedRaw)
        val plain = if (plainRaw.isNotBlank()) {
            plainRaw
        } else if (synced.isNotEmpty()) {
            synced.joinToString("\n") { it.text }
        } else {
            null
        }
        return TrackLyrics(
            trackId = trackId,
            plainLyrics = plain,
            syncedLines = synced
        )
    }

    companion object {
        private val LRC_LINE_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?](.*)""")
        private val PARENS_NOISE_REGEX = Regex("""\s*[\(\[](?:official|audio|video|lyric|lyrics|slowed|reverb|feat\.?[^)\]]*)[\)\]]""", RegexOption.IGNORE_CASE)

        internal fun cleanQueryPart(raw: String): String {
            return raw
                .replace(PARENS_NOISE_REGEX, "")
                .replace(" - Topic", "", ignoreCase = true)
                .trim()
        }

        internal fun parseLrcLines(lrcText: String): List<SyncedLyricLine> {
            if (lrcText.isBlank()) return emptyList()
            val lines = mutableListOf<SyncedLyricLine>()
            lrcText.lineSequence().forEach { line ->
                val match = LRC_LINE_REGEX.matchEntire(line.trim()) ?: return@forEach
                val min = match.groupValues[1].toLongOrNull() ?: return@forEach
                val sec = match.groupValues[2].toLongOrNull() ?: return@forEach
                val fracRaw = match.groupValues[3]
                val msPart = when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                val lyricText = match.groupValues[4].trim()
                if (lyricText.isNotEmpty()) {
                    lines += SyncedLyricLine(
                        timeMs = min * 60_000L + sec * 1_000L + msPart,
                        text = lyricText
                    )
                }
            }
            return lines.sortedBy { it.timeMs }
        }
    }
}
