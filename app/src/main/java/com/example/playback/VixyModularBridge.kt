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
import com.vixy.core.model.AudioResolver
import com.vixy.core.model.AudioSourceType
import com.vixy.core.model.AudioStreamCandidate
import com.vixy.core.model.ResolvedAudio
import com.vixy.core.model.VixyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    private val newPipeClient: NewPipeCatalogClient,
    private val fallbackTrackLookup: (suspend (String) -> VixyTrack?)? = null,
    private val audiusDirectResolver: AudioResolver? = null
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
        opusFallbackResolver = opusFallbackResolver,
        directStreamResolver = audiusDirectResolver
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
            ?: runBlocking(Dispatchers.IO) { fallbackTrackLookup?.invoke(trackId) }?.also {
                trackRegistry.put(it)
            }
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

    suspend fun resolvePlayableStream(track: Track): com.example.data.model.ResolvedAudioStream {
        val vixyTrack = track.toVixyTrack()
        trackRegistry.put(vixyTrack)
        val resolved = resolutionCache.getValid(vixyTrack.id)
            ?: cascadingResolver.resolveForTrack(vixyTrack).also { result ->
                if (result is ResolvedAudio.Ready) {
                    resolutionCache.put(vixyTrack.id, result)
                }
            }
        return when (resolved) {
            is ResolvedAudio.Ready -> {
                val isLocalQualityLabel = resolved.qualityLabel.startsWith("Local", ignoreCase = true)
                val detected = com.vixy.audio.codec.CodecDetector.detect(
                    explicitCodec = if (isLocalQualityLabel) null else resolved.qualityLabel,
                    urlOrExtension = resolved.uriOrUrl
                )
                val parsedBitrate = Regex("""(\d+)\s*k""", RegexOption.IGNORE_CASE)
                    .find(resolved.qualityLabel)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: track.bitrateKbps
                    ?: 128
                val resolvedCodec = when {
                    detected.isKnown -> detected.canonicalName
                    !isLocalQualityLabel && detected.canonicalName != "UNKNOWN" -> detected.canonicalName
                    else -> track.codec
                }
                com.example.data.model.ResolvedAudioStream(
                    trackId = track.id,
                    streamUrl = resolved.uriOrUrl,
                    codec = resolvedCodec,
                    bitrateKbps = parsedBitrate,
                    sampleRateHz = track.sampleRateHz ?: 44100,
                    requiredUserAgent = resolved.headers["User-Agent"]
                )
            }
            is ResolvedAudio.Unavailable -> {
                throw com.example.data.model.RemoteSourceError.NoPlayableStream(
                    VixyAudioUnavailableExceptionCompat(resolved.reason)
                )
            }
        }
    }

    private suspend fun fetchNewPipeCandidates(
        track: VixyTrack,
        qualityTier: AudioQualityTier
    ): List<AudioStreamCandidate> = coroutineScope {
        val searchQuery = "${track.title} ${track.artist}".trim()
        val searchResult = newPipeClient.searchMusic(
            query = searchQuery,
            filter = RemoteSearchFilter.SONGS
        )
        val candidateTracks = searchResult.songs.take(3)
        candidateTracks.map { item ->
            async(Dispatchers.IO) {
                val videoId = YoutubeOpenSourceProvider.extractVideoId(item.uri)
                if (videoId.isBlank()) return@async emptyList<AudioStreamCandidate>()
                val resolution = runCatching {
                    newPipeClient.resolveAudioStreamWithCandidates(
                        videoId = videoId,
                        trackId = item.id,
                        qualityTier = qualityTier
                    )
                }.getOrNull() ?: return@async emptyList<AudioStreamCandidate>()

                resolution.allCandidates.map { stream ->
                    val detected = com.vixy.audio.codec.CodecDetector.detect(
                        explicitCodec = stream.codec,
                        urlOrExtension = stream.streamUrl
                    )
                    AudioStreamCandidate(
                        title = item.title,
                        uploader = item.artist,
                        durationMs = item.durationMs,
                        streamUrl = stream.streamUrl,
                        bitrateKbps = stream.bitrateKbps,
                        codec = detected.canonicalName,
                        isLossless = detected.isLossless
                    )
                }
            }
        }.awaitAll().flatten()
    }

    class VixyAudioUnavailableExceptionCompat(message: String) : java.io.IOException(message)

    companion object {
        fun Track.toVixyTrack(): VixyTrack = VixyTrack(
            id = id,
            spotifyId = if (id.startsWith("sp_")) id.removePrefix("sp_") else null,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUrlOrNull(),
            sourceType = when {
                sourceType == com.example.data.model.AudioSourceType.LOCAL -> AudioSourceType.LOCAL
                isCachedOffline -> AudioSourceType.DOWNLOADED
                else -> AudioSourceType.STREAM
            },
            localUri = if (sourceType == com.example.data.model.AudioSourceType.LOCAL) uri else null
        )

        private fun Track.artworkUrlOrNull(): String? = artworkUri
    }
}
