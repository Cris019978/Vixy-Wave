package com.example.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.Equalizer
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.example.VixyApp
import com.example.ui.player.PlayerActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.vixy.audio.dsp.AudioDspConfig
import com.vixy.audio.dsp.VixyDspPreset

/**
 * Core background audio engine for Vixy (Veyra Team).
 *
 * Responsibilities:
 * - Hosts a single ExoPlayer instance backed by Media3 SimpleCache (CacheDataSource).
 * - Handles Audio Focus and automatic pause on headphone/Bluetooth disconnect (AudioBecomingNoisy).
 * - Hosts native Android Equalizer presets and VixyAudioEffectsManager (Smart Normalization + Bass Boost)
 *   tied to ExoPlayer's active audioSessionId.
 * - Feeds decoded PCM frames to VixyAudioSpectrumEngine via TeeAudioProcessor for zero-permission
 *   real-time Bass/Mid/Treble spectrum & beat visualization.
 * - Restores persisted sound toggles via SharedPreferences and applies them only when a valid session exists.
 */
@OptIn(UnstableApi::class)
class VixyPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var equalizer: Equalizer? = null
    private var attachedAudioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var currentEqPresetIndex: Int = 0
    private val audioEffectsManager = VixyAudioEffectsManager()
    private var audioFocusController: VixyAudioFocusController? = null

    override fun onCreate() {
        super.onCreate()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val dataSourceFactory = CacheManager.buildDataSourceFactory(this)
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(
                        arrayOf(TeeAudioProcessor(VixyAudioSpectrumEngine.audioBufferSink))
                    )
                    .build()
            }
        }

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        val focusController = VixyAudioFocusController(
            target = object : AudioFocusTarget {
                override val isPlaying: Boolean get() = player.isPlaying
                override val playWhenReady: Boolean get() = player.playWhenReady
                override val volume: Float get() = player.volume
                override fun play() {
                    player.play()
                }
                override fun pause() {
                    player.pause()
                }
                override fun setVolume(volume: Float) {
                    player.volume = volume
                }
            },
            platform = AndroidAudioFocusPlatform(this)
        ).also { audioFocusController = it }

        // Restore saved SharedPreferences toggles synchronously; they stay dormant until a valid
        // audioSessionId and active/prepared playback state exist.
        val savedAudioPrefs = (application as? VixyApp)?.audioPreferences?.currentState()
        if (savedAudioPrefs != null) {
            audioEffectsManager.setDspConfig(savedAudioPrefs.toAudioDspConfig())
        }

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachEqualizerIfReady(audioSessionId)
                audioEffectsManager.onAudioSessionIdChanged(audioSessionId)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                VixyAudioSpectrumEngine.onPlaybackStateChanged(isPlaying)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady &&
                    player.playbackState != Player.STATE_ENDED &&
                    player.playbackState != Player.STATE_IDLE
                ) {
                    focusController.onPlaybackRequested()
                } else if (!playWhenReady) {
                    focusController.onPlaybackPausedOrEnded()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                audioEffectsManager.onPlaybackStateChanged(playbackState, player.audioSessionId)
                when (playbackState) {
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        VixyAudioSpectrumEngine.onPlaybackStateChanged(false)
                        focusController.onPlaybackPausedOrEnded()
                    }
                    Player.STATE_READY -> {
                        VixyAudioSpectrumEngine.onPlaybackStateChanged(player.isPlaying)
                        if (player.playWhenReady) {
                            focusController.onPlaybackRequested()
                        }
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                VixyAudioSpectrumEngine.reset()
                audioEffectsManager.onTrackChanged(player.audioSessionId, player.playbackState)
            }
        })

        val launchIntent = Intent(this, PlayerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityPendingIntent)
            .setCallback(VixySessionCallback())
            .build()

        attachEqualizerIfReady(player.audioSessionId)
        audioEffectsManager.onAudioSessionIdChanged(player.audioSessionId)
        audioEffectsManager.onPlaybackStateChanged(player.playbackState, player.audioSessionId)
    }

    private fun attachEqualizerIfReady(audioSessionId: Int) {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId <= 0) return
        if (attachedAudioSessionId == audioSessionId && equalizer != null) {
            applyEqualizerCurve(currentEqPresetIndex)
            return
        }
        runCatching {
            equalizer?.release()
            equalizer = Equalizer(0, audioSessionId).apply {
                enabled = currentEqPresetIndex != 0
            }
            attachedAudioSessionId = audioSessionId
            applyEqualizerCurve(currentEqPresetIndex)
        }
    }

    private fun applyEqualizerCurve(presetIndex: Int) {
        currentEqPresetIndex = presetIndex.coerceIn(0, 4)
        val eq = equalizer ?: return
        runCatching {
            if (currentEqPresetIndex == 0) {
                eq.enabled = false
                return
            }
            eq.enabled = true
            val bands = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            val minLevel = range[0].toInt()
            val maxLevel = range[1].toInt()
            // 5 normalized weights (-1f..+1f) across low -> high frequencies
            val curve = when (currentEqPresetIndex) {
                1 -> floatArrayOf(0.55f, 0.38f, 0.05f, -0.05f, 0.12f) // Bass Boost
                2 -> floatArrayOf(-0.18f, 0.12f, 0.48f, 0.42f, 0.10f) // Vocal
                3 -> floatArrayOf(0.42f, 0.20f, -0.10f, 0.30f, 0.48f) // Electronic
                4 -> floatArrayOf(0.32f, 0.14f, -0.08f, 0.24f, 0.38f) // Studio / Rock
                else -> floatArrayOf(0f, 0f, 0f, 0f, 0f)
            }
            for (b in 0 until bands) {
                val mappedIdx = ((b.toFloat() / bands.toFloat()) * curve.size)
                    .toInt()
                    .coerceIn(0, curve.lastIndex)
                val norm = curve[mappedIdx]
                val targetLevel = if (norm >= 0f) {
                    (maxLevel * norm * 0.65f).toInt()
                } else {
                    (minLevel * (-norm) * 0.55f).toInt()
                }.coerceIn(minLevel, maxLevel).toShort()
                eq.setBandLevel(b.toShort(), targetLevel)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        audioFocusController?.release()
        audioFocusController = null
        audioEffectsManager.release()
        runCatching { equalizer?.release() }
        equalizer = null
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private inner class VixySessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val baseResult = super.onConnect(session, controller)
            val sessionCommands = baseResult.availableSessionCommands.buildUpon()
                .add(SessionCommand(CMD_SET_EQ_PRESET, Bundle.EMPTY))
                .add(SessionCommand(CMD_SET_AUDIO_EFFECTS, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(baseResult.availablePlayerCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CMD_SET_EQ_PRESET -> {
                    val presetIndex = args.getInt(ARG_PRESET_INDEX, 0)
                    val player = session.player
                    if (player is ExoPlayer) {
                        attachEqualizerIfReady(player.audioSessionId)
                    }
                    applyEqualizerCurve(presetIndex)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_SET_AUDIO_EFFECTS -> {
                    val normalizationEnabled = args.getBoolean(ARG_NORMALIZATION_ENABLED, false)
                    val bassBoostEnabled = args.getBoolean(ARG_BASS_ENABLED, false)
                    val presetKey = args.getString(ARG_DSP_PRESET_KEY, VixyDspPreset.NEUTRO.key)
                    val enhancerEnabled = args.getBoolean(ARG_DSP_ENHANCER_ENABLED, false)
                    val player = session.player
                    if (player is ExoPlayer) {
                        audioEffectsManager.onAudioSessionIdChanged(player.audioSessionId)
                        audioEffectsManager.onPlaybackStateChanged(player.playbackState, player.audioSessionId)
                    }
                    val dspConfig = AudioDspConfig(
                        preset = VixyDspPreset.fromKey(presetKey),
                        normalizerEnabled = normalizationEnabled,
                        enhancerEnabled = enhancerEnabled,
                        bassBoostEnabled = bassBoostEnabled
                    )
                    audioEffectsManager.setDspConfig(dspConfig)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }
    }

    companion object {
        const val CMD_SET_EQ_PRESET = "com.example.vixy.CMD_SET_EQ_PRESET"
        const val ARG_PRESET_INDEX = "preset_index"
        const val CMD_SET_AUDIO_EFFECTS = "com.example.vixy.CMD_SET_AUDIO_EFFECTS"
        const val ARG_NORMALIZATION_ENABLED = "smart_normalization_enabled"
        const val ARG_BASS_ENABLED = "bass_boost_enabled"
        const val ARG_DSP_PRESET_KEY = "dsp_preset_key"
        const val ARG_DSP_ENHANCER_ENABLED = "dsp_enhancer_enabled"
    }
}
