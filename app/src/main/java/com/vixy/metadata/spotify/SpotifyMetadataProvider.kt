package com.vixy.metadata.spotify

import com.example.BuildConfig
import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.MetadataProvider
import com.vixy.core.model.VixyTrack
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

// DTOs representativos de la respuesta de Spotify Web API
data class SpotifyImageDto(val url: String, val width: Int?, val height: Int?)
data class SpotifyArtistDto(val name: String)
data class SpotifyAlbumDto(val name: String, val images: List<SpotifyImageDto>)
data class SpotifyExternalIdsDto(val isrc: String?)
data class SpotifyTrackDto(
    val id: String,
    val name: String,
    val duration_ms: Long,
    val artists: List<SpotifyArtistDto>,
    val album: SpotifyAlbumDto,
    val external_ids: SpotifyExternalIdsDto? = null
)

interface SpotifyApiService {
    suspend fun search(query: String, type: String = "track", limit: Int = 20): List<SpotifyTrackDto>
}

class SpotifyCredentialsMissingException(
    debugDetails: String = ""
) : IOException(
    "Configura SPOTIFY_CLIENT_ID y SPOTIFY_CLIENT_SECRET en Secrets para buscar en Spotify.$debugDetails"
)

class SpotifyApiAuthException(
    val statusCode: Int,
    val responseBody: String? = null,
    message: String = "Spotify rechazó la autorización (HTTP $statusCode)."
) : IOException(message)

/**
 * Decoupled OkHttp implementation of [SpotifyApiService] using Spotify Web API Client Credentials.
 * Reads credentials directly from the module [BuildConfig] (`com.example.BuildConfig`).
 */
class OkHttpSpotifyApiService(
    private val httpClient: OkHttpClient,
    private val clientIdProvider: () -> String = { BuildConfig.SPOTIFY_CLIENT_ID },
    private val clientSecretProvider: () -> String = { BuildConfig.SPOTIFY_CLIENT_SECRET },
    private val isDebugProvider: () -> Boolean = { BuildConfig.DEBUG }
) : SpotifyApiService {

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var tokenExpiresAtMs: Long = 0L

    override suspend fun search(query: String, type: String, limit: Int): List<SpotifyTrackDto> {
        val token = getOrFetchAccessToken()
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val safeLimit = limit.coerceIn(1, 50)
        val url = "https://api.spotify.com/v1/search?q=$encodedQuery&type=$type&limit=$safeLimit"

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (response.code == 401) {
                cachedToken = null
                tokenExpiresAtMs = 0L
                val freshToken = getOrFetchAccessToken()
                val retryReq = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $freshToken")
                    .get()
                    .build()
                httpClient.newCall(retryReq).execute().use { retryResp ->
                    if (retryResp.code in setOf(400, 401, 403)) {
                        val errBody = retryResp.body?.string().orEmpty().trim().take(300)
                        throw SpotifyApiAuthException(retryResp.code, responseBody = errBody)
                    }
                    if (!retryResp.isSuccessful) {
                        val errBody = retryResp.body?.string().orEmpty().trim().take(300)
                        throw IOException("Spotify search failed (HTTP ${retryResp.code}): $errBody")
                    }
                    return parseTracksResponse(retryResp.body?.string().orEmpty())
                }
            }
            if (response.code == 403) {
                val errBody = response.body?.string().orEmpty().trim().take(300)
                throw SpotifyApiAuthException(response.code, responseBody = errBody)
            }
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty().trim().take(300)
                throw IOException("Spotify search failed (HTTP ${response.code}): $errBody")
            }
            return parseTracksResponse(response.body?.string().orEmpty())
        }
    }

    @Synchronized
    private fun getOrFetchAccessToken(): String {
        val now = System.currentTimeMillis()
        val current = cachedToken
        if (!current.isNullOrBlank() && now < tokenExpiresAtMs) {
            return current
        }

        val clientId = clientIdProvider().trim().trim('"', '\'')
        val clientSecret = clientSecretProvider().trim().trim('"', '\'')
        val idMissing = clientId.isEmpty() ||
            clientId.equals("SPOTIFY_CLIENT_ID_PLACEHOLDER", ignoreCase = true)
        val secretMissing = clientSecret.isEmpty() ||
            clientSecret.equals("SPOTIFY_CLIENT_SECRET_PLACEHOLDER", ignoreCase = true)
        if (idMissing || secretMissing) {
            val debugDetails = if (isDebugProvider()) {
                val idState = when {
                    clientId.isEmpty() -> "vacío"
                    clientId.equals("SPOTIFY_CLIENT_ID_PLACEHOLDER", ignoreCase = true) -> "PLACEHOLDER"
                    else -> "OK (len=${clientId.length})"
                }
                val secretState = when {
                    clientSecret.isEmpty() -> "vacío"
                    clientSecret.equals("SPOTIFY_CLIENT_SECRET_PLACEHOLDER", ignoreCase = true) -> "PLACEHOLDER"
                    else -> "OK (len=${clientSecret.length})"
                }
                "\n[DEBUG] BuildConfig(${BuildConfig.APPLICATION_ID}): SPOTIFY_CLIENT_ID=$idState, SPOTIFY_CLIENT_SECRET=$secretState"
            } else {
                ""
            }
            throw SpotifyCredentialsMissingException(debugDetails)
        }

        val encodedAuth = Credentials.basic(clientId, clientSecret, Charsets.UTF_8)

        val body = FormBody.Builder()
            .add("grant_type", "client_credentials")
            .build()

        val request = Request.Builder()
            .url("https://accounts.spotify.com/api/token")
            .header("Authorization", encodedAuth)
            .post(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (response.code in setOf(400, 401, 403)) {
                throw SpotifyApiAuthException(
                    statusCode = response.code,
                    responseBody = raw.trim().take(300)
                )
            }
            if (!response.isSuccessful) {
                throw IOException("accounts.spotify.com/api/token HTTP ${response.code}: ${raw.trim().take(300)}")
            }
            val json = JSONObject(raw)
            val accessToken = json.optString("access_token")
            if (accessToken.isBlank()) {
                throw IOException("Spotify access token missing in response")
            }
            val expiresInSec = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
            cachedToken = accessToken
            tokenExpiresAtMs = System.currentTimeMillis() + (expiresInSec - 30L) * 1000L
            return accessToken
        }
    }

    internal fun parseTracksResponse(rawJson: String): List<SpotifyTrackDto> {
        if (rawJson.isBlank()) return emptyList()
        val root = JSONObject(rawJson)
        val tracksObj = root.optJSONObject("tracks") ?: return emptyList()
        val items = tracksObj.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<SpotifyTrackDto>(items.length())

        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            val name = item.optString("name").trim()
            if (id.isBlank() || name.isBlank()) continue
            val durationMs = item.optLong("duration_ms", 0L).coerceAtLeast(0L)

            val artistsArr = item.optJSONArray("artists")
            val artists = buildList {
                if (artistsArr != null) {
                    for (a in 0 until artistsArr.length()) {
                        val artistName = artistsArr.optJSONObject(a)?.optString("name")?.trim()
                        if (!artistName.isNullOrBlank()) {
                            add(SpotifyArtistDto(artistName))
                        }
                    }
                }
            }

            val albumObj = item.optJSONObject("album")
            val albumName = albumObj?.optString("name")?.trim().orEmpty()
            val imagesArr = albumObj?.optJSONArray("images")
            val images = buildList {
                if (imagesArr != null) {
                    for (im in 0 until imagesArr.length()) {
                        val imgObj = imagesArr.optJSONObject(im) ?: continue
                        val imgUrl = imgObj.optString("url").trim()
                        if (imgUrl.isNotBlank()) {
                            add(
                                SpotifyImageDto(
                                    url = imgUrl,
                                    width = imgObj.optInt("width", 0).takeIf { it > 0 },
                                    height = imgObj.optInt("height", 0).takeIf { it > 0 }
                                )
                            )
                        }
                    }
                }
            }

            val isrc = item.optJSONObject("external_ids")
                ?.optString("isrc")
                ?.trim()
                ?.takeIf { it.isNotBlank() }

            result += SpotifyTrackDto(
                id = id,
                name = name,
                duration_ms = durationMs,
                artists = artists,
                album = SpotifyAlbumDto(name = albumName, images = images),
                external_ids = isrc?.let { SpotifyExternalIdsDto(it) }
            )
        }
        return result
    }
}

class SpotifyMetadataProvider(
    private val apiService: SpotifyApiService
) : MetadataProvider {

    override suspend fun searchTracks(query: String, limit: Int): List<VixyTrack> {
        if (query.isBlank()) return emptyList()

        return apiService.search(query = query.trim(), limit = limit)
            .map { dto ->
                val cleanTitle = cleanTrackTitle(dto.name)
                val primaryArtist = dto.artists.firstOrNull()?.name ?: "Artista desconocido"
                val bestArtwork = dto.album.images.maxByOrNull { it.width ?: 0 }?.url

                VixyTrack(
                    id = "sp_${dto.id}",
                    spotifyId = dto.id,
                    isrc = dto.external_ids?.isrc,
                    title = cleanTitle,
                    artist = primaryArtist,
                    album = dto.album.name,
                    durationMs = dto.duration_ms,
                    artworkUrl = bestArtwork,
                    sourceType = AudioSourceType.STREAM
                )
            }
    }

    private fun cleanTrackTitle(raw: String): String {
        return raw
            .replace(Regex("\\s*\\((official video|official audio|remastered.*|live.*)\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\[(official video|official audio|remastered.*|live.*)\\]", RegexOption.IGNORE_CASE), "")
            .trim()
    }
}
