package com.example.ui.player

import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.data.model.UserPlaylist

enum class LibraryCategoryId {
    DOWNLOADS,
    LOCAL,
    FAVORITES,
    PLAYLISTS,
    RECENTS,
    ALBUMS
}

data class LibraryAlbumGroup(
    val key: String,
    val title: String,
    val artistName: String,
    val artworkUri: String?,
    val tracks: List<Track>
)

data class LibraryCategorySummary(
    val id: LibraryCategoryId,
    val count: Int,
    val previewArtworkUri: String?
) {
    val isEmpty: Boolean get() = count <= 0
}

/**
 * Pure projection layer for Vixy's Library landing screen and category views.
 * All 6 categories read directly from the single source of truth ([Track] & [UserPlaylist])
 * without duplicating physical files or creating parallel track stores.
 */
object LibraryCatalog {

    const val DEFAULT_UNKNOWN_ALBUM = "Álbum desconocido"

    fun tracksForCategory(
        category: LibraryCategoryId,
        allTracks: List<Track>,
        activeDownloadingTracks: List<Track> = emptyList()
    ): List<Track> {
        return when (category) {
            LibraryCategoryId.DOWNLOADS -> {
                val cachedTracks = allTracks
                    .filter { it.sourceType != AudioSourceType.LOCAL && it.isCachedOffline }
                    .reversed()
                val cachedIds = cachedTracks.map { it.id }.toHashSet()
                val inProgress = activeDownloadingTracks
                    .filter { it.sourceType != AudioSourceType.LOCAL && it.id !in cachedIds }
                    .distinctBy { it.id }
                (inProgress + cachedTracks).distinctBy { it.id }
            }
            LibraryCategoryId.LOCAL ->
                allTracks
                    .filter { it.sourceType == AudioSourceType.LOCAL }
                    .sortedBy { it.title.lowercase() }
            LibraryCategoryId.FAVORITES ->
                allTracks
                    .filter { it.isFavorite }
                    .reversed()
            LibraryCategoryId.RECENTS ->
                allTracks
                    .filter { it.lastPlayedAtMs > 0L || it.playCount > 0 }
                    .sortedWith(
                        compareByDescending<Track> { it.lastPlayedAtMs }
                            .thenByDescending { it.playCount }
                    )
            LibraryCategoryId.PLAYLISTS,
            LibraryCategoryId.ALBUMS -> emptyList()
        }
    }

    fun albumGroups(
        allTracks: List<Track>,
        unknownAlbumLabel: String = DEFAULT_UNKNOWN_ALBUM
    ): List<LibraryAlbumGroup> {
        return allTracks
            .groupBy { it.album.trim().ifBlank { unknownAlbumLabel } }
            .entries
            .sortedBy { it.key.lowercase() }
            .map { (album, tracks) ->
                LibraryAlbumGroup(
                    key = "alb_${album.lowercase()}",
                    title = album,
                    artistName = tracks.firstOrNull { it.artist.isNotBlank() }?.artist.orEmpty(),
                    artworkUri = tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                    tracks = tracks
                )
            }
    }

    fun buildCategorySummaries(
        allTracks: List<Track>,
        userPlaylists: List<UserPlaylist>,
        unknownAlbumLabel: String = DEFAULT_UNKNOWN_ALBUM,
        activeDownloadingTracks: List<Track> = emptyList()
    ): List<LibraryCategorySummary> {
        val downloads = tracksForCategory(
            category = LibraryCategoryId.DOWNLOADS,
            allTracks = allTracks,
            activeDownloadingTracks = activeDownloadingTracks
        )
        val local = tracksForCategory(LibraryCategoryId.LOCAL, allTracks)
        val favorites = tracksForCategory(LibraryCategoryId.FAVORITES, allTracks)
        val recents = tracksForCategory(LibraryCategoryId.RECENTS, allTracks)
        val albums = albumGroups(allTracks, unknownAlbumLabel)

        return listOf(
            LibraryCategorySummary(
                id = LibraryCategoryId.DOWNLOADS,
                count = downloads.size,
                previewArtworkUri = downloads.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            ),
            LibraryCategorySummary(
                id = LibraryCategoryId.LOCAL,
                count = local.size,
                previewArtworkUri = local.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            ),
            LibraryCategorySummary(
                id = LibraryCategoryId.FAVORITES,
                count = favorites.size,
                previewArtworkUri = favorites.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            ),
            LibraryCategorySummary(
                id = LibraryCategoryId.PLAYLISTS,
                count = userPlaylists.size,
                previewArtworkUri = userPlaylists.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            ),
            LibraryCategorySummary(
                id = LibraryCategoryId.RECENTS,
                count = recents.size,
                previewArtworkUri = recents.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            ),
            LibraryCategorySummary(
                id = LibraryCategoryId.ALBUMS,
                count = albums.size,
                previewArtworkUri = albums.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
            )
        )
    }
}
