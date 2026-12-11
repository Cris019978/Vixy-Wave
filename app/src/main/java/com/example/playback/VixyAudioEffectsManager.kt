package com.example.playback

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Player
import com.vixy.audio.dsp.AudioDspConfig
import com.vixy.audio.dsp.DspStage
import com.vixy.audio.dsp.VixyDspPreset
import com.vixy.audio.dsp.VixyResolvedDspChain

enum class NormalizationEngineMode {
    NONE,
    DYNAMICS_PROCESSING,
    LOUDNESS_ENHANCER_FALLBACK
}

/**
 * Fixed conservative audio parameters for Vixy's audio philosophy:
 * - Stage 1 (Normalizer): Balances perceived loudness via broadband MBC + real-time limiter (API 28+).
 * - Stage 2 (Enhancer): Applies Post-EQ tonal preset contour AFTER normalization so clarity/attitude
 *   never saturates or clips the output.
 * - Falls back cleanly to a conservative LoudnessEnhancer + BassBoost when DynamicsProcessing is unavailable.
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
    fun createDynamicsNormalization(audioSessionId: Int): DynamicsNormalizationHandle?
    fun createFallbackLoudness(audioSessionId: Int): FallbackLoudnessHandle?
    fun createBassBoost(audioSessionId: Int): BassBoostHandle?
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
}

/**
 * Independent audio effects lifecycle manager for Vixy.
 * Enforces Stage 1 (Normalizer) -> Stage 2 (Enhancer) ordering on the active audioSessionId:
 * 1. API 28+ DynamicsProcessing (MBC Normalizer -> Post-EQ Enhancer -> Limiter)
 * 2. Conservative LoudnessEnhancer + BassBoost fallback when DynamicsProcessing is unavailable.
 */
class VixyAudioEffectsManager(
    private val backend: VixyAudioEffectBackend = AndroidVixyAudioEffectBackend
) {
    private var dspConfig: AudioDspConfig = AudioDspConfig()
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var isPlaybackPreparedOrActive: Boolean = false

    private var dynamicsHandle: DynamicsNormalizationHandle? = null
    private var fallbackLoudnessHandle: FallbackLoudnessHandle? = null
    private var bassBoostHandle: BassBoostHandle? = null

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
            dynamicsHandle != null -> NormalizationEngineMode.DYNAMICS_PROCESSING
            fallbackLoudnessHandle != null -> NormalizationEngineMode.LOUDNESS_ENHANCER_FALLBACK
            else -> NormalizationEngineMode.NONE
        }

    val isBassBoostAttached: Boolean
        get() = bassBoostHandle != null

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
        val chain = config.resolveChain()
        val requiresDynamicsOrNorm = chain.normalizer.enabled
        val requiresBass = config.bassBoostEnabled ||
            (config.enhancerEnabled && config.preset != VixyDspPreset.NEUTRO && chain.enhancer.bassBoostStrength > 0)

        if (!isValidSessionId(attachedSessionId)) {
            if (!requiresDynamicsOrNorm && !requiresBass) {
                releaseAllEffects()
            }
            return
        }

        if (!isPlaybackPreparedOrActive) {
            if (!requiresDynamicsOrNorm) releaseNormalizationEffects()
            if (!requiresBass) releaseBassBoostEffect()
            return
        }

        val normOrPresetChanged = prev != config
        if (normOrPresetChanged || (requiresDynamicsOrNorm && activeNormalizationMode == NormalizationEngineMode.NONE)) {
            applyDspChainForSession(attachedSessionId, chain)
        }
        if (normOrPresetChanged || (requiresBass && bassBoostHandle == null)) {
            applyBassBoostForSession(attachedSessionId, chain)
        }
    }

    fun onAudioSessionIdChanged(audioSessionId: Int) {
        if (!isValidSessionId(audioSessionId)) {
            releaseAllEffects()
            attachedSessionId = C.AUDIO_SESSION_ID_UNSET
            return
        }

        if (attachedSessionId != audioSessionId) {
            releaseAllEffects()
            attachedSessionId = audioSessionId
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
            }
            Player.STATE_BUFFERING, Player.STATE_READY -> {
                isPlaybackPreparedOrActive = true
                if (!isValidSessionId(audioSessionId)) return
                if (attachedSessionId != audioSessionId) {
                    releaseAllEffects()
                    attachedSessionId = audioSessionId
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
        }
        syncActiveEffectsToSession(attachedSessionId)
    }

    fun release() {
        isPlaybackPreparedOrActive = false
        releaseAllEffects()
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun syncActiveEffectsToSession(sessionId: Int) {
        if (!isValidSessionId(sessionId)) return
        val chain = dspConfig.resolveChain()
        applyDspChainForSession(sessionId, chain)
        applyBassBoostForSession(sessionId, chain)
    }

    private fun applyDspChainForSession(sessionId: Int, chain: VixyResolvedDspChain) {
        val activeProcessing = chain.normalizer.enabled ||
            (dspConfig.enhancerEnabled && dspConfig.preset != VixyDspPreset.NEUTRO)
        if (!activeProcessing) {
            releaseNormalizationEffects()
            return
        }

        // Stage 1 (Normalizer) -> Stage 2 (Enhancer) via DynamicsProcessing on API 28+
        if (dynamicsHandle == null && fallbackLoudnessHandle == null && backend.isDynamicsProcessingSupported()) {
            dynamicsHandle = runCatching {
                backend.createDynamicsNormalization(sessionId)
            }.getOrNull()
        }

        dynamicsHandle?.let { dp ->
            val applied = runCatching {
                dp.updateChain(chain)
                dp.setEnabled(true)
            }.isSuccess
            if (applied) {
                return
            }
            runCatching { dp.release() }
            dynamicsHandle = null
        }

        // Conservative LoudnessEnhancer fallback when DynamicsProcessing is unavailable
        if (!dspConfig.normalizerEnabled || chain.normalizer.fallbackGainMb <= 0) {
            releaseNormalizationEffects()
            return
        }
        if (fallbackLoudnessHandle == null && backend.isLoudnessEnhancerSupported()) {
            fallbackLoudnessHandle = runCatching {
                backend.createFallbackLoudness(sessionId)
            }.getOrNull()
        }

        fallbackLoudnessHandle?.let { enhancer ->
            val applied = runCatching {
                enhancer.setTargetGain(chain.normalizer.fallbackGainMb)
                enhancer.setEnabled(true)
            }.isSuccess
            if (!applied) {
                runCatching { enhancer.release() }
                fallbackLoudnessHandle = null
            }
        }
    }

    private fun applyBassBoostForSession(sessionId: Int, chain: VixyResolvedDspChain) {
        // When DynamicsProcessing is active with an Enhancer preset (no manual bassBoost switch),
        // Post-EQ handles the contour; manual bassBoostEnabled or fallback mode attaches BassBoost.
        val shouldAttachBass = dspConfig.bassBoostEnabled ||
            (dynamicsHandle == null && dspConfig.enhancerEnabled &&
                dspConfig.preset != VixyDspPreset.NEUTRO && chain.enhancer.bassBoostStrength > 0)

        if (!shouldAttachBass) {
            releaseBassBoostEffect()
            return
        }

        if (bassBoostHandle == null && backend.isBassBoostSupported()) {
            bassBoostHandle = runCatching {
                backend.createBassBoost(sessionId)
            }.getOrNull()
        }

        val targetStrength = if (dspConfig.bassBoostEnabled) {
            chain.enhancer.bassBoostStrength.coerceAtLeast(VixyAudioDefaults.BASS_BOOST_STRENGTH)
        } else {
            chain.enhancer.bassBoostStrength
        }

        bassBoostHandle?.let { bass ->
            val applied = runCatching {
                if (bass.strengthSupported) {
                    bass.setStrength(targetStrength)
                }
                bass.setEnabled(true)
            }.isSuccess
            if (!applied) {
                runCatching { bass.release() }
                bassBoostHandle = null
            }
        }
    }

    private fun releaseNormalizationEffects() {
        dynamicsHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        dynamicsHandle = null

        fallbackLoudnessHandle?.let { handle ->
            runCatching { handle.setTargetGain(0) }
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        fallbackLoudnessHandle = null
    }

    private fun releaseBassBoostEffect() {
        bassBoostHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        bassBoostHandle = null
    }

    private fun releaseAllEffects() {
        releaseNormalizationEffects()
        releaseBassBoostEffect()
    }

    companion object {
        fun isValidSessionId(sessionId: Int): Boolean {
            return sessionId > 0 && sessionId != C.AUDIO_SESSION_ID_UNSET
        }
    }
}
