package com.example.playback

import android.media.audiofx.BassBoost
import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.C
import androidx.media3.common.Player

data class AudioEffectsConfig(
    val loudnessEnabled: Boolean = false,
    val bassBoostEnabled: Boolean = false,
    val loudnessTargetGainMb: Int = DEFAULT_LOUDNESS_GAIN_MB,
    val bassStrength: Short = DEFAULT_BASS_STRENGTH
) {
    val hasAnyEnabled: Boolean
        get() = loudnessEnabled || bassBoostEnabled

    companion object {
        const val DEFAULT_LOUDNESS_GAIN_MB = 550 // +5.5 dB: clean gain lift without DAC clipping
        const val MAX_SAFE_LOUDNESS_GAIN_MB = 1000
        const val DEFAULT_BASS_STRENGTH: Short = 550 // 55% strength: warm punch without mud
        const val MAX_BASS_STRENGTH: Short = 1000
    }
}

interface LoudnessEffectHandle {
    fun setTargetGain(gainMb: Int)
    fun setEnabled(enabled: Boolean)
    fun release()
}

interface BassBoostEffectHandle {
    val strengthSupported: Boolean
    fun setStrength(strength: Short)
    fun setEnabled(enabled: Boolean)
    fun release()
}

interface AudioEffectEngineFactory {
    fun createLoudnessEnhancer(audioSessionId: Int): LoudnessEffectHandle?
    fun createBassBoost(audioSessionId: Int): BassBoostEffectHandle?
}

object FrameworkAudioEffectEngineFactory : AudioEffectEngineFactory {
    override fun createLoudnessEnhancer(audioSessionId: Int): LoudnessEffectHandle? {
        return runCatching {
            val nativeEffect = LoudnessEnhancer(audioSessionId)
            object : LoudnessEffectHandle {
                override fun setTargetGain(gainMb: Int) {
                    nativeEffect.setTargetGain(gainMb)
                }

                override fun setEnabled(enabled: Boolean) {
                    nativeEffect.enabled = enabled
                }

                override fun release() {
                    nativeEffect.release()
                }
            }
        }.getOrNull()
    }

    override fun createBassBoost(audioSessionId: Int): BassBoostEffectHandle? {
        return runCatching {
            val nativeEffect = BassBoost(0, audioSessionId)
            object : BassBoostEffectHandle {
                override val strengthSupported: Boolean
                    get() = runCatching { nativeEffect.strengthSupported }.getOrDefault(false)

                override fun setStrength(strength: Short) {
                    nativeEffect.setStrength(strength)
                }

                override fun setEnabled(enabled: Boolean) {
                    nativeEffect.enabled = enabled
                }

                override fun release() {
                    nativeEffect.release()
                }
            }
        }.getOrNull()
    }
}

/**
 * Dedicated lifecycle-safe manager for native Android audio effects (LoudnessEnhancer & BassBoost).
 * Decoupled from UI and XML; attaches cleanly to valid ExoPlayer audio sessions, recreates handles
 * when audioSessionId changes, and safely disables/releases resources on stop or service destroy.
 */
class AudioEffectsManager(
    private val engineFactory: AudioEffectEngineFactory = FrameworkAudioEffectEngineFactory
) {
    private var config: AudioEffectsConfig = AudioEffectsConfig()
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var loudnessHandle: LoudnessEffectHandle? = null
    private var bassHandle: BassBoostEffectHandle? = null
    private var isPlaybackActiveOrPrepared: Boolean = true

    val currentConfig: AudioEffectsConfig
        get() = config

    val currentSessionId: Int
        get() = attachedSessionId

    val isLoudnessAttached: Boolean
        get() = loudnessHandle != null

    val isBassAttached: Boolean
        get() = bassHandle != null

    fun updateToggles(loudnessEnabled: Boolean, bassBoostEnabled: Boolean) {
        val next = config.copy(
            loudnessEnabled = loudnessEnabled,
            bassBoostEnabled = bassBoostEnabled
        )
        if (config == next && (loudnessHandle != null || !next.loudnessEnabled) &&
            (bassHandle != null || !next.bassBoostEnabled)
        ) {
            applyCurrentSettings()
            return
        }
        config = next
        if (isValidSessionId(attachedSessionId) && isPlaybackActiveOrPrepared) {
            ensureEffectsAttached(attachedSessionId)
            applyCurrentSettings()
        } else if (!next.hasAnyEnabled) {
            applyCurrentSettings()
        }
    }

    fun onAudioSessionIdChanged(audioSessionId: Int) {
        if (!isValidSessionId(audioSessionId)) {
            releaseEffects()
            attachedSessionId = C.AUDIO_SESSION_ID_UNSET
            return
        }
        if (attachedSessionId != audioSessionId) {
            releaseEffects()
            attachedSessionId = audioSessionId
        }
        if (isPlaybackActiveOrPrepared && config.hasAnyEnabled) {
            ensureEffectsAttached(audioSessionId)
            applyCurrentSettings()
        }
    }

    fun onPlaybackStateChanged(playbackState: Int, audioSessionId: Int) {
        when (playbackState) {
            Player.STATE_IDLE, Player.STATE_ENDED -> {
                isPlaybackActiveOrPrepared = false
                releaseEffects()
            }
            Player.STATE_BUFFERING, Player.STATE_READY -> {
                isPlaybackActiveOrPrepared = true
                if (isValidSessionId(audioSessionId)) {
                    if (attachedSessionId != audioSessionId) {
                        releaseEffects()
                        attachedSessionId = audioSessionId
                    }
                    if (config.hasAnyEnabled) {
                        ensureEffectsAttached(attachedSessionId)
                        applyCurrentSettings()
                    }
                }
            }
        }
    }

    fun release() {
        releaseEffects()
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun ensureEffectsAttached(sessionId: Int) {
        if (!isValidSessionId(sessionId)) return

        if (config.loudnessEnabled && loudnessHandle == null) {
            loudnessHandle = runCatching {
                engineFactory.createLoudnessEnhancer(sessionId)
            }.getOrNull()
        }

        if (config.bassBoostEnabled && bassHandle == null) {
            bassHandle = runCatching {
                engineFactory.createBassBoost(sessionId)
            }.getOrNull()
        }
    }

    private fun applyCurrentSettings() {
        val safeGainMb = config.loudnessTargetGainMb.coerceIn(0, AudioEffectsConfig.MAX_SAFE_LOUDNESS_GAIN_MB)
        val safeBassStrength = config.bassStrength
            .toInt()
            .coerceIn(0, AudioEffectsConfig.MAX_BASS_STRENGTH.toInt())
            .toShort()

        loudnessHandle?.let { handle ->
            runCatching {
                handle.setTargetGain(if (config.loudnessEnabled) safeGainMb else 0)
                handle.setEnabled(config.loudnessEnabled)
            }.onFailure {
                runCatching { handle.release() }
                loudnessHandle = null
            }
        }

        bassHandle?.let { handle ->
            runCatching {
                if (handle.strengthSupported) {
                    handle.setStrength(if (config.bassBoostEnabled) safeBassStrength else 0.toShort())
                }
                handle.setEnabled(config.bassBoostEnabled)
            }.onFailure {
                runCatching { handle.release() }
                bassHandle = null
            }
        }
    }

    private fun releaseEffects() {
        loudnessHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        loudnessHandle = null

        bassHandle?.let { handle ->
            runCatching { handle.setEnabled(false) }
            runCatching { handle.release() }
        }
        bassHandle = null
    }

    companion object {
        fun isValidSessionId(sessionId: Int): Boolean {
            return sessionId > 0 && sessionId != C.AUDIO_SESSION_ID_UNSET
        }
    }
}
