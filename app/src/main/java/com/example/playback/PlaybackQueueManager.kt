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
    private const val EXTRA_DURATION_MS = "vixy_duration_ms"
    private const val EXTRA_URI_STRING = "vixy_uri_string"
    private const val EXTRA_IS_CACHED = "vixy_is_cached"
    private const val EXTRA_IS_FAVORITE = "vixy_is_favorite"

    fun toMediaItem(track: Track): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_SOURCE_TYPE, track.sourceType.name)
            putString(EXTRA_CODEC, track.codec)
            track.bitrateKbps?.let { putInt(EXTRA_BITRATE, it) }
            track.sampleRateHz?.let { putInt(EXTRA_SAMPLE_RATE, it) }
            putString(EXTRA_PROVIDER_ID, track.providerId)
            putLong(EXTRA_DURATION_MS, track.durationMs)
            putString(EXTRA_URI_STRING, track.uri)
            putBoolean(EXTRA_IS_CACHED, track.isCachedOffline)
            putBoolean(EXTRA_IS_FAVORITE, track.isFavorite)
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

    const val MAX_PLAYER_QUEUE_WINDOW = 60

    data class QueueWindow(
        val windowTracks: List<Track>,
        val windowStartIndex: Int,
        val targetIndexInWindow: Int
    )

    fun buildQueueWindow(
        tracks: List<Track>,
        targetIndex: Int,
        maxItems: Int = MAX_PLAYER_QUEUE_WINDOW
    ): QueueWindow {
        if (tracks.isEmpty()) return QueueWindow(emptyList(), 0, 0)
        val safeMax = maxItems.coerceAtLeast(1)
        val safeTarget = targetIndex.coerceIn(0, tracks.lastIndex)
        if (tracks.size <= safeMax) {
            return QueueWindow(
                windowTracks = tracks,
                windowStartIndex = 0,
                targetIndexInWindow = safeTarget
            )
        }
        val lookbehind = (safeMax / 6).coerceAtMost(10)
        val maxStart = (tracks.size - safeMax).coerceAtLeast(0)
        val start = (safeTarget - lookbehind).coerceIn(0, maxStart)
        val endExclusive = (start + safeMax).coerceAtMost(tracks.size)
        return QueueWindow(
            windowTracks = tracks.subList(start, endExclusive),
            windowStartIndex = start,
            targetIndexInWindow = safeTarget - start
        )
    }

    fun toMediaItems(tracks: List<Track>): List<MediaItem> = tracks.map(::toMediaItem)

    fun toTrack(mediaItem: MediaItem?): Track? {
        mediaItem ?: return null
        val id = mediaItem.mediaId.ifBlank { return null }
        val md = mediaItem.mediaMetadata
        val extras = md.extras
        val sourceRaw = extras?.getString(EXTRA_SOURCE_TYPE).orEmpty()
        val sourceType = runCatching { AudioSourceType.valueOf(sourceRaw) }
            .getOrDefault(AudioSourceType.REMOTE_FREE)
        val uriString = extras?.getString(EXTRA_URI_STRING)
            ?: mediaItem.localConfiguration?.uri?.toString()
            ?: ""
        if (uriString.isBlank()) return null

        val bitrate = extras?.takeIf { it.containsKey(EXTRA_BITRATE) }?.getInt(EXTRA_BITRATE)
        val sampleRate = extras?.takeIf { it.containsKey(EXTRA_SAMPLE_RATE) }?.getInt(EXTRA_SAMPLE_RATE)

        return Track(
            id = id,
            title = md.title?.toString().orEmpty().ifBlank { "Sin título" },
            artist = md.artist?.toString().orEmpty().ifBlank { "Artista desconocido" },
            album = md.albumTitle?.toString().orEmpty().ifBlank { "Vixy" },
            durationMs = extras?.getLong(EXTRA_DURATION_MS, 0L) ?: 0L,
            uri = uriString,
            artworkUri = md.artworkUri?.toString(),
            sourceType = sourceType,
            codec = extras?.getString(EXTRA_CODEC) ?: "AUDIO",
            bitrateKbps = bitrate,
            sampleRateHz = sampleRate,
            providerId = extras?.getString(EXTRA_PROVIDER_ID) ?: "local",
            isCachedOffline = extras?.getBoolean(EXTRA_IS_CACHED, false) ?: false,
            isFavorite = extras?.getBoolean(EXTRA_IS_FAVORITE, false) ?: false
        )
    }

    fun extractSourceType(mediaItem: MediaItem?): AudioSourceType {
        val raw = mediaItem?.mediaMetadata?.extras?.getString(EXTRA_SOURCE_TYPE)
        return runCatching { AudioSourceType.valueOf(raw.orEmpty()) }
            .getOrDefault(AudioSourceType.REMOTE_FREE)
    }
}
