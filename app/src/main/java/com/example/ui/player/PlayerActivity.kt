package com.example.ui.player

import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.media.AudioManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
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
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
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
import com.example.data.preferences.AmbientAction
import com.example.data.preferences.AmbientCustomConfig
import com.example.data.preferences.AudioQualityTier
import com.example.data.source.ArtistSearchMatcher
import com.example.data.source.TrackMetadataInspector
import com.example.data.source.YoutubeOpenSourceProvider
import com.example.databinding.ActivityPlayerBinding
import com.example.databinding.BottomSheetAudioEffectsBinding
import com.example.databinding.BottomSheetCreatePlaylistBinding
import com.example.databinding.BottomSheetQueueBinding
import com.example.databinding.BottomSheetSongInfoBinding
import com.example.databinding.BottomSheetTrackOptionsBinding
import com.example.playback.AudioEffectsAppliedState
import com.example.playback.CacheManager
import com.example.playback.NormalizationEngineMode
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.MiniPlayerVisualStyle
import com.example.theme.NavBarVisualStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraAccent
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraThemeMode
import com.example.theme.VeyraThemeResolver
import com.example.theme.VeyraThemeState
import com.example.theme.VeyraTimeFormatter
import com.example.ui.views.ArtworkAmbientPalette
import com.example.ui.views.ArtworkColorExtractor
import com.example.ui.views.OrientationTiltDetector
import com.example.ui.views.PullDownGestureLogic
import com.example.ui.views.RemainingTimeProgressView
import com.example.ui.views.SoftBlurTransformation
import com.example.ui.views.SwipeUpConfig
import com.example.ui.views.SwipeUpGestureLogic
import com.example.ui.views.SwipeUpTouchController
import com.example.ui.views.TopDragHandleLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

enum class WireframeSubScreen {
    NONE,
    SEARCH,
    PLAYLISTS,
    APPEARANCE,
    AMBIENT_CUSTOMIZER,
    NOTIFICATIONS,
    ARTIST_PROFILE
}

enum class LibraryFilterMode {
    SONGS,
    ALBUMS,
    ARTISTS
}

/**
 * Main Activity for Vixy (Veyra Team).
 * Hosts the wireframe 4-tab shell (Inicio, Explorar, Biblioteca, Ajustes),
 * dedicated sub-screens (Búsqueda, Listas de reproducción, Apariencia, Notificaciones, Perfil de Artista),
 * persistent clean Mini-Player, Collection Detail overlay, and Dual-Style Full Player.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private val homeUi get() = binding.homeShellInclude
    private val searchUi get() = homeUi.searchInclude
    private val playlistsUi get() = homeUi.playlistsInclude
    private val appearanceUi get() = homeUi.appearanceInclude
    private val ambientCustomUi get() = homeUi.ambientCustomizerInclude
    private val notificationsUi get() = homeUi.notificationsInclude
    private val artistProfileUi get() = homeUi.artistProfileInclude
    private val viewModel: PlayerViewModel by viewModels()

    private lateinit var mostPlayedAdapter: MostPlayedAdapter
    private lateinit var audiusPlaylistsAdapter: RecommendedPlaylistsAdapter
    private lateinit var homeRecommendedSongsAdapter: MostPlayedAdapter
    private var currentHomeRecommendedSongs: List<Track> = emptyList()
    private lateinit var yearMixesAdapter: RecommendedPlaylistsAdapter
    private lateinit var recommendationsAdapter: RecommendedPlaylistsAdapter
    private lateinit var libraryCategoriesAdapter: LibraryCategoriesAdapter
    private lateinit var libraryAdapter: QueueAdapter
    private lateinit var libraryGroupsAdapter: LibraryGroupsAdapter
    private lateinit var libraryPlaylistsAdapter: PlaylistListRowsAdapter
    private lateinit var inlineSearchAdapter: SearchResultsAdapter
    private lateinit var recentSearchesAdapter: RecentSearchesAdapter
    private lateinit var playlistRowsAdapter: PlaylistListRowsAdapter
    private lateinit var notificationsAdapter: NotificationsAdapter
    private lateinit var collectionTracksAdapter: CollectionTracksAdapter
    private lateinit var artistReleasesAdapter: ArtistReleasesAdapter
    private lateinit var artistTopTracksAdapter: ArtistTopTracksAdapter
    private lateinit var style2Controller: PlayerStyle2Controller
    private lateinit var style3Controller: PlayerStyle3Controller
    private lateinit var style4Controller: PlayerStyle4Controller
    private lateinit var style5Controller: PlayerStyle5Controller
    private lateinit var ambientModeController: AmbientModeController
    private lateinit var ambientCustomizerController: AmbientCustomizerController
    private lateinit var navDockController: FloatingNavDockController
    private lateinit var miniPlayerController: MiniPlayerStyleController

    private var orientationEventListener: OrientationEventListener? = null
    private var isDeviceTiltedLandscape: Boolean = false
    private var isAmbientModeActive: Boolean = false
    private var ambientDismissedForCurrentTilt: Boolean = false

    private var queueAdapter: QueueAdapter? = null
    private var activeQueueSheetSubtitle: TextView? = null
    private var queueOriginalIndices: List<Int> = emptyList()
    private var isScrubbingLocally = false
    private var renderedExpandedState: Boolean? = null
    private var isPlayerTransitionAnimating = false
    private var hasDeferredRenderAfterTransition = false
    private var lastMiniPlayerTopY: Float = -1f
    private var cachedMiniPlayerRectInRoot: RectF? = null
    private var cachedMiniArtRectInRoot: RectF? = null
    private var style4MorphProgress: Float = 0f
    private var style4MorphAnimator: ValueAnimator? = null
    private val style4MorphClipRect = RectF()
    private var style4MorphClipRadiusPx: Float = 0f
    private val style4MorphOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width
            val h = view.height
            if (w <= 0 || h <= 0) return
            outline.setRoundRect(
                style4MorphClipRect.left.toInt().coerceIn(0, w),
                style4MorphClipRect.top.toInt().coerceIn(0, h),
                style4MorphClipRect.right.toInt().coerceIn(0, w),
                style4MorphClipRect.bottom.toInt().coerceIn(0, h),
                style4MorphClipRadiusPx
            )
        }
    }
    private var lastLoadedArtworkKey: String? = null
    private var lastLoadedNextArtworkKey: String? = null
    private var lastMiniTrackId: String? = null
    private var lastStyle1TrackId: String? = null
    private var currentHomeTab: Int = 0
    private var activeSubScreen: WireframeSubScreen = WireframeSubScreen.NONE
    private var artistReturnSubScreen: WireframeSubScreen = WireframeSubScreen.NONE
    private var libraryFilterMode: LibraryFilterMode = LibraryFilterMode.SONGS
    private var activeLibraryCategory: LibraryCategoryId? = null
    private var activeLibraryCategoryTracks: List<Track> = emptyList()
    private var isLyricsVisible: Boolean = false
    private var lastLyricsTrackId: String? = null
    private var isSyncingSettingsUi = false
    private var lastAppliedDisplayMode: VeyraDisplayMode? = null
    private var lastAppliedArtworkStyle: ArtworkDisplayStyle? = null
    private var lastAppliedPlayerStyle: PlayerVisualStyle? = null
    private var lastAppliedDynamicBg: Boolean? = null
    private var lastAppliedThemePalette: VeyraResolvedColors? = null
    private var lastAppliedProgressStyle: ProgressVisualStyle? = null
    private var lastAppliedSettingsAccent: Int? = null
    private var lastAppliedSettingsState: VeyraThemeState? = null
    private var currentAmbientPalette: ArtworkAmbientPalette = ArtworkColorExtractor.DEFAULT_PALETTE
    private var currentCoverArtworkPalette: ArtworkAmbientPalette? = null
    private var ambientColorAnimator: ValueAnimator? = null
    private val blurTransformation = SoftBlurTransformation()

    private var cachedLibAllTracks: List<Track>? = null
    private var cachedLibUserPlaylists: List<UserPlaylist>? = null
    private var cachedLibDownloadingTracks: Map<String, Track>? = null
    private var cachedLibActiveCategory: LibraryCategoryId? = null
    private var lastRecentAllTracks: List<Track>? = null
    private var lastRecentMostPlayed: List<Track>? = null
    private var lastPlaylistSeedTracks: List<Track>? = null
    private var lastRenderedCollectionKey: String? = null
    private var activeSongInfoDialog: BottomSheetDialog? = null
    private var activeTrackOptionsSheetUpdater: (() -> Unit)? = null
    private var activeAudioEffectsSheetUpdater: (() -> Unit)? = null
    private var isDraggingSettingsCrossfade: Boolean = false

    private val fluidMotionInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private var splashDismissRunnable: Runnable? = null

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onAudioPermissionResult(granted)
    }

    private val collapseBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val state = viewModel.uiState.value
            when {
                isAmbientModeActive &&
                    ::ambientModeController.isInitialized &&
                    ambientModeController.handleBackPress() -> Unit
                isAmbientModeActive -> exitAmbientMode()
                state.isPlayerExpanded &&
                    state.theme.playerStyle == PlayerVisualStyle.STYLE_TWO_MODULAR &&
                    ::style2Controller.isInitialized &&
                    style2Controller.handleBack() -> Unit
                state.isPlayerExpanded &&
                    state.theme.playerStyle == PlayerVisualStyle.STYLE_THREE_CAPSULE &&
                    ::style3Controller.isInitialized &&
                    style3Controller.handleBack() -> Unit
                state.isPlayerExpanded &&
                    state.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL &&
                    ::style4Controller.isInitialized &&
                    style4Controller.handleBack() -> Unit
                state.isPlayerExpanded &&
                    state.theme.playerStyle == PlayerVisualStyle.STYLE_FIVE_HARMONIA &&
                    ::style5Controller.isInitialized &&
                    style5Controller.handleBack() -> Unit
                isLyricsVisible -> setLyricsOverlayVisible(false)
                state.isPlayerExpanded -> viewModel.collapsePlayer()
                viewModel.collectionDetail.value != null -> viewModel.closeCollectionDetail()
                activeSubScreen != WireframeSubScreen.NONE -> closeSubScreen()
                currentHomeTab == 2 && activeLibraryCategory != null -> closeLibraryCategory()
                currentHomeTab != 0 -> selectHomeTab(0)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupStartupSplash(savedInstanceState)

        onBackPressedDispatcher.addCallback(this, collapseBackCallback)

        applyEdgeToEdgeInsets()
        applyAmbientGradientDrawable(currentAmbientPalette)
        setupBlurredBackdrop()
        setupHomeLists()
        setupControls()
        setupOrientationListener()
        observeUiState()
    }

    private fun setupStartupSplash(savedInstanceState: Bundle?) {
        if (savedInstanceState != null || hasShownProcessSplash) {
            binding.splashOverlay.visibility = View.GONE
            binding.ivSplashGif.stopPlayback()
            return
        }
        hasShownProcessSplash = true
        binding.splashOverlay.visibility = View.VISIBLE
        binding.splashOverlay.alpha = 1f
        binding.splashOverlay.scaleX = 1f
        binding.splashOverlay.scaleY = 1f

        val safetyTask = Runnable { dismissStartupSplash() }
        splashDismissRunnable = safetyTask
        binding.splashOverlay.postDelayed(safetyTask, SPLASH_SAFETY_TIMEOUT_MS)

        binding.ivSplashGif.startPlayback(R.raw.vixy_wave_jelly_splash) {
            dismissStartupSplash()
        }
    }

    private fun dismissStartupSplash() {
        splashDismissRunnable?.let { binding.splashOverlay.removeCallbacks(it) }
        splashDismissRunnable = null
        if (isDestroyed || isFinishing || binding.splashOverlay.visibility != View.VISIBLE) return
        val fadeMs = if (viewModel.uiState.value.theme.reduceAnimations) 140L else 280L
        binding.splashOverlay.animate().cancel()
        binding.splashOverlay.animate()
            .alpha(0f)
            .scaleX(1.02f)
            .scaleY(1.02f)
            .setDuration(fadeMs)
            .setInterpolator(fluidMotionInterpolator)
            .withEndAction {
                binding.splashOverlay.visibility = View.GONE
                binding.ivSplashGif.stopPlayback()
            }
            .start()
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

    override fun onResume() {
        super.onResume()
        orientationEventListener?.enable()
        if (::navDockController.isInitialized) {
            navDockController.onLifecycleResume()
        }
        if (::miniPlayerController.isInitialized) {
            miniPlayerController.onLifecycleResume()
        }
        if (::style4Controller.isInitialized) {
            style4Controller.syncSystemVolume()
        }
        updateAmbientPromptVisibility()
    }

    override fun onPause() {
        orientationEventListener?.disable()
        if (::navDockController.isInitialized) {
            navDockController.onLifecyclePause()
        }
        if (::miniPlayerController.isInitialized) {
            miniPlayerController.onLifecyclePause()
        }
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ViewCompat.requestApplyInsets(binding.playerRoot)
        if (!isAmbientModeActive && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            isDeviceTiltedLandscape = false
            ambientDismissedForCurrentTilt = false
        }
        updateAmbientPromptVisibility()
    }

    override fun onStop() {
        viewModel.disconnectPlaybackService()
        super.onStop()
    }

    private fun applyEdgeToEdgeInsets() {
        val homeLeft = homeUi.homeContainer.paddingLeft
        val homeTop = homeUi.homeContainer.paddingTop
        val homeRight = homeUi.homeContainer.paddingRight
        val homeBottom = homeUi.homeContainer.paddingBottom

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

        val promptLp = binding.btnAmbientRotatePrompt.layoutParams as? ConstraintLayout.LayoutParams
        val basePromptMarginStart = promptLp?.marginStart ?: 0
        val basePromptMarginBottom = promptLp?.bottomMargin ?: 0

        ViewCompat.setOnApplyWindowInsetsListener(binding.playerRoot) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            homeUi.homeContainer.updatePadding(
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
            if (::style3Controller.isInitialized) {
                style3Controller.applyEdgeToEdgeInsets(
                    left = systemBars.left,
                    top = systemBars.top,
                    right = systemBars.right,
                    bottom = systemBars.bottom
                )
            }
            if (::style4Controller.isInitialized) {
                style4Controller.applyEdgeToEdgeInsets(
                    left = systemBars.left,
                    top = systemBars.top,
                    right = systemBars.right,
                    bottom = systemBars.bottom
                )
            }
            if (::style5Controller.isInitialized) {
                style5Controller.applyEdgeToEdgeInsets(
                    left = systemBars.left,
                    top = systemBars.top,
                    right = systemBars.right,
                    bottom = systemBars.bottom
                )
            }
            if (::ambientModeController.isInitialized) {
                ambientModeController.applyEdgeToEdgeInsets(
                    left = systemBars.left,
                    top = systemBars.top,
                    right = systemBars.right,
                    bottom = systemBars.bottom
                )
            }
            binding.btnAmbientRotatePrompt.updateLayoutParams<ConstraintLayout.LayoutParams> {
                marginStart = basePromptMarginStart + systemBars.left
                bottomMargin = basePromptMarginBottom + systemBars.bottom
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

        // Inicio -> Recientes horizontal carousel
        mostPlayedAdapter = MostPlayedAdapter(playHomeTrack)
        homeUi.rvMostPlayed.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        homeUi.rvMostPlayed.adapter = mostPlayedAdapter

        // Inicio -> Playlists recomendadas por Audius
        audiusPlaylistsAdapter = RecommendedPlaylistsAdapter(
            onOpenPlaylist = { playlist -> viewModel.openRecommendedPlaylist(playlist) },
            onPlayPlaylist = { playlist -> viewModel.playRecommendedPlaylist(playlist) },
            onEnqueuePlaylist = { playlist -> viewModel.enqueueRecommendedPlaylist(playlist) }
        )
        homeUi.rvHomeAudiusPlaylists.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        homeUi.rvHomeAudiusPlaylists.adapter = audiusPlaylistsAdapter

        // Inicio -> Canciones recomendadas
        homeRecommendedSongsAdapter = MostPlayedAdapter { track ->
            val tracks = currentHomeRecommendedSongs
            val idx = tracks.indexOfFirst { it.id == track.id }
            if (idx >= 0 && tracks.isNotEmpty()) {
                viewModel.playTracksFromCollection(tracks, startIndex = idx, shuffle = false)
            } else {
                playHomeTrack(track)
            }
        }
        homeUi.rvHomeRecommendedSongs.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        homeUi.rvHomeRecommendedSongs.adapter = homeRecommendedSongsAdapter

        // Inicio -> Mixes y hits de este año
        homeUi.tvHomeYearMixesHeader.text = getString(
            R.string.home_year_mixes_section_fmt,
            java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        )
        yearMixesAdapter = RecommendedPlaylistsAdapter(
            onOpenPlaylist = { playlist -> viewModel.openRecommendedPlaylist(playlist) },
            onPlayPlaylist = { playlist -> viewModel.playRecommendedPlaylist(playlist) },
            onEnqueuePlaylist = { playlist -> viewModel.enqueueRecommendedPlaylist(playlist) }
        )
        homeUi.rvHomeYearMixes.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        homeUi.rvHomeYearMixes.adapter = yearMixesAdapter

        // Explorar -> Live recommended mixes carousel
        recommendationsAdapter = RecommendedPlaylistsAdapter(
            onOpenPlaylist = { playlist -> viewModel.openRecommendedPlaylist(playlist) },
            onPlayPlaylist = { playlist -> viewModel.playRecommendedPlaylist(playlist) },
            onEnqueuePlaylist = { playlist -> viewModel.enqueueRecommendedPlaylist(playlist) }
        )
        homeUi.rvRecommendations.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        homeUi.rvRecommendations.adapter = recommendationsAdapter

        // Biblioteca -> Portada de Categorías (6 independientes) + Detalle
        libraryCategoriesAdapter = LibraryCategoriesAdapter { categoryItem ->
            openLibraryCategory(categoryItem.id)
        }
        val libSpanCount = if (resources.configuration.screenWidthDp >= 600) 3 else 2
        homeUi.rvLibraryCategories.layoutManager = GridLayoutManager(this, libSpanCount)
        homeUi.rvLibraryCategories.adapter = libraryCategoriesAdapter

        libraryAdapter = QueueAdapter(playHomeTrack)
        libraryAdapter.setOnPositionClickedListener { _, track ->
            val categoryTracks = activeLibraryCategoryTracks
            val idx = categoryTracks.indexOfFirst { it.id == track.id }
            if (idx >= 0) {
                viewModel.playTracksFromCollection(categoryTracks, startIndex = idx, shuffle = false)
            } else {
                playHomeTrack(track)
            }
        }
        libraryAdapter.setOnMoreClickedListener { anchor, track ->
            showLibraryTrackPopupMenu(anchor, track)
        }
        homeUi.rvLibraryTracks.layoutManager = LinearLayoutManager(this)
        homeUi.rvLibraryTracks.setItemViewCacheSize(16)
        homeUi.rvLibraryTracks.adapter = libraryAdapter

        libraryGroupsAdapter = LibraryGroupsAdapter { group ->
            viewModel.openSmartCollection(
                title = group.title,
                subtitle = group.subtitle,
                badge = "ÁLBUM",
                tracks = group.tracks
            )
        }
        homeUi.rvLibraryGroups.layoutManager = LinearLayoutManager(this)
        homeUi.rvLibraryGroups.adapter = libraryGroupsAdapter

        libraryPlaylistsAdapter = PlaylistListRowsAdapter(
            onRowClicked = { row ->
                if (row is PlaylistRowUiItem.UserRow) {
                    viewModel.openUserPlaylist(row.playlist)
                }
            },
            onUserMoreClicked = { anchor, playlist ->
                showUserPlaylistOptionsMenu(anchor, playlist.id, playlist.name)
            }
        )
        homeUi.rvLibraryPlaylists.layoutManager = LinearLayoutManager(this)
        homeUi.rvLibraryPlaylists.adapter = libraryPlaylistsAdapter

        // Sub-Screen: Búsqueda (Recent queries + Online/Fuzzy results)
        recentSearchesAdapter = RecentSearchesAdapter(
            onQueryClicked = { query -> triggerSearchQuery(query) },
            onRemoveClicked = { query -> viewModel.removeRecentSearch(query) }
        )
        searchUi.rvRecentSearches.layoutManager = LinearLayoutManager(this)
        searchUi.rvRecentSearches.adapter = recentSearchesAdapter

        inlineSearchAdapter = SearchResultsAdapter(
            onPlayTrackClicked = { track ->
                hideKeyboard(searchUi.etInlineSearchQuery)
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
            },
            onOpenArtistClicked = { artist ->
                openArtistProfileScreen(
                    artistName = artist.name,
                    browseId = artist.browseId,
                    artworkUri = artist.artworkUri
                )
            }
        )
        searchUi.rvInlineSearchResults.layoutManager = LinearLayoutManager(this)
        searchUi.rvInlineSearchResults.adapter = inlineSearchAdapter

        // Sub-Screen: Perfil de Artista
        artistReleasesAdapter = ArtistReleasesAdapter { release ->
            when (release) {
                is ArtistReleaseUiItem.RemoteAlbum -> viewModel.openRemoteCollection(release.collection)
                is ArtistReleaseUiItem.LocalAlbum -> viewModel.openSmartCollection(
                    title = release.title,
                    subtitle = release.subtitle,
                    badge = "ÁLBUM",
                    tracks = release.tracks
                )
            }
        }
        artistProfileUi.rvArtistReleases.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        artistProfileUi.rvArtistReleases.adapter = artistReleasesAdapter

        artistTopTracksAdapter = ArtistTopTracksAdapter(
            onTrackClicked = { index, _ ->
                viewModel.playArtistProfileAt(startIndex = index, shuffle = false)
            },
            onMoreClicked = { anchor, track ->
                showLibraryTrackPopupMenu(anchor, track)
            }
        )
        artistProfileUi.rvArtistTopTracks.layoutManager = LinearLayoutManager(this)
        artistProfileUi.rvArtistTopTracks.adapter = artistTopTracksAdapter

        // Sub-Screen: Listas de reproducción
        playlistRowsAdapter = PlaylistListRowsAdapter(
            onRowClicked = { row ->
                when (row) {
                    is PlaylistRowUiItem.SmartRow -> viewModel.openSmartCollection(
                        title = row.title,
                        subtitle = row.subtitle,
                        badge = if (row.isFavorites) "FAVORITAS" else "OFFLINE",
                        tracks = row.tracks
                    )
                    is PlaylistRowUiItem.UserRow -> viewModel.openUserPlaylist(row.playlist)
                }
            },
            onUserMoreClicked = { anchor, playlist ->
                showUserPlaylistOptionsMenu(anchor, playlist.id, playlist.name)
            }
        )
        playlistsUi.rvPlaylistRows.layoutManager = LinearLayoutManager(this)
        playlistsUi.rvPlaylistRows.adapter = playlistRowsAdapter

        // Sub-Screen: Notificaciones
        notificationsAdapter = NotificationsAdapter { notif ->
            when (notif.kind) {
                VixyNotificationKind.PLAYBACK -> {
                    val track = notif.trackId?.let { id ->
                        viewModel.uiState.value.allTracks.firstOrNull { it.id == id }
                    }
                    if (track != null) {
                        viewModel.playTrack(track)
                    } else {
                        viewModel.togglePlayPause()
                    }
                }
                VixyNotificationKind.PLAYLIST_CREATED -> {
                    openSubScreen(WireframeSubScreen.PLAYLISTS)
                }
                VixyNotificationKind.LIBRARY_SCAN -> {
                    closeSubScreen()
                    selectHomeTab(2)
                }
                VixyNotificationKind.DOWNLOAD_COMPLETE -> {
                    val downloaded = viewModel.uiState.value.allTracks.filter { it.isCachedOffline }
                    viewModel.openSmartCollection(
                        title = getString(R.string.playlists_offline_title),
                        subtitle = getString(R.string.library_track_count_fmt, downloaded.size),
                        badge = "OFFLINE",
                        tracks = downloaded
                    )
                }
            }
        }
        notificationsUi.rvNotifications.layoutManager = LinearLayoutManager(this)
        notificationsUi.rvNotifications.adapter = notificationsAdapter

        // Layer 1.5: Playlist / Album Detail Track List
        collectionTracksAdapter = CollectionTracksAdapter(
            onPlayTrackAt = { index -> viewModel.playCollectionDetailAt(index) },
            onEnqueueTrack = { track -> viewModel.addSearchTrackToQueue(track) },
            onDownloadTrack = { track -> viewModel.toggleDownloadOrRemoveTrack(track) }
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
        // Persistent Mini-Player (classic or fluid capsule + swipe + dynamic artwork palette)
        miniPlayerController = MiniPlayerStyleController(
            homeUi = homeUi,
            onExpandPlayer = { viewModel.expandPlayer() },
            onTogglePlayPause = { viewModel.togglePlayPause() },
            onSkipPrevious = { viewModel.skipPrevious() },
            onSkipNext = { viewModel.skipNext() }
        )

        // 4 Wireframe Bottom Navigation Tabs: 0=Inicio, 1=Explorar, 2=Biblioteca, 3=Ajustes
        navDockController = FloatingNavDockController(
            homeUi = homeUi,
            onCompactedChanged = { compacted ->
                if (::miniPlayerController.isInitialized) {
                    miniPlayerController.updateState(isCompactedAlongsideNav = compacted)
                }
            },
            onTabSelected = { tabIndex ->
                selectHomeTab(tabIndex)
            }
        )
        setupBottomDockOverlayInsets()
        selectHomeTab(0, animate = false)

        // Tab 0: Inicio actions
        homeUi.btnHomeNotifications.setOnClickListener { openSubScreen(WireframeSubScreen.NOTIFICATIONS) }
        homeUi.homeSearchPill.setOnClickListener { openSubScreen(WireframeSubScreen.SEARCH, focusSearch = true) }
        homeUi.tvHomeSeeAllExplore.setOnClickListener { selectHomeTab(1) }
        homeUi.cardHomePlaylists.setOnClickListener { openSubScreen(WireframeSubScreen.PLAYLISTS) }
        homeUi.cardHomeAlbums.setOnClickListener {
            openLibraryCategory(LibraryCategoryId.ALBUMS, animate = false)
            selectHomeTab(2)
        }
        homeUi.tvHomeSeeAllRecent.setOnClickListener {
            val state = viewModel.uiState.value
            val recent = state.mostPlayedTracks.ifEmpty { state.allTracks }
            viewModel.openSmartCollection(
                title = getString(R.string.home_recent_section),
                subtitle = getString(R.string.library_track_count_fmt, recent.size),
                badge = "HISTORIAL",
                tracks = recent
            )
        }

        // Tab 1: Explorar actions
        homeUi.btnExploreSearch.setOnClickListener { openSubScreen(WireframeSubScreen.SEARCH, focusSearch = true) }
        homeUi.tvExploreSeeAllGenres.setOnClickListener {
            openSubScreen(WireframeSubScreen.SEARCH, focusSearch = true)
        }
        homeUi.tvExploreSeeAllPlaylists.setOnClickListener {
            openSubScreen(WireframeSubScreen.PLAYLISTS)
        }
        homeUi.cardGenreRock.setOnClickListener {
            viewModel.openGenreCollection(getString(R.string.genre_rock), "rock hits")
        }
        homeUi.cardGenrePop.setOnClickListener {
            viewModel.openGenreCollection(getString(R.string.genre_pop), "pop music hits")
        }
        homeUi.cardGenreElectronic.setOnClickListener {
            viewModel.openGenreCollection(getString(R.string.genre_electronic), "electronic edm mix")
        }
        homeUi.cardGenreGaming.setOnClickListener {
            viewModel.openGenreCollection(getString(R.string.genre_gaming), "gaming soundtrack phonk synth")
        }
        homeUi.cardExploreTop50.setOnClickListener {
            val state = viewModel.uiState.value
            val topTracks = (state.mostPlayedTracks.ifEmpty { state.allTracks }).take(50)
            if (topTracks.isNotEmpty()) {
                viewModel.openSmartCollection(
                    title = getString(R.string.playlist_top_50),
                    subtitle = getString(R.string.library_track_count_fmt, topTracks.size),
                    badge = "TOP 50",
                    tracks = topTracks
                )
            } else {
                viewModel.openGenreCollection(getString(R.string.playlist_top_50), "top 50 global music")
            }
        }
        homeUi.cardExploreTrending.setOnClickListener {
            val recSuccess = viewModel.recommendationsState.value as? RemoteLoadState.Success
            val firstPlaylist = recSuccess?.data?.firstOrNull()
            if (firstPlaylist != null && firstPlaylist.tracks.isNotEmpty()) {
                viewModel.openRecommendedPlaylist(firstPlaylist)
            } else {
                viewModel.openGenreCollection(getString(R.string.playlist_trending), "trending music hits")
            }
        }
        homeUi.btnRefreshRecommendations.setOnClickListener { viewModel.refreshRecommendations() }
        homeUi.btnRecRetry.setOnClickListener { viewModel.refreshRecommendations() }

        // Tab 2: Biblioteca actions
        homeUi.btnLibraryGrantAudioPermission.setOnClickListener { requestOrScanLocalAudio() }
        homeUi.btnLibraryCreatePlaylist.setOnClickListener {
            showCreateOrEditPlaylistSheet(existingPlaylistId = null)
        }
        homeUi.btnLibrarySearchShortcut.setOnClickListener {
            openSubScreen(WireframeSubScreen.SEARCH, focusSearch = true)
        }
        homeUi.btnLibraryCategoryBack.setOnClickListener { closeLibraryCategory() }
        homeUi.btnLibraryCategoryPlayAll.setOnClickListener {
            viewModel.playTracksFromCollection(activeLibraryCategoryTracks, startIndex = 0, shuffle = false)
        }
        homeUi.btnLibraryCategoryShuffleAll.setOnClickListener {
            viewModel.playTracksFromCollection(activeLibraryCategoryTracks, startIndex = 0, shuffle = true)
        }
        homeUi.btnLibraryCategoryExtraAction.setOnClickListener {
            when (activeLibraryCategory) {
                LibraryCategoryId.PLAYLISTS -> showCreateOrEditPlaylistSheet(existingPlaylistId = null)
                LibraryCategoryId.LOCAL -> requestOrScanLocalAudio()
                else -> Unit
            }
        }
        homeUi.btnLibraryScanLocal.setOnClickListener {
            when (activeLibraryCategory) {
                LibraryCategoryId.PLAYLISTS -> showCreateOrEditPlaylistSheet(existingPlaylistId = null)
                LibraryCategoryId.DOWNLOADS -> selectHomeTab(1)
                LibraryCategoryId.RECENTS -> selectHomeTab(0)
                else -> requestOrScanLocalAudio()
            }
        }

        // Tab 3: Ajustes actions
        homeUi.cardSettingsAccount.setOnClickListener { showEditUserNameDialog() }
        homeUi.rowSettingsAccount.setOnClickListener { showEditUserNameDialog() }
        homeUi.rowSettingsAppearance.setOnClickListener { openSubScreen(WireframeSubScreen.APPEARANCE) }
        homeUi.rowSettingsPlayback.setOnClickListener { showAudioEffectsSheet() }
        homeUi.rowSettingsNotifications.setOnClickListener { openSubScreen(WireframeSubScreen.NOTIFICATIONS) }
        homeUi.rowSettingsStorage.setOnClickListener { showStorageDialog() }
        homeUi.rowSettingsPrivacy.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_row_privacy)
                .setMessage(R.string.settings_privacy_message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        homeUi.rowSettingsAbout.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_row_about)
                .setMessage(R.string.settings_about_message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        homeUi.rowSoundLoudness.setOnClickListener {
            if (homeUi.switchSoundLoudness.isEnabled) homeUi.switchSoundLoudness.performClick()
        }
        homeUi.switchSoundLoudness.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setSmartNormalizationEnabled(isChecked)
        }
        homeUi.rowSoundBassBoost.setOnClickListener {
            if (homeUi.switchSoundBassBoost.isEnabled) homeUi.switchSoundBassBoost.performClick()
        }
        homeUi.switchSoundBassBoost.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setBassBoostEnabled(isChecked)
        }
        homeUi.rowSoundCrossfade.setOnClickListener {
            homeUi.switchSoundCrossfade.performClick()
        }
        homeUi.switchSoundCrossfade.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingSettingsUi) return@setOnCheckedChangeListener
            viewModel.setCrossfadeEnabled(isChecked)
        }
        var lastSettingsCrossfadeDispatchMs = 0L
        homeUi.seekSoundCrossfade.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingSettingsUi) return
                val sec = (progress + 1).coerceIn(1, 20)
                homeUi.tvSoundCrossfadeValue.text = getString(R.string.crossfade_seconds_fmt, sec)
                homeUi.tvSoundCrossfadeSub.text = getString(R.string.crossfade_active_subtitle_fmt, sec)
                if (!homeUi.switchSoundCrossfade.isChecked) {
                    isSyncingSettingsUi = true
                    homeUi.switchSoundCrossfade.setChecked(checked = true, animate = true)
                    isSyncingSettingsUi = false
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastSettingsCrossfadeDispatchMs >= 40L) {
                    lastSettingsCrossfadeDispatchMs = now
                    viewModel.setCrossfadeSeconds(sec, autoEnable = true)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isDraggingSettingsCrossfade = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isDraggingSettingsCrossfade = false
                val sec = ((seekBar?.progress ?: 5) + 1).coerceIn(1, 20)
                viewModel.setCrossfadeSeconds(sec, autoEnable = true)
            }
        })
        homeUi.rowSoundPreload.setOnClickListener {
            homeUi.switchSoundPreload.performClick()
        }
        homeUi.switchSoundPreload.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingSettingsUi) return@setOnCheckedChangeListener
            viewModel.setPreloadOnlineEnabled(isChecked)
        }
        homeUi.chipGroupSoundQuality.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingSettingsUi) return@setOnCheckedStateChangeListener
            val tier = when (checkedIds.firstOrNull()) {
                R.id.chipQualityLow -> AudioQualityTier.LOW
                R.id.chipQualityStandard -> AudioQualityTier.STANDARD
                else -> AudioQualityTier.HIGH
            }
            viewModel.setStreamingQuality(tier)
        }

        // Sub-Screen 1: Búsqueda controls
        searchUi.btnSearchBack.setOnClickListener { closeSubScreen() }
        searchUi.btnSearchClear.setOnClickListener {
            searchUi.etInlineSearchQuery.setText("")
            viewModel.cancelActiveSearch()
            viewModel.onSearchQueryChanged("")
            syncSearchPanelsVisibility()
        }
        searchUi.btnClearRecentSearches.setOnClickListener { viewModel.clearRecentSearches() }
        searchUi.chipTrendRock.setOnClickListener { triggerSearchQuery("Rock") }
        searchUi.chipTrendPop.setOnClickListener { triggerSearchQuery("Pop") }
        searchUi.chipTrendEdm.setOnClickListener { triggerSearchQuery("EDM") }
        searchUi.chipTrendLofi.setOnClickListener { triggerSearchQuery("Lo-Fi") }
        searchUi.chipTrendGaming.setOnClickListener { triggerSearchQuery("Gaming") }
        searchUi.chipTrendAnime.setOnClickListener { triggerSearchQuery("Anime") }

        searchUi.etInlineSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                viewModel.onSearchQueryChanged(s?.toString().orEmpty())
                syncSearchPanelsVisibility()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        searchUi.etInlineSearchQuery.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val query = v.text?.toString().orEmpty()
                viewModel.submitSearchImmediate(query)
                hideKeyboard(v)
                syncSearchPanelsVisibility()
                true
            } else {
                false
            }
        }
        searchUi.chipGroupSearchFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val filter = when (checkedIds.firstOrNull()) {
                R.id.chipSearchSongs -> RemoteSearchFilter.SONGS
                R.id.chipSearchAlbums -> RemoteSearchFilter.ALBUMS
                R.id.chipSearchArtists -> RemoteSearchFilter.ARTISTS
                R.id.chipSearchPlaylists -> RemoteSearchFilter.PLAYLISTS
                else -> RemoteSearchFilter.ALL
            }
            viewModel.setSearchFilter(filter)
        }
        searchUi.btnSourceOpenCatalog.setOnClickListener {
            viewModel.setSearchSourceMode(com.example.data.model.SearchSourceMode.OPEN_CATALOG)
        }
        searchUi.btnSourceYoutube.setOnClickListener {
            viewModel.setSearchSourceMode(com.example.data.model.SearchSourceMode.YOUTUBE)
        }
        searchUi.btnSourceAudius.setOnClickListener {
            viewModel.setSearchSourceMode(com.example.data.model.SearchSourceMode.AUDIUS)
        }

        // Sub-Screen: Perfil de Artista controls
        artistProfileUi.btnArtistProfileBack.setOnClickListener { closeSubScreen() }
        artistProfileUi.btnArtistPlay.setOnClickListener {
            viewModel.playArtistProfileAt(startIndex = 0, shuffle = false)
        }
        artistProfileUi.btnArtistShuffle.setOnClickListener {
            viewModel.playArtistProfileAt(startIndex = 0, shuffle = true)
        }
        artistProfileUi.btnArtistShowAllSongs.setOnClickListener {
            viewModel.toggleShowAllArtistSongs()
        }

        searchUi.btnInlineSearchRetry.setOnClickListener { viewModel.retrySearch() }
        searchUi.btnInlineSearchLoadMore.setOnClickListener { viewModel.loadNextSearchPage() }

        // Sub-Screen 2: Listas de reproducción controls
        playlistsUi.btnPlaylistsBack.setOnClickListener { closeSubScreen() }
        playlistsUi.cardCreatePlaylist.setOnClickListener {
            showCreateOrEditPlaylistSheet(existingPlaylistId = null)
        }

        // Sub-Screen 3: Apariencia controls
        appearanceUi.btnAppearanceBack.setOnClickListener { closeSubScreen() }
        appearanceUi.cardThemeLight.setOnClickListener { viewModel.setThemeMode(VeyraThemeMode.LIGHT) }
        appearanceUi.cardThemeDark.setOnClickListener { viewModel.setThemeMode(VeyraThemeMode.DARK) }
        appearanceUi.cardThemeAuto.setOnClickListener { viewModel.setThemeMode(VeyraThemeMode.AUTO) }

        val swatchButtons = listOf(
            appearanceUi.btnSwatch0,
            appearanceUi.btnSwatch1,
            appearanceUi.btnSwatch2,
            appearanceUi.btnSwatch3,
            appearanceUi.btnSwatch4,
            appearanceUi.btnSwatch5,
            appearanceUi.btnSwatch6,
            appearanceUi.btnSwatch7
        )
        swatchButtons.forEachIndexed { idx, view ->
            val accent = VeyraAccent.entries.getOrNull(idx) ?: return@forEachIndexed
            view.setOnClickListener { viewModel.setAccent(accent) }
        }

        appearanceUi.rowDynamicBg.setOnClickListener { appearanceUi.switchDynamicBg.toggle() }
        appearanceUi.switchDynamicBg.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSettingsUi) viewModel.setDynamicBackground(isChecked)
        }
        appearanceUi.rowReduceAnimations.setOnClickListener { appearanceUi.switchReduceAnimations.toggle() }
        appearanceUi.switchReduceAnimations.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSettingsUi) viewModel.setReduceAnimations(isChecked)
        }
        appearanceUi.rowSyncLyrics.setOnClickListener { appearanceUi.switchSyncLyrics.toggle() }
        appearanceUi.switchSyncLyrics.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSettingsUi) viewModel.setSyncLyricsEnabled(isChecked)
        }
        appearanceUi.cardPreviewPlayerStyle1.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_ONE_IMMERSIVE)
        }
        appearanceUi.cardPreviewPlayerStyle2.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_TWO_MODULAR)
        }
        appearanceUi.cardPreviewPlayerStyle3.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_THREE_CAPSULE)
        }
        appearanceUi.cardPreviewPlayerStyle4.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_FOUR_TECHNICAL)
        }
        appearanceUi.cardPreviewPlayerStyle5.setOnClickListener {
            viewModel.setPlayerStyle(PlayerVisualStyle.STYLE_FIVE_HARMONIA)
        }
        appearanceUi.cardPreviewMiniClassic.setOnClickListener {
            viewModel.setMiniPlayerStyle(MiniPlayerVisualStyle.CLASSIC_BAR)
        }
        appearanceUi.cardPreviewMiniCapsule.setOnClickListener {
            viewModel.setMiniPlayerStyle(MiniPlayerVisualStyle.CAPSULE_TRANSPORT)
        }
        appearanceUi.cardMiniDynamicPalette.setOnClickListener {
            appearanceUi.switchMiniDynamicPalette.toggle()
        }
        appearanceUi.switchMiniDynamicPalette.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSettingsUi) viewModel.setMiniPlayerDynamicPalette(isChecked)
        }
        appearanceUi.cardPreviewNavClassic.setOnClickListener {
            viewModel.setNavBarStyle(NavBarVisualStyle.WIREFRAME_CLASSIC)
        }
        appearanceUi.cardPreviewNavFloatingPill.setOnClickListener {
            viewModel.setNavBarStyle(NavBarVisualStyle.FLOATING_PILL)
        }
        appearanceUi.cardPreviewArtAmbient.setOnClickListener {
            viewModel.setArtworkStyle(ArtworkDisplayStyle.PHOTO_AMBIENT)
        }
        appearanceUi.cardPreviewArt75Fade.setOnClickListener {
            viewModel.setArtworkStyle(ArtworkDisplayStyle.EXPANDED_75_FADE)
        }
        appearanceUi.rowSettingFullscreen.setOnClickListener { appearanceUi.switchFullscreenMode.toggle() }
        appearanceUi.switchFullscreenMode.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingSettingsUi) {
                viewModel.setDisplayMode(
                    if (isChecked) VeyraDisplayMode.FULLSCREEN else VeyraDisplayMode.NORMAL
                )
            }
        }
        appearanceUi.rowSettingProgressStyle.setOnClickListener { showProgressStyleMenu(it) }
        appearanceUi.cardAppearanceAmbientCustom.setOnClickListener {
            openSubScreen(WireframeSubScreen.AMBIENT_CUSTOMIZER)
        }

        // Sub-Screen 4: Notificaciones controls
        notificationsUi.btnNotificationsBack.setOnClickListener { closeSubScreen() }
        notificationsUi.btnClearNotifications.setOnClickListener { viewModel.clearNotifications() }

        // Collection Detail Overlay controls (Layer 1.5)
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

        // Full Player pull-down collapse & transport (Layer 2)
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
                    val homeRoot = homeUi.homeContainer
                    homeRoot.animate().cancel()
                    val homeScale = 0.96f + 0.04f * progress
                    homeRoot.scaleX = homeScale
                    homeRoot.scaleY = homeScale
                    homeRoot.alpha = 0.45f + 0.55f * progress
                }

                override fun onPullReleased(offsetY: Float, velocityY: Float) {
                    val overlay = binding.fullPlayerOverlay
                    val homeRoot = homeUi.homeContainer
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
                        val animDur = if (viewModel.uiState.value.theme.reduceAnimations) 60L else 220L
                        isPlayerTransitionAnimating = true
                        overlay.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        homeRoot.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        homeRoot.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(animDur)
                            .setInterpolator(fluidMotionInterpolator)
                            .start()
                        overlay.animate()
                            .translationY(heightPx)
                            .alpha(0f)
                            .scaleX(0.93f)
                            .scaleY(0.93f)
                            .setDuration(animDur)
                            .setInterpolator(fluidMotionInterpolator)
                            .withEndAction {
                                renderedExpandedState = false
                                overlay.visibility = View.GONE
                                overlay.translationY = 0f
                                overlay.scaleX = 1f
                                overlay.scaleY = 1f
                                overlay.alpha = 1f
                                viewModel.collapsePlayer()
                                finishPlayerTransition()
                            }
                            .start()
                    } else {
                        homeRoot.animate()
                            .scaleX(0.96f)
                            .scaleY(0.96f)
                            .alpha(0.45f)
                            .setDuration(200L)
                            .setInterpolator(fluidMotionInterpolator)
                            .start()
                        overlay.animate()
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(200L)
                            .setInterpolator(fluidMotionInterpolator)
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
            onOverlayVisibilityChanged = { updateBackCallbackState() },
            onOpenSongInfo = { showSongInfoSheet() },
            onOpenArtistProfile = { track -> openArtistProfileFromPlayer(track) }
        )
        style2Controller.setArtworkDisplayStyle(viewModel.uiState.value.theme.artworkStyle)
        style2Controller.applyAmbientPalette(currentAmbientPalette)

        style3Controller = PlayerStyle3Controller(
            binding = binding.playerStyleThreeInclude,
            onCollapsePlayer = { viewModel.collapsePlayer() },
            pullDownListener = style2PullDownListener,
            onTogglePlayPause = { viewModel.togglePlayPause() },
            onSkipPrevious = { viewModel.skipPrevious() },
            onSkipNext = { viewModel.skipNext() },
            onSeekTo = { posMs -> viewModel.seekTo(posMs) },
            onToggleShuffle = { viewModel.toggleShuffle() },
            onCycleRepeat = { viewModel.cycleRepeatMode() },
            onToggleFavorite = { viewModel.toggleFavoriteCurrentTrack() },
            onPlayQueueIndex = { index -> viewModel.playQueueTrackAt(index) },
            onMoveQueueUp = { index -> viewModel.moveQueueTrackUp(index) },
            onRemoveQueueAt = { index -> viewModel.removeQueueTrackAt(index) },
            onClearUpcomingQueue = { viewModel.clearUpcomingQueue() },
            onLoadLyrics = { viewModel.loadLyricsForCurrentTrack() },
            onOpenSleepTimer = { showSleepTimerDialog() },
            onCancelSleepTimer = { viewModel.setSleepTimerMinutes(null) },
            onOpenAudioEffects = { startEq -> showAudioEffectsSheet(startOnEqualizer = startEq) },
            onToggleDownloadTrack = { track -> viewModel.toggleDownloadOrRemoveTrack(track) },
            onAddToPlaylist = { track -> showAddTrackToPlaylistPickerDialog(track) },
            onStartSimilarWave = { viewModel.startSimilarWave() },
            onOverlayVisibilityChanged = { updateBackCallbackState() },
            onOpenSongInfo = { showSongInfoSheet() },
            onOpenArtistProfile = { track -> openArtistProfileFromPlayer(track) }
        )
        style3Controller.setArtworkDisplayStyle(viewModel.uiState.value.theme.artworkStyle)
        style3Controller.applyAmbientPalette(currentAmbientPalette)

        val style4PullDownListener = object : TopDragHandleLayout.OnPullDownListener {
            override fun onPullProgress(offsetY: Float) {
                style4MorphAnimator?.cancel()
                val overlay = binding.fullPlayerOverlay
                val density = resources.displayMetrics.density
                val heightPx = (overlay.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
                val dragRange = (heightPx * 0.56f).coerceAtLeast(240f * density)
                val progress = (offsetY / dragRange).coerceIn(0f, 1f)
                homeUi.homeContainer.animate().cancel()
                homeUi.homeContainer.scaleX = 1f
                homeUi.homeContainer.scaleY = 1f
                homeUi.homeContainer.alpha = 1f
                applyStyle4MorphProgress(progress)
            }

            override fun onPullReleased(offsetY: Float, velocityY: Float) {
                val overlay = binding.fullPlayerOverlay
                val density = resources.displayMetrics.density
                val heightPx = (overlay.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
                val shouldCollapse = PullDownGestureLogic.shouldCommitCollapse(
                    offsetY = offsetY,
                    velocityY = velocityY,
                    containerHeightPx = heightPx,
                    thresholdDp = 112f,
                    maxFraction = 0.20f,
                    velocityThreshold = 780f,
                    minVelocityDistanceDp = 24f,
                    density = density
                )
                animateStyle4MorphTo(
                    targetProgress = if (shouldCollapse) 1f else 0f,
                    durationMs = if (viewModel.uiState.value.theme.reduceAnimations) 50L else if (shouldCollapse) 235L else 200L,
                    onEnd = {
                        if (shouldCollapse) {
                            renderedExpandedState = false
                            overlay.visibility = View.GONE
                            overlay.alpha = 1f
                            resetStyle4MorphOutline()
                            viewModel.collapsePlayer()
                            finishPlayerTransition()
                        } else {
                            resetStyle4MorphOutline()
                        }
                    }
                )
            }
        }

        style4Controller = PlayerStyle4Controller(
            binding = binding.playerStyleFourInclude,
            pullDownListener = style4PullDownListener,
            onTogglePlayPause = { viewModel.togglePlayPause() },
            onSkipPrevious = { viewModel.skipPrevious() },
            onSkipNext = { viewModel.skipNext() },
            onSeekTo = { posMs -> viewModel.seekTo(posMs) },
            onToggleShuffle = { viewModel.toggleShuffle() },
            onCycleRepeat = { viewModel.cycleRepeatMode() },
            onToggleFavorite = { viewModel.toggleFavoriteCurrentTrack() },
            onAddToQueue = { track -> viewModel.addSearchTrackToQueue(track) },
            onPlayQueueIndex = { index -> viewModel.playQueueTrackAt(index) },
            onMoveQueueUp = { index -> viewModel.moveQueueTrackUp(index) },
            onRemoveQueueAt = { index -> viewModel.removeQueueTrackAt(index) },
            onClearUpcomingQueue = { viewModel.clearUpcomingQueue() },
            onLoadLyrics = { viewModel.loadLyricsForCurrentTrack() },
            onOpenSleepTimer = { showSleepTimerDialog() },
            onCancelSleepTimer = { viewModel.setSleepTimerMinutes(null) },
            onOpenAudioEffects = { startEq -> showAudioEffectsSheet(startOnEqualizer = startEq) },
            onToggleDownloadTrack = { track -> viewModel.toggleDownloadOrRemoveTrack(track) },
            onAddToPlaylist = { track -> showAddTrackToPlaylistPickerDialog(track) },
            onStartSimilarWave = { viewModel.startSimilarWave() },
            onOverlayVisibilityChanged = { updateBackCallbackState() },
            onOpenSongInfo = { showSongInfoSheet() },
            onOpenArtistProfile = { track -> openArtistProfileFromPlayer(track) }
        )
        style4Controller.applyArtworkPalette(currentCoverArtworkPalette)

        style5Controller = PlayerStyle5Controller(
            binding = binding.playerStyleFiveInclude,
            pullDownListener = style2PullDownListener,
            onTogglePlayPause = { viewModel.togglePlayPause() },
            onSkipPrevious = { viewModel.skipPrevious() },
            onSkipNext = { viewModel.skipNext() },
            onSeekTo = { posMs -> viewModel.seekTo(posMs) },
            onToggleShuffle = { viewModel.toggleShuffle() },
            onCycleRepeat = { viewModel.cycleRepeatMode() },
            onToggleFavorite = { viewModel.toggleFavoriteCurrentTrack() },
            onPlayQueueIndex = { index -> viewModel.playQueueTrackAt(index) },
            onMoveQueueUp = { index -> viewModel.moveQueueTrackUp(index) },
            onRemoveQueueAt = { index -> viewModel.removeQueueTrackAt(index) },
            onClearUpcomingQueue = { viewModel.clearUpcomingQueue() },
            onLoadLyrics = { viewModel.loadLyricsForCurrentTrack() },
            onOpenSleepTimer = { showSleepTimerDialog() },
            onOpenAudioEffects = { startEq -> showAudioEffectsSheet(startOnEqualizer = startEq) },
            onAddToPlaylist = { track -> showAddTrackToPlaylistPickerDialog(track) },
            onOpenSongInfo = { showSongInfoSheet() },
            onOpenArtistProfile = { track -> openArtistProfileFromPlayer(track) },
            onSetVisualizerEnabled = { enabled -> viewModel.setHarmoniaVisualizerEnabled(enabled) },
            onSetVisualizerStyle = { style -> viewModel.setHarmoniaVisualizerStyle(style) },
            onSetLyricsAutoScroll = { enabled -> viewModel.setHarmoniaLyricsAutoScroll(enabled) },
            onOverlayVisibilityChanged = { updateBackCallbackState() },
            onToggleDownloadTrack = { track -> viewModel.toggleDownloadOrRemoveTrack(track) }
        )
        style5Controller.applyArtworkPalette(currentCoverArtworkPalette)

        ambientModeController = AmbientModeController(
            binding = binding.ambientModeInclude,
            onTogglePlayPause = { viewModel.togglePlayPause() },
            onSkipPrevious = { viewModel.skipPrevious() },
            onSkipNext = { viewModel.skipNext() },
            onSeekTo = { posMs -> viewModel.seekTo(posMs) },
            onToggleFavorite = { viewModel.toggleFavoriteCurrentTrack() },
            onRequestLyrics = { viewModel.loadLyricsForCurrentTrack() },
            onExitAmbientMode = { exitAmbientMode() },
            onExecuteAction = ::executeAmbientAction,
            onAdjustVolumeSteps = ::adjustMediaVolumeBySteps,
            onSelectDspPreset = { preset -> viewModel.setDspPreset(preset) },
            onSetEqBandGains = { gains -> viewModel.setEqualizerBandGains(gains) },
            onSetBassStrength = { strength, autoEnable ->
                viewModel.setBassBoostStrength(strength, autoEnable = autoEnable)
            },
            onSetNormalizerEnabled = { enabled -> viewModel.setSmartNormalizationEnabled(enabled) },
            onResetEqualizer = { viewModel.resetEqualizer() },
            onSetCrossfadeEnabled = { enabled -> viewModel.setCrossfadeEnabled(enabled) },
            onSetCrossfadeSeconds = { seconds, autoEnable ->
                viewModel.setCrossfadeSeconds(seconds, autoEnable = autoEnable)
            }
        )
        ambientModeController.applyArtworkPalette(currentCoverArtworkPalette)
        ambientModeController.renderAudioEffects(
            sound = viewModel.soundPreferences.value,
            fx = viewModel.uiState.value.playback.audioEffectsState
        )

        ambientCustomizerController = AmbientCustomizerController(
            context = this,
            binding = ambientCustomUi,
            onBack = { closeSubScreen() },
            onUpdateConfig = { transform -> viewModel.updateAmbientCustomConfig(transform) },
            onUpdateElementPosition = { id, x, y -> viewModel.updateAmbientElementPosition(id, x, y) },
            onAddCustomGesture = { name, action, points ->
                viewModel.addAmbientCustomGesture(name, action, points)
            },
            onToggleCustomGesture = { id, enabled ->
                viewModel.toggleAmbientCustomGesture(id, enabled)
            },
            onDeleteCustomGesture = { id -> viewModel.deleteAmbientCustomGesture(id) },
            onResetDefaults = { viewModel.resetAmbientCustomConfig() },
            onTestAction = { action -> executeAmbientAction(action) }
        )
        val initialAmbientConfig = viewModel.ambientCustomConfig.value
        val initialAmbientBytes = viewModel.ambientConfigCacheBytes.value
        ambientModeController.applyCustomConfig(initialAmbientConfig)
        ambientCustomizerController.render(
            config = initialAmbientConfig,
            cacheBytes = initialAmbientBytes,
            palette = VeyraThemeResolver.resolve(this, viewModel.uiState.value.theme)
        )
        appearanceUi.tvAppearanceAmbientBadge.text =
            getString(R.string.ambient_custom_cache_fmt, initialAmbientBytes)

        binding.btnAmbientRotatePrompt.setOnClickListener {
            enterAmbientMode()
        }

        binding.carouselStyle1Artwork.setCornerRadiusDp(28f)
        binding.carouselStyle1Artwork.onSwipeTrackListener = { toNext ->
            if (toNext) viewModel.skipNext() else viewModel.skipPrevious()
        }
        binding.carouselStyle1Artwork.onDoubleTapListener = {
            if (viewModel.ambientCustomConfig.value.portraitDoubleTapEnter && !isLyricsVisible) {
                enterAmbientMode()
            }
        }

        ViewCompat.requestApplyInsets(binding.playerRoot)

        // Style 1 swipe-up for Song Info (strictly isolated from pull-down, seekbar, and scrolling lyrics)
        val style1Density = resources.displayMetrics.density
        val style1SeekExclusionPx = (18f * style1Density).toInt()
        binding.playerStyleOneContainer.setCanStartPullPredicate { _, _ -> false }
        binding.playerStyleOneContainer.setSwipeUpConfig(SwipeUpConfig())
        binding.playerStyleOneContainer.setCanStartSwipeUpPredicate { localX, localY ->
            !isLyricsVisible &&
                !binding.playerStyleOneContainer.isTouchInsideDescendant(
                    binding.remainingTimeProgressView,
                    localX,
                    localY,
                    style1SeekExclusionPx
                )
        }
        binding.playerStyleOneContainer.setOnSwipeUpListener(object : SwipeUpTouchController.OnSwipeUpListener {
            override fun onSwipeUpProgress(upwardOffsetY: Float) {
                binding.playerContentContainer.animate().cancel()
                binding.playerContentContainer.translationY = -(upwardOffsetY * 0.14f).coerceAtMost(24f * style1Density)
            }

            override fun onSwipeUpReleased(upwardOffsetY: Float, velocityY: Float) {
                binding.playerContentContainer.animate()
                    .translationY(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                if (SwipeUpGestureLogic.shouldCommitSwipeUp(
                        upwardDistancePx = upwardOffsetY,
                        velocityY = velocityY,
                        density = style1Density
                    )
                ) {
                    showSongInfoSheet()
                }
            }
        })

        binding.btnBottomQueue.setOnClickListener { showQueueBottomSheet() }
        binding.btnNextTrackPill.setOnClickListener { showQueueBottomSheet() }
        binding.ivCachedStatus.setOnClickListener {
            viewModel.uiState.value.currentTrack?.let(viewModel::toggleDownloadOrRemoveTrack)
        }
        binding.btnPlayerFavorite.setOnClickListener { viewModel.toggleFavoriteCurrentTrack() }
        binding.btnPlayerMore.setOnClickListener { showTrackOptionsSheet() }
        binding.btnLyricsToggle.setOnClickListener { setLyricsOverlayVisible(!isLyricsVisible) }
        binding.btnCloseLyrics.setOnClickListener { setLyricsOverlayVisible(false) }
        binding.btnAudioEffects.setOnClickListener { showAudioEffectsSheet() }
        binding.tvTrackArtist.setOnClickListener {
            viewModel.uiState.value.currentTrack?.let(::openArtistProfileFromPlayer)
        }
        binding.tvLyricsHeaderArtist.setOnClickListener {
            viewModel.uiState.value.currentTrack?.let(::openArtistProfileFromPlayer)
        }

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

    private fun selectHomeTab(index: Int, animate: Boolean = true) {
        val clamped = index.coerceIn(0, 3)
        if (clamped == 2 &&
            currentHomeTab == 2 &&
            activeSubScreen == WireframeSubScreen.NONE &&
            activeLibraryCategory != null
        ) {
            closeLibraryCategory()
            return
        }
        currentHomeTab = clamped
        if (activeSubScreen == WireframeSubScreen.ARTIST_PROFILE) {
            viewModel.closeArtistProfile()
        }
        artistReturnSubScreen = WireframeSubScreen.NONE
        activeSubScreen = WireframeSubScreen.NONE
        hideKeyboard(searchUi.etInlineSearchQuery)

        syncScreenVisibility(animate = animate && !viewModel.uiState.value.theme.reduceAnimations)
        updateBottomNavTabsVisual(VeyraThemeResolver.resolve(this, viewModel.uiState.value.theme))
        syncMiniPlayerAndDockVisibility(viewModel.uiState.value)
        updateBackCallbackState()

        if (clamped == 2) {
            renderLibraryTab(
                state = viewModel.uiState.value,
                playlists = viewModel.userPlaylists.value,
                forceRefresh = true
            )
        } else if (clamped == 3) {
            updateCacheUsageLabel()
        }
    }

    private fun openArtistProfileFromPlayer(track: Track) {
        val cleanArtist = ArtistSearchMatcher.cleanArtistDisplayName(track.artist)
        val normArtist = ArtistSearchMatcher.normalize(cleanArtist)
        if (cleanArtist.isBlank() ||
            normArtist in setOf("unknown artist", "artista desconocido", "vixy")
        ) {
            return
        }
        if (::style2Controller.isInitialized) {
            style2Controller.resetSubModes()
        }
        if (::style3Controller.isInitialized) {
            style3Controller.resetSubModes()
        }
        if (::style4Controller.isInitialized) {
            style4Controller.resetSubModes()
        }
        if (::style5Controller.isInitialized) {
            style5Controller.resetSubModes()
        }
        if (isAmbientModeActive) {
            exitAmbientMode()
        }
        if (isLyricsVisible) {
            setLyricsOverlayVisible(false)
        }
        viewModel.collapsePlayer()
        openArtistProfileScreen(
            artistName = cleanArtist,
            browseId = null,
            artworkUri = track.artworkUri
        )
    }

    private fun openArtistProfileScreen(
        artistName: String,
        browseId: String? = null,
        artworkUri: String? = null
    ) {
        if (activeSubScreen != WireframeSubScreen.ARTIST_PROFILE) {
            artistReturnSubScreen = activeSubScreen
        }
        hideKeyboard(searchUi.etInlineSearchQuery)
        viewModel.openArtistProfile(
            artistName = artistName,
            browseId = browseId,
            initialArtworkUri = artworkUri
        )
        openSubScreen(WireframeSubScreen.ARTIST_PROFILE)
    }

    private fun openSubScreen(screen: WireframeSubScreen, focusSearch: Boolean = false) {
        activeSubScreen = screen
        syncScreenVisibility(animate = !viewModel.uiState.value.theme.reduceAnimations)
        syncMiniPlayerAndDockVisibility(viewModel.uiState.value)
        updateBackCallbackState()

        when (screen) {
            WireframeSubScreen.SEARCH -> {
                syncSearchPanelsVisibility()
                if (focusSearch) {
                    searchUi.etInlineSearchQuery.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(searchUi.etInlineSearchQuery, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            WireframeSubScreen.PLAYLISTS -> {
                rebuildPlaylistRows(viewModel.uiState.value.allTracks, viewModel.userPlaylists.value)
            }
            WireframeSubScreen.APPEARANCE -> {
                val state = viewModel.uiState.value
                val palette = VeyraThemeResolver.resolve(this, state.theme)
                syncSettingsAppearanceCards(state, palette)
            }
            WireframeSubScreen.AMBIENT_CUSTOMIZER -> {
                val palette = VeyraThemeResolver.resolve(this, viewModel.uiState.value.theme)
                if (::ambientCustomizerController.isInitialized) {
                    ambientCustomizerController.render(
                        config = viewModel.ambientCustomConfig.value,
                        cacheBytes = viewModel.ambientConfigCacheBytes.value,
                        palette = palette
                    )
                }
            }
            WireframeSubScreen.ARTIST_PROFILE -> {
                artistProfileUi.artistProfileScrollRoot.scrollTo(0, 0)
            }
            WireframeSubScreen.NOTIFICATIONS -> Unit
            WireframeSubScreen.NONE -> Unit
        }
    }

    private fun closeSubScreen() {
        hideKeyboard(searchUi.etInlineSearchQuery)
        if (activeSubScreen == WireframeSubScreen.AMBIENT_CUSTOMIZER) {
            openSubScreen(WireframeSubScreen.APPEARANCE, focusSearch = false)
            return
        }
        if (activeSubScreen == WireframeSubScreen.ARTIST_PROFILE) {
            viewModel.closeArtistProfile()
            val returnTarget = artistReturnSubScreen
            artistReturnSubScreen = WireframeSubScreen.NONE
            if (returnTarget != WireframeSubScreen.NONE && returnTarget != WireframeSubScreen.ARTIST_PROFILE) {
                openSubScreen(returnTarget, focusSearch = false)
                return
            }
        }
        activeSubScreen = WireframeSubScreen.NONE
        syncScreenVisibility(animate = !viewModel.uiState.value.theme.reduceAnimations)
        syncMiniPlayerAndDockVisibility(viewModel.uiState.value)
        updateBackCallbackState()
    }

    private fun syncScreenVisibility(animate: Boolean) {
        val tabViews = listOf(
            homeUi.homeScrollView,
            homeUi.exploreScrollView,
            homeUi.libraryViewContainer,
            homeUi.settingsViewContainer
        )
        val subViews = mapOf(
            WireframeSubScreen.SEARCH to searchUi.root,
            WireframeSubScreen.PLAYLISTS to playlistsUi.root,
            WireframeSubScreen.APPEARANCE to appearanceUi.root,
            WireframeSubScreen.AMBIENT_CUSTOMIZER to ambientCustomUi.root,
            WireframeSubScreen.NOTIFICATIONS to notificationsUi.root,
            WireframeSubScreen.ARTIST_PROFILE to artistProfileUi.root
        )

        val targetView: View = if (activeSubScreen != WireframeSubScreen.NONE) {
            subViews[activeSubScreen] ?: homeUi.homeScrollView
        } else {
            tabViews[currentHomeTab]
        }

        val allViews = tabViews + subViews.values
        allViews.forEach { view ->
            view.animate().cancel()
            if (view === targetView) {
                if (view.visibility != View.VISIBLE) {
                    view.visibility = View.VISIBLE
                    if (animate) {
                        view.alpha = 0f
                        view.translationY = 10f * resources.displayMetrics.density
                        view.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(200L)
                            .setInterpolator(fluidMotionInterpolator)
                            .start()
                    } else {
                        view.alpha = 1f
                        view.translationY = 0f
                    }
                } else {
                    view.alpha = 1f
                    view.translationY = 0f
                }
            } else {
                view.visibility = View.GONE
                view.alpha = 1f
                view.translationY = 0f
            }
        }
    }

    private fun syncMiniPlayerAndDockVisibility(state: PlayerUiState) {
        val showNav = activeSubScreen == WireframeSubScreen.NONE ||
            activeSubScreen == WireframeSubScreen.ARTIST_PROFILE

        val subScreenAllowsMini = when (activeSubScreen) {
            WireframeSubScreen.NONE,
            WireframeSubScreen.SEARCH,
            WireframeSubScreen.PLAYLISTS,
            WireframeSubScreen.NOTIFICATIONS,
            WireframeSubScreen.ARTIST_PROFILE -> true
            WireframeSubScreen.APPEARANCE,
            WireframeSubScreen.AMBIENT_CUSTOMIZER -> false
        }
        val showMini = state.currentTrack != null && subScreenAllowsMini
        val palette = lastAppliedThemePalette ?: VeyraThemeResolver.resolve(this, state.theme)
        if (::miniPlayerController.isInitialized) {
            miniPlayerController.updateState(
                style = state.theme.miniPlayerStyle,
                dynamicPalette = state.theme.miniPlayerDynamicPalette,
                isPlaying = state.playback.isPlaying,
                isVisible = showMini && !state.isPlayerExpanded,
                reduceAnimations = state.theme.reduceAnimations,
                palette = palette
            )
        }
        if (::navDockController.isInitialized) {
            navDockController.updateState(
                style = state.theme.navBarStyle,
                tabIndex = currentHomeTab,
                isNavVisible = showNav,
                isMiniVisible = showMini,
                isPlayerExpanded = state.isPlayerExpanded,
                reduceAnimations = state.theme.reduceAnimations,
                palette = palette
            )
        } else {
            homeUi.bottomNavDivider.visibility = if (showNav) View.VISIBLE else View.GONE
            homeUi.bottomNavWireframe.visibility = if (showNav) View.VISIBLE else View.GONE
            homeUi.miniPlayerBar.visibility = if (showMini) View.VISIBLE else View.GONE
        }
        syncBottomDockOverlayMetrics()
    }

    private var lastSyncedDockHeight = -1

    private fun setupBottomDockOverlayInsets() {
        val scrollTargets = listOf(
            homeUi.homeScrollView,
            homeUi.exploreScrollView,
            homeUi.rvLibraryCategories,
            homeUi.rvLibraryTracks,
            homeUi.rvLibraryGroups,
            homeUi.rvLibraryPlaylists,
            homeUi.settingsViewContainer,
            searchUi.searchDiscoveryPanel,
            searchUi.rvInlineSearchResults,
            playlistsUi.rvPlaylistRows,
            notificationsUi.rvNotifications
        )
        scrollTargets.forEach { target ->
            target.setTag(target.id, target.paddingBottom)
        }
        homeUi.homeBottomDock.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncBottomDockOverlayMetrics()
        }
        homeUi.homeBottomDock.post {
            syncBottomDockOverlayMetrics()
        }
    }

    private fun syncBottomDockOverlayMetrics() {
        val dockHeight = if (homeUi.homeBottomDock.visibility == View.VISIBLE) {
            homeUi.homeBottomDock.height.coerceAtLeast(0)
        } else {
            0
        }
        val extraScrimPx = (24f * resources.displayMetrics.density).toInt()
        val scrimVisible = dockHeight > 0
        homeUi.bottomDockScrim.visibility = if (scrimVisible) View.VISIBLE else View.GONE
        if (scrimVisible) {
            val targetScrimHeight = dockHeight + extraScrimPx
            if (homeUi.bottomDockScrim.layoutParams.height != targetScrimHeight) {
                homeUi.bottomDockScrim.updateLayoutParams {
                    height = targetScrimHeight
                }
            }
        }
        if (lastSyncedDockHeight == dockHeight) return
        lastSyncedDockHeight = dockHeight

        val scrollTargets = listOf(
            homeUi.homeScrollView,
            homeUi.exploreScrollView,
            homeUi.rvLibraryCategories,
            homeUi.rvLibraryTracks,
            homeUi.rvLibraryGroups,
            homeUi.rvLibraryPlaylists,
            homeUi.settingsViewContainer,
            searchUi.searchDiscoveryPanel,
            searchUi.rvInlineSearchResults,
            playlistsUi.rvPlaylistRows,
            notificationsUi.rvNotifications
        )
        scrollTargets.forEach { target ->
            val baseBottom = (target.getTag(target.id) as? Int) ?: target.paddingBottom
            val desiredBottom = baseBottom + dockHeight
            if (target.paddingBottom != desiredBottom) {
                target.updatePadding(bottom = desiredBottom)
            }
        }
    }

    private fun triggerSearchQuery(query: String) {
        searchUi.etInlineSearchQuery.setText(query)
        searchUi.etInlineSearchQuery.setSelection(query.length)
        viewModel.submitSearchImmediate(query)
        hideKeyboard(searchUi.etInlineSearchQuery)
        syncSearchPanelsVisibility()
    }

    private fun syncSearchPanelsVisibility() {
        val queryBlank = searchUi.etInlineSearchQuery.text.toString().isBlank()
        val isIdle = viewModel.searchState.value is RemoteLoadState.Idle
        val showDiscovery = queryBlank && isIdle
        searchUi.searchDiscoveryPanel.visibility = if (showDiscovery) View.VISIBLE else View.GONE
        searchUi.searchResultsPanel.visibility = if (showDiscovery) View.GONE else View.VISIBLE
        searchUi.btnSearchClear.visibility = if (queryBlank) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard(view: View) {
        view.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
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
                        val uiState = viewModel.uiState.value
                        rebuildPlaylistRows(uiState.allTracks, playlists)
                        renderLibraryTab(uiState, playlists, forceRefresh = true)
                    }
                }
                launch {
                    viewModel.notifications.collect { items ->
                        notificationsAdapter.submitList(items)
                        notificationsUi.tvNotificationsEmpty.visibility =
                            if (items.isEmpty()) View.VISIBLE else View.GONE
                        notificationsUi.rvNotifications.visibility =
                            if (items.isEmpty()) View.GONE else View.VISIBLE
                        homeUi.viewHomeNotifDot.visibility =
                            if (items.isEmpty()) View.GONE else View.VISIBLE
                        if (items.isEmpty()) {
                            homeUi.tvSettingsNotifCount.visibility = View.GONE
                        } else {
                            homeUi.tvSettingsNotifCount.visibility = View.VISIBLE
                            homeUi.tvSettingsNotifCount.text = items.size.toString()
                        }
                    }
                }
                launch {
                    viewModel.recentSearches.collect { queries ->
                        recentSearchesAdapter.submitList(queries)
                        searchUi.tvRecentSearchesEmpty.visibility =
                            if (queries.isEmpty()) View.VISIBLE else View.GONE
                        searchUi.rvRecentSearches.visibility =
                            if (queries.isEmpty()) View.GONE else View.VISIBLE
                        searchUi.btnClearRecentSearches.visibility =
                            if (queries.isEmpty()) View.INVISIBLE else View.VISIBLE
                    }
                }
                launch {
                    viewModel.recommendationsState.collect { recState ->
                        renderRecommendations(recState)
                    }
                }
                launch {
                    viewModel.audiusRecommendedPlaylists.collect { playlists ->
                        homeUi.homeAudiusPlaylistsSection.visibility =
                            if (playlists.isEmpty()) View.GONE else View.VISIBLE
                        audiusPlaylistsAdapter.submitList(playlists)
                    }
                }
                launch {
                    viewModel.homeRecommendedSongs.collect { tracks ->
                        currentHomeRecommendedSongs = tracks
                        homeUi.homeRecommendedSongsSection.visibility =
                            if (tracks.isEmpty()) View.GONE else View.VISIBLE
                        homeRecommendedSongsAdapter.submitList(tracks)
                    }
                }
                launch {
                    viewModel.yearMixesAndHits.collect { mixes ->
                        homeUi.homeYearMixesSection.visibility =
                            if (mixes.isEmpty()) View.GONE else View.VISIBLE
                        yearMixesAdapter.submitList(mixes)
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
                    viewModel.artistProfile.collect { profile ->
                        renderArtistProfile(profile)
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
                        val currentState = viewModel.uiState.value
                        val resolvedPalette = VeyraThemeResolver.resolve(this@PlayerActivity, currentState.theme)
                        val progressMap = viewModel.downloadProgress.value
                        renderStyle1DownloadButton(currentState.currentTrack, resolvedPalette.accent)
                        activeTrackOptionsSheetUpdater?.invoke()
                        if (::style2Controller.isInitialized) {
                            style2Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                sleepTimerMinutes = viewModel.sleepTimerMinutes.value,
                                downloadProgress = progressMap
                            )
                        }
                        if (::style3Controller.isInitialized) {
                            style3Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                sleepTimerSeconds = viewModel.sleepTimerRemainingSeconds.value,
                                downloadProgress = progressMap
                            )
                        }
                        if (::style4Controller.isInitialized) {
                            style4Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                sleepTimerSeconds = viewModel.sleepTimerRemainingSeconds.value,
                                downloadProgress = progressMap
                            )
                        }
                        if (::style5Controller.isInitialized) {
                            style5Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                downloadProgress = progressMap
                            )
                        }
                    }
                }
                launch {
                    viewModel.downloadingTracks.collect {
                        val uiState = viewModel.uiState.value
                        renderLibraryTab(uiState, viewModel.userPlaylists.value, forceRefresh = true)
                    }
                }
                launch {
                    viewModel.downloadProgress.collect { progressMap ->
                        libraryAdapter.updateDownloadProgress(progressMap)
                        queueAdapter?.updateDownloadProgress(progressMap)
                        val currentState = viewModel.uiState.value
                        val resolvedPalette = VeyraThemeResolver.resolve(this@PlayerActivity, currentState.theme)
                        val ids = viewModel.downloadingTrackIds.value
                        renderStyle1DownloadButton(currentState.currentTrack, resolvedPalette.accent)
                        activeTrackOptionsSheetUpdater?.invoke()
                        if (::style2Controller.isInitialized) {
                            style2Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                sleepTimerMinutes = viewModel.sleepTimerMinutes.value,
                                downloadProgress = progressMap
                            )
                        }
                        if (::style3Controller.isInitialized) {
                            style3Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                sleepTimerSeconds = viewModel.sleepTimerRemainingSeconds.value,
                                downloadProgress = progressMap
                            )
                        }
                        if (::style4Controller.isInitialized) {
                            style4Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                sleepTimerSeconds = viewModel.sleepTimerRemainingSeconds.value,
                                downloadProgress = progressMap
                            )
                        }
                        if (::style5Controller.isInitialized) {
                            style5Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = ids,
                                downloadProgress = progressMap
                            )
                        }
                    }
                }
                launch {
                    viewModel.sleepTimerRemainingSeconds.collect { remainingSec ->
                        val currentState = viewModel.uiState.value
                        val resolvedPalette = VeyraThemeResolver.resolve(this@PlayerActivity, currentState.theme)
                        if (::style3Controller.isInitialized) {
                            style3Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = viewModel.downloadingTrackIds.value,
                                sleepTimerSeconds = remainingSec
                            )
                        }
                        if (::style4Controller.isInitialized) {
                            style4Controller.render(
                                state = currentState,
                                palette = resolvedPalette,
                                downloadingIds = viewModel.downloadingTrackIds.value,
                                sleepTimerSeconds = remainingSec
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
                    viewModel.soundPreferences.collect { sound ->
                        val uiState = viewModel.uiState.value
                        val reduceAnim = uiState.theme.reduceAnimations
                        val fx = uiState.playback.audioEffectsState
                        renderAudioEffectsSettingsUi(sound, fx, reduceAnim)
                        val qualityChipId = when (sound.streamingQuality) {
                            AudioQualityTier.LOW -> R.id.chipQualityLow
                            AudioQualityTier.STANDARD -> R.id.chipQualityStandard
                            AudioQualityTier.HIGH -> R.id.chipQualityHigh
                        }
                        isSyncingSettingsUi = true
                        if (homeUi.chipGroupSoundQuality.checkedChipId != qualityChipId) {
                            homeUi.chipGroupSoundQuality.check(qualityChipId)
                        }
                        homeUi.tvSoundQualitySub.text = qualitySubtitleFor(sound.streamingQuality)
                        isSyncingSettingsUi = false
                        activeAudioEffectsSheetUpdater?.invoke()
                        if (::ambientModeController.isInitialized) {
                            ambientModeController.renderAudioEffects(sound, fx)
                        }
                    }
                }
                launch {
                    viewModel.uiState
                        .map { it.playback.audioEffectsState }
                        .distinctUntilChanged()
                        .collect { fx ->
                            val currentSound = viewModel.soundPreferences.value
                            renderAudioEffectsSettingsUi(
                                sound = currentSound,
                                fx = fx,
                                reduceAnim = viewModel.uiState.value.theme.reduceAnimations
                            )
                            activeAudioEffectsSheetUpdater?.invoke()
                            if (::ambientModeController.isInitialized) {
                                ambientModeController.renderAudioEffects(currentSound, fx)
                            }
                        }
                }
                launch {
                    viewModel.searchSourceMode.collect { mode ->
                        val palette = VeyraThemeResolver.resolve(this@PlayerActivity, viewModel.uiState.value.theme)
                        renderSearchSourceSelector(mode, palette)
                    }
                }
                launch {
                    viewModel.events.collect { message ->
                        Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
                    }
                }
                launch {
                    combine(
                        viewModel.ambientCustomConfig,
                        viewModel.ambientConfigCacheBytes
                    ) { cfg, bytes -> cfg to bytes }.collect { (cfg, bytes) ->
                        if (::ambientModeController.isInitialized) {
                            ambientModeController.applyCustomConfig(cfg)
                        }
                        val palette = lastAppliedThemePalette
                            ?: VeyraThemeResolver.resolve(this@PlayerActivity, viewModel.uiState.value.theme)
                        if (::ambientCustomizerController.isInitialized) {
                            ambientCustomizerController.render(cfg, bytes, palette)
                        }
                        appearanceUi.tvAppearanceAmbientBadge.text =
                            getString(R.string.ambient_custom_cache_fmt, bytes)
                        updateAmbientPromptVisibility()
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
        val style3Open = state.isPlayerExpanded &&
            state.theme.playerStyle == PlayerVisualStyle.STYLE_THREE_CAPSULE &&
            ::style3Controller.isInitialized &&
            style3Controller.isOverlayOpen()
        val style4Open = state.isPlayerExpanded &&
            state.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL &&
            ::style4Controller.isInitialized &&
            style4Controller.isOverlayOpen()
        val style5Open = state.isPlayerExpanded &&
            state.theme.playerStyle == PlayerVisualStyle.STYLE_FIVE_HARMONIA &&
            ::style5Controller.isInitialized &&
            style5Controller.isOverlayOpen()
        collapseBackCallback.isEnabled = isAmbientModeActive ||
            style2Open ||
            style3Open ||
            style4Open ||
            style5Open ||
            isLyricsVisible ||
            state.isPlayerExpanded ||
            viewModel.collectionDetail.value != null ||
            activeSubScreen != WireframeSubScreen.NONE ||
            (currentHomeTab == 2 && activeLibraryCategory != null) ||
            currentHomeTab != 0
    }

    private fun renderState(state: PlayerUiState) {
        val palette = VeyraThemeResolver.resolve(this, state.theme)

        if (lastAppliedThemePalette != palette) {
            lastAppliedThemePalette = palette
            applyWireframeThemePalette(palette)
        }
        if (lastAppliedProgressStyle != state.theme.progressStyle) {
            lastAppliedProgressStyle = state.theme.progressStyle
            binding.remainingTimeProgressView.setVisualStyle(state.theme.progressStyle)
        }
        collectionTracksAdapter.updateSelection(state.currentTrack?.id, palette.accent)
        artistTopTracksAdapter.updatePlayingTrack(state.currentTrack?.id)

        syncSettingsAppearanceCards(state, palette)
        applyDisplayMode(state.theme.displayMode)
        applyArtworkDisplayStyle(state.theme.artworkStyle)
        applyPlayerVisualStyle(state.theme.playerStyle)
        applyDynamicBackgroundSetting(state.theme.dynamicBackground, palette)
        if (homeUi.miniPlayerBar.visibility == View.VISIBLE && homeUi.miniPlayerBar.top > 0) {
            lastMiniPlayerTopY = homeUi.miniPlayerBar.top.toFloat()
            captureMiniPlayerTargetRects()
        }

        applyPlayerExpansionState(state.isPlayerExpanded, reduceAnimations = state.theme.reduceAnimations)
        val deferHeavy = isPlayerTransitionAnimating
        if (deferHeavy) {
            hasDeferredRenderAfterTransition = true
        }

        if (!deferHeavy) {
            renderLibraryTab(state, viewModel.userPlaylists.value)
        }
        syncMiniPlayerAndDockVisibility(state)

        // Local audio permission banner strictly inside Biblioteca
        homeUi.libraryPermissionBanner.visibility =
            if (state.hasAudioPermission) View.GONE else View.VISIBLE

        val currentDownloadProgress = viewModel.downloadProgress.value
        val currentDownloadingIds = viewModel.downloadingTrackIds.value
        if (::style2Controller.isInitialized) {
            style2Controller.render(
                state = state,
                palette = palette,
                downloadingIds = currentDownloadingIds,
                sleepTimerMinutes = viewModel.sleepTimerMinutes.value,
                deferHeavyWork = deferHeavy,
                downloadProgress = currentDownloadProgress
            )
        }
        if (::style3Controller.isInitialized) {
            style3Controller.render(
                state = state,
                palette = palette,
                downloadingIds = currentDownloadingIds,
                sleepTimerSeconds = viewModel.sleepTimerRemainingSeconds.value,
                deferHeavyWork = deferHeavy,
                downloadProgress = currentDownloadProgress
            )
        }
        if (::style4Controller.isInitialized) {
            style4Controller.render(
                state = state,
                palette = palette,
                downloadingIds = currentDownloadingIds,
                sleepTimerSeconds = viewModel.sleepTimerRemainingSeconds.value,
                deferHeavyWork = deferHeavy,
                downloadProgress = currentDownloadProgress
            )
        }
        if (::style5Controller.isInitialized) {
            style5Controller.render(
                state = state,
                palette = palette,
                deferHeavyWork = deferHeavy,
                downloadingIds = currentDownloadingIds,
                downloadProgress = currentDownloadProgress
            )
        }
        if (::ambientModeController.isInitialized) {
            ambientModeController.render(
                state = state,
                palette = palette,
                isAmbientVisible = isAmbientModeActive
            )
        }
        updateAmbientPromptVisibility()

        // Morphing Loader state (Full Player)
        val loading = state.showMorphingLoader
        binding.loaderBadgeOverlay.visibility = if (loading) View.VISIBLE else View.GONE
        binding.morphingLoaderView.setLoading(loading)

        // Playback status label (Full Player)
        binding.tvPlaybackStatus.text = when {
            state.isResolvingStream -> getString(R.string.status_resolving)
            state.isScanningLibrary -> getString(R.string.status_scanning)
            state.playback.isBuffering -> getString(R.string.status_buffering)
            state.playback.isPlaying -> getString(R.string.status_playing)
            state.currentTrack != null -> getString(R.string.status_paused)
            else -> getString(R.string.status_idle)
        }

        // Inicio -> Recientes horizontal carousel (memoized; deferred during player transition)
        if (!deferHeavy && (
                lastRecentMostPlayed !== state.mostPlayedTracks ||
                    lastRecentAllTracks !== state.allTracks
            )
        ) {
            lastRecentMostPlayed = state.mostPlayedTracks
            lastRecentAllTracks = state.allTracks
            val recentTracks = (state.mostPlayedTracks + state.allTracks)
                .distinctBy { it.id }
                .take(12)
            if (recentTracks.isEmpty()) {
                homeUi.rvMostPlayed.visibility = View.GONE
                homeUi.tvMostPlayedEmpty.visibility = View.VISIBLE
            } else {
                homeUi.rvMostPlayed.visibility = View.VISIBLE
                homeUi.tvMostPlayedEmpty.visibility = View.GONE
                mostPlayedAdapter.submitList(recentTracks)
            }
        }

        if (!deferHeavy &&
            lastPlaylistSeedTracks !== state.allTracks &&
            activeSubScreen == WireframeSubScreen.PLAYLISTS
        ) {
            lastPlaylistSeedTracks = state.allTracks
            rebuildPlaylistRows(state.allTracks, viewModel.userPlaylists.value)
        }

        // Track metadata & artwork (Full Player + Clean Mini-Player)
        val track = state.currentTrack
        val durationMs = state.playback.durationMs.takeIf { it > 0L }
            ?: track?.durationMs
            ?: 0L
        val positionMs = state.playback.positionMs.coerceAtMost(durationMs.coerceAtLeast(0L))
        val remainingStr = VeyraTimeFormatter.formatRemaining(positionMs, durationMs)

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
        if (!deferHeavy && lastLoadedNextArtworkKey != nextArtKey) {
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
        val currentSound = viewModel.soundPreferences.value
        val fx = state.playback.audioEffectsState
        val fxBoost = if (fx.hasValidSession) {
            fx.isAnyEffectApplied
        } else {
            currentSound.smartNormalizationEnabled ||
                currentSound.bassBoostEnabled ||
                currentSound.dspPreset != com.vixy.audio.dsp.VixyDspPreset.NEUTRO
        }
        val hasAudioFxBoost = state.playback.playbackSpeed != 1.0f || fxBoost
        binding.btnAudioEffects.imageTintList = ColorStateList.valueOf(
            if (hasAudioFxBoost) palette.accent else Color.WHITE
        )

        binding.carouselStyle1Artwork.reduceAnimations = state.theme.reduceAnimations
        val prevTrack = state.previousTrack
        if (!deferHeavy) {
            binding.carouselStyle1Artwork.bindTracks(
                previousArtworkUri = prevTrack?.parsedArtworkUri(),
                previousKey = prevTrack?.let { "${it.id}_${it.artworkUri.orEmpty()}" },
                currentArtworkUri = track?.parsedArtworkUri(),
                currentKey = track?.let { "${it.id}_${it.artworkUri.orEmpty()}" },
                nextArtworkUri = nextUp?.parsedArtworkUri(),
                nextKey = nextUp?.let { "${it.id}_${it.artworkUri.orEmpty()}" },
                hasPrevious = prevTrack != null,
                hasNext = nextUp != null
            )
        }

        if (track != null) {
            val style1Changed = lastStyle1TrackId != track.id
            lastStyle1TrackId = track.id
            if (style1Changed && !state.theme.reduceAnimations) {
                binding.tvTrackTitle.animate().cancel()
                binding.tvTrackTitle.alpha = 0.25f
                binding.tvTrackTitle.text = track.title
                binding.tvTrackTitle.animate().alpha(1f).setDuration(190L).start()
            } else if (binding.tvTrackTitle.text?.toString() != track.title) {
                binding.tvTrackTitle.text = track.title
            }
            if (binding.tvTrackArtist.text?.toString() != track.artist) {
                binding.tvTrackArtist.text = track.artist
            }
            if (binding.tvLyricsHeaderTitle.text?.toString() != track.title) {
                binding.tvLyricsHeaderTitle.text = track.title
            }
            if (binding.tvLyricsHeaderArtist.text?.toString() != track.artist) {
                binding.tvLyricsHeaderArtist.text = track.artist
            }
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

            renderStyle1DownloadButton(track, palette.accent)

            // Clean Mini-Player (artwork, title, artist, play/pause ONLY — zero badges)
            val miniChanged = lastMiniTrackId != track.id
            lastMiniTrackId = track.id
            if (miniChanged && !state.theme.reduceAnimations) {
                homeUi.tvMiniTitle.animate().cancel()
                homeUi.tvMiniTitle.alpha = 0.25f
                homeUi.tvMiniTitle.text = track.title
                homeUi.tvMiniTitle.animate().alpha(1f).setDuration(180L).start()
            } else if (homeUi.tvMiniTitle.text?.toString() != track.title) {
                homeUi.tvMiniTitle.text = track.title
            }
            if (homeUi.tvMiniSubtitle.text?.toString() != track.artist) {
                homeUi.tvMiniSubtitle.text = track.artist
            }

            if (isLyricsVisible && lastLyricsTrackId != track.id) {
                lastLyricsTrackId = track.id
                viewModel.loadLyricsForCurrentTrack()
            }

            val artKey = track.artworkUri ?: "__placeholder__"
            if (!deferHeavy && lastLoadedArtworkKey != artKey) {
                lastLoadedArtworkKey = artKey
                val artUri = track.parsedArtworkUri()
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
                            currentCoverArtworkPalette = extracted
                            if (::style4Controller.isInitialized) {
                                style4Controller.applyArtworkPalette(extracted)
                            }
                            if (::style5Controller.isInitialized) {
                                style5Controller.applyArtworkPalette(extracted)
                            }
                            if (::ambientModeController.isInitialized) {
                                ambientModeController.applyArtworkPalette(extracted)
                            }
                            applyDynamicAmbientPalette(extracted)
                            val (miniDark, miniLight) = ArtworkColorExtractor.extractMiniPlayerPalettes(drawable)
                            if (::miniPlayerController.isInitialized) {
                                miniPlayerController.updateArtworkPalettes(miniDark, miniLight)
                            }
                        },
                        onError = { _ ->
                            currentCoverArtworkPalette = null
                            if (::style4Controller.isInitialized) {
                                style4Controller.applyArtworkPalette(null)
                            }
                            if (::style5Controller.isInitialized) {
                                style5Controller.applyArtworkPalette(null)
                            }
                            if (::ambientModeController.isInitialized) {
                                ambientModeController.applyArtworkPalette(null)
                            }
                            applyDynamicAmbientPalette(ArtworkColorExtractor.DEFAULT_PALETTE)
                            if (::miniPlayerController.isInitialized) {
                                miniPlayerController.updateArtworkPalettes(
                                    ArtworkColorExtractor.DEFAULT_MINI_PALETTE_DARK,
                                    ArtworkColorExtractor.DEFAULT_MINI_PALETTE_LIGHT
                                )
                            }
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
                homeUi.ivMiniArtwork.load(artUri) {
                    crossfade(180)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }
        } else {
            lastStyle1TrackId = null
            lastMiniTrackId = null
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
            renderStyle1DownloadButton(null, palette.accent)
            if (!deferHeavy && lastLoadedArtworkKey != "__empty__") {
                lastLoadedArtworkKey = "__empty__"
                binding.ivAlbumArtwork.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivLyricsHeaderArt.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
                binding.ivPlayerBlurredBg.load(R.drawable.artwork_vixy_placeholder_1796229770135) {
                    transformations(blurTransformation)
                }
                applyDynamicAmbientPalette(ArtworkColorExtractor.DEFAULT_PALETTE)
                currentCoverArtworkPalette = null
                if (::style4Controller.isInitialized) {
                    style4Controller.applyArtworkPalette(null)
                }
                if (::style5Controller.isInitialized) {
                    style5Controller.applyArtworkPalette(null)
                }
                if (::ambientModeController.isInitialized) {
                    ambientModeController.applyArtworkPalette(null)
                }
                if (::miniPlayerController.isInitialized) {
                    miniPlayerController.updateArtworkPalettes(
                        ArtworkColorExtractor.DEFAULT_MINI_PALETTE_DARK,
                        ArtworkColorExtractor.DEFAULT_MINI_PALETTE_LIGHT
                    )
                }
            }
        }

        // Play / Pause animated buttons
        binding.carouselStyle1Artwork.allowPreviousSwipe = !state.playback.isPlaying
        binding.btnPlayPause.setPlaying(state.playback.isPlaying, animate = !state.theme.reduceAnimations)
        homeUi.btnMiniPlayPause.setPlaying(state.playback.isPlaying, animate = !state.theme.reduceAnimations)

        // Full Player transport buttons
        binding.btnShuffle.setColors(active = Color.WHITE, inactive = 0x80FFFFFF.toInt(), accent = palette.accent)
        binding.btnShuffle.setTransportActive(state.playback.shuffleEnabled)
        binding.btnPrevious.setColors(active = Color.WHITE, inactive = 0x80FFFFFF.toInt(), accent = palette.accent)
        binding.btnNext.setColors(active = Color.WHITE, inactive = 0x80FFFFFF.toInt(), accent = palette.accent)
        binding.btnRepeat.setColors(active = Color.WHITE, inactive = 0x80FFFFFF.toInt(), accent = palette.accent)
        binding.btnRepeat.setRepeatModeState(state.playback.repeatMode)

        // Progress & Remaining Time
        binding.remainingTimeProgressView.updatePlaybackProgress(
            positionMs = positionMs,
            durationMs = durationMs,
            bufferedMs = state.playback.bufferedPositionMs,
            isPlaying = state.playback.isPlaying
        )

        if (!isScrubbingLocally) {
            binding.tvElapsedTime.text = VeyraTimeFormatter.formatElapsed(positionMs)
            binding.tvRemainingTime.text = remainingStr
        }

        // Sync open queue bottom sheet (deferred during player transition)
        if (!deferHeavy) {
            queueAdapter?.let { adapter ->
                val ordered = buildOrderedQueueDisplay(state)
                queueOriginalIndices = ordered.map { it.index }
                adapter.submitList(ordered.map { it.value })
                adapter.updateSelection(track?.id, palette.accent)
                adapter.updateDownloadProgress(viewModel.downloadProgress.value)
                activeQueueSheetSubtitle?.text = buildQueueSubtitle(state, ordered.size)
            }
        }
    }

    private fun applyWireframeThemePalette(palette: VeyraResolvedColors) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = palette.isLightTheme
            isAppearanceLightNavigationBars = palette.isLightTheme
        }

        binding.playerRoot.setBackgroundColor(palette.background)
        homeUi.homeContainer.setBackgroundColor(palette.background)
        binding.fullPlayerOverlay.setBackgroundColor(
            if (lastAppliedPlayerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL) Color.TRANSPARENT else Color.BLACK
        )
        binding.collectionDetailOverlay.setBackgroundColor(palette.background)

        // Loaders & buttons
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(palette.accent)
        homeUi.btnLibraryGrantAudioPermission.setTextColor(palette.accent)
        homeUi.btnRecRetry.setTextColor(palette.accent)
        searchUi.btnInlineSearchRetry.setTextColor(palette.accent)
        binding.morphingLoaderView.setAccentColor(palette.accent)
        homeUi.recMorphingLoader.setAccentColor(palette.accent)
        searchUi.inlineSearchMorphingLoader.setAccentColor(palette.accent)
        binding.collectionMorphingLoader.setAccentColor(palette.accent)
        binding.lyricsMorphingLoader.setAccentColor(palette.accent)
        binding.remainingTimeProgressView.setColors(
            accent = palette.accent,
            inactiveTrack = 0x4AF2F4F3,
            bufferTrack = 0x73F2F4F3
        )

        // Surfaces & cards across all wireframe tabs & sub-screens
        val card18 = listOf(
            homeUi.cardHomePlaylists,
            homeUi.cardHomeAlbums,
            homeUi.tvMostPlayedEmpty,
            homeUi.cardGenreRock,
            homeUi.cardGenrePop,
            homeUi.cardGenreElectronic,
            homeUi.cardGenreGaming,
            homeUi.cardExploreTop50,
            homeUi.cardExploreTrending,
            homeUi.recStatusContainer,
            homeUi.libraryPermissionBanner,
            homeUi.btnLibraryCategoryShuffleAll,
            homeUi.libraryEmptyContainer,
            homeUi.cardSettingsAccount,
            homeUi.cardSettingsSound,
            searchUi.inlineSearchStatusContainer,
            playlistsUi.cardCreatePlaylist,
            appearanceUi.cardAppearancePlayerBox,
            appearanceUi.cardMiniDynamicPalette,
            appearanceUi.cardAppearanceAmbientCustom,
            notificationsUi.tvNotificationsEmpty
        )
        card18.forEach { it.background = makeRoundedRectDrawable(palette.elevatedSurface, palette.hairline, 18f) }
        homeUi.btnLibraryCategoryPlayAll.background = makeRoundedRectDrawable(
            fillColor = palette.textPrimary,
            strokeColor = palette.textPrimary,
            radiusDp = 24f
        )
        homeUi.ivLibraryPlayAllIcon.imageTintList = ColorStateList.valueOf(palette.background)
        homeUi.tvLibraryPlayAllLabel.setTextColor(palette.background)
        homeUi.btnLibraryCategoryShuffleAll.background = makeRoundedRectDrawable(
            fillColor = palette.elevatedSurface,
            strokeColor = palette.hairline,
            radiusDp = 24f
        )
        homeUi.libraryEmptyIconBadge.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * resources.displayMetrics.density
            setColor(
                ColorUtils.setAlphaComponent(
                    palette.accent,
                    if (palette.isLightTheme) 26 else 36
                )
            )
        }
        homeUi.ivLibraryEmptyIcon.imageTintList = ColorStateList.valueOf(palette.accent)
        homeUi.dividerSettingsSound.setBackgroundColor(palette.hairline)
        homeUi.dividerSettingsSoundCrossfade.setBackgroundColor(palette.hairline)
        homeUi.dividerSettingsSoundPreload.setBackgroundColor(palette.hairline)
        homeUi.dividerSettingsSoundQuality.setBackgroundColor(palette.hairline)
        homeUi.switchSoundLoudness.setAdaptiveSurface(palette.isLightTheme, palette.accent)
        homeUi.switchSoundBassBoost.setAdaptiveSurface(palette.isLightTheme, palette.accent)
        homeUi.switchSoundCrossfade.setAdaptiveSurface(palette.isLightTheme, palette.accent)
        homeUi.switchSoundPreload.setAdaptiveSurface(palette.isLightTheme, palette.accent)
        homeUi.seekSoundCrossfade.progressTintList = ColorStateList.valueOf(palette.accent)
        homeUi.seekSoundCrossfade.thumbTintList = ColorStateList.valueOf(palette.textPrimary)

        homeUi.homeSearchPill.background = makeRoundedRectDrawable(palette.elevatedSurface, palette.hairline, 24f)
        searchUi.searchBarBox.background = makeRoundedRectDrawable(palette.elevatedSurface, palette.hairline, 24f)
        searchUi.searchSourceSelectorGroup.background = makeRoundedRectDrawable(palette.elevatedSurface, palette.hairline, 24f)
        renderSearchSourceSelector(viewModel.searchSourceMode.value, palette)
        homeUi.btnHomeNotifications.background = makeOvalDrawable(palette.elevatedSurface, palette.hairline)
        homeUi.avatarCircleSettings.background = makeOvalDrawable(palette.cardElevated, palette.hairline)
        if (!::miniPlayerController.isInitialized) {
            homeUi.miniPlayerBar.background = makeRoundedRectDrawable(palette.elevatedSurface, palette.hairline, 20f)
            homeUi.miniPlayPauseCircle.background = makeOvalDrawable(palette.cardElevated, palette.hairline)
        }

        homeUi.bottomNavDivider.setBackgroundColor(palette.hairline)
        homeUi.bottomDockScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.TRANSPARENT,
                ColorUtils.setAlphaComponent(palette.background, 155),
                ColorUtils.setAlphaComponent(palette.background, 232)
            )
        )

        // Text colors (Primary)
        val primaryTexts = listOf(
            homeUi.tvHomeTitle,
            homeUi.tvHomeExploreHeader,
            homeUi.tvHomePlaylistsLabel,
            homeUi.tvHomeAlbumsLabel,
            homeUi.tvHomeRecentHeader,
            homeUi.tvHomeAudiusPlaylistsHeader,
            homeUi.tvHomeRecommendedSongsHeader,
            homeUi.tvHomeYearMixesHeader,
            homeUi.tvExploreTitle,
            homeUi.tvExploreGenresHeader,
            homeUi.tvGenreRockLabel,
            homeUi.tvGenrePopLabel,
            homeUi.tvGenreElecLabel,
            homeUi.tvGenreGamingLabel,
            homeUi.tvExplorePlaylistsHeader,
            homeUi.tvTop50Title,
            homeUi.tvTrendingTitle,
            homeUi.tvExploreLiveMixesHeader,
            homeUi.tvLibraryTitle,
            homeUi.tvLibraryCategoryTitle,
            homeUi.tvLibraryShuffleAllLabel,
            homeUi.tvLibraryEmptyTitle,
            homeUi.tvSettingsHeaderTitle,
            homeUi.tvSettingsUserName,
            homeUi.tvRowAccount,
            homeUi.tvRowAppearance,
            homeUi.tvRowPlayback,
            homeUi.tvRowNotifications,
            homeUi.tvRowStorage,
            homeUi.tvRowPrivacy,
            homeUi.tvRowAbout,
            homeUi.tvSettingsSoundHeader,
            homeUi.tvSoundLoudnessTitle,
            homeUi.tvSoundBassTitle,
            homeUi.tvSoundCrossfadeTitle,
            homeUi.tvSoundPreloadTitle,
            homeUi.tvSoundQualityTitle,
            searchUi.tvSearchOverlayTitle,
            searchUi.etInlineSearchQuery,
            searchUi.tvSearchRecentHeader,
            searchUi.tvSearchTrendingHeader,
            playlistsUi.tvPlaylistsOverlayTitle,
            playlistsUi.tvCreatePlaylistCardLabel,
            appearanceUi.tvAppearanceTitle,
            appearanceUi.tvThemeSectionTitle,
            appearanceUi.tvAccentSectionTitle,
            appearanceUi.tvDynamicBgLabel,
            appearanceUi.tvReduceAnimLabel,
            appearanceUi.tvSyncLyricsLabel,
            appearanceUi.tvAppearancePlayerSection,
            appearanceUi.tvSettingFullscreenLabel,
            appearanceUi.tvSettingProgressLabel,
            appearanceUi.tvMiniDynamicPaletteLabel,
            appearanceUi.tvAppearanceAmbientTitle,
            notificationsUi.tvNotificationsTitle,
            homeUi.tvMiniTitle
        )
        primaryTexts.forEach { it.setTextColor(palette.textPrimary) }
        searchUi.etInlineSearchQuery.setHintTextColor(palette.textMuted)
        homeUi.btnLibraryScanLocal.setTextColor(palette.textPrimary)
        homeUi.btnLibraryScanLocal.strokeColor = ColorStateList.valueOf(palette.hairline)

        // Text colors (Secondary)
        val secondaryTexts = listOf(
            homeUi.tvHomeSubtitle,
            homeUi.tvHomeSearchHint,
            homeUi.tvHomeSeeAllExplore,
            homeUi.tvHomeSeeAllRecent,
            homeUi.tvHomeAudiusPlaylistsSub,
            homeUi.tvHomeRecommendedSongsSub,
            homeUi.tvHomeYearMixesSub,
            homeUi.tvMostPlayedEmpty,
            homeUi.tvExploreSeeAllGenres,
            homeUi.tvExploreSeeAllPlaylists,
            homeUi.tvTop50Brand,
            homeUi.tvTrendingBrand,
            homeUi.tvRecStatusMessage,
            homeUi.tvLibrarySubtitle,
            homeUi.tvLibraryCategorySubtitle,
            homeUi.tvLibPermMessage,
            homeUi.tvLibraryEmpty,
            homeUi.tvSettingsUserEmail,
            homeUi.tvSettingsThemeSummary,
            homeUi.tvSettingsNotifCount,
            homeUi.tvCacheUsage,
            homeUi.tvSoundLoudnessSub,
            homeUi.tvSoundBassSub,
            homeUi.tvSoundCrossfadeSub,
            homeUi.tvSoundCrossfadeMin,
            homeUi.tvSoundCrossfadeValue,
            homeUi.tvSoundPreloadSub,
            homeUi.tvSoundQualitySub,
            searchUi.tvInlineSearchStatusMessage,
            appearanceUi.tvAppearancePlayerStyleLabel,
            appearanceUi.tvAppearanceMiniStyleLabel,
            appearanceUi.tvAppearanceNavStyleLabel,
            appearanceUi.tvAppearanceArtworkLabel,
            appearanceUi.tvSettingProgressValue,
            appearanceUi.tvMiniDynamicPaletteSub,
            appearanceUi.tvAppearanceAmbientSub,
            appearanceUi.tvAppearanceAmbientBadge,
            notificationsUi.tvNotificationsEmpty,
            homeUi.tvMiniSubtitle,
            searchUi.tvRecentSearchesEmpty
        )
        secondaryTexts.forEach { it.setTextColor(palette.textSecondary) }

        // Icon tints (Primary)
        val primaryIcons = listOf(
            homeUi.ivHomeLogoBars,
            homeUi.btnHomeNotifications,
            homeUi.ivHomePlaylistsIcon,
            homeUi.ivHomeAlbumsIcon,
            homeUi.btnExploreSearch,
            homeUi.ivGenreRockIcon,
            homeUi.ivGenrePopIcon,
            homeUi.ivGenreElecIcon,
            homeUi.ivGenreGamingIcon,
            homeUi.ivTop50Icon,
            homeUi.ivTrendingIcon,
            homeUi.btnLibraryCreatePlaylist,
            homeUi.btnLibrarySearchShortcut,
            homeUi.btnLibraryCategoryBack,
            homeUi.btnLibraryCategoryExtraAction,
            homeUi.ivLibraryShuffleAllIcon,
            homeUi.ivSettingsHeaderIcon,
            homeUi.ivSettingsAvatar,
            homeUi.ivRowAccount,
            homeUi.ivRowAppearance,
            homeUi.ivRowPlayback,
            homeUi.ivRowNotifications,
            homeUi.ivRowStorage,
            homeUi.ivRowPrivacy,
            homeUi.ivRowAbout,
            homeUi.ivSoundLoudness,
            homeUi.ivSoundBassBoost,
            homeUi.ivSoundCrossfade,
            homeUi.ivSoundPreload,
            homeUi.ivSoundQuality,
            searchUi.btnSearchBack,
            playlistsUi.btnPlaylistsBack,
            playlistsUi.ivCreatePlaylistPlus,
            appearanceUi.btnAppearanceBack,
            appearanceUi.ivThemeLightIcon,
            appearanceUi.ivThemeDarkIcon,
            appearanceUi.ivThemeAutoIcon,
            appearanceUi.ivSettingFullscreenIcon,
            appearanceUi.ivSettingProgressIcon,
            appearanceUi.ivMiniDynamicPaletteIcon,
            appearanceUi.ivAppearanceAmbientIcon,
            notificationsUi.btnNotificationsBack
        )
        val primaryTint = ColorStateList.valueOf(palette.textPrimary)
        primaryIcons.forEach { it.imageTintList = primaryTint }
        if (::miniPlayerController.isInitialized) {
            miniPlayerController.updateState(palette = palette)
        } else {
            homeUi.btnMiniPlayPause.setIconColor(palette.textPrimary)
        }

        val secondaryTint = ColorStateList.valueOf(palette.textSecondary)
        listOf(
            homeUi.ivHomeSearchIcon,
            homeUi.btnRefreshRecommendations,
            homeUi.ivSettingsAccountChevron,
            appearanceUi.ivAppearanceAmbientChevron,
            searchUi.ivSearchBarIcon,
            searchUi.btnSearchClear,
            searchUi.btnClearRecentSearches,
            notificationsUi.btnClearNotifications
        ).forEach { it.imageTintList = secondaryTint }

        // Dynamic light/dark styling for Filter & Trending Chips
        val chipBgStateList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(palette.textPrimary, palette.elevatedSurface)
        )
        val chipTextStateList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(palette.background, palette.textPrimary)
        )
        val chipStrokeStateList = ColorStateList.valueOf(palette.hairline)
        val strokePx = max(1f, 1f * resources.displayMetrics.density)
        listOf<Chip>(
            searchUi.chipSearchAll,
            searchUi.chipSearchSongs,
            searchUi.chipSearchAlbums,
            searchUi.chipSearchArtists,
            searchUi.chipSearchPlaylists,
            searchUi.chipTrendRock,
            searchUi.chipTrendPop,
            searchUi.chipTrendEdm,
            searchUi.chipTrendLofi,
            searchUi.chipTrendGaming,
            searchUi.chipTrendAnime,
            homeUi.chipQualityLow,
            homeUi.chipQualityStandard,
            homeUi.chipQualityHigh
        ).forEach { chip ->
            chip.chipBackgroundColor = chipBgStateList
            chip.setTextColor(chipTextStateList)
            chip.chipStrokeColor = chipStrokeStateList
            chip.chipStrokeWidth = strokePx
        }

        // Artist Profile Screen theming
        val topRadiusPx = 28f * resources.displayMetrics.density
        artistProfileUi.artistProfileSurface.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                topRadiusPx, topRadiusPx,
                topRadiusPx, topRadiusPx,
                0f, 0f,
                0f, 0f
            )
            setColor(palette.background)
        }
        artistProfileUi.artistHeroContainer.setBackgroundColor(palette.cardElevated)
        artistProfileUi.viewArtistHeroScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                if (palette.isLightTheme) 0x33F2F4F3 else 0x330B1413,
                palette.background
            )
        )
        artistProfileUi.btnArtistProfileBack.imageTintList = primaryTint
        artistProfileUi.tvArtistProfileName.setTextColor(palette.textPrimary)
        artistProfileUi.tvArtistProfileOrigin.setTextColor(palette.textSecondary)
        artistProfileUi.btnArtistPlay.backgroundTintList = ColorStateList.valueOf(palette.elevatedSurface)
        artistProfileUi.btnArtistPlay.setTextColor(palette.textPrimary)
        artistProfileUi.btnArtistPlay.iconTint = primaryTint
        artistProfileUi.btnArtistShuffle.backgroundTintList = ColorStateList.valueOf(palette.elevatedSurface)
        artistProfileUi.btnArtistShuffle.setTextColor(palette.textPrimary)
        artistProfileUi.btnArtistShuffle.iconTint = primaryTint
        artistProfileUi.tvArtistReleasesHeader.setTextColor(palette.textPrimary)
        artistProfileUi.tvArtistTopSongsHeader.setTextColor(palette.textPrimary)
        artistProfileUi.btnArtistShowAllSongs.setTextColor(palette.textPrimary)
        artistProfileUi.btnArtistShowAllSongs.backgroundTintList = ColorStateList.valueOf(palette.elevatedSurface)
        artistProfileUi.btnArtistShowAllSongs.strokeColor = ColorStateList.valueOf(palette.hairline)
        artistProfileUi.tvArtistEmptyState.background =
            makeRoundedRectDrawable(palette.elevatedSurface, palette.hairline, 18f)
        artistProfileUi.tvArtistEmptyState.setTextColor(palette.textSecondary)
        artistProfileUi.artistProfileMorphingLoader.setAccentColor(palette.accent)
        artistProfileUi.ivArtistAvatar.strokeColor = ColorStateList.valueOf(palette.hairline)

        // Collection Detail theme adaptation
        binding.tvCollectionTitle.setTextColor(palette.textPrimary)
        binding.tvCollectionSubtitle.setTextColor(palette.textSecondary)
        binding.tvCollectionTracksHeader.setTextColor(palette.textPrimary)
        binding.tvCollectionError.setTextColor(palette.textSecondary)
        binding.btnCollectionEnqueueAll.setTextColor(palette.textPrimary)
        binding.btnCollectionEnqueueAll.strokeColor = ColorStateList.valueOf(palette.hairline)
        binding.btnCollectionDownloadAll.setTextColor(palette.textPrimary)
        binding.btnCollectionDownloadAll.iconTint = primaryTint
        binding.btnCollectionDownloadAll.strokeColor = ColorStateList.valueOf(palette.hairline)
        binding.btnCollectionAddTracks.setTextColor(palette.textPrimary)
        binding.btnCollectionAddTracks.iconTint = primaryTint
        binding.btnCollectionAddTracks.strokeColor = ColorStateList.valueOf(palette.hairline)
        collectionTracksAdapter.updateThemeColors(palette)

        // Update all wireframe list adapters
        mostPlayedAdapter.setAccentColor(palette.accent)
        mostPlayedAdapter.updateThemeColors(palette)
        audiusPlaylistsAdapter.setAccentColor(palette.accent)
        audiusPlaylistsAdapter.updateThemeColors(palette)
        homeRecommendedSongsAdapter.setAccentColor(palette.accent)
        homeRecommendedSongsAdapter.updateThemeColors(palette)
        yearMixesAdapter.setAccentColor(palette.accent)
        yearMixesAdapter.updateThemeColors(palette)
        recommendationsAdapter.setAccentColor(palette.accent)
        recommendationsAdapter.updateThemeColors(palette)
        libraryCategoriesAdapter.updateThemeColors(palette)
        libraryAdapter.updateThemeColors(palette)
        libraryGroupsAdapter.updateThemeColors(palette)
        libraryPlaylistsAdapter.updateThemeColors(palette)
        inlineSearchAdapter.updateThemeColors(palette)
        recentSearchesAdapter.updateThemeColors(palette)
        playlistRowsAdapter.updateThemeColors(palette)
        notificationsAdapter.updateThemeColors(palette)
        artistReleasesAdapter.updateThemeColors(palette)
        artistTopTracksAdapter.updateThemeColors(palette)

        if (::ambientCustomizerController.isInitialized) {
            ambientCustomizerController.render(
                config = viewModel.ambientCustomConfig.value,
                cacheBytes = viewModel.ambientConfigCacheBytes.value,
                palette = palette
            )
        }
        updateBottomNavTabsVisual(palette)
    }

    private fun updateBottomNavTabsVisual(palette: VeyraResolvedColors) {
        if (::navDockController.isInitialized) {
            navDockController.updateState(
                tabIndex = currentHomeTab,
                palette = palette
            )
            return
        }
        val tabs = listOf(
            Triple(homeUi.ivNavHome, homeUi.tvNavHome, 0),
            Triple(homeUi.ivNavExplore, homeUi.tvNavExplore, 1),
            Triple(homeUi.ivNavLibrary, homeUi.tvNavLibrary, 2),
            Triple(homeUi.ivNavSettings, homeUi.tvNavSettings, 3)
        )
        tabs.forEach { (icon, label, idx) ->
            val selected = idx == currentHomeTab
            val color = if (selected) palette.textPrimary else palette.textMuted
            icon.imageTintList = ColorStateList.valueOf(color)
            label.setTextColor(color)
            label.setTypeface(label.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun makeRoundedRectDrawable(
        @ColorInt fillColor: Int,
        @ColorInt strokeColor: Int,
        radiusDp: Float,
        strokeWidthDp: Float = 1f
    ): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(fillColor)
            setStroke(max(1, (strokeWidthDp * density).toInt()), strokeColor)
        }
    }

    private fun makeOvalDrawable(
        @ColorInt fillColor: Int,
        @ColorInt strokeColor: Int
    ): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke(max(1, (1f * density).toInt()), strokeColor)
        }
    }

    private fun syncSettingsAppearanceCards(state: PlayerUiState, palette: VeyraResolvedColors) {
        val accentColor = palette.accent
        if (lastAppliedSettingsState == state.theme && lastAppliedSettingsAccent == accentColor) {
            return
        }
        lastAppliedSettingsState = state.theme
        lastAppliedSettingsAccent = accentColor
        isSyncingSettingsUi = true

        // Ajustes header profile + summaries
        homeUi.tvSettingsUserName.text = state.theme.userName.ifBlank { getString(R.string.settings_user_default) }
        homeUi.tvSettingsThemeSummary.text = state.theme.themeMode.labelEs

        // Theme cards: Claro / Oscuro / Automático
        val isLight = state.theme.themeMode == VeyraThemeMode.LIGHT
        val isDark = state.theme.themeMode == VeyraThemeMode.DARK
        val isAuto = state.theme.themeMode == VeyraThemeMode.AUTO

        appearanceUi.cardThemeLight.background = makeRoundedRectDrawable(
            fillColor = palette.elevatedSurface,
            strokeColor = if (isLight) palette.textPrimary else palette.hairline,
            radiusDp = 16f,
            strokeWidthDp = if (isLight) 1.8f else 1f
        )
        appearanceUi.cardThemeDark.background = makeRoundedRectDrawable(
            fillColor = palette.elevatedSurface,
            strokeColor = if (isDark) palette.textPrimary else palette.hairline,
            radiusDp = 16f,
            strokeWidthDp = if (isDark) 1.8f else 1f
        )
        appearanceUi.cardThemeAuto.background = makeRoundedRectDrawable(
            fillColor = palette.elevatedSurface,
            strokeColor = if (isAuto) palette.textPrimary else palette.hairline,
            radiusDp = 16f,
            strokeWidthDp = if (isAuto) 1.8f else 1f
        )

        appearanceUi.tvThemeLightLabel.setTextColor(if (isLight) palette.textPrimary else palette.textSecondary)
        appearanceUi.tvThemeDarkLabel.setTextColor(if (isDark) palette.textPrimary else palette.textSecondary)
        appearanceUi.tvThemeAutoLabel.setTextColor(if (isAuto) palette.textPrimary else palette.textSecondary)

        // 8 Accent swatches ring selection
        val rings = listOf(
            appearanceUi.swatchRing0,
            appearanceUi.swatchRing1,
            appearanceUi.swatchRing2,
            appearanceUi.swatchRing3,
            appearanceUi.swatchRing4,
            appearanceUi.swatchRing5,
            appearanceUi.swatchRing6,
            appearanceUi.swatchRing7
        )
        val circles = listOf(
            appearanceUi.swatchCircle0,
            appearanceUi.swatchCircle1,
            appearanceUi.swatchCircle2,
            appearanceUi.swatchCircle3,
            appearanceUi.swatchCircle4,
            appearanceUi.swatchCircle5,
            appearanceUi.swatchCircle6,
            appearanceUi.swatchCircle7
        )
        val ringColor = ColorStateList.valueOf(palette.textPrimary)
        VeyraAccent.entries.forEachIndexed { idx, entry ->
            rings.getOrNull(idx)?.apply {
                visibility = if (entry == state.theme.accent) View.VISIBLE else View.GONE
                backgroundTintList = ringColor
            }
            circles.getOrNull(idx)?.backgroundTintList = ColorStateList.valueOf(getColor(entry.colorRes))
        }

        // Apariencia switches
        val offTrack = if (palette.isLightTheme) 0x330A0908 else 0x38F2F4F3
        appearanceUi.switchDynamicBg.isChecked = state.theme.dynamicBackground
        appearanceUi.switchDynamicBg.trackTintList = ColorStateList.valueOf(
            if (state.theme.dynamicBackground) accentColor else offTrack
        )
        appearanceUi.switchReduceAnimations.isChecked = state.theme.reduceAnimations
        appearanceUi.switchReduceAnimations.trackTintList = ColorStateList.valueOf(
            if (state.theme.reduceAnimations) accentColor else offTrack
        )
        appearanceUi.switchSyncLyrics.isChecked = state.theme.syncLyricsEnabled
        appearanceUi.switchSyncLyrics.trackTintList = ColorStateList.valueOf(
            if (state.theme.syncLyricsEnabled) accentColor else offTrack
        )

        // Player Style, Mini-Player Style & Artwork Style cards inside Apariencia
        val accentTint = ColorStateList.valueOf(accentColor)
        val isStyleOne = state.theme.playerStyle == PlayerVisualStyle.STYLE_ONE_IMMERSIVE
        val isStyleTwo = state.theme.playerStyle == PlayerVisualStyle.STYLE_TWO_MODULAR
        val isStyleThree = state.theme.playerStyle == PlayerVisualStyle.STYLE_THREE_CAPSULE
        val isStyleFour = state.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL
        val isStyleFive = state.theme.playerStyle == PlayerVisualStyle.STYLE_FIVE_HARMONIA
        appearanceUi.framePreviewPlayerStyle1.setBackgroundResource(
            if (isStyleOne) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewPlayerStyle2.setBackgroundResource(
            if (isStyleTwo) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewPlayerStyle3.setBackgroundResource(
            if (isStyleThree) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewPlayerStyle4.setBackgroundResource(
            if (isStyleFour) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewPlayerStyle5.setBackgroundResource(
            if (isStyleFive) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.ivCheckPlayerStyle1.visibility = if (isStyleOne) View.VISIBLE else View.GONE
        appearanceUi.ivCheckPlayerStyle1.backgroundTintList = accentTint
        appearanceUi.ivCheckPlayerStyle2.visibility = if (isStyleTwo) View.VISIBLE else View.GONE
        appearanceUi.ivCheckPlayerStyle2.backgroundTintList = accentTint
        appearanceUi.ivCheckPlayerStyle3.visibility = if (isStyleThree) View.VISIBLE else View.GONE
        appearanceUi.ivCheckPlayerStyle3.backgroundTintList = accentTint
        appearanceUi.ivCheckPlayerStyle4.visibility = if (isStyleFour) View.VISIBLE else View.GONE
        appearanceUi.ivCheckPlayerStyle4.backgroundTintList = accentTint
        appearanceUi.ivCheckPlayerStyle5.visibility = if (isStyleFive) View.VISIBLE else View.GONE
        appearanceUi.ivCheckPlayerStyle5.backgroundTintList = accentTint
        appearanceUi.tvPreviewPlayerStyle1Label.setTextColor(
            if (isStyleOne) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewPlayerStyle2Label.setTextColor(
            if (isStyleTwo) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewPlayerStyle3Label.setTextColor(
            if (isStyleThree) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewPlayerStyle4Label.setTextColor(
            if (isStyleFour) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewPlayerStyle5Label.setTextColor(
            if (isStyleFive) palette.textPrimary else palette.textSecondary
        )

        val isClassicMini = state.theme.miniPlayerStyle == MiniPlayerVisualStyle.CLASSIC_BAR
        appearanceUi.framePreviewMiniClassic.setBackgroundResource(
            if (isClassicMini) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewMiniCapsule.setBackgroundResource(
            if (!isClassicMini) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.ivCheckMiniClassic.visibility = if (isClassicMini) View.VISIBLE else View.GONE
        appearanceUi.ivCheckMiniClassic.backgroundTintList = accentTint
        appearanceUi.ivCheckMiniCapsule.visibility = if (!isClassicMini) View.VISIBLE else View.GONE
        appearanceUi.ivCheckMiniCapsule.backgroundTintList = accentTint
        appearanceUi.tvPreviewMiniClassicLabel.setTextColor(
            if (isClassicMini) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewMiniCapsuleLabel.setTextColor(
            if (!isClassicMini) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.switchMiniDynamicPalette.isChecked = state.theme.miniPlayerDynamicPalette
        appearanceUi.switchMiniDynamicPalette.trackTintList = ColorStateList.valueOf(
            if (state.theme.miniPlayerDynamicPalette) accentColor else offTrack
        )

        val isClassicNav = state.theme.navBarStyle == NavBarVisualStyle.WIREFRAME_CLASSIC
        appearanceUi.framePreviewNavClassic.setBackgroundResource(
            if (isClassicNav) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewNavFloatingPill.setBackgroundResource(
            if (!isClassicNav) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.ivCheckNavClassic.visibility = if (isClassicNav) View.VISIBLE else View.GONE
        appearanceUi.ivCheckNavClassic.backgroundTintList = accentTint
        appearanceUi.ivCheckNavFloatingPill.visibility = if (!isClassicNav) View.VISIBLE else View.GONE
        appearanceUi.ivCheckNavFloatingPill.backgroundTintList = accentTint
        appearanceUi.tvPreviewNavClassicLabel.setTextColor(
            if (isClassicNav) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewNavFloatingPillLabel.setTextColor(
            if (!isClassicNav) palette.textPrimary else palette.textSecondary
        )

        val isAmbientArt = state.theme.artworkStyle == ArtworkDisplayStyle.PHOTO_AMBIENT
        appearanceUi.framePreviewArtAmbient.setBackgroundResource(
            if (isAmbientArt) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.framePreviewArt75Fade.setBackgroundResource(
            if (!isAmbientArt) R.drawable.bg_preview_card_selected else R.drawable.bg_preview_card_normal
        )
        appearanceUi.ivCheckArtAmbient.visibility = if (isAmbientArt) View.VISIBLE else View.GONE
        appearanceUi.ivCheckArtAmbient.backgroundTintList = accentTint
        appearanceUi.ivCheckArt75.visibility = if (!isAmbientArt) View.VISIBLE else View.GONE
        appearanceUi.ivCheckArt75.backgroundTintList = accentTint
        appearanceUi.tvPreviewArtAmbientLabel.setTextColor(
            if (isAmbientArt) palette.textPrimary else palette.textSecondary
        )
        appearanceUi.tvPreviewArt75Label.setTextColor(
            if (!isAmbientArt) palette.textPrimary else palette.textSecondary
        )

        val isFullscreen = state.theme.displayMode == VeyraDisplayMode.FULLSCREEN
        appearanceUi.switchFullscreenMode.isChecked = isFullscreen
        appearanceUi.switchFullscreenMode.trackTintList = ColorStateList.valueOf(
            if (isFullscreen) accentColor else offTrack
        )
        appearanceUi.tvSettingProgressValue.text = state.theme.progressStyle.labelEs

        // Sonido switches respect reduceAnimations preference
        homeUi.switchSoundLoudness.setReduceAnimations(state.theme.reduceAnimations)
        homeUi.switchSoundBassBoost.setReduceAnimations(state.theme.reduceAnimations)
        homeUi.switchSoundCrossfade.setReduceAnimations(state.theme.reduceAnimations)

        isSyncingSettingsUi = false
    }

    private fun applyDynamicBackgroundSetting(enabled: Boolean, palette: VeyraResolvedColors) {
        if (lastAppliedDynamicBg == enabled) return
        lastAppliedDynamicBg = enabled
        binding.ivPlayerBlurredBg.alpha = if (enabled) 1f else 0f
        if (enabled) {
            applyAmbientGradientDrawable(currentAmbientPalette)
        } else {
            val darkSolid = ArtworkAmbientPalette(
                ambientBase = 0xFF141214.toInt(),
                ambientMid = 0xFF0E0D0E.toInt(),
                ambientBottom = palette.background.takeIf { !palette.isLightTheme } ?: 0xFF0A0908.toInt()
            )
            applyAmbientGradientDrawable(darkSolid)
        }
    }

    private fun applyPlayerVisualStyle(style: PlayerVisualStyle) {
        if (lastAppliedPlayerStyle == style) return
        val isInitial = lastAppliedPlayerStyle == null
        lastAppliedPlayerStyle = style

        val containers = mapOf(
            PlayerVisualStyle.STYLE_ONE_IMMERSIVE to binding.playerStyleOneContainer,
            PlayerVisualStyle.STYLE_TWO_MODULAR to binding.playerStyleTwoInclude.root,
            PlayerVisualStyle.STYLE_THREE_CAPSULE to binding.playerStyleThreeInclude.root,
            PlayerVisualStyle.STYLE_FOUR_TECHNICAL to binding.playerStyleFourInclude.root,
            PlayerVisualStyle.STYLE_FIVE_HARMONIA to binding.playerStyleFiveInclude.root
        )

        val isTechnicalStyle4 = style == PlayerVisualStyle.STYLE_FOUR_TECHNICAL
        val isHarmoniaStyle5 = style == PlayerVisualStyle.STYLE_FIVE_HARMONIA
        val hideHeavyBlur = isTechnicalStyle4 || isHarmoniaStyle5
        binding.ivPlayerBlurredBg.visibility = if (hideHeavyBlur) View.GONE else View.VISIBLE
        binding.viewPlayerAmbientOverlay.visibility = if (hideHeavyBlur) View.GONE else View.VISIBLE
        binding.fullPlayerOverlay.setBackgroundColor(if (isTechnicalStyle4) Color.TRANSPARENT else Color.BLACK)

        if (style != PlayerVisualStyle.STYLE_TWO_MODULAR && ::style2Controller.isInitialized) {
            style2Controller.resetSubModes()
        }
        if (style != PlayerVisualStyle.STYLE_THREE_CAPSULE && ::style3Controller.isInitialized) {
            style3Controller.resetSubModes()
        }
        if (!isTechnicalStyle4) {
            resetStyle4MorphOutline()
            if (::style4Controller.isInitialized) {
                style4Controller.resetSubModes()
            }
        }
        if (!isHarmoniaStyle5 && ::style5Controller.isInitialized) {
            style5Controller.resetSubModes()
        }
        if (style != PlayerVisualStyle.STYLE_ONE_IMMERSIVE && isLyricsVisible) {
            setLyricsOverlayVisible(false)
        }

        if (isInitial || viewModel.uiState.value.theme.reduceAnimations) {
            containers.forEach { (key, view) ->
                view.animate().cancel()
                view.alpha = 1f
                view.visibility = if (key == style) View.VISIBLE else View.GONE
            }
            updateBackCallbackState()
            return
        }

        containers.forEach { (key, view) ->
            view.animate().cancel()
            if (key == style) {
                view.alpha = 0f
                view.visibility = View.VISIBLE
                view.animate()
                    .alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(fluidMotionInterpolator)
                    .start()
            } else if (view.visibility == View.VISIBLE) {
                view.animate()
                    .alpha(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if (lastAppliedPlayerStyle == style) {
                            view.visibility = View.GONE
                            view.alpha = 1f
                        }
                    }
                    .start()
            } else {
                view.visibility = View.GONE
                view.alpha = 1f
            }
        }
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
        if (::style3Controller.isInitialized) {
            style3Controller.setArtworkDisplayStyle(style)
        }
        when (style) {
            ArtworkDisplayStyle.PHOTO_AMBIENT -> {
                binding.carouselStyle1Artwork.visibility = if (isLyricsVisible) View.GONE else View.VISIBLE
                binding.artworkStage.visibility = View.GONE
                binding.viewPlayerBlurScrim.visibility = View.VISIBLE
            }
            ArtworkDisplayStyle.EXPANDED_75_FADE -> {
                binding.carouselStyle1Artwork.visibility = View.GONE
                binding.artworkStage.visibility = View.VISIBLE
                binding.artworkStage.alpha = if (isLyricsVisible) 0.14f else 1f
                binding.viewPlayerBlurScrim.visibility = View.GONE
                val lp = binding.artworkStage.layoutParams as? ConstraintLayout.LayoutParams
                if (lp != null) {
                    lp.matchConstraintPercentHeight = 0.75f
                    binding.artworkStage.layoutParams = lp
                }
            }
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
        updateBackCallbackState()
    }

    private fun renderLyricsState(lyricsState: LyricsLoadState) {
        if (::style2Controller.isInitialized) {
            style2Controller.renderLyrics(lyricsState)
        }
        if (::style3Controller.isInitialized) {
            style3Controller.renderLyrics(lyricsState)
        }
        if (::style4Controller.isInitialized) {
            style4Controller.renderLyrics(lyricsState)
        }
        if (::style5Controller.isInitialized) {
            style5Controller.renderLyrics(lyricsState)
        }
        if (::ambientModeController.isInitialized) {
            ambientModeController.renderLyrics(lyricsState, isAmbientModeActive)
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

    private fun openLibraryCategory(category: LibraryCategoryId, animate: Boolean = true) {
        if (activeLibraryCategory == category &&
            homeUi.libraryCategoryPanel.visibility == View.VISIBLE
        ) {
            return
        }
        activeLibraryCategory = category
        updateBackCallbackState()
        renderLibraryTab(
            state = viewModel.uiState.value,
            playlists = viewModel.userPlaylists.value,
            forceRefresh = true
        )
        val reduceAnim = viewModel.uiState.value.theme.reduceAnimations
        syncLibraryPanelVisibility(
            showDetail = true,
            animate = animate && !reduceAnim
        )
    }

    private fun closeLibraryCategory(animate: Boolean = true) {
        if (activeLibraryCategory == null) return
        activeLibraryCategory = null
        activeLibraryCategoryTracks = emptyList()
        updateBackCallbackState()
        renderLibraryTab(
            state = viewModel.uiState.value,
            playlists = viewModel.userPlaylists.value,
            forceRefresh = true
        )
        val reduceAnim = viewModel.uiState.value.theme.reduceAnimations
        syncLibraryPanelVisibility(
            showDetail = false,
            animate = animate && !reduceAnim
        )
    }

    private fun syncLibraryPanelVisibility(showDetail: Boolean, animate: Boolean) {
        val showView = if (showDetail) homeUi.libraryCategoryPanel else homeUi.libraryLandingPanel
        val hideView = if (showDetail) homeUi.libraryLandingPanel else homeUi.libraryCategoryPanel
        showView.animate().cancel()
        hideView.animate().cancel()

        hideView.visibility = View.GONE
        hideView.alpha = 1f
        hideView.translationX = 0f

        if (showView.visibility != View.VISIBLE) {
            showView.visibility = View.VISIBLE
            if (animate) {
                val shiftPx = (if (showDetail) 18f else -14f) * resources.displayMetrics.density
                showView.alpha = 0f
                showView.translationX = shiftPx
                showView.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(200L)
                    .setInterpolator(fluidMotionInterpolator)
                    .start()
            } else {
                showView.alpha = 1f
                showView.translationX = 0f
            }
        }
    }

    private fun renderLibraryTab(
        state: PlayerUiState,
        playlists: List<UserPlaylist> = viewModel.userPlaylists.value,
        forceRefresh: Boolean = false
    ) {
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        libraryAdapter.updateSelection(state.currentTrack?.id, palette.accent)
        libraryAdapter.updateDownloadProgress(viewModel.downloadProgress.value)

        val activeDownloadingMap = viewModel.downloadingTracks.value
        val activeDownloading = activeDownloadingMap.values.toList()
        val tracksChanged = cachedLibAllTracks !== state.allTracks
        val playlistsChanged = cachedLibUserPlaylists !== playlists
        val downloadingChanged = cachedLibDownloadingTracks !== activeDownloadingMap
        val categoryChanged = cachedLibActiveCategory != activeLibraryCategory
        if (!tracksChanged && !playlistsChanged && !downloadingChanged && !categoryChanged && !forceRefresh) return

        cachedLibAllTracks = state.allTracks
        cachedLibUserPlaylists = playlists
        cachedLibDownloadingTracks = activeDownloadingMap
        cachedLibActiveCategory = activeLibraryCategory

        val summaries = LibraryCatalog.buildCategorySummaries(
            allTracks = state.allTracks,
            userPlaylists = playlists,
            unknownAlbumLabel = "Álbum desconocido",
            activeDownloadingTracks = activeDownloading
        )
        val cardItems = summaries.map { summary ->
            LibraryCategoryUiItem(
                id = summary.id,
                title = titleForLibraryCategory(summary.id),
                countLabel = formatLibraryCategoryCount(summary.id, summary.count),
                previewArtworkUri = summary.previewArtworkUri,
                iconRes = iconForLibraryCategory(summary.id),
                isEmpty = summary.isEmpty
            )
        }
        libraryCategoriesAdapter.submitList(cardItems)

        val selected = activeLibraryCategory
        if (selected == null) {
            activeLibraryCategoryTracks = emptyList()
            if (homeUi.libraryLandingPanel.visibility != View.VISIBLE) {
                syncLibraryPanelVisibility(showDetail = false, animate = false)
            }
            return
        }

        if (homeUi.libraryCategoryPanel.visibility != View.VISIBLE) {
            syncLibraryPanelVisibility(showDetail = true, animate = false)
        }

        homeUi.tvLibraryCategoryTitle.text = titleForLibraryCategory(selected)

        when (selected) {
            LibraryCategoryId.DOWNLOADS,
            LibraryCategoryId.LOCAL,
            LibraryCategoryId.FAVORITES,
            LibraryCategoryId.RECENTS -> {
                val tracks = LibraryCatalog.tracksForCategory(
                    category = selected,
                    allTracks = state.allTracks,
                    activeDownloadingTracks = activeDownloading
                )
                activeLibraryCategoryTracks = tracks
                homeUi.tvLibraryCategorySubtitle.text = formatLibraryCategoryCount(selected, tracks.size)

                val showScanIcon = selected == LibraryCategoryId.LOCAL
                homeUi.btnLibraryCategoryExtraAction.visibility =
                    if (showScanIcon) View.VISIBLE else View.GONE
                if (showScanIcon) {
                    homeUi.btnLibraryCategoryExtraAction.setImageResource(R.drawable.ic_folder_scan)
                    homeUi.btnLibraryCategoryExtraAction.contentDescription =
                        getString(R.string.library_cd_scan_local)
                }

                homeUi.libraryCategoryActionsRow.visibility =
                    if (tracks.isNotEmpty()) View.VISIBLE else View.GONE
                homeUi.rvLibraryGroups.visibility = View.GONE
                homeUi.rvLibraryPlaylists.visibility = View.GONE

                libraryAdapter.submitList(tracks)
                libraryAdapter.updateDownloadProgress(viewModel.downloadProgress.value)
                if (tracks.isEmpty()) {
                    homeUi.rvLibraryTracks.visibility = View.GONE
                    renderLibraryEmptyState(selected, state.hasAudioPermission)
                } else {
                    homeUi.libraryEmptyContainer.visibility = View.GONE
                    homeUi.rvLibraryTracks.visibility = View.VISIBLE
                    if (categoryChanged) {
                        homeUi.rvLibraryTracks.scrollToPosition(0)
                    }
                }
            }
            LibraryCategoryId.PLAYLISTS -> {
                activeLibraryCategoryTracks = emptyList()
                homeUi.tvLibraryCategorySubtitle.text =
                    formatLibraryCategoryCount(selected, playlists.size)
                homeUi.libraryCategoryActionsRow.visibility = View.GONE
                homeUi.btnLibraryCategoryExtraAction.visibility = View.VISIBLE
                homeUi.btnLibraryCategoryExtraAction.setImageResource(R.drawable.ic_plus)
                homeUi.btnLibraryCategoryExtraAction.contentDescription =
                    getString(R.string.cd_library_create_playlist)

                homeUi.rvLibraryTracks.visibility = View.GONE
                homeUi.rvLibraryGroups.visibility = View.GONE

                val rows = playlists.map { pl ->
                    val min = (pl.tracks.sumOf { it.durationMs } / 60_000L).toInt()
                    PlaylistRowUiItem.UserRow(
                        playlist = pl,
                        subtitle = getString(R.string.playlists_meta_fmt, pl.trackCount, min)
                    )
                }
                libraryPlaylistsAdapter.submitList(rows)
                if (rows.isEmpty()) {
                    homeUi.rvLibraryPlaylists.visibility = View.GONE
                    renderLibraryEmptyState(selected, state.hasAudioPermission)
                } else {
                    homeUi.libraryEmptyContainer.visibility = View.GONE
                    homeUi.rvLibraryPlaylists.visibility = View.VISIBLE
                    if (categoryChanged) {
                        homeUi.rvLibraryPlaylists.scrollToPosition(0)
                    }
                }
            }
            LibraryCategoryId.ALBUMS -> {
                activeLibraryCategoryTracks = emptyList()
                val albumGroups = LibraryCatalog.albumGroups(
                    allTracks = state.allTracks,
                    unknownAlbumLabel = "Álbum desconocido"
                )
                homeUi.tvLibraryCategorySubtitle.text =
                    formatLibraryCategoryCount(selected, albumGroups.size)
                homeUi.libraryCategoryActionsRow.visibility = View.GONE
                homeUi.btnLibraryCategoryExtraAction.visibility = View.GONE
                homeUi.rvLibraryTracks.visibility = View.GONE
                homeUi.rvLibraryPlaylists.visibility = View.GONE

                val uiGroups = albumGroups.map { album ->
                    LibraryGroupUiItem(
                        key = album.key,
                        title = album.title,
                        subtitle = listOfNotNull(
                            album.artistName.takeIf { it.isNotBlank() },
                            getString(R.string.library_group_songs_fmt, album.tracks.size)
                        ).joinToString(" · "),
                        artworkUri = album.artworkUri,
                        tracks = album.tracks
                    )
                }
                libraryGroupsAdapter.submitList(uiGroups)
                if (uiGroups.isEmpty()) {
                    homeUi.rvLibraryGroups.visibility = View.GONE
                    renderLibraryEmptyState(selected, state.hasAudioPermission)
                } else {
                    homeUi.libraryEmptyContainer.visibility = View.GONE
                    homeUi.rvLibraryGroups.visibility = View.VISIBLE
                    if (categoryChanged) {
                        homeUi.rvLibraryGroups.scrollToPosition(0)
                    }
                }
            }
        }
    }

    private fun renderLibraryEmptyState(
        category: LibraryCategoryId,
        hasAudioPermission: Boolean
    ) {
        homeUi.libraryEmptyContainer.visibility = View.VISIBLE
        homeUi.ivLibraryEmptyIcon.setImageResource(iconForLibraryCategory(category))
        when (category) {
            LibraryCategoryId.DOWNLOADS -> {
                homeUi.tvLibraryEmptyTitle.text = getString(R.string.library_empty_downloads_title)
                homeUi.tvLibraryEmpty.text = getString(R.string.library_empty_downloads_desc)
                homeUi.btnLibraryScanLocal.visibility = View.VISIBLE
                homeUi.btnLibraryScanLocal.text = getString(R.string.library_empty_downloads_cta)
            }
            LibraryCategoryId.LOCAL -> {
                homeUi.tvLibraryEmptyTitle.text = getString(R.string.library_empty_local_title)
                homeUi.tvLibraryEmpty.text = if (hasAudioPermission) {
                    getString(R.string.library_empty_local_desc)
                } else {
                    getString(R.string.permission_audio_rationale)
                }
                homeUi.btnLibraryScanLocal.visibility = View.VISIBLE
                homeUi.btnLibraryScanLocal.text = if (hasAudioPermission) {
                    getString(R.string.action_scan_local_button)
                } else {
                    getString(R.string.permission_grant)
                }
            }
            LibraryCategoryId.FAVORITES -> {
                homeUi.tvLibraryEmptyTitle.text = getString(R.string.library_empty_favorites_title)
                homeUi.tvLibraryEmpty.text = getString(R.string.library_empty_favorites_desc)
                homeUi.btnLibraryScanLocal.visibility = View.GONE
            }
            LibraryCategoryId.PLAYLISTS -> {
                homeUi.tvLibraryEmptyTitle.text = getString(R.string.library_empty_playlists_title)
                homeUi.tvLibraryEmpty.text = getString(R.string.library_empty_playlists_desc)
                homeUi.btnLibraryScanLocal.visibility = View.VISIBLE
                homeUi.btnLibraryScanLocal.text = getString(R.string.library_empty_playlists_cta)
            }
            LibraryCategoryId.RECENTS -> {
                homeUi.tvLibraryEmptyTitle.text = getString(R.string.library_empty_recents_title)
                homeUi.tvLibraryEmpty.text = getString(R.string.library_empty_recents_desc)
                homeUi.btnLibraryScanLocal.visibility = View.VISIBLE
                homeUi.btnLibraryScanLocal.text = getString(R.string.library_empty_recents_cta)
            }
            LibraryCategoryId.ALBUMS -> {
                homeUi.tvLibraryEmptyTitle.text = getString(R.string.library_empty_albums_title)
                homeUi.tvLibraryEmpty.text = getString(R.string.library_empty_albums_desc)
                homeUi.btnLibraryScanLocal.visibility = View.VISIBLE
                homeUi.btnLibraryScanLocal.text = getString(R.string.action_scan_local_button)
            }
        }
    }

    private fun titleForLibraryCategory(id: LibraryCategoryId): String = when (id) {
        LibraryCategoryId.DOWNLOADS -> getString(R.string.library_cat_downloads)
        LibraryCategoryId.LOCAL -> getString(R.string.library_cat_local)
        LibraryCategoryId.FAVORITES -> getString(R.string.library_cat_favorites)
        LibraryCategoryId.PLAYLISTS -> getString(R.string.library_cat_playlists)
        LibraryCategoryId.RECENTS -> getString(R.string.library_cat_recents)
        LibraryCategoryId.ALBUMS -> getString(R.string.library_cat_albums)
    }

    private fun iconForLibraryCategory(id: LibraryCategoryId): Int = when (id) {
        LibraryCategoryId.DOWNLOADS -> R.drawable.ic_download
        LibraryCategoryId.LOCAL -> R.drawable.ic_folder_scan
        LibraryCategoryId.FAVORITES -> R.drawable.ic_heart_filled
        LibraryCategoryId.PLAYLISTS -> R.drawable.ic_playlist_list
        LibraryCategoryId.RECENTS -> R.drawable.ic_history
        LibraryCategoryId.ALBUMS -> R.drawable.ic_album
    }

    private fun formatLibraryCategoryCount(id: LibraryCategoryId, count: Int): String {
        if (count <= 0) return getString(R.string.library_count_empty)
        return when (id) {
            LibraryCategoryId.LOCAL -> if (count == 1) {
                getString(R.string.library_count_local_one)
            } else {
                getString(R.string.library_count_local_many, count)
            }
            LibraryCategoryId.PLAYLISTS -> if (count == 1) {
                getString(R.string.library_count_playlists_one)
            } else {
                getString(R.string.library_count_playlists_many, count)
            }
            LibraryCategoryId.ALBUMS -> if (count == 1) {
                getString(R.string.library_count_albums_one)
            } else {
                getString(R.string.library_count_albums_many, count)
            }
            LibraryCategoryId.DOWNLOADS,
            LibraryCategoryId.FAVORITES,
            LibraryCategoryId.RECENTS -> if (count == 1) {
                getString(R.string.library_count_songs_one)
            } else {
                getString(R.string.library_count_songs_many, count)
            }
        }
    }

    private fun rebuildPlaylistRows(allTracks: List<Track>, playlists: List<UserPlaylist>) {
        val favorites = allTracks.filter { it.isFavorite }
        val favMinutes = (favorites.sumOf { it.durationMs } / 60_000L).toInt()
        val offline = allTracks.filter { it.isCachedOffline || it.sourceType == AudioSourceType.LOCAL }
        val offlineMinutes = (offline.sumOf { it.durationMs } / 60_000L).toInt()

        val rows = buildList {
            add(
                PlaylistRowUiItem.SmartRow(
                    stableId = "smart_favorites",
                    title = getString(R.string.playlists_favorites_title),
                    subtitle = getString(R.string.playlists_meta_fmt, favorites.size, favMinutes),
                    isFavorites = true,
                    tracks = favorites
                )
            )
            add(
                PlaylistRowUiItem.SmartRow(
                    stableId = "smart_offline",
                    title = getString(R.string.playlists_offline_title),
                    subtitle = getString(R.string.playlists_meta_fmt, offline.size, offlineMinutes),
                    isFavorites = false,
                    tracks = offline
                )
            )
            playlists.forEach { pl ->
                val min = (pl.tracks.sumOf { it.durationMs } / 60_000L).toInt()
                add(
                    PlaylistRowUiItem.UserRow(
                        playlist = pl,
                        subtitle = getString(R.string.playlists_meta_fmt, pl.trackCount, min)
                    )
                )
            }
        }
        playlistRowsAdapter.submitList(rows)
    }

    private fun showLibraryTrackPopupMenu(anchor: View, track: Track) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.action_add_to_queue)
        popup.menu.add(0, 2, 1, R.string.player_option_add_to_playlist)
        popup.menu.add(
            0,
            3,
            2,
            if (track.isFavorite) "Quitar de Favoritas" else getString(R.string.action_toggle_favorite)
        )
        if (track.sourceType != AudioSourceType.LOCAL) {
            popup.menu.add(
                0,
                4,
                3,
                if (track.isCachedOffline) R.string.player_option_download_ready
                else R.string.action_download_track
            )
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> viewModel.addSearchTrackToQueue(track)
                2 -> showAddTrackToPlaylistPickerDialog(track)
                3 -> viewModel.toggleFavoriteTrack(track)
                4 -> viewModel.toggleDownloadOrRemoveTrack(track)
            }
            true
        }
        popup.show()
    }

    private fun renderInlineSearchState(searchState: RemoteLoadState<SearchResultPage>) {
        syncSearchPanelsVisibility()
        when (searchState) {
            RemoteLoadState.Idle -> {
                searchUi.rvInlineSearchResults.visibility = View.GONE
                searchUi.inlineSearchLoadingContainer.visibility = View.GONE
                searchUi.inlineSearchMorphingLoader.setLoading(false)
                searchUi.inlineSearchStatusContainer.visibility = View.VISIBLE
                searchUi.tvInlineSearchStatusMessage.text = getString(R.string.search_idle_prompt)
                searchUi.btnInlineSearchRetry.visibility = View.GONE
                searchUi.btnInlineSearchLoadMore.visibility = View.GONE
            }
            is RemoteLoadState.Loading -> {
                searchUi.inlineSearchStatusContainer.visibility = View.GONE
                searchUi.inlineSearchLoadingContainer.visibility = View.VISIBLE
                searchUi.inlineSearchMorphingLoader.setLoading(true)
                if (!searchState.isPagination) {
                    searchUi.rvInlineSearchResults.visibility = View.GONE
                    searchUi.btnInlineSearchLoadMore.visibility = View.GONE
                }
            }
            is RemoteLoadState.Success -> {
                searchUi.inlineSearchLoadingContainer.visibility = View.GONE
                searchUi.inlineSearchMorphingLoader.setLoading(false)
                searchUi.inlineSearchStatusContainer.visibility = View.GONE

                val activeFilter = when (searchUi.chipGroupSearchFilter.checkedChipId) {
                    R.id.chipSearchSongs -> RemoteSearchFilter.SONGS
                    R.id.chipSearchAlbums -> RemoteSearchFilter.ALBUMS
                    R.id.chipSearchArtists -> RemoteSearchFilter.ARTISTS
                    R.id.chipSearchPlaylists -> RemoteSearchFilter.PLAYLISTS
                    else -> RemoteSearchFilter.ALL
                }
                val displayItems = searchState.data.toCatalogItems(activeFilter)

                searchUi.rvInlineSearchResults.visibility =
                    if (displayItems.isNotEmpty()) View.VISIBLE else View.GONE
                inlineSearchAdapter.submitList(displayItems)
                searchUi.btnInlineSearchLoadMore.visibility =
                    if (searchState.data.hasMore) View.VISIBLE else View.GONE
            }
            is RemoteLoadState.Empty -> {
                searchUi.rvInlineSearchResults.visibility = View.GONE
                searchUi.inlineSearchLoadingContainer.visibility = View.GONE
                searchUi.inlineSearchMorphingLoader.setLoading(false)
                searchUi.inlineSearchStatusContainer.visibility = View.VISIBLE
                searchUi.tvInlineSearchStatusMessage.text = getString(R.string.search_empty_prompt)
                searchUi.btnInlineSearchRetry.visibility = View.GONE
                searchUi.btnInlineSearchLoadMore.visibility = View.GONE
            }
            is RemoteLoadState.Error -> {
                searchUi.rvInlineSearchResults.visibility = View.GONE
                searchUi.inlineSearchLoadingContainer.visibility = View.GONE
                searchUi.inlineSearchMorphingLoader.setLoading(false)
                searchUi.inlineSearchStatusContainer.visibility = View.VISIBLE
                searchUi.tvInlineSearchStatusMessage.text = searchState.error.userMessage
                searchUi.btnInlineSearchRetry.visibility =
                    if (searchState.canRetry) View.VISIBLE else View.GONE
                searchUi.btnInlineSearchLoadMore.visibility = View.GONE
            }
        }
    }

    private fun renderArtistProfile(profile: ArtistProfileUiState?) {
        if (profile == null) {
            artistProfileUi.artistProfileMorphingLoader.setLoading(false)
            return
        }

        artistProfileUi.tvArtistProfileName.text = profile.artistName
        artistProfileUi.tvArtistProfileOrigin.text = profile.origin.labelEs

        val avatarUri = profile.artworkUri?.toUri()
        artistProfileUi.ivArtistAvatar.load(avatarUri) {
            size(240, 240)
            crossfade(200)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        val bannerUri = (profile.bannerUri ?: profile.artworkUri)?.toUri()
        artistProfileUi.ivArtistHeroBackdrop.load(bannerUri) {
            crossfade(240)
            transformations(blurTransformation)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }

        artistProfileUi.artistProfileMorphingLoader.visibility =
            if (profile.isLoading) View.VISIBLE else View.GONE
        artistProfileUi.artistProfileMorphingLoader.setLoading(profile.isLoading)

        val hasReleases = profile.releases.isNotEmpty()
        artistProfileUi.tvArtistReleasesHeader.visibility = if (hasReleases) View.VISIBLE else View.GONE
        artistProfileUi.rvArtistReleases.visibility = if (hasReleases) View.VISIBLE else View.GONE
        artistReleasesAdapter.submitList(profile.releases)

        val hasTracks = profile.topTracks.isNotEmpty()
        artistProfileUi.artistTopSongsHeaderRow.visibility = if (hasTracks) View.VISIBLE else View.GONE
        artistProfileUi.rvArtistTopTracks.visibility = if (hasTracks) View.VISIBLE else View.GONE
        artistProfileUi.btnArtistShowAllSongs.apply {
            visibility = if (profile.shouldShowAllButton) View.VISIBLE else View.GONE
            isEnabled = !profile.isLoadingAllTracks
            alpha = if (profile.isLoadingAllTracks) 0.72f else 1f
            text = when {
                profile.isLoadingAllTracks -> getString(R.string.artist_profile_loading_all)
                profile.showAllTracks -> getString(R.string.artist_profile_show_less)
                else -> getString(R.string.artist_profile_show_all)
            }
        }
        artistTopTracksAdapter.submitList(profile.displayedTracks)

        artistProfileUi.btnArtistPlay.isEnabled = hasTracks
        artistProfileUi.btnArtistShuffle.isEnabled = hasTracks

        artistProfileUi.tvArtistEmptyState.visibility =
            if (!profile.isLoading && !hasTracks && !hasReleases) View.VISIBLE else View.GONE
        if (!profile.errorMessage.isNullOrBlank()) {
            artistProfileUi.tvArtistEmptyState.text = profile.errorMessage
        } else {
            artistProfileUi.tvArtistEmptyState.text = getString(R.string.artist_profile_empty_tracks)
        }
    }

    private fun renderRecommendations(recState: RemoteLoadState<List<RecommendedPlaylist>>) {
        val isOfflineError = recState is RemoteLoadState.Error
        val offlineVis = if (isOfflineError) View.VISIBLE else View.GONE
        homeUi.ivGenreRockOffline.visibility = offlineVis
        homeUi.ivGenrePopOffline.visibility = offlineVis
        homeUi.ivGenreElecOffline.visibility = offlineVis
        homeUi.ivGenreGamingOffline.visibility = offlineVis

        when (recState) {
            RemoteLoadState.Idle -> {
                homeUi.recLoadingContainer.visibility = View.GONE
                homeUi.recMorphingLoader.setLoading(false)
                homeUi.recStatusContainer.visibility = View.GONE
                homeUi.rvRecommendations.visibility = View.GONE
            }
            is RemoteLoadState.Loading -> {
                homeUi.recStatusContainer.visibility = View.GONE
                homeUi.rvRecommendations.visibility = View.GONE
                homeUi.recLoadingContainer.visibility = View.VISIBLE
                homeUi.recMorphingLoader.setLoading(true)
            }
            is RemoteLoadState.Success -> {
                homeUi.recLoadingContainer.visibility = View.GONE
                homeUi.recMorphingLoader.setLoading(false)
                homeUi.recStatusContainer.visibility = View.GONE
                homeUi.rvRecommendations.visibility = View.VISIBLE
                recommendationsAdapter.submitList(recState.data)
            }
            is RemoteLoadState.Empty -> {
                homeUi.recLoadingContainer.visibility = View.GONE
                homeUi.recMorphingLoader.setLoading(false)
                homeUi.rvRecommendations.visibility = View.GONE
                homeUi.recStatusContainer.visibility = View.VISIBLE
                homeUi.tvRecStatusMessage.text = getString(R.string.home_rec_empty)
                homeUi.btnRecRetry.visibility = View.GONE
            }
            is RemoteLoadState.Error -> {
                homeUi.recLoadingContainer.visibility = View.GONE
                homeUi.recMorphingLoader.setLoading(false)
                homeUi.rvRecommendations.visibility = View.GONE
                homeUi.recStatusContainer.visibility = View.VISIBLE
                homeUi.tvRecStatusMessage.text = recState.error.userMessage
                homeUi.btnRecRetry.visibility = if (recState.canRetry) View.VISIBLE else View.GONE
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
            if (viewModel.uiState.value.theme.reduceAnimations) {
                overlay.alpha = 1f
                overlay.visibility = View.VISIBLE
            } else {
                overlay.alpha = 0f
                overlay.visibility = View.VISIBLE
                overlay.animate()
                    .alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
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

    private fun applyPlayerExpansionState(expanded: Boolean, reduceAnimations: Boolean) {
        if (!expanded && isAmbientModeActive) {
            exitAmbientMode()
        }
        updateAmbientPromptVisibility()
        updateBackCallbackState()
        if (renderedExpandedState == expanded) return

        val isInitialRender = renderedExpandedState == null
        renderedExpandedState = expanded

        val overlay = binding.fullPlayerOverlay
        val homeRoot = homeUi.homeContainer
        overlay.animate().cancel()
        homeRoot.animate().cancel()
        style4MorphAnimator?.cancel()

        val isStyle4 = viewModel.uiState.value.theme.playerStyle == PlayerVisualStyle.STYLE_FOUR_TECHNICAL

        if (isInitialRender || reduceAnimations) {
            isPlayerTransitionAnimating = false
            resetStyle4MorphOutline()
            overlay.setLayerType(View.LAYER_TYPE_NONE, null)
            homeRoot.setLayerType(View.LAYER_TYPE_NONE, null)
            overlay.visibility = if (expanded) View.VISIBLE else View.GONE
            overlay.alpha = if (expanded) 1f else 0f
            overlay.translationY = 0f
            overlay.scaleX = 1f
            overlay.scaleY = 1f
            homeRoot.scaleX = 1f
            homeRoot.scaleY = 1f
            homeRoot.alpha = 1f
            return
        }

        if (isStyle4) {
            isPlayerTransitionAnimating = true
            homeRoot.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            homeRoot.scaleX = 1f
            homeRoot.scaleY = 1f
            homeRoot.alpha = 1f
            if (expanded) {
                captureMiniPlayerTargetRects()
                overlay.visibility = View.VISIBLE
                overlay.alpha = 0.001f
                overlay.doOnPreDraw {
                    if (renderedExpandedState != true) return@doOnPreDraw
                    overlay.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    applyStyle4MorphProgress(1f)
                    animateStyle4MorphTo(
                        targetProgress = 0f,
                        durationMs = 300L,
                        onEnd = {
                            resetStyle4MorphOutline()
                            finishPlayerTransition()
                        }
                    )
                }
            } else {
                overlay.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                animateStyle4MorphTo(
                    targetProgress = 1f,
                    durationMs = 250L,
                    onEnd = {
                        if (renderedExpandedState == false) {
                            overlay.visibility = View.GONE
                            overlay.alpha = 1f
                            resetStyle4MorphOutline()
                        }
                        finishPlayerTransition()
                    }
                )
            }
            return
        }

        resetStyle4MorphOutline()
        val rootHeight = (binding.playerRoot.height.takeIf { it > 0 }
            ?: resources.displayMetrics.heightPixels).toFloat()
        val miniBarTop = homeUi.miniPlayerBar.top.takeIf { it > 0 }?.toFloat()
            ?: lastMiniPlayerTopY.takeIf { it > 0f }
            ?: (rootHeight * 0.80f)
        val originTranslationY = miniBarTop.coerceIn(rootHeight * 0.50f, rootHeight * 0.88f)

        isPlayerTransitionAnimating = true

        if (expanded) {
            overlay.visibility = View.VISIBLE
            overlay.alpha = 0.001f
            overlay.doOnPreDraw {
                if (renderedExpandedState != true) return@doOnPreDraw
                overlay.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                homeRoot.setLayerType(View.LAYER_TYPE_HARDWARE, null)

                overlay.translationY = originTranslationY
                overlay.scaleX = 0.93f
                overlay.scaleY = 0.93f
                overlay.alpha = 0.14f

                homeRoot.animate()
                    .scaleX(0.96f)
                    .scaleY(0.96f)
                    .alpha(0.45f)
                    .setDuration(300L)
                    .setInterpolator(fluidMotionInterpolator)
                    .start()

                overlay.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(310L)
                    .setInterpolator(fluidMotionInterpolator)
                    .withEndAction { finishPlayerTransition() }
                    .start()
            }
        } else {
            overlay.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            homeRoot.setLayerType(View.LAYER_TYPE_HARDWARE, null)

            homeRoot.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(260L)
                .setInterpolator(fluidMotionInterpolator)
                .start()

            overlay.animate()
                .alpha(0f)
                .translationY(originTranslationY)
                .scaleX(0.93f)
                .scaleY(0.93f)
                .setDuration(260L)
                .setInterpolator(fluidMotionInterpolator)
                .withEndAction {
                    if (renderedExpandedState == false) {
                        overlay.visibility = View.GONE
                        overlay.translationY = 0f
                        overlay.scaleX = 1f
                        overlay.scaleY = 1f
                        overlay.alpha = 1f
                    }
                    finishPlayerTransition()
                }
                .start()
        }
    }

    private fun captureMiniPlayerTargetRects() {
        val miniBar = homeUi.miniPlayerBar
        val root = binding.playerRoot
        if (miniBar.width <= 0 || miniBar.height <= 0 || root.width <= 0 || root.height <= 0) return
        val rootLoc = IntArray(2)
        val miniLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        miniBar.getLocationInWindow(miniLoc)
        val left = (miniLoc[0] - rootLoc[0]).toFloat()
        val top = (miniLoc[1] - rootLoc[1]).toFloat()
        cachedMiniPlayerRectInRoot = RectF(left, top, left + miniBar.width, top + miniBar.height)

        val art = homeUi.miniArtworkFrame
        if (art.width > 0 && art.height > 0) {
            val artLoc = IntArray(2)
            art.getLocationInWindow(artLoc)
            val artLeft = (artLoc[0] - rootLoc[0]).toFloat()
            val artTop = (artLoc[1] - rootLoc[1]).toFloat()
            cachedMiniArtRectInRoot = RectF(artLeft, artTop, artLeft + art.width, artTop + art.height)
        }
    }

    private fun resolveStyle4TargetRects(overlayW: Float, overlayH: Float): Pair<RectF, RectF> {
        val density = resources.displayMetrics.density
        val cardRect = cachedMiniPlayerRectInRoot?.takeIf { it.width() > 40f && it.height() > 24f }
            ?: run {
                val h = 64f * density
                val marginH = 16f * density
                val top = lastMiniPlayerTopY.takeIf { it > 0f } ?: (overlayH - h - 84f * density)
                RectF(marginH, top, (overlayW - marginH).coerceAtLeast(marginH + 120f), top + h)
            }
        val artRect = cachedMiniArtRectInRoot?.takeIf { it.width() > 16f && it.height() > 16f }
            ?: run {
                val artSize = 44f * density
                val artLeft = cardRect.left + 12f * density
                val artTop = cardRect.top + (cardRect.height() - artSize) * 0.5f
                RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
            }
        return cardRect to artRect
    }

    private fun applyStyle4MorphProgress(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        style4MorphProgress = p
        val overlay = binding.fullPlayerOverlay
        val density = resources.displayMetrics.density
        val overlayW = (overlay.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        val overlayH = (overlay.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()

        val (destCardRect, destArtRect) = resolveStyle4TargetRects(overlayW, overlayH)
        style4MorphClipRect.set(
            PlayerStyle4Controller.lerp(0f, destCardRect.left, p),
            PlayerStyle4Controller.lerp(0f, destCardRect.top, p),
            PlayerStyle4Controller.lerp(overlayW, destCardRect.right, p),
            PlayerStyle4Controller.lerp(overlayH, destCardRect.bottom, p)
        )
        style4MorphClipRadiusPx = PlayerStyle4Controller.lerp(0f, 22f * density, p)

        if (p > 0.001f) {
            if (overlay.outlineProvider !== style4MorphOutlineProvider) {
                overlay.outlineProvider = style4MorphOutlineProvider
            }
            overlay.clipToOutline = true
            overlay.invalidateOutline()
        } else {
            overlay.clipToOutline = false
            overlay.outlineProvider = ViewOutlineProvider.BACKGROUND
        }

        overlay.translationY = 0f
        overlay.scaleX = 1f
        overlay.scaleY = 1f
        overlay.alpha = PlayerStyle4Controller.computeStyle4OverlayAlpha(p)

        if (::style4Controller.isInitialized) {
            style4Controller.applyMorphProgress(
                progress = p,
                targetArtCenterXInOverlay = destArtRect.centerX(),
                targetArtCenterYInOverlay = destArtRect.centerY(),
                targetArtSizePx = destArtRect.width().coerceAtLeast(28f * density)
            )
        }
    }

    private fun animateStyle4MorphTo(
        targetProgress: Float,
        durationMs: Long,
        onEnd: () -> Unit
    ) {
        style4MorphAnimator?.cancel()
        val start = style4MorphProgress.coerceIn(0f, 1f)
        val end = targetProgress.coerceIn(0f, 1f)
        if (kotlin.math.abs(start - end) < 0.005f || durationMs <= 0L) {
            applyStyle4MorphProgress(end)
            onEnd()
            return
        }
        var cancelled = false
        style4MorphAnimator = ValueAnimator.ofFloat(start, end).apply {
            duration = durationMs
            interpolator = fluidMotionInterpolator
            addUpdateListener { anim ->
                applyStyle4MorphProgress(anim.animatedValue as Float)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled) {
                        onEnd()
                    }
                }
            })
            start()
        }
    }

    private fun resetStyle4MorphOutline() {
        style4MorphAnimator?.cancel()
        style4MorphProgress = 0f
        style4MorphClipRadiusPx = 0f
        binding.fullPlayerOverlay.apply {
            clipToOutline = false
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        if (::style4Controller.isInitialized) {
            style4Controller.resetMorphVisuals()
        }
    }

    private fun finishPlayerTransition() {
        isPlayerTransitionAnimating = false
        binding.fullPlayerOverlay.setLayerType(View.LAYER_TYPE_NONE, null)
        homeUi.homeContainer.setLayerType(View.LAYER_TYPE_NONE, null)
        if (hasDeferredRenderAfterTransition) {
            hasDeferredRenderAfterTransition = false
            renderState(viewModel.uiState.value)
        }
    }

    private fun setupOrientationListener() {
        orientationEventListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                val nextLandscape = OrientationTiltDetector.updateLandscapeLatch(
                    currentlyLandscape = isDeviceTiltedLandscape,
                    orientationDeg = orientation
                )
                if (nextLandscape == isDeviceTiltedLandscape) return
                isDeviceTiltedLandscape = nextLandscape
                if (!nextLandscape) {
                    ambientDismissedForCurrentTilt = false
                }
                updateAmbientPromptVisibility()
            }
        }
    }

    private fun updateAmbientPromptVisibility() {
        val state = viewModel.uiState.value
        val cfg = viewModel.ambientCustomConfig.value
        if (state.isPlayerExpanded &&
            isDeviceTiltedLandscape &&
            !isAmbientModeActive &&
            !ambientDismissedForCurrentTilt &&
            cfg.autoEnterOnLandscape
        ) {
            enterAmbientMode()
            return
        }
        val shouldShow = state.isPlayerExpanded &&
            isDeviceTiltedLandscape &&
            !isAmbientModeActive &&
            !ambientDismissedForCurrentTilt &&
            cfg.autoTiltPromptEnabled
        val prompt = binding.btnAmbientRotatePrompt
        if (shouldShow) {
            if (prompt.visibility != View.VISIBLE) {
                prompt.animate().cancel()
                prompt.alpha = 0f
                prompt.scaleX = 0.92f
                prompt.scaleY = 0.92f
                prompt.visibility = View.VISIBLE
                val dur = if (state.theme.reduceAnimations) 40L else 220L
                prompt.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(dur)
                    .setInterpolator(fluidMotionInterpolator)
                    .start()
            }
        } else if (prompt.visibility == View.VISIBLE) {
            prompt.animate().cancel()
            val dur = if (state.theme.reduceAnimations) 40L else 150L
            prompt.animate()
                .alpha(0f)
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(dur)
                .withEndAction { prompt.visibility = View.GONE }
                .start()
        }
    }

    private fun enterAmbientMode() {
        if (isAmbientModeActive) return
        isAmbientModeActive = true
        updateAmbientPromptVisibility()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val state = viewModel.uiState.value
        val palette = VeyraThemeResolver.resolve(this, state.theme)
        if (::ambientModeController.isInitialized) {
            ambientModeController.applyArtworkPalette(currentCoverArtworkPalette)
            ambientModeController.render(state, palette, isAmbientVisible = true)
            ambientModeController.renderAudioEffects(
                sound = viewModel.soundPreferences.value,
                fx = state.playback.audioEffectsState
            )
            ambientModeController.renderLyrics(viewModel.lyricsState.value, isAmbientVisible = true)
        }

        val root = binding.ambientModeInclude.root
        root.animate().cancel()
        root.alpha = 0f
        root.visibility = View.VISIBLE
        root.animate()
            .alpha(1f)
            .setDuration(if (state.theme.reduceAnimations) 40L else 220L)
            .setInterpolator(fluidMotionInterpolator)
            .start()
        updateBackCallbackState()
    }

    private fun exitAmbientMode() {
        if (!isAmbientModeActive) return
        isAmbientModeActive = false
        ambientDismissedForCurrentTilt = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        val state = viewModel.uiState.value
        val root = binding.ambientModeInclude.root
        root.animate().cancel()
        root.animate()
            .alpha(0f)
            .setDuration(if (state.theme.reduceAnimations) 40L else 180L)
            .withEndAction {
                if (!isAmbientModeActive) {
                    root.visibility = View.GONE
                    root.alpha = 1f
                    if (::ambientModeController.isInitialized) {
                        ambientModeController.onExitCleanup()
                    }
                }
            }
            .start()
        updateAmbientPromptVisibility()
        updateBackCallbackState()
    }

    private fun executeAmbientAction(action: AmbientAction) {
        when (action) {
            AmbientAction.NONE -> Unit
            AmbientAction.PLAY_PAUSE -> viewModel.togglePlayPause()
            AmbientAction.NEXT_TRACK -> viewModel.skipNext()
            AmbientAction.PREV_TRACK -> viewModel.skipPrevious()
            AmbientAction.TOGGLE_EQ -> {
                if (::ambientModeController.isInitialized && isAmbientModeActive) {
                    val isCurrentlyOpen = binding.ambientModeInclude.ambientEqOverlay.visibility == View.VISIBLE
                    ambientModeController.setEqualizerOverlayVisible(!isCurrentlyOpen)
                } else {
                    showAudioEffectsSheet(startOnEqualizer = true)
                }
            }
            AmbientAction.TOGGLE_LYRICS -> {
                if (::ambientModeController.isInitialized && isAmbientModeActive) {
                    ambientModeController.toggleLyricsExpanded()
                } else {
                    setLyricsOverlayVisible(!isLyricsVisible)
                }
            }
            AmbientAction.TOGGLE_FAVORITE -> viewModel.toggleFavoriteCurrentTrack()
            AmbientAction.TOGGLE_CROSSFADE -> {
                val nextEnabled = !viewModel.soundPreferences.value.crossfadeEnabled
                viewModel.setCrossfadeEnabled(nextEnabled)
                val status = if (nextEnabled) "ON" else "OFF"
                Snackbar.make(
                    binding.root,
                    "${getString(R.string.crossfade_title)}: $status",
                    Snackbar.LENGTH_SHORT
                ).show()
            }
            AmbientAction.SEEK_FORWARD_10 -> viewModel.seekBy(10_000L)
            AmbientAction.SEEK_BACK_10 -> viewModel.seekBy(-10_000L)
            AmbientAction.TOGGLE_SHUFFLE -> viewModel.toggleShuffle()
            AmbientAction.VOLUME_UP -> adjustMediaVolumeBySteps(1)
            AmbientAction.VOLUME_DOWN -> adjustMediaVolumeBySteps(-1)
            AmbientAction.EXIT_AMBIENT -> exitAmbientMode()
        }
    }

    private fun adjustMediaVolumeBySteps(steps: Int) {
        if (steps == 0) return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVol <= 0) return
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = (current + steps).coerceIn(0, maxVol)
        if (target != current) {
            audioManager.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                target,
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    private fun applyDynamicAmbientPalette(target: ArtworkAmbientPalette) {
        if (!viewModel.uiState.value.theme.dynamicBackground) {
            val palette = VeyraThemeResolver.resolve(this, viewModel.uiState.value.theme)
            applyDynamicBackgroundSetting(enabled = false, palette = palette)
            return
        }
        if (currentAmbientPalette == target) {
            applyAmbientGradientDrawable(target)
            return
        }
        if (viewModel.uiState.value.theme.reduceAnimations) {
            currentAmbientPalette = target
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

        binding.viewPlayerAmbientOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(base, mid, bottomOpaque, bottomOpaque)
        )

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
        if (::style3Controller.isInitialized) {
            style3Controller.applyAmbientPalette(palette)
        }
    }

    private fun applyDisplayMode(mode: VeyraDisplayMode) {
        if (lastAppliedDisplayMode == mode) return
        lastAppliedDisplayMode = mode
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        when (mode) {
            VeyraDisplayMode.NORMAL -> controller.show(WindowInsetsCompat.Type.systemBars())
            VeyraDisplayMode.FULLSCREEN -> {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        ViewCompat.requestApplyInsets(binding.playerRoot)
    }

    private fun updateCacheUsageLabel() {
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                CacheManager.getCacheSizeBytes(this@PlayerActivity)
            }
            val formatted = Formatter.formatShortFileSize(this@PlayerActivity, bytes)
            homeUi.tvCacheUsage.text = getString(R.string.settings_cache_usage, formatted)
        }
    }

    private fun showEditUserNameDialog() {
        val density = resources.displayMetrics.density
        val padPx = (20f * density).toInt()
        val currentName = viewModel.uiState.value.theme.userName
        val palette = VeyraThemeResolver.resolve(this, viewModel.uiState.value.theme)
        val input = TextInputEditText(this).apply {
            setText(currentName)
            setSelection(currentName.length)
            setTextColor(palette.textPrimary)
            setPadding(padPx, (14f * density).toInt(), padPx, (14f * density).toInt())
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_edit_name_title)
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val entered = input.text?.toString()?.trim().orEmpty()
                if (entered.isNotBlank()) {
                    viewModel.setUserDisplayName(entered)
                }
            }
            .show()
    }

    private fun showStorageDialog() {
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                CacheManager.getCacheSizeBytes(this@PlayerActivity)
            }
            val formatted = Formatter.formatShortFileSize(this@PlayerActivity, bytes)
            val actions = arrayOf(
                getString(R.string.action_scan_local_button),
                getString(R.string.cache_clear)
            )
            MaterialAlertDialogBuilder(this@PlayerActivity)
                .setTitle("${getString(R.string.settings_row_storage)} · $formatted")
                .setItems(actions) { _, which ->
                    when (which) {
                        0 -> requestOrScanLocalAudio()
                        1 -> {
                            viewModel.clearAudioCache()
                            updateCacheUsageLabel()
                            Snackbar.make(
                                binding.root,
                                getString(R.string.cache_cleared_feedback),
                                Snackbar.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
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
        adapter.updateDownloadProgress(viewModel.downloadProgress.value)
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

        var lastFormattedCacheSize: String? = null
        fun renderSheetCacheStatus(sizeLabel: String?) {
            val isDownloadingNow = track.id in viewModel.downloadingTrackIds.value
            val dlFraction = viewModel.downloadProgress.value[track.id]
            val latestTrack = viewModel.uiState.value.allTracks.firstOrNull { it.id == track.id } ?: track
            val isCachedNow = latestTrack.isCachedOffline
            val isLocalNow = latestTrack.sourceType == AudioSourceType.LOCAL
            sheet.ivOptCacheIcon.setImageResource(
                if ((isLocalNow || isCachedNow) && !isDownloadingNow) R.drawable.ic_check
                else R.drawable.ic_download
            )
            sheet.ivOptCacheIcon.imageTintList = ColorStateList.valueOf(
                if (isCachedNow || isDownloadingNow) palette.accent else Color.WHITE
            )
            sheet.tvOptCacheSub.text = when {
                isLocalNow -> getString(R.string.style2_menu_local_available)
                isDownloadingNow -> {
                    val pct = ((dlFraction ?: 0f) * 100f).toInt().coerceIn(0, 99)
                    if (pct > 0) "Descargando · $pct%" else getString(R.string.player_option_download_busy)
                }
                isCachedNow -> listOfNotNull(
                    getString(R.string.player_option_download_ready),
                    sizeLabel
                ).joinToString(" · ")
                else -> listOfNotNull(
                    getString(R.string.player_option_download_pending),
                    sizeLabel
                ).joinToString(" · ")
            }
            if (isDownloadingNow) {
                sheet.thinOptCacheProgress.visibility = View.VISIBLE
                sheet.thinOptCacheProgress.setColors(
                    trackColor = 0x44FFFFFF,
                    fillColor = palette.accent
                )
                sheet.thinOptCacheProgress.setProgress(dlFraction ?: 0.02f)
            } else {
                sheet.thinOptCacheProgress.visibility = View.GONE
            }
        }
        renderSheetCacheStatus(null)
        activeTrackOptionsSheetUpdater = {
            if (dialog.isShowing) {
                renderSheetCacheStatus(lastFormattedCacheSize)
            }
        }
        lifecycleScope.launch {
            val cacheBytes = withContext(Dispatchers.IO) {
                CacheManager.getCacheSizeBytes(this@PlayerActivity)
            }
            if (dialog.isShowing) {
                lastFormattedCacheSize = Formatter.formatShortFileSize(this@PlayerActivity, cacheBytes)
                renderSheetCacheStatus(lastFormattedCacheSize)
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
                openArtistProfileScreen(
                    artistName = track.artist,
                    browseId = null,
                    artworkUri = track.artworkUri
                )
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

        sheet.rowOptSongInfo.setOnClickListener {
            dialog.dismiss()
            showSongInfoSheet()
        }

        dialog.setOnDismissListener {
            activeTrackOptionsSheetUpdater = null
        }
        dialog.show()
    }

    private fun renderStyle1DownloadButton(track: Track?, @androidx.annotation.ColorInt accentColor: Int) {
        if (track == null) {
            binding.ivCachedStatus.setImageResource(R.drawable.ic_download)
            binding.ivCachedStatus.imageTintList = ColorStateList.valueOf(0x55FFFFFF)
            binding.ivCachedStatus.isEnabled = false
            binding.thinStyle1DownloadProgress.visibility = View.GONE
            return
        }
        binding.ivCachedStatus.isEnabled = true
        val progress = viewModel.downloadProgress.value[track.id]
        val isDownloading = track.id in viewModel.downloadingTrackIds.value || progress != null
        val isAvailableOffline = track.sourceType == AudioSourceType.LOCAL || track.isCachedOffline
        binding.ivCachedStatus.setImageResource(
            if (isAvailableOffline && !isDownloading) R.drawable.ic_check else R.drawable.ic_download
        )
        binding.ivCachedStatus.imageTintList = ColorStateList.valueOf(
            when {
                isDownloading || isAvailableOffline -> accentColor
                else -> 0x7AF2F4F3
            }
        )
        if (isDownloading) {
            binding.thinStyle1DownloadProgress.visibility = View.VISIBLE
            binding.thinStyle1DownloadProgress.setColors(
                trackColor = 0x44FFFFFF,
                fillColor = accentColor
            )
            binding.thinStyle1DownloadProgress.setProgress(progress ?: 0.02f)
        } else {
            binding.thinStyle1DownloadProgress.visibility = View.GONE
        }
    }

    private fun showSongInfoSheet() {
        if (activeSongInfoDialog?.isShowing == true) return
        val track = viewModel.uiState.value.currentTrack ?: return
        val dialog = BottomSheetDialog(this, R.style.Theme_Vixy_SongInfoBottomSheetDialog)
        val sheet = BottomSheetSongInfoBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        dialog.window?.setDimAmount(0.76f)
        dialog.behavior.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isDraggable = true
        }

        sheet.ivSongInfoArtwork.load(track.parsedArtworkUri()) {
            crossfade(160)
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        sheet.tvSongInfoTitle.text = track.title
        sheet.tvSongInfoArtist.text = track.artist
        sheet.btnSongInfoClose.setOnClickListener { dialog.dismiss() }

        sheet.tvSongInfoYear.text = getString(R.string.song_info_year_fmt, "…")
        sheet.tvSongInfoCodec.text = getString(
            R.string.song_info_codec_fmt,
            TrackMetadataInspector.resolveCodecLabel(track.codec, null, null)
        )
        sheet.tvSongInfoBitrate.text = getString(
            R.string.song_info_bitrate_fmt,
            TrackMetadataInspector.formatBitrate(track.bitrateKbps)
        )
        sheet.tvSongInfoSize.text = getString(R.string.song_info_size_fmt, "…")
        sheet.tvSongInfoLocalPath.text = getString(R.string.song_info_loading)

        lifecycleScope.launch {
            val info = TrackMetadataInspector.inspect(this@PlayerActivity, track)
            if (!dialog.isShowing) return@launch
            sheet.tvSongInfoYear.text = getString(R.string.song_info_year_fmt, info.year)
            sheet.tvSongInfoCodec.text = getString(R.string.song_info_codec_fmt, info.codec)
            sheet.tvSongInfoBitrate.text = getString(R.string.song_info_bitrate_fmt, info.bitrate)
            sheet.tvSongInfoSize.text = getString(R.string.song_info_size_fmt, info.fileSize)
            sheet.tvSongInfoLocalPath.text = info.localPath
            sheet.tvSongInfoLocalPath.setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Vixy track path", info.localPath))
                Snackbar.make(sheet.root, getString(R.string.song_info_path_copied), Snackbar.LENGTH_SHORT).show()
            }
        }

        dialog.setOnDismissListener {
            if (activeSongInfoDialog === dialog) {
                activeSongInfoDialog = null
            }
        }
        activeSongInfoDialog = dialog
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
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED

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

        val eqBandSeekBars = listOf(
            sheet.seekEqBand0,
            sheet.seekEqBand1,
            sheet.seekEqBand2,
            sheet.seekEqBand3,
            sheet.seekEqBand4
        )
        val eqBandValueLabels = listOf(
            sheet.tvEqGain0,
            sheet.tvEqGain1,
            sheet.tvEqGain2,
            sheet.tvEqGain3,
            sheet.tvEqGain4
        )
        val bandLabels = com.vixy.audio.dsp.AudioDspConfig.DEFAULT_BAND_LABELS
        val secondaryTextColor = getColor(R.color.vixy_text_secondary)

        fun gainToProgress(gainDb: Float): Int {
            val min = com.vixy.audio.dsp.AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB
            val max = com.vixy.audio.dsp.AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB
            return kotlin.math.round((gainDb.coerceIn(min, max) - min) * 10f)
                .toInt()
                .coerceIn(0, 160)
        }

        fun progressToGain(progress: Int): Float {
            val raw = (progress - 80) / 10f
            return if (kotlin.math.abs(raw) <= 0.2f) 0f else raw
        }

        fun renderBandGainLabel(label: TextView, gainDb: Float) {
            val clean = if (kotlin.math.abs(gainDb) < 0.05f) 0f else gainDb
            label.text = if (clean == 0f) {
                "0.0 dB"
            } else {
                String.format(java.util.Locale.US, "%+.1f dB", clean)
            }
            label.setTextColor(if (clean != 0f) palette.accent else secondaryTextColor)
        }

        eqBandSeekBars.forEachIndexed { idx, seekBar ->
            seekBar.progressTintList = ColorStateList.valueOf(palette.accent)
            seekBar.thumbTintList = ColorStateList.valueOf(Color.WHITE)
            seekBar.contentDescription = getString(
                R.string.dsp_band_cd_fmt,
                bandLabels.getOrElse(idx) { "" }
            )
        }
        sheet.seekBassBoostStrength.progressTintList = ColorStateList.valueOf(palette.accent)
        sheet.seekBassBoostStrength.thumbTintList = ColorStateList.valueOf(Color.WHITE)
        sheet.seekSheetCrossfade.progressTintList = ColorStateList.valueOf(palette.accent)
        sheet.seekSheetCrossfade.thumbTintList = ColorStateList.valueOf(Color.WHITE)
        sheet.btnResetEqualizer.setTextColor(palette.accent)

        var isSyncingDsp = false
        var activeDraggingBandIndex: Int? = null
        var isDraggingBassStrength = false
        var isDraggingSheetCrossfade = false

        fun syncDspSheetState() {
            val currentDsp = viewModel.soundPreferences.value
            val fx = viewModel.uiState.value.playback.audioEffectsState
            val activePreset = if (fx.hasValidSession) {
                fx.enhancerPresetApplied
            } else {
                currentDsp.dspPreset
            }
            val dspChipId = when (activePreset) {
                com.vixy.audio.dsp.VixyDspPreset.EQUILIBRADO -> R.id.chipDspEquilibrado
                com.vixy.audio.dsp.VixyDspPreset.ACTITUD -> R.id.chipDspActitud
                com.vixy.audio.dsp.VixyDspPreset.CLARIDAD -> R.id.chipDspClaridad
                com.vixy.audio.dsp.VixyDspPreset.POP -> R.id.chipDspPop
                com.vixy.audio.dsp.VixyDspPreset.ROCK -> R.id.chipDspRock
                com.vixy.audio.dsp.VixyDspPreset.ELECTRONICA -> R.id.chipDspElectronica
                com.vixy.audio.dsp.VixyDspPreset.CUSTOM -> R.id.chipDspCustom
                com.vixy.audio.dsp.VixyDspPreset.NEUTRO -> R.id.chipDspNeutro
            }
            isSyncingDsp = true
            if (sheet.chipGroupDspPresets.checkedChipId != dspChipId) {
                sheet.chipGroupDspPresets.check(dspChipId)
            }
            val enhancerSupported = !fx.hasValidSession || fx.enhancerSupported
            listOf(
                sheet.chipDspEquilibrado,
                sheet.chipDspActitud,
                sheet.chipDspClaridad,
                sheet.chipDspPop,
                sheet.chipDspRock,
                sheet.chipDspElectronica,
                sheet.chipDspCustom
            ).forEach { chip ->
                chip.isEnabled = enhancerSupported
                chip.alpha = if (enhancerSupported) 1f else 0.45f
            }

            val bandGains = if (fx.hasValidSession && fx.enhancerApplied && fx.bandGainsDbApplied.size == 5) {
                fx.bandGainsDbApplied
            } else {
                currentDsp.effectiveBandGainsDb()
            }
            eqBandSeekBars.forEachIndexed { idx, seekBar ->
                seekBar.isEnabled = enhancerSupported
                seekBar.alpha = if (enhancerSupported) 1f else 0.45f
                if (activeDraggingBandIndex != idx) {
                    val gainDb = bandGains.getOrElse(idx) { 0f }
                    val targetProgress = gainToProgress(gainDb)
                    if (seekBar.progress != targetProgress) {
                        seekBar.progress = targetProgress
                    }
                    renderBandGainLabel(eqBandValueLabels[idx], gainDb)
                }
            }

            sheet.tvDspPresetSummary.text = if (fx.hasValidSession && !fx.enhancerSupported) {
                getString(R.string.dsp_status_unsupported)
            } else {
                activePreset.summaryEs
            }

            val normChecked = if (fx.hasValidSession) fx.normalizerApplied else currentDsp.smartNormalizationEnabled
            val normEnabled = !fx.hasValidSession || fx.normalizerSupported || normChecked
            if (sheet.switchSheetNormalizer.isChecked != normChecked) {
                sheet.switchSheetNormalizer.isChecked = normChecked
            }
            sheet.switchSheetNormalizer.isEnabled = normEnabled
            sheet.switchSheetNormalizer.alpha = if (normEnabled) 1f else 0.45f

            val bassChecked = if (fx.hasValidSession) fx.bassBoostApplied else currentDsp.bassBoostEnabled
            val bassEnabled = !fx.hasValidSession || fx.bassBoostSupported || bassChecked
            if (sheet.switchSheetBassBoost.isChecked != bassChecked) {
                sheet.switchSheetBassBoost.isChecked = bassChecked
            }
            sheet.switchSheetBassBoost.isEnabled = bassEnabled
            sheet.switchSheetBassBoost.alpha = if (bassEnabled) 1f else 0.45f
            sheet.seekBassBoostStrength.isEnabled = bassEnabled
            sheet.seekBassBoostStrength.alpha = if (bassEnabled) {
                if (bassChecked) 1f else 0.65f
            } else {
                0.45f
            }

            if (!isDraggingBassStrength) {
                val strengthVal = currentDsp.bassBoostStrength.coerceIn(
                    0,
                    com.vixy.audio.dsp.AudioDspConfig.MAX_BASS_BOOST_STRENGTH
                )
                if (sheet.seekBassBoostStrength.progress != strengthVal) {
                    sheet.seekBassBoostStrength.progress = strengthVal
                }
                val pct = kotlin.math.round(strengthVal / 10f).toInt()
                sheet.tvBassStrengthValue.text = getString(R.string.dsp_bass_percent_fmt, pct)
                sheet.tvBassStrengthValue.setTextColor(
                    if (bassChecked) palette.accent else secondaryTextColor
                )
            }

            if (sheet.switchSheetCrossfade.isChecked != currentDsp.crossfadeEnabled) {
                sheet.switchSheetCrossfade.isChecked = currentDsp.crossfadeEnabled
            }
            sheet.seekSheetCrossfade.alpha = if (currentDsp.crossfadeEnabled) 1f else 0.58f
            if (!isDraggingSheetCrossfade) {
                val sec = currentDsp.crossfadeSeconds.coerceIn(1, 20)
                val targetProgress = (sec - 1).coerceIn(0, 19)
                if (sheet.seekSheetCrossfade.progress != targetProgress) {
                    sheet.seekSheetCrossfade.progress = targetProgress
                }
                sheet.tvSheetCrossfadeValue.text = if (currentDsp.crossfadeEnabled) {
                    getString(R.string.crossfade_seconds_fmt, sec)
                } else {
                    getString(R.string.crossfade_off_badge)
                }
                sheet.tvSheetCrossfadeValue.setTextColor(
                    if (currentDsp.crossfadeEnabled) palette.accent else secondaryTextColor
                )
            }

            sheet.tvDspSessionStatus.text = if (!fx.hasValidSession) {
                getString(R.string.dsp_sheet_status_waiting)
            } else {
                val enhLabel = when {
                    !fx.enhancerSupported -> "N/D"
                    fx.enhancerApplied -> fx.enhancerPresetApplied.labelEs
                    else -> com.vixy.audio.dsp.VixyDspPreset.NEUTRO.labelEs
                }
                val normLabel = when {
                    !fx.normalizerSupported -> "N/D"
                    fx.normalizerApplied -> "Activo"
                    else -> "Off"
                }
                val bassLabel = when {
                    !fx.bassBoostSupported -> "N/D"
                    fx.bassBoostApplied -> "${kotlin.math.round(fx.bassBoostStrengthApplied / 10f).toInt()}%"
                    else -> "Off"
                }
                getString(
                    R.string.dsp_sheet_status_active_fmt,
                    fx.audioSessionId,
                    enhLabel,
                    normLabel,
                    bassLabel
                )
            }
            isSyncingDsp = false
        }

        syncDspSheetState()
        activeAudioEffectsSheetUpdater = { syncDspSheetState() }
        dialog.setOnDismissListener { activeAudioEffectsSheetUpdater = null }

        sheet.chipGroupDspPresets.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingDsp) return@setOnCheckedStateChangeListener
            val preset = when (checkedIds.firstOrNull()) {
                R.id.chipDspEquilibrado -> com.vixy.audio.dsp.VixyDspPreset.EQUILIBRADO
                R.id.chipDspActitud -> com.vixy.audio.dsp.VixyDspPreset.ACTITUD
                R.id.chipDspClaridad -> com.vixy.audio.dsp.VixyDspPreset.CLARIDAD
                R.id.chipDspPop -> com.vixy.audio.dsp.VixyDspPreset.POP
                R.id.chipDspRock -> com.vixy.audio.dsp.VixyDspPreset.ROCK
                R.id.chipDspElectronica -> com.vixy.audio.dsp.VixyDspPreset.ELECTRONICA
                R.id.chipDspCustom -> com.vixy.audio.dsp.VixyDspPreset.CUSTOM
                else -> com.vixy.audio.dsp.VixyDspPreset.NEUTRO
            }
            sheet.tvDspPresetSummary.text = preset.summaryEs
            viewModel.setDspPreset(preset)
        }

        sheet.btnResetEqualizer.setOnClickListener {
            viewModel.resetEqualizer()
        }

        eqBandSeekBars.forEachIndexed { idx, seekBar ->
            var lastBandDispatchMs = 0L
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || isSyncingDsp) return
                    val gainDb = progressToGain(progress)
                    renderBandGainLabel(eqBandValueLabels[idx], gainDb)
                    isSyncingDsp = true
                    if (sheet.chipGroupDspPresets.checkedChipId != R.id.chipDspCustom) {
                        sheet.chipGroupDspPresets.check(R.id.chipDspCustom)
                    }
                    sheet.tvDspPresetSummary.text = com.vixy.audio.dsp.VixyDspPreset.CUSTOM.summaryEs
                    isSyncingDsp = false

                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastBandDispatchMs >= 35L) {
                        lastBandDispatchMs = now
                        viewModel.setEqualizerBandGain(idx, gainDb)
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    activeDraggingBandIndex = idx
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    activeDraggingBandIndex = null
                    val gainDb = progressToGain(sb?.progress ?: 80)
                    renderBandGainLabel(eqBandValueLabels[idx], gainDb)
                    viewModel.setEqualizerBandGain(idx, gainDb)
                }
            })
        }

        var lastBassDispatchMs = 0L
        sheet.seekBassBoostStrength.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingDsp) return
                val pct = kotlin.math.round(progress / 10f).toInt()
                sheet.tvBassStrengthValue.text = getString(R.string.dsp_bass_percent_fmt, pct)
                sheet.tvBassStrengthValue.setTextColor(
                    if (progress > 0) palette.accent else secondaryTextColor
                )
                if (progress > 0 && !sheet.switchSheetBassBoost.isChecked) {
                    isSyncingDsp = true
                    sheet.switchSheetBassBoost.isChecked = true
                    isSyncingDsp = false
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastBassDispatchMs >= 35L) {
                    lastBassDispatchMs = now
                    viewModel.setBassBoostStrength(progress, autoEnable = true)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isDraggingBassStrength = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isDraggingBassStrength = false
                val finalStrength = seekBar?.progress ?: 0
                viewModel.setBassBoostStrength(finalStrength, autoEnable = true)
            }
        })

        sheet.switchSheetNormalizer.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingDsp) return@setOnCheckedChangeListener
            viewModel.setSmartNormalizationEnabled(isChecked)
        }
        sheet.switchSheetBassBoost.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingDsp) return@setOnCheckedChangeListener
            viewModel.setBassBoostEnabled(isChecked)
        }
        sheet.switchSheetCrossfade.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingDsp) return@setOnCheckedChangeListener
            viewModel.setCrossfadeEnabled(isChecked)
        }
        var lastSheetCrossfadeDispatchMs = 0L
        sheet.seekSheetCrossfade.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingDsp) return
                val sec = (progress + 1).coerceIn(1, 20)
                sheet.tvSheetCrossfadeValue.text = getString(R.string.crossfade_seconds_fmt, sec)
                sheet.tvSheetCrossfadeValue.setTextColor(palette.accent)
                if (!sheet.switchSheetCrossfade.isChecked) {
                    isSyncingDsp = true
                    sheet.switchSheetCrossfade.isChecked = true
                    isSyncingDsp = false
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastSheetCrossfadeDispatchMs >= 40L) {
                    lastSheetCrossfadeDispatchMs = now
                    viewModel.setCrossfadeSeconds(sec, autoEnable = true)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isDraggingSheetCrossfade = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isDraggingSheetCrossfade = false
                val sec = ((seekBar?.progress ?: 5) + 1).coerceIn(1, 20)
                viewModel.setCrossfadeSeconds(sec, autoEnable = true)
            }
        })

        val currentTier = viewModel.soundPreferences.value.streamingQuality
        var isSyncingSheetQuality = true
        sheet.tvSheetQualitySubtitle.text = qualitySubtitleFor(currentTier)
        sheet.chipGroupSheetQuality.check(
            when (currentTier) {
                AudioQualityTier.LOW -> R.id.chipSheetQualityLow
                AudioQualityTier.STANDARD -> R.id.chipSheetQualityStandard
                AudioQualityTier.HIGH -> R.id.chipSheetQualityHigh
            }
        )
        isSyncingSheetQuality = false
        sheet.chipGroupSheetQuality.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingSheetQuality) return@setOnCheckedStateChangeListener
            val tier = when (checkedIds.firstOrNull()) {
                R.id.chipSheetQualityLow -> AudioQualityTier.LOW
                R.id.chipSheetQualityStandard -> AudioQualityTier.STANDARD
                else -> AudioQualityTier.HIGH
            }
            sheet.tvSheetQualitySubtitle.text = qualitySubtitleFor(tier)
            viewModel.setStreamingQuality(tier)
        }

        dialog.show()
    }

    private fun renderAudioEffectsSettingsUi(
        sound: com.example.data.preferences.VixySoundPreferencesState,
        fx: AudioEffectsAppliedState,
        reduceAnim: Boolean
    ) {
        val normChecked = if (fx.hasValidSession) fx.normalizerApplied else sound.smartNormalizationEnabled
        val normEnabled = !fx.hasValidSession || fx.normalizerSupported || normChecked
        homeUi.switchSoundLoudness.setReduceAnimations(reduceAnim)
        homeUi.switchSoundLoudness.setChecked(checked = normChecked, animate = !reduceAnim)
        homeUi.switchSoundLoudness.isEnabled = normEnabled
        homeUi.switchSoundLoudness.alpha = if (normEnabled) 1f else 0.45f
        homeUi.tvSoundLoudnessSub.text = when {
            fx.hasValidSession && !fx.normalizerSupported -> getString(R.string.dsp_status_unsupported)
            fx.hasValidSession && fx.normalizerApplied -> {
                val engineLabel = when (fx.normalizationMode) {
                    NormalizationEngineMode.DYNAMICS_PROCESSING -> "MBC"
                    NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK -> "Loudness"
                    NormalizationEngineMode.NONE -> "DSP"
                }
                getString(R.string.dsp_status_normalizer_active_fmt, fx.audioSessionId, engineLabel)
            }
            !fx.hasValidSession && sound.smartNormalizationEnabled -> getString(R.string.dsp_status_waiting_session)
            else -> getString(R.string.sound_loudness_subtitle)
        }

        val bassChecked = if (fx.hasValidSession) fx.bassBoostApplied else sound.bassBoostEnabled
        val bassEnabled = !fx.hasValidSession || fx.bassBoostSupported || bassChecked
        homeUi.switchSoundBassBoost.setReduceAnimations(reduceAnim)
        homeUi.switchSoundBassBoost.setChecked(checked = bassChecked, animate = !reduceAnim)
        homeUi.switchSoundBassBoost.isEnabled = bassEnabled
        homeUi.switchSoundBassBoost.alpha = if (bassEnabled) 1f else 0.45f
        homeUi.tvSoundBassSub.text = when {
            fx.hasValidSession && !fx.bassBoostSupported -> getString(R.string.dsp_status_unsupported)
            fx.hasValidSession && fx.bassBoostApplied ->
                getString(
                    R.string.dsp_status_bass_active_strength_fmt,
                    fx.audioSessionId,
                    kotlin.math.round(fx.bassBoostStrengthApplied / 10f).toInt()
                )
            !fx.hasValidSession && sound.bassBoostEnabled -> getString(R.string.dsp_status_waiting_session)
            else -> getString(R.string.sound_bass_subtitle)
        }

        val crossfadeOn = sound.crossfadeEnabled
        val crossfadeSec = sound.crossfadeSeconds.coerceIn(1, 20)
        isSyncingSettingsUi = true
        homeUi.switchSoundCrossfade.setReduceAnimations(reduceAnim)
        homeUi.switchSoundCrossfade.setChecked(checked = crossfadeOn, animate = !reduceAnim)
        if (!isDraggingSettingsCrossfade) {
            val targetProgress = (crossfadeSec - 1).coerceIn(0, 19)
            if (homeUi.seekSoundCrossfade.progress != targetProgress) {
                homeUi.seekSoundCrossfade.progress = targetProgress
            }
            homeUi.tvSoundCrossfadeValue.text = if (crossfadeOn) {
                getString(R.string.crossfade_seconds_fmt, crossfadeSec)
            } else {
                getString(R.string.crossfade_off_badge)
            }
            homeUi.tvSoundCrossfadeSub.text = if (crossfadeOn) {
                getString(R.string.crossfade_active_subtitle_fmt, crossfadeSec)
            } else {
                getString(R.string.crossfade_off_subtitle)
            }
        }
        val preloadOn = sound.preloadOnlineEnabled
        homeUi.switchSoundPreload.setReduceAnimations(reduceAnim)
        homeUi.switchSoundPreload.setChecked(checked = preloadOn, animate = !reduceAnim)
        homeUi.tvSoundPreloadSub.text = if (preloadOn) {
            getString(R.string.sound_preload_subtitle)
        } else {
            getString(R.string.sound_preload_off_subtitle)
        }
        isSyncingSettingsUi = false
        homeUi.seekSoundCrossfade.alpha = if (crossfadeOn) 1f else 0.55f
    }

    private fun renderSearchSourceSelector(
        mode: com.example.data.model.SearchSourceMode,
        palette: VeyraResolvedColors
    ) {
        val hintRes = when (mode) {
            com.example.data.model.SearchSourceMode.OPEN_CATALOG -> R.string.search_hint_open_catalog
            com.example.data.model.SearchSourceMode.YOUTUBE -> R.string.search_hint_youtube
            com.example.data.model.SearchSourceMode.AUDIUS -> R.string.search_hint_audius
        }
        searchUi.etInlineSearchQuery.setHint(hintRes)
        val activeBg = makeRoundedRectDrawable(palette.textPrimary, Color.TRANSPARENT, 20f)
        val activeTextColor = if (palette.isLightTheme) Color.WHITE else Color.BLACK

        val buttons = listOf(
            Triple(
                com.example.data.model.SearchSourceMode.OPEN_CATALOG,
                searchUi.btnSourceOpenCatalog,
                searchUi.tvSourceOpenCatalogLabel
            ),
            Triple(
                com.example.data.model.SearchSourceMode.YOUTUBE,
                searchUi.btnSourceYoutube,
                searchUi.tvSourceYoutubeLabel
            ),
            Triple(
                com.example.data.model.SearchSourceMode.AUDIUS,
                searchUi.btnSourceAudius,
                searchUi.tvSourceAudiusLabel
            )
        )
        buttons.forEach { (btnMode, container, label) ->
            if (btnMode == mode) {
                container.background = activeBg
                label.setTextColor(activeTextColor)
            } else {
                container.background = null
                label.setTextColor(palette.textSecondary)
            }
        }
    }

    private fun qualitySubtitleFor(tier: AudioQualityTier): String = when (tier) {
        AudioQualityTier.LOW -> getString(R.string.sound_quality_sub_low)
        AudioQualityTier.STANDARD -> getString(R.string.sound_quality_sub_standard)
        AudioQualityTier.HIGH -> getString(R.string.sound_quality_sub_high)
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
                2 -> {
                    if (viewModel.collectionDetail.value?.userPlaylistId == playlistId) {
                        viewModel.enqueueCollectionDetail()
                    } else {
                        viewModel.userPlaylists.value.firstOrNull { it.id == playlistId }?.let {
                            viewModel.enqueueUserPlaylist(it)
                        }
                    }
                }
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
        splashDismissRunnable?.let { binding.splashOverlay.removeCallbacks(it) }
        splashDismissRunnable = null
        binding.splashOverlay.animate().cancel()
        binding.ivSplashGif.stopPlayback()
        if (::navDockController.isInitialized) {
            navDockController.onDestroy()
        }
        if (::miniPlayerController.isInitialized) {
            miniPlayerController.onDestroy()
        }
        ambientColorAnimator?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val SPLASH_SAFETY_TIMEOUT_MS = 6200L
        private var hasShownProcessSplash: Boolean = false
    }
}
