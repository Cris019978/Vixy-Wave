package com.example.ui.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.VixyApp
import com.example.data.model.ArtistOriginKind
import com.example.data.model.AudioSourceType
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteLoadState
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.SearchResultPage
import com.example.data.model.SearchSourceMode
import com.example.data.model.Track
import com.example.data.model.UserPlaylist
import com.example.data.preferences.AmbientAction
import com.example.data.preferences.AmbientCustomConfig
import com.example.data.preferences.AmbientElementConfig
import com.example.data.preferences.AmbientElementId
import com.example.data.preferences.AmbientPoint
import com.example.data.preferences.VixySoundPreferencesState
import com.example.data.repository.LyricsRepository
import com.example.data.repository.RecommendationTopic
import com.example.data.repository.TrackLyrics
import com.example.data.source.ArtistSearchMatcher
import com.example.playback.CacheManager
import com.example.playback.PlaybackController
import com.example.playback.PlaybackStateSnapshot
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.MiniPlayerVisualStyle
import com.example.theme.NavBarVisualStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraAccent
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraSurfaceMode
import com.example.theme.VeyraThemeMode
import com.example.theme.VeyraThemeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

enum class QueueFilter {
    ALL,
    LOCAL,
    REMOTE_FREE
}

data class CollectionDetailState(
    val title: String,
    val subtitle: String,
    val badge: String,
    val artworkUri: String? = null,
    val tracks: List<Track> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val userPlaylistId: String? = null
)

data class ArtistProfileUiState(
    val artistName: String,
    val browseId: String? = null,
    val artworkUri: String? = null,
    val bannerUri: String? = null,
    val origin: ArtistOriginKind = ArtistOriginKind.ONLINE,
    val releases: List<ArtistReleaseUiItem> = emptyList(),
    val topTracks: List<Track> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val songsBrowseId: String? = null,
    val songsBrowseParams: String? = null,
    val showAllTracks: Boolean = false,
    val isLoadingAllTracks: Boolean = false,
    val hasFetchedAllTracks: Boolean = false
) {
    val displayedTracks: List<Track>
        get() = if (showAllTracks || topTracks.size <= INITIAL_PREVIEW_TRACK_COUNT) {
            topTracks
        } else {
            topTracks.take(INITIAL_PREVIEW_TRACK_COUNT)
        }

    val shouldShowAllButton: Boolean
        get() = topTracks.isNotEmpty() && (
            showAllTracks ||
                !hasFetchedAllTracks ||
                topTracks.size > INITIAL_PREVIEW_TRACK_COUNT
            )

    companion object {
        const val INITIAL_PREVIEW_TRACK_COUNT = 5
    }
}

enum class VixyNotificationKind {
    PLAYBACK,
    DOWNLOAD_COMPLETE,
    LIBRARY_SCAN,
    PLAYLIST_CREATED
}

data class VixyNotificationItem(
    val id: String,
    val title: String,
    val message: String,
    val timestampMs: Long,
    val kind: VixyNotificationKind,
    val trackId: String? = null
)

sealed interface LyricsLoadState {
    data object Idle : LyricsLoadState
    data object Loading : LyricsLoadState
    data class Loaded(val lyrics: TrackLyrics) : LyricsLoadState
    data class Empty(val reason: String) : LyricsLoadState
}

data class PlayerUiState(
    val allTracks: List<Track> = emptyList(),
    val filteredTracks: List<Track> = emptyList(),
    val activeQueueTracks: List<Track> = emptyList(),
    val currentQueueIndex: Int = -1,
    val mostPlayedTracks: List<Track> = emptyList(),
    val currentTrack: Track? = null,
    val playback: PlaybackStateSnapshot = PlaybackStateSnapshot(),
    val theme: VeyraThemeState = VeyraThemeState(),
    val queueFilter: QueueFilter = QueueFilter.ALL,
    val isScanningLibrary: Boolean = false,
    val isResolvingStream: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val isPlayerExpanded: Boolean = false,
    val selectedTopic: RecommendationTopic = RecommendationTopic.FOR_YOU
) {
    val showMorphingLoader: Boolean
        get() = isScanningLibrary || isResolvingStream || playback.isBuffering

    val nextTrack: Track?
        get() {
            if (activeQueueTracks.size <= 1) return null
            val idx = currentQueueIndex.takeIf { it in activeQueueTracks.indices }
                ?: activeQueueTracks.indexOfFirst { it.id == currentTrack?.id }
            if (idx < 0) return activeQueueTracks.getOrNull(1)
            return if (idx + 1 < activeQueueTracks.size) {
                activeQueueTracks[idx + 1]
            } else if (playback.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL) {
                activeQueueTracks.firstOrNull()
            } else {
                null
            }
        }

    val previousTrack: Track?
        get() {
            if (activeQueueTracks.size <= 1) return null
            val idx = currentQueueIndex.takeIf { it in activeQueueTracks.indices }
                ?: activeQueueTracks.indexOfFirst { it.id == currentTrack?.id }
            if (idx < 0) return null
            return if (idx - 1 >= 0) {
                activeQueueTracks[idx - 1]
            } else if (playback.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL) {
                activeQueueTracks.lastOrNull()
            } else {
                null
            }
        }
}

class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VixyApp
    private val trackRepository = app.trackRepository
    private val themePrefs = app.themePreferencesRepository
    private val audioPrefs = app.audioPreferences
    private val ambientConfigRepo = app.ambientConfigRepository
    private val lyricsRepository = LyricsRepository()
    private val playbackController = PlaybackController(application, viewModelScope)
    val soundPreferences: StateFlow<VixySoundPreferencesState> = audioPrefs.state
    val ambientCustomConfig: StateFlow<AmbientCustomConfig> = ambientConfigRepo.state
    val ambientConfigCacheBytes: StateFlow<Int> = ambientConfigRepo.cacheSizeBytes

    private val queueFilter = MutableStateFlow(QueueFilter.ALL)
    private val isScanning = MutableStateFlow(false)
    private val isResolvingStream = MutableStateFlow(false)
    private val hasPermission = MutableStateFlow(trackRepository.hasLocalAudioPermission())
    private val isPlayerExpanded = MutableStateFlow(false)
    private val selectedTopic = MutableStateFlow(RecommendationTopic.FOR_YOU)
    private val searchFilter = MutableStateFlow(RemoteSearchFilter.ALL)

    private val _searchSourceMode = MutableStateFlow(SearchSourceMode.YOUTUBE)
    val searchSourceMode: StateFlow<SearchSourceMode> = _searchSourceMode.asStateFlow()

    private val _searchState = MutableStateFlow<RemoteLoadState<SearchResultPage>>(RemoteLoadState.Idle)
    val searchState: StateFlow<RemoteLoadState<SearchResultPage>> = _searchState.asStateFlow()

    private val _recommendationsState =
        MutableStateFlow<RemoteLoadState<List<RecommendedPlaylist>>>(RemoteLoadState.Loading())
    val recommendationsState: StateFlow<RemoteLoadState<List<RecommendedPlaylist>>> =
        _recommendationsState.asStateFlow()

    private val _audiusRecommendedPlaylists = MutableStateFlow<List<RecommendedPlaylist>>(emptyList())
    val audiusRecommendedPlaylists: StateFlow<List<RecommendedPlaylist>> =
        _audiusRecommendedPlaylists.asStateFlow()

    private val _homeRecommendedSongs = MutableStateFlow<List<Track>>(emptyList())
    val homeRecommendedSongs: StateFlow<List<Track>> = _homeRecommendedSongs.asStateFlow()

    private val _yearMixesAndHits = MutableStateFlow<List<RecommendedPlaylist>>(emptyList())
    val yearMixesAndHits: StateFlow<List<RecommendedPlaylist>> = _yearMixesAndHits.asStateFlow()

    private val _collectionDetail = MutableStateFlow<CollectionDetailState?>(null)
    val collectionDetail: StateFlow<CollectionDetailState?> = _collectionDetail.asStateFlow()

    private val _artistProfile = MutableStateFlow<ArtistProfileUiState?>(null)
    val artistProfile: StateFlow<ArtistProfileUiState?> = _artistProfile.asStateFlow()

    private val _lyricsState = MutableStateFlow<LyricsLoadState>(LyricsLoadState.Idle)
    val lyricsState: StateFlow<LyricsLoadState> = _lyricsState.asStateFlow()

    private val _lyricsOffsetMs = MutableStateFlow(0L)
    val lyricsOffsetMs: StateFlow<Long> = _lyricsOffsetMs.asStateFlow()

    private val _downloadingTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadingTrackIds: StateFlow<Set<String>> = _downloadingTrackIds.asStateFlow()

    private val _downloadingTracks = MutableStateFlow<Map<String, Track>>(emptyMap())
    val downloadingTracks: StateFlow<Map<String, Track>> = _downloadingTracks.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, Float>> = _downloadProgress.asStateFlow()

    private val _collectionDownloadProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val collectionDownloadProgress: StateFlow<Pair<Int, Int>?> = _collectionDownloadProgress.asStateFlow()

    private val _sleepTimerMinutes = MutableStateFlow<Int?>(null)
    val sleepTimerMinutes: StateFlow<Int?> = _sleepTimerMinutes.asStateFlow()

    private val _sleepTimerRemainingSeconds = MutableStateFlow<Int?>(null)
    val sleepTimerRemainingSeconds: StateFlow<Int?> = _sleepTimerRemainingSeconds.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _notifications = MutableStateFlow<List<VixyNotificationItem>>(emptyList())
    val notifications: StateFlow<List<VixyNotificationItem>> = _notifications.asStateFlow()

    val recentSearches: StateFlow<List<String>> = themePrefs.recentSearches
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private var initialQueueSeeded = false
    private var downloadJob: Job? = null
    private var searchJob: Job? = null
    private var resolveJob: Job? = null
    private var recommendationJob: Job? = null
    private var homeDiscoveryJob: Job? = null
    private var collectionDetailJob: Job? = null
    private var artistProfileJob: Job? = null
    private var artistAllSongsJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var qualitySwitchJob: Job? = null
    private var lastSearchQuery: String = ""
    private var lastRecordedPlayTrackId: String? = null
    private var lastNotifiedPausedTrackId: String? = null

    val userPlaylists: StateFlow<List<UserPlaylist>> = trackRepository.observeUserPlaylists()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private var lastCombineTracksRef: List<Track>? = null
    private var cachedCombineTracksById: Map<String, Track> = emptyMap()
    private var lastCombineFilter: QueueFilter? = null
    private var cachedCombineFiltered: List<Track> = emptyList()

    val uiState: StateFlow<PlayerUiState> = combine(
        trackRepository.observeAllTracks(),
        trackRepository.observeMostPlayed(),
        playbackController.state,
        themePrefs.themeState,
        queueFilter,
        isScanning,
        isResolvingStream,
        hasPermission,
        isPlayerExpanded,
        selectedTopic
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val tracks = values[0] as List<Track>
        @Suppress("UNCHECKED_CAST")
        val mostPlayed = values[1] as List<Track>
        val playback = values[2] as PlaybackStateSnapshot
        val theme = values[3] as VeyraThemeState
        val filter = values[4] as QueueFilter
        val scanning = values[5] as Boolean
        val resolving = values[6] as Boolean
        val permission = values[7] as Boolean
        val expanded = values[8] as Boolean
        val topic = values[9] as RecommendationTopic

        val tracksChanged = lastCombineTracksRef !== tracks
        if (tracksChanged) {
            lastCombineTracksRef = tracks
            cachedCombineTracksById = tracks.associateBy { it.id }
        }
        if (tracksChanged || lastCombineFilter != filter) {
            lastCombineFilter = filter
            cachedCombineFiltered = when (filter) {
                QueueFilter.ALL -> tracks
                QueueFilter.LOCAL -> tracks.filter { it.sourceType == AudioSourceType.LOCAL }
                QueueFilter.REMOTE_FREE -> tracks.filter { it.sourceType == AudioSourceType.REMOTE_FREE }
            }
        }
        val tracksById = cachedCombineTracksById
        val filtered = cachedCombineFiltered

        val hydratedLiveQueue = if (playback.queueTracks.isEmpty()) {
            emptyList()
        } else {
            playback.queueTracks.map { item -> tracksById[item.id] ?: item }
        }
        val activeQueue = if (hydratedLiveQueue.isNotEmpty()) hydratedLiveQueue else filtered

        val currentTrack = tracksById[playback.currentMediaId]
            ?: hydratedLiveQueue.getOrNull(playback.currentIndex)
            ?: hydratedLiveQueue.firstOrNull { it.id == playback.currentMediaId }
            ?: filtered.firstOrNull()
            ?: tracks.firstOrNull()

        val resolvedIdx = if (playback.currentIndex in activeQueue.indices) {
            playback.currentIndex
        } else {
            activeQueue.indexOfFirst { it.id == currentTrack?.id }
        }

        PlayerUiState(
            allTracks = tracks,
            filteredTracks = filtered,
            activeQueueTracks = activeQueue,
            currentQueueIndex = resolvedIdx,
            mostPlayedTracks = mostPlayed,
            currentTrack = currentTrack,
            playback = playback,
            theme = theme,
            queueFilter = filter,
            isScanningLibrary = scanning,
            isResolvingStream = resolving,
            hasAudioPermission = permission,
            isPlayerExpanded = expanded,
            selectedTopic = topic
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PlayerUiState(hasAudioPermission = trackRepository.hasLocalAudioPermission())
        )

    init {
        refreshCatalogs()
        loadRecommendations(RecommendationTopic.FOR_YOU)
        loadHomeDiscoverySections()
        observeInitialQueueSeed()
        observeUserPlaylistsSync()
        observeActivePlaybackForPlayCounts()
        observePlaybackErrors()
        observeAudioEffectsSync()
    }

    private fun observeInitialQueueSeed() {
        viewModelScope.launch {
            combine(
                trackRepository.observeAllTracks(),
                playbackController.state.map { it.isConnected }.distinctUntilChanged()
            ) { tracks, isConnected -> tracks to isConnected }
                .collect { (tracks, isConnected) ->
                    if (!initialQueueSeeded && isConnected && tracks.isNotEmpty() &&
                        playbackController.currentQueueCount() == 0
                    ) {
                        initialQueueSeeded = true
                        seedInitialQueue(tracks)
                    }
                }
        }
    }

    private fun observeAudioEffectsSync() {
        viewModelScope.launch {
            audioPrefs.state.collect { sound ->
                playbackController.setDspConfig(sound.toAudioDspConfig())
            }
        }
        viewModelScope.launch {
            playbackController.state
                .map { it.audioEffectsState }
                .distinctUntilChanged()
                .collect { fx ->
                    if (!fx.hasValidSession) return@collect
                    if (fx.normalizerRequested && !fx.normalizerApplied && !fx.normalizerSupported) {
                        audioPrefs.setSmartNormalizationEnabled(false)
                        _events.emit("Normalizador no compatible en este dispositivo")
                    }
                    if (fx.enhancerRequested && !fx.enhancerApplied && !fx.enhancerSupported) {
                        audioPrefs.setDspPreset(com.vixy.audio.dsp.VixyDspPreset.NEUTRO)
                        _events.emit("Enhancer no compatible en este dispositivo")
                    }
                    if (fx.bassBoostRequested && !fx.bassBoostApplied && !fx.bassBoostSupported) {
                        audioPrefs.setBassBoostEnabled(false)
                        _events.emit("Refuerzo de graves no compatible en este dispositivo")
                    }
                }
        }
    }

    private fun observeUserPlaylistsSync() {
        viewModelScope.launch {
            userPlaylists.collect { playlists ->
                val openId = _collectionDetail.value?.userPlaylistId ?: return@collect
                val updated = playlists.firstOrNull { it.id == openId }
                if (updated == null) {
                    _collectionDetail.value = null
                } else {
                    _collectionDetail.value = buildUserPlaylistDetailState(updated)
                }
            }
        }
    }

    private fun buildUserPlaylistDetailState(playlist: UserPlaylist): CollectionDetailState {
        val countLabel = if (playlist.trackCount == 1) "1 pista" else "${playlist.trackCount} pistas"
        return CollectionDetailState(
            title = playlist.name,
            subtitle = countLabel,
            badge = "MI PLAYLIST",
            artworkUri = playlist.artworkUri,
            tracks = playlist.tracks,
            isLoading = false,
            errorMessage = if (playlist.tracks.isEmpty()) {
                "Esta playlist aún no tiene canciones. Usa «Añadir canciones» en el menú superior."
            } else null,
            userPlaylistId = playlist.id
        )
    }

    private fun observePlaybackErrors() {
        viewModelScope.launch {
            playbackController.state
                .map { snapshot -> snapshot.errorMessage to snapshot.currentMediaId }
                .distinctUntilChanged()
                .collect { (errorMsg, mediaId) ->
                    if (!errorMsg.isNullOrBlank()) {
                        if (!mediaId.isNullOrBlank()) {
                            trackRepository.invalidateStreamCache(mediaId)
                        }
                        _events.tryEmit("Error de reproducción: $errorMsg")
                    }
                }
        }
    }

    private fun observeActivePlaybackForPlayCounts() {
        viewModelScope.launch {
            playbackController.state.collect { snapshot ->
                val mediaId = snapshot.currentMediaId
                if (shouldRecordPlay(snapshot, lastRecordedPlayTrackId) && !mediaId.isNullOrBlank()) {
                    lastRecordedPlayTrackId = mediaId
                    lastNotifiedPausedTrackId = null
                    trackRepository.recordTrackPlay(mediaId)
                } else if (!snapshot.isPlaying && !mediaId.isNullOrBlank() && snapshot.positionMs > 0L) {
                    if (lastNotifiedPausedTrackId != mediaId) {
                        lastNotifiedPausedTrackId = mediaId
                        val currentTitle = uiState.value.currentTrack?.title ?: "Tu música se detuvo."
                        pushNotification(
                            id = "playback_paused_$mediaId",
                            title = "Reproducción en pausa",
                            message = currentTitle,
                            kind = VixyNotificationKind.PLAYBACK,
                            trackId = mediaId
                        )
                    }
                } else if (!snapshot.isPlaying && mediaId == null) {
                    lastRecordedPlayTrackId = null
                }
            }
        }
    }

    private fun pushNotification(
        id: String,
        title: String,
        message: String,
        kind: VixyNotificationKind,
        trackId: String? = null
    ) {
        val item = VixyNotificationItem(
            id = id,
            title = title,
            message = message,
            timestampMs = System.currentTimeMillis(),
            kind = kind,
            trackId = trackId
        )
        _notifications.value = (listOf(item) + _notifications.value.filterNot { it.id == id }).take(25)
    }

    fun clearNotifications() {
        _notifications.value = emptyList()
    }

    fun expandPlayer() {
        isPlayerExpanded.value = true
    }

    fun collapsePlayer() {
        isPlayerExpanded.value = false
    }

    fun selectRecommendationTopic(topic: RecommendationTopic) {
        if (selectedTopic.value == topic && _recommendationsState.value is RemoteLoadState.Success) {
            return
        }
        selectedTopic.value = topic
        loadRecommendations(topic)
    }

    fun refreshRecommendations() {
        loadRecommendations(selectedTopic.value)
    }

    private fun loadRecommendations(topic: RecommendationTopic) {
        recommendationJob?.cancel()
        recommendationJob = viewModelScope.launch {
            _recommendationsState.value = RemoteLoadState.Loading()
            _recommendationsState.value = trackRepository.fetchRecommendedPlaylists(topic)
        }
    }

    fun loadHomeDiscoverySections() {
        homeDiscoveryJob?.cancel()
        homeDiscoveryJob = viewModelScope.launch {
            launch {
                val audiusPlaylists = runCatching {
                    trackRepository.fetchAudiusRecommendedPlaylists(limit = 10)
                }.getOrDefault(emptyList())
                if (audiusPlaylists.isNotEmpty()) {
                    _audiusRecommendedPlaylists.value = audiusPlaylists
                }
            }
            launch {
                val songs = runCatching {
                    trackRepository.fetchHomeRecommendedSongs(limit = 18)
                }.getOrDefault(emptyList())
                if (songs.isNotEmpty()) {
                    _homeRecommendedSongs.value = songs
                }
            }
            launch {
                val yearMixes = runCatching {
                    trackRepository.fetchYearMixesAndHits(limit = 6)
                }.getOrDefault(emptyList())
                if (yearMixes.isNotEmpty()) {
                    _yearMixesAndHits.value = yearMixes
                }
            }
        }
    }

    fun connectPlaybackService() {
        val current = audioPrefs.currentState()
        playbackController.setCrossfadeConfig(
            enabled = current.crossfadeEnabled,
            seconds = current.crossfadeSeconds
        )
        playbackController.setPreloadConfig(current.preloadOnlineEnabled)
        playbackController.connect()
    }

    fun disconnectPlaybackService() {
        persistCurrentAnchor()
        playbackController.disconnect()
    }

    fun onAudioPermissionResult(granted: Boolean) {
        hasPermission.value = granted
        if (granted) {
            refreshLocalLibrary()
        }
    }

    fun refreshCatalogs() {
        viewModelScope.launch {
            isScanning.value = true
            trackRepository.refreshRemoteProviders()
            if (trackRepository.hasLocalAudioPermission()) {
                hasPermission.value = true
                trackRepository.refreshLocalLibrary()
            }
            isScanning.value = false
        }
    }

    fun refreshLocalLibrary() {
        viewModelScope.launch {
            hasPermission.value = trackRepository.hasLocalAudioPermission()
            if (!hasPermission.value) return@launch
            isScanning.value = true
            val found = trackRepository.refreshLocalLibrary()
            isScanning.value = false
            pushNotification(
                id = "scan_${System.currentTimeMillis()}",
                title = "Biblioteca actualizada",
                message = "$found pistas locales disponibles sin conexión.",
                kind = VixyNotificationKind.LIBRARY_SCAN
            )
            if (selectedTopic.value == RecommendationTopic.LOCAL_MIX ||
                selectedTopic.value == RecommendationTopic.FOR_YOU
            ) {
                loadRecommendations(selectedTopic.value)
            }
        }
    }

    // --- Online Search (Paginated & Cancellable) ---

    fun setSearchFilter(filter: RemoteSearchFilter) {
        if (searchFilter.value == filter) return
        searchFilter.value = filter
        if (lastSearchQuery.isNotBlank()) {
            submitSearchImmediate(lastSearchQuery)
        }
    }

    fun onSearchQueryChanged(rawQuery: String) {
        val trimmed = rawQuery.trim()
        if (trimmed == lastSearchQuery && _searchState.value is RemoteLoadState.Success) {
            return
        }
        lastSearchQuery = trimmed
        searchJob?.cancel()

        if (trimmed.isEmpty()) {
            _searchState.value = RemoteLoadState.Idle
            return
        }

        val activeFilter = searchFilter.value
        val activeSource = _searchSourceMode.value
        searchJob = viewModelScope.launch {
            delay(350L)
            _searchState.value = RemoteLoadState.Loading(isPagination = false)
            _searchState.value = trackRepository.searchOnline(
                query = trimmed,
                filter = activeFilter,
                pageToken = null,
                sourceMode = activeSource
            )
        }
    }

    fun submitSearchImmediate(rawQuery: String) {
        val trimmed = rawQuery.trim()
        lastSearchQuery = trimmed
        searchJob?.cancel()

        if (trimmed.isEmpty()) {
            _searchState.value = RemoteLoadState.Idle
            return
        }

        val activeFilter = searchFilter.value
        val activeSource = _searchSourceMode.value
        searchJob = viewModelScope.launch {
            themePrefs.addRecentSearch(trimmed)
            _searchState.value = RemoteLoadState.Loading(isPagination = false)
            _searchState.value = trackRepository.searchOnline(
                query = trimmed,
                filter = activeFilter,
                pageToken = null,
                sourceMode = activeSource
            )
        }
    }

    fun setSearchSourceMode(mode: SearchSourceMode) {
        if (_searchSourceMode.value == mode) return
        _searchSourceMode.value = mode
        searchJob?.cancel()
        val activeQuery = lastSearchQuery.trim()
        if (activeQuery.isEmpty()) {
            _searchState.value = RemoteLoadState.Idle
            return
        }
        val activeFilter = searchFilter.value
        searchJob = viewModelScope.launch {
            _searchState.value = RemoteLoadState.Loading(isPagination = false)
            _searchState.value = trackRepository.searchOnline(
                query = activeQuery,
                filter = activeFilter,
                pageToken = null,
                sourceMode = mode
            )
        }
    }

    fun removeRecentSearch(query: String) {
        viewModelScope.launch { themePrefs.removeRecentSearch(query) }
    }

    fun clearRecentSearches() {
        viewModelScope.launch { themePrefs.clearRecentSearches() }
    }

    fun loadNextSearchPage() {
        val current = _searchState.value as? RemoteLoadState.Success ?: return
        val nextToken = current.data.nextPageToken ?: return
        val activeFilter = searchFilter.value
        val activeSource = _searchSourceMode.value

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val result = trackRepository.searchOnline(
                query = current.data.query,
                filter = activeFilter,
                pageToken = nextToken,
                sourceMode = activeSource
            )
            _searchState.value = when (result) {
                is RemoteLoadState.Success -> {
                    val matchedNames = current.data.artistShortcuts
                        .map { it.name }
                        .ifEmpty { listOfNotNull(current.data.artistShortcut?.name) }
                    val mergedSongs = (current.data.items + result.data.items)
                        .distinctBy { it.id }
                        .let { songs ->
                            if (matchedNames.isNotEmpty()) {
                                ArtistSearchMatcher.prioritizeSongsForArtists(songs, matchedNames, current.data.query)
                            } else {
                                songs
                            }
                        }
                    val mergedCols =
                        (current.data.collections + result.data.collections).distinctBy { it.browseId }
                    val mergedArtists =
                        (current.data.artists + result.data.artists).distinctBy { it.browseId ?: it.name.lowercase() }
                    RemoteLoadState.Success(
                        current.data.copy(
                            items = mergedSongs,
                            collections = mergedCols,
                            artists = mergedArtists,
                            nextPageToken = result.data.nextPageToken
                        )
                    )
                }
                is RemoteLoadState.Empty -> current.copy(
                    data = current.data.copy(nextPageToken = null)
                )
                is RemoteLoadState.Error -> {
                    _events.tryEmit(result.error.userMessage)
                    current
                }
                else -> current
            }
        }
    }

    fun retrySearch() {
        if (lastSearchQuery.isNotBlank()) {
            submitSearchImmediate(lastSearchQuery)
        }
    }

    fun cancelActiveSearch() {
        searchJob?.cancel()
        searchJob = null
    }

    fun playRemoteOrRecommendedTrack(track: Track, expandPlayerAfter: Boolean = false) {
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val prepared = trackRepository.prepareTrackForPlayback(track)
                prepared.onSuccess { readyTrack ->
                    val upcoming = collectUpcomingSeedTracks(readyTrack.id)
                    playbackController.playTrackWithUpcoming(readyTrack, upcoming)
                    if (lastRecordedPlayTrackId == readyTrack.id) {
                        lastRecordedPlayTrackId = null
                    }
                    if (expandPlayerAfter) {
                        isPlayerExpanded.value = true
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo resolver el stream.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    private fun collectUpcomingSeedTracks(currentId: String): List<Track> {
        val searchItems = (_searchState.value as? RemoteLoadState.Success)?.data?.items
            .orEmpty()
            .filter { it.sourceType == AudioSourceType.REMOTE_FREE }
        val recItems = (_recommendationsState.value as? RemoteLoadState.Success)
            ?.data?.flatMap { it.tracks }
            .orEmpty()
            .filter { it.sourceType == AudioSourceType.REMOTE_FREE }
        val orderedPool = (searchItems + recItems)
            .distinctBy { it.id }
            .filter { it.id != currentId }
        val idxInSearch = searchItems.indexOfFirst { it.id == currentId }
        val ordered = if (idxInSearch >= 0 && idxInSearch + 1 < searchItems.size) {
            val tail = searchItems.drop(idxInSearch + 1)
            (tail + orderedPool).distinctBy { it.id }
        } else {
            orderedPool
        }
        return ordered.take(25)
    }

    fun playQueueTrackAt(index: Int) {
        val snapshot = uiState.value
        val target = snapshot.activeQueueTracks.getOrNull(index) ?: return
        val timelineIndex = snapshot.playback.resolveTimelineIndex(index)
        if (!target.isLazyResolvable() || target.isCachedOffline) {
            playbackController.jumpToQueueIndex(timelineIndex)
            if (lastRecordedPlayTrackId == target.id) {
                lastRecordedPlayTrackId = null
            }
            return
        }
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val prepared = trackRepository.prepareTrackForPlayback(target)
                prepared.onSuccess { readyTrack ->
                    playbackController.jumpToQueueIndex(timelineIndex, readyTrack)
                    if (lastRecordedPlayTrackId == readyTrack.id) {
                        lastRecordedPlayTrackId = null
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo reproducir la pista.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun startSimilarWave() {
        val current = uiState.value.currentTrack
        val seedQuery = current?.artist?.takeIf { it.isNotBlank() }?.let { "$it mix" }
            ?: "electronic chill mix"
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val searchRes = trackRepository.searchOnline(seedQuery, RemoteSearchFilter.SONGS, null)
                val pool = when (searchRes) {
                    is RemoteLoadState.Success -> searchRes.data.items
                    else -> emptyList()
                }.ifEmpty {
                    (uiState.value.mostPlayedTracks + uiState.value.allTracks).shuffled()
                }.filter { it.id != current?.id }
                    .take(20)

                if (pool.isEmpty()) {
                    _events.tryEmit("No hay suficientes pistas para iniciar un mix.")
                } else {
                    trackRepository.saveRemoteTracksToLibrary(pool)
                    playbackController.enqueueTracks(pool)
                    _events.tryEmit("Mix similar añadido: ${pool.size} pistas siguientes")
                }
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackController.setPlaybackSpeed(speed)
    }

    fun setEqualizerPreset(presetIndex: Int) {
        playbackController.setEqualizerPreset(presetIndex)
    }

    fun setSleepTimerMinutes(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _sleepTimerMinutes.value = null
            _sleepTimerRemainingSeconds.value = null
            _events.tryEmit("Temporizador desactivado")
            return
        }
        var remainingSeconds = minutes * 60
        _sleepTimerMinutes.value = minutes
        _sleepTimerRemainingSeconds.value = remainingSeconds
        _events.tryEmit("La música se detendrá en $minutes min")
        sleepTimerJob = viewModelScope.launch {
            while (remainingSeconds > 0) {
                delay(1_000L)
                remainingSeconds--
                _sleepTimerRemainingSeconds.value = if (remainingSeconds > 0) remainingSeconds else null
                _sleepTimerMinutes.value = if (remainingSeconds > 0) (remainingSeconds + 59) / 60 else null
            }
            if (uiState.value.playback.isPlaying) {
                playbackController.togglePlayPause()
            }
            _events.tryEmit("Temporizador finalizado · Reproducción pausada")
        }
    }

    fun loadLyricsForCurrentTrack(forceRefresh: Boolean = false) {
        val track = uiState.value.currentTrack
        if (track == null) {
            _lyricsState.value = LyricsLoadState.Empty("Selecciona una canción para ver la letra.")
            return
        }
        val currentLoaded = _lyricsState.value
        if (!forceRefresh && currentLoaded is LyricsLoadState.Loaded && currentLoaded.lyrics.trackId == track.id) {
            return
        }
        _lyricsOffsetMs.value = 0L
        lyricsJob?.cancel()
        lyricsJob = viewModelScope.launch {
            _lyricsState.value = LyricsLoadState.Loading
            val fetched = lyricsRepository.fetchLyrics(
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs
            )
            _lyricsState.value = if (fetched.isEmpty) {
                LyricsLoadState.Empty("No se encontró letra disponible para \"${track.title}\".")
            } else {
                LyricsLoadState.Loaded(fetched)
            }
        }
    }

    fun adjustLyricsOffset(deltaMs: Long) {
        _lyricsOffsetMs.value = (_lyricsOffsetMs.value + deltaMs).coerceIn(-10_000L, 10_000L)
    }

    fun resetLyricsOffset() {
        _lyricsOffsetMs.value = 0L
    }

    fun addSearchTrackToQueue(track: Track) {
        viewModelScope.launch {
            trackRepository.saveRemoteTrackToLibrary(track)
            playbackController.enqueueTrack(track)
            _events.tryEmit("En cola: ${track.title}")
        }
    }

    fun playRecommendedPlaylist(playlist: RecommendedPlaylist) {
        if (playlist.tracks.isEmpty()) {
            _events.tryEmit("Esta playlist no tiene pistas disponibles.")
            return
        }
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val firstTrack = playlist.tracks.first()
                val preparedFirst = trackRepository.prepareTrackForPlayback(firstTrack)
                preparedFirst.onSuccess { readyFirst ->
                    val rest = playlist.tracks.drop(1)
                    trackRepository.saveRemoteTracksToLibrary(rest)
                    val fullQueue = listOf(readyFirst) + rest
                    playbackController.setQueueAndPlay(
                        tracks = fullQueue,
                        startIndex = 0,
                        startPositionMs = 0L,
                        autoPlay = true
                    )
                    if (lastRecordedPlayTrackId == readyFirst.id) {
                        lastRecordedPlayTrackId = null
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo iniciar la playlist.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun enqueueRecommendedPlaylist(playlist: RecommendedPlaylist) {
        if (playlist.tracks.isEmpty()) return
        viewModelScope.launch {
            trackRepository.saveRemoteTracksToLibrary(playlist.tracks)
            playbackController.enqueueTracks(playlist.tracks)
            _events.tryEmit("Playlist en cola: ${playlist.title} (${playlist.trackCount} pistas)")
        }
    }

    fun playCollection(collection: RemoteMusicCollection) {
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val tracksResult = trackRepository.fetchCollectionTracks(collection)
                tracksResult.onSuccess { tracks ->
                    val first = tracks.first()
                    val preparedFirst = trackRepository.prepareTrackForPlayback(first)
                    preparedFirst.onSuccess { readyFirst ->
                        val rest = tracks.drop(1)
                        trackRepository.saveRemoteTracksToLibrary(rest)
                        val fullQueue = listOf(readyFirst) + rest
                        playbackController.setQueueAndPlay(
                            tracks = fullQueue,
                            startIndex = 0,
                            startPositionMs = 0L,
                            autoPlay = true
                        )
                        if (lastRecordedPlayTrackId == readyFirst.id) {
                            lastRecordedPlayTrackId = null
                        }
                    }.onFailure { err ->
                        _events.tryEmit(err.localizedMessage ?: "No se pudo reproducir el álbum o playlist.")
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se encontraron pistas en ${collection.title}.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun openRecommendedPlaylist(playlist: RecommendedPlaylist) {
        collectionDetailJob?.cancel()
        _collectionDetail.value = CollectionDetailState(
            title = playlist.title,
            subtitle = playlist.subtitle,
            badge = playlist.badge,
            artworkUri = playlist.artworkUri,
            tracks = playlist.tracks,
            isLoading = false
        )
    }

    fun openSmartCollection(
        title: String,
        subtitle: String,
        badge: String,
        tracks: List<Track>
    ) {
        collectionDetailJob?.cancel()
        _collectionDetail.value = CollectionDetailState(
            title = title,
            subtitle = subtitle,
            badge = badge,
            artworkUri = tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
            tracks = tracks,
            isLoading = false,
            errorMessage = if (tracks.isEmpty()) "Aún no hay pistas en esta sección." else null
        )
    }

    fun openRemoteCollection(collection: RemoteMusicCollection) {
        collectionDetailJob?.cancel()
        _collectionDetail.value = CollectionDetailState(
            title = collection.title,
            subtitle = collection.subtitle,
            badge = collection.kind.labelEs,
            artworkUri = collection.artworkUri,
            tracks = emptyList(),
            isLoading = true
        )
        collectionDetailJob = viewModelScope.launch {
            val result = trackRepository.fetchCollectionTracks(collection)
            result.onSuccess { tracks ->
                _collectionDetail.value = CollectionDetailState(
                    title = collection.title,
                    subtitle = collection.subtitle,
                    badge = "${collection.kind.labelEs} · ${tracks.size} pistas",
                    artworkUri = collection.artworkUri ?: tracks.firstOrNull()?.artworkUri,
                    tracks = tracks,
                    isLoading = false
                )
            }.onFailure { err ->
                _collectionDetail.value = _collectionDetail.value?.copy(
                    isLoading = false,
                    errorMessage = err.localizedMessage ?: "No se encontraron pistas."
                )
            }
        }
    }

    fun openGenreCollection(genreTitle: String, query: String) {
        collectionDetailJob?.cancel()
        _collectionDetail.value = CollectionDetailState(
            title = genreTitle,
            subtitle = "Selección Vixy · Explorar",
            badge = "GÉNERO",
            artworkUri = null,
            tracks = emptyList(),
            isLoading = true
        )
        collectionDetailJob = viewModelScope.launch {
            val result = trackRepository.searchOnline(query, RemoteSearchFilter.SONGS, pageToken = null)
            when (result) {
                is RemoteLoadState.Success -> {
                    val tracks = result.data.items
                    _collectionDetail.value = CollectionDetailState(
                        title = genreTitle,
                        subtitle = "${tracks.size} pistas",
                        badge = "GÉNERO",
                        artworkUri = tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                        tracks = tracks,
                        isLoading = false
                    )
                }
                else -> {
                    val fallback = uiState.value.allTracks.filter {
                        it.title.contains(genreTitle, ignoreCase = true) ||
                            it.artist.contains(genreTitle, ignoreCase = true) ||
                            it.album.contains(genreTitle, ignoreCase = true)
                    }.ifEmpty { uiState.value.allTracks.take(25) }
                    _collectionDetail.value = CollectionDetailState(
                        title = genreTitle,
                        subtitle = "${fallback.size} pistas locales",
                        badge = "GÉNERO",
                        artworkUri = fallback.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                        tracks = fallback,
                        isLoading = false,
                        errorMessage = if (fallback.isEmpty()) "No se pudieron cargar canciones para $genreTitle." else null
                    )
                }
            }
        }
    }

    fun openUserPlaylist(playlist: UserPlaylist) {
        collectionDetailJob?.cancel()
        _collectionDetail.value = buildUserPlaylistDetailState(playlist)
    }

    fun createUserPlaylist(
        name: String,
        initialTracks: List<Track> = emptyList(),
        openAfterCreate: Boolean = true
    ) {
        viewModelScope.launch {
            val created = trackRepository.createUserPlaylist(name, initialTracks)
            _events.tryEmit("Playlist creada: ${created.name}")
            pushNotification(
                id = "playlist_${created.id}",
                title = "Lista creada",
                message = "${created.name} (${created.trackCount} canciones)",
                kind = VixyNotificationKind.PLAYLIST_CREATED
            )
            if (openAfterCreate) {
                openUserPlaylist(created)
            }
        }
    }

    fun addTracksToUserPlaylist(playlistId: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            trackRepository.addTracksToUserPlaylist(playlistId, tracks)
            _events.tryEmit("Añadidas ${tracks.size} canciones a la playlist")
        }
    }

    fun removeTrackFromUserPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch {
            trackRepository.removeTrackFromUserPlaylist(playlistId, trackId)
            _events.tryEmit("Canción quitada de la playlist")
        }
    }

    fun renameUserPlaylist(playlistId: String, newName: String) {
        viewModelScope.launch {
            trackRepository.renameUserPlaylist(playlistId, newName)
            _events.tryEmit("Playlist renombrada")
        }
    }

    fun deleteUserPlaylist(playlistId: String) {
        viewModelScope.launch {
            trackRepository.deleteUserPlaylist(playlistId)
            if (_collectionDetail.value?.userPlaylistId == playlistId) {
                _collectionDetail.value = null
            }
            _events.tryEmit("Playlist eliminada")
        }
    }

    fun playUserPlaylist(playlist: UserPlaylist) {
        if (playlist.tracks.isEmpty()) {
            openUserPlaylist(playlist)
            return
        }
        openUserPlaylist(playlist)
        playCollectionDetailAt(0)
    }

    fun enqueueUserPlaylist(playlist: UserPlaylist) {
        if (playlist.tracks.isEmpty()) {
            _events.tryEmit("Esta playlist no tiene pistas todavía.")
            return
        }
        viewModelScope.launch {
            trackRepository.saveRemoteTracksToLibrary(playlist.tracks)
            playbackController.enqueueTracks(playlist.tracks)
            _events.tryEmit("Playlist en cola: ${playlist.name} (${playlist.trackCount} pistas)")
        }
    }

    fun closeCollectionDetail() {
        collectionDetailJob?.cancel()
        _collectionDetail.value = null
    }

    fun playCollectionDetailAt(startIndex: Int = 0) {
        val detail = _collectionDetail.value ?: return
        val tracks = detail.tracks
        if (tracks.isEmpty()) return
        val clamped = startIndex.coerceIn(0, tracks.lastIndex)
        val reordered = if (clamped == 0) tracks else tracks.drop(clamped) + tracks.take(clamped)

        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val firstTrack = reordered.first()
                val preparedFirst = trackRepository.prepareTrackForPlayback(firstTrack)
                preparedFirst.onSuccess { readyFirst ->
                    val rest = reordered.drop(1)
                    trackRepository.saveRemoteTracksToLibrary(rest)
                    val fullQueue = listOf(readyFirst) + rest
                    playbackController.setQueueAndPlay(
                        tracks = fullQueue,
                        startIndex = 0,
                        startPositionMs = 0L,
                        autoPlay = true
                    )
                    if (lastRecordedPlayTrackId == readyFirst.id) {
                        lastRecordedPlayTrackId = null
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo reproducir la pista.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun enqueueCollectionDetail() {
        val detail = _collectionDetail.value ?: return
        val tracks = detail.tracks
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            trackRepository.saveRemoteTracksToLibrary(tracks)
            playbackController.enqueueTracks(tracks)
            _events.tryEmit("Añadida a la cola: ${detail.title} (${tracks.size} pistas)")
        }
    }

    fun closeArtistProfile() {
        artistProfileJob?.cancel()
        artistAllSongsJob?.cancel()
        _artistProfile.value = null
    }

    fun openArtistProfile(
        artistName: String,
        browseId: String? = null,
        initialArtworkUri: String? = null
    ) {
        val cleanName = ArtistSearchMatcher.cleanArtistDisplayName(artistName)
            .ifBlank { artistName.trim() }
        if (cleanName.isBlank()) return

        artistProfileJob?.cancel()
        artistAllSongsJob?.cancel()

        val allLibraryTracks = uiState.value.allTracks
        val localTracks = allLibraryTracks.filter { track ->
            (track.sourceType == AudioSourceType.LOCAL || track.isCachedOffline) &&
                ArtistSearchMatcher.isSameArtist(track.artist, cleanName)
        }.sortedWith(compareByDescending<Track> { it.playCount }.thenBy { it.title })

        val localAlbums = localTracks
            .filter { it.album.isNotBlank() && !it.album.equals("YouTube Music", ignoreCase = true) }
            .groupBy { it.album.trim() }
            .entries
            .map { (albumTitle, tracks) ->
                ArtistReleaseUiItem.LocalAlbum(
                    key = "${ArtistSearchMatcher.normalize(cleanName)}_${ArtistSearchMatcher.normalize(albumTitle)}",
                    title = albumTitle,
                    subtitle = "Local · ${tracks.size} pistas",
                    artworkUri = tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri,
                    tracks = tracks
                )
            }

        val hasLocalOnlyTracks = localTracks.any { it.sourceType == AudioSourceType.LOCAL }
        val initialArtwork = initialArtworkUri
            ?: localTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
        val initialOrigin = if (hasLocalOnlyTracks) ArtistOriginKind.HYBRID else ArtistOriginKind.ONLINE

        _artistProfile.value = ArtistProfileUiState(
            artistName = cleanName,
            browseId = browseId,
            artworkUri = initialArtwork,
            bannerUri = initialArtwork,
            origin = initialOrigin,
            releases = localAlbums,
            topTracks = localTracks,
            isLoading = true
        )

        artistProfileJob = viewModelScope.launch {
            val remoteResult = trackRepository.fetchArtistProfile(cleanName, browseId)
            val remote = remoteResult.getOrNull()

            if (remote != null && (remote.topSongs.isNotEmpty() || remote.releases.isNotEmpty())) {
                val localKeys = localTracks.map {
                    "${ArtistSearchMatcher.normalize(it.title)}|${ArtistSearchMatcher.normalize(it.artist)}"
                }.toSet()
                val dedupedRemoteSongs = remote.topSongs.filterNot { rt ->
                    "${ArtistSearchMatcher.normalize(rt.title)}|${ArtistSearchMatcher.normalize(rt.artist)}" in localKeys
                }
                val mergedTracks = ArtistSearchMatcher.deduplicateArtistTracks(
                    tracks = localTracks + dedupedRemoteSongs,
                    maxTracks = 300
                )

                val localAlbumNorms = localAlbums.map { ArtistSearchMatcher.normalize(it.title) }.toSet()
                val remoteReleases = remote.releases
                    .filterNot { ArtistSearchMatcher.normalize(it.title) in localAlbumNorms }
                    .map { ArtistReleaseUiItem.RemoteAlbum(it) }
                val mergedReleases: List<ArtistReleaseUiItem> = localAlbums + remoteReleases

                val resolvedOrigin = when {
                    hasLocalOnlyTracks && (remote.topSongs.isNotEmpty() || remote.releases.isNotEmpty()) ->
                        ArtistOriginKind.HYBRID
                    hasLocalOnlyTracks -> ArtistOriginKind.LOCAL
                    else -> ArtistOriginKind.ONLINE
                }
                val resolvedArt = remote.artworkUri
                    ?: initialArtwork
                    ?: mergedReleases.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri
                    ?: mergedTracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.artworkUri

                _artistProfile.value = ArtistProfileUiState(
                    artistName = remote.name.ifBlank { cleanName },
                    browseId = remote.browseId ?: browseId,
                    artworkUri = resolvedArt,
                    bannerUri = remote.bannerUri ?: resolvedArt,
                    origin = resolvedOrigin,
                    releases = mergedReleases,
                    topTracks = mergedTracks,
                    isLoading = false,
                    errorMessage = null,
                    songsBrowseId = remote.songsBrowseId,
                    songsBrowseParams = remote.songsBrowseParams,
                    showAllTracks = false,
                    isLoadingAllTracks = false,
                    hasFetchedAllTracks = false
                )
            } else {
                val fallbackOrigin = if (hasLocalOnlyTracks) ArtistOriginKind.LOCAL else ArtistOriginKind.ONLINE
                _artistProfile.value = ArtistProfileUiState(
                    artistName = cleanName,
                    browseId = browseId,
                    artworkUri = initialArtwork,
                    bannerUri = initialArtwork,
                    origin = fallbackOrigin,
                    releases = localAlbums,
                    topTracks = localTracks,
                    isLoading = false,
                    errorMessage = if (localTracks.isEmpty()) {
                        remoteResult.exceptionOrNull()?.localizedMessage
                    } else null
                )
            }
        }
    }

    fun toggleShowAllArtistSongs() {
        val current = _artistProfile.value ?: return
        if (current.isLoadingAllTracks) return

        if (current.hasFetchedAllTracks) {
            _artistProfile.value = current.copy(showAllTracks = !current.showAllTracks)
            return
        }

        val targetArtistKey = ArtistSearchMatcher.normalize(current.artistName)
        _artistProfile.value = current.copy(
            showAllTracks = true,
            isLoadingAllTracks = true
        )

        artistAllSongsJob?.cancel()
        artistAllSongsJob = viewModelScope.launch {
            val remoteReleases = current.releases
                .filterIsInstance<ArtistReleaseUiItem.RemoteAlbum>()
                .map { it.collection }

            val allResult = trackRepository.fetchAllArtistSongs(
                artistName = current.artistName,
                browseId = current.browseId,
                songsBrowseId = current.songsBrowseId,
                songsBrowseParams = current.songsBrowseParams,
                releases = remoteReleases,
                seedTracks = current.topTracks
            )

            val latest = _artistProfile.value ?: return@launch
            if (ArtistSearchMatcher.normalize(latest.artistName) != targetArtistKey) return@launch

            val localAndCached = latest.topTracks.filter {
                it.sourceType == AudioSourceType.LOCAL || it.isCachedOffline
            }
            val fetched = allResult.getOrNull().orEmpty()
            val mergedAll = ArtistSearchMatcher.deduplicateArtistTracks(
                tracks = localAndCached + latest.topTracks + fetched,
                maxTracks = 300
            )
            val resolvedOrigin = when {
                localAndCached.any { it.sourceType == AudioSourceType.LOCAL } &&
                    (mergedAll.any { it.sourceType == AudioSourceType.REMOTE_FREE } || latest.releases.isNotEmpty()) ->
                    ArtistOriginKind.HYBRID
                localAndCached.any { it.sourceType == AudioSourceType.LOCAL } -> ArtistOriginKind.LOCAL
                else -> latest.origin
            }

            _artistProfile.value = latest.copy(
                origin = resolvedOrigin,
                topTracks = mergedAll,
                showAllTracks = true,
                isLoadingAllTracks = false,
                hasFetchedAllTracks = true
            )
        }
    }

    fun playArtistProfileAt(startIndex: Int = 0, shuffle: Boolean = false) {
        val profile = _artistProfile.value ?: return
        val tracks = profile.topTracks
        if (tracks.isEmpty()) {
            _events.tryEmit("No hay pistas disponibles para ${profile.artistName}.")
            return
        }
        val queueOrder = if (shuffle) {
            tracks.shuffled()
        } else {
            val clamped = startIndex.coerceIn(0, tracks.lastIndex)
            if (clamped == 0) tracks else tracks.drop(clamped) + tracks.take(clamped)
        }

        if (shuffle && !playbackController.state.value.shuffleEnabled) {
            playbackController.toggleShuffle()
        }

        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val firstTrack = queueOrder.first()
                val preparedFirst = trackRepository.prepareTrackForPlayback(firstTrack)
                preparedFirst.onSuccess { readyFirst ->
                    val rest = queueOrder.drop(1)
                    trackRepository.saveRemoteTracksToLibrary(rest)
                    val fullQueue = listOf(readyFirst) + rest
                    playbackController.setQueueAndPlay(
                        tracks = fullQueue,
                        startIndex = 0,
                        startPositionMs = 0L,
                        autoPlay = true
                    )
                    if (lastRecordedPlayTrackId == readyFirst.id) {
                        lastRecordedPlayTrackId = null
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo reproducir la pista.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun enqueueCollection(collection: RemoteMusicCollection) {
        viewModelScope.launch {
            val result = trackRepository.fetchCollectionTracks(collection)
            result.onSuccess { tracks ->
                trackRepository.saveRemoteTracksToLibrary(tracks)
                playbackController.enqueueTracks(tracks)
                _events.tryEmit("${collection.kind.labelEs} en cola: ${collection.title} (${tracks.size} pistas)")
            }.onFailure { err ->
                _events.tryEmit(err.localizedMessage ?: "No se pudo añadir ${collection.title}.")
            }
        }
    }

    // --- Playback Controls ---

    fun playTrack(track: Track) {
        val queue = uiState.value.filteredTracks.ifEmpty { uiState.value.allTracks }
        val index = queue.indexOfFirst { it.id == track.id }.takeIf { it >= 0 } ?: 0
        if (!track.isLazyResolvable() || track.isCachedOffline) {
            playbackController.setQueueAndPlay(queue, index, startPositionMs = 0L, autoPlay = true)
            if (lastRecordedPlayTrackId == track.id) {
                lastRecordedPlayTrackId = null
            }
            return
        }

        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val prepared = trackRepository.prepareTrackForPlayback(track)
                prepared.onSuccess { readyTrack ->
                    val updatedQueue = queue.toMutableList()
                    if (index in updatedQueue.indices && updatedQueue[index].id == readyTrack.id) {
                        updatedQueue[index] = readyTrack
                    } else {
                        updatedQueue.add(0, readyTrack)
                    }
                    val targetIdx = updatedQueue.indexOfFirst { it.id == readyTrack.id }.coerceAtLeast(0)
                    playbackController.setQueueAndPlay(updatedQueue, targetIdx, startPositionMs = 0L, autoPlay = true)
                    if (lastRecordedPlayTrackId == readyTrack.id) {
                        lastRecordedPlayTrackId = null
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo resolver el stream.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun playTracksFromCollection(
        tracks: List<Track>,
        startIndex: Int = 0,
        shuffle: Boolean = false
    ) {
        if (tracks.isEmpty()) return
        val queueOrder = if (shuffle) tracks.shuffled() else tracks
        val targetIndex = if (shuffle) 0 else startIndex.coerceIn(0, queueOrder.lastIndex)
        val targetTrack = queueOrder[targetIndex]

        if (shuffle && !playbackController.state.value.shuffleEnabled) {
            playbackController.toggleShuffle()
        }

        if (!targetTrack.isLazyResolvable() || targetTrack.isCachedOffline) {
            playbackController.setQueueAndPlay(
                tracks = queueOrder,
                startIndex = targetIndex,
                startPositionMs = 0L,
                autoPlay = true
            )
            if (lastRecordedPlayTrackId == targetTrack.id) {
                lastRecordedPlayTrackId = null
            }
            return
        }

        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            isResolvingStream.value = true
            try {
                val prepared = trackRepository.prepareTrackForPlayback(targetTrack)
                prepared.onSuccess { readyTrack ->
                    val updatedQueue = queueOrder.toMutableList()
                    updatedQueue[targetIndex] = readyTrack
                    trackRepository.saveRemoteTracksToLibrary(updatedQueue)
                    playbackController.setQueueAndPlay(
                        tracks = updatedQueue,
                        startIndex = targetIndex,
                        startPositionMs = 0L,
                        autoPlay = true
                    )
                    if (lastRecordedPlayTrackId == readyTrack.id) {
                        lastRecordedPlayTrackId = null
                    }
                }.onFailure { err ->
                    _events.tryEmit(err.localizedMessage ?: "No se pudo reproducir la pista.")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                isResolvingStream.value = false
            }
        }
    }

    fun togglePlayPause() {
        val state = uiState.value
        if (playbackController.currentQueueCount() == 0 && state.allTracks.isNotEmpty()) {
            val first = state.allTracks.first()
            playbackController.setQueueAndPlay(state.allTracks, 0, autoPlay = true)
            if (lastRecordedPlayTrackId == first.id) {
                lastRecordedPlayTrackId = null
            }
        } else {
            playbackController.togglePlayPause()
        }
    }

    fun seekTo(positionMs: Long) {
        playbackController.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        playbackController.seekBy(deltaMs)
    }

    fun moveQueueTrackUp(originalIndex: Int) {
        val currentIdx = uiState.value.currentQueueIndex
        val targetIdx = if (originalIndex > currentIdx + 1) {
            originalIndex - 1
        } else if (originalIndex < currentIdx && originalIndex > 0) {
            originalIndex - 1
        } else {
            return
        }
        playbackController.moveQueueItem(originalIndex, targetIdx)
    }

    fun removeQueueTrackAt(originalIndex: Int) {
        playbackController.removeQueueItemAt(originalIndex)
    }

    fun clearUpcomingQueue() {
        playbackController.clearUpcomingQueue()
        _events.tryEmit("Cola siguiente limpiada")
    }

    fun downloadTrackOffline(track: Track) {
        if (track.sourceType == AudioSourceType.LOCAL) {
            _events.tryEmit("Archivo local ya disponible sin conexión")
            return
        }
        if (track.isCachedOffline) {
            _events.tryEmit("Ya descargada en caché: ${track.title}")
            return
        }
        if (track.id in _downloadingTrackIds.value) {
            _events.tryEmit("Descargando ${track.title}…")
            return
        }
        viewModelScope.launch {
            _downloadingTrackIds.update { it + track.id }
            _downloadingTracks.update { it + (track.id to track) }
            _downloadProgress.update { it + (track.id to 0.02f) }
            _events.tryEmit("Descargando en caché: ${track.title}")
            val lastEmitTimeMs = longArrayOf(0L)
            val lastProgress = floatArrayOf(0f)
            val result = try {
                trackRepository.downloadTrackForOffline(track) { progress ->
                    emitThrottledDownloadProgress(track.id, progress, lastEmitTimeMs, lastProgress)
                }
            } finally {
                _downloadingTrackIds.update { it - track.id }
                _downloadingTracks.update { it - track.id }
                _downloadProgress.update { it - track.id }
            }
            result.onSuccess { cached ->
                _collectionDetail.update { detail ->
                    detail?.copy(tracks = detail.tracks.map { if (it.id == cached.id) cached else it })
                }
                pushNotification(
                    id = "download_${cached.id}",
                    title = "Descarga completada",
                    message = cached.title,
                    kind = VixyNotificationKind.DOWNLOAD_COMPLETE,
                    trackId = cached.id
                )
                _events.tryEmit("Lista sin conexión: ${cached.title}")
            }.onFailure { err ->
                _events.tryEmit(err.localizedMessage ?: "No se pudo descargar ${track.title}")
            }
        }
    }

    private fun emitThrottledDownloadProgress(
        trackId: String,
        rawProgress: Float,
        lastEmitTimeMs: LongArray,
        lastProgress: FloatArray
    ) {
        val clamped = rawProgress.coerceIn(0.02f, 1f)
        val now = android.os.SystemClock.elapsedRealtime()
        val delta = kotlin.math.abs(clamped - lastProgress[0])
        if (clamped < 0.99f && delta < 0.015f && (now - lastEmitTimeMs[0]) < 60L) {
            return
        }
        lastEmitTimeMs[0] = now
        lastProgress[0] = clamped
        _downloadProgress.update { it + (trackId to clamped) }
    }

    fun toggleDownloadOrRemoveTrack(track: Track) {
        if (track.sourceType == AudioSourceType.LOCAL) {
            _events.tryEmit("Archivo local disponible sin conexión")
            return
        }
        if (track.id in _downloadingTrackIds.value) {
            _events.tryEmit("Descargando ${track.title}…")
            return
        }
        if (track.isCachedOffline) {
            viewModelScope.launch {
                trackRepository.removeTrackFromOfflineCache(track)
                _collectionDetail.value = _collectionDetail.value?.let { detail ->
                    detail.copy(
                        tracks = detail.tracks.map {
                            if (it.id == track.id) it.copy(isCachedOffline = false) else it
                        }
                    )
                }
                _events.tryEmit("Eliminada de caché: ${track.title}")
            }
        } else {
            downloadTrackOffline(track)
        }
    }

    fun downloadCollectionDetailOffline() {
        val detail = _collectionDetail.value ?: return
        val pending = detail.tracks.filter {
            it.sourceType != AudioSourceType.LOCAL && !it.isCachedOffline
        }
        if (pending.isEmpty()) {
            _events.tryEmit("Toda la playlist ya está disponible sin conexión")
            return
        }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            val total = pending.size
            val completed = AtomicInteger(0)
            _collectionDownloadProgress.value = 0 to total
            _events.tryEmit("Descargando $total pistas en caché…")
            val semaphore = Semaphore(3)
            coroutineScope {
                pending.map { track ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            _downloadingTrackIds.update { it + track.id }
                            _downloadingTracks.update { it + (track.id to track) }
                            _downloadProgress.update { it + (track.id to 0.02f) }
                            val lastEmitTimeMs = longArrayOf(0L)
                            val lastProgress = floatArrayOf(0f)
                            val res = try {
                                trackRepository.downloadTrackForOffline(track) { progress ->
                                    emitThrottledDownloadProgress(track.id, progress, lastEmitTimeMs, lastProgress)
                                }
                            } finally {
                                _downloadingTrackIds.update { it - track.id }
                                _downloadingTracks.update { it - track.id }
                                _downloadProgress.update { it - track.id }
                            }
                            res.onSuccess { cached ->
                                val done = completed.incrementAndGet()
                                _collectionDetail.update { cur ->
                                    cur?.copy(tracks = cur.tracks.map { if (it.id == cached.id) cached else it })
                                }
                                _collectionDownloadProgress.value = done to total
                            }.onFailure {
                                _collectionDownloadProgress.value = completed.get() to total
                            }
                        }
                    }
                }.awaitAll()
            }
            _collectionDownloadProgress.value = null
            _events.tryEmit("Descargadas ${completed.get()}/$total pistas para escuchar sin Internet")
        }
    }

    fun skipNext() {
        playbackController.skipNext()
    }

    fun skipPrevious() {
        playbackController.skipPrevious()
    }

    fun toggleShuffle() {
        playbackController.toggleShuffle()
    }

    fun playShuffleMix() {
        val pool = (uiState.value.mostPlayedTracks + uiState.value.allTracks)
            .distinctBy { it.id }
            .ifEmpty {
                val rec = _recommendationsState.value as? RemoteLoadState.Success
                rec?.data?.flatMap { it.tracks }?.distinctBy { it.id }.orEmpty()
            }
        if (pool.isEmpty()) {
            _events.tryEmit("Añade o busca canciones primero para mezclar.")
            return
        }
        if (!playbackController.state.value.shuffleEnabled) {
            playbackController.toggleShuffle()
        }
        val shuffled = pool.shuffled()
        val first = shuffled.first()
        if (first.isLazyResolvable() && !first.isCachedOffline) {
            playRecommendedPlaylist(
                RecommendedPlaylist(
                    id = "mix_shuffle",
                    title = "Mix Aleatorio",
                    subtitle = "Vixy",
                    badge = "${shuffled.size} PISTAS",
                    artworkUri = first.artworkUri,
                    tracks = shuffled
                )
            )
        } else {
            playbackController.setQueueAndPlay(shuffled, startIndex = 0, startPositionMs = 0L, autoPlay = true)
        }
    }

    fun toggleFavoriteCurrentTrack() {
        val current = uiState.value.currentTrack ?: return
        toggleFavoriteTrack(current)
    }

    fun toggleFavoriteTrack(track: Track) {
        viewModelScope.launch {
            val isFav = trackRepository.toggleFavorite(track)
            _events.tryEmit(
                if (isFav) "Añadida a Favoritas: ${track.title}"
                else "Quitada de Favoritas: ${track.title}"
            )
        }
    }

    fun cycleRepeatMode() {
        playbackController.cycleRepeatMode()
    }

    fun setQueueFilter(filter: QueueFilter) {
        queueFilter.value = filter
    }

    fun setAccent(accent: VeyraAccent) {
        viewModelScope.launch { themePrefs.setAccent(accent) }
    }

    fun setThemeMode(mode: VeyraThemeMode) {
        viewModelScope.launch { themePrefs.setThemeMode(mode) }
    }

    fun setSurfaceMode(mode: VeyraSurfaceMode) {
        viewModelScope.launch { themePrefs.setSurfaceMode(mode) }
    }

    fun setProgressStyle(style: ProgressVisualStyle) {
        viewModelScope.launch { themePrefs.setProgressStyle(style) }
    }

    fun setDisplayMode(mode: VeyraDisplayMode) {
        viewModelScope.launch { themePrefs.setDisplayMode(mode) }
    }

    fun setArtworkStyle(style: ArtworkDisplayStyle) {
        viewModelScope.launch { themePrefs.setArtworkStyle(style) }
    }

    fun setPlayerStyle(style: PlayerVisualStyle) {
        viewModelScope.launch { themePrefs.setPlayerStyle(style) }
    }

    fun setNavBarStyle(style: NavBarVisualStyle) {
        viewModelScope.launch { themePrefs.setNavBarStyle(style) }
    }

    fun setMiniPlayerStyle(style: MiniPlayerVisualStyle) {
        viewModelScope.launch { themePrefs.setMiniPlayerStyle(style) }
    }

    fun setMiniPlayerDynamicPalette(enabled: Boolean) {
        viewModelScope.launch { themePrefs.setMiniPlayerDynamicPalette(enabled) }
    }

    fun setDynamicBackground(enabled: Boolean) {
        viewModelScope.launch { themePrefs.setDynamicBackground(enabled) }
    }

    fun setReduceAnimations(enabled: Boolean) {
        viewModelScope.launch { themePrefs.setReduceAnimations(enabled) }
    }

    fun setSyncLyricsEnabled(enabled: Boolean) {
        viewModelScope.launch { themePrefs.setSyncLyricsEnabled(enabled) }
    }

    fun setHarmoniaVisualizerEnabled(enabled: Boolean) {
        viewModelScope.launch { themePrefs.setHarmoniaVisualizerEnabled(enabled) }
    }

    fun setHarmoniaVisualizerStyle(style: com.example.theme.HarmoniaVisualizerStyle) {
        viewModelScope.launch { themePrefs.setHarmoniaVisualizerStyle(style) }
    }

    fun setHarmoniaLyricsAutoScroll(enabled: Boolean) {
        viewModelScope.launch { themePrefs.setHarmoniaLyricsAutoScroll(enabled) }
    }

    fun setSmartNormalizationEnabled(enabled: Boolean) {
        val confirmed = audioPrefs.setSmartNormalizationEnabled(enabled)
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setBassBoostEnabled(enabled: Boolean) {
        val confirmed = audioPrefs.setBassBoostEnabled(enabled)
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setBassBoostStrength(strength: Int, autoEnable: Boolean = true) {
        val confirmed = audioPrefs.setBassBoostStrength(
            strength = strength,
            autoEnableWhenPositive = autoEnable
        )
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setDspPreset(preset: com.vixy.audio.dsp.VixyDspPreset) {
        val confirmed = audioPrefs.setDspPreset(preset)
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {
        val confirmed = audioPrefs.setCustomBandGain(bandIndex, gainDb)
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setEqualizerBandGains(gainsDb: List<Float>) {
        val confirmed = audioPrefs.setCustomBandGains(gainsDb)
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun resetEqualizer() {
        val confirmed = audioPrefs.resetEqualizerToNeutro()
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setDspEnhancerEnabled(enabled: Boolean) {
        val confirmed = audioPrefs.setDspEnhancerEnabled(enabled)
        playbackController.setDspConfig(confirmed.toAudioDspConfig())
    }

    fun setCrossfadeEnabled(enabled: Boolean) {
        val confirmed = audioPrefs.setCrossfadeEnabled(enabled)
        playbackController.setCrossfadeConfig(
            enabled = confirmed.crossfadeEnabled,
            seconds = confirmed.crossfadeSeconds
        )
    }

    fun setCrossfadeSeconds(seconds: Int, autoEnable: Boolean = false) {
        val confirmed = audioPrefs.setCrossfadeSeconds(
            seconds = seconds,
            autoEnableWhenAdjusted = autoEnable
        )
        playbackController.setCrossfadeConfig(
            enabled = confirmed.crossfadeEnabled,
            seconds = confirmed.crossfadeSeconds
        )
    }

    fun setPreloadOnlineEnabled(enabled: Boolean) {
        val confirmed = audioPrefs.setPreloadOnlineEnabled(enabled)
        playbackController.setPreloadConfig(confirmed.preloadOnlineEnabled)
    }

    fun updateAmbientCustomConfig(transform: (AmbientCustomConfig) -> AmbientCustomConfig) {
        ambientConfigRepo.update(transform)
    }

    fun updateAmbientElementPosition(id: AmbientElementId, xNorm: Float, yNorm: Float) {
        ambientConfigRepo.updateElementPosition(id, xNorm, yNorm)
    }

    fun updateAmbientElementConfig(
        id: AmbientElementId,
        transform: (AmbientElementConfig) -> AmbientElementConfig
    ) {
        ambientConfigRepo.updateElementConfig(id, transform)
    }

    fun addAmbientCustomGesture(
        name: String,
        action: AmbientAction,
        points: List<AmbientPoint>
    ) {
        ambientConfigRepo.addCustomGesture(name, action, points)
    }

    fun toggleAmbientCustomGesture(id: String, enabled: Boolean) {
        ambientConfigRepo.toggleCustomGesture(id, enabled)
    }

    fun deleteAmbientCustomGesture(id: String) {
        ambientConfigRepo.deleteCustomGesture(id)
    }

    fun resetAmbientCustomConfig() {
        ambientConfigRepo.resetToDefaults()
        _events.tryEmit("Modo ambiental restablecido a valores por defecto")
    }

    fun setStreamingQuality(tier: com.example.data.preferences.AudioQualityTier) {
        val previous = audioPrefs.currentState().streamingQuality
        val confirmed = audioPrefs.setStreamingQuality(tier)
        if (previous == confirmed.streamingQuality) return

        val activeTrack = uiState.value.currentTrack ?: return
        if (activeTrack.sourceType != AudioSourceType.REMOTE_FREE ||
            activeTrack.isCachedOffline ||
            !activeTrack.isLazyResolvable() ||
            playbackController.currentQueueCount() <= 0
        ) {
            return
        }

        qualitySwitchJob?.cancel()
        qualitySwitchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(220L)
            val resolvedTrack = trackRepository.prepareTrackForPlayback(activeTrack).getOrNull() ?: activeTrack
            playbackController.reloadCurrentTrackAtCurrentPosition(resolvedTrack)
        }
    }

    fun setUserDisplayName(name: String) {
        viewModelScope.launch { themePrefs.setUserDisplayName(name) }
    }

    fun clearAudioCache() {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                CacheManager.clearCache(getApplication())
            }
            trackRepository.clearRemoteCacheFlags()
        }
    }

    private fun seedInitialQueue(tracks: List<Track>) {
        viewModelScope.launch {
            val (lastTrackId, lastPosMs) = themePrefs.lastPlaybackAnchor.first()
            val idx = tracks.indexOfFirst { it.id == lastTrackId }.takeIf { it >= 0 } ?: 0
            playbackController.setQueueAndPlay(
                tracks = tracks,
                startIndex = idx,
                startPositionMs = if (idx >= 0) lastPosMs else 0L,
                autoPlay = false
            )
        }
    }

    private fun persistCurrentAnchor() {
        val snap = uiState.value.playback
        val trackId = snap.currentMediaId ?: return
        viewModelScope.launch {
            themePrefs.saveLastPlaybackAnchor(trackId, snap.positionMs)
        }
    }

    override fun onCleared() {
        searchJob?.cancel()
        resolveJob?.cancel()
        recommendationJob?.cancel()
        collectionDetailJob?.cancel()
        lyricsJob?.cancel()
        downloadJob?.cancel()
        sleepTimerJob?.cancel()
        playbackController.disconnect()
        super.onCleared()
    }

    companion object {
        internal fun shouldRecordPlay(
            snapshot: PlaybackStateSnapshot,
            lastRecordedTrackId: String?
        ): Boolean {
            val mediaId = snapshot.currentMediaId
            return snapshot.isConnected &&
                snapshot.isReady &&
                snapshot.isPlaying &&
                !snapshot.isBuffering &&
                snapshot.errorMessage == null &&
                snapshot.positionMs > 0L &&
                !mediaId.isNullOrBlank() &&
                mediaId != lastRecordedTrackId
        }
    }
}
