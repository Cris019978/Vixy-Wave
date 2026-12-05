package com.example.ui.player

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.ColorInt
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.RecommendedPlaylist
import com.example.data.model.RemoteLoadState
import com.example.data.model.RemoteSearchFilter
import com.example.data.model.SearchResultPage
import com.example.data.model.Track
import com.example.data.model.UserPlaylist
import com.example.data.repository.RecommendationTopic
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.databinding.ActivityPlayerBinding
import com.example.databinding.BottomSheetAudioEffectsBinding
import com.example.databinding.BottomSheetCreatePlaylistBinding
import com.example.databinding.BottomSheetQueueBinding
import com.example.databinding.BottomSheetTrackOptionsBinding
import com.example.playback.CacheManager
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraAccent
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraSurfaceMode
import com.example.theme.VeyraThemeResolver
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.PullDownGestureLogic
import com.example.ui.views.RemainingTimeProgressView
import com.example.ui.views.SoftBlurTransformation
import com.example.ui.views.TopDragHandleLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Main Activity for Vixy (Veyra Team).
 * Hosts the 4-tab Home shell (Explorar, Biblioteca, Buscar, Ajustes) with an expanding jelly
 * capsule navigation bar, docked Mini-Player, Collection Detail overlay, and immersive Full Player.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private val viewModel: PlayerViewModel by viewModels()

    private lateinit var quickDialAdapter: QuickDialAdapter
    private lateinit var mostPlayedAdapter: MostPlayedAdapter
    private lateinit var recommendationsAdapter: RecommendedPlaylistsAdapter
    private lateinit var userPlaylistsAdapter: UserPlaylistsAdapter
    private lateinit var libraryAdapter: QueueAdapter
    private lateinit var inlineSearchAdapter: SearchResultsAdapter
    private lateinit var collectionTracksAdapter: CollectionTracksAdapter

    private lateinit var style2Controller: PlayerStyle2Controller

    private var queueAdapter: QueueAdapter? = null
    private var activeQueueSheetSubtitle: TextView? = null
    private var queueOriginalIndices: List<Int> = emptyList()
    private var isScrubbingLocally = false
    private var renderedExpandedState: Boolean? = null
    private var lastLoadedArtworkKey: String? = null
    private var lastLoadedNextArtworkKey: String? = null
    private var currentHomeTab: Int = 0
    private var librarySortMode: Int = 0 // 0=Fecha añadida, 1=Más escuchadas, 2=Título A-Z
    private var isLibraryGridVisible: Boolean = true
    private var isLyricsVisible: Boolean = false
    private var lastLyricsTrackId: String? = null
    private var isSyncingSettingsUi = false
    private var lastAppliedDisplayMode: VeyraDisplayMode? = null
    private var lastAppliedArtworkStyle: ArtworkDisplayStyle? = null
    private var lastAppliedPlayerStyle: PlayerVisualStyle? = null
    private var lastAppliedThemePalette: VeyraResolvedColors? = null
    private var lastAppliedProgressStyle: ProgressVisualStyle? = null
    private var lastAppliedSettingsAccent: Int? = null
    private var lastAppliedSettingsState: com.example.theme.VeyraThemeState? = null
    private var isBottomNavVisible: Boolean = true
    private var scrollDeltaAccumulator: Int = 0
    private var currentAmbientPalette: ArtworkAmbientPalette = ArtworkColorExtractor.DEFAULT_PALETTE
    private var ambientColorAnimator: ValueAnimator? = null
    private val blurTransformation = SoftBlurTransformation()
    private var cachedLibAllTracks: List<Track>? = null
    private var cachedLibMostPlayed: List<Track>? = null
    private var cachedLibSort: Int = -1
    private var lastQuickDialSeedTracks: List<Track>? = null
    private var lastQuickDialMostPlayed: List<Track>? = null
    private var lastContinueAllTracks: List<Track>? = null
    private var lastContinueMostPlayed: List<Track>? = null
    private var lastRenderedCollectionKey: String? = null

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onAudioPermissionResult(granted)
    }

    private val collapseBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val state = viewModel.uiState.value
            when {
                state.isPlayerExpanded &&
                    state.theme.playerStyle == PlayerVisualStyle.STYLE_TWO_MODULAR &&
                    ::style2Controller.isInitialized &&
                    style2Controller.handleBack() -> Unit
                isLyricsVisible -> setLyricsOverlayVisible(false)
                state.isPlayerExpanded -> viewModel.collapsePlayer()
                viewModel.collectionDetail.value != null -> viewModel.closeCollectionDetail()
                currentHomeTab != 0 -> selectHomeTab(0, syncNavBar = true)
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
        applyAmbientGradientDrawable(currentAmbientPalette)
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
        val homeLeft = binding.homeContainer.paddingLeft
        val homeTop = binding.homeContainer.paddingTop
        val homeRight = binding.homeContainer.paddingRight
        val homeBottom = binding.homeContainer.paddingBottom

        val dragLeft = binding.playerTopDragZone.paddingLeft
        val dragTop = binding.playerTopDragZone.paddingTop
        val dragRight = binding.playerTopDragZone.paddingRight

        val contentLeft = binding.playerContentContainer.paddingLeft
        val contentTop = binding.playerContentContainer.paddingTop
        val contentRight = binding.playerContentContainer.paddingRight
        val contentBottom = binding.playerContentContainer.paddingBottom

        val colHeaderLeft = binding.collectionHeaderContent.paddingLeft
        val colHeaderTop = binding.collectionHeaderContent.paddingTop
        val colHeaderRight = binding.collectionHeaderContent.paddingRight

        val colRvLeft = binding.rvCollectionTracks.paddingLeft
        val colRvRight = binding.rvCollectionTracks.paddingRight
        val colRvBottom = binding.rvCollectionTracks.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.playerRoot) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.homeContainer.updatePadding(
                left = homeLeft + systemBars.left,
                top = homeTop + systemBars.top,
                right = homeRight + systemBars.right,
                bottom = homeBottom + systemBars.bottom
            )
            binding.playerTopDragZone.updatePadding(
                left = dragLeft + systemBars.left,
                top = dragTop + systemBars.top,
                right = dragRight + systemBars.right
            )
            binding.playerContentContainer.updatePadding(
                left = contentLeft + systemBars.left,
                top = contentTop + systemBars.top,
                right = contentRight + systemBars.right,
                bottom = contentBottom + systemBars.bottom
            )
            if (::style2Controller.isInitialized) {
                style2Controller.applyEdgeToEdgeInsets(
                    left = systemBars.left,
                    top = systemBars.top,
                    right = systemBars.right,
                    bottom = systemBars.bottom
                )
            }
            binding.collectionHeaderContent.updatePadding(
                left = colHeaderLeft + systemBars.left,
                top = colHeaderTop + systemBars.top,
                right = colHeaderRight + systemBars.right
            )
            binding.rvCollectionTracks.updatePadding(
                left = colRvLeft + systemBars.left,
                right = colRvRight + systemBars.right,
                bottom = colRvBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupHomeLists() {
        val playHomeTrack: (Track) -> Unit = { track ->
            if (track.isLazyResolvable() && !track.isCachedOffline) {
                viewModel.playRemoteOrRecommendedTrack(track, expandPlayerAfter = false)
            } else {
                viewModel.playTrack(track)
            }
        }

        quickDialAdapter = QuickDialAdapter(
            onTrackClicked = playHomeTrack,
            onShuffleClicked = { viewModel.playShuffleMix() }
        )
        val quickDialSpacingPx = (10 * resources.displayMetrics.density).toInt()
        binding.rvQuickDial.layoutManager = GridLayoutManager(this, 3)
        if (binding.rvQuickDial.itemDecorationCount == 0) {
            binding.rvQuickDial.addItemDecoration(
                GridSpacingItemDecoration(spanCount = 3, spacingPx = quickDialSpacingPx)
            )
        }
        binding.rvQuickDial.adapter = quickDialAdapter

        mostPlayedAdapter = MostPlayedAdapter(playHomeTrack)
        binding.rvMostPlayed.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvMostPlayed.adapter = mostPlayedAdapter

        recommendationsAdapter = RecommendedPlaylistsAdapter(
            onOpenPlaylist = { playlist ->
                viewModel.openRecommendedPlaylist(playlist)
            },
            onPlayPlaylist = { playlist ->
                viewModel.playRecommendedPlaylist(playlist)
            },
            onEnqueuePlaylist = { playlist ->
                viewModel.enqueueRecommendedPlaylist(playlist)
            }
        )
        binding.rvRecommendations.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvRecommendations.adapter = recommendationsAdapter

        // Tab 1: Biblioteca custom user playlists & tracks list
        userPlaylistsAdapter = UserPlaylistsAdapter(
            onOpenPlaylist = { playlist -> viewModel.openUserPlaylist(playlist) },
            onPlayPlaylist = { playlist -> viewModel.playUserPlaylist(playlist) },
            onEnqueuePlaylist = { playlist -> viewModel.enqueueUserPlaylist(playlist) }
        )
        binding.rvLibraryUserPlaylists.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvLibraryUserPlaylists.adapter = userPlaylistsAdapter

        libraryAdapter = QueueAdapter(playHomeTrack)
        binding.rvLibraryTracks.layoutManager = LinearLayoutManager(this)
        binding.rvLibraryTracks.setItemViewCacheSize(16)
        binding.rvLibraryTracks.adapter = libraryAdapter

        // Tab 2: Inline Buscar list (Songs, Albums & Playlists)
        inlineSearchAdapter = SearchResultsAdapter(
            onPlayTrackClicked = { track ->
                viewModel.playRemoteOrRecommendedTrack(track, expandPlayerAfter = false)
            },
            onAddTrackToQueueClicked = { track ->
                viewModel.addSearchTrackToQueue(track)
            },
            onOpenCollectionClicked = { collection ->
                viewModel.openRemoteCollection(collection)
            },
            onAddCollectionToQueueClicked = { collection ->
                viewModel.enqueueCollection(collection)
            }
        )
        binding.rvInlineSearchResults.layoutManager = LinearLayoutManager(this)
        binding.rvInlineSearchResults.adapter = inlineSearchAdapter

        // Layer 1.5: Playlist / Album Detail Track List
        collectionTracksAdapter = CollectionTracksAdapter(
            onPlayTrackAt = { index ->
                viewModel.playCollectionDetailAt(index)
            },
            onEnqueueTrack = { track ->
                viewModel.addSearchTrackToQueue(track)
            },
            onDownloadTrack = { track ->
                viewModel.toggleDownloadOrRemoveTrack(track)
            }
        )
        binding.rvCollectionTracks.layoutManager = LinearLayoutManager(this)
        binding.rvCollectionTracks.setItemViewCacheSize(16)
        binding.rvCollectionTracks.adapter = collectionTracksAdapter
        binding.collectionAppBar.addOnOffsetChangedListener { _, verticalOffset ->
            val hero = binding.collectionHeroStage
            val heroHeight = (hero.height.takeIf { it > 0 } ?: 600).toFloat()
            hero.translationY = verticalOffset * 0.55f
            hero.alpha = (1f + verticalOffset / (heroHeight * 0.85f)).coerceIn(0f, 1f)
        }
    }

    private fun setupControls() {
        // Floating expanding jelly pill navigation bar: 0=Explorar, 1=Biblioteca, 2=Buscar, 3=Ajustes
        binding.floatingNavBar.setOnTabSelectedListener { tabIndex ->
            selectHomeTab(tabIndex, syncNavBar = false, animateTransition = true)
        }
        selectHomeTab(0, syncNavBar = true, animateTransition = false)
        setupScrollResponsiveDock()

        // Home header & actions
        binding.btnLibraryGrantAudioPermission.setOnClickListener { requestOrScanLocalAudio() }
        binding.btnHomeQueue.setOnClickListener { showQueueBottomSheet() }
        binding.btnHomeSettingsShortcut.setOnClickListener {
            selectHomeTab(3, syncNavBar = true)
        }
        binding.homeSearchPill.setOnClickListener {
            selectHomeTab(2, syncNavBar = true)
            binding.etInlineSearchQuery.requestFocus()
        }
        binding.tvHomeSeeAllPlaylists.setOnClickListener {
            selectHomeTab(2, syncNavBar = true)
            binding.chipSearchPlaylists.isChecked = true
        }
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

        // Collection Detail Overlay controls
        binding.btnCollectionBack.setOnClickListener { viewModel.closeCollectionDetail() }
        binding.btnCollectionMore.setOnClickListener { anchor ->
            val detail = viewModel.collectionDetail.value
            val userPlaylistId = detail?.userPlaylistId
            if (userPlaylistId != null) {
                showUserPlaylistOptionsMenu(anchor, userPlaylistId, detail.title)
            } else {
                viewModel.enqueueCollectionDetail()
            }
        }
        binding.btnCollectionEnqueueAll.setOnClickListener { viewModel.enqueueCollectionDetail() }
        binding.btnCollectionDownloadAll.setOnClickListener { viewModel.downloadCollectionDetailOffline() }
        binding.btnCollectionPlayAll.setOnClickListener { viewModel.playCollectionDetailAt(0) }
        binding.btnCollectionAddTracks.setOnClickListener {
            val playlistId = viewModel.collectionDetail.value?.userPlaylistId ?: return@setOnClickListener
            showCreateOrEditPlaylistSheet(existingPlaylistId = playlistId)
        }

        // Tab 1: Biblioteca controls
        binding.btnLibraryScanLocal.setOnClickListener { requestOrScanLocalAudio() }
        binding.llLibrarySortToggle.setOnClickListener {
            librarySortMode = (librarySortMode + 1) % 3
            renderLibraryTab(viewModel.uiState.value)
        }
        binding.btnLibraryCreatePlaylist.setOnClickListener {
            showCreateOrEditPlaylistSheet(existingPlaylistId = null)
        }
        binding.btnLibraryCreatePlaylistInline.setOnClickListener {
            showCreateOrEditPlaylistSheet(existingPlaylistId = null)
        }
        binding.btnLibrarySearchShortcut.setOnClickListener {
            selectHomeTab(2, syncNavBar = true)
            binding.etInlineSearchQuery.requestFocus()
        }
        binding.btnLibraryLayoutToggle.setOnClickListener {
            isLibraryGridVisible = !isLibraryGridVisible
            renderLibraryTab(viewModel.uiState.value)
        }
        binding.cardLibFavorites.setOnClickListener {
            val tracks = sortLibraryTracks(viewModel.uiState.value.allTracks.filter { it.isFavorite })
            viewModel.openSmartCollection(
                title = getString(R.string.library_card_favorites),
                subtitle = getString(R.string.library_track_count_fmt, tracks.size),
                badge = "BIBLIOTECA",
                tracks = tracks
            )
        }
        binding.cardLibLocal.setOnClickListener {
            val tracks = sortLibraryTracks(
                viewModel.uiState.value.allTracks.filter { it.sourceType == AudioSourceType.LOCAL }
            )
            viewModel.openSmartCollection(
                title = getString(R.string.library_card_downloaded),
                subtitle = getString(R.string.library_track_count_fmt, tracks.size),
                badge = "LOCAL",
                tracks = tracks
            )
        }
        binding.cardLibCached.setOnClickListener {
            val tracks = sortLibraryTracks(viewModel.uiState.value.allTracks.filter { it.isCachedOffline })
            viewModel.openSmartCollection(
                title = getString(R.string.library_card_cached),
                subtitle = getString(R.string.library_track_count_fmt, tracks.size),
                badge = "OFFLINE",
                tracks = tracks
            )
        }
        binding.cardLibTop50.setOnClickListener {
            val state = viewModel.uiState.value
            val tracks = (state.mostPlayedTracks.ifEmpty { state.allTracks }).take(50)
            viewModel.openSmartCollection(
                title = getString(R.string.library_card_top50),
                subtitle = getString(R.string.library_track_count_fmt, tracks.size),
                badge = "TOP 50",
                tracks = tracks
            )
        }

        // Tab 3: Ajustes visual cards & grouped rows
        binding.cardPreviewObsidian.setOnClickListener {
            viewModel.setSurfaceMode(VeyraSurfaceMode.OLED_BLACK)
            viewModel.setDisplayMode(VeyraDisplayMode.NORMAL)
        }
        binding.cardPreviewCarbon.setOnClickListener {
            viewModel.setSurfaceMode(VeyraSurfaceMode.CARBON_CONTRAST)
            viewModel.setDisplayMode(VeyraDisplayMode.NORMAL)
        }
        binding.cardPreviewFullscreen.setOnClickListener {
            viewModel.setDisplayMode(VeyraDisplayMode.FULLSCREEN)
        }
        binding.cardPreviewArtAmbient.setOnClickListener {
            viewModel.setArtworkStyle(ArtworkDisplayStyle.PHOTO_AMBIENT)
        }
        binding.cardPreviewArt75Fade.setOnClickListener {
            viewModel.setArtworkStyle(ArtworkDisplayStyle.EXPANDED_75_FADE)
        }
        binding.cardPreviewPlayerStyle1.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_ONE_IMMERSIVE)
        }
        binding.cardPreviewPlayerStyle2.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_TWO_MODULAR)
        }
        binding.rowSettingFullscreen.setOnClickListener {
            binding.switchFullscreenMode.toggle()
        }
        binding.switchFullscreenMode.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSettingsUi) {
                viewModel.setDisplayMode(
                    if (isChecked) VeyraDisplayMode.FULLSCREEN else VeyraDisplayMode.NORMAL
                )
            }
        }
        binding.rowSettingProgressStyle.setOnClickListener { showProgressStyleMenu(it) }
        binding.rowSettingAccent.setOnClickListener { showAccentPickerMenu(it) }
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
        fun createPullDownListener(
            thresholdDp: Float,
            maxFraction: Float,
            velocityThreshold: Float,
            minVelocityDistanceDp: Float
        ): TopDragHandleLayout.OnPullDownListener {
            return object : TopDragHandleLayout.OnPullDownListener {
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
                    val shouldCollapse = PullDownGestureLogic.shouldCommitCollapse(
                        offsetY = offsetY,
                        velocityY = velocityY,
                        containerHeightPx = heightPx,
                        thresholdDp = thresholdDp,
                        maxFraction = maxFraction,
                        velocityThreshold = velocityThreshold,
                        minVelocityDistanceDp = minVelocityDistanceDp,
                        density = resources.displayMetrics.density
                    )
                    if (shouldCollapse) {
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
                            .setDuration(220L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                }
            }
        }

        binding.playerTopDragZone.setOnPullDownListener(
            createPullDownListener(
                thresholdDp = 88f,
                maxFraction = 0.16f,
                velocityThreshold = 600f,
                minVelocityDistanceDp = 0f
            )
        )

        val style2PullDownListener = createPullDownListener(
            thresholdDp = 136f,
            maxFraction = 0.22f,
            velocityThreshold = 1150f,
            minVelocityDistanceDp = 36f
        )

        style2Controller = PlayerStyle2Controller(
            binding = binding.playerStyleTwoInclude,
            onCollapsePlayer = { viewModel.collapsePlayer() },
            pullDownListener = style2PullDownListener,
            onTogglePlayPause = { viewModel.togglePlayPause() },
            onSkipPrevious = { viewModel.skipPrevious() },
            onSkipNext = { viewModel.skipNext() },
            onSeekTo = { posMs -> viewModel.seekTo(posMs) },
            onSeekBy = { deltaMs -> viewModel.seekBy(deltaMs) },
            onToggleShuffle = { viewModel.toggleShuffle() },
            onCycleRepeat = { viewModel.cycleRepeatMode() },
            onToggleFavorite = { viewModel.toggleFavoriteCurrentTrack() },
            onDislikeCurrent = {
                viewModel.skipNext()
                Snackbar.make(binding.root, getString(R.string.style2_dislike), Snackbar.LENGTH_SHORT).show()
            },
            onAddToQueue = { track -> viewModel.addSearchTrackToQueue(track) },
            onPlayQueueIndex = { index -> viewModel.playQueueTrackAt(index) },
            onMoveQueueUp = { index -> viewModel.moveQueueTrackUp(index) },
            onRemoveQueueAt = { index -> viewModel.removeQueueTrackAt(index) },
            onClearUpcomingQueue = { viewModel.clearUpcomingQueue() },
            onLoadLyrics = { viewModel.loadLyricsForCurrentTrack() },
            onAdjustLyricsOffset = { delta -> viewModel.adjustLyricsOffset(delta) },
            onResetLyricsOffset = { viewModel.resetLyricsOffset() },
            onOpenSleepTimer = { showSleepTimerDialog() },
            onOpenAudioEffects = { startEq -> showAudioEffectsSheet(startOnEqualizer = startEq) },
            onToggleDownloadTrack = { track -> viewModel.toggleDownloadOrRemoveTrack(track) },
            onOverlayVisibilityChanged = { updateBackCallbackState() }
        )
        style2Controller.setArtworkDisplayStyle(viewModel.uiState.value.theme.artworkStyle)
        style2Controller.applyAmbientPalette(currentAmbientPalette)
        ViewCompat.requestApplyInsets(binding.playerRoot)

        binding.btnBottomQueue.setOnClickListener { showQueueBottomSheet() }
        binding.btnNextTrackPill.setOnClickListener { showQueueBottomSheet() }
        binding.btnPlayerFavorite.setOnClickListener { viewModel.toggleFavoriteCurrentTrack() }
        binding.btnPlayerMore.setOnClickListener { showTrackOptionsSheet() }
        binding.btnLyricsToggle.setOnClickListener { setLyricsOverlayVisible(!isLyricsVisible) }
        binding.btnCloseLyrics.setOnClickListener { setLyricsOverlayVisible(false) }
        binding.btnAudioEffects.setOnClickListener { showAudioEffectsSheet() }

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

    private val fluidMotionInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private fun setupScrollResponsiveDock() {
        val density = resources.displayMetrics.density
        val hideThresholdPx = (12f * density).toInt()
        val showThresholdPx = (-6f * density).toInt()

        val handleVerticalDelta: (Int, Int) -> Unit = { scrollY, dy ->
            if (scrollY <= 12) {
                scrollDeltaAccumulator = 0
                setBottomNavVisible(visible = true, animate = true)
            } else if (dy != 0) {
                if ((dy > 0 && scrollDeltaAccumulator < 0) || (dy < 0 && scrollDeltaAccumulator > 0)) {
                    scrollDeltaAccumulator = 0
                }
                scrollDeltaAccumulator += dy
                if (scrollDeltaAccumulator >= hideThresholdPx) {
                    scrollDeltaAccumulator = 0
                    setBottomNavVisible(visible = false, animate = true)
                } else if (scrollDeltaAccumulator <= showThresholdPx) {
                    scrollDeltaAccumulator = 0
                    setBottomNavVisible(visible = true, animate = true)
                }
            }
        }

        val nestedListener = NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            handleVerticalDelta(scrollY, scrollY - oldScrollY)
        }
        binding.homeScrollView.setOnScrollChangeListener(nestedListener)
        binding.settingsViewContainer.setOnScrollChangeListener(nestedListener)

        var lastLibAppBarOffset = 0
        binding.libraryAppBar.addOnOffsetChangedListener { _, verticalOffset ->
            val dy = lastLibAppBarOffset - verticalOffset
            lastLibAppBarOffset = verticalOffset
            val listOffset = binding.rvLibraryTracks.computeVerticalScrollOffset()
            handleVerticalDelta((-verticalOffset) + listOffset, dy)
        }
        binding.rvLibraryTracks.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val totalOffset = (-lastLibAppBarOffset) + recyclerView.computeVerticalScrollOffset()
                handleVerticalDelta(totalOffset, dy)
            }
        })

        binding.rvInlineSearchResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val offset = recyclerView.computeVerticalScrollOffset()
                handleVerticalDelta(offset, dy)
            }
        })
    }

    private fun setBottomNavVisible(visible: Boolean, animate: Boolean) {
        if (isBottomNavVisible == visible) return
        isBottomNavVisible = visible

        val density = resources.displayMetrics.density
        val navHeight = binding.floatingNavBar.height.takeIf { it > 0 } ?: (68f * density).toInt()
        val navBottomMargin = (10f * density)
        val slideDownDistance = navHeight + navBottomMargin

        binding.floatingNavBar.animate().cancel()
        binding.miniPlayerBar.animate().cancel()

        val targetNavTranslation = if (visible) 0f else slideDownDistance
        val targetNavScale = if (visible) 1f else 0.92f
        val targetNavAlpha = if (visible) 1f else 0f
        val targetMiniTranslation = if (visible) 0f else slideDownDistance
        binding.floatingNavBar.isEnabled = visible

        if (animate) {
            val durationMs = if (visible) 300L else 260L
            binding.floatingNavBar.animate()
                .translationY(targetNavTranslation)
                .scaleX(targetNavScale)
                .scaleY(targetNavScale)
                .alpha(targetNavAlpha)
                .setDuration(durationMs)
                .setInterpolator(fluidMotionInterpolator)
                .start()
            binding.miniPlayerBar.animate()
                .translationY(targetMiniTranslation)
                .setDuration(durationMs)
                .setInterpolator(fluidMotionInterpolator)
                .start()
        } else {
            binding.floatingNavBar.translationY = targetNavTranslation
            binding.floatingNavBar.scaleX = targetNavScale
            binding.floatingNavBar.scaleY = targetNavScale
            binding.floatingNavBar.alpha = targetNavAlpha
            binding.miniPlayerBar.translationY = targetMiniTranslation
        }
    }

    private fun setLyricsOverlayVisible(visible: Boolean) {
        if (isLyricsVisible == visible) return
        isLyricsVisible = visible

        binding.headerDefaultGroup.visibility = if (visible) View.GONE else View.VISIBLE
        binding.headerLyricsMiniTrack.visibility = if (visible) View.VISIBLE else View.GONE
        binding.playerLyricsContainer.visibility = if (visible) View.VISIBLE else View.GONE
        binding.metadataSection.visibility = if (visible) View.GONE else View.VISIBLE

        syncArtworkVisibilityForMode(viewModel.uiState.value.theme.artworkStyle)

        val state = viewModel.uiState.value
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        binding.btnLyricsToggle.imageTintList = ColorStateList.valueOf(
            if (visible) palette.accent else Color.WHITE
        )

        if (visible) {
            lastLyricsTrackId = state.currentTrack?.id
            viewModel.loadLyricsForCurrentTrack()
        }
    }

    private fun renderLyricsState(lyricsState: LyricsLoadState) {
        if (::style2Controller.isInitialized) {
            style2Controller.renderLyrics(lyricsState)
        }
        when (lyricsState) {
            LyricsLoadState.Idle -> {
                binding.lyricsMorphingLoader.visibility = View.GONE
                binding.lyricsMorphingLoader.setLoading(false)
                binding.lyricsScrollView.visibility = View.GONE
                binding.tvLyricsEmpty.visibility = View.GONE
            }
            LyricsLoadState.Loading -> {
                binding.lyricsMorphingLoader.visibility = View.VISIBLE
                binding.lyricsMorphingLoader.setLoading(true)
                binding.lyricsScrollView.visibility = View.GONE
                binding.tvLyricsEmpty.visibility = View.GONE
            }
            is LyricsLoadState.Loaded -> {
                binding.lyricsMorphingLoader.visibility = View.GONE
                binding.lyricsMorphingLoader.setLoading(false)
                binding.tvLyricsEmpty.visibility = View.GONE
                binding.lyricsScrollView.visibility = View.VISIBLE
                val bodyText = lyricsState.lyrics.plainLyrics
                    ?.takeIf { it.isNotBlank() }
                    ?: lyricsState.lyrics.syncedLines.joinToString("\n\n") { it.text }
                binding.tvLyricsBody.text = bodyText
                binding.lyricsScrollView.scrollTo(0, 0)
            }
            is LyricsLoadState.Empty -> {
                binding.lyricsMorphingLoader.visibility = View.GONE
                binding.lyricsMorphingLoader.setLoading(false)
                binding.lyricsScrollView.visibility = View.GONE
                binding.tvLyricsEmpty.visibility = View.VISIBLE
                binding.tvLyricsEmpty.text = lyricsState.reason
            }
        }
    }

    private fun showProgressStyleMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        ProgressVisualStyle.entries.forEachIndexed { idx, style ->
            popup.menu.add(0, idx, idx, style.labelEs)
        }
        popup.setOnMenuItemClickListener { item ->
            ProgressVisualStyle.entries.getOrNull(item.itemId)?.let { chosen ->
                viewModel.setProgressStyle(chosen)
            }
            true
        }
        popup.show()
    }

    private fun showAccentPickerMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        VeyraAccent.entries.forEachIndexed { idx, accent ->
            popup.menu.add(0, idx, idx, accent.label)
        }
        popup.setOnMenuItemClickListener { item ->
            VeyraAccent.entries.getOrNull(item.itemId)?.let { chosen ->
                viewModel.setAccent(chosen)
            }
            true
        }
        popup.show()
    }

    private fun selectHomeTab(
        index: Int,
        syncNavBar: Boolean,
        animateTransition: Boolean = true
    ) {
        val clamped = index.coerceIn(0, 3)
        val previousTab = currentHomeTab
        currentHomeTab = clamped
        scrollDeltaAccumulator = 0
        setBottomNavVisible(visible = true, animate = true)
        if (syncNavBar) {
            binding.floatingNavBar.setSelectedTab(clamped, animate = animateTransition, notifyListener = false)
        }
        collapseBackCallback.isEnabled =
            viewModel.uiState.value.isPlayerExpanded || viewModel.collectionDetail.value != null || clamped != 0

        // Order matches FloatingNavBarView: 0=Explorar, 1=Biblioteca, 2=Buscar, 3=Ajustes
        val tabViews = listOf(
            binding.homeScrollView,
            binding.libraryViewContainer,
            binding.searchViewContainer,
            binding.settingsViewContainer
        )
        val shiftPx = 14f * resources.displayMetrics.density

        tabViews.forEachIndexed { idx, view ->
            view.animate().cancel()
            if (idx == clamped) {
                val alreadyActive = view.visibility == View.VISIBLE && previousTab == clamped && view.alpha >= 0.99f
                if (!alreadyActive) {
                    view.visibility = View.VISIBLE
                    if (animateTransition) {
                        view.alpha = 0f
                        view.scaleX = 0.95f
                        view.scaleY = 0.95f
                        view.translationY = shiftPx
                        view.animate()
                            .alpha(1f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .translationY(0f)
                            .setDuration(280L)
                            .setInterpolator(fluidMotionInterpolator)
                            .start()
                    } else {
                        view.alpha = 1f
                        view.scaleX = 1f
                        view.scaleY = 1f
                        view.translationY = 0f
                    }
                }
            } else if (view.visibility == View.VISIBLE) {
                if (animateTransition) {
                    view.animate()
                        .alpha(0f)
                        .scaleX(0.94f)
                        .scaleY(0.94f)
                        .translationY(shiftPx * 0.65f)
                        .setDuration(210L)
                        .setInterpolator(fluidMotionInterpolator)
                        .withEndAction {
                            if (currentHomeTab != idx) {
                                view.visibility = View.GONE
                                view.alpha = 1f
                                view.scaleX = 1f
                                view.scaleY = 1f
                                view.translationY = 0f
                            }
                        }
                        .start()
                } else {
                    view.visibility = View.GONE
                    view.alpha = 1f
                    view.scaleX = 1f
                    view.scaleY = 1f
                    view.translationY = 0f
                }
            } else {
                view.visibility = View.GONE
            }
        }

        binding.tvHomeTitle.text = when (clamped) {
            1 -> getString(R.string.library_title)
            2 -> getString(R.string.search_tab_title)
            3 -> getString(R.string.settings_title)
            else -> getString(R.string.home_greeting_two_line)
        }
        binding.homeStatusBadge.visibility = if (clamped == 0) View.VISIBLE else View.GONE

        if (clamped == 3) {
            updateCacheUsageLabel()
        }
    }

    private fun updateCacheUsageLabel() {
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                CacheManager.getCacheSizeBytes(this@PlayerActivity)
            }
            val formatted = Formatter.formatShortFileSize(this@PlayerActivity, bytes)
            binding.tvCacheUsage.text = getString(R.string.settings_cache_usage, formatted)
        }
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
                    viewModel.userPlaylists.collect { playlists ->
                        binding.libraryUserPlaylistsSection.visibility =
                            if (playlists.isEmpty()) View.GONE else View.VISIBLE
                        userPlaylistsAdapter.submitList(playlists)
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
                    viewModel.collectionDetail.collect { detail ->
                        renderCollectionDetail(detail)
                    }
                }
                launch {
                    viewModel.lyricsState.collect { lyrics ->
                        renderLyricsState(lyrics)
                    }
                }
                launch {
                    viewModel.lyricsOffsetMs.collect { offsetMs ->
                        if (::style2Controller.isInitialized) {
                            style2Controller.renderLyricsOffset(offsetMs)
                        }
                    }
                }
                launch {
                    viewModel.downloadingTrackIds.collect { ids ->
                        collectionTracksAdapter.updateDownloadingIds(ids)
                        renderCollectionDownloadButton(viewModel.collectionDetail.value)
                        if (::style2Controller.isInitialized) {
                            style2Controller.render(
                                state = viewModel.uiState.value,
                                palette = VeyraThemeResolver.resolve(this@PlayerActivity, viewModel.uiState.value.theme),
                                downloadingIds = ids,
                                sleepTimerMinutes = viewModel.sleepTimerMinutes.value
                            )
                        }
                    }
                }
                launch {
                    viewModel.collectionDownloadProgress.collect {
                        renderCollectionDownloadButton(viewModel.collectionDetail.value)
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

    private fun updateBackCallbackState() {
        val state = viewModel.uiState.value
        val style2Open = state.isPlayerExpanded &&
            state.theme.playerStyle == PlayerVisualStyle.STYLE_TWO_MODULAR &&
            ::style2Controller.isInitialized &&
            style2Controller.isOverlayOpen()
        collapseBackCallback.isEnabled =
            style2Open || isLyricsVisible || state.isPlayerExpanded || viewModel.collectionDetail.value != null || currentHomeTab != 0
    }

    private fun renderState(state: PlayerUiState) {
        val palette = VeyraThemeResolver.resolve(this, state.theme)

        if (lastAppliedThemePalette != palette) {
            lastAppliedThemePalette = palette
            // Apply Veyra theme tokens across Home + Mini-Player + Full Player (seamless unified surface)
            binding.playerRoot.setBackgroundColor(palette.background)
            binding.homeContainer.setBackgroundColor(palette.background)
            binding.homeTopGlow.visibility = View.GONE
            binding.fullPlayerOverlay.setBackgroundColor(palette.background)
            binding.collectionDetailOverlay.setBackgroundColor(palette.background)
            binding.homeStatusDot.backgroundTintList = ColorStateList.valueOf(palette.accent)
            binding.statusDot.backgroundTintList = ColorStateList.valueOf(palette.accent)
            binding.btnLibraryGrantAudioPermission.setTextColor(palette.accent)
            binding.btnRecRetry.setTextColor(palette.accent)
            binding.miniProgressBar.progressTintList = ColorStateList.valueOf(palette.accent)
            binding.morphingLoaderView.setAccentColor(palette.accent)
            binding.miniMorphingLoader.setAccentColor(palette.accent)
            binding.recMorphingLoader.setAccentColor(palette.accent)
            binding.inlineSearchMorphingLoader.setAccentColor(palette.accent)
            binding.collectionMorphingLoader.setAccentColor(palette.accent)
            binding.lyricsMorphingLoader.setAccentColor(palette.accent)
            binding.btnInlineSearchRetry.setTextColor(palette.accent)
            binding.floatingNavBar.setAccentColor(palette.deepAccent)
            binding.remainingTimeProgressView.setColors(
                accent = palette.accent,
                inactiveTrack = 0x4AF2F4F3,
                bufferTrack = 0x73F2F4F3
            )
            mostPlayedAdapter.setAccentColor(palette.accent)
            quickDialAdapter.setAccentColor(palette.accent)
            recommendationsAdapter.setAccentColor(palette.accent)
            userPlaylistsAdapter.setAccentColor(palette.accent)
        }
        if (lastAppliedProgressStyle != state.theme.progressStyle) {
            lastAppliedProgressStyle = state.theme.progressStyle
            binding.remainingTimeProgressView.setVisualStyle(state.theme.progressStyle)
        }
        collectionTracksAdapter.updateSelection(state.currentTrack?.id, palette.accent)

        // Sync settings visual cards, display mode, artwork style, player style & library tab
        syncSettingsAppearanceCards(state, palette.accent)
        applyDisplayMode(state.theme.displayMode)
        applyArtworkDisplayStyle(state.theme.artworkStyle)
        applyPlayerVisualStyle(state.theme.playerStyle)
        renderLibraryTab(state)

        // Sync expand / shrink player transition
        applyPlayerExpansionState(state.isPlayerExpanded)

        // Permission banner strictly inside Biblioteca
        binding.libraryPermissionBanner.visibility =
            if (state.hasAudioPermission) View.GONE else View.VISIBLE

        if (::style2Controller.isInitialized) {
            style2Controller.render(
                state = state,
                palette = palette,
                downloadingIds = viewModel.downloadingTrackIds.value,
                sleepTimerMinutes = viewModel.sleepTimerMinutes.value
            )
        }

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

        // Section 1: 3-column Quick Dial Grid (memoized so 200ms ticks skip list diffing)
        if (lastQuickDialMostPlayed !== state.mostPlayedTracks ||
            lastQuickDialSeedTracks !== state.allTracks
        ) {
            lastQuickDialMostPlayed = state.mostPlayedTracks
            lastQuickDialSeedTracks = state.allTracks
            val quickSeed = (state.mostPlayedTracks + state.allTracks)
                .distinctBy { it.id }
                .take(8)
            if (quickSeed.isEmpty()) {
                binding.rvQuickDial.visibility = View.GONE
                binding.tvQuickDialEmpty.visibility = View.VISIBLE
            } else {
                binding.rvQuickDial.visibility = View.VISIBLE
                binding.tvQuickDialEmpty.visibility = View.GONE
                val dialItems = quickSeed.map { QuickDialItem.TrackTile(it) } + QuickDialItem.ShuffleTile
                quickDialAdapter.submitList(dialItems)
            }
        }

        // Section 2: Continue Listening horizontal carousel (memoized)
        if (lastContinueMostPlayed !== state.mostPlayedTracks ||
            lastContinueAllTracks !== state.allTracks
        ) {
            lastContinueMostPlayed = state.mostPlayedTracks
            lastContinueAllTracks = state.allTracks
            val continueTracks = state.mostPlayedTracks.ifEmpty { state.allTracks.take(10) }
            if (continueTracks.isEmpty()) {
                binding.rvMostPlayed.visibility = View.GONE
                binding.tvMostPlayedEmpty.visibility = View.VISIBLE
            } else {
                binding.rvMostPlayed.visibility = View.VISIBLE
                binding.tvMostPlayedEmpty.visibility = View.GONE
                mostPlayedAdapter.submitList(continueTracks)
            }
        }

        // Track metadata & artwork (Full Player + Mini-Player)
        val track = state.currentTrack
        val durationMs = state.playback.durationMs.takeIf { it > 0L }
            ?: track?.durationMs
            ?: 0L
        val positionMs = state.playback.positionMs.coerceAtMost(durationMs.coerceAtLeast(0L))
        val remainingStr = VeyraTimeFormatter.formatRemaining(positionMs, durationMs)

        // Header queue count badge + Next track pill
        val queueSize = state.activeQueueTracks.size.coerceAtLeast(if (track != null) 1 else 0)
        binding.tvHeaderQueueCount.text = queueSize.toString()
        binding.tvHeaderQueueCount.visibility = if (queueSize > 0) View.VISIBLE else View.GONE

        val nextUp = state.nextTrack
        binding.tvNextTrackLabel.text = if (nextUp != null) {
            getString(R.string.player_next_prefix, nextUp.title)
        } else {
            getString(R.string.player_next_end)
        }
        val nextArtKey = nextUp?.artworkUri ?: "__empty_next__"
        if (lastLoadedNextArtworkKey != nextArtKey) {
            lastLoadedNextArtworkKey = nextArtKey
            binding.ivNextThumb.load(nextUp?.parsedArtworkUri()) {
                crossfade(160)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
        }

        binding.btnLyricsToggle.imageTintList = ColorStateList.valueOf(
            if (isLyricsVisible) palette.accent else Color.WHITE
        )
        val hasAudioFxBoost = state.playback.playbackSpeed != 1.0f || state.playback.eqPresetIndex != 0
        binding.btnAudioEffects.imageTintList = ColorStateList.valueOf(
            if (hasAudioFxBoost) palette.accent else Color.WHITE
        )

        if (track != null) {
            binding.miniPlayerBar.visibility = View.VISIBLE
            binding.tvTrackTitle.text = track.title
            binding.tvTrackArtist.text = track.artist
            binding.tvLyricsHeaderTitle.text = track.title
            binding.tvLyricsHeaderArtist.text = track.artist
            binding.tvTechnicalMeta.text = track.technicalOriginLabel()
            binding.tvTechnicalRate.text = track.technicalQualityLabel()
            binding.tvPlayingFromLabel.text = when {
                track.sourceType == AudioSourceType.LOCAL -> getString(R.string.player_playing_from_local)
                track.isCachedOffline -> getString(R.string.player_playing_from_cache)
                else -> getString(R.string.player_playing_from_yt)
            }

            binding.btnPlayerFavorite.isEnabled = true
            binding.btnPlayerFavorite.setImageResource(
                if (track.isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            )
            binding.btnPlayerFavorite.imageTintList = ColorStateList.valueOf(
                if (track.isFavorite) palette.accent else Color.WHITE
            )

            val isAvailableOffline = track.sourceType == AudioSourceType.LOCAL || track.isCachedOffline
            binding.ivCachedStatus.imageTintList = ColorStateList.valueOf(
                if (isAvailableOffline) palette.accent else 0x7AF2F4F3
            )

            binding.tvMiniTitle.text = track.title
            binding.tvMiniSubtitle.text = "${track.artist} · $remainingStr"

            if (isLyricsVisible && lastLyricsTrackId != track.id) {
                lastLyricsTrackId = track.id
                viewModel.loadLyricsForCurrentTrack()
            }

            val artKey = track.artworkUri ?: "__placeholder__"
            if (lastLoadedArtworkKey != artKey) {
                lastLoadedArtworkKey = artKey
                val artUri = track.parsedArtworkUri()
                binding.ivCenterArtwork.load(artUri) {
                    crossfade(240)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivLyricsHeaderArt.load(artUri) {
                    crossfade(180)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.ivAlbumArtwork.load(artUri) {
                    crossfade(240)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                val paletteRequest = ImageRequest.Builder(this)
                    .data(artUri ?: R.drawable.artwork_vixy_placeholder_1796229770135)
                    .size(128, 128)
                    .allowHardware(false)
                    .target(
                        onSuccess = { drawable ->
                            val extracted = ArtworkColorExtractor.extractAmbientPalette(drawable)
                            applyDynamicAmbientPalette(extracted)
                        },
                        onError = { _ ->
                            applyDynamicAmbientPalette(ArtworkColorExtractor.DEFAULT_PALETTE)
                        }
                    )
                    .build()
                imageLoader.enqueue(paletteRequest)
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
            binding.tvLyricsHeaderTitle.text = getString(R.string.empty_track_title)
            binding.tvLyricsHeaderArtist.text = ""
            binding.tvTechnicalMeta.text = getString(R.string.empty_tech_specs)
            binding.tvTechnicalRate.text = ""
            binding.tvPlayingFromLabel.text = getString(R.string.player_playing_from_local)
            binding.btnPlayerFavorite.isEnabled = false
            binding.btnPlayerFavorite.setImageResource(R.drawable.ic_star_outline)
            binding.btnPlayerFavorite.imageTintList = ColorStateList.valueOf(0x66FFFFFF)
            binding.ivCachedStatus.imageTintList = ColorStateList.valueOf(0x55FFFFFF)
            if (lastLoadedArtworkKey != "__empty__") {
                lastLoadedArtworkKey = "__empty__"
                binding.ivCenterArtwork.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivAlbumArtwork.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivLyricsHeaderArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivPlayerBlurredBg.load(R.drawable.artwork_vixy_placeholder_1796229770135) {
                    transformations(blurTransformation)
                }
                applyDynamicAmbientPalette(ArtworkColorExtractor.DEFAULT_PALETTE)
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

        // Sync open queue sheet with live active queue ordered current -> upcoming
        queueAdapter?.let { adapter ->
            val ordered = buildOrderedQueueDisplay(state)
            queueOriginalIndices = ordered.map { it.index }
            adapter.submitList(ordered.map { it.value })
            adapter.updateSelection(track?.id, palette.accent)
            activeQueueSheetSubtitle?.text = buildQueueSubtitle(state, ordered.size)
        }
    }

    private fun syncSettingsAppearanceCards(state: PlayerUiState, @ColorInt accentColor: Int) {
        if (lastAppliedSettingsState == state.theme && lastAppliedSettingsAccent == accentColor) {
            return
        }
        lastAppliedSettingsState = state.theme
        lastAppliedSettingsAccent = accentColor
        isSyncingSettingsUi = true

        val isFullscreen = state.theme.displayMode == VeyraDisplayMode.FULLSCREEN
        val isObsidian = !isFullscreen && state.theme.surfaceMode == VeyraSurfaceMode.OLED_BLACK
        val isCarbon = !isFullscreen && state.theme.surfaceMode == VeyraSurfaceMode.CARBON_CONTRAST

        binding.framePreviewObsidian.setBackgroundResource(
            if (isObsidian) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        binding.framePreviewCarbon.setBackgroundResource(
            if (isCarbon) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        binding.framePreviewFullscreen.setBackgroundResource(
            if (isFullscreen) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )

        val accentTint = ColorStateList.valueOf(accentColor)
        binding.ivCheckObsidian.visibility = if (isObsidian) View.VISIBLE else View.GONE
        binding.ivCheckObsidian.backgroundTintList = accentTint
        binding.ivCheckCarbon.visibility = if (isCarbon) View.VISIBLE else View.GONE
        binding.ivCheckCarbon.backgroundTintList = accentTint
        binding.ivCheckFullscreen.visibility = if (isFullscreen) View.VISIBLE else View.GONE
        binding.ivCheckFullscreen.backgroundTintList = accentTint

        val isAmbientArt = state.theme.artworkStyle == ArtworkDisplayStyle.PHOTO_AMBIENT
        binding.framePreviewArtAmbient.setBackgroundResource(
            if (isAmbientArt) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        binding.framePreviewArt75Fade.setBackgroundResource(
            if (!isAmbientArt) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        binding.ivCheckArtAmbient.visibility = if (isAmbientArt) View.VISIBLE else View.GONE
        binding.ivCheckArtAmbient.backgroundTintList = accentTint
        binding.ivCheckArt75.visibility = if (!isAmbientArt) View.VISIBLE else View.GONE
        binding.ivCheckArt75.backgroundTintList = accentTint

        val isStyleOne = state.theme.playerStyle == PlayerVisualStyle.STYLE_ONE_IMMERSIVE
        binding.framePreviewPlayerStyle1.setBackgroundResource(
            if (isStyleOne) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        binding.framePreviewPlayerStyle2.setBackgroundResource(
            if (!isStyleOne) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        binding.ivCheckPlayerStyle1.visibility = if (isStyleOne) View.VISIBLE else View.GONE
        binding.ivCheckPlayerStyle1.backgroundTintList = accentTint
        binding.ivCheckPlayerStyle2.visibility = if (!isStyleOne) View.VISIBLE else View.GONE
        binding.ivCheckPlayerStyle2.backgroundTintList = accentTint
        binding.tvPreviewPlayerStyle1Label.setTextColor(
            getColor(if (isStyleOne) R.color.vixy_text_primary else R.color.vixy_text_secondary)
        )
        binding.tvPreviewPlayerStyle2Label.setTextColor(
            getColor(if (!isStyleOne) R.color.vixy_text_primary else R.color.vixy_text_secondary)
        )

        binding.switchFullscreenMode.isChecked = isFullscreen
        binding.switchFullscreenMode.trackTintList = ColorStateList.valueOf(
            if (isFullscreen) accentColor else 0x38F2F4F3
        )
        binding.tvSettingProgressValue.text = state.theme.progressStyle.labelEs
        binding.tvSettingAccentValue.text = state.theme.accent.label
        binding.viewSettingAccentDot.backgroundTintList = accentTint

        isSyncingSettingsUi = false
    }

    private fun applyPlayerVisualStyle(style: PlayerVisualStyle) {
        if (lastAppliedPlayerStyle == style) return
        val isInitial = lastAppliedPlayerStyle == null
        lastAppliedPlayerStyle = style

        val showStyleTwo = style == PlayerVisualStyle.STYLE_TWO_MODULAR
        val incoming = if (showStyleTwo) binding.playerStyleTwoInclude.root else binding.playerStyleOneContainer
        val outgoing = if (showStyleTwo) binding.playerStyleOneContainer else binding.playerStyleTwoInclude.root

        if (!showStyleTwo && ::style2Controller.isInitialized) {
            style2Controller.resetSubModes()
        }

        incoming.animate().cancel()
        outgoing.animate().cancel()

        if (isInitial) {
            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            outgoing.visibility = View.GONE
            outgoing.alpha = 1f
            return
        }

        incoming.alpha = 0f
        incoming.visibility = View.VISIBLE
        incoming.animate()
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(fluidMotionInterpolator)
            .start()
        outgoing.animate()
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (lastAppliedPlayerStyle == style) {
                    outgoing.visibility = View.GONE
                    outgoing.alpha = 1f
                }
            }
            .start()
        updateBackCallbackState()
    }

    private fun applyArtworkDisplayStyle(style: ArtworkDisplayStyle) {
        if (lastAppliedArtworkStyle == style) return
        lastAppliedArtworkStyle = style
        syncArtworkVisibilityForMode(style)
    }

    private fun syncArtworkVisibilityForMode(style: ArtworkDisplayStyle) {
        if (::style2Controller.isInitialized) {
            style2Controller.setArtworkDisplayStyle(style)
        }
        when (style) {
            ArtworkDisplayStyle.PHOTO_AMBIENT -> {
                binding.cardCenterArtwork.visibility = if (isLyricsVisible) View.GONE else View.VISIBLE
                binding.artworkStage.visibility = View.GONE
                binding.viewPlayerBlurScrim.visibility = View.VISIBLE
            }
            ArtworkDisplayStyle.EXPANDED_75_FADE -> {
                binding.cardCenterArtwork.visibility = View.GONE
                binding.artworkStage.visibility = View.VISIBLE
                binding.artworkStage.alpha = if (isLyricsVisible) 0.14f else 1f
                // Keep scrim gone in 75% fade mode so there is zero top fade & zero horizontal seam at 75%
                binding.viewPlayerBlurScrim.visibility = View.GONE
                val lp = binding.artworkStage.layoutParams as? ConstraintLayout.LayoutParams
                if (lp != null) {
                    lp.matchConstraintPercentHeight = 0.75f
                    binding.artworkStage.layoutParams = lp
                }
            }
        }
    }

    private fun renderCollectionDetail(detail: CollectionDetailState?) {
        updateBackCallbackState()

        val overlay = binding.collectionDetailOverlay
        if (detail == null) {
            lastRenderedCollectionKey = null
            collectionTracksAdapter.setOnTrackLongClickListener(null)
            if (overlay.visibility == View.VISIBLE) {
                overlay.visibility = View.GONE
                binding.collectionMorphingLoader.setLoading(false)
            }
            return
        }

        val collectionKey = detail.userPlaylistId ?: "${detail.title}|${detail.subtitle}|${detail.badge}"
        val isNewCollection = lastRenderedCollectionKey != collectionKey || overlay.visibility != View.VISIBLE
        lastRenderedCollectionKey = collectionKey

        if (overlay.visibility != View.VISIBLE) {
            overlay.alpha = 0f
            overlay.visibility = View.VISIBLE
            overlay.animate()
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        if (isNewCollection) {
            binding.collectionAppBar.setExpanded(true, false)
            binding.collectionHeroStage.alpha = 1f
            binding.collectionHeroStage.translationY = 0f
            binding.rvCollectionTracks.scrollToPosition(0)
        }

        val userPlaylistId = detail.userPlaylistId
        binding.btnCollectionAddTracks.visibility = if (userPlaylistId != null) View.VISIBLE else View.GONE
        binding.btnCollectionMore.setImageResource(
            if (userPlaylistId != null) R.drawable.ic_more_vert else R.drawable.ic_add_queue
        )
        if (userPlaylistId != null) {
            collectionTracksAdapter.setOnTrackLongClickListener { track ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(track.title)
                    .setItems(arrayOf(getString(R.string.collection_remove_from_playlist))) { _, _ ->
                        viewModel.removeTrackFromUserPlaylist(userPlaylistId, track.id)
                    }
                    .show()
            }
        } else {
            collectionTracksAdapter.setOnTrackLongClickListener(null)
        }

        binding.tvCollectionTitle.text = detail.title
        binding.tvCollectionSubtitle.text = listOf(detail.badge, detail.subtitle)
            .filter { it.isNotBlank() }
            .joinToString(" · ")

        binding.ivCollectionHeroArt.load(detail.artworkUri) {
            crossfade(220)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }

        binding.collectionLoadingContainer.visibility = if (detail.isLoading) View.VISIBLE else View.GONE
        binding.collectionMorphingLoader.setLoading(detail.isLoading)

        renderCollectionDownloadButton(detail)

        if (!detail.isLoading && !detail.errorMessage.isNullOrBlank()) {
            binding.tvCollectionError.visibility = View.VISIBLE
            binding.tvCollectionError.text = detail.errorMessage
            binding.rvCollectionTracks.visibility = View.GONE
        } else if (!detail.isLoading) {
            binding.tvCollectionError.visibility = View.GONE
            binding.rvCollectionTracks.visibility = View.VISIBLE
            collectionTracksAdapter.updateDownloadingIds(viewModel.downloadingTrackIds.value)
            collectionTracksAdapter.submitList(detail.tracks)
        } else {
            binding.tvCollectionError.visibility = View.GONE
            binding.rvCollectionTracks.visibility = View.GONE
        }
    }

    private fun renderCollectionDownloadButton(detail: CollectionDetailState?) {
        val btn = binding.btnCollectionDownloadAll
        if (detail == null || detail.tracks.isEmpty()) {
            btn.isEnabled = false
            btn.text = getString(R.string.collection_download_all)
            btn.setIconResource(R.drawable.ic_download)
            return
        }
        val progress = viewModel.collectionDownloadProgress.value
        val allOffline = detail.tracks.all { it.sourceType == AudioSourceType.LOCAL || it.isCachedOffline }
        when {
            progress != null -> {
                btn.isEnabled = false
                btn.text = getString(R.string.collection_downloading_fmt, progress.first, progress.second)
                btn.setIconResource(R.drawable.ic_download)
            }
            allOffline -> {
                btn.isEnabled = true
                btn.text = getString(R.string.collection_downloaded_all)
                btn.setIconResource(R.drawable.ic_check)
            }
            else -> {
                btn.isEnabled = true
                btn.text = getString(R.string.collection_download_all)
                btn.setIconResource(R.drawable.ic_download)
            }
        }
    }

    private fun applyDynamicAmbientPalette(target: ArtworkAmbientPalette) {
        if (currentAmbientPalette == target) {
            applyAmbientGradientDrawable(target)
            return
        }
        ambientColorAnimator?.cancel()
        val start = currentAmbientPalette
        ambientColorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val interpolated = ArtworkAmbientPalette(
                    ambientBase = lerpColor(start.ambientBase, target.ambientBase, f),
                    ambientMid = lerpColor(start.ambientMid, target.ambientMid, f),
                    ambientBottom = lerpColor(start.ambientBottom, target.ambientBottom, f)
                )
                currentAmbientPalette = interpolated
                applyAmbientGradientDrawable(interpolated)
            }
            start()
        }
    }

    @ColorInt
    private fun lerpColor(@ColorInt start: Int, @ColorInt end: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * t).toInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * t).toInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * t).toInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun applyAmbientGradientDrawable(palette: ArtworkAmbientPalette) {
        val base = Color.argb(
            234,
            Color.red(palette.ambientBase),
            Color.green(palette.ambientBase),
            Color.blue(palette.ambientBase)
        )
        val mid = Color.argb(
            245,
            Color.red(palette.ambientMid),
            Color.green(palette.ambientMid),
            Color.blue(palette.ambientMid)
        )
        val bottomOpaque = Color.argb(
            255,
            Color.red(palette.ambientBottom),
            Color.green(palette.ambientBottom),
            Color.blue(palette.ambientBottom)
        )

        // Repeated bottomOpaque guarantees ambientBottom is already 100% reached before the 75% mark
        binding.viewPlayerAmbientOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(base, mid, bottomOpaque, bottomOpaque)
        )

        // Strictly downward-only fade ending at 100% opaque ambientBottom -> zero horizontal seam at 75%
        val bR = Color.red(palette.ambientBottom)
        val bG = Color.green(palette.ambientBottom)
        val bB = Color.blue(palette.ambientBottom)
        binding.ivArtworkBottomFade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(90, bR, bG, bB),
                Color.argb(215, bR, bG, bB),
                bottomOpaque
            )
        )
        if (::style2Controller.isInitialized) {
            style2Controller.applyAmbientPalette(palette)
        }
    }

    private fun sortLibraryTracks(tracks: List<Track>): List<Track> {
        return when (librarySortMode) {
            1 -> tracks.sortedWith(
                compareByDescending<Track> { it.playCount }
                    .thenBy { it.title.lowercase() }
            )
            2 -> tracks.sortedBy { it.title.lowercase() }
            else -> tracks.reversed()
        }
    }

    private fun renderLibraryTab(state: PlayerUiState) {
        val palette = VeyraThemeResolver.resolve(this, state.theme)

        // Update sort bar indicator
        binding.tvLibrarySortLabel.text = when (librarySortMode) {
            1 -> getString(R.string.library_sort_most_played)
            2 -> getString(R.string.library_sort_title)
            else -> getString(R.string.library_sort_recent)
        }
        binding.tvLibrarySortLabel.setTextColor(palette.accent)
        binding.ivLibrarySortArrow.imageTintList = ColorStateList.valueOf(palette.accent)

        binding.librarySmartGrid.visibility = if (isLibraryGridVisible) View.VISIBLE else View.GONE
        binding.btnLibraryLayoutToggle.imageTintList = ColorStateList.valueOf(
            if (isLibraryGridVisible) Color.WHITE else palette.accent
        )

        libraryAdapter.updateSelection(state.currentTrack?.id, palette.accent)

        val tracksChanged = cachedLibAllTracks !== state.allTracks ||
            cachedLibMostPlayed !== state.mostPlayedTracks
        val sortChanged = cachedLibSort != librarySortMode
        if (!tracksChanged && !sortChanged) {
            return
        }

        cachedLibAllTracks = state.allTracks
        cachedLibMostPlayed = state.mostPlayedTracks
        cachedLibSort = librarySortMode

        if (tracksChanged) {
            val favCount = state.allTracks.count { it.isFavorite }
            val localCount = state.allTracks.count { it.sourceType == AudioSourceType.LOCAL }
            val cachedCount = state.allTracks.count { it.isCachedOffline }
            val top50Count = (state.mostPlayedTracks.ifEmpty { state.allTracks }).take(50).size

            binding.tvLibFavoritesCount.text = getString(R.string.library_track_count_fmt, favCount)
            binding.tvLibLocalCount.text = getString(R.string.library_track_count_fmt, localCount)
            binding.tvLibCachedCount.text = getString(R.string.library_track_count_fmt, cachedCount)
            binding.tvLibTop50Count.text = getString(R.string.library_track_count_fmt, top50Count)
        }

        val sorted = sortLibraryTracks(state.allTracks)
        libraryAdapter.submitList(sorted)
        if (sorted.isEmpty()) {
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
        collapseBackCallback.isEnabled =
            expanded || viewModel.collectionDetail.value != null || currentHomeTab != 0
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

    private fun buildOrderedQueueDisplay(state: PlayerUiState): List<IndexedValue<Track>> {
        val baseQueue = state.activeQueueTracks.ifEmpty { state.filteredTracks }
        val filtered = when (state.queueFilter) {
            QueueFilter.ALL -> baseQueue.withIndex().toList()
            QueueFilter.LOCAL -> baseQueue.withIndex().filter { it.value.sourceType == AudioSourceType.LOCAL }
            QueueFilter.REMOTE_FREE -> baseQueue.withIndex().filter { it.value.sourceType == AudioSourceType.REMOTE_FREE }
        }
        if (filtered.isEmpty()) return emptyList()

        val currentId = state.currentTrack?.id
        val startPos = filtered.indexOfFirst { it.value.id == currentId }
        return if (startPos > 0) {
            filtered.drop(startPos) + filtered.take(startPos)
        } else {
            filtered
        }
    }

    private fun buildQueueSubtitle(state: PlayerUiState, displayedCount: Int): String {
        val upcomingCount = (displayedCount - 1).coerceAtLeast(0)
        return if (state.currentTrack != null && upcomingCount > 0) {
            "$upcomingCount siguientes · $displayedCount en cola"
        } else {
            getString(R.string.queue_subtitle)
        }
    }

    private fun showQueueBottomSheet() {
        val dialog = BottomSheetDialog(this, R.style.Theme_Vixy_BottomSheetDialog)
        val sheetBinding = BottomSheetQueueBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        val currentState = viewModel.uiState.value
        val ordered = buildOrderedQueueDisplay(currentState)
        queueOriginalIndices = ordered.map { it.index }

        val adapter = QueueAdapter { clickedTrack ->
            viewModel.playTrack(clickedTrack)
            dialog.dismiss()
        }
        adapter.setOnPositionClickedListener { position, clickedTrack ->
            val originalIndex = queueOriginalIndices.getOrNull(position)
            if (originalIndex != null && currentState.activeQueueTracks.isNotEmpty()) {
                viewModel.playQueueTrackAt(originalIndex)
            } else {
                viewModel.playTrack(clickedTrack)
            }
            dialog.dismiss()
        }
        queueAdapter = adapter
        activeQueueSheetSubtitle = sheetBinding.tvQueueSheetSubtitle

        sheetBinding.rvQueue.layoutManager = LinearLayoutManager(this)
        sheetBinding.rvQueue.adapter = adapter

        val palette = VeyraThemeResolver.resolve(this, currentState.theme)
        adapter.submitList(ordered.map { it.value })
        adapter.updateSelection(currentState.currentTrack?.id, palette.accent)
        sheetBinding.tvQueueSheetSubtitle.text = buildQueueSubtitle(currentState, ordered.size)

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

        dialog.setOnDismissListener {
            queueAdapter = null
            activeQueueSheetSubtitle = null
            queueOriginalIndices = emptyList()
        }
        dialog.show()
    }

    private fun showTrackOptionsSheet() {
        val state = viewModel.uiState.value
        val track = state.currentTrack ?: return
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        val dialog = BottomSheetDialog(this, R.style.Theme_Vixy_BottomSheetDialog)
        val sheet = BottomSheetTrackOptionsBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)

        sheet.ivOptArtwork.load(track.parsedArtworkUri()) {
            crossfade(160)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        sheet.tvOptTitle.text = track.title
        sheet.tvOptArtist.text = track.artist
        sheet.tvOptArtistSub.text = track.artist
        sheet.tvOptQualityBadge.text = track.codec.uppercase().ifBlank { "AUDIO" }

        fun syncFavoriteIcon(isFav: Boolean) {
            sheet.btnOptFavorite.setImageResource(
                if (isFav) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            )
            sheet.btnOptFavorite.imageTintList = ColorStateList.valueOf(
                if (isFav) palette.accent else Color.WHITE
            )
        }
        syncFavoriteIcon(track.isFavorite)

        val isDownloadingTrack = track.id in viewModel.downloadingTrackIds.value
        sheet.ivOptCacheIcon.setImageResource(
            if (track.sourceType == AudioSourceType.LOCAL || track.isCachedOffline) R.drawable.ic_check
            else R.drawable.ic_download
        )
        sheet.ivOptCacheIcon.imageTintList = ColorStateList.valueOf(
            if (track.isCachedOffline) palette.accent else Color.WHITE
        )
        fun formatCacheSub(sizeLabel: String?): String = when {
            track.sourceType == AudioSourceType.LOCAL -> getString(R.string.style2_menu_local_available)
            isDownloadingTrack -> getString(R.string.player_option_download_busy)
            track.isCachedOffline -> listOfNotNull(
                getString(R.string.player_option_download_ready),
                sizeLabel
            ).joinToString(" · ")
            else -> listOfNotNull(
                getString(R.string.player_option_download_pending),
                sizeLabel
            ).joinToString(" · ")
        }
        sheet.tvOptCacheSub.text = formatCacheSub(null)
        lifecycleScope.launch {
            val cacheBytes = withContext(Dispatchers.IO) {
                CacheManager.getCacheSizeBytes(this@PlayerActivity)
            }
            if (dialog.isShowing) {
                val formatted = Formatter.formatShortFileSize(this@PlayerActivity, cacheBytes)
                sheet.tvOptCacheSub.text = formatCacheSub(formatted)
            }
        }

        val timerMin = viewModel.sleepTimerMinutes.value
        sheet.tvOptSleepSub.text = if (timerMin != null && timerMin > 0) {
            getString(R.string.sleep_timer_active_fmt, timerMin)
        } else {
            getString(R.string.player_option_sleep_timer_off)
        }

        sheet.tvOptDisplaySub.text = if (state.theme.displayMode == VeyraDisplayMode.FULLSCREEN) {
            getString(R.string.display_mode_fullscreen)
        } else {
            getString(R.string.display_mode_normal)
        }

        sheet.btnOptFavorite.setOnClickListener {
            viewModel.toggleFavoriteCurrentTrack()
            syncFavoriteIcon(!track.isFavorite)
            dialog.dismiss()
        }

        sheet.btnOptAddQueue.setOnClickListener {
            viewModel.addSearchTrackToQueue(track)
            dialog.dismiss()
        }

        sheet.btnOptShare.setOnClickListener {
            val watchUrl = YoutubeOpenSourceProvider.extractVideoId(track.uri)?.let { vid ->
                "https://music.youtube.com/watch?v=$vid"
            }
            val shareText = buildString {
                append("${track.title} — ${track.artist}")
                if (!watchUrl.isNullOrBlank()) {
                    append("\n$watchUrl")
                }
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, track.title)
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.player_option_share)))
            dialog.dismiss()
        }

        sheet.rowOptStartWave.setOnClickListener {
            viewModel.startSimilarWave()
            dialog.dismiss()
        }

        sheet.rowOptGoArtist.setOnClickListener {
            dialog.dismiss()
            if (track.artist.isNotBlank()) {
                setLyricsOverlayVisible(false)
                viewModel.collapsePlayer()
                selectHomeTab(2, syncNavBar = true)
                binding.etInlineSearchQuery.setText(track.artist)
                viewModel.submitSearchImmediate(track.artist)
            }
        }

        sheet.rowOptAddToPlaylist.setOnClickListener {
            dialog.dismiss()
            showAddTrackToPlaylistPickerDialog(track)
        }

        sheet.rowOptCacheStatus.setOnClickListener {
            dialog.dismiss()
            viewModel.toggleDownloadOrRemoveTrack(track)
        }

        sheet.rowOptSleepTimer.setOnClickListener {
            dialog.dismiss()
            showSleepTimerDialog()
        }

        sheet.rowOptLyrics.setOnClickListener {
            dialog.dismiss()
            setLyricsOverlayVisible(true)
        }

        sheet.rowOptDisplayMode.setOnClickListener {
            val nextMode = if (state.theme.displayMode == VeyraDisplayMode.FULLSCREEN) {
                VeyraDisplayMode.NORMAL
            } else {
                VeyraDisplayMode.FULLSCREEN
            }
            viewModel.setDisplayMode(nextMode)
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf("Desactivado", "15 minutos", "30 minutos", "45 minutos", "60 minutos")
        val values = intArrayOf(0, 15, 30, 45, 60)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer_dialog_title)
            .setItems(options) { _, which ->
                val minutes = values[which]
                viewModel.setSleepTimerMinutes(if (minutes <= 0) null else minutes)
            }
            .show()
    }

    private fun showAudioEffectsSheet(startOnEqualizer: Boolean = false) {
        val state = viewModel.uiState.value
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        val dialog = BottomSheetDialog(this, R.style.Theme_Vixy_BottomSheetDialog)
        val sheet = BottomSheetAudioEffectsBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)

        fun selectTab(isSpeedTab: Boolean) {
            sheet.panelSpeed.visibility = if (isSpeedTab) View.VISIBLE else View.GONE
            sheet.panelEqualizer.visibility = if (isSpeedTab) View.GONE else View.VISIBLE
            if (isSpeedTab) {
                sheet.tabSpeed.setBackgroundResource(R.drawable.bg_alabaster_pill)
                sheet.tabSpeed.setTextColor(getColor(R.color.vixy_pure_black))
                sheet.tabEqualizer.background = null
                sheet.tabEqualizer.setTextColor(getColor(R.color.vixy_text_secondary))
            } else {
                sheet.tabEqualizer.setBackgroundResource(R.drawable.bg_alabaster_pill)
                sheet.tabEqualizer.setTextColor(getColor(R.color.vixy_pure_black))
                sheet.tabSpeed.background = null
                sheet.tabSpeed.setTextColor(getColor(R.color.vixy_text_secondary))
            }
        }
        selectTab(isSpeedTab = !startOnEqualizer)
        sheet.tabSpeed.setOnClickListener { selectTab(isSpeedTab = true) }
        sheet.tabEqualizer.setOnClickListener { selectTab(isSpeedTab = false) }

        val presetButtons = listOf(
            sheet.btnSpeed075 to 0.75f,
            sheet.btnSpeed100 to 1.0f,
            sheet.btnSpeed125 to 1.25f,
            sheet.btnSpeed150 to 1.5f,
            sheet.btnSpeed200 to 2.0f
        )

        var isProgrammaticSeek = false
        fun renderSpeedUi(speed: Float) {
            val formatted = String.format(java.util.Locale.US, "%.2f×", speed).replace(".00×", ".0×")
            sheet.tvSpeedValue.text = formatted
            presetButtons.forEach { (btn, target) ->
                val selected = kotlin.math.abs(speed - target) < 0.03f
                if (selected) {
                    btn.setBackgroundResource(R.drawable.bg_alabaster_pill)
                    btn.setTextColor(getColor(R.color.vixy_pure_black))
                } else {
                    btn.background = null
                    btn.setTextColor(getColor(R.color.vixy_text_secondary))
                }
            }
            val progressVal = ((speed - 0.50f) * 100f).toInt().coerceIn(0, 150)
            isProgrammaticSeek = true
            sheet.seekFineSpeed.progress = progressVal
            isProgrammaticSeek = false
        }

        renderSpeedUi(state.playback.playbackSpeed)
        presetButtons.forEach { (btn, target) ->
            btn.setOnClickListener {
                renderSpeedUi(target)
                viewModel.setPlaybackSpeed(target)
            }
        }

        sheet.seekFineSpeed.progressTintList = ColorStateList.valueOf(palette.accent)
        sheet.seekFineSpeed.thumbTintList = ColorStateList.valueOf(Color.WHITE)
        sheet.seekFineSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isProgrammaticSeek) return
                val snapped = ((0.50f + progress / 100f) * 20f).toInt() / 20f
                renderSpeedUi(snapped)
                viewModel.setPlaybackSpeed(snapped)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        // Equalizer preset chips
        val eqChipId = when (state.playback.eqPresetIndex) {
            1 -> R.id.chipEqBass
            2 -> R.id.chipEqVocal
            3 -> R.id.chipEqElectronic
            4 -> R.id.chipEqRock
            else -> R.id.chipEqFlat
        }
        sheet.chipGroupEqPresets.check(eqChipId)
        sheet.chipGroupEqPresets.setOnCheckedStateChangeListener { _, checkedIds ->
            val presetIdx = when (checkedIds.firstOrNull()) {
                R.id.chipEqBass -> 1
                R.id.chipEqVocal -> 2
                R.id.chipEqElectronic -> 3
                R.id.chipEqRock -> 4
                else -> 0
            }
            viewModel.setEqualizerPreset(presetIdx)
        }

        dialog.show()
    }

    private fun showUserPlaylistOptionsMenu(anchor: View, playlistId: String, title: String) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.library_playlist_add_tracks_title)
        popup.menu.add(0, 2, 1, R.string.collection_enqueue_all)
        popup.menu.add(0, 3, 2, R.string.library_playlist_rename)
        popup.menu.add(0, 4, 3, R.string.library_playlist_delete)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showCreateOrEditPlaylistSheet(existingPlaylistId = playlistId)
                2 -> viewModel.enqueueCollectionDetail()
                3 -> showRenamePlaylistDialog(playlistId, title)
                4 -> showDeletePlaylistConfirmDialog(playlistId, title)
            }
            true
        }
        popup.show()
    }

    private fun showRenamePlaylistDialog(playlistId: String, currentTitle: String) {
        val density = resources.displayMetrics.density
        val padPx = (20f * density).toInt()
        val input = TextInputEditText(this).apply {
            setText(currentTitle)
            setSelection(currentTitle.length)
            hint = getString(R.string.library_playlist_name_hint)
            setTextColor(getColor(R.color.vixy_text_primary))
            setHintTextColor(getColor(R.color.vixy_text_muted))
            setPadding(padPx, (14f * density).toInt(), padPx, (14f * density).toInt())
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.library_playlist_rename)
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val newName = input.text?.toString()?.trim().orEmpty()
                if (newName.isNotBlank()) {
                    viewModel.renameUserPlaylist(playlistId, newName)
                }
            }
            .show()
    }

    private fun showDeletePlaylistConfirmDialog(playlistId: String, title: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.library_playlist_delete)
            .setMessage(getString(R.string.library_playlist_delete_confirm, title))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                viewModel.deleteUserPlaylist(playlistId)
            }
            .show()
    }

    private fun showAddTrackToPlaylistPickerDialog(track: Track) {
        val playlists = viewModel.userPlaylists.value
        if (playlists.isEmpty()) {
            showCreateOrEditPlaylistSheet(
                existingPlaylistId = null,
                preselectedTracks = listOf(track)
            )
            return
        }
        val labels = (playlists.map { "${it.name} (${it.trackCount})" } +
            getString(R.string.library_playlist_new_title)).toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.player_option_add_to_playlist)
            .setItems(labels) { _, which ->
                if (which < playlists.size) {
                    viewModel.addTracksToUserPlaylist(playlists[which].id, listOf(track))
                } else {
                    showCreateOrEditPlaylistSheet(
                        existingPlaylistId = null,
                        preselectedTracks = listOf(track)
                    )
                }
            }
            .show()
    }

    private fun showCreateOrEditPlaylistSheet(
        existingPlaylistId: String?,
        preselectedTracks: List<Track> = emptyList()
    ) {
        val state = viewModel.uiState.value
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        val existingPlaylist: UserPlaylist? = existingPlaylistId?.let { id ->
            viewModel.userPlaylists.value.firstOrNull { it.id == id }
        }

        val dialog = BottomSheetDialog(this, R.style.Theme_Vixy_BottomSheetDialog)
        val sheet = BottomSheetCreatePlaylistBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val existingIds = existingPlaylist?.tracks?.map { it.id }?.toSet().orEmpty()
        val candidateTracks = if (existingPlaylist != null) {
            state.allTracks.filter { it.id !in existingIds }
        } else {
            (preselectedTracks + state.allTracks).distinctBy { it.id }
        }
        val tracksById = candidateTracks.associateBy { it.id }

        if (existingPlaylist != null) {
            sheet.tvPlaylistSheetTitle.text = getString(R.string.library_playlist_add_tracks_title)
            sheet.tilPlaylistName.visibility = View.GONE
        } else {
            sheet.tvPlaylistSheetTitle.text = getString(R.string.library_playlist_new_title)
            sheet.tilPlaylistName.visibility = View.VISIBLE
        }

        fun updateSelectionLabels(selectedCount: Int) {
            sheet.tvPlaylistSelectedCount.text = getString(R.string.library_playlist_selected_fmt, selectedCount)
            sheet.btnConfirmPlaylistSheet.text = if (existingPlaylist != null) {
                getString(R.string.library_playlist_add_tracks_cta, selectedCount)
            } else {
                getString(R.string.library_playlist_create_cta)
            }
            if (existingPlaylist != null) {
                sheet.btnConfirmPlaylistSheet.isEnabled = selectedCount > 0
                sheet.btnConfirmPlaylistSheet.alpha = if (selectedCount > 0) 1f else 0.5f
            }
        }

        val initialSelected = preselectedTracks.map { it.id }.toSet()
        val pickerAdapter = PlaylistTrackPickerAdapter(
            accentColor = palette.accent,
            initialSelectedIds = initialSelected,
            onSelectionChanged = { selected ->
                updateSelectionLabels(selected.size)
            }
        )
        sheet.rvPlaylistPickerTracks.layoutManager = LinearLayoutManager(this)
        sheet.rvPlaylistPickerTracks.setItemViewCacheSize(16)
        sheet.rvPlaylistPickerTracks.adapter = pickerAdapter
        pickerAdapter.submitList(candidateTracks)
        sheet.tvPlaylistAvailableHint.text = getString(R.string.library_track_count_fmt, candidateTracks.size)
        updateSelectionLabels(initialSelected.size)

        sheet.etPlaylistTrackFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim()?.lowercase().orEmpty()
                val filtered = if (query.isEmpty()) {
                    candidateTracks
                } else {
                    candidateTracks.filter {
                        it.title.lowercase().contains(query) ||
                            it.artist.lowercase().contains(query)
                    }
                }
                pickerAdapter.submitList(filtered)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        sheet.btnCancelPlaylistSheet.setOnClickListener { dialog.dismiss() }
        sheet.btnConfirmPlaylistSheet.setOnClickListener {
            val selectedTracks = pickerAdapter.getSelectedIds().mapNotNull { tracksById[it] }
            if (existingPlaylist != null) {
                if (selectedTracks.isNotEmpty()) {
                    viewModel.addTracksToUserPlaylist(existingPlaylist.id, selectedTracks)
                }
                dialog.dismiss()
            } else {
                val rawName = sheet.etPlaylistName.text?.toString()?.trim().orEmpty()
                val finalName = rawName.ifBlank {
                    "Mi playlist ${viewModel.userPlaylists.value.size + 1}"
                }
                viewModel.createUserPlaylist(
                    name = finalName,
                    initialTracks = selectedTracks,
                    openAfterCreate = true
                )
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    override fun onDestroy() {
        ambientColorAnimator?.cancel()
        super.onDestroy()
    }
}
