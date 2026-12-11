package com.vixy.core.model

enum class AudioSourceType {
    LOCAL,
    STREAM,
    DOWNLOADED
}

data class VixyTrack(
    val id: String,
    val spotifyId: String? = null,
    val isrc: String? = null,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artworkUrl: String? = null,
    val sourceType: AudioSourceType = AudioSourceType.STREAM,
    val localUri: String? = null
)

data class AudioStreamCandidate(
    val title: String,
    val uploader: String,
    val durationMs: Long,
    val streamUrl: String,
    val bitrateKbps: Int,
    val codec: String, // e.g., "Opus", "AAC", "FLAC"
    val mimeType: String? = null,
    val isLossless: Boolean = false
)

sealed interface ResolvedAudio {
    data class Ready(
        val uriOrUrl: String,
        val qualityLabel: String, // e.g., "Local", "FLAC", "Opus 160k"
        val isLossless: Boolean,
        val headers: Map<String, String> = emptyMap()
    ) : ResolvedAudio

    data class Unavailable(val reason: String) : ResolvedAudio
}

interface MetadataProvider {
    suspend fun searchTracks(query: String, limit: Int = 20): List<VixyTrack>
}

fun interface AudioResolver {
    suspend fun resolve(track: VixyTrack): ResolvedAudio?
}
