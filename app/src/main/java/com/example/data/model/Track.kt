package com.example.data.model

import android.net.Uri
import androidx.core.net.toUri

enum class AudioSourceType {
    LOCAL,
    REMOTE_FREE
}

enum class SearchSourceMode(val key: String, val label: String) {
    YOUTUBE("youtube", "YouTube"),
    OPEN_CATALOG("open_catalog", "Deezer"),
    AUDIUS("audius", "Audius")
}

/**
 * Unified track domain model representing both device-local MediaStore files
 * and decoupled free online audio streams cached via Media3 SimpleCache.
 */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: String,
    val artworkUri: String? = null,
    val sourceType: AudioSourceType,
    val codec: String = "AUDIO",
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val providerId: String = "local_mediastore",
    val isCachedOffline: Boolean = false,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    val isFavorite: Boolean = false
) {
    fun parsedUri(): Uri = uri.toUri()

    fun parsedArtworkUri(): Uri? = artworkUri?.toUri()

    fun isLazyResolvable(): Boolean =
        uri.startsWith("vixy-yt://") || uri.startsWith("vixy-track://")

    fun isAudiusOrigin(): Boolean =
        sourceType == AudioSourceType.REMOTE_FREE &&
            (providerId == PROVIDER_AUDIUS || id.startsWith("aud_"))

    fun isOpenCatalogOrigin(): Boolean =
        sourceType == AudioSourceType.REMOTE_FREE &&
            !isAudiusOrigin() &&
            (providerId == PROVIDER_OPEN_METADATA ||
                providerId == LEGACY_PROVIDER_SPOTIFY ||
                id.startsWith("dz_") ||
                id.startsWith("mb_") ||
                id.startsWith("sp_") ||
                uri.startsWith("vixy-track://"))

    fun isYoutubeOrigin(): Boolean =
        sourceType == AudioSourceType.REMOTE_FREE && !isOpenCatalogOrigin() && !isAudiusOrigin()

    fun technicalSummary(): String {
        val origin = when {
            sourceType == AudioSourceType.LOCAL -> "LOCAL"
            isCachedOffline -> "CACHED OFFLINE"
            isAudiusOrigin() -> "AUDIUS"
            id.startsWith("mb_") -> "MUSICBRAINZ"
            isOpenCatalogOrigin() -> "DEEZER"
            providerId == PROVIDER_YOUTUBE -> "YT OPEN"
            else -> "STREAM"
        }
        val parts = buildList {
            add(origin)
            add(codec.uppercase())
            bitrateKbps?.takeIf { it > 0 }?.let { add("${it} kbps") }
            sampleRateHz?.takeIf { it > 0 }?.let {
                val khz = it / 1000.0
                val formatted = if (khz % 1.0 == 0.0) {
                    "${khz.toInt()} kHz"
                } else {
                    String.format(java.util.Locale.US, "%.1f kHz", khz)
                }
                add(formatted)
            }
        }
        return parts.joinToString(" · ")
    }

    fun technicalOriginLabel(): String {
        val origin = when {
            sourceType == AudioSourceType.LOCAL -> "LOCAL"
            isCachedOffline -> "CACHED"
            isAudiusOrigin() -> "AUDIUS"
            id.startsWith("mb_") -> "MUSICBRAINZ"
            isOpenCatalogOrigin() -> "DEEZER"
            providerId == PROVIDER_YOUTUBE -> "YT OPEN"
            else -> "STREAM"
        }
        return "$origin // ${codec.uppercase()}"
    }

    fun technicalQualityLabel(): String {
        val rate = sampleRateHz?.takeIf { it > 0 }?.let { hz ->
            val khz = hz / 1000.0
            if (khz % 1.0 == 0.0) "${khz.toInt()} kHz"
            else String.format(java.util.Locale.US, "%.1f kHz", khz)
        }
        val kbps = bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" }
        return listOfNotNull(rate, kbps).joinToString(" · ").ifEmpty { "AUDIO" }
    }

    companion object {
        const val PROVIDER_LOCAL = "local_mediastore"
        const val PROVIDER_YOUTUBE = "youtube_opensource"
        const val PROVIDER_OPEN_METADATA = "open_metadata"
        const val PROVIDER_AUDIUS = "audius_open"
        private const val LEGACY_PROVIDER_SPOTIFY = "spotify_metadata"
    }
}

typealias TrackItem = Track

enum class RemoteSearchFilter {
    ALL,
    SONGS,
    ALBUMS,
    ARTISTS,
    PLAYLISTS
}

enum class RemoteCollectionKind(val labelEs: String) {
    ALBUM("Álbum"),
    PLAYLIST("Playlist")
}

enum class ArtistOriginKind(val labelEs: String) {
    LOCAL("Perfil de Artista (Local)"),
    ONLINE("Perfil de Artista (Online)"),
    HYBRID("Perfil de Artista (Local/Híbrido)")
}

/**
 * Remote artist candidate returned by an [com.example.data.source.AudioSourceProvider].
 */
data class RemoteArtistResult(
    val id: String,
    val browseId: String? = null,
    val name: String,
    val subtitle: String = "Artista",
    val artworkUri: String? = null,
    val providerId: String
)

/**
 * Direct-access artist banner surfaced at the top of search results for exact or fuzzy matches.
 */
data class ArtistProfileShortcut(
    val name: String,
    val browseId: String? = null,
    val artworkUri: String? = null,
    val origin: ArtistOriginKind = ArtistOriginKind.ONLINE,
    val subtitle: String = origin.labelEs,
    val matchScore: Int = 0
)

/**
 * Remote artist discography & top songs fetched from InnerTube / NewPipe.
 */
data class RemoteArtistProfile(
    val name: String,
    val browseId: String? = null,
    val artworkUri: String? = null,
    val bannerUri: String? = null,
    val topSongs: List<Track> = emptyList(),
    val releases: List<RemoteMusicCollection> = emptyList(),
    val songsBrowseId: String? = null,
    val songsBrowseParams: String? = null
)

/**
 * Remote album or playlist returned by an [com.example.data.source.AudioSourceProvider]
 * with square high-resolution cover art and lazy browseId resolution.
 */
data class RemoteMusicCollection(
    val id: String,
    val browseId: String,
    val title: String,
    val subtitle: String,
    val artworkUri: String? = null,
    val kind: RemoteCollectionKind,
    val providerId: String
)

enum class SearchSectionKind {
    RELATED_ARTISTS,
    NEARBY_SONGS
}

/**
 * Unified catalog item for presenting section headers, songs, artists, albums, and playlists in search results.
 */
sealed interface CatalogSearchItem {
    val stableId: String

    data class SectionHeader(val kind: SearchSectionKind) : CatalogSearchItem {
        override val stableId: String get() = "hdr_${kind.name}"
    }

    data class Song(val track: Track) : CatalogSearchItem {
        override val stableId: String get() = "song_${track.id}"
    }

    data class Collection(val collection: RemoteMusicCollection) : CatalogSearchItem {
        override val stableId: String get() = "col_${collection.id}"
    }

    data class Artist(val artist: RemoteArtistResult) : CatalogSearchItem {
        override val stableId: String get() = "art_${artist.id}"
    }
}

/**
 * Paginated search response containing playable tracks, artists, and music collections.
 */
data class CatalogSearchResult(
    val query: String,
    val filter: RemoteSearchFilter = RemoteSearchFilter.ALL,
    val songs: List<Track> = emptyList(),
    val collections: List<RemoteMusicCollection> = emptyList(),
    val artists: List<RemoteArtistResult> = emptyList(),
    val nextPageToken: String? = null,
    val providerId: String
) {
    val hasMore: Boolean get() = !nextPageToken.isNullOrBlank()

    fun toDisplayItems(): List<CatalogSearchItem> =
        if (filter == RemoteSearchFilter.ARTISTS) {
            artists.map(CatalogSearchItem::Artist) +
                songs.map(CatalogSearchItem::Song) +
                collections.map(CatalogSearchItem::Collection)
        } else {
            songs.map(CatalogSearchItem::Song) +
                collections.map(CatalogSearchItem::Collection) +
                artists.map(CatalogSearchItem::Artist)
        }
}

/**
 * Paginated search response returned by any [com.example.data.source.AudioSourceProvider].
 */
data class SearchResultPage(
    val query: String,
    val items: List<Track>,
    val nextPageToken: String? = null,
    val providerId: String,
    val collections: List<RemoteMusicCollection> = emptyList(),
    val artists: List<RemoteArtistResult> = emptyList(),
    val artistShortcut: ArtistProfileShortcut? = null,
    val artistShortcuts: List<ArtistProfileShortcut> = listOfNotNull(artistShortcut)
) {
    val hasMore: Boolean get() = !nextPageToken.isNullOrBlank()

    fun toCatalogItems(filter: RemoteSearchFilter = RemoteSearchFilter.ALL): List<CatalogSearchItem> {
        val fallbackArt = items.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
        val effectiveShortcuts = artistShortcuts.ifEmpty { listOfNotNull(artistShortcut) }
        val shortcutItems = effectiveShortcuts.map { shortcut ->
            val cleanKey = shortcut.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")
            CatalogSearchItem.Artist(
                RemoteArtistResult(
                    id = "shortcut_${cleanKey}_${shortcut.browseId ?: "local"}",
                    name = shortcut.name,
                    subtitle = shortcut.subtitle,
                    browseId = shortcut.browseId,
                    artworkUri = shortcut.artworkUri ?: fallbackArt,
                    providerId = if (shortcut.origin == ArtistOriginKind.LOCAL) "local_mediastore" else providerId
                )
            )
        }
        val seenArtistNames = effectiveShortcuts
            .map { it.name.trim().lowercase() }
            .toMutableSet()
        val extraRemoteArtists = artists
            .filter { artist ->
                val norm = artist.name.trim().lowercase()
                norm.isNotBlank() && seenArtistNames.add(norm)
            }
            .map(CatalogSearchItem::Artist)

        val orderedArtists = (shortcutItems + extraRemoteArtists).let { list ->
            if (filter == RemoteSearchFilter.ALL) list.take(6) else list
        }

        return if (filter == RemoteSearchFilter.ARTISTS) {
            orderedArtists +
                items.map(CatalogSearchItem::Song) +
                collections.map(CatalogSearchItem::Collection)
        } else {
            val out = mutableListOf<CatalogSearchItem>()
            if (orderedArtists.isNotEmpty()) {
                out += CatalogSearchItem.SectionHeader(SearchSectionKind.RELATED_ARTISTS)
                out += orderedArtists
            }
            if (items.isNotEmpty()) {
                if (orderedArtists.isNotEmpty()) {
                    out += CatalogSearchItem.SectionHeader(SearchSectionKind.NEARBY_SONGS)
                }
                out += items.map(CatalogSearchItem::Song)
            }
            out += collections.map(CatalogSearchItem::Collection)
            out
        }
    }
}

/**
 * Resolved playable audio endpoint returned right before Media3 playback or caching.
 */
data class ResolvedAudioStream(
    val trackId: String,
    val streamUrl: String,
    val codec: String,
    val bitrateKbps: Int,
    val sampleRateHz: Int? = 44100,
    val expiresAtMs: Long = System.currentTimeMillis() + DEFAULT_STREAM_TTL_MS,
    val requiredUserAgent: String? = null
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs

    companion object {
        const val DEFAULT_STREAM_TTL_MS = 90L * 60L * 1000L
    }
}

/**
 * Typed remote extraction/network failures translated into clean user-facing messages.
 */
sealed class RemoteSourceError(val userMessage: String, cause: Throwable? = null) :
    Exception(userMessage, cause) {

    class NetworkUnavailable(cause: Throwable? = null) :
        RemoteSourceError("Sin conexión o tiempo de espera agotado. Reintenta.", cause)

    class RateLimited(cause: Throwable? = null) :
        RemoteSourceError("Fuente saturada temporalmente (HTTP 429). Espera unos segundos.", cause)

    class ExtractionChanged(cause: Throwable? = null) :
        RemoteSourceError("No se pudo extraer este audio en este momento. Reintenta.", cause)

    class NoPlayableStream(cause: Throwable? = null) :
        RemoteSourceError("No se encontró un stream de audio compatible para esta pista.", cause)

    class RestrictedContent(cause: Throwable? = null) :
        RemoteSourceError(
            "YouTube bloqueó temporalmente esta pista o requiere verificación. Prueba otra fuente o reintenta.",
            cause
        )

    class ConfigurationRequired(message: String, cause: Throwable? = null) :
        RemoteSourceError(message, cause)
}

/**
 * Reactive UI state driving search results and MorphingLoaderView visibility.
 */
sealed interface RemoteLoadState<out T> {
    data object Idle : RemoteLoadState<Nothing>
    data class Loading(val isPagination: Boolean = false) : RemoteLoadState<Nothing>
    data class Success<T>(val data: T) : RemoteLoadState<T>
    data class Empty(val query: String) : RemoteLoadState<Nothing>
    data class Error(val error: RemoteSourceError, val canRetry: Boolean = true) :
        RemoteLoadState<Nothing>
}

/**
 * Curated system-recommended playlist/mix generated dynamically from SearchExtractor
 * and/or the user's local library, rendered as ordered rounded-square cards on Home.
 */
data class RecommendedPlaylist(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val artworkUri: String?,
    val tracks: List<Track>,
    val isLocal: Boolean = false
) {
    val trackCount: Int get() = tracks.size
}

