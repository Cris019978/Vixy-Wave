package com.example.data.model

/**
 * Domain model representing a user-created playlist stored locally in Room.
 */
data class UserPlaylist(
    val id: String,
    val name: String,
    val tracks: List<Track>,
    val createdAtMs: Long,
    val updatedAtMs: Long
) {
    val trackCount: Int
        get() = tracks.size

    val artworkUri: String?
        get() = tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
}
