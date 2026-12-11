package com.example.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.Track
import com.example.data.preferences.AudioQualityTier
import com.example.data.source.LocalMediaStoreProvider
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.data.source.newpipe.NewPipeCatalogClient
import com.vixy.audio.player.ResolvedAudioMemoryCache
import com.vixy.audio.player.VixyExoPlayerConnector
import com.vixy.audio.player.VixyMediaItemMapper
import com.vixy.audio.player.VixyTrackRegistry
import com.vixy.audio.resolver.CascadingAudioResolver
import com.vixy.audio.resolver.LocalLibraryResolver
import com.vixy.audio.resolver.ScoredStreamResolver
import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.AudioStreamCandidate
import com.vixy.core.model.ResolvedAudio
import com.vixy.core.model.VixyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

/**
 * Bridge integrating the decoupled `com.vixy.*` modular pipeline ([CascadingAudioResolver],
 * [VixyTrack], [VixyExoPlayerConnector]) with Vixy's live [LocalMediaStoreProvider],
 * [NewPipeCatalogClient], and Media3 [CacheManager].
 */
@OptIn(UnstableApi::class)
class VixyModularBridge(
    private val context: Context,
    private val localProvider: LocalMediaStoreProvider,
    private val newPipeClient: NewPipeCatalogClient
) {
    val trackRegistry = VixyTrackRegistry()
    val resolutionCache = ResolvedAudioMemoryCache()

    private val localResolver = LocalLibraryResolver { track ->
        track.localUri?.takeIf { it.isNotBlank() }?.let { return@LocalLibraryResolver it }
        if (track.sourceType == AudioSourceType.LOCAL && track.id.startsWith("local_")) {
            // Look up via MediaStore when needed
            localProvider.fetchTracks().firstOrNull { it.id == track.id }?.uri?.let { return@LocalLibraryResolver it }
        }
        val localTracks = localProvider.fetchTracks()
        localTracks.firstOrNull { local ->
            local.title.equals(track.title, ignoreCase = true) &&
                local.artist.equals(track.artist, ignoreCase = true) &&
                (track.durationMs <= 0L || abs(local.durationMs - track.durationMs) <= 5_000L)
        }?.uri
    }

    private val highQualityResolver = ScoredStreamResolver(
        tierName = "Alta",
        preferLossless = true
    ) { track ->
        fetchNewPipeCandidates(track, AudioQualityTier.HIGH)
    }

    private val opusFallbackResolver = ScoredStreamResolver(
        tierName = "Opus",
        preferLossless = false
    ) { track ->
        fetchNewPipeCandidates(track, AudioQualityTier.STANDARD)
    }

    val cascadingResolver = CascadingAudioResolver(
        localResolver = localResolver,
        highQualityResolver = highQualityResolver,
        opusFallbackResolver = opusFallbackResolver
    )

    fun createMediaSourceFactory(): MediaSource.Factory {
        return VixyExoPlayerConnector.createMediaSourceFactory(
            context = context,
            cascadingResolver = cascadingResolver,
            trackRegistry = trackRegistry,
            resolutionCache = resolutionCache,
            upstreamFactory = CacheManager.buildDataSourceFactory(context)
        )
    }

    fun resolveTrackBlocking(vixyTrackUri: Uri): CacheManager.ResolvedUriResult {
        val trackId = VixyMediaItemMapper.extractTrackId(vixyTrackUri)
            ?: return CacheManager.ResolvedUriResult(uri = vixyTrackUri)
        val track = trackRegistry.get(trackId)
            ?: return CacheManager.ResolvedUriResult(uri = vixyTrackUri)

        resolutionCache.getValid(track.id)?.let { cached ->
            return CacheManager.ResolvedUriResult(
                uri = cached.uriOrUrl.toUri(),
                userAgent = cached.headers["User-Agent"],
                headers = cached.headers
            )
        }

        val resolved = runBlocking(Dispatchers.IO) {
            cascadingResolver.resolveForTrack(track)
        }
        return when (resolved) {
            is ResolvedAudio.Ready -> {
                resolutionCache.put(track.id, resolved)
                CacheManager.ResolvedUriResult(
                    uri = resolved.uriOrUrl.toUri(),
                    userAgent = resolved.headers["User-Agent"],
                    headers = resolved.headers
                )
            }
            is ResolvedAudio.Unavailable -> {
                throw VixyAudioUnavailableExceptionCompat(resolved.reason)
            }
        }
    }

    private suspend fun fetchNewPipeCandidates(
        track: VixyTrack,
        qualityTier: AudioQualityTier
    ): List<AudioStreamCandidate> {
        val searchQuery = "${track.title} ${track.artist}".trim()
        val searchResult = newPipeClient.searchMusic(
            query = searchQuery,
            filter = RemoteSearchFilter.SONGS
        )
        val candidateTracks = searchResult.songs.take(3)
        val mapped = mutableListOf<AudioStreamCandidate>()
        for (item in candidateTracks) {
            val videoId = YoutubeOpenSourceProvider.extractVideoId(item.uri)
            if (videoId.isBlank()) continue
            val resolution = runCatching {
                newPipeClient.resolveAudioStreamWithCandidates(
                    videoId = videoId,
                    trackId = item.id,
                    qualityTier = qualityTier
                )
            }.getOrNull() ?: continue

            resolution.allCandidates.forEach { stream ->
                mapped += AudioStreamCandidate(
                    title = item.title,
                    uploader = item.artist,
                    durationMs = item.durationMs,
                    streamUrl = stream.streamUrl,
                    bitrateKbps = stream.bitrateKbps,
                    codec = stream.codec,
                    isLossless = stream.codec.equals("flac", ignoreCase = true)
                )
            }
        }
        return mapped
    }

    class VixyAudioUnavailableExceptionCompat(message: String) : java.io.IOException(message)

    companion object {
        fun Track.toVixyTrack(): VixyTrack = VixyTrack(
            id = id,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUri,
            sourceType = when {
                sourceType == com.example.data.model.AudioSourceType.LOCAL -> AudioSourceType.LOCAL
                isCachedOffline -> AudioSourceType.DOWNLOADED
                else -> AudioSourceType.STREAM
            },
            localUri = if (sourceType == com.example.data.model.AudioSourceType.LOCAL) uri else null
        )
    }
}
