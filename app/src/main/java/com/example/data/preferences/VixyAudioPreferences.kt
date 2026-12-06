package com.example.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VixySoundPreferencesState(
    val smartNormalizationEnabled: Boolean = false,
    val bassBoostEnabled: Boolean = false
)

/**
 * Lightweight SharedPreferences store for Vixy's independent sound toggles.
 * Keeps normalization and bass boost states persisted locally and confirmed synchronously
 * before applying audio effects to an active playback session.
 */
class VixyAudioPreferences(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _state = MutableStateFlow(readSnapshot())
    val state: StateFlow<VixySoundPreferencesState> = _state.asStateFlow()

    fun currentState(): VixySoundPreferencesState = readSnapshot()

    fun setSmartNormalizationEnabled(enabled: Boolean): VixySoundPreferencesState {
        val committed = prefs.edit()
            .putBoolean(KEY_SMART_NORMALIZATION, enabled)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit().putBoolean(KEY_SMART_NORMALIZATION, enabled).apply()
            readSnapshot().copy(smartNormalizationEnabled = enabled)
        }
        _state.value = confirmed
        return confirmed
    }

    fun setBassBoostEnabled(enabled: Boolean): VixySoundPreferencesState {
        val committed = prefs.edit()
            .putBoolean(KEY_BASS_BOOST, enabled)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit().putBoolean(KEY_BASS_BOOST, enabled).apply()
            readSnapshot().copy(bassBoostEnabled = enabled)
        }
        _state.value = confirmed
        return confirmed
    }

    private fun readSnapshot(): VixySoundPreferencesState {
        return VixySoundPreferencesState(
            smartNormalizationEnabled = prefs.getBoolean(KEY_SMART_NORMALIZATION, false),
            bassBoostEnabled = prefs.getBoolean(KEY_BASS_BOOST, false)
        )
    }

    companion object {
        const val PREFS_NAME = "vixy_audio_prefs"
        const val KEY_SMART_NORMALIZATION = "sound_smart_normalization_enabled"
        const val KEY_BASS_BOOST = "sound_bass_boost_enabled"
    }
}
