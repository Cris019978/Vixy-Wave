package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.model.AudioSourceType
import com.example.data.model.Track

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: String,
    val artworkUri: String?,
    val sourceType: String,
    val codec: String,
    val bitrateKbps: Int?,
    val sampleRateHz: Int?,
    val providerId: String,
    val isCachedOffline: Boolean,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val isFavorite: Boolean = false
) {
    fun toDomain(): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        uri = uri,
        artworkUri = artworkUri,
        sourceType = runCatching { AudioSourceType.valueOf(sourceType) }
            .getOrDefault(AudioSourceType.REMOTE_FREE),
        codec = codec,
        bitrateKbps = bitrateKbps,
        sampleRateHz = sampleRateHz,
        providerId = providerId,
        isCachedOffline = isCachedOffline,
        playCount = playCount,
        lastPlayedAtMs = lastPlayedAtMs,
        isFavorite = isFavorite
    )

    companion object {
        fun fromDomain(track: Track): TrackEntity = TrackEntity(
            id = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            uri = track.uri,
            artworkUri = track.artworkUri,
            sourceType = track.sourceType.name,
            codec = track.codec,
            bitrateKbps = track.bitrateKbps,
            sampleRateHz = track.sampleRateHz,
            providerId = track.providerId,
            isCachedOffline = track.isCachedOffline,
            playCount = track.playCount,
            lastPlayedAtMs = track.lastPlayedAtMs,
            isFavorite = track.isFavorite
        )
    }
}
