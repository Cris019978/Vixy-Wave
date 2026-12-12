package com.example.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import android.os.Looper
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Thread-safe singleton manager for Media3 SimpleCache + resilient OkHttp ResolvingDataSource.
 *
 * Architecture:
 * - Casual online streaming reads cached tracks if available, and NEVER silently writes to SimpleCache.
 * - Explicit downloads ([downloadTrackToCache]) write complete audio streams into SimpleCache
 *   keyed by stable Track.id so downloaded tracks play reliably with zero Internet connection.
 */
@OptIn(UnstableApi::class)
object CacheManager {

    private const val CACHE_DIR_NAME = "vixy_audio_cache"
    private const val MAX_CACHE_BYTES = 512L * 1024L * 1024L // 512 MB LRU cap for explicit downloads
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile
    private var simpleCache: SimpleCache? = null

    @Volatile
    private var indexInitialized = false

    private val cachedKeyIndex: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var uriResolver: ((Uri) -> ResolvedUriResult)? = null

    @Volatile
    private var uriInvalidator: ((originalUri: Uri, failedUri: Uri?) -> Unit)? = null

    val sharedHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    data class ResolvedUriResult(
        val uri: Uri,
        val userAgent: String? = null,
        val headers: Map<String, String> = emptyMap()
    )

    fun registerUriResolver(
        invalidator: ((originalUri: Uri, failedUri: Uri?) -> Unit)? = null,
        resolver: (Uri) -> ResolvedUriResult
    ) {
        uriInvalidator = invalidator
        uriResolver = resolver
    }

    fun warmUp(context: Context) {
        runCatching { getCache(context) }
    }

    fun getCache(context: Context): SimpleCache {
        return simpleCache ?: synchronized(this) {
            simpleCache ?: run {
                val appContext = context.applicationContext
                val cacheDir = File(appContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
                val databaseProvider = StandaloneDatabaseProvider(appContext)
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
                SimpleCache(cacheDir, evictor, databaseProvider).also { cache ->
                    simpleCache = cache
                    cache.keys.forEach { key ->
                        if (isKeyFullyCached(cache, key)) {
                            cachedKeyIndex.add(key)
                        }
                    }
                    indexInitialized = true
                }
            }
        }
    }

    private fun buildUpstreamFactory(appContext: Context): DataSource.Factory {
        val httpFactory = OkHttpStreamDataSource.Factory(
            callFactory = sharedHttpClient,
            defaultUserAgent = DEFAULT_USER_AGENT
        )
        val baseFactory = DefaultDataSource.Factory(appContext, httpFactory)
        return DataSource.Factory {
            RetryableResolvingDataSource(baseFactory.createDataSource())
        }
    }

    /**
     * Read-only CacheDataSource.Factory for ExoPlayer playback:
     * - Serves local files and explicitly downloaded cached tracks 100% offline.
     * - Streams non-downloaded online tracks without polluting persistent offline cache.
     */
    fun buildDataSourceFactory(context: Context): DataSource.Factory {
        val appContext = context.applicationContext
        val upstreamFactory = buildUpstreamFactory(appContext)

        return CacheDataSource.Factory()
            .setCache(getCache(appContext))
            .setCacheWriteDataSinkFactory(null)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Explicitly downloads the complete audio stream for [cacheKey] / [uri] into [SimpleCache].
     * Cleans up partial fragments if interrupted or failed so incomplete tracks are never marked offline.
     */
    @Throws(IOException::class)
    fun downloadTrackToCache(
        context: Context,
        cacheKey: String,
        uri: Uri,
        onProgress: ((Float) -> Unit)? = null
    ) {
        if (!uri.scheme.equals("http", ignoreCase = true) &&
            !uri.scheme.equals("https", ignoreCase = true) &&
            !uri.scheme.equals("vixy-yt", ignoreCase = true) &&
            !uri.scheme.equals("vixy-track", ignoreCase = true)
        ) {
            onProgress?.invoke(1f)
            return
        }

        val appContext = context.applicationContext
        val cache = getCache(appContext)
        if (isTrackCached(appContext, cacheKey, uri.toString())) {
            onProgress?.invoke(1f)
            return
        }

        val upstreamFactory = buildUpstreamFactory(appContext)
        val writeDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(0)
            .createDataSource()

        val dataSpec = DataSpec.Builder()
            .setUri(uri)
            .setKey(cacheKey)
            .build()

        onProgress?.invoke(0.02f)

        try {
            val writer = CacheWriter(
                writeDataSource,
                dataSpec,
                null
            ) { requestLength, bytesCached, _ ->
                val progress = if (requestLength > 0L) {
                    (bytesCached.toFloat() / requestLength.toFloat()).coerceIn(0.02f, 0.99f)
                } else {
                    (1f - 1f / (1f + bytesCached.toFloat() / 2_200_000f)).coerceIn(0.02f, 0.95f)
                }
                onProgress?.invoke(progress)
            }
            writer.cache()
            if (!isKeyFullyCached(cache, cacheKey)) {
                cachedKeyIndex.remove(cacheKey)
                runCatching { cache.removeResource(cacheKey) }
                throw IOException("No se pudo verificar el audio completo en caché.")
            }
            cachedKeyIndex.add(cacheKey)
            onProgress?.invoke(1f)
        } catch (t: Throwable) {
            cachedKeyIndex.remove(cacheKey)
            runCatching { cache.removeResource(cacheKey) }
            if (t is IOException) throw t
            throw IOException("Error descargando pista en caché: ${t.message}", t)
        }
    }

    fun removeTrackFromCache(context: Context, cacheKey: String) {
        cachedKeyIndex.remove(cacheKey)
        runCatching {
            getCache(context).removeResource(cacheKey)
        }
    }

    private class RetryableResolvingDataSource(
        private val upstream: DataSource
    ) : DataSource {

        private var activeUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        @Throws(IOException::class)
        override fun open(dataSpec: DataSpec): Long {
            val originalUri = dataSpec.uri
            val isResolvable = originalUri.scheme.equals("vixy-yt", ignoreCase = true) ||
                originalUri.scheme.equals("vixy-track", ignoreCase = true)
            if (!isResolvable) {
                activeUri = originalUri
                return upstream.open(dataSpec)
            }

            var lastError: IOException? = null
            for (attempt in 0..2) {
                val resolvedSpec = buildResolvedSpec(dataSpec, originalUri)
                activeUri = resolvedSpec.uri
                try {
                    return upstream.open(resolvedSpec)
                } catch (err: IOException) {
                    lastError = err
                    runCatching { upstream.close() }
                    if (attempt == 2 || !shouldRetryAfterInvalidation(err)) {
                        throw err
                    }
                    uriInvalidator?.invoke(originalUri, resolvedSpec.uri)
                }
            }
            throw lastError ?: IOException("Failed to open resolved audio stream")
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

        private fun buildResolvedSpec(
            originalSpec: DataSpec,
            originalUri: Uri
        ): DataSpec {
            val resolved = uriResolver?.invoke(originalUri)
            if (resolved == null || resolved.uri == originalUri) {
                return originalSpec
            }
            val builder = originalSpec.buildUpon().setUri(resolved.uri)
            if (resolved.headers.isNotEmpty() || !resolved.userAgent.isNullOrBlank()) {
                val mergedHeaders = originalSpec.httpRequestHeaders.toMutableMap().apply {
                    resolved.headers.forEach { (key, value) ->
                        if (key.isNotBlank()) put(key, value)
                    }
                    if (!resolved.userAgent.isNullOrBlank()) {
                        put("User-Agent", resolved.userAgent)
                    }
                }
                builder.setHttpRequestHeaders(mergedHeaders)
            }
            return builder.build()
        }

        private fun shouldRetryAfterInvalidation(error: Throwable): Boolean {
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

    fun isTrackCached(context: Context, cacheKey: String, uri: String): Boolean {
        if (!uri.startsWith("http", ignoreCase = true) &&
            !uri.startsWith("vixy-yt://") &&
            !uri.startsWith("vixy-track://")
        ) {
            return true
        }
        if (indexInitialized) {
            return cachedKeyIndex.contains(cacheKey)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Never trigger SimpleCache SQLite initialization on the Main thread
            return simpleCache?.let { isKeyFullyCached(it, cacheKey) } ?: false
        }
        return runCatching {
            getCache(context)
            cachedKeyIndex.contains(cacheKey)
        }.getOrDefault(false)
    }

    private fun isKeyFullyCached(cache: SimpleCache, cacheKey: String): Boolean {
        return runCatching {
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            if (contentLength > 0L) {
                cache.getCachedBytes(cacheKey, 0L, contentLength) >= contentLength
            } else {
                cache.getCachedBytes(cacheKey, 0L, 65_536L) >= 32_768L
            }
        }.getOrDefault(false)
    }

    fun getCacheSizeBytes(context: Context): Long {
        return runCatching { getCache(context).cacheSpace }.getOrDefault(0L)
    }

    fun getCacheDirectoryPath(context: Context): String {
        return File(context.applicationContext.cacheDir, CACHE_DIR_NAME).absolutePath
    }

    fun getTrackCachedBytes(context: Context, cacheKey: String): Long {
        if (cacheKey.isBlank() || Looper.myLooper() == Looper.getMainLooper()) return 0L
        return runCatching {
            val cache = getCache(context)
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            if (contentLength > 0L) {
                cache.getCachedBytes(cacheKey, 0L, contentLength)
            } else {
                cache.getCachedSpans(cacheKey).sumOf { it.length.coerceAtLeast(0L) }
            }
        }.getOrDefault(0L)
    }

    fun clearCache(context: Context) {
        cachedKeyIndex.clear()
        runCatching {
            val cache = getCache(context)
            cache.keys.toList().forEach { key ->
                cache.removeResource(key)
            }
        }
    }
}
