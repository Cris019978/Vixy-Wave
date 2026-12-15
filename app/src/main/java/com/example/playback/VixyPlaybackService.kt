package com.example.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import androidx.media3.exoplayer.source.ShuffleOrder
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
    private val audioEffectsManager = VixyAudioEffectsManager()
    private var audioFocusController: VixyAudioFocusController? = null
    private var crossfadeEngine: VixyCrossfadeEngine? = null
    private var onlinePreloadManager: VixyOnlinePreloadManager? = null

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

        val preloadManager = VixyOnlinePreloadManager(
            context = this,
            mainPlayer = player
        ).also { onlinePreloadManager = it }

        val crossfade = VixyCrossfadeEngine(
            context = this,
            mainPlayer = player,
            mediaSourceFactory = mediaSourceFactory,
            audioAttributes = audioAttributes,
            onPreparingTargetMedia = { targetId ->
                preloadManager.onPlaybackAboutToPrepareTrack(targetId)
            }
        ).also { crossfadeEngine = it }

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
                    crossfade.setFocusVolumeMultiplier(volume)
                }
            },
            platform = AndroidAudioFocusPlatform(this)
        ).also { audioFocusController = it }

        // Restore saved SharedPreferences toggles synchronously; they stay dormant until a valid
        // audioSessionId and active/prepared playback state exist.
        val savedAudioPrefs = (application as? VixyApp)?.audioPreferences?.currentState()
        if (savedAudioPrefs != null) {
            audioEffectsManager.setDspConfig(savedAudioPrefs.toAudioDspConfig())
            crossfade.setConfig(
                enabled = savedAudioPrefs.crossfadeEnabled,
                seconds = savedAudioPrefs.crossfadeSeconds
            )
            preloadManager.setEnabled(savedAudioPrefs.preloadOnlineEnabled)
        }

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                crossfade.syncAudioSessionId(audioSessionId)
                audioEffectsManager.onAudioSessionIdChanged(audioSessionId)
                publishAudioEffectsState()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                VixyAudioSpectrumEngine.onPlaybackStateChanged(isPlaying)
                if (isPlaying) {
                    audioEffectsManager.onTrackChanged(player.audioSessionId, player.playbackState)
                }
                publishAudioEffectsState()
                preloadManager.onPlaybackStateDirty()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                crossfade.onMainPlayWhenReadyChanged(playWhenReady)
                if (playWhenReady &&
                    player.playbackState != Player.STATE_ENDED &&
                    player.playbackState != Player.STATE_IDLE
                ) {
                    focusController.onPlaybackRequested()
                } else if (!playWhenReady) {
                    focusController.onPlaybackPausedOrEnded()
                }
                preloadManager.onPlaybackStateDirty()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                crossfade.onMainPlaybackStateChanged(playbackState)
                audioEffectsManager.onPlaybackStateChanged(playbackState, player.audioSessionId)
                publishAudioEffectsState()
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
                preloadManager.onPlaybackStateDirty()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                crossfade.onMainPositionDiscontinuity(reason)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                crossfade.onTimelineChanged()
                preloadManager.onPlaybackStateDirty()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                preloadManager.onPlaybackAboutToPrepareTrack(mediaItem?.mediaId)
                crossfade.onMainMediaItemTransition(mediaItem, reason)
                VixyAudioSpectrumEngine.reset()
                audioEffectsManager.onTrackChanged(player.audioSessionId, player.playbackState)
                publishAudioEffectsState()
                preloadManager.onPlaybackStateDirty(immediate = true)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                preloadManager.onPlaybackStateDirty()
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled) {
                    applyFullShuffleKeepCurrent(player)
                }
                crossfade.onTimelineChanged()
                preloadManager.onPlaybackStateDirty()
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

        audioEffectsManager.onAudioSessionIdChanged(player.audioSessionId)
        audioEffectsManager.onPlaybackStateChanged(player.playbackState, player.audioSessionId)
        publishAudioEffectsState()
    }

    private fun publishAudioEffectsState() {
        mediaSession?.setSessionExtras(audioEffectsManager.appliedState.toBundle())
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
        onlinePreloadManager?.release()
        onlinePreloadManager = null
        crossfadeEngine?.release()
        crossfadeEngine = null
        audioFocusController?.release()
        audioFocusController = null
        audioEffectsManager.release()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private fun applyFullShuffleKeepCurrent(player: ExoPlayer) {
        val count = player.mediaItemCount
        if (count <= 1) return
        val cur = player.currentMediaItemIndex.takeIf { it in 0 until count } ?: 0
        val remaining = (0 until count).filter { it != cur }.shuffled()
        val shuffledIndices = IntArray(count)
        shuffledIndices[0] = cur
        for (i in remaining.indices) {
            shuffledIndices[i + 1] = remaining[i]
        }
        player.setShuffleOrder(
            ShuffleOrder.DefaultShuffleOrder(shuffledIndices, System.nanoTime())
        )
    }

    private fun moveInShuffleOrder(player: ExoPlayer, fromOrderPos: Int, toOrderPos: Int) {
        val count = player.mediaItemCount
        if (count <= 1 || fromOrderPos !in 0 until count || toOrderPos !in 0 until count || fromOrderPos == toOrderPos) {
            return
        }
        val timeline = player.currentTimeline
        val ordered = if (!timeline.isEmpty && timeline.windowCount == count) {
            val cur = player.currentMediaItemIndex.takeIf { it in 0 until count } ?: 0
            val visited = HashSet<Int>(count)
            val prevChain = ArrayList<Int>()
            var cursor = timeline.getPreviousWindowIndex(cur, Player.REPEAT_MODE_OFF, true)
            while (cursor in 0 until count && cursor != cur && visited.add(cursor)) {
                prevChain.add(cursor)
                cursor = timeline.getPreviousWindowIndex(cursor, Player.REPEAT_MODE_OFF, true)
            }
            prevChain.reverse()
            val list = ArrayList<Int>(count)
            list.addAll(prevChain)
            if (visited.add(cur)) list.add(cur)
            cursor = timeline.getNextWindowIndex(cur, Player.REPEAT_MODE_OFF, true)
            while (cursor in 0 until count && visited.add(cursor)) {
                list.add(cursor)
                cursor = timeline.getNextWindowIndex(cursor, Player.REPEAT_MODE_OFF, true)
            }
            for (i in 0 until count) {
                if (visited.add(i)) list.add(i)
            }
            list
        } else {
            (0 until count).toMutableList()
        }
        val moved = ordered.removeAt(fromOrderPos)
        ordered.add(toOrderPos, moved)
        player.setShuffleOrder(
            ShuffleOrder.DefaultShuffleOrder(ordered.toIntArray(), System.nanoTime())
        )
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
                .add(SessionCommand(CMD_SET_CROSSFADE_CONFIG, Bundle.EMPTY))
                .add(SessionCommand(CMD_SET_PRELOAD_CONFIG, Bundle.EMPTY))
                .add(SessionCommand(CMD_CROSSFADE_SKIP_NEXT, Bundle.EMPTY))
                .add(SessionCommand(CMD_CROSSFADE_JUMP_TO_INDEX, Bundle.EMPTY))
                .add(SessionCommand(CMD_RESHUFFLE_KEEP_CURRENT, Bundle.EMPTY))
                .add(SessionCommand(CMD_MOVE_SHUFFLE_ITEM, Bundle.EMPTY))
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
                    val mappedPreset = when (presetIndex) {
                        1 -> VixyDspPreset.ACTITUD
                        2 -> VixyDspPreset.CLARIDAD
                        3, 4 -> VixyDspPreset.EQUILIBRADO
                        else -> VixyDspPreset.NEUTRO
                    }
                    val player = session.player
                    if (player is ExoPlayer) {
                        audioEffectsManager.onAudioSessionIdChanged(player.audioSessionId)
                        audioEffectsManager.onPlaybackStateChanged(player.playbackState, player.audioSessionId)
                    }
                    val current = audioEffectsManager.currentDspConfig
                    audioEffectsManager.setDspConfig(
                        current.copy(
                            preset = mappedPreset,
                            enhancerEnabled = mappedPreset != VixyDspPreset.NEUTRO
                        )
                    )
                    publishAudioEffectsState()
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_SUCCESS, audioEffectsManager.appliedState.toBundle())
                    )
                }
                CMD_SET_AUDIO_EFFECTS -> {
                    val normalizationEnabled = args.getBoolean(ARG_NORMALIZATION_ENABLED, false)
                    val bassBoostEnabled = args.getBoolean(ARG_BASS_ENABLED, false)
                    val bassBoostStrength = args.getInt(
                        ARG_BASS_STRENGTH,
                        AudioDspConfig.DEFAULT_BASS_BOOST_STRENGTH.toInt()
                    ).coerceIn(0, AudioDspConfig.MAX_BASS_BOOST_STRENGTH).toShort()
                    val presetKey = args.getString(ARG_DSP_PRESET_KEY, VixyDspPreset.NEUTRO.key)
                    val enhancerEnabled = args.getBoolean(ARG_DSP_ENHANCER_ENABLED, false)
                    val customBandGains = args.getFloatArray(ARG_CUSTOM_BAND_GAINS_DB)
                        ?: FloatArray(AudioDspConfig.DEFAULT_BAND_CUTOFFS_HZ.size)
                    val dspConfig = AudioDspConfig(
                        preset = VixyDspPreset.fromKey(presetKey),
                        normalizerEnabled = normalizationEnabled,
                        enhancerEnabled = enhancerEnabled,
                        bassBoostEnabled = bassBoostEnabled,
                        bassBoostStrength = bassBoostStrength,
                        customBandGainsDb = customBandGains
                    )
                    audioEffectsManager.setDspConfig(dspConfig)
                    val player = session.player
                    if (player is ExoPlayer) {
                        audioEffectsManager.onAudioSessionIdChanged(player.audioSessionId)
                        audioEffectsManager.onPlaybackStateChanged(player.playbackState, player.audioSessionId)
                    }
                    publishAudioEffectsState()
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_SUCCESS, audioEffectsManager.appliedState.toBundle())
                    )
                }
                CMD_RESHUFFLE_KEEP_CURRENT -> {
                    val player = session.player
                    if (player is ExoPlayer && player.shuffleModeEnabled) {
                        applyFullShuffleKeepCurrent(player)
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_MOVE_SHUFFLE_ITEM -> {
                    val fromPos = args.getInt(ARG_FROM_ORDER_POS, -1)
                    val toPos = args.getInt(ARG_TO_ORDER_POS, -1)
                    val player = session.player
                    if (player is ExoPlayer && player.shuffleModeEnabled) {
                        moveInShuffleOrder(player, fromPos, toPos)
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_SET_CROSSFADE_CONFIG -> {
                    val enabled = args.getBoolean(ARG_CROSSFADE_ENABLED, false)
                    val seconds = args.getInt(ARG_CROSSFADE_SECONDS, 6)
                    crossfadeEngine?.setConfig(enabled = enabled, seconds = seconds)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_SET_PRELOAD_CONFIG -> {
                    val enabled = args.getBoolean(ARG_PRELOAD_ENABLED, true)
                    onlinePreloadManager?.setEnabled(enabled)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_CROSSFADE_SKIP_NEXT -> {
                    val player = session.player
                    val handled = if (player is ExoPlayer && crossfadeEngine != null) {
                        crossfadeEngine?.triggerManualCrossfadeNext() == true
                    } else {
                        false
                    }
                    if (!handled && player.hasNextMediaItem()) {
                        player.seekToNextMediaItem()
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CMD_CROSSFADE_JUMP_TO_INDEX -> {
                    val targetIdx = args.getInt(ARG_TARGET_INDEX, C.INDEX_UNSET)
                    val player = session.player
                    if (targetIdx in 0 until player.mediaItemCount) {
                        val handled = if (player is ExoPlayer && crossfadeEngine != null) {
                            crossfadeEngine?.triggerManualCrossfadeTo(targetIdx) == true
                        } else {
                            false
                        }
                        if (!handled) {
                            player.seekTo(targetIdx, 0L)
                            player.prepare()
                            player.play()
                        }
                    }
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
        const val ARG_BASS_STRENGTH = "bass_boost_strength"
        const val ARG_DSP_PRESET_KEY = "dsp_preset_key"
        const val ARG_DSP_ENHANCER_ENABLED = "dsp_enhancer_enabled"
        const val ARG_CUSTOM_BAND_GAINS_DB = "custom_band_gains_db"
        const val CMD_SET_CROSSFADE_CONFIG = "com.example.vixy.CMD_SET_CROSSFADE_CONFIG"
        const val ARG_CROSSFADE_ENABLED = "crossfade_enabled"
        const val ARG_CROSSFADE_SECONDS = "crossfade_seconds"
        const val CMD_SET_PRELOAD_CONFIG = "com.example.vixy.CMD_SET_PRELOAD_CONFIG"
        const val ARG_PRELOAD_ENABLED = "preload_online_enabled"
        const val CMD_CROSSFADE_SKIP_NEXT = "com.example.vixy.CMD_CROSSFADE_SKIP_NEXT"
        const val CMD_CROSSFADE_JUMP_TO_INDEX = "com.example.vixy.CMD_CROSSFADE_JUMP_TO_INDEX"
        const val ARG_TARGET_INDEX = "target_index"
        const val CMD_RESHUFFLE_KEEP_CURRENT = "com.example.vixy.CMD_RESHUFFLE_KEEP_CURRENT"
        const val CMD_MOVE_SHUFFLE_ITEM = "com.example.vixy.CMD_MOVE_SHUFFLE_ITEM"
        const val ARG_FROM_ORDER_POS = "from_order_pos"
        const val ARG_TO_ORDER_POS = "to_order_pos"
    }
}
