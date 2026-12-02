package com.example.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.example.data.model.AudioSourceType
import com.example.data.model.Track

/**
 * Maps unified Vixy Track models into Media3 MediaItems while assigning a stable
 * [MediaItem.Builder.setCustomCacheKey] so SimpleCache stores audio bytes under
 * Track.id even when remote stream URLs expire and regenerate.
 */
@OptIn(UnstableApi::class)
object PlaybackQueueManager {

    private const val EXTRA_SOURCE_TYPE = "vixy_source_type"
    private const val EXTRA_CODEC = "vixy_codec"
    private const val EXTRA_BITRATE = "vixy_bitrate"
    private const val EXTRA_SAMPLE_RATE = "vixy_sample_rate"
    private const val EXTRA_PROVIDER_ID = "vixy_provider_id"

    fun toMediaItem(track: Track): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_SOURCE_TYPE, track.sourceType.name)
            putString(EXTRA_CODEC, track.codec)
            track.bitrateKbps?.let { putInt(EXTRA_BITRATE, it) }
            track.sampleRateHz?.let { putInt(EXTRA_SAMPLE_RATE, it) }
            putString(EXTRA_PROVIDER_ID, track.providerId)
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(track.artworkUri?.toUri())
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id)
            .setCustomCacheKey(track.id)
            .setUri(track.parsedUri())
            .setMediaMetadata(metadata)
            .build()
    }

    fun toMediaItems(tracks: List<Track>): List<MediaItem> = tracks.map(::toMediaItem)

    fun extractSourceType(mediaItem: MediaItem?): AudioSourceType {
        val raw = mediaItem?.mediaMetadata?.extras?.getString(EXTRA_SOURCE_TYPE)
        return runCatching { AudioSourceType.valueOf(raw.orEmpty()) }
            .getOrDefault(AudioSourceType.REMOTE_FREE)
    }
}
