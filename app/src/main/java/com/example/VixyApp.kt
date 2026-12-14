package com.example

import android.app.Application
import androidx.core.net.toUri
import com.example.data.local.VixyDatabase
import com.example.data.preferences.AmbientCustomConfigRepository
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

    lateinit var ambientConfigRepository: AmbientCustomConfigRepository
        private set

    lateinit var modularBridge: com.example.playback.VixyModularBridge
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
        ambientConfigRepository = AmbientCustomConfigRepository(this)

        val newPipeCatalogClient = com.example.data.source.newpipe.NewPipeCatalogClient(
            httpClient = CacheManager.sharedHttpClient
        )
        val audiusProvider = com.vixy.metadata.open.AudiusOpenProvider(
            httpClient = CacheManager.sharedHttpClient,
            onTrackMapped = { vixyTrack ->
                modularBridge.trackRegistry.put(vixyTrack)
            }
        )
        modularBridge = com.example.playback.VixyModularBridge(
            context = this,
            localProvider = localProvider,
            newPipeClient = newPipeCatalogClient,
            fallbackTrackLookup = { trackId ->
                database.trackDao().getTrackById(trackId)?.toDomain()?.let { domainTrack ->
                    with(com.example.playback.VixyModularBridge.Companion) {
                        domainTrack.toVixyTrack()
                    }
                }
            },
            audiusDirectResolver = com.vixy.core.model.AudioResolver { track ->
                audiusProvider.resolveDirectStream(track)
            }
        )

        val youtubeProvider = YoutubeOpenSourceProvider(
            newPipeClient = newPipeCatalogClient,
            qualityProvider = { audioPreferences.currentState().streamingQuality }
        )

        val remoteProviders = listOf(youtubeProvider)

        appScope.launch {
            CacheManager.warmUp(this@VixyApp)
        }

        // Bridge lazy vixy-yt:// and vixy-track:// URIs into Media3 ResolvingDataSource
        CacheManager.registerUriResolver(
            invalidator = { originalUri, failedUri ->
                val raw = originalUri.toString()
                when {
                    YoutubeOpenSourceProvider.isVixyYoutubeUri(raw) -> {
                        val videoId = YoutubeOpenSourceProvider.extractVideoId(raw)
                        youtubeProvider.invalidateCachedStream(
                            trackId = "yt_$videoId",
                            failedStreamUrl = failedUri?.toString()
                        )
                    }
                    com.vixy.audio.player.VixyMediaItemMapper.isVirtualTrackUri(originalUri) -> {
                        com.vixy.audio.player.VixyMediaItemMapper.extractTrackId(originalUri)?.let { id ->
                            modularBridge.resolutionCache.invalidate(id)
                        }
                    }
                }
            }
        ) { uri ->
            val raw = uri.toString()
            when {
                YoutubeOpenSourceProvider.isVixyYoutubeUri(raw) -> {
                    val resolved = youtubeProvider.resolveStreamBlocking(raw)
                    CacheManager.ResolvedUriResult(
                        uri = resolved.streamUrl.toUri(),
                        userAgent = resolved.requiredUserAgent
                    )
                }
                com.vixy.audio.player.VixyMediaItemMapper.isVirtualTrackUri(uri) -> {
                    modularBridge.resolveTrackBlocking(uri)
                }
                else -> CacheManager.ResolvedUriResult(uri = uri)
            }
        }

        val openMetadataProvider = com.vixy.metadata.open.OpenMetadataProvider(
            apiService = com.vixy.metadata.open.DeezerMusicBrainzApiService(
                httpClient = CacheManager.sharedHttpClient
            )
        )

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
            },
            openMetadataProvider = openMetadataProvider,
            audiusProvider = audiusProvider,
            virtualTrackRegistrar = { vixyTrack -> modularBridge.trackRegistry.put(vixyTrack) },
            virtualTrackEnricher = { trackId ->
                val existing = modularBridge.trackRegistry.get(trackId)
                if (existing != null && existing.isrc.isNullOrBlank()) {
                    val enriched = openMetadataProvider.enrichTrackDetails(existing)
                    modularBridge.trackRegistry.put(enriched)
                }
            },
            virtualStreamResolver = { track -> modularBridge.resolvePlayableStream(track) },
            virtualStreamInvalidator = { trackId -> modularBridge.resolutionCache.invalidate(trackId) }
        )
    }
}
