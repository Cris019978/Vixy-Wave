package com.example.playback

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.animation.DecelerateInterpolator

/**
 * Target playback surface controlled by [VixyAudioFocusController].
 */
interface AudioFocusTarget {
    val isPlaying: Boolean
    val playWhenReady: Boolean
    val volume: Float
    fun play()
    fun pause()
    fun setVolume(volume: Float)
}

/**
 * Platform abstraction allowing pure JVM unit testing of focus transitions and volume ducking
 * without requiring an Android emulator or background threads.
 */
interface AudioFocusPlatform {
    fun requestAudioFocus(listener: AudioManager.OnAudioFocusChangeListener): Int
    fun abandonAudioFocus(listener: AudioManager.OnAudioFocusChangeListener)
    fun animateVolume(from: Float, to: Float, durationMs: Long, onUpdate: (Float) -> Unit)
    fun cancelVolumeAnimation()
}

class AndroidAudioFocusPlatform(
    context: Context,
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
) : AudioFocusPlatform {

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val playbackAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private var activeFocusRequest: AudioFocusRequest? = null
    private var volumeAnimator: ValueAnimator? = null
    private val volumeInterpolator = DecelerateInterpolator()

    override fun requestAudioFocus(listener: AudioManager.OnAudioFocusChangeListener): Int {
        val manager = audioManager ?: return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = activeFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(playbackAudioAttributes)
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(listener, mainHandler)
                .build()
                .also { activeFocusRequest = it }
            return manager.requestAudioFocus(request)
        }
        @Suppress("DEPRECATION")
        return manager.requestAudioFocus(
            listener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN
        )
    }

    override fun abandonAudioFocus(listener: AudioManager.OnAudioFocusChangeListener) {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activeFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
            activeFocusRequest = null
            return
        }
        @Suppress("DEPRECATION")
        manager.abandonAudioFocus(listener)
    }

    override fun animateVolume(
        from: Float,
        to: Float,
        durationMs: Long,
        onUpdate: (Float) -> Unit
    ) {
        cancelVolumeAnimation()
        if (durationMs <= 0L || kotlin.math.abs(from - to) < 0.005f) {
            onUpdate(to)
            return
        }
        val runOnMain = {
            volumeAnimator = ValueAnimator.ofFloat(from, to).apply {
                duration = durationMs
                interpolator = volumeInterpolator
                addUpdateListener { anim ->
                    onUpdate((anim.animatedValue as Float).coerceIn(0f, 1f))
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (volumeAnimator === animation) {
                            volumeAnimator = null
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        if (volumeAnimator === animation) {
                            volumeAnimator = null
                        }
                    }
                })
                start()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runOnMain()
        } else {
            mainHandler.post(runOnMain)
        }
    }

    override fun cancelVolumeAnimation() {
        val anim = volumeAnimator ?: return
        volumeAnimator = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            anim.cancel()
        } else {
            mainHandler.post { anim.cancel() }
        }
    }
}

/**
 * Event-driven Audio Focus controller for Vixy : Wave.
 *
 * - Pauses cleanly on incoming calls / sustained competing playback
 *   ([AudioManager.AUDIOFOCUS_LOSS_TRANSIENT] & [AudioManager.AUDIOFOCUS_LOSS]).
 * - Smoothly attenuates ("ducks") volume on notifications or brief navigation prompts
 *   ([AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK]) and gently restores volume on
 *   [AudioManager.AUDIOFOCUS_GAIN].
 * - Zero background polling loops or heavy threads; strictly reacts to system callbacks
 *   and player lifecycle events.
 */
class VixyAudioFocusController(
    private val target: AudioFocusTarget,
    private val platform: AudioFocusPlatform
) : AudioManager.OnAudioFocusChangeListener {

    var hasAudioFocus: Boolean = false
        private set

    var isDucked: Boolean = false
        private set

    var resumeOnFocusGain: Boolean = false
        private set

    private var isPausingForFocusLoss: Boolean = false

    fun onPlaybackRequested(): Boolean {
        if (hasAudioFocus) {
            if (isDucked || target.volume < FULL_VOLUME - 0.01f) {
                isDucked = false
                rampVolume(to = FULL_VOLUME, durationMs = DUCK_RESTORE_DURATION_MS)
            }
            return true
        }
        return when (platform.requestAudioFocus(this)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                hasAudioFocus = true
                resumeOnFocusGain = false
                if (isDucked || target.volume < FULL_VOLUME - 0.01f) {
                    isDucked = false
                    rampVolume(to = FULL_VOLUME, durationMs = DUCK_RESTORE_DURATION_MS)
                }
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                hasAudioFocus = false
                resumeOnFocusGain = true
                pauseFromFocusLoss()
                false
            }
            else -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                pauseFromFocusLoss()
                false
            }
        }
    }

    fun onPlaybackPausedOrEnded() {
        if (isPausingForFocusLoss) return
        resumeOnFocusGain = false
        if (isDucked) {
            isDucked = false
            platform.cancelVolumeAnimation()
            target.setVolume(FULL_VOLUME)
        }
        if (hasAudioFocus) {
            hasAudioFocus = false
            platform.abandonAudioFocus(this)
        }
    }

    override fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                val shouldRestoreVolume = isDucked || target.volume < FULL_VOLUME - 0.01f
                isDucked = false
                if (shouldRestoreVolume) {
                    rampVolume(to = FULL_VOLUME, durationMs = DUCK_RESTORE_DURATION_MS)
                }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    target.play()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                if (target.isPlaying || target.playWhenReady) {
                    resumeOnFocusGain = true
                }
                pauseFromFocusLoss()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (target.isPlaying || target.playWhenReady) {
                    isDucked = true
                    rampVolume(to = DUCK_VOLUME, durationMs = DUCK_DOWN_DURATION_MS)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                isDucked = false
                pauseFromFocusLoss()
                platform.cancelVolumeAnimation()
                target.setVolume(FULL_VOLUME)
                platform.abandonAudioFocus(this)
            }
        }
    }

    fun release() {
        platform.cancelVolumeAnimation()
        resumeOnFocusGain = false
        isDucked = false
        if (hasAudioFocus) {
            hasAudioFocus = false
            platform.abandonAudioFocus(this)
        }
        target.setVolume(FULL_VOLUME)
    }

    private fun pauseFromFocusLoss() {
        isPausingForFocusLoss = true
        try {
            if (target.isPlaying || target.playWhenReady) {
                target.pause()
            }
        } finally {
            isPausingForFocusLoss = false
        }
    }

    private fun rampVolume(to: Float, durationMs: Long) {
        val current = target.volume.coerceIn(0f, 1f)
        platform.animateVolume(
            from = current,
            to = to.coerceIn(0f, 1f),
            durationMs = durationMs
        ) { updated ->
            target.setVolume(updated)
        }
    }

    companion object {
        const val FULL_VOLUME = 1.0f
        const val DUCK_VOLUME = 0.22f
        const val DUCK_DOWN_DURATION_MS = 160L
        const val DUCK_RESTORE_DURATION_MS = 280L
    }
}
