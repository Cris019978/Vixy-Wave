package com.vixy.audio.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.vixy.audio.resolver.CascadingAudioResolver
import com.vixy.core.model.ResolvedAudio
import com.vixy.core.model.VixyTrack
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Thrown by [CascadingResolvingDataSource] when all tiers of [CascadingAudioResolver] fail
 * and yield [ResolvedAudio.Unavailable]. Media3 catches this cleanly and reports it to
 * `Player.Listener.onPlayerError`.
 */
class VixyAudioUnavailableException(
    val trackId: String,
    val reason: String
) : IOException(reason)

/**
 * Short-lived in-memory cache of [ResolvedAudio.Ready] entries so seeking, pausing/resuming,
 * or pre-resolving via [VixyExoPlayerConnector.resolveAndPlay] never triggers duplicate network calls.
 */
class ResolvedAudioMemoryCache(
    private val streamTtlMs: Long = DEFAULT_STREAM_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private data class Entry(
        val audio: ResolvedAudio.Ready,
        val expiresAtMs: Long
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun getValid(trackId: String): ResolvedAudio.Ready? {
        val entry = entries[trackId] ?: return null
        if (clockMs() >= entry.expiresAtMs) {
            entries.remove(trackId, entry)
            return null
        }
        return entry.audio
    }

    fun put(trackId: String, audio: ResolvedAudio.Ready) {
        val isLocal = audio.uriOrUrl.startsWith("content://", ignoreCase = true) ||
            audio.uriOrUrl.startsWith("file://", ignoreCase = true) ||
            audio.uriOrUrl.startsWith("/")
        val expiresAt = if (isLocal) Long.MAX_VALUE else clockMs() + streamTtlMs
        entries[trackId] = Entry(audio = audio, expiresAtMs = expiresAt)
    }

    fun invalidate(trackId: String) {
        entries.remove(trackId)
    }

    fun clear() {
        entries.clear()
    }

    companion object {
        const val DEFAULT_STREAM_TTL_MS = 90L * 60L * 1000L // 90 minutes
    }
}

/**
 * Media3 [DataSource] that bridges lazy `vixy-track://<id>` URIs into [CascadingAudioResolver].
 *
 * Behavior:
 * 1. Resolves local files (`LocalLibraryResolver`), high-quality streams (`highQualityResolver`),
 *    and lightweight Opus fallback (`opusFallbackResolver`) on Media3's background loader thread.
 * 2. Applies `ResolvedAudio.Ready.uriOrUrl` and injects custom `ResolvedAudio.Ready.headers` into
 *    the outgoing [DataSpec].
 * 3. Automatically invalidates expired URLs and retries once if the upstream edge rejects with
 *    403/404/410/416/5xx or timeout.
 * 4. Throws [VixyAudioUnavailableException] cleanly when [ResolvedAudio.Unavailable] is returned.
 */
@OptIn(UnstableApi::class)
class CascadingResolvingDataSource(
    private val upstream: DataSource,
    private val cascadingResolver: CascadingAudioResolver,
    private val trackLookup: (trackId: String) -> VixyTrack?,
    private val resolutionCache: ResolvedAudioMemoryCache = ResolvedAudioMemoryCache(),
    private val onResolved: ((trackId: String, result: ResolvedAudio) -> Unit)? = null,
    private val onFailedUri: ((trackId: String, failedUri: Uri) -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : DataSource {

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val cascadingResolver: CascadingAudioResolver,
        private val trackLookup: (trackId: String) -> VixyTrack?,
        private val resolutionCache: ResolvedAudioMemoryCache = ResolvedAudioMemoryCache(),
        private val onResolved: ((trackId: String, result: ResolvedAudio) -> Unit)? = null,
        private val onFailedUri: ((trackId: String, failedUri: Uri) -> Unit)? = null,
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : DataSource.Factory {

        constructor(
            context: Context,
            cascadingResolver: CascadingAudioResolver,
            trackLookup: (trackId: String) -> VixyTrack?,
            resolutionCache: ResolvedAudioMemoryCache = ResolvedAudioMemoryCache(),
            onResolved: ((trackId: String, result: ResolvedAudio) -> Unit)? = null,
            onFailedUri: ((trackId: String, failedUri: Uri) -> Unit)? = null,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO
        ) : this(
            upstreamFactory = DefaultDataSource.Factory(
                context.applicationContext,
                DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(8_000)
                    .setReadTimeoutMs(14_000)
            ),
            cascadingResolver = cascadingResolver,
            trackLookup = trackLookup,
            resolutionCache = resolutionCache,
            onResolved = onResolved,
            onFailedUri = onFailedUri,
            ioDispatcher = ioDispatcher
        )

        override fun createDataSource(): DataSource {
            return CascadingResolvingDataSource(
                upstream = upstreamFactory.createDataSource(),
                cascadingResolver = cascadingResolver,
                trackLookup = trackLookup,
                resolutionCache = resolutionCache,
                onResolved = onResolved,
                onFailedUri = onFailedUri,
                ioDispatcher = ioDispatcher
            )
        }
    }

    private var activeUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val originalUri = dataSpec.uri
        if (!VixyMediaItemMapper.isVirtualTrackUri(originalUri)) {
            activeUri = originalUri
            return upstream.open(dataSpec)
        }

        val trackId = VixyMediaItemMapper.extractTrackId(originalUri)
            ?: throw VixyAudioUnavailableException("unknown", "URI de pista inválida: $originalUri")

        val track = trackLookup(trackId)
            ?: throw VixyAudioUnavailableException(trackId, "Metadatos de pista no registrados para '$trackId'.")

        var lastError: IOException? = null
        for (attempt in 0..1) {
            val resolved = resolveAudioBlocking(track)
            when (resolved) {
                is ResolvedAudio.Unavailable -> {
                    onResolved?.invoke(track.id, resolved)
                    throw VixyAudioUnavailableException(track.id, resolved.reason)
                }
                is ResolvedAudio.Ready -> {
                    onResolved?.invoke(track.id, resolved)
                    val targetSpec = applyResolvedAudioToDataSpec(dataSpec, resolved)
                    activeUri = targetSpec.uri
                    try {
                        return upstream.open(targetSpec)
                    } catch (err: IOException) {
                        lastError = err
                        runCatching { upstream.close() }
                        if (attempt == 1 || !isRetryableStreamFailure(err)) {
                            throw err
                        }
                        resolutionCache.invalidate(track.id)
                        onFailedUri?.invoke(track.id, targetSpec.uri)
                    }
                }
            }
        }

        throw lastError ?: VixyAudioUnavailableException(track.id, "Error al abrir stream de audio.")
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = upstream.uri ?: activeUri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    @Throws(IOException::class)
    override fun close() {
        activeUri = null
        upstream.close()
    }

    private fun resolveAudioBlocking(track: VixyTrack): ResolvedAudio {
        resolutionCache.getValid(track.id)?.let { return it }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw IOException("CascadingResolvingDataSource no debe ejecutarse en el hilo principal.")
        }

        val result = runBlocking(ioDispatcher) {
            cascadingResolver.resolveForTrack(track)
        }
        if (result is ResolvedAudio.Ready) {
            resolutionCache.put(track.id, result)
        }
        return result
    }

    companion object {
        internal fun applyResolvedAudioToDataSpec(
            originalSpec: DataSpec,
            ready: ResolvedAudio.Ready
        ): DataSpec {
            val resolvedUri = parseResolvedUri(ready.uriOrUrl)
            val builder = originalSpec.buildUpon().setUri(resolvedUri)
            if (ready.headers.isNotEmpty()) {
                val merged = LinkedHashMap(originalSpec.httpRequestHeaders)
                ready.headers.forEach { (key, value) ->
                    if (key.isNotBlank()) {
                        merged[key] = value
                    }
                }
                builder.setHttpRequestHeaders(merged)
            }
            return builder.build()
        }

        internal fun parseResolvedUri(uriOrUrl: String): Uri {
            val trimmed = uriOrUrl.trim()
            return if (trimmed.startsWith("/")) {
                Uri.Builder().scheme("file").path(trimmed).build()
            } else {
                Uri.parse(trimmed)
            }
        }

        internal fun isRetryableStreamFailure(error: Throwable): Boolean {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < 5) {
                if (current is HttpDataSource.InvalidResponseCodeException) {
                    return current.responseCode in setOf(403, 404, 410, 416, 502, 503)
                }
                if (current is java.net.SocketTimeoutException ||
                    (current is HttpDataSource.HttpDataSourceException &&
                        current.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
                ) {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }
    }
}
