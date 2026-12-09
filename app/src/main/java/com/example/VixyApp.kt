package com.example

import android.app.Application
import androidx.core.net.toUri
import com.example.data.local.VixyDatabase
import com.example.data.preferences.ThemePreferencesRepository
import com.example.data.preferences.VixyAudioPreferences
import com.example.data.repository.TrackRepository
import com.example.data.source.LocalMediaStoreProvider
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.playback.CacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Lightweight Application container for Vixy (Veyra Team).
 * Wires decoupled AudioSourceProviders and injects the lazy stream URI resolver
 * into Media3's CacheManager without coupling playback/ to any specific remote source.
 */
class VixyApp : Application() {

    lateinit var trackRepository: TrackRepository
        private set

    lateinit var themePreferencesRepository: ThemePreferencesRepository
        private set

    lateinit var audioPreferences: VixyAudioPreferences
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val database = VixyDatabase.getInstance(this)
        val localProvider = LocalMediaStoreProvider(this)
        com.example.data.source.newpipe.NewPipeOkHttpDownloader.ensureInitialized(
            CacheManager.sharedHttpClient
        )
        themePreferencesRepository = ThemePreferencesRepository(this)
        audioPreferences = VixyAudioPreferences(this)

        val youtubeProvider = YoutubeOpenSourceProvider(
            newPipeClient = com.example.data.source.newpipe.NewPipeCatalogClient(
                httpClient = CacheManager.sharedHttpClient
            ),
            qualityProvider = { audioPreferences.currentState().streamingQuality }
        )

        val remoteProviders = listOf(youtubeProvider)

        appScope.launch {
            CacheManager.warmUp(this@VixyApp)
        }

        // Bridge lazy vixy-yt:// URIs into Media3 ResolvingDataSource with stale-URL invalidation
        CacheManager.registerUriResolver(
            invalidator = { originalUri, failedUri ->
                val raw = originalUri.toString()
                if (YoutubeOpenSourceProvider.isVixyYoutubeUri(raw)) {
                    val videoId = YoutubeOpenSourceProvider.extractVideoId(raw)
                    youtubeProvider.invalidateCachedStream(
                        trackId = "yt_$videoId",
                        failedStreamUrl = failedUri?.toString()
                    )
                }
            }
        ) { uri ->
            val raw = uri.toString()
            if (YoutubeOpenSourceProvider.isVixyYoutubeUri(raw)) {
                val resolved = youtubeProvider.resolveStreamBlocking(raw)
                CacheManager.ResolvedUriResult(
                    uri = resolved.streamUrl.toUri(),
                    userAgent = resolved.requiredUserAgent
                )
            } else {
                CacheManager.ResolvedUriResult(uri = uri)
            }
        }

        trackRepository = TrackRepository(
            trackDao = database.trackDao(),
            userPlaylistDao = database.userPlaylistDao(),
            localProvider = localProvider,
            remoteProviders = remoteProviders,
            isTrackCached = { cacheKey, uri -> CacheManager.isTrackCached(this, cacheKey, uri) },
            downloadTrackToCache = { track, onProgress ->
                CacheManager.downloadTrackToCache(
                    context = this,
                    cacheKey = track.id,
                    uri = track.parsedUri(),
                    onProgress = onProgress
                )
            },
            removeTrackFromCache = { cacheKey ->
                CacheManager.removeTrackFromCache(this, cacheKey)
            }
        )
    }
}
