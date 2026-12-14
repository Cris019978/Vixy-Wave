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
    val bassBoostStrength: Int = AudioDspConfig.DEFAULT_BASS_BOOST_STRENGTH.toInt(),
    val streamingQuality: AudioQualityTier = AudioQualityTier.HIGH,
    val dspPreset: VixyDspPreset = VixyDspPreset.NEUTRO,
    val dspEnhancerEnabled: Boolean = false,
    val customBandGainsDb: List<Float> = List(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size) { 0f },
    val crossfadeEnabled: Boolean = false,
    val crossfadeSeconds: Int = VixyAudioPreferences.DEFAULT_CROSSFADE_SECONDS,
    val preloadOnlineEnabled: Boolean = true
) {
    fun effectiveBandGainsDb(): List<Float> = toAudioDspConfig().effectiveBandGainsDb().toList()

    fun toAudioDspConfig(): AudioDspConfig = AudioDspConfig(
        preset = dspPreset,
        normalizerEnabled = smartNormalizationEnabled,
        enhancerEnabled = dspEnhancerEnabled,
        bassBoostEnabled = bassBoostEnabled,
        bassBoostStrength = bassBoostStrength
            .coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
            .toShort(),
        customBandGainsDb = FloatArray(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size) { idx ->
            customBandGainsDb.getOrElse(idx) { 0f }
                .coerceIn(AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB, AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB)
        }
    )
}

/**
 * Lightweight SharedPreferences store for Vixy's sound toggles, DSP presets (Normalizer -> Enhancer),
 * custom equalizer bands, BassBoost strength, and streaming quality.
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

    fun setBassBoostStrength(strength: Int, autoEnableWhenPositive: Boolean = false): VixySoundPreferencesState {
        val clamped = strength.coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
        val current = readSnapshot()
        val enableBass = if (autoEnableWhenPositive && clamped > 0) true else current.bassBoostEnabled
        val editor = prefs.edit()
            .putInt(KEY_BASS_BOOST_STRENGTH, clamped)
            .putBoolean(KEY_BASS_BOOST, enableBass)
        val committed = editor.commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit()
                .putInt(KEY_BASS_BOOST_STRENGTH, clamped)
                .putBoolean(KEY_BASS_BOOST, enableBass)
                .apply()
            readSnapshot().copy(bassBoostStrength = clamped, bassBoostEnabled = enableBass)
        }
        _state.value = confirmed
        return confirmed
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

    fun setCustomBandGain(bandIndex: Int, gainDb: Float): VixySoundPreferencesState {
        val bandCount = AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size
        if (bandIndex !in 0 until bandCount) return currentState()
        val current = readSnapshot()
        val baseGains = current.effectiveBandGainsDb().toMutableList()
        while (baseGains.size < bandCount) baseGains.add(0f)
        baseGains[bandIndex] = gainDb.coerceIn(
            AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB,
            AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB
        )
        return setCustomBandGains(baseGains)
    }

    fun setCustomBandGains(gainsDb: List<Float>): VixySoundPreferencesState {
        val bandCount = AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size
        val normalized = List(bandCount) { idx ->
            gainsDb.getOrElse(idx) { 0f }.coerceIn(
                AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB,
                AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB
            )
        }
        val encoded = serializeBandGains(normalized)
        val committed = prefs.edit()
            .putString(KEY_CUSTOM_BAND_GAINS, encoded)
            .putString(KEY_DSP_PRESET, VixyDspPreset.CUSTOM.key)
            .putBoolean(KEY_DSP_ENHANCER_ENABLED, true)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit()
                .putString(KEY_CUSTOM_BAND_GAINS, encoded)
                .putString(KEY_DSP_PRESET, VixyDspPreset.CUSTOM.key)
                .putBoolean(KEY_DSP_ENHANCER_ENABLED, true)
                .apply()
            readSnapshot().copy(
                dspPreset = VixyDspPreset.CUSTOM,
                dspEnhancerEnabled = true,
                customBandGainsDb = normalized
            )
        }
        _state.value = confirmed
        return confirmed
    }

    fun resetEqualizerToNeutro(): VixySoundPreferencesState {
        val zeroGains = List(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size) { 0f }
        val encoded = serializeBandGains(zeroGains)
        val committed = prefs.edit()
            .putString(KEY_CUSTOM_BAND_GAINS, encoded)
            .putString(KEY_DSP_PRESET, VixyDspPreset.NEUTRO.key)
            .putBoolean(KEY_DSP_ENHANCER_ENABLED, false)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit()
                .putString(KEY_CUSTOM_BAND_GAINS, encoded)
                .putString(KEY_DSP_PRESET, VixyDspPreset.NEUTRO.key)
                .putBoolean(KEY_DSP_ENHANCER_ENABLED, false)
                .apply()
            readSnapshot().copy(
                dspPreset = VixyDspPreset.NEUTRO,
                dspEnhancerEnabled = false,
                customBandGainsDb = zeroGains
            )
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

    fun setCrossfadeEnabled(enabled: Boolean): VixySoundPreferencesState {
        return updateBoolean(KEY_CROSSFADE_ENABLED, enabled) {
            it.copy(crossfadeEnabled = enabled)
        }
    }

    fun setCrossfadeSeconds(
        seconds: Int,
        autoEnableWhenAdjusted: Boolean = false
    ): VixySoundPreferencesState {
        val clamped = seconds.coerceIn(MIN_CROSSFADE_SECONDS, MAX_CROSSFADE_SECONDS)
        val current = readSnapshot()
        val enableCrossfade = if (autoEnableWhenAdjusted) true else current.crossfadeEnabled
        val committed = prefs.edit()
            .putInt(KEY_CROSSFADE_SECONDS, clamped)
            .putBoolean(KEY_CROSSFADE_ENABLED, enableCrossfade)
            .commit()
        val confirmed = if (committed) {
            readSnapshot()
        } else {
            prefs.edit()
                .putInt(KEY_CROSSFADE_SECONDS, clamped)
                .putBoolean(KEY_CROSSFADE_ENABLED, enableCrossfade)
                .apply()
            readSnapshot().copy(
                crossfadeEnabled = enableCrossfade,
                crossfadeSeconds = clamped
            )
        }
        _state.value = confirmed
        return confirmed
    }

    fun setPreloadOnlineEnabled(enabled: Boolean): VixySoundPreferencesState {
        return updateBoolean(KEY_PRELOAD_ONLINE, enabled) {
            it.copy(preloadOnlineEnabled = enabled)
        }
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
            bassBoostStrength = prefs.getInt(
                KEY_BASS_BOOST_STRENGTH,
                AudioDspConfig.DEFAULT_BASS_BOOST_STRENGTH.toInt()
            ).coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH),
            streamingQuality = AudioQualityTier.fromKey(
                prefs.getString(KEY_STREAMING_QUALITY, AudioQualityTier.HIGH.key)
            ),
            dspPreset = VixyDspPreset.fromKey(
                prefs.getString(KEY_DSP_PRESET, VixyDspPreset.NEUTRO.key)
            ),
            dspEnhancerEnabled = prefs.getBoolean(KEY_DSP_ENHANCER_ENABLED, false),
            customBandGainsDb = parseBandGains(prefs.getString(KEY_CUSTOM_BAND_GAINS, null)),
            crossfadeEnabled = prefs.getBoolean(KEY_CROSSFADE_ENABLED, false),
            crossfadeSeconds = prefs.getInt(KEY_CROSSFADE_SECONDS, DEFAULT_CROSSFADE_SECONDS)
                .coerceIn(MIN_CROSSFADE_SECONDS, MAX_CROSSFADE_SECONDS),
            preloadOnlineEnabled = prefs.getBoolean(KEY_PRELOAD_ONLINE, true)
        )
    }

    private fun serializeBandGains(gains: List<Float>): String =
        gains.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }

    private fun parseBandGains(raw: String?): List<Float> {
        val bandCount = AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size
        if (raw.isNullOrBlank()) return List(bandCount) { 0f }
        val parts = raw.split(',')
        return List(bandCount) { idx ->
            parts.getOrNull(idx)?.toFloatOrNull()?.coerceIn(
                AudioDspConfig.MIN_CUSTOM_BAND_GAIN_DB,
                AudioDspConfig.MAX_CUSTOM_BAND_GAIN_DB
            ) ?: 0f
        }
    }

    companion object {
        const val PREFS_NAME = "vixy_audio_prefs"
        const val KEY_SMART_NORMALIZATION = "sound_smart_normalization_enabled"
        const val KEY_BASS_BOOST = "sound_bass_boost_enabled"
        const val KEY_BASS_BOOST_STRENGTH = "sound_bass_boost_strength"
        const val KEY_STREAMING_QUALITY = "sound_streaming_quality"
        const val KEY_DSP_PRESET = "sound_dsp_preset"
        const val KEY_DSP_ENHANCER_ENABLED = "sound_dsp_enhancer_enabled"
        const val KEY_CUSTOM_BAND_GAINS = "sound_custom_band_gains"
        const val KEY_CROSSFADE_ENABLED = "sound_crossfade_enabled"
        const val KEY_CROSSFADE_SECONDS = "sound_crossfade_seconds"
        const val KEY_PRELOAD_ONLINE = "sound_preload_online_enabled"
        const val MIN_CROSSFADE_SECONDS = 1
        const val MAX_CROSSFADE_SECONDS = 20
        const val DEFAULT_CROSSFADE_SECONDS = 6
    }
}
