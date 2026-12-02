package com.example.data.source

import androidx.core.net.toUri
import com.example.data.model.AudioSourceType
import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Open-source YouTube audio search and stream resolution adapter backed by NewPipeExtractor.
 *
 * Completely encapsulated behind [AudioSourceProvider] so VixyPlaybackService, CacheManager,
 * and UI remain agnostic to YouTube extraction details.
 *
 * Features:
 * - Cancellable, paginated search via [SearchExtractor] and ephemeral [Page] tokens.
 * - Smart audio-only stream selection prioritizing Media3-compatible progressive M4A/OPUS.
 * - In-memory TTL URL cache so seeking/rebuffering avoids redundant extractions.
 * - Bounded backoff retries for transient IO errors and typed [RemoteSourceError] mapping.
 */
class YoutubeOpenSourceProvider(
    private val downloader: OkHttpDownloader = OkHttpDownloader()
) : AudioSourceProvider {

    override val providerId: String = PROVIDER_ID
    override val displayName: String = "YouTube Open Audio"
    override val sourceType: AudioSourceType = AudioSourceType.REMOTE_FREE
    override val supportsRemoteSearch: Boolean = true

    private data class CachedPageRef(
        val query: String,
        val page: Page
    )

    private val pageRegistry = ConcurrentHashMap<String, CachedPageRef>()
    private val resolvedUrlCache = ConcurrentHashMap<String, ResolvedAudioStream>()

    private fun ensureInitialized() {
        if (!isNewPipeInitialized) {
            synchronized(initLock) {
                if (!isNewPipeInitialized) {
                    NewPipe.init(downloader, Localization.DEFAULT)
                    isNewPipeInitialized = true
                }
            }
        }
    }

    override suspend fun fetchTracks(): List<Track> = emptyList()

    override suspend fun search(query: String, pageToken: String?): SearchResultPage =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withContext SearchResultPage(
                    query = trimmed,
                    items = emptyList(),
                    nextPageToken = null,
                    providerId = providerId
                )
            }

            ensureInitialized()
            coroutineContext.ensureActive()

            try {
                withRetry(maxAttempts = 2) {
                    coroutineContext.ensureActive()
                    val youtube = ServiceList.YouTube
                    val extractor = youtube.getSearchExtractor(trimmed)

                    val infoItemsPage = if (pageToken == null) {
                        pageRegistry.clear()
                        extractor.fetchPage()
                        extractor.initialPage
                    } else {
                        val ref = pageRegistry.remove(pageToken)
                            ?: return@withRetry SearchResultPage(
                                query = trimmed,
                                items = emptyList(),
                                nextPageToken = null,
                                providerId = providerId
                            )
                        extractor.getPage(ref.page)
                    }

                    coroutineContext.ensureActive()

                    val tracks = infoItemsPage.items
                        .filterIsInstance<StreamInfoItem>()
                        .filter { item ->
                            item.streamType != StreamType.LIVE_STREAM && item.duration > 0L
                        }
                        .map { item -> mapStreamItemToTrack(item) }

                    val nextToken = infoItemsPage.nextPage?.let { nextPage ->
                        val token = UUID.randomUUID().toString()
                        if (pageRegistry.size > MAX_PAGE_TOKENS) {
                            pageRegistry.clear()
                        }
                        pageRegistry[token] = CachedPageRef(trimmed, nextPage)
                        token
                    }

                    SearchResultPage(
                        query = trimmed,
                        items = tracks,
                        nextPageToken = nextToken,
                        providerId = providerId
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                throw mapToRemoteSourceError(t)
            }
        }

    override suspend fun resolvePlayableStream(track: Track): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            val cached = resolvedUrlCache[track.id]
            if (cached != null && !cached.isExpired()) {
                return@withContext cached
            }

            ensureInitialized()
            coroutineContext.ensureActive()

            val watchUrl = toWatchUrl(track.uri)
            try {
                withRetry(maxAttempts = 2) {
                    coroutineContext.ensureActive()
                    val streamInfo = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
                    coroutineContext.ensureActive()

                    val bestAudio = selectOptimalAudioStream(streamInfo.audioStreams)
                        ?: throw RemoteSourceError.NoPlayableStream()

                    val resolved = ResolvedAudioStream(
                        trackId = track.id,
                        streamUrl = bestAudio.content,
                        codec = bestAudio.format?.name ?: "M4A",
                        bitrateKbps = bestAudio.averageBitrate.takeIf { it > 0 } ?: 128,
                        sampleRateHz = 44100
                    )
                    resolvedUrlCache[track.id] = resolved
                    resolved
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                throw mapToRemoteSourceError(t)
            }
        }

    /**
     * Synchronous helper invoked on Media3's background ResolvingDataSource loader thread.
     */
    @Throws(IOException::class)
    fun resolveUriBlocking(vixyUri: String): String {
        val videoId = extractVideoId(vixyUri)
        val trackId = "yt_$videoId"
        val cached = resolvedUrlCache[trackId]
        if (cached != null && !cached.isExpired()) {
            return cached.streamUrl
        }

        ensureInitialized()
        try {
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            val streamInfo = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
            val bestAudio = selectOptimalAudioStream(streamInfo.audioStreams)
                ?: throw IOException("No compatible audio stream found for $videoId")

            val resolved = ResolvedAudioStream(
                trackId = trackId,
                streamUrl = bestAudio.content,
                codec = bestAudio.format?.name ?: "M4A",
                bitrateKbps = bestAudio.averageBitrate.takeIf { it > 0 } ?: 128,
                sampleRateHz = 44100
            )
            resolvedUrlCache[trackId] = resolved
            return resolved.streamUrl
        } catch (e: Exception) {
            throw IOException("Failed to resolve remote audio stream: ${e.message}", e)
        }
    }

    /**
     * Selects the cleanest audio-only stream compatible with ExoPlayer + SimpleCache:
     * 1. Rejects empty URLs and non-HTTP torrent streams.
     * 2. Prefers PROGRESSIVE_HTTP streams (cacheable byte-for-byte by SimpleCache).
     * 3. Prefers M4A (AAC-LC) and WEBMA/OPUS formats around 96–192 kbps.
     */
    internal fun selectOptimalAudioStream(streams: List<AudioStream>): AudioStream? {
        val candidates = streams.filter { stream ->
            !stream.content.isNullOrBlank() && stream.deliveryMethod != DeliveryMethod.TORRENT
        }
        if (candidates.isEmpty()) return null

        return candidates.maxByOrNull { stream ->
            var score = 0
            if (stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP) {
                score += 10_000
            }
            score += when (stream.format) {
                MediaFormat.M4A -> 1_500
                MediaFormat.WEBMA_OPUS, MediaFormat.WEBMA -> 1_200
                MediaFormat.MP3 -> 900
                else -> 300
            }
            val kbps = stream.averageBitrate
            score += when {
                kbps in 120..192 -> 600
                kbps in 96..119 -> 450
                kbps in 193..320 -> 400
                kbps in 48..95 -> 200
                else -> 50
            }
            score
        }
    }

    private fun mapStreamItemToTrack(item: StreamInfoItem): Track {
        val videoId = extractVideoId(item.url)
        val bestThumb = item.thumbnails.maxByOrNull { it.width }?.url
        return Track(
            id = "yt_$videoId",
            title = item.name.orEmpty().ifBlank { "Untitled Audio" },
            artist = item.uploaderName.orEmpty().ifBlank { "YouTube Creator" },
            album = "YouTube Open Source",
            durationMs = (item.duration * 1000L).coerceAtLeast(0L),
            uri = "$VIXY_YT_SCHEME://$videoId",
            artworkUri = bestThumb,
            sourceType = AudioSourceType.REMOTE_FREE,
            codec = "AAC/OPUS",
            bitrateKbps = 128,
            sampleRateHz = 44100,
            providerId = providerId,
            isCachedOffline = false
        )
    }

    private suspend fun <T> withRetry(
        maxAttempts: Int,
        initialDelayMs: Long = 350L,
        block: suspend () -> T
    ): T {
        var attempt = 0
        var delayMs = initialDelayMs
        while (true) {
            try {
                return block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: IOException) {
                attempt++
                if (attempt >= maxAttempts) throw e
                delay(delayMs)
                delayMs *= 2
            }
        }
    }

    private fun mapToRemoteSourceError(throwable: Throwable): RemoteSourceError {
        return when (throwable) {
            is RemoteSourceError -> throwable
            is ReCaptchaException -> RemoteSourceError.RateLimited(throwable)
            is ContentNotAvailableException -> RemoteSourceError.RestrictedContent(throwable)
            is ParsingException, is ExtractionException ->
                RemoteSourceError.ExtractionChanged(throwable)
            is IOException -> RemoteSourceError.NetworkUnavailable(throwable)
            else -> RemoteSourceError.ExtractionChanged(throwable)
        }
    }

    companion object {
        const val PROVIDER_ID = "youtube_opensource"
        const val VIXY_YT_SCHEME = "vixy-yt"
        private const val MAX_PAGE_TOKENS = 24

        private val initLock = Any()
        @Volatile
        private var isNewPipeInitialized = false

        fun isVixyYoutubeUri(uriString: String): Boolean =
            uriString.startsWith("$VIXY_YT_SCHEME://")

        fun extractVideoId(uriOrUrl: String): String {
            if (uriOrUrl.startsWith("$VIXY_YT_SCHEME://")) {
                return uriOrUrl.removePrefix("$VIXY_YT_SCHEME://")
            }
            val parsed = uriOrUrl.toUri()
            val vParam = parsed.getQueryParameter("v")
            if (!vParam.isNullOrBlank()) return vParam
            val lastSegment = parsed.lastPathSegment
            if (!lastSegment.isNullOrBlank()) return lastSegment
            return uriOrUrl.hashCode().toString()
        }

        fun toWatchUrl(uriOrUrl: String): String {
            return if (uriOrUrl.startsWith("$VIXY_YT_SCHEME://")) {
                "https://www.youtube.com/watch?v=${extractVideoId(uriOrUrl)}"
            } else {
                uriOrUrl
            }
        }
    }
}
