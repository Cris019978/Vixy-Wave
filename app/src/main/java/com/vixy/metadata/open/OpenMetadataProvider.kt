package com.vixy.metadata.open

import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.MetadataProvider
import com.vixy.core.model.VixyTrack
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

enum class OpenCatalogSource {
    DEEZER,
    MUSICBRAINZ
}

data class OpenTrackMetadataDto(
    val id: String,
    val rawId: String,
    val source: OpenCatalogSource,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artworkUrl: String? = null,
    val isrc: String? = null
)

interface OpenCatalogApiService {
    suspend fun search(query: String, limit: Int = 20): List<OpenTrackMetadataDto>
    suspend fun fetchDeezerTrackIsrc(deezerTrackId: String): String? = null
    suspend fun resolveCanonicalMetadata(title: String, artist: String): OpenTrackMetadataDto? = null
}

/**
 * Public, key-free metadata client powered by Deezer Public API (primary search + high-res cover_xl)
 * with automatic fallback and canonical ISRC / Cover Art Archive resolution via MusicBrainz.
 */
class DeezerMusicBrainzApiService(
    private val httpClient: OkHttpClient
) : OpenCatalogApiService {

    override suspend fun search(query: String, limit: Int): List<OpenTrackMetadataDto> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val safeLimit = limit.coerceIn(1, 50)

        var deezerError: Throwable? = null
        val deezerTracks = try {
            searchDeezer(trimmed, safeLimit)
        } catch (t: Throwable) {
            deezerError = t
            emptyList()
        }
        if (deezerTracks.isNotEmpty()) {
            return deezerTracks
        }

        val musicBrainzTracks = try {
            searchMusicBrainz(trimmed, safeLimit)
        } catch (mbError: Throwable) {
            if (deezerError != null) {
                throw IOException(
                    "Deezer y MusicBrainz no respondieron (${deezerError.message ?: deezerError::class.java.simpleName} / ${mbError.message ?: mbError::class.java.simpleName})",
                    mbError
                )
            }
            throw mbError
        }

        if (musicBrainzTracks.isEmpty() && deezerError != null) {
            throw deezerError
        }
        return musicBrainzTracks
    }

    override suspend fun fetchDeezerTrackIsrc(deezerTrackId: String): String? {
        val cleanId = deezerTrackId.removePrefix("dz_").trim()
        if (cleanId.isEmpty()) return null
        val request = Request.Builder()
            .url("$DEEZER_TRACK_URL/$cleanId")
            .header("Accept", "application/json")
            .header("User-Agent", CLIENT_USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val raw = response.body?.string().orEmpty()
            return parseDeezerTrackDetailIsrc(raw)
        }
    }

    override suspend fun resolveCanonicalMetadata(title: String, artist: String): OpenTrackMetadataDto? {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty()) return null
        val luceneQuery = if (cleanArtist.isNotEmpty() &&
            !cleanArtist.equals("Artista desconocido", ignoreCase = true)
        ) {
            "recording:\"$cleanTitle\" AND artist:\"$cleanArtist\""
        } else {
            cleanTitle
        }
        return searchMusicBrainz(luceneQuery, limit = 3).firstOrNull()
    }

    private fun searchDeezer(query: String, limit: Int): List<OpenTrackMetadataDto> {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val url = "$DEEZER_SEARCH_URL?q=$encodedQuery&limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", CLIENT_USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Deezer search failed (HTTP ${response.code}): ${raw.trim().take(240)}")
            }
            return parseDeezerSearchResponse(raw)
        }
    }

    private fun searchMusicBrainz(query: String, limit: Int): List<OpenTrackMetadataDto> {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val url = "$MUSICBRAINZ_RECORDING_URL?query=$encodedQuery&fmt=json&limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", CLIENT_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("MusicBrainz search failed (HTTP ${response.code}): ${raw.trim().take(240)}")
            }
            return parseMusicBrainzSearchResponse(raw)
        }
    }

    internal fun parseDeezerSearchResponse(rawJson: String): List<OpenTrackMetadataDto> {
        if (rawJson.isBlank()) return emptyList()
        val root = JSONObject(rawJson)
        val errorObj = root.optJSONObject("error")
        if (errorObj != null) {
            val msg = errorObj.optString("message").ifBlank { "Deezer API error" }
            val code = errorObj.optInt("code", 0)
            throw IOException("Deezer error ($code): $msg")
        }
        val items = root.optJSONArray("data") ?: return emptyList()
        val results = ArrayList<OpenTrackMetadataDto>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val rawId = item.opt("id")?.toString()?.trim().orEmpty()
            val title = item.optString("title").trim()
            if (rawId.isBlank() || title.isBlank()) continue

            val durationSec = item.optLong("duration", 0L).coerceAtLeast(0L)
            val artistName = item.optJSONObject("artist")
                ?.optString("name")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "Artista desconocido"

            val albumObj = item.optJSONObject("album")
            val albumTitle = albumObj?.optString("title")?.trim().orEmpty()
            val artworkUrl = listOf("cover_xl", "cover_big", "cover_medium", "cover")
                .firstNotNullOfOrNull { key ->
                    albumObj?.optString(key)?.trim()?.takeIf { it.isNotBlank() }
                }

            val isrc = item.optString("isrc").trim().takeIf { it.isNotBlank() }

            results += OpenTrackMetadataDto(
                id = "dz_$rawId",
                rawId = rawId,
                source = OpenCatalogSource.DEEZER,
                title = title,
                artist = artistName,
                album = albumTitle,
                durationMs = durationSec * 1000L,
                artworkUrl = artworkUrl,
                isrc = isrc
            )
        }
        return results
    }

    internal fun parseDeezerTrackDetailIsrc(rawJson: String): String? {
        if (rawJson.isBlank()) return null
        val root = JSONObject(rawJson)
        if (root.has("error")) return null
        return root.optString("isrc").trim().takeIf { it.isNotBlank() }
    }

    internal fun parseMusicBrainzSearchResponse(rawJson: String): List<OpenTrackMetadataDto> {
        if (rawJson.isBlank()) return emptyList()
        val root = JSONObject(rawJson)
        val recordings = root.optJSONArray("recordings") ?: return emptyList()
        val results = ArrayList<OpenTrackMetadataDto>(recordings.length())

        for (i in 0 until recordings.length()) {
            val rec = recordings.optJSONObject(i) ?: continue
            val mbid = rec.optString("id").trim()
            val title = rec.optString("title").trim()
            if (mbid.isBlank() || title.isBlank()) continue

            val durationMs = rec.optLong("length", 0L).coerceAtLeast(0L)

            val artistCredits = rec.optJSONArray("artist-credit")
            val artistName = buildString {
                if (artistCredits != null) {
                    for (a in 0 until artistCredits.length()) {
                        val credit = artistCredits.optJSONObject(a) ?: continue
                        val partName = credit.optString("name").trim().ifBlank {
                            credit.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
                        }
                        if (partName.isNotBlank()) {
                            append(partName)
                            append(credit.optString("joinphrase"))
                        }
                    }
                }
            }.trim().ifBlank { "Artista desconocido" }

            val isrcArr = rec.optJSONArray("isrcs")
            val isrc = if (isrcArr != null && isrcArr.length() > 0) {
                isrcArr.optString(0).trim().takeIf { it.isNotBlank() }
            } else {
                null
            }

            val releases = rec.optJSONArray("releases")
            val firstRelease = releases?.optJSONObject(0)
            val releaseMbid = firstRelease?.optString("id")?.trim()?.takeIf { it.isNotBlank() }
            val albumTitle = firstRelease?.optString("title")?.trim().orEmpty()
            val coverArtUrl = releaseMbid?.let { "$COVER_ART_ARCHIVE_BASE/$it/front-500" }

            results += OpenTrackMetadataDto(
                id = "mb_$mbid",
                rawId = mbid,
                source = OpenCatalogSource.MUSICBRAINZ,
                title = title,
                artist = artistName,
                album = albumTitle,
                durationMs = durationMs,
                artworkUrl = coverArtUrl,
                isrc = isrc
            )
        }
        return results
    }

    companion object {
        const val DEEZER_SEARCH_URL = "https://api.deezer.com/search"
        const val DEEZER_TRACK_URL = "https://api.deezer.com/track"
        const val MUSICBRAINZ_RECORDING_URL = "https://musicbrainz.org/ws/2/recording/"
        const val COVER_ART_ARCHIVE_BASE = "https://coverartarchive.org/release"
        const val CLIENT_USER_AGENT = "Vixy/1.0 (open-source-music-client)"
    }
}

class OpenMetadataProvider(
    private val apiService: OpenCatalogApiService
) : MetadataProvider {

    override suspend fun searchTracks(query: String, limit: Int): List<VixyTrack> {
        if (query.isBlank()) return emptyList()

        return apiService.search(query = query.trim(), limit = limit)
            .map { dto ->
                val cleanTitle = cleanTrackTitle(dto.title)
                val primaryArtist = dto.artist.ifBlank { "Artista desconocido" }

                VixyTrack(
                    id = dto.id,
                    spotifyId = null,
                    isrc = dto.isrc,
                    title = cleanTitle.ifBlank { dto.title },
                    artist = primaryArtist,
                    album = dto.album.ifBlank {
                        if (dto.source == OpenCatalogSource.MUSICBRAINZ) "MusicBrainz" else "Deezer"
                    },
                    durationMs = dto.durationMs,
                    artworkUrl = dto.artworkUrl,
                    sourceType = AudioSourceType.STREAM
                )
            }
    }

    suspend fun enrichTrackDetails(track: VixyTrack): VixyTrack {
        if (!track.isrc.isNullOrBlank() && !track.artworkUrl.isNullOrBlank()) {
            return track
        }
        val deezerIsrc = if (track.isrc.isNullOrBlank() && track.id.startsWith("dz_")) {
            runCatching { apiService.fetchDeezerTrackIsrc(track.id.removePrefix("dz_")) }.getOrNull()
        } else {
            null
        }
        val effectiveIsrc = track.isrc?.takeIf { it.isNotBlank() } ?: deezerIsrc
        if (!effectiveIsrc.isNullOrBlank() && !track.artworkUrl.isNullOrBlank()) {
            return track.copy(isrc = effectiveIsrc)
        }
        val canonical = runCatching {
            apiService.resolveCanonicalMetadata(track.title, track.artist)
        }.getOrNull() ?: return track.copy(isrc = effectiveIsrc)

        return track.copy(
            isrc = effectiveIsrc ?: canonical.isrc,
            artworkUrl = track.artworkUrl ?: canonical.artworkUrl
        )
    }

    private fun cleanTrackTitle(raw: String): String {
        return raw
            .replace(Regex("\\s*\\((official video|official audio|remastered.*|live.*)\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\[(official video|official audio|remastered.*|live.*)\\]", RegexOption.IGNORE_CASE), "")
            .trim()
    }
}
