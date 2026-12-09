package com.example.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AudioQualityTier(
    val key: String,
    val labelEs: String,
    val shortSummaryEs: String
) {
    LOW("low", "Baja", "Ahorro de datos (menor bitrate)"),
    STANDARD("standard", "Estándar", "Equilibrada (~128 kbps)"),
    HIGH("high", "Alta", "Opus hasta 160 kbps");

    companion object {
        fun fromKey(raw: String?): AudioQualityTier =
            entries.firstOrNull { it.key == raw } ?: HIGH
    }
}

data class VixySoundPreferencesState(
    val smartNormalizationEnabled: Boolean = false,
    val bassBoostEnabled: Boolean = false,
    val streamingQuality: AudioQualityTier = AudioQualityTier.HIGH
)

/**
 * Lightweight SharedPreferences store for Vixy's independent sound toggles and streaming quality.
 * Keeps normalization, bass boost, and quality tier persisted locally and confirmed synchronously
 * before applying audio effects or resolving streams.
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

    fun setStreamingQuality(tier: AudioQualityTier): VixySoundPreferencesState {
        val committed = prefs.edit()
            .putString(KEY_STREAMING_QUALITY, tier.key)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit().putString(KEY_STREAMING_QUALITY, tier.key).apply()
            readSnapshot().copy(streamingQuality = tier)
        }
        _state.value = confirmed
        return confirmed
    }

    private fun readSnapshot(): VixySoundPreferencesState {
        return VixySoundPreferencesState(
            smartNormalizationEnabled = prefs.getBoolean(KEY_SMART_NORMALIZATION, false),
            bassBoostEnabled = prefs.getBoolean(KEY_BASS_BOOST, false),
            streamingQuality = AudioQualityTier.fromKey(
                prefs.getString(KEY_STREAMING_QUALITY, AudioQualityTier.HIGH.key)
            )
        )
    }

    companion object {
        const val PREFS_NAME = "vixy_audio_prefs"
        const val KEY_SMART_NORMALIZATION = "sound_smart_normalization_enabled"
        const val KEY_BASS_BOOST = "sound_bass_boost_enabled"
        const val KEY_STREAMING_QUALITY = "sound_streaming_quality"
    }
}
