package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.theme.ArtworkDisplayStyle
import com.example.theme.PlayerVisualStyle
import com.example.theme.ProgressVisualStyle
import com.example.theme.VeyraAccent
import com.example.theme.VeyraDisplayMode
import com.example.theme.VeyraSurfaceMode
import com.example.theme.VeyraThemeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vixyPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vixy_veyra_prefs"
)

/**
 * Persists Veyra Team visual customization tokens and playback resumption anchors
 * using lightweight Jetpack DataStore Preferences.
 */
class ThemePreferencesRepository(private val context: Context) {

    private object Keys {
        val ACCENT_ID = stringPreferencesKey("veyra_accent_id")
        val SURFACE_MODE_ID = stringPreferencesKey("veyra_surface_mode_id")
        val PROGRESS_STYLE_ID = stringPreferencesKey("veyra_progress_style_id")
        val DISPLAY_MODE_ID = stringPreferencesKey("veyra_display_mode_id")
        val ARTWORK_STYLE_ID = stringPreferencesKey("veyra_artwork_style_id")
        val PLAYER_STYLE_ID = stringPreferencesKey("veyra_player_style_id")
        val LAST_TRACK_ID = stringPreferencesKey("last_track_id")
        val LAST_POSITION_MS = longPreferencesKey("last_position_ms")
    }

    val themeState: Flow<VeyraThemeState> = context.vixyPrefsDataStore.data.map { prefs ->
        VeyraThemeState(
            accent = VeyraAccent.fromId(prefs[Keys.ACCENT_ID]),
            surfaceMode = VeyraSurfaceMode.fromId(prefs[Keys.SURFACE_MODE_ID]),
            progressStyle = ProgressVisualStyle.fromId(prefs[Keys.PROGRESS_STYLE_ID]),
            displayMode = VeyraDisplayMode.fromId(prefs[Keys.DISPLAY_MODE_ID]),
            artworkStyle = ArtworkDisplayStyle.fromId(prefs[Keys.ARTWORK_STYLE_ID]),
            playerStyle = PlayerVisualStyle.fromId(prefs[Keys.PLAYER_STYLE_ID])
        )
    }

    val lastPlaybackAnchor: Flow<Pair<String?, Long>> = context.vixyPrefsDataStore.data.map { prefs ->
        prefs[Keys.LAST_TRACK_ID] to (prefs[Keys.LAST_POSITION_MS] ?: 0L)
    }

    suspend fun setAccent(accent: VeyraAccent) {
        context.vixyPrefsDataStore.edit { it[Keys.ACCENT_ID] = accent.id }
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

    suspend fun saveLastPlaybackAnchor(trackId: String, positionMs: Long) {
        context.vixyPrefsDataStore.edit { prefs ->
            prefs[Keys.LAST_TRACK_ID] = trackId
            prefs[Keys.LAST_POSITION_MS] = positionMs.coerceAtLeast(0L)
        }
    }
}
