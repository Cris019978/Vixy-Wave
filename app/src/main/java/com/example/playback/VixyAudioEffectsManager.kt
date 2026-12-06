package com.example.playback

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Player

enum class NormalizationEngineMode {
    NONE,
    DYNAMICS_PROCESSING,
    LOUDNESS_ENHANCER_FALLBACK
}

/**
 * Fixed conservative audio parameters for Vixy's audio philosophy:
 * - Balances perceived loudness between tracks without squashing musical transients.
 * - Controls excessive digital peaks via a gentle broadband compressor + real-time limiter (API 28+).
 * - Falls back cleanly to a conservative LoudnessEnhancer gain when DynamicsProcessing is unavailable.
 * - Keeps Bass Boost moderate and completely independent from normalization.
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
    // Note: LoudnessEnhancer does not provide real-time peak limiting, so gain is kept modest.
    const val FALLBACK_LOUDNESS_GAIN_MB = 350 // +3.5 dB

    // Moderate fixed BassBoost strength (out of 1000)
    const val BASS_BOOST_STRENGTH: Short = 450
}

interface DynamicsNormalizationHandle {
    fun setEnabled(enabled: Boolean)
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
            // Some OEMs/emulators return null or empty from queryEffects(); let constructor attempt safely.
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
            val mbc = DynamicsProcessing.Mbc(
                /* inUse = */ true,
                /* enabled = */ true,
                /* bandCount = */ 1
            ).apply {
                setBand(
                    0,
                    DynamicsProcessing.MbcBand(
                        /* enabled = */ true,
                        /* cutoffFrequency = */ VixyAudioDefaults.MBC_CUTOFF_HZ,
                        /* attackTime = */ VixyAudioDefaults.MBC_ATTACK_MS,
                        /* releaseTime = */ VixyAudioDefaults.MBC_RELEASE_MS,
                        /* ratio = */ VixyAudioDefaults.MBC_RATIO,
                        /* threshold = */ VixyAudioDefaults.MBC_THRESHOLD_DB,
                        /* kneeWidth = */ VixyAudioDefaults.MBC_KNEE_WIDTH_DB,
                        /* noiseGateThreshold = */ VixyAudioDefaults.MBC_NOISE_GATE_THRESHOLD_DB,
                        /* expanderRatio = */ VixyAudioDefaults.MBC_EXPANDER_RATIO,
                        /* preGain = */ VixyAudioDefaults.MBC_PRE_GAIN_DB,
                        /* postGain = */ VixyAudioDefaults.MBC_POST_GAIN_DB
                    )
                )
            }

            val limiter = DynamicsProcessing.Limiter(
                /* inUse = */ true,
                /* enabled = */ true,
                /* linkGroup = */ 0,
                /* attackTime = */ VixyAudioDefaults.LIMITER_ATTACK_MS,
                /* releaseTime = */ VixyAudioDefaults.LIMITER_RELEASE_MS,
                /* ratio = */ VixyAudioDefaults.LIMITER_RATIO,
                /* threshold = */ VixyAudioDefaults.LIMITER_THRESHOLD_DB,
                /* postGain = */ VixyAudioDefaults.LIMITER_POST_GAIN_DB
            )

            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                /* channelCount = */ 2,
                /* preEqInUse = */ false,
                /* preEqBandCount = */ 0,
                /* mbcInUse = */ true,
                /* mbcBandCount = */ 1,
                /* postEqInUse = */ false,
                /* postEqBandCount = */ 0,
                /* limiterInUse = */ true
            )
                .setInputGainAllChannelsTo(0.0f)
                .setMbcAllChannelsTo(mbc)
                .setLimiterAllChannelsTo(limiter)
                .build()

            val dp = DynamicsProcessing(/* priority = */ 0, audioSessionId, config)
            dp.setInputGainAllChannelsTo(0.0f)
            dp.setMbcAllChannelsTo(mbc)
            dp.setLimiterAllChannelsTo(limiter)

            object : DynamicsNormalizationHandle {
                override fun setEnabled(enabled: Boolean) {
                    dp.enabled = enabled
                }

                override fun release() {
                    dp.release()
                }
            }
        }.getOrNull()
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
 * Manages two decoupled audio features on the active ExoPlayer audioSessionId:
 * 1. Smart Audio Normalization: real DynamicsProcessing (MBC + Limiter) on API 28+,
 *    or conservative LoudnessEnhancer fallback when DynamicsProcessing is unavailable.
 * 2. Bass Boost: moderate fixed BassBoost strength running independently and simultaneously.
 */
class VixyAudioEffectsManager(
    private val backend: VixyAudioEffectBackend = AndroidVixyAudioEffectBackend
) {
    private var normalizationEnabled: Boolean = false
    private var bassBoostEnabled: Boolean = false
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var isPlaybackPreparedOrActive: Boolean = false

    private var dynamicsHandle: DynamicsNormalizationHandle? = null
    private var fallbackLoudnessHandle: FallbackLoudnessHandle? = null
    private var bassBoostHandle: BassBoostHandle? = null

    val isNormalizationRequested: Boolean
        get() = normalizationEnabled

    val isBassBoostRequested: Boolean
        get() = bassBoostEnabled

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
        val normChanged = this.normalizationEnabled != smartNormalizationEnabled
        val bassChanged = this.bassBoostEnabled != bassBoostEnabled
        this.normalizationEnabled = smartNormalizationEnabled
        this.bassBoostEnabled = bassBoostEnabled

        if (!isValidSessionId(attachedSessionId)) {
            if (!smartNormalizationEnabled && !bassBoostEnabled) {
                releaseAllEffects()
            }
            return
        }

        if (!isPlaybackPreparedOrActive) {
            if (!smartNormalizationEnabled) releaseNormalizationEffects()
            if (!bassBoostEnabled) releaseBassBoostEffect()
            return
        }

        if (normChanged || (smartNormalizationEnabled && activeNormalizationMode == NormalizationEngineMode.NONE)) {
            applyNormalizationForSession(attachedSessionId)
        }
        if (bassChanged || (bassBoostEnabled && bassBoostHandle == null)) {
            applyBassBoostForSession(attachedSessionId)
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

    /**
     * Called on media item transitions: verifies the current audioSessionId without interrupting
     * playback, reassociating only if the session ID changed or handles were previously released.
     */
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
        applyNormalizationForSession(sessionId)
        applyBassBoostForSession(sessionId)
    }

    private fun applyNormalizationForSession(sessionId: Int) {
        if (!normalizationEnabled) {
            // Safely disable and release when turned off so no stale processing remains attached
            releaseNormalizationEffects()
            return
        }

        // 1. Prefer API 28+ DynamicsProcessing (MBC + Limiter)
        if (dynamicsHandle == null && fallbackLoudnessHandle == null && backend.isDynamicsProcessingSupported()) {
            dynamicsHandle = runCatching {
                backend.createDynamicsNormalization(sessionId)
            }.getOrNull()
        }

        dynamicsHandle?.let { dp ->
            val applied = runCatching {
                dp.setEnabled(true)
            }.isSuccess
            if (applied) {
                return
            }
            // Device refused enabling DynamicsProcessing -> release and fall back to LoudnessEnhancer
            runCatching { dp.release() }
            dynamicsHandle = null
        }

        // 2. Conservative LoudnessEnhancer fallback (< API 28 or incompatible hardware HAL)
        if (fallbackLoudnessHandle == null && backend.isLoudnessEnhancerSupported()) {
            fallbackLoudnessHandle = runCatching {
                backend.createFallbackLoudness(sessionId)
            }.getOrNull()
        }

        fallbackLoudnessHandle?.let { enhancer ->
            val applied = runCatching {
                enhancer.setTargetGain(VixyAudioDefaults.FALLBACK_LOUDNESS_GAIN_MB)
                enhancer.setEnabled(true)
            }.isSuccess
            if (!applied) {
                runCatching { enhancer.release() }
                fallbackLoudnessHandle = null
            }
        }
    }

    private fun applyBassBoostForSession(sessionId: Int) {
        if (!bassBoostEnabled) {
            releaseBassBoostEffect()
            return
        }

        if (bassBoostHandle == null && backend.isBassBoostSupported()) {
            bassBoostHandle = runCatching {
                backend.createBassBoost(sessionId)
            }.getOrNull()
        }

        bassBoostHandle?.let { bass ->
            val applied = runCatching {
                if (bass.strengthSupported) {
                    bass.setStrength(VixyAudioDefaults.BASS_BOOST_STRENGTH)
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
