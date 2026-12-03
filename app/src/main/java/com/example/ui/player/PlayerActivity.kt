package com.example.ui.player

import android.Manifest
import android.content.res.ColorStateList
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.text.format.Formatter
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteLoadState
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import com.example.data.repository.RecommendationTopic
import com.example.databinding.ActivityPlayerBinding
import com.example.databinding.BottomSheetQueueBinding
import com.example.playback.CacheManager
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraAccent
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraSurfaceMode
import com.example.theme.VeyraThemeResolver
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.RemainingTimeProgressView
import com.example.ui.views.SoftBlurTransformation
import com.example.ui.views.TopDragHandleLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

/**
 * Main Activity for Vixy (Veyra Team).
 * Hosts the 4-tab Home shell (Explorar, Mi Biblioteca, Ajustes, Buscar) with a frosted-glass
 * floating navigation bar, shrinkable Mini-Player, and expandable Full Player overlay.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private val viewModel: PlayerViewModel by viewModels()

    private lateinit var mostPlayedAdapter: MostPlayedAdapter
    private lateinit var recommendationsAdapter: RecommendedPlaylistsAdapter
    private lateinit var libraryAdapter: QueueAdapter
    private lateinit var inlineSearchAdapter: SearchResultsAdapter

    private var queueAdapter: QueueAdapter? = null
    private var isScrubbingLocally = false
    private var renderedExpandedState: Boolean? = null
    private var lastLoadedArtworkKey: String? = null
    private var currentHomeTab: Int = 0
    private var currentLibraryFilter: Int = 0
    private var isSyncingInlineThemeChips = false
    private var lastAppliedDisplayMode: VeyraDisplayMode? = null
    private val blurTransformation = SoftBlurTransformation()

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onAudioPermissionResult(granted)
    }

    private val collapseBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (viewModel.uiState.value.isPlayerExpanded) {
                viewModel.collapsePlayer()
            } else if (currentHomeTab != 0) {
                selectHomeTab(0, syncNavBar = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        onBackPressedDispatcher.addCallback(this, collapseBackCallback)

        applyEdgeToEdgeInsets()
        setupBlurredBackdrop()
        setupHomeLists()
        setupControls()
        observeUiState()
    }

    private fun setupBlurredBackdrop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.ivPlayerBlurredBg.setRenderEffect(
                RenderEffect.createBlurEffect(90f, 90f, Shader.TileMode.CLAMP)
            )
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.connectPlaybackService()
    }

    override fun onStop() {
        viewModel.disconnectPlaybackService()
        super.onStop()
    }

    private fun applyEdgeToEdgeInsets() {
        val baseLeft = binding.playerRoot.paddingLeft
        val baseTop = binding.playerRoot.paddingTop
        val baseRight = binding.playerRoot.paddingRight
        val baseBottom = binding.playerRoot.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.playerRoot) { view, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = baseLeft + systemBars.left,
                top = baseTop + systemBars.top,
                right = baseRight + systemBars.right,
                bottom = baseBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupHomeLists() {
        mostPlayedAdapter = MostPlayedAdapter { track ->
            viewModel.playTrack(track)
        }
        binding.rvMostPlayed.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvMostPlayed.adapter = mostPlayedAdapter

        recommendationsAdapter = RecommendedPlaylistsAdapter(
            onPlayPlaylist = { playlist ->
                viewModel.playRecommendedPlaylist(playlist)
            },
            onEnqueuePlaylist = { playlist ->
                viewModel.enqueueRecommendedPlaylist(playlist)
            }
        )
        val spanCount = if (resources.configuration.screenWidthDp >= 600) 3 else 2
        val spacingPx = (14 * resources.displayMetrics.density).toInt()
        binding.rvRecommendations.layoutManager = GridLayoutManager(this, spanCount)
        if (binding.rvRecommendations.itemDecorationCount == 0) {
            binding.rvRecommendations.addItemDecoration(
                GridSpacingItemDecoration(spanCount = spanCount, spacingPx = spacingPx)
            )
        }
        binding.rvRecommendations.adapter = recommendationsAdapter

        // Tab 1: Mi Biblioteca list
        libraryAdapter = QueueAdapter { track ->
            if (track.isLazyResolvable() && !track.isCachedOffline) {
                viewModel.playRemoteOrRecommendedTrack(track, expandPlayerAfter = false)
            } else {
                viewModel.playTrack(track)
            }
        }
        binding.rvLibraryTracks.layoutManager = LinearLayoutManager(this)
        binding.rvLibraryTracks.adapter = libraryAdapter

        // Tab 3: Inline Buscar list (Songs, Albums & Playlists)
        inlineSearchAdapter = SearchResultsAdapter(
            onPlayTrackClicked = { track ->
                viewModel.playRemoteOrRecommendedTrack(track, expandPlayerAfter = false)
            },
            onAddTrackToQueueClicked = { track ->
                viewModel.addSearchTrackToQueue(track)
            },
            onPlayCollectionClicked = { collection ->
                viewModel.playCollection(collection)
            },
            onAddCollectionToQueueClicked = { collection ->
                viewModel.enqueueCollection(collection)
            }
        )
        binding.rvInlineSearchResults.layoutManager = LinearLayoutManager(this)
        binding.rvInlineSearchResults.adapter = inlineSearchAdapter
    }

    private fun setupControls() {
        // Floating frosted-glass pill navigation bar (always visible in Home)
        binding.floatingNavBar.setOnTabSelectedListener { tabIndex ->
            selectHomeTab(tabIndex, syncNavBar = false)
        }
        selectHomeTab(0, syncNavBar = true)

        // Home header & actions (tab switching strictly via FloatingNavBarView)
        binding.btnHomeGrantAudioPermission.setOnClickListener { requestOrScanLocalAudio() }
        binding.btnHomeQueue.setOnClickListener { showQueueBottomSheet() }
        binding.btnRefreshRecommendations.setOnClickListener { viewModel.refreshRecommendations() }
        binding.btnRecRetry.setOnClickListener { viewModel.refreshRecommendations() }

        binding.chipGroupRecTopics.setOnCheckedStateChangeListener { _, checkedIds ->
            val topic = when (checkedIds.firstOrNull()) {
                R.id.chipTopicLofi -> RecommendationTopic.LOFI_FOCUS
                R.id.chipTopicSynth -> RecommendationTopic.SYNTH_ELECTRO
                R.id.chipTopicAcoustic -> RecommendationTopic.ACOUSTIC_SESSION
                R.id.chipTopicLocal -> RecommendationTopic.LOCAL_MIX
                else -> RecommendationTopic.FOR_YOU
            }
            viewModel.selectRecommendationTopic(topic)
        }

        // Tab 1: Mi Biblioteca controls
        binding.btnLibraryScanLocal.setOnClickListener { requestOrScanLocalAudio() }
        binding.chipGroupLibraryFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            currentLibraryFilter = when (checkedIds.firstOrNull()) {
                R.id.chipLibLocal -> 1
                R.id.chipLibOffline -> 2
                else -> 0
            }
            renderLibraryTab(viewModel.uiState.value)
        }

        // Tab 2: Ajustes controls
        binding.chipGroupInlineAccent.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingInlineThemeChips) return@setOnCheckedStateChangeListener
            when (checkedIds.firstOrNull()) {
                R.id.chipInlineAccentRed -> viewModel.setAccent(VeyraAccent.SIGNAL_RED)
                R.id.chipInlineAccentAmber -> viewModel.setAccent(VeyraAccent.AMBER_PULSE)
                R.id.chipInlineAccentLime -> viewModel.setAccent(VeyraAccent.ACID_LIME)
                R.id.chipInlineAccentCyan -> viewModel.setAccent(VeyraAccent.ICE_CYAN)
                R.id.chipInlineAccentMono -> viewModel.setAccent(VeyraAccent.MONO_WHITE)
            }
        }
        binding.chipGroupInlineSurface.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingInlineThemeChips) return@setOnCheckedStateChangeListener
            when (checkedIds.firstOrNull()) {
                R.id.chipInlineSurfaceOled -> viewModel.setSurfaceMode(VeyraSurfaceMode.OLED_BLACK)
                R.id.chipInlineSurfaceCarbon -> viewModel.setSurfaceMode(VeyraSurfaceMode.CARBON_CONTRAST)
            }
        }
        binding.chipGroupInlineProgressStyle.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingInlineThemeChips) return@setOnCheckedStateChangeListener
            when (checkedIds.firstOrNull()) {
                R.id.chipInlineStyleLine -> viewModel.setProgressStyle(ProgressVisualStyle.MINIMAL_LINE)
                R.id.chipInlineStyleDots -> viewModel.setProgressStyle(ProgressVisualStyle.DOT_MATRIX)
                R.id.chipInlineStyleWave -> viewModel.setProgressStyle(ProgressVisualStyle.ORGANIC_WAVE)
            }
        }
        binding.chipGroupInlineDisplayMode.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingInlineThemeChips) return@setOnCheckedStateChangeListener
            when (checkedIds.firstOrNull()) {
                R.id.chipInlineDisplayNormal -> viewModel.setDisplayMode(VeyraDisplayMode.NORMAL)
                R.id.chipInlineDisplayFullscreen -> viewModel.setDisplayMode(VeyraDisplayMode.FULLSCREEN)
            }
        }
        binding.btnInlineScanLocal.setOnClickListener { requestOrScanLocalAudio() }
        binding.btnInlineClearCache.setOnClickListener {
            viewModel.clearAudioCache()
            updateCacheUsageLabel()
            Snackbar.make(binding.root, getString(R.string.cache_cleared_feedback), Snackbar.LENGTH_SHORT).show()
        }

        // Tab 3: Inline Buscar controls
        binding.etInlineSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                viewModel.onSearchQueryChanged(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        binding.etInlineSearchQuery.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                viewModel.submitSearchImmediate(v.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        binding.chipGroupSearchFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val filter = when (checkedIds.firstOrNull()) {
                R.id.chipSearchSongs -> RemoteSearchFilter.SONGS
                R.id.chipSearchAlbums -> RemoteSearchFilter.ALBUMS
                R.id.chipSearchPlaylists -> RemoteSearchFilter.PLAYLISTS
                else -> RemoteSearchFilter.ALL
            }
            viewModel.setSearchFilter(filter)
        }
        binding.btnInlineSearchRetry.setOnClickListener { viewModel.retrySearch() }
        binding.btnInlineSearchLoadMore.setOnClickListener { viewModel.loadNextSearchPage() }

        // Mini-player bar -> expands smoothly into full player
        binding.miniPlayerBar.setOnClickListener { viewModel.expandPlayer() }
        binding.btnMiniPlayPause.setOnClickListener { viewModel.togglePlayPause() }
        binding.btnMiniNext.setOnClickListener { viewModel.skipNext() }

        // Full player top drag handle & header -> shrinks smoothly down to Home + Mini-player
        binding.btnCollapsePlayer.setOnClickListener { viewModel.collapsePlayer() }
        binding.playerDragIndicator.setOnClickListener { viewModel.collapsePlayer() }
        binding.playerTopDragZone.setOnPullDownListener(object :
            TopDragHandleLayout.OnPullDownListener {
            override fun onPullProgress(offsetY: Float) {
                val overlay = binding.fullPlayerOverlay
                val heightPx = (overlay.height.takeIf { it > 0 } ?: 1000).toFloat()
                val progress = (offsetY / (heightPx * 0.65f)).coerceIn(0f, 1f)
                overlay.animate().cancel()
                overlay.translationY = offsetY
                val scale = 1f - 0.05f * progress
                overlay.scaleX = scale
                overlay.scaleY = scale
                overlay.alpha = 1f - 0.25f * progress
            }

            override fun onPullReleased(offsetY: Float, velocityY: Float) {
                val overlay = binding.fullPlayerOverlay
                val heightPx = (overlay.height.takeIf { it > 0 } ?: 1000).toFloat()
                val thresholdPx =
                    (120f * resources.displayMetrics.density).coerceAtMost(heightPx * 0.25f)
                if (offsetY > thresholdPx || velocityY > 900f) {
                    overlay.animate()
                        .translationY(heightPx)
                        .alpha(0f)
                        .scaleX(0.94f)
                        .scaleY(0.94f)
                        .setDuration(200L)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction {
                            renderedExpandedState = false
                            overlay.visibility = View.GONE
                            overlay.translationY = 0f
                            overlay.scaleX = 1f
                            overlay.scaleY = 1f
                            overlay.alpha = 1f
                            viewModel.collapsePlayer()
                        }
                        .start()
                } else {
                    overlay.animate()
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(200L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
        })
        binding.btnGrantAudioPermission.setOnClickListener { requestOrScanLocalAudio() }
        binding.btnOpenQueue.setOnClickListener { showQueueBottomSheet() }

        // Full player transport
        binding.btnPlayPause.setOnClickListener { viewModel.togglePlayPause() }
        binding.btnNext.setOnClickListener { viewModel.skipNext() }
        binding.btnPrevious.setOnClickListener { viewModel.skipPrevious() }
        binding.btnShuffle.setOnClickListener { viewModel.toggleShuffle() }
        binding.btnRepeat.setOnClickListener { viewModel.cycleRepeatMode() }

        binding.remainingTimeProgressView.setOnSeekListener(object :
            RemainingTimeProgressView.OnSeekListener {
            override fun onSeekPreview(positionMs: Long, remainingMs: Long) {
                isScrubbingLocally = true
                binding.tvElapsedTime.text = VeyraTimeFormatter.formatElapsed(positionMs)
                binding.tvRemainingTime.text = "-${VeyraTimeFormatter.formatElapsed(remainingMs)}"
            }

            override fun onSeekCommitted(positionMs: Long) {
                isScrubbingLocally = false
                viewModel.seekTo(positionMs)
            }
        })
    }

    private fun selectHomeTab(index: Int, syncNavBar: Boolean) {
        val clamped = index.coerceIn(0, 3)
        currentHomeTab = clamped
        if (syncNavBar) {
            binding.floatingNavBar.setSelectedTab(clamped, animate = true, notifyListener = false)
        }
        collapseBackCallback.isEnabled = viewModel.uiState.value.isPlayerExpanded || clamped != 0

        val tabViews = listOf(
            binding.homeScrollView,
            binding.libraryViewContainer,
            binding.settingsViewContainer,
            binding.searchViewContainer
        )
        tabViews.forEachIndexed { idx, view ->
            if (idx == clamped) {
                if (view.visibility != View.VISIBLE) {
                    view.alpha = 0f
                    view.visibility = View.VISIBLE
                    view.animate().alpha(1f).setDuration(190L).start()
                }
            } else {
                view.animate().cancel()
                view.visibility = View.GONE
            }
        }

        binding.tvHomeTitle.text = when (clamped) {
            1 -> getString(R.string.library_title)
            2 -> getString(R.string.settings_title)
            3 -> getString(R.string.search_tab_title)
            else -> getString(R.string.home_greeting_title)
        }

        if (clamped == 2) {
            updateCacheUsageLabel()
        }
    }

    private fun updateCacheUsageLabel() {
        val bytes = CacheManager.getCacheSizeBytes(this)
        val formatted = Formatter.formatShortFileSize(this, bytes)
        binding.tvCacheUsage.text = getString(R.string.settings_cache_usage, formatted)
    }

    private fun applyDisplayMode(mode: VeyraDisplayMode) {
        if (lastAppliedDisplayMode == mode) return
        lastAppliedDisplayMode = mode
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        when (mode) {
            VeyraDisplayMode.NORMAL -> {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
            VeyraDisplayMode.FULLSCREEN -> {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        ViewCompat.requestApplyInsets(binding.playerRoot)
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        renderState(state)
                    }
                }
                launch {
                    viewModel.recommendationsState.collect { recState ->
                        renderRecommendations(recState)
                    }
                }
                launch {
                    viewModel.searchState.collect { searchState ->
                        renderInlineSearchState(searchState)
                    }
                }
                launch {
                    viewModel.events.collect { message ->
                        Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun renderState(state: PlayerUiState) {
        val palette = VeyraThemeResolver.resolve(this, state.theme)

        // Apply Veyra theme tokens across Home + Mini-Player + Full Player
        binding.playerRoot.setBackgroundColor(palette.background)
        binding.fullPlayerOverlay.setBackgroundColor(palette.background)
        binding.homeStatusDot.backgroundTintList = ColorStateList.valueOf(palette.accent)
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(palette.accent)
        binding.btnHomeGrantAudioPermission.setTextColor(palette.accent)
        binding.btnGrantAudioPermission.setTextColor(palette.accent)
        binding.btnRecRetry.setTextColor(palette.accent)
        binding.miniProgressBar.progressTintList = ColorStateList.valueOf(palette.accent)
        binding.morphingLoaderView.setAccentColor(palette.accent)
        binding.miniMorphingLoader.setAccentColor(palette.accent)
        binding.recMorphingLoader.setAccentColor(palette.accent)
        binding.inlineSearchMorphingLoader.setAccentColor(palette.accent)
        binding.btnInlineSearchRetry.setTextColor(palette.accent)
        binding.floatingNavBar.setAccentColor(palette.accent)
        binding.remainingTimeProgressView.setVisualStyle(state.theme.progressStyle)
        binding.remainingTimeProgressView.setColors(
            accent = palette.accent,
            inactiveTrack = 0x45FFFFFF,
            bufferTrack = 0x73FFFFFF
        )
        mostPlayedAdapter.setAccentColor(palette.accent)
        recommendationsAdapter.setAccentColor(palette.accent)

        // Sync inline settings chips, display mode & library tab
        syncInlineThemeChips(state)
        applyDisplayMode(state.theme.displayMode)
        renderLibraryTab(state)

        // Sync expand / shrink player transition
        applyPlayerExpansionState(state.isPlayerExpanded)

        // Permission banners
        val permVisibility = if (state.hasAudioPermission) View.GONE else View.VISIBLE
        binding.permissionBanner.visibility = permVisibility
        binding.homePermissionBanner.visibility = permVisibility

        // Morphing Loader state (while resolving, buffering, or scanning)
        val loading = state.showMorphingLoader
        binding.loaderBadgeOverlay.visibility = if (loading) View.VISIBLE else View.GONE
        binding.morphingLoaderView.setLoading(loading)
        binding.miniMorphingLoader.visibility = if (loading) View.VISIBLE else View.GONE
        binding.miniMorphingLoader.setLoading(loading)

        // Playback status label
        val statusLabel = when {
            state.isResolvingStream -> getString(R.string.status_resolving)
            state.isScanningLibrary -> getString(R.string.status_scanning)
            state.playback.isBuffering -> getString(R.string.status_buffering)
            state.playback.isPlaying -> getString(R.string.status_playing)
            state.currentTrack != null -> getString(R.string.status_paused)
            else -> getString(R.string.status_idle)
        }
        binding.tvPlaybackStatus.text = statusLabel
        binding.tvHomeStatus.text = statusLabel

        // Most Played section
        if (state.mostPlayedTracks.isEmpty()) {
            binding.rvMostPlayed.visibility = View.GONE
            binding.tvMostPlayedEmpty.visibility = View.VISIBLE
        } else {
            binding.rvMostPlayed.visibility = View.VISIBLE
            binding.tvMostPlayedEmpty.visibility = View.GONE
            mostPlayedAdapter.submitList(state.mostPlayedTracks)
        }

        // Track metadata & artwork (Full Player + Mini-Player)
        val track = state.currentTrack
        val durationMs = state.playback.durationMs.takeIf { it > 0L }
            ?: track?.durationMs
            ?: 0L
        val positionMs = state.playback.positionMs.coerceAtMost(durationMs.coerceAtLeast(0L))
        val remainingStr = VeyraTimeFormatter.formatRemaining(positionMs, durationMs)

        if (track != null) {
            binding.miniPlayerBar.visibility = View.VISIBLE
            binding.tvTrackTitle.text = track.title
            binding.tvTrackArtist.text = track.artist
            binding.tvTechnicalMeta.text = track.technicalOriginLabel()
            binding.tvTechnicalRate.text = track.technicalQualityLabel()

            binding.tvMiniTitle.text = track.title
            binding.tvMiniSubtitle.text = "${track.artist} · $remainingStr"

            val artKey = track.artworkUri ?: "__placeholder__"
            if (lastLoadedArtworkKey != artKey) {
                lastLoadedArtworkKey = artKey
                val artUri = track.parsedArtworkUri()
                binding.ivAlbumArtwork.load(artUri) {
                    crossfade(240)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivPlayerBlurredBg.load(artUri ?: R.drawable.artwork_vixy_placeholder_1796229770135) {
                    crossfade(360)
                    transformations(blurTransformation)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivMiniArtwork.load(artUri) {
                    crossfade(180)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }
        } else {
            binding.miniPlayerBar.visibility = View.GONE
            binding.tvTrackTitle.text = getString(R.string.empty_track_title)
            binding.tvTrackArtist.text = getString(R.string.empty_track_artist)
            binding.tvTechnicalMeta.text = getString(R.string.empty_tech_specs)
            binding.tvTechnicalRate.text = ""
            if (lastLoadedArtworkKey != "__empty__") {
                lastLoadedArtworkKey = "__empty__"
                binding.ivAlbumArtwork.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivPlayerBlurredBg.load(R.drawable.artwork_vixy_placeholder_1796229770135) {
                    transformations(blurTransformation)
                }
            }
        }

        // Uiverse Play / Pause animated toggle (both Full Glass Ring & Mini)
        binding.btnPlayPause.setPlaying(state.playback.isPlaying)
        binding.btnMiniPlayPause.setPlaying(state.playback.isPlaying)

        // Animated outlined transport buttons (Shuffle, Previous, Next, Repeat)
        binding.btnShuffle.setColors(
            active = 0xFFFFFFFF.toInt(),
            inactive = 0x80FFFFFF.toInt(),
            accent = palette.accent
        )
        binding.btnShuffle.setTransportActive(state.playback.shuffleEnabled)

        binding.btnPrevious.setColors(
            active = 0xFFFFFFFF.toInt(),
            inactive = 0x80FFFFFF.toInt(),
            accent = palette.accent
        )
        binding.btnNext.setColors(
            active = 0xFFFFFFFF.toInt(),
            inactive = 0x80FFFFFF.toInt(),
            accent = palette.accent
        )

        binding.btnRepeat.setColors(
            active = 0xFFFFFFFF.toInt(),
            inactive = 0x80FFFFFF.toInt(),
            accent = palette.accent
        )
        binding.btnRepeat.setRepeatModeState(state.playback.repeatMode)

        // Progress & Remaining Time
        binding.remainingTimeProgressView.updatePlaybackProgress(
            positionMs = positionMs,
            durationMs = durationMs,
            bufferedMs = state.playback.bufferedPositionMs,
            isPlaying = state.playback.isPlaying
        )
        binding.miniProgressBar.progress = if (durationMs > 0L) {
            ((positionMs.toFloat() / durationMs.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
        } else {
            0
        }

        if (!isScrubbingLocally) {
            binding.tvElapsedTime.text = VeyraTimeFormatter.formatElapsed(positionMs)
            binding.tvRemainingTime.text = remainingStr
        }

        // Sync open queue sheet
        queueAdapter?.let { adapter ->
            adapter.submitList(state.filteredTracks)
            adapter.updateSelection(track?.id, palette.accent)
        }
    }

    private fun syncInlineThemeChips(state: PlayerUiState) {
        isSyncingInlineThemeChips = true
        when (state.theme.accent) {
            VeyraAccent.SIGNAL_RED -> binding.chipInlineAccentRed.isChecked = true
            VeyraAccent.AMBER_PULSE -> binding.chipInlineAccentAmber.isChecked = true
            VeyraAccent.ACID_LIME -> binding.chipInlineAccentLime.isChecked = true
            VeyraAccent.ICE_CYAN -> binding.chipInlineAccentCyan.isChecked = true
            VeyraAccent.MONO_WHITE -> binding.chipInlineAccentMono.isChecked = true
        }
        when (state.theme.surfaceMode) {
            VeyraSurfaceMode.OLED_BLACK -> binding.chipInlineSurfaceOled.isChecked = true
            VeyraSurfaceMode.CARBON_CONTRAST -> binding.chipInlineSurfaceCarbon.isChecked = true
        }
        when (state.theme.progressStyle) {
            ProgressVisualStyle.MINIMAL_LINE -> binding.chipInlineStyleLine.isChecked = true
            ProgressVisualStyle.DOT_MATRIX -> binding.chipInlineStyleDots.isChecked = true
            ProgressVisualStyle.ORGANIC_WAVE -> binding.chipInlineStyleWave.isChecked = true
        }
        when (state.theme.displayMode) {
            VeyraDisplayMode.NORMAL -> binding.chipInlineDisplayNormal.isChecked = true
            VeyraDisplayMode.FULLSCREEN -> binding.chipInlineDisplayFullscreen.isChecked = true
        }
        isSyncingInlineThemeChips = false
    }

    private fun renderLibraryTab(state: PlayerUiState) {
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        val filtered: List<Track> = when (currentLibraryFilter) {
            1 -> state.allTracks.filter { it.sourceType == AudioSourceType.LOCAL }
            2 -> state.allTracks.filter { it.isCachedOffline }
            else -> state.allTracks
        }
        libraryAdapter.submitList(filtered)
        libraryAdapter.updateSelection(state.currentTrack?.id, palette.accent)
        if (filtered.isEmpty()) {
            binding.rvLibraryTracks.visibility = View.GONE
            binding.tvLibraryEmpty.visibility = View.VISIBLE
        } else {
            binding.rvLibraryTracks.visibility = View.VISIBLE
            binding.tvLibraryEmpty.visibility = View.GONE
        }
    }

    private fun renderInlineSearchState(searchState: RemoteLoadState<SearchResultPage>) {
        when (searchState) {
            RemoteLoadState.Idle -> {
                binding.rvInlineSearchResults.visibility = View.GONE
                binding.inlineSearchLoadingContainer.visibility = View.GONE
                binding.inlineSearchMorphingLoader.setLoading(false)
                binding.inlineSearchStatusContainer.visibility = View.VISIBLE
                binding.tvInlineSearchStatusMessage.text = getString(R.string.search_idle_prompt)
                binding.btnInlineSearchRetry.visibility = View.GONE
                binding.btnInlineSearchLoadMore.visibility = View.GONE
            }
            is RemoteLoadState.Loading -> {
                binding.inlineSearchStatusContainer.visibility = View.GONE
                binding.inlineSearchLoadingContainer.visibility = View.VISIBLE
                binding.inlineSearchMorphingLoader.setLoading(true)
                if (!searchState.isPagination) {
                    binding.rvInlineSearchResults.visibility = View.GONE
                    binding.btnInlineSearchLoadMore.visibility = View.GONE
                }
            }
            is RemoteLoadState.Success -> {
                binding.inlineSearchLoadingContainer.visibility = View.GONE
                binding.inlineSearchMorphingLoader.setLoading(false)
                binding.inlineSearchStatusContainer.visibility = View.GONE
                binding.rvInlineSearchResults.visibility = View.VISIBLE
                inlineSearchAdapter.submitList(searchState.data.toCatalogItems())
                binding.btnInlineSearchLoadMore.visibility =
                    if (searchState.data.hasMore) View.VISIBLE else View.GONE
            }
            is RemoteLoadState.Empty -> {
                binding.rvInlineSearchResults.visibility = View.GONE
                binding.inlineSearchLoadingContainer.visibility = View.GONE
                binding.inlineSearchMorphingLoader.setLoading(false)
                binding.inlineSearchStatusContainer.visibility = View.VISIBLE
                binding.tvInlineSearchStatusMessage.text = getString(R.string.search_empty_prompt)
                binding.btnInlineSearchRetry.visibility = View.GONE
                binding.btnInlineSearchLoadMore.visibility = View.GONE
            }
            is RemoteLoadState.Error -> {
                binding.rvInlineSearchResults.visibility = View.GONE
                binding.inlineSearchLoadingContainer.visibility = View.GONE
                binding.inlineSearchMorphingLoader.setLoading(false)
                binding.inlineSearchStatusContainer.visibility = View.VISIBLE
                binding.tvInlineSearchStatusMessage.text = searchState.error.userMessage
                binding.btnInlineSearchRetry.visibility =
                    if (searchState.canRetry) View.VISIBLE else View.GONE
                binding.btnInlineSearchLoadMore.visibility = View.GONE
            }
        }
    }

    private fun applyPlayerExpansionState(expanded: Boolean) {
        collapseBackCallback.isEnabled = expanded || currentHomeTab != 0
        if (renderedExpandedState == expanded) return

        val isInitialRender = renderedExpandedState == null
        renderedExpandedState = expanded

        val overlay = binding.fullPlayerOverlay
        overlay.animate().cancel()

        if (isInitialRender) {
            overlay.visibility = if (expanded) View.VISIBLE else View.GONE
            overlay.alpha = if (expanded) 1f else 0f
            overlay.translationY = 0f
            overlay.scaleX = 1f
            overlay.scaleY = 1f
            return
        }

        val shiftY = (binding.playerRoot.height.takeIf { it > 0 } ?: 1000) * 0.18f

        if (expanded) {
            overlay.visibility = View.VISIBLE
            overlay.alpha = 0f
            overlay.translationY = shiftY
            overlay.scaleX = 0.96f
            overlay.scaleY = 0.96f
            overlay.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            overlay.animate()
                .alpha(0f)
                .translationY(shiftY)
                .scaleX(0.95f)
                .scaleY(0.95f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (renderedExpandedState == false) {
                        overlay.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun renderRecommendations(recState: RemoteLoadState<List<RecommendedPlaylist>>) {
        when (recState) {
            RemoteLoadState.Idle -> {
                binding.recLoadingContainer.visibility = View.GONE
                binding.recMorphingLoader.setLoading(false)
                binding.recStatusContainer.visibility = View.GONE
                binding.rvRecommendations.visibility = View.GONE
            }
            is RemoteLoadState.Loading -> {
                binding.recStatusContainer.visibility = View.GONE
                binding.rvRecommendations.visibility = View.GONE
                binding.recLoadingContainer.visibility = View.VISIBLE
                binding.recMorphingLoader.setLoading(true)
            }
            is RemoteLoadState.Success -> {
                binding.recLoadingContainer.visibility = View.GONE
                binding.recMorphingLoader.setLoading(false)
                binding.recStatusContainer.visibility = View.GONE
                binding.rvRecommendations.visibility = View.VISIBLE
                recommendationsAdapter.submitList(recState.data)
            }
            is RemoteLoadState.Empty -> {
                binding.recLoadingContainer.visibility = View.GONE
                binding.recMorphingLoader.setLoading(false)
                binding.rvRecommendations.visibility = View.GONE
                binding.recStatusContainer.visibility = View.VISIBLE
                binding.tvRecStatusMessage.text = getString(R.string.home_rec_empty)
                binding.btnRecRetry.visibility = View.GONE
            }
            is RemoteLoadState.Error -> {
                binding.recLoadingContainer.visibility = View.GONE
                binding.recMorphingLoader.setLoading(false)
                binding.rvRecommendations.visibility = View.GONE
                binding.recStatusContainer.visibility = View.VISIBLE
                binding.tvRecStatusMessage.text = recState.error.userMessage
                binding.btnRecRetry.visibility = if (recState.canRetry) View.VISIBLE else View.GONE
            }
        }
    }

    private fun requestOrScanLocalAudio() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        if (viewModel.uiState.value.hasAudioPermission) {
            viewModel.refreshLocalLibrary()
        } else {
            audioPermissionLauncher.launch(permission)
        }
    }

    private fun showQueueBottomSheet() {
        val dialog = BottomSheetDialog(this, R.style.Theme_Vixy_BottomSheetDialog)
        val sheetBinding = BottomSheetQueueBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        val adapter = QueueAdapter { clickedTrack ->
            viewModel.playTrack(clickedTrack)
            dialog.dismiss()
        }
        queueAdapter = adapter

        sheetBinding.rvQueue.layoutManager = LinearLayoutManager(this)
        sheetBinding.rvQueue.adapter = adapter

        val currentState = viewModel.uiState.value
        val palette = VeyraThemeResolver.resolve(this, currentState.theme)
        adapter.submitList(currentState.filteredTracks)
        adapter.updateSelection(currentState.currentTrack?.id, palette.accent)

        when (currentState.queueFilter) {
            QueueFilter.ALL -> sheetBinding.chipFilterAll.isChecked = true
            QueueFilter.LOCAL -> sheetBinding.chipFilterLocal.isChecked = true
            QueueFilter.REMOTE_FREE -> sheetBinding.chipFilterOnline.isChecked = true
        }

        sheetBinding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            when (checkedIds.firstOrNull()) {
                R.id.chipFilterLocal -> viewModel.setQueueFilter(QueueFilter.LOCAL)
                R.id.chipFilterOnline -> viewModel.setQueueFilter(QueueFilter.REMOTE_FREE)
                else -> viewModel.setQueueFilter(QueueFilter.ALL)
            }
        }

        dialog.setOnDismissListener { queueAdapter = null }
        dialog.show()
    }
}
