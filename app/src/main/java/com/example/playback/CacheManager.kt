package com.example.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Thread-safe singleton manager for Media3 SimpleCache + ResolvingDataSource.
 *
 * Architecture:
 * CacheDataSource (checks SimpleCache by stable customCacheKey = Track.id)
 *   └── ResolvingDataSource (lazily resolves vixy-yt://... on Media3 background thread)
 *         └── DefaultDataSource (file://, content://, http(s)://)
 */
@OptIn(UnstableApi::class)
object CacheManager {

    private const val CACHE_DIR_NAME = "vixy_audio_cache"
    private const val MAX_CACHE_BYTES = 150L * 1024L * 1024L // 150 MB LRU cap

    @Volatile
    private var simpleCache: SimpleCache? = null

    @Volatile
    private var uriResolver: ((Uri) -> ResolvedUriResult)? = null

    data class ResolvedUriResult(
        val uri: Uri,
        val userAgent: String? = null
    )

    /**
     * Registers a decoupled URI resolver (injected from VixyApp) so playback/
     * has zero direct dependency on YouTube or any specific remote extractor.
     */
    fun registerUriResolver(resolver: (Uri) -> ResolvedUriResult) {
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
     * - Remote HTTP/HTTPS and lazy vixy-yt:// streams resolved off the Main thread
     * - Transparent disk caching into SimpleCache keyed by Track.id
     */
    fun buildDataSourceFactory(context: Context): DataSource.Factory {
        val appContext = context.applicationContext
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)

        val baseFactory = DefaultDataSource.Factory(appContext, httpFactory)

        val resolvingFactory = ResolvingDataSource.Factory(baseFactory) { dataSpec ->
            val resolved = uriResolver?.invoke(dataSpec.uri)
            if (resolved == null || resolved.uri == dataSpec.uri) {
                dataSpec
            } else {
                val builder = dataSpec.buildUpon().setUri(resolved.uri)
                if (!resolved.userAgent.isNullOrBlank()) {
                    builder.setHttpRequestHeaders(mapOf("User-Agent" to resolved.userAgent))
                }
                builder.build()
            }
        }

        return CacheDataSource.Factory()
            .setCache(getCache(appContext))
            .setUpstreamDataSourceFactory(resolvingFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun isTrackCached(context: Context, cacheKey: String, uri: String): Boolean {
        if (!uri.startsWith("http", ignoreCase = true) && !uri.startsWith("vixy-yt://")) {
            return true
        }
        return runCatching {
            val cache = getCache(context)
            cache.getCachedBytes(cacheKey, 0L, 1024L) > 0L ||
                cache.getCachedBytes(uri, 0L, 1024L) > 0L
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
