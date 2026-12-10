package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.HarmoniaVisualizerStyle
import com.example.theme.MiniPlayerVisualStyle
import com.example.theme.NavBarVisualStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraAccent
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraSurfaceMode
import com.example.theme.VeyraThemeMode
import com.example.theme.VeyraThemeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.vixyPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vixy_veyra_prefs"
)

/**
 * Persists Veyra Team visual customization tokens, search history, and playback resumption anchors
 * using lightweight Jetpack DataStore Preferences.
 */
class ThemePreferencesRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val ACCENT_ID = stringPreferencesKey("veyra_accent_id")
        val THEME_MODE_ID = stringPreferencesKey("veyra_theme_mode_id")
        val SURFACE_MODE_ID = stringPreferencesKey("veyra_surface_mode_id")
        val PROGRESS_STYLE_ID = stringPreferencesKey("veyra_progress_style_id")
        val DISPLAY_MODE_ID = stringPreferencesKey("veyra_display_mode_id")
        val ARTWORK_STYLE_ID = stringPreferencesKey("veyra_artwork_style_id")
        val PLAYER_STYLE_ID = stringPreferencesKey("veyra_player_style_id")
        val NAV_BAR_STYLE_ID = stringPreferencesKey("veyra_nav_bar_style_id")
        val MINI_PLAYER_STYLE_ID = stringPreferencesKey("veyra_mini_player_style_id")
        val MINI_PLAYER_DYNAMIC_PALETTE = booleanPreferencesKey("veyra_mini_dynamic_palette")
        val DYNAMIC_BACKGROUND = booleanPreferencesKey("veyra_dynamic_background")
        val REDUCE_ANIMATIONS = booleanPreferencesKey("veyra_reduce_animations")
        val SYNC_LYRICS_ENABLED = booleanPreferencesKey("veyra_sync_lyrics_enabled")
        val HARMONIA_VISUALIZER_ENABLED = booleanPreferencesKey("harmonia_visualizer_enabled")
        val HARMONIA_VISUALIZER_STYLE_ID = stringPreferencesKey("harmonia_visualizer_style_id")
        val HARMONIA_LYRICS_AUTO_SCROLL = booleanPreferencesKey("harmonia_lyrics_auto_scroll")
        val USER_NAME = stringPreferencesKey("veyra_user_name")
        val RECENT_SEARCHES_JSON = stringPreferencesKey("veyra_recent_searches_json")
        val LAST_TRACK_ID = stringPreferencesKey("last_track_id")
        val LAST_POSITION_MS = longPreferencesKey("last_position_ms")
    }

    val themeState: Flow<VeyraThemeState> = context.vixyPrefsDataStore.data.map { prefs ->
        VeyraThemeState(
            accent = VeyraAccent.fromId(prefs[Keys.ACCENT_ID]),
            themeMode = VeyraThemeMode.fromId(prefs[Keys.THEME_MODE_ID]),
            surfaceMode = VeyraSurfaceMode.fromId(prefs[Keys.SURFACE_MODE_ID]),
            progressStyle = ProgressVisualStyle.fromId(prefs[Keys.PROGRESS_STYLE_ID]),
            displayMode = VeyraDisplayMode.fromId(prefs[Keys.DISPLAY_MODE_ID]),
            artworkStyle = ArtworkDisplayStyle.fromId(prefs[Keys.ARTWORK_STYLE_ID]),
            playerStyle = PlayerVisualStyle.fromId(prefs[Keys.PLAYER_STYLE_ID]),
            navBarStyle = NavBarVisualStyle.fromId(prefs[Keys.NAV_BAR_STYLE_ID]),
            miniPlayerStyle = MiniPlayerVisualStyle.fromId(prefs[Keys.MINI_PLAYER_STYLE_ID]),
            miniPlayerDynamicPalette = prefs[Keys.MINI_PLAYER_DYNAMIC_PALETTE] ?: true,
            dynamicBackground = prefs[Keys.DYNAMIC_BACKGROUND] ?: true,
            reduceAnimations = prefs[Keys.REDUCE_ANIMATIONS] ?: false,
            syncLyricsEnabled = prefs[Keys.SYNC_LYRICS_ENABLED] ?: true,
            harmoniaVisualizerEnabled = prefs[Keys.HARMONIA_VISUALIZER_ENABLED] ?: true,
            harmoniaVisualizerStyle = HarmoniaVisualizerStyle.fromId(prefs[Keys.HARMONIA_VISUALIZER_STYLE_ID]),
            harmoniaLyricsAutoScroll = prefs[Keys.HARMONIA_LYRICS_AUTO_SCROLL] ?: true,
            userName = prefs[Keys.USER_NAME]?.takeIf { it.isNotBlank() } ?: "Usuario"
        )
    }

    val recentSearches: Flow<List<String>> = context.vixyPrefsDataStore.data.map { prefs ->
        decodeRecentSearches(prefs[Keys.RECENT_SEARCHES_JSON].orEmpty())
    }

    val lastPlaybackAnchor: Flow<Pair<String?, Long>> = context.vixyPrefsDataStore.data.map { prefs ->
        prefs[Keys.LAST_TRACK_ID] to (prefs[Keys.LAST_POSITION_MS] ?: 0L)
    }

    suspend fun setAccent(accent: VeyraAccent) {
        context.vixyPrefsDataStore.edit { it[Keys.ACCENT_ID] = accent.id }
    }

    suspend fun setThemeMode(mode: VeyraThemeMode) {
        context.vixyPrefsDataStore.edit { it[Keys.THEME_MODE_ID] = mode.id }
    }

    suspend fun setSurfaceMode(mode: VeyraSurfaceMode) {
        context.vixyPrefsDataStore.edit { it[Keys.SURFACE_MODE_ID] = mode.id }
    }

    suspend fun setProgressStyle(style: ProgressVisualStyle) {
        context.vixyPrefsDataStore.edit { it[Keys.PROGRESS_STYLE_ID] = style.id }
    }

    suspend fun setDisplayMode(mode: VeyraDisplayMode) {
        context.vixyPrefsDataStore.edit { it[Keys.DISPLAY_MODE_ID] = mode.id }
    }

    suspend fun setArtworkStyle(style: ArtworkDisplayStyle) {
        context.vixyPrefsDataStore.edit { it[Keys.ARTWORK_STYLE_ID] = style.id }
    }

    suspend fun setPlayerStyle(style: PlayerVisualStyle) {
        context.vixyPrefsDataStore.edit { it[Keys.PLAYER_STYLE_ID] = style.id }
    }

    suspend fun setNavBarStyle(style: NavBarVisualStyle) {
        context.vixyPrefsDataStore.edit { it[Keys.NAV_BAR_STYLE_ID] = style.id }
    }

    suspend fun setMiniPlayerStyle(style: MiniPlayerVisualStyle) {
        context.vixyPrefsDataStore.edit { it[Keys.MINI_PLAYER_STYLE_ID] = style.id }
    }

    suspend fun setMiniPlayerDynamicPalette(enabled: Boolean) {
        context.vixyPrefsDataStore.edit { it[Keys.MINI_PLAYER_DYNAMIC_PALETTE] = enabled }
    }

    suspend fun setDynamicBackground(enabled: Boolean) {
        context.vixyPrefsDataStore.edit { it[Keys.DYNAMIC_BACKGROUND] = enabled }
    }

    suspend fun setReduceAnimations(enabled: Boolean) {
        context.vixyPrefsDataStore.edit { it[Keys.REDUCE_ANIMATIONS] = enabled }
    }

    suspend fun setSyncLyricsEnabled(enabled: Boolean) {
        context.vixyPrefsDataStore.edit { it[Keys.SYNC_LYRICS_ENABLED] = enabled }
    }

    suspend fun setHarmoniaVisualizerEnabled(enabled: Boolean) {
        context.vixyPrefsDataStore.edit { it[Keys.HARMONIA_VISUALIZER_ENABLED] = enabled }
    }

    suspend fun setHarmoniaVisualizerStyle(style: HarmoniaVisualizerStyle) {
        context.vixyPrefsDataStore.edit { it[Keys.HARMONIA_VISUALIZER_STYLE_ID] = style.id }
    }

    suspend fun setHarmoniaLyricsAutoScroll(enabled: Boolean) {
        context.vixyPrefsDataStore.edit { it[Keys.HARMONIA_LYRICS_AUTO_SCROLL] = enabled }
    }

    suspend fun setUserDisplayName(name: String) {
        val clean = name.trim().ifBlank { "Usuario" }
        context.vixyPrefsDataStore.edit { it[Keys.USER_NAME] = clean }
    }

    suspend fun addRecentSearch(query: String) {
        val clean = query.trim()
        if (clean.length < 2) return
        context.vixyPrefsDataStore.edit { prefs ->
            val current = decodeRecentSearches(prefs[Keys.RECENT_SEARCHES_JSON].orEmpty())
            val updated = (listOf(clean) + current.filterNot { it.equals(clean, ignoreCase = true) })
                .take(MAX_RECENT_SEARCHES)
            prefs[Keys.RECENT_SEARCHES_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun removeRecentSearch(query: String) {
        context.vixyPrefsDataStore.edit { prefs ->
            val current = decodeRecentSearches(prefs[Keys.RECENT_SEARCHES_JSON].orEmpty())
            val updated = current.filterNot { it.equals(query, ignoreCase = true) }
            prefs[Keys.RECENT_SEARCHES_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun clearRecentSearches() {
        context.vixyPrefsDataStore.edit { prefs ->
            prefs[Keys.RECENT_SEARCHES_JSON] = "[]"
        }
    }

    suspend fun saveLastPlaybackAnchor(trackId: String, positionMs: Long) {
        context.vixyPrefsDataStore.edit { prefs ->
            prefs[Keys.LAST_TRACK_ID] = trackId
            prefs[Keys.LAST_POSITION_MS] = positionMs.coerceAtLeast(0L)
        }
    }

    private fun decodeRecentSearches(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
        }.getOrDefault(emptyList())
    }

    private companion object {
        const val MAX_RECENT_SEARCHES = 8
    }
}
