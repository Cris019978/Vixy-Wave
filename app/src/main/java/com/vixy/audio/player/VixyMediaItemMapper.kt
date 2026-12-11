package com.vixy.audio.player

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.VixyTrack
import java.util.Collections

/**
 * Maps decoupled [VixyTrack] domain models to Media3 [MediaItem]s using the lazy `vixy-track://`
 * scheme and a stable `customCacheKey = track.id`, while storing full fallback metadata inside
 * [MediaMetadata.extras].
 */
@OptIn(UnstableApi::class)
object VixyMediaItemMapper {

    const val SCHEME_VIXY_TRACK = "vixy-track"

    private const val EXTRA_SPOTIFY_ID = "vixy_mod_spotify_id"
    private const val EXTRA_ISRC = "vixy_mod_isrc"
    private const val EXTRA_DURATION_MS = "vixy_mod_duration_ms"
    private const val EXTRA_SOURCE_TYPE = "vixy_mod_source_type"
    private const val EXTRA_LOCAL_URI = "vixy_mod_local_uri"

    fun buildVirtualUri(trackId: String): Uri =
        Uri.Builder()
            .scheme(SCHEME_VIXY_TRACK)
            .authority("track")
            .appendPath(trackId)
            .build()

    fun toVirtualUriString(trackId: String): String =
        buildVirtualUri(trackId).toString()

    fun isVirtualTrackUri(uri: Uri?): Boolean =
        uri?.scheme.equals(SCHEME_VIXY_TRACK, ignoreCase = true)

    fun extractTrackId(uri: Uri?): String? {
        if (!isVirtualTrackUri(uri)) return null
        val pathSegment = uri?.lastPathSegment?.takeIf { it.isNotBlank() }
        if (pathSegment != null) return pathSegment
        return uri?.host?.takeIf { it.isNotBlank() && it != "track" }
    }

    fun toMediaItem(track: VixyTrack, registry: VixyTrackRegistry? = null): MediaItem {
        registry?.put(track)
        val extras = Bundle().apply {
            track.spotifyId?.let { putString(EXTRA_SPOTIFY_ID, it) }
            track.isrc?.let { putString(EXTRA_ISRC, it) }
            putLong(EXTRA_DURATION_MS, track.durationMs)
            putString(EXTRA_SOURCE_TYPE, track.sourceType.name)
            track.localUri?.let { putString(EXTRA_LOCAL_URI, it) }
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(track.artworkUrl?.takeIf { it.isNotBlank() }?.toUri())
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id)
            .setCustomCacheKey(track.id)
            .setUri(buildVirtualUri(track.id))
            .setMediaMetadata(metadata)
            .build()
    }

    fun toMediaItems(
        tracks: List<VixyTrack>,
        registry: VixyTrackRegistry? = null
    ): List<MediaItem> = tracks.map { toMediaItem(it, registry) }

    fun fromMediaItem(mediaItem: MediaItem?, registry: VixyTrackRegistry? = null): VixyTrack? {
        mediaItem ?: return null
        val id = mediaItem.mediaId.ifBlank {
            extractTrackId(mediaItem.localConfiguration?.uri).orEmpty()
        }.ifBlank { return null }

        registry?.get(id)?.let { return it }

        val metadata = mediaItem.mediaMetadata
        val extras = metadata.extras
        val sourceRaw = extras?.getString(EXTRA_SOURCE_TYPE).orEmpty()
        val sourceType = runCatching { AudioSourceType.valueOf(sourceRaw) }
            .getOrDefault(AudioSourceType.STREAM)

        return VixyTrack(
            id = id,
            spotifyId = extras?.getString(EXTRA_SPOTIFY_ID),
            isrc = extras?.getString(EXTRA_ISRC),
            title = metadata.title?.toString()?.takeIf { it.isNotBlank() } ?: "Sin título",
            artist = metadata.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Artista desconocido",
            album = metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() } ?: "Vixy",
            durationMs = extras?.getLong(EXTRA_DURATION_MS, 0L) ?: 0L,
            artworkUrl = metadata.artworkUri?.toString(),
            sourceType = sourceType,
            localUri = extras?.getString(EXTRA_LOCAL_URI)
        )
    }
}

/**
 * Bounded thread-safe in-memory registry allowing Media3 background DataSource threads
 * to retrieve the full [VixyTrack] domain object by `trackId`.
 */
class VixyTrackRegistry(maxEntries: Int = 512) {
    private val safeMax = maxEntries.coerceAtLeast(32)
    private val backingMap: MutableMap<String, VixyTrack> = Collections.synchronizedMap(
        object : LinkedHashMap<String, VixyTrack>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VixyTrack>?): Boolean {
                return size > safeMax
            }
        }
    )

    fun put(track: VixyTrack) {
        backingMap[track.id] = track
    }

    fun putAll(tracks: Iterable<VixyTrack>) {
        tracks.forEach { backingMap[it.id] = it }
    }

    fun get(trackId: String): VixyTrack? = backingMap[trackId]

    fun clear() {
        backingMap.clear()
    }
}
