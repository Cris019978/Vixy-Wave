package com.example.data.source.newpipe

import com.example.data.model.RemoteSourceError
import com.example.data.model.ResolvedAudioStream
import com.example.data.preferences.AudioQualityTier
import com.example.data.source.AudioQualitySelector
import com.example.data.source.innertube.AudioStreamResolver
import com.example.data.source.innertube.InnerTubeStreamResolver
import com.example.data.source.innertube.StreamResolutionResult
import com.vixy.audio.codec.CodecDetector
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Primary [AudioStreamResolver] powered by TeamNewPipe **NewPipeExtractor**.
 *
 * Uses [StreamInfo.getInfo] against [ServiceList.YouTube] to extract deciphered direct HTTP
 * audio streams (preferring Opus / M4A) with automatic 1 KB reachability probing and fallback
 * to [InnerTubeStreamResolver] if NewPipeExtractor yields no reachable progressive stream.
 */
class NewPipeStreamResolver(
    private val httpClient: OkHttpClient = InnerTubeStreamResolver.defaultPlayerHttpClient(),
    private val fallbackResolver: AudioStreamResolver? = InnerTubeStreamResolver(httpClient)
) : AudioStreamResolver {

    private val probeClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    override fun resolveStream(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String>
    ): ResolvedAudioStream {
        return resolveStreamWithCandidates(
            videoId = videoId,
            trackId = trackId,
            excludedUrls = excludedUrls,
            qualityTier = AudioQualityTier.HIGH
        ).selectedStream
    }

    override fun resolveStreamWithCandidates(
        videoId: String,
        trackId: String,
        excludedUrls: Set<String>,
        qualityTier: AudioQualityTier
    ): StreamResolutionResult {
        NewPipeOkHttpDownloader.ensureInitialized(httpClient)
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val fallback = fallbackResolver

        if (fallback == null) {
            return resolveViaNewPipe(
                watchUrl = watchUrl,
                trackId = trackId,
                excludedUrls = excludedUrls,
                qualityTier = qualityTier
            )
        }

        val completion = ExecutorCompletionService<StreamResolutionResult>(raceExecutor)
        val fallbackFuture = completion.submit(Callable {
            fallback.resolveStreamWithCandidates(
                videoId = videoId,
                trackId = trackId,
                excludedUrls = excludedUrls,
                qualityTier = qualityTier
            )
        })
        val newPipeFuture = completion.submit(Callable {
            resolveViaNewPipe(
                watchUrl = watchUrl,
                trackId = trackId,
                excludedUrls = excludedUrls,
                qualityTier = qualityTier
            )
        })
        val futures = listOf(fallbackFuture, newPipeFuture)
        var firstError: Throwable? = null
        var restrictedError: RemoteSourceError.RestrictedContent? = null

        try {
            repeat(futures.size) {
                val done = completion.take()
                try {
                    return done.get()
                } catch (e: Throwable) {
                    val cause = e.cause ?: e
                    if (cause is RemoteSourceError.RestrictedContent && restrictedError == null) {
                        restrictedError = cause
                    } else if (firstError == null) {
                        firstError = cause
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            futures.forEach { it.cancel(true) }
        }

        restrictedError?.let { throw it }
        val failure = firstError
        if (failure != null) {
            if (failure is RemoteSourceError) throw failure
            if (isNetworkOrTimeout(failure)) {
                throw RemoteSourceError.NetworkUnavailable(failure)
            }
            if (failure is ExtractionException) {
                throw RemoteSourceError.ExtractionChanged(failure)
            }
        }
        throw RemoteSourceError.NoPlayableStream()
    }

    private fun resolveViaNewPipe(
        watchUrl: String,
        trackId: String,
        excludedUrls: Set<String>,
        qualityTier: AudioQualityTier
    ): StreamResolutionResult {
        try {
            val streamInfo = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
            val allCandidates = rankExtractedCandidates(streamInfo, trackId)
            val ordered = AudioQualitySelector.orderByQuality(allCandidates, qualityTier)
            val reachable = pickFirstReachable(ordered, excludedUrls)
            if (reachable != null) {
                return StreamResolutionResult(
                    selectedStream = reachable,
                    allCandidates = allCandidates
                )
            }
            ordered.firstOrNull { it.streamUrl !in excludedUrls }?.let { chosen ->
                return StreamResolutionResult(
                    selectedStream = chosen,
                    allCandidates = allCandidates
                )
            }
        } catch (notAvailable: ContentNotAvailableException) {
            throw RemoteSourceError.RestrictedContent(notAvailable)
        } catch (t: Throwable) {
            if (isNetworkOrTimeout(t)) {
                throw RemoteSourceError.NetworkUnavailable(t)
            }
            if (t is ExtractionException) {
                throw RemoteSourceError.ExtractionChanged(t)
            }
            throw t
        }
        throw RemoteSourceError.NoPlayableStream()
    }

    fun selectReachableFromCandidates(
        candidates: List<ResolvedAudioStream>,
        qualityTier: AudioQualityTier,
        excludedUrls: Set<String>
    ): ResolvedAudioStream? {
        if (candidates.isEmpty()) return null
        val ordered = AudioQualitySelector.orderByQuality(candidates, qualityTier)
        return pickFirstReachable(ordered, excludedUrls)
            ?: ordered.firstOrNull { it.streamUrl !in excludedUrls }
    }

    internal fun rankExtractedCandidates(
        streamInfo: StreamInfo,
        trackId: String,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH
    ): List<ResolvedAudioStream> {
        val rankedAudio = rankAudioStreams(
            streams = streamInfo.audioStreams,
            trackId = trackId,
            qualityTier = qualityTier
        )
        if (rankedAudio.isNotEmpty()) return rankedAudio

        return rankMuxedVideoFallback(
            streams = streamInfo.videoStreams,
            trackId = trackId
        )
    }

    internal fun rankAudioStreams(
        streams: List<AudioStream>,
        trackId: String,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH
    ): List<ResolvedAudioStream> {
        val expiresAt = System.currentTimeMillis() + ResolvedAudioStream.DEFAULT_STREAM_TTL_MS
        val validStreams = streams.filter { stream ->
            stream.isUrl &&
                stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                isDirectPlayableUrl(stream.content)
        }
        val hasOriginalTrack = validStreams.any { it.audioTrackType == AudioTrackType.ORIGINAL }
        val languageScoped = if (hasOriginalTrack) {
            validStreams.filter {
                it.audioTrackType == AudioTrackType.ORIGINAL || it.audioTrackType == null
            }.ifEmpty { validStreams }
        } else {
            validStreams
        }

        val mapped = languageScoped
            .sortedWith(
                compareByDescending<AudioStream> { stream ->
                    scoreAudioStream(stream)
                }
            )
            .map { stream ->
                val kbps = normalizeKbps(stream.averageBitrate, stream.bitrate)
                val sampleRate = stream.itagItem?.sampleRate?.takeIf { it > 0 } ?: 44100
                val detected = CodecDetector.detect(
                    explicitCodec = stream.codec,
                    mimeType = stream.format?.mimeType ?: stream.format?.name,
                    urlOrExtension = stream.content
                )
                ResolvedAudioStream(
                    trackId = trackId,
                    streamUrl = stream.content,
                    codec = detected.canonicalName,
                    bitrateKbps = kbps.coerceAtLeast(48),
                    sampleRateHz = sampleRate,
                    expiresAtMs = expiresAt,
                    requiredUserAgent = null
                )
            }
            .distinctBy { it.streamUrl }

        return AudioQualitySelector.orderByQuality(mapped, qualityTier)
    }

    private fun rankMuxedVideoFallback(
        streams: List<VideoStream>,
        trackId: String
    ): List<ResolvedAudioStream> {
        val expiresAt = System.currentTimeMillis() + ResolvedAudioStream.DEFAULT_STREAM_TTL_MS
        return streams.asSequence()
            .filter { stream ->
                !stream.isVideoOnly &&
                    stream.isUrl &&
                    stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                    isDirectPlayableUrl(stream.content)
            }
            .sortedBy { stream -> stream.height }
            .map { stream ->
                val detected = CodecDetector.detect(
                    explicitCodec = stream.codec,
                    mimeType = stream.format?.mimeType ?: stream.format?.name,
                    urlOrExtension = stream.content
                )
                ResolvedAudioStream(
                    trackId = trackId,
                    streamUrl = stream.content,
                    codec = detected.canonicalName,
                    bitrateKbps = 128,
                    sampleRateHz = stream.itagItem?.sampleRate?.takeIf { it > 0 } ?: 44100,
                    expiresAtMs = expiresAt,
                    requiredUserAgent = null
                )
            }
            .distinctBy { it.streamUrl }
            .take(2)
            .toList()
    }

    private fun scoreAudioStream(stream: AudioStream): Int {
        val detected = CodecDetector.detect(
            explicitCodec = stream.codec,
            mimeType = stream.format?.mimeType ?: stream.format?.name,
            urlOrExtension = stream.content
        )
        var score = when {
            detected.isLossless || detected.canonicalName.equals("FLAC", ignoreCase = true) -> 2_600
            detected.canonicalName.equals("Opus", ignoreCase = true) -> 2_200
            detected.canonicalName.equals("AAC", ignoreCase = true) -> 2_000
            detected.canonicalName.equals("MP3", ignoreCase = true) -> 1_600
            else -> 1_200
        }
        val kbps = normalizeKbps(stream.averageBitrate, stream.bitrate)
        score += when {
            kbps in 120..192 -> 600
            kbps in 96..119 -> 450
            kbps in 193..320 -> 400
            kbps in 48..95 -> 200
            else -> 50
        }
        if (stream.audioTrackType == AudioTrackType.ORIGINAL) {
            score += 250
        }
        return score
    }

    private fun normalizeKbps(averageBitrate: Int, bitrate: Int): Int {
        val avg = when {
            averageBitrate > 1000 -> averageBitrate / 1000
            averageBitrate > 0 -> averageBitrate
            else -> 0
        }
        if (avg > 0) return avg
        val raw = when {
            bitrate > 1000 -> bitrate / 1000
            bitrate > 0 -> bitrate
            else -> 128
        }
        return raw
    }

    private fun isDirectPlayableUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        if (!url.startsWith("http", ignoreCase = true)) return false
        val lower = url.lowercase(Locale.ROOT)
        return !lower.contains(".m3u8") && !lower.contains("/manifest/hls")
    }

    private fun pickFirstReachable(
        candidates: List<ResolvedAudioStream>,
        excludedUrls: Set<String>
    ): ResolvedAudioStream? {
        var probedCount = 0
        for (candidate in candidates) {
            if (candidate.streamUrl in excludedUrls) continue
            if (probedCount >= 3) break
            probedCount++
            if (isUrlReachable(candidate.streamUrl)) {
                return candidate
            }
        }
        return null
    }

    private fun isUrlReachable(url: String): Boolean {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-1023")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                val ok = resp.code in 200..299 || resp.code == 206
                val contentType = resp.header("Content-Type").orEmpty()
                val notHtml = !contentType.contains("text/html", ignoreCase = true)
                ok && notHtml && (resp.body?.contentLength() ?: 1L) != 0L
            }
        }.getOrDefault(false)
    }

    private fun isNetworkOrTimeout(t: Throwable): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is RemoteSourceError.NetworkUnavailable ||
                cur is SocketTimeoutException ||
                cur is ConnectException ||
                cur is UnknownHostException ||
                cur is IOException
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    companion object {
        private val raceExecutor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "vixy-stream-race").apply { isDaemon = true }
        }
    }
}
