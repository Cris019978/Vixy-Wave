package com.example.data.preferences

import android.content.Context
import android.content.SharedPreferences
import com.vixy.audio.dsp.AudioDspConfig
import com.vixy.audio.dsp.VixyDspPreset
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
    val streamingQuality: AudioQualityTier = AudioQualityTier.HIGH,
    val dspPreset: VixyDspPreset = VixyDspPreset.NEUTRO,
    val dspEnhancerEnabled: Boolean = false
) {
    fun toAudioDspConfig(): AudioDspConfig = AudioDspConfig(
        preset = dspPreset,
        normalizerEnabled = smartNormalizationEnabled,
        enhancerEnabled = dspEnhancerEnabled,
        bassBoostEnabled = bassBoostEnabled
    )
}

/**
 * Lightweight SharedPreferences store for Vixy's sound toggles, DSP presets (Normalizer -> Enhancer),
 * and streaming quality.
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
        return updateBoolean(KEY_SMART_NORMALIZATION, enabled) {
            it.copy(smartNormalizationEnabled = enabled)
        }
    }

    fun setBassBoostEnabled(enabled: Boolean): VixySoundPreferencesState {
        return updateBoolean(KEY_BASS_BOOST, enabled) {
            it.copy(bassBoostEnabled = enabled)
        }
    }

    fun setDspEnhancerEnabled(enabled: Boolean): VixySoundPreferencesState {
        return updateBoolean(KEY_DSP_ENHANCER_ENABLED, enabled) {
            it.copy(dspEnhancerEnabled = enabled)
        }
    }

    fun setDspPreset(preset: VixyDspPreset): VixySoundPreferencesState {
        val enhancerActive = preset != VixyDspPreset.NEUTRO
        val committed = prefs.edit()
            .putString(KEY_DSP_PRESET, preset.key)
            .putBoolean(KEY_DSP_ENHANCER_ENABLED, enhancerActive)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit()
                .putString(KEY_DSP_PRESET, preset.key)
                .putBoolean(KEY_DSP_ENHANCER_ENABLED, enhancerActive)
                .apply()
            readSnapshot().copy(dspPreset = preset, dspEnhancerEnabled = enhancerActive)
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

    private inline fun updateBoolean(
        key: String,
        value: Boolean,
        fallbackCopy: (VixySoundPreferencesState) -> VixySoundPreferencesState
    ): VixySoundPreferencesState {
        val committed = prefs.edit()
            .putBoolean(key, value)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit().putBoolean(key, value).apply()
            fallbackCopy(readSnapshot())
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
            ),
            dspPreset = VixyDspPreset.fromKey(
                prefs.getString(KEY_DSP_PRESET, VixyDspPreset.NEUTRO.key)
            ),
            dspEnhancerEnabled = prefs.getBoolean(KEY_DSP_ENHANCER_ENABLED, false)
        )
    }

    companion object {
        const val PREFS_NAME = "vixy_audio_prefs"
        const val KEY_SMART_NORMALIZATION = "sound_smart_normalization_enabled"
        const val KEY_BASS_BOOST = "sound_bass_boost_enabled"
        const val KEY_STREAMING_QUALITY = "sound_streaming_quality"
        const val KEY_DSP_PRESET = "sound_dsp_preset"
        const val KEY_DSP_ENHANCER_ENABLED = "sound_dsp_enhancer_enabled"
    }
}
