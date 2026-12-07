package com.example.data.source

import com.example.data.model.AudioSourceType
import com.example.data.model.CatalogSearchResult
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteArtistProfile
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.Track

/**
 * Decoupled provider contract for plugging in local scanners, pure-Kotlin InnerTube clients,
 * or free online catalogs without coupling VixyPlaybackService or UI to any backend.
 */
interface AudioSourceProvider {
    val providerId: String
    val displayName: String
    val sourceType: AudioSourceType
    val supportsRemoteSearch: Boolean get() = false

    suspend fun fetchTracks(): List<Track>

    /**
     * Paginated, cancellable song search across this audio source.
     * Implementations must execute off the Main thread and respect coroutine cancellation.
     */
    suspend fun search(query: String, pageToken: String? = null): SearchResultPage {
        val normalized = query.trim().lowercase()
        val items = if (normalized.isEmpty()) {
            fetchTracks()
        } else {
            fetchTracks().filter { track ->
                track.title.lowercase().contains(normalized) ||
                    track.artist.lowercase().contains(normalized) ||
                    track.album.lowercase().contains(normalized)
            }
        }
        return SearchResultPage(
            query = query,
            items = items,
            nextPageToken = null,
            providerId = providerId
        )
    }

    /**
     * Searches songs, artists, albums, and playlists with optional filter scoping.
     */
    suspend fun searchCatalog(
        query: String,
        filter: RemoteSearchFilter = RemoteSearchFilter.ALL,
        pageToken: String? = null
    ): CatalogSearchResult {
        val page = search(query, pageToken)
        return CatalogSearchResult(
            query = page.query,
            filter = filter,
            songs = if (filter == RemoteSearchFilter.ALBUMS ||
                filter == RemoteSearchFilter.PLAYLISTS ||
                filter == RemoteSearchFilter.ARTISTS
            ) {
                emptyList()
            } else {
                page.items
            },
            collections = page.collections,
            artists = page.artists,
            nextPageToken = page.nextPageToken,
            providerId = page.providerId
        )
    }

    /**
     * Fetches curated mixes, albums, and playlists for the Home "Explorar" screen.
     */
    suspend fun fetchExploreMixes(): List<RecommendedPlaylist> = emptyList()

    /**
     * Resolves tracks inside a remote album or playlist identified by [browseId].
     */
    suspend fun fetchCollectionTracks(browseId: String): List<Track> = emptyList()

    /**
     * Fetches remote artist portrait, top songs, and albums ("Lanzamientos").
     */
    suspend fun fetchArtistProfile(browseId: String?, artistName: String): RemoteArtistProfile? = null

    /**
     * Fetches the complete remote catalog of songs for an artist across their official
     * Songs shelf, discography releases, and paginated song search.
     */
    suspend fun fetchAllArtistSongs(
        artistName: String,
        browseId: String? = null,
        songsBrowseId: String? = null,
        songsBrowseParams: String? = null,
        releases: List<RemoteMusicCollection> = emptyList(),
        seedTracks: List<Track> = emptyList()
    ): List<Track> = emptyList()

    /**
     * Resolves a lazy or expiring track URI into a direct HTTP/content audio stream
     * (preferring Opus / M4A) compatible with Media3 ExoPlayer and SimpleCache.
     */
    suspend fun resolvePlayableStream(track: Track): ResolvedAudioStream {
        return ResolvedAudioStream(
            trackId = track.id,
            streamUrl = track.uri,
            codec = track.codec,
            bitrateKbps = track.bitrateKbps ?: 192,
            sampleRateHz = track.sampleRateHz,
            expiresAtMs = Long.MAX_VALUE
        )
    }

    fun invalidateCachedStream(trackId: String, failedStreamUrl: String? = null) = Unit
}
