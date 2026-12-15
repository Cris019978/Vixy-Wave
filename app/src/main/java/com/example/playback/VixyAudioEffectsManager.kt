package com.example.playback

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Player
import com.vixy.audio.dsp.AudioDspConfig
import com.vixy.audio.dsp.DspStage
import com.vixy.audio.dsp.VixyDspPreset
import com.vixy.audio.dsp.VixyResolvedDspChain
import kotlin.math.ln
import kotlin.math.roundToInt

enum class NormalizationEngineMode {
    NONE,
    DYNAMICS_PROCESSING,
    LOUDNESS_ENHANCER_FALLBACK
}

enum class EnhancerEngineMode {
    NONE,
    DYNAMICS_PROCESSING_POST_EQ,
    EQUALIZER_FALLBACK
}

/**
 * Snapshot of what audio effects are genuinely attached and enabled on the active [audioSessionId].
 * Published from VixyPlaybackService so UI switches/chips reflect actual applied DSP state.
 */
data class AudioEffectsAppliedState(
    val audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET,
    val hasValidSession: Boolean = false,
    val isPlaybackActive: Boolean = false,
    val normalizerRequested: Boolean = false,
    val normalizerApplied: Boolean = false,
    val normalizerSupported: Boolean = true,
    val normalizationMode: NormalizationEngineMode = NormalizationEngineMode.NONE,
    val enhancerRequested: Boolean = false,
    val enhancerPresetRequested: VixyDspPreset = VixyDspPreset.NEUTRO,
    val enhancerApplied: Boolean = false,
    val enhancerPresetApplied: VixyDspPreset = VixyDspPreset.NEUTRO,
    val enhancerSupported: Boolean = true,
    val enhancerMode: EnhancerEngineMode = EnhancerEngineMode.NONE,
    val bassBoostRequested: Boolean = false,
    val bassBoostApplied: Boolean = false,
    val bassBoostSupported: Boolean = true,
    val bassBoostStrengthRequested: Int = VixyAudioDefaults.BASS_BOOST_STRENGTH.toInt(),
    val bassBoostStrengthApplied: Int = 0,
    val bandGainsDbApplied: List<Float> = List(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size) { 0f }
) {
    val isAnyEffectApplied: Boolean
        get() = normalizerApplied || enhancerApplied || bassBoostApplied

    val isAnyEffectRequested: Boolean
        get() = normalizerRequested || enhancerRequested || bassBoostRequested

    fun toBundle(): Bundle = Bundle().apply {
        putInt(KEY_AUDIO_SESSION_ID, audioSessionId)
        putBoolean(KEY_HAS_VALID_SESSION, hasValidSession)
        putBoolean(KEY_IS_PLAYBACK_ACTIVE, isPlaybackActive)
        putBoolean(KEY_NORM_REQUESTED, normalizerRequested)
        putBoolean(KEY_NORM_APPLIED, normalizerApplied)
        putBoolean(KEY_NORM_SUPPORTED, normalizerSupported)
        putString(KEY_NORM_MODE, normalizationMode.name)
        putBoolean(KEY_ENH_REQUESTED, enhancerRequested)
        putString(KEY_ENH_PRESET_REQUESTED, enhancerPresetRequested.key)
        putBoolean(KEY_ENH_APPLIED, enhancerApplied)
        putString(KEY_ENH_PRESET_APPLIED, enhancerPresetApplied.key)
        putBoolean(KEY_ENH_SUPPORTED, enhancerSupported)
        putString(KEY_ENH_MODE, enhancerMode.name)
        putBoolean(KEY_BASS_REQUESTED, bassBoostRequested)
        putBoolean(KEY_BASS_APPLIED, bassBoostApplied)
        putBoolean(KEY_BASS_SUPPORTED, bassBoostSupported)
        putInt(KEY_BASS_STRENGTH_REQUESTED, bassBoostStrengthRequested)
        putInt(KEY_BASS_STRENGTH_APPLIED, bassBoostStrengthApplied)
        putFloatArray(KEY_BAND_GAINS_APPLIED, bandGainsDbApplied.toFloatArray())
    }

    companion object {
        private const val KEY_AUDIO_SESSION_ID = "vixy_fx_session_id"
        private const val KEY_HAS_VALID_SESSION = "vixy_fx_has_valid_session"
        private const val KEY_IS_PLAYBACK_ACTIVE = "vixy_fx_playback_active"
        private const val KEY_NORM_REQUESTED = "vixy_fx_norm_req"
        private const val KEY_NORM_APPLIED = "vixy_fx_norm_applied"
        private const val KEY_NORM_SUPPORTED = "vixy_fx_norm_supported"
        private const val KEY_NORM_MODE = "vixy_fx_norm_mode"
        private const val KEY_ENH_REQUESTED = "vixy_fx_enh_req"
        private const val KEY_ENH_PRESET_REQUESTED = "vixy_fx_enh_preset_req"
        private const val KEY_ENH_APPLIED = "vixy_fx_enh_applied"
        private const val KEY_ENH_PRESET_APPLIED = "vixy_fx_enh_preset_applied"
        private const val KEY_ENH_SUPPORTED = "vixy_fx_enh_supported"
        private const val KEY_ENH_MODE = "vixy_fx_enh_mode"
        private const val KEY_BASS_REQUESTED = "vixy_fx_bass_req"
        private const val KEY_BASS_APPLIED = "vixy_fx_bass_applied"
        private const val KEY_BASS_SUPPORTED = "vixy_fx_bass_supported"
        private const val KEY_BASS_STRENGTH_REQUESTED = "vixy_fx_bass_strength_req"
        private const val KEY_BASS_STRENGTH_APPLIED = "vixy_fx_bass_strength_applied"
        private const val KEY_BAND_GAINS_APPLIED = "vixy_fx_band_gains_applied"

        fun fromBundle(extras: Bundle?): AudioEffectsAppliedState? {
            if (extras == null || !extras.containsKey(KEY_HAS_VALID_SESSION)) return null
            val normMode = runCatching {
                NormalizationEngineMode.valueOf(
                    extras.getString(KEY_NORM_MODE, NormalizationEngineMode.NONE.name)
                )
            }.getOrDefault(NormalizationEngineMode.NONE)
            val enhMode = runCatching {
                EnhancerEngineMode.valueOf(
                    extras.getString(KEY_ENH_MODE, EnhancerEngineMode.NONE.name)
                )
            }.getOrDefault(EnhancerEngineMode.NONE)
            val bandGains = extras.getFloatArray(KEY_BAND_GAINS_APPLIED)?.toList()
                ?: List(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size) { 0f }
            return AudioEffectsAppliedState(
                audioSessionId = extras.getInt(KEY_AUDIO_SESSION_ID, C.AUDIO_SESSION_ID_UNSET),
                hasValidSession = extras.getBoolean(KEY_HAS_VALID_SESSION, false),
                isPlaybackActive = extras.getBoolean(KEY_IS_PLAYBACK_ACTIVE, false),
                normalizerRequested = extras.getBoolean(KEY_NORM_REQUESTED, false),
                normalizerApplied = extras.getBoolean(KEY_NORM_APPLIED, false),
                normalizerSupported = extras.getBoolean(KEY_NORM_SUPPORTED, true),
                normalizationMode = normMode,
                enhancerRequested = extras.getBoolean(KEY_ENH_REQUESTED, false),
                enhancerPresetRequested = VixyDspPreset.fromKey(extras.getString(KEY_ENH_PRESET_REQUESTED)),
                enhancerApplied = extras.getBoolean(KEY_ENH_APPLIED, false),
                enhancerPresetApplied = VixyDspPreset.fromKey(extras.getString(KEY_ENH_PRESET_APPLIED)),
                enhancerSupported = extras.getBoolean(KEY_ENH_SUPPORTED, true),
                enhancerMode = enhMode,
                bassBoostRequested = extras.getBoolean(KEY_BASS_REQUESTED, false),
                bassBoostApplied = extras.getBoolean(KEY_BASS_APPLIED, false),
                bassBoostSupported = extras.getBoolean(KEY_BASS_SUPPORTED, true),
                bassBoostStrengthRequested = extras.getInt(
                    KEY_BASS_STRENGTH_REQUESTED,
                    VixyAudioDefaults.BASS_BOOST_STRENGTH.toInt()
                ),
                bassBoostStrengthApplied = extras.getInt(KEY_BASS_STRENGTH_APPLIED, 0),
                bandGainsDbApplied = bandGains
            )
        }
    }
}

/**
 * Fixed conservative audio parameters for Vixy's audio philosophy:
 * - Stage 1 (Normalizer): Balances perceived loudness via broadband MBC + real-time limiter (API 28+).
 * - Stage 2 (Enhancer): Applies Post-EQ tonal preset contour AFTER normalization so clarity/attitude
 *   never saturates or clips the output.
 * - Falls back cleanly to independent LoudnessEnhancer + Equalizer + BassBoost when DynamicsProcessing
 *   is unavailable or unsupported on the host device.
 */
object VixyAudioDefaults {
    // DynamicsProcessing MBC (1 broadband band, API 28+)
    const val MBC_CUTOFF_HZ = 20_000f
    const val MBC_ATTACK_MS = 15.0f
    const val MBC_RELEASE_MS = 180.0f
    const val MBC_RATIO = 2.0f
    const val MBC_THRESHOLD_DB = -18.0f
    const val MBC_KNEE_WIDTH_DB = 6.0f
    const val MBC_NOISE_GATE_THRESHOLD_DB = -75.0f
    const val MBC_EXPANDER_RATIO = 1.0f
    const val MBC_PRE_GAIN_DB = 0.0f
    const val MBC_POST_GAIN_DB = 2.5f

    // DynamicsProcessing Limiter (API 28+ real-time peak protection)
    const val LIMITER_ATTACK_MS = 2.0f
    const val LIMITER_RELEASE_MS = 80.0f
    const val LIMITER_RATIO = 10.0f
    const val LIMITER_THRESHOLD_DB = -1.5f
    const val LIMITER_POST_GAIN_DB = 0.0f

    // Conservative fallback gain when DynamicsProcessing is unsupported (< API 28 or OEM HAL missing)
    const val FALLBACK_LOUDNESS_GAIN_MB = 350 // +3.5 dB

    // Moderate fixed BassBoost strength (out of 1000)
    const val BASS_BOOST_STRENGTH: Short = 450
}

interface DynamicsNormalizationHandle {
    fun setEnabled(enabled: Boolean)
    fun updateChain(chain: VixyResolvedDspChain) {}
    fun release()
}

interface FallbackLoudnessHandle {
    fun setTargetGain(gainMb: Int)
    fun setEnabled(enabled: Boolean)
    fun release()
}

interface FallbackEqualizerHandle {
    fun applyPresetCurve(bandCutoffsHz: FloatArray, bandGainsDb: FloatArray)
    fun setEnabled(enabled: Boolean)
    fun release()
}

interface BassBoostHandle {
    val strengthSupported: Boolean
    fun setStrength(strength: Short)
    fun setEnabled(enabled: Boolean)
    fun release()
}

interface VixyAudioEffectBackend {
    fun isDynamicsProcessingSupported(): Boolean
    fun isLoudnessEnhancerSupported(): Boolean
    fun isBassBoostSupported(): Boolean
    fun isEqualizerSupported(): Boolean = false
    fun createDynamicsNormalization(audioSessionId: Int): DynamicsNormalizationHandle?
    fun createFallbackLoudness(audioSessionId: Int): FallbackLoudnessHandle?
    fun createBassBoost(audioSessionId: Int): BassBoostHandle?
    fun createFallbackEqualizer(audioSessionId: Int): FallbackEqualizerHandle? = null
}

object AndroidVixyAudioEffectBackend : VixyAudioEffectBackend {

    private fun hasDescriptorOrUnknown(typeUuid: java.util.UUID): Boolean {
        val descriptors = runCatching { AudioEffect.queryEffects() }.getOrNull()
        if (descriptors == null || descriptors.isEmpty()) {
            return true
        }
        return descriptors.any { it.type == typeUuid }
    }

    override fun isDynamicsProcessingSupported(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return hasDescriptorOrUnknown(AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING)
    }

    override fun isLoudnessEnhancerSupported(): Boolean {
        return hasDescriptorOrUnknown(AudioEffect.EFFECT_TYPE_LOUDNESS_ENHANCER)
    }

    override fun isBassBoostSupported(): Boolean {
        return hasDescriptorOrUnknown(AudioEffect.EFFECT_TYPE_BASS_BOOST)
    }

    override fun isEqualizerSupported(): Boolean {
        return hasDescriptorOrUnknown(AudioEffect.EFFECT_TYPE_EQUALIZER)
    }

    override fun createDynamicsNormalization(audioSessionId: Int): DynamicsNormalizationHandle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        if (!isDynamicsProcessingSupported()) return null
        return createApi28DynamicsProcessing(audioSessionId)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createApi28DynamicsProcessing(audioSessionId: Int): DynamicsNormalizationHandle? {
        return runCatching {
            val initialChain = AudioDspConfig(normalizerEnabled = true).resolveChain()
            val bandCount = AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size

            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                /* channelCount = */ 2,
                /* preEqInUse = */ false,
                /* preEqBandCount = */ 0,
                /* mbcInUse = */ true,
                /* mbcBandCount = */ 1,
                /* postEqInUse = */ true,
                /* postEqBandCount = */ bandCount,
                /* limiterInUse = */ true
            )
                .setInputGainAllChannelsTo(0.0f)
                .build()

            val dp = DynamicsProcessing(/* priority = */ 0, audioSessionId, config)
            applyChainToDynamicsProcessing(dp, initialChain)

            object : DynamicsNormalizationHandle {
                override fun setEnabled(enabled: Boolean) {
                    dp.enabled = enabled
                }

                override fun updateChain(chain: VixyResolvedDspChain) {
                    applyChainToDynamicsProcessing(dp, chain)
                }

                override fun release() {
                    dp.release()
                }
            }
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyChainToDynamicsProcessing(
        dp: DynamicsProcessing,
        chain: VixyResolvedDspChain
    ) {
        dp.setInputGainAllChannelsTo(0.0f)
        // Enforce Stage 1: Normalizer (MBC) -> Stage 2: Enhancer (Post-EQ) -> Protective Limiter
        chain.orderedStages.forEach { stage ->
            when (stage) {
                DspStage.NORMALIZER -> {
                    val norm = chain.normalizer
                    val mbc = DynamicsProcessing.Mbc(
                        /* inUse = */ true,
                        /* enabled = */ norm.enabled,
                        /* bandCount = */ 1
                    ).apply {
                        setBand(
                            0,
                            DynamicsProcessing.MbcBand(
                                /* enabled = */ norm.enabled,
                                /* cutoffFrequency = */ VixyAudioDefaults.MBC_CUTOFF_HZ,
                                /* attackTime = */ VixyAudioDefaults.MBC_ATTACK_MS,
                                /* releaseTime = */ VixyAudioDefaults.MBC_RELEASE_MS,
                                /* ratio = */ norm.mbcRatio,
                                /* threshold = */ norm.mbcThresholdDb,
                                /* kneeWidth = */ VixyAudioDefaults.MBC_KNEE_WIDTH_DB,
                                /* noiseGateThreshold = */ VixyAudioDefaults.MBC_NOISE_GATE_THRESHOLD_DB,
                                /* expanderRatio = */ VixyAudioDefaults.MBC_EXPANDER_RATIO,
                                /* preGain = */ VixyAudioDefaults.MBC_PRE_GAIN_DB,
                                /* postGain = */ norm.mbcPostGainDb
                            )
                        )
                    }
                    dp.setMbcAllChannelsTo(mbc)
                }
                DspStage.ENHANCER -> {
                    val enh = chain.enhancer
                    val bandCount = enh.bandCutoffsHz.size
                    val postEq = DynamicsProcessing.Eq(
                        /* inUse = */ true,
                        /* enabled = */ enh.enabled,
                        /* bandCount = */ bandCount
                    ).apply {
                        for (i in 0 until bandCount) {
                            setBand(
                                i,
                                DynamicsProcessing.EqBand(
                                    /* enabled = */ enh.enabled,
                                    /* cutoffFrequency = */ enh.bandCutoffsHz[i],
                                    /* gain = */ enh.bandGainsDb.getOrElse(i) { 0f }
                                )
                            )
                        }
                    }
                    dp.setPostEqAllChannelsTo(postEq)
                }
            }
        }

        val limiter = DynamicsProcessing.Limiter(
            /* inUse = */ true,
            /* enabled = */ chain.normalizer.enabled || chain.enhancer.enabled,
            /* linkGroup = */ 0,
            /* attackTime = */ VixyAudioDefaults.LIMITER_ATTACK_MS,
            /* releaseTime = */ VixyAudioDefaults.LIMITER_RELEASE_MS,
            /* ratio = */ chain.normalizer.limiterRatio,
            /* threshold = */ chain.peakCeilingDb,
            /* postGain = */ VixyAudioDefaults.LIMITER_POST_GAIN_DB
        )
        dp.setLimiterAllChannelsTo(limiter)
    }

    override fun createFallbackLoudness(audioSessionId: Int): FallbackLoudnessHandle? {
        if (!isLoudnessEnhancerSupported()) return null
        return runCatching {
            val enhancer = LoudnessEnhancer(audioSessionId)
            object : FallbackLoudnessHandle {
                override fun setTargetGain(gainMb: Int) {
                    enhancer.setTargetGain(gainMb)
                }

                override fun setEnabled(enabled: Boolean) {
                    enhancer.enabled = enabled
                }

                override fun release() {
                    enhancer.release()
                }
            }
        }.getOrNull()
    }

    override fun createFallbackEqualizer(audioSessionId: Int): FallbackEqualizerHandle? {
        if (!isEqualizerSupported()) return null
        return runCatching {
            val eq = Equalizer(/* priority = */ 0, audioSessionId)
            object : FallbackEqualizerHandle {
                override fun applyPresetCurve(bandCutoffsHz: FloatArray, bandGainsDb: FloatArray) {
                    val bands = eq.numberOfBands.toInt().coerceAtLeast(1)
                    val range = eq.bandLevelRange
                    val minMb = range[0].toInt()
                    val maxMb = range[1].toInt()
                    for (b in 0 until bands) {
                        val centerHz = runCatching {
                            (eq.getCenterFreq(b.toShort()) / 1000f).coerceAtLeast(20f)
                        }.getOrElse {
                            val t = if (bands > 1) b.toFloat() / (bands - 1) else 0.5f
                            80f + t * (12_000f - 80f)
                        }
                        val targetDb = interpolateGainDb(centerHz, bandCutoffsHz, bandGainsDb)
                        val targetMb = (targetDb * 100f).roundToInt().coerceIn(minMb, maxMb).toShort()
                        eq.setBandLevel(b.toShort(), targetMb)
                    }
                }

                override fun setEnabled(enabled: Boolean) {
                    eq.enabled = enabled
                }

                override fun release() {
                    eq.release()
                }
            }
        }.getOrNull()
    }

    override fun createBassBoost(audioSessionId: Int): BassBoostHandle? {
        if (!isBassBoostSupported()) return null
        return runCatching {
            val bassBoost = BassBoost(/* priority = */ 0, audioSessionId)
            object : BassBoostHandle {
                override val strengthSupported: Boolean
                    get() = runCatching { bassBoost.strengthSupported }.getOrDefault(false)

                override fun setStrength(strength: Short) {
                    bassBoost.setStrength(strength)
                }

                override fun setEnabled(enabled: Boolean) {
                    bassBoost.enabled = enabled
                }

                override fun release() {
                    bassBoost.release()
                }
            }
        }.getOrNull()
    }

    private fun interpolateGainDb(
        targetHz: Float,
        cutoffsHz: FloatArray,
        gainsDb: FloatArray
    ): Float {
        if (cutoffsHz.isEmpty() || gainsDb.isEmpty()) return 0f
        if (cutoffsHz.size == 1 || targetHz <= cutoffsHz.first()) return gainsDb.first()
        if (targetHz >= cutoffsHz.last()) return gainsDb.last()
        val logTarget = ln(targetHz.coerceAtLeast(1f))
        for (i in 0 until cutoffsHz.lastIndex) {
            val f0 = cutoffsHz[i].coerceAtLeast(1f)
            val f1 = cutoffsHz[i + 1].coerceAtLeast(f0 + 1f)
            if (targetHz in f0..f1) {
                val g0 = gainsDb.getOrElse(i) { 0f }
                val g1 = gainsDb.getOrElse(i + 1) { g0 }
                val l0 = ln(f0)
                val l1 = ln(f1)
                val frac = if (l1 > l0) ((logTarget - l0) / (l1 - l0)).coerceIn(0f, 1f) else 0f
                return g0 + (g1 - g0) * frac
            }
        }
        return gainsDb.last()
    }
}

/**
 * Independent audio effects lifecycle manager for Vixy.
 * Enforces Stage 1 (Normalizer) -> Stage 2 (Enhancer) ordering on the active audioSessionId:
 * 1. API 28+ DynamicsProcessing (MBC Normalizer -> Post-EQ Enhancer -> Limiter)
 * 2. Independent LoudnessEnhancer + Equalizer + BassBoost fallback when DynamicsProcessing is
 *    unavailable or fails, ensuring effects never step on or turn each other off.
 */
class VixyAudioEffectsManager(
    private val backend: VixyAudioEffectBackend = AndroidVixyAudioEffectBackend
) {
    private var dspConfig: AudioDspConfig = AudioDspConfig()
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var isPlaybackPreparedOrActive: Boolean = false

    private var dynamicsHandle: DynamicsNormalizationHandle? = null
    private var fallbackLoudnessHandle: FallbackLoudnessHandle? = null
    private var fallbackEqualizerHandle: FallbackEqualizerHandle? = null
    private var bassBoostHandle: BassBoostHandle? = null

    private var dynamicsActiveOk: Boolean = false
    private var fallbackLoudnessActiveOk: Boolean = false
    private var fallbackEqualizerActiveOk: Boolean = false
    private var bassBoostActiveOk: Boolean = false

    private var dynamicsFailedOnCurrentSession: Boolean = false
    private var normalizerFailedOnCurrentSession: Boolean = false
    private var enhancerFailedOnCurrentSession: Boolean = false
    private var bassBoostFailedOnCurrentSession: Boolean = false

    private var appliedDspSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var appliedDspChain: VixyResolvedDspChain? = null
    private var appliedDspNeedsNorm: Boolean = false
    private var appliedDspNeedsEnhancer: Boolean = false
    private var appliedBassSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var appliedBassShouldAttach: Boolean = false
    private var appliedBassStrength: Short = -1

    val isNormalizationRequested: Boolean
        get() = dspConfig.normalizerEnabled

    val isBassBoostRequested: Boolean
        get() = dspConfig.bassBoostEnabled

    val currentDspConfig: AudioDspConfig
        get() = dspConfig

    val currentSessionId: Int
        get() = attachedSessionId

    val activeNormalizationMode: NormalizationEngineMode
        get() = when {
            dynamicsActiveOk && dspConfig.normalizerEnabled -> NormalizationEngineMode.DYNAMICS_PROCESSING
            fallbackLoudnessActiveOk && dspConfig.normalizerEnabled -> NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK
            else -> NormalizationEngineMode.NONE
        }

    val isBassBoostAttached: Boolean
        get() = bassBoostHandle != null && bassBoostActiveOk

    val appliedState: AudioEffectsAppliedState
        get() {
            val validSession = isValidSessionId(attachedSessionId) && isPlaybackPreparedOrActive
            val effEnhancerReq = dspConfig.enhancerEnabled && dspConfig.preset != VixyDspPreset.NEUTRO
            val normApplied = validSession && dspConfig.normalizerEnabled &&
                (dynamicsActiveOk || fallbackLoudnessActiveOk)
            val enhApplied = validSession && effEnhancerReq &&
                (dynamicsActiveOk || fallbackEqualizerActiveOk)
            val bassApplied = validSession && dspConfig.bassBoostEnabled && bassBoostActiveOk

            val normMode = when {
                !normApplied -> NormalizationEngineMode.NONE
                dynamicsActiveOk -> NormalizationEngineMode.DYNAMICS_PROCESSING
                fallbackLoudnessActiveOk -> NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK
                else -> NormalizationEngineMode.NONE
            }
            val enhMode = when {
                !enhApplied -> EnhancerEngineMode.NONE
                dynamicsActiveOk -> EnhancerEngineMode.DYNAMICS_PROCESSING_POST_EQ
                fallbackEqualizerActiveOk -> EnhancerEngineMode.EQUALIZER_FALLBACK
                else -> EnhancerEngineMode.NONE
            }

            val normSupported = if (validSession && dspConfig.normalizerEnabled && !normApplied && normalizerFailedOnCurrentSession) {
                false
            } else {
                backend.isDynamicsProcessingSupported() || backend.isLoudnessEnhancerSupported()
            }
            val enhSupported = if (validSession && effEnhancerReq && !enhApplied && enhancerFailedOnCurrentSession) {
                false
            } else {
                backend.isDynamicsProcessingSupported() || backend.isEqualizerSupported()
            }
            val bassSupported = if (validSession && dspConfig.bassBoostEnabled && !bassApplied && bassBoostFailedOnCurrentSession) {
                false
            } else {
                backend.isBassBoostSupported()
            }

            val chain = dspConfig.resolveChain()
            val appliedBassStrength = if (bassApplied) {
                chain.enhancer.bassBoostStrength.toInt().coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
            } else {
                0
            }
            val appliedBandGains = if (enhApplied) {
                chain.enhancer.bandGainsDb.toList()
            } else {
                List(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size) { 0f }
            }

            return AudioEffectsAppliedState(
                audioSessionId = if (isValidSessionId(attachedSessionId)) attachedSessionId else C.AUDIO_SESSION_ID_UNSET,
                hasValidSession = validSession,
                isPlaybackActive = isPlaybackPreparedOrActive,
                normalizerRequested = dspConfig.normalizerEnabled,
                normalizerApplied = normApplied,
                normalizerSupported = normSupported,
                normalizationMode = normMode,
                enhancerRequested = effEnhancerReq,
                enhancerPresetRequested = if (effEnhancerReq) dspConfig.preset else VixyDspPreset.NEUTRO,
                enhancerApplied = enhApplied,
                enhancerPresetApplied = if (enhApplied) dspConfig.preset else VixyDspPreset.NEUTRO,
                enhancerSupported = enhSupported,
                enhancerMode = enhMode,
                bassBoostRequested = dspConfig.bassBoostEnabled,
                bassBoostApplied = bassApplied,
                bassBoostSupported = bassSupported,
                bassBoostStrengthRequested = dspConfig.bassBoostStrength.toInt().coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH),
                bassBoostStrengthApplied = appliedBassStrength,
                bandGainsDbApplied = appliedBandGains
            )
        }

    fun setAudioEffects(smartNormalizationEnabled: Boolean, bassBoostEnabled: Boolean) {
        setDspConfig(
            dspConfig.copy(
                normalizerEnabled = smartNormalizationEnabled,
                bassBoostEnabled = bassBoostEnabled
            )
        )
    }

    fun setDspConfig(config: AudioDspConfig) {
        val prev = this.dspConfig
        this.dspConfig = config
        if (prev.normalizerEnabled != config.normalizerEnabled) {
            normalizerFailedOnCurrentSession = false
        }
        val bandsChanged = !prev.customBandGainsDb.contentEquals(config.customBandGainsDb)
        if (prev.preset != config.preset || prev.enhancerEnabled != config.enhancerEnabled || bandsChanged) {
            enhancerFailedOnCurrentSession = false
        }
        val bassStrengthChanged = prev.bassBoostStrength != config.bassBoostStrength
        if (prev.bassBoostEnabled != config.bassBoostEnabled || bassStrengthChanged) {
            bassBoostFailedOnCurrentSession = false
        }

        val chain = config.resolveChain()
        val effEnhancerReq = config.enhancerEnabled && config.preset != VixyDspPreset.NEUTRO
        val requiresDynamicsOrStage12 = config.normalizerEnabled || effEnhancerReq
        val requiresBass = config.bassBoostEnabled ||
            (effEnhancerReq && !dynamicsActiveOk && !fallbackEqualizerActiveOk && chain.enhancer.bassBoostStrength > 0)

        if (!isValidSessionId(attachedSessionId)) {
            if (!requiresDynamicsOrStage12) releaseStage12Effects()
            if (!requiresBass) releaseBassBoostEffect()
            return
        }

        if (!isPlaybackPreparedOrActive) {
            if (!requiresDynamicsOrStage12) releaseStage12Effects()
            if (!requiresBass) releaseBassBoostEffect()
            return
        }

        val normOrPresetChanged = prev.normalizerEnabled != config.normalizerEnabled ||
            prev.preset != config.preset ||
            prev.enhancerEnabled != config.enhancerEnabled ||
            (config.preset == VixyDspPreset.CUSTOM && bandsChanged)
        val missingNorm = config.normalizerEnabled && !dynamicsActiveOk && !fallbackLoudnessActiveOk && !normalizerFailedOnCurrentSession
        val missingEnh = effEnhancerReq && !dynamicsActiveOk && !fallbackEqualizerActiveOk && !enhancerFailedOnCurrentSession

        if (normOrPresetChanged || missingNorm || missingEnh) {
            applyDspChainForSession(attachedSessionId, chain)
        }

        val bassChanged = prev.bassBoostEnabled != config.bassBoostEnabled ||
            bassStrengthChanged ||
            normOrPresetChanged
        val missingBass = config.bassBoostEnabled && !bassBoostActiveOk && !bassBoostFailedOnCurrentSession
        if (bassChanged || missingBass) {
            applyBassBoostForSession(attachedSessionId, chain)
        }
    }

    fun onAudioSessionIdChanged(audioSessionId: Int) {
        if (!isValidSessionId(audioSessionId)) {
            releaseAllEffects()
            attachedSessionId = C.AUDIO_SESSION_ID_UNSET
            resetSessionFailureFlags()
            return
        }

        if (attachedSessionId != audioSessionId) {
            releaseAllEffects()
            attachedSessionId = audioSessionId
            resetSessionFailureFlags()
        }

        if (isPlaybackPreparedOrActive) {
            syncActiveEffectsToSession(audioSessionId)
        }
    }

    fun onPlaybackStateChanged(playbackState: Int, audioSessionId: Int) {
        when (playbackState) {
            Player.STATE_IDLE, Player.STATE_ENDED -> {
                isPlaybackPreparedOrActive = false
                releaseAllEffects()
                resetSessionFailureFlags()
            }
            Player.STATE_BUFFERING, Player.STATE_READY -> {
                isPlaybackPreparedOrActive = true
                if (!isValidSessionId(audioSessionId)) return
                if (attachedSessionId != audioSessionId) {
                    releaseAllEffects()
                    attachedSessionId = audioSessionId
                    resetSessionFailureFlags()
                }
                syncActiveEffectsToSession(attachedSessionId)
            }
        }
    }

    fun onTrackChanged(audioSessionId: Int, playbackState: Int) {
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) return
        if (!isValidSessionId(audioSessionId)) return
        isPlaybackPreparedOrActive = true
        if (attachedSessionId != audioSessionId) {
            releaseAllEffects()
            attachedSessionId = audioSessionId
            resetSessionFailureFlags()
        }
        syncActiveEffectsToSession(attachedSessionId)
    }

    fun release() {
        isPlaybackPreparedOrActive = false
        releaseAllEffects()
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        resetSessionFailureFlags()
    }

    private fun resetSessionFailureFlags() {
        dynamicsFailedOnCurrentSession = false
        normalizerFailedOnCurrentSession = false
        enhancerFailedOnCurrentSession = false
        bassBoostFailedOnCurrentSession = false
    }

    private fun syncActiveEffectsToSession(sessionId: Int) {
        if (!isValidSessionId(sessionId)) return
        val chain = dspConfig.resolveChain()
        applyDspChainForSession(sessionId, chain)
        applyBassBoostForSession(sessionId, chain)
    }

    private fun applyDspChainForSession(sessionId: Int, chain: VixyResolvedDspChain) {
        val needsNormalizer = dspConfig.normalizerEnabled && chain.normalizer.enabled
        val needsEnhancer = dspConfig.enhancerEnabled && dspConfig.preset != VixyDspPreset.NEUTRO
        val activeProcessing = needsNormalizer || needsEnhancer
        if (!activeProcessing) {
            releaseStage12Effects()
            return
        }

        val stageAlreadyApplied = (dynamicsActiveOk || fallbackLoudnessActiveOk || fallbackEqualizerActiveOk) &&
            appliedDspSessionId == sessionId &&
            appliedDspChain == chain &&
            appliedDspNeedsNorm == needsNormalizer &&
            appliedDspNeedsEnhancer == needsEnhancer
        if (stageAlreadyApplied) {
            return
        }

        // Stage 1 (Normalizer) -> Stage 2 (Enhancer) via DynamicsProcessing on API 28+
        if (!dynamicsFailedOnCurrentSession &&
            dynamicsHandle == null &&
            fallbackLoudnessHandle == null &&
            fallbackEqualizerHandle == null &&
            backend.isDynamicsProcessingSupported()
        ) {
            dynamicsHandle = runCatching {
                backend.createDynamicsNormalization(sessionId)
            }.getOrNull()
            if (dynamicsHandle == null) {
                dynamicsFailedOnCurrentSession = true
            }
        }

        dynamicsHandle?.let { dp ->
            val applied = runCatching {
                dp.updateChain(chain)
                dp.setEnabled(true)
            }.isSuccess
            if (applied) {
                dynamicsActiveOk = true
                normalizerFailedOnCurrentSession = false
                enhancerFailedOnCurrentSession = false
                appliedDspSessionId = sessionId
                appliedDspChain = chain
                appliedDspNeedsNorm = needsNormalizer
                appliedDspNeedsEnhancer = needsEnhancer
                releaseFallbackLoudnessEffect()
                releaseFallbackEqualizerEffect()
                return
            }
            runCatching { dp.release() }
            dynamicsHandle = null
            dynamicsActiveOk = false
            dynamicsFailedOnCurrentSession = true
            appliedDspSessionId = C.AUDIO_SESSION_ID_UNSET
            appliedDspChain = null
        }

        // Fallback Stage 1: Independent LoudnessEnhancer when DynamicsProcessing is unavailable
        if (needsNormalizer && chain.normalizer.fallbackGainMb > 0) {
            if (fallbackLoudnessHandle == null && backend.isLoudnessEnhancerSupported()) {
                fallbackLoudnessHandle = runCatching {
                    backend.createFallbackLoudness(sessionId)
                }.getOrNull()
            }
            val enhancer = fallbackLoudnessHandle
            if (enhancer != null) {
                val applied = runCatching {
                    enhancer.setTargetGain(chain.normalizer.fallbackGainMb)
                    enhancer.setEnabled(true)
                }.isSuccess
                if (applied) {
                    fallbackLoudnessActiveOk = true
                    normalizerFailedOnCurrentSession = false
                } else {
                    runCatching { enhancer.release() }
                    fallbackLoudnessHandle = null
                    fallbackLoudnessActiveOk = false
                    normalizerFailedOnCurrentSession = true
                }
            } else {
                fallbackLoudnessActiveOk = false
                normalizerFailedOnCurrentSession = true
            }
        } else {
            releaseFallbackLoudnessEffect()
            normalizerFailedOnCurrentSession = false
        }

        // Fallback Stage 2: Independent Equalizer for Enhancer Presets (Equilibrado / Actitud / Claridad)
        if (needsEnhancer) {
            if (fallbackEqualizerHandle == null && backend.isEqualizerSupported()) {
                fallbackEqualizerHandle = runCatching {
                    backend.createFallbackEqualizer(sessionId)
                }.getOrNull()
            }
            val eq = fallbackEqualizerHandle
            if (eq != null) {
                val applied = runCatching {
                    eq.applyPresetCurve(chain.enhancer.bandCutoffsHz, chain.enhancer.bandGainsDb)
                    eq.setEnabled(true)
                }.isSuccess
                if (applied) {
                    fallbackEqualizerActiveOk = true
                    enhancerFailedOnCurrentSession = false
                } else {
                    runCatching { eq.release() }
                    fallbackEqualizerHandle = null
                    fallbackEqualizerActiveOk = false
                    enhancerFailedOnCurrentSession = true
                }
            } else {
                fallbackEqualizerActiveOk = false
                enhancerFailedOnCurrentSession = true
            }
        } else {
            releaseFallbackEqualizerEffect()
            enhancerFailedOnCurrentSession = false
        }

        if (fallbackLoudnessActiveOk || fallbackEqualizerActiveOk) {
            appliedDspSessionId = sessionId
            appliedDspChain = chain
            appliedDspNeedsNorm = needsNormalizer
            appliedDspNeedsEnhancer = needsEnhancer
        } else {
            appliedDspSessionId = C.AUDIO_SESSION_ID_UNSET
            appliedDspChain = null
        }
    }

    private fun applyBassBoostForSession(sessionId: Int, chain: VixyResolvedDspChain) {
        val needsEnhancer = dspConfig.enhancerEnabled && dspConfig.preset != VixyDspPreset.NEUTRO
        val shouldAttachBass = dspConfig.bassBoostEnabled ||
            (!dynamicsActiveOk && !fallbackEqualizerActiveOk && needsEnhancer && chain.enhancer.bassBoostStrength > 0)

        if (!shouldAttachBass) {
            releaseBassBoostEffect()
            bassBoostFailedOnCurrentSession = false
            return
        }

        val targetStrength = chain.enhancer.bassBoostStrength
            .toInt()
            .coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH)
            .toShort()

        if (bassBoostActiveOk &&
            appliedBassSessionId == sessionId &&
            appliedBassShouldAttach &&
            appliedBassStrength == targetStrength
        ) {
            return
        }

        if (bassBoostHandle == null && backend.isBassBoostSupported()) {
            bassBoostHandle = runCatching {
                backend.createBassBoost(sessionId)
            }.getOrNull()
        }

        val bass = bassBoostHandle
        if (bass != null) {
            val applied = runCatching {
                if (bass.strengthSupported) {
                    runCatching { bass.setStrength(targetStrength) }
                }
                bass.setEnabled(true)
            }.isSuccess
            if (applied) {
                bassBoostActiveOk = true
                bassBoostFailedOnCurrentSession = false
                appliedBassSessionId = sessionId
                appliedBassShouldAttach = true
                appliedBassStrength = targetStrength
            } else {
                runCatching { bass.release() }
                bassBoostHandle = null
                bassBoostActiveOk = false
                bassBoostFailedOnCurrentSession = true
                appliedBassSessionId = C.AUDIO_SESSION_ID_UNSET
                appliedBassShouldAttach = false
                appliedBassStrength = -1
            }
        } else {
            bassBoostActiveOk = false
            bassBoostFailedOnCurrentSession = true
            appliedBassSessionId = C.AUDIO_SESSION_ID_UNSET
            appliedBassShouldAttach = false
            appliedBassStrength = -1
        }
    }

    private fun releaseDynamicsEffect() {
        dynamicsHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        dynamicsHandle = null
        dynamicsActiveOk = false
        appliedDspSessionId = C.AUDIO_SESSION_ID_UNSET
        appliedDspChain = null
    }

    private fun releaseFallbackLoudnessEffect() {
        fallbackLoudnessHandle?.let { handle ->
            runCatching { handle.setTargetGain(0) }
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        fallbackLoudnessHandle = null
        fallbackLoudnessActiveOk = false
    }

    private fun releaseFallbackEqualizerEffect() {
        fallbackEqualizerHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        fallbackEqualizerHandle = null
        fallbackEqualizerActiveOk = false
    }

    private fun releaseStage12Effects() {
        releaseDynamicsEffect()
        releaseFallbackLoudnessEffect()
        releaseFallbackEqualizerEffect()
        appliedDspSessionId = C.AUDIO_SESSION_ID_UNSET
        appliedDspChain = null
        appliedDspNeedsNorm = false
        appliedDspNeedsEnhancer = false
    }

    private fun releaseBassBoostEffect() {
        bassBoostHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        bassBoostHandle = null
        bassBoostActiveOk = false
        appliedBassSessionId = C.AUDIO_SESSION_ID_UNSET
        appliedBassShouldAttach = false
        appliedBassStrength = -1
    }

    private fun releaseAllEffects() {
        releaseStage12Effects()
        releaseBassBoostEffect()
    }

    companion object {
        fun isValidSessionId(sessionId: Int): Boolean {
            return sessionId > 0 && sessionId != C.AUDIO_SESSION_ID_UNSET
        }
    }
}
