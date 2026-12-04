package com.example.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Thread-safe singleton manager for Media3 SimpleCache + resilient OkHttp ResolvingDataSource.
 *
 * Architecture:
 * CacheDataSource (checks SimpleCache by stable customCacheKey = Track.id)
 *   └── RetryableResolvingDataSource (resolves vixy-yt://... on Media3 background thread,
 *       automatically invalidating and re-resolving once on HTTP 403/404/410 or edge timeout)
 *         └── DefaultDataSource (file://, content://, OkHttpStreamDataSource for http(s)://)
 */
@OptIn(UnstableApi::class)
object CacheManager {

    private const val CACHE_DIR_NAME = "vixy_audio_cache"
    private const val MAX_CACHE_BYTES = 150L * 1024L * 1024L // 150 MB LRU cap
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile
    private var simpleCache: SimpleCache? = null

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
        val userAgent: String? = null
    )

    /**
     * Registers decoupled URI resolver & invalidator hooks (injected from VixyApp) so playback/
     * has zero direct dependency on YouTube or any specific remote extractor.
     */
    fun registerUriResolver(
        invalidator: ((originalUri: Uri, failedUri: Uri?) -> Unit)? = null,
        resolver: (Uri) -> ResolvedUriResult
    ) {
        uriInvalidator = invalidator
        uriResolver = resolver
    }

    fun getCache(context: Context): SimpleCache {
        return simpleCache ?: synchronized(this) {
            simpleCache ?: run {
                val appContext = context.applicationContext
                val cacheDir = File(appContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
                val databaseProvider = StandaloneDatabaseProvider(appContext)
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
                SimpleCache(cacheDir, evictor, databaseProvider).also {
                    simpleCache = it
                }
            }
        }
    }

    /**
     * Builds a unified DataSource.Factory supporting:
     * - Local content:// & file:// URIs via DefaultDataSource
     * - Remote HTTP/HTTPS and lazy vixy-yt:// streams resolved off the Main thread via OkHttp
     * - Transparent single retry after stream-cache invalidation if a CDN URL expires (403/404/410)
     * - Disk caching into SimpleCache keyed by Track.id
     */
    fun buildDataSourceFactory(context: Context): DataSource.Factory {
        val appContext = context.applicationContext
        val httpFactory = OkHttpStreamDataSource.Factory(
            callFactory = sharedHttpClient,
            defaultUserAgent = DEFAULT_USER_AGENT
        )
        val baseFactory = DefaultDataSource.Factory(appContext, httpFactory)

        val resilientFactory = DataSource.Factory {
            RetryableResolvingDataSource(baseFactory.createDataSource())
        }

        return CacheDataSource.Factory()
            .setCache(getCache(appContext))
            .setUpstreamDataSourceFactory(resilientFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private class RetryableResolvingDataSource(
        private val upstream: DataSource
    ) : DataSource {

        private var activeUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        @Throws(IOException::class)
        override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
            val originalUri = dataSpec.uri
            val isResolvable = originalUri.scheme.equals("vixy-yt", ignoreCase = true)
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
            originalSpec: androidx.media3.datasource.DataSpec,
            originalUri: Uri
        ): androidx.media3.datasource.DataSpec {
            val resolved = uriResolver?.invoke(originalUri)
            if (resolved == null || resolved.uri == originalUri) {
                return originalSpec
            }
            val builder = originalSpec.buildUpon().setUri(resolved.uri)
            if (!resolved.userAgent.isNullOrBlank()) {
                val mergedHeaders = originalSpec.httpRequestHeaders.toMutableMap().apply {
                    put("User-Agent", resolved.userAgent)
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
        if (!uri.startsWith("http", ignoreCase = true) && !uri.startsWith("vixy-yt://")) {
            return true
        }
        return runCatching {
            val cache = getCache(context)
            cache.getCachedBytes(cacheKey, 0L, 65_536L) >= 16_384L ||
                cache.getCachedBytes(uri, 0L, 65_536L) >= 16_384L
        }.getOrDefault(false)
    }

    fun getCacheSizeBytes(context: Context): Long {
        return runCatching { getCache(context).cacheSpace }.getOrDefault(0L)
    }

    fun clearCache(context: Context) {
        runCatching {
            val cache = getCache(context)
            cache.keys.toList().forEach { key ->
                cache.removeResource(key)
            }
        }
    }
}
