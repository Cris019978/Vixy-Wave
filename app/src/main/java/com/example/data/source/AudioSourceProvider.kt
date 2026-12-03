package com.example.data.source

import com.example.data.model.AudioSourceType
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.Track

/**
 * Decoupled provider contract for plugging in local scanners, open-source extractors,
 * or free online catalogs without coupling VixyPlaybackService or UI to any backend.
 */
interface AudioSourceProvider {
    val providerId: String
    val displayName: String
    val sourceType: AudioSourceType
    val supportsRemoteSearch: Boolean get() = false

    suspend fun fetchTracks(): List<Track>

    /**
     * Paginated, cancellable search across this audio source.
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
     * Resolves a lazy or expiring track URI into a direct HTTP/content audio stream
     * compatible with Media3 ExoPlayer and SimpleCache.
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

    fun invalidateCachedStream(trackId: String) = Unit
}
