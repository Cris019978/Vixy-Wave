package com.vixy.metadata.spotify

import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.MetadataProvider
import com.vixy.core.model.VixyTrack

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
