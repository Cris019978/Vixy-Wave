package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Movie
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import androidx.annotation.RawRes
import androidx.appcompat.widget.AppCompatImageView

/**
 * Animated GIF player for the startup splash screen.
 * Plays the full intro animation once and notifies [onFinished] when the last frame completes.
 * Uses ImageDecoder / AnimatedImageDrawable on API 28+ and android.graphics.Movie on API 24–27.
 */
@Suppress("DEPRECATION")
class SplashGifView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private var activeResId: Int = 0
    private var animatedDrawable: Drawable? = null
    private var animationCallback: Animatable2.AnimationCallback? = null
    private var legacyMovie: Movie? = null
    private var movieStartUptimeMs: Long = 0L
    private var isPlayingLegacyMovie: Boolean = false
    private var onFinishedListener: (() -> Unit)? = null
    private var hasDispatchedFinished: Boolean = false

    fun startPlayback(@RawRes rawResId: Int, onFinished: (() -> Unit)? = null) {
        if (rawResId == 0) {
            onFinished?.invoke()
            return
        }
        stopPlayback()
        activeResId = rawResId
        onFinishedListener = onFinished
        hasDispatchedFinished = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val result = runCatching {
                val source = android.graphics.ImageDecoder.createSource(resources, rawResId)
                val decoded = android.graphics.ImageDecoder.decodeDrawable(source)
                animatedDrawable = decoded
                setImageDrawable(decoded)
                if (decoded is AnimatedImageDrawable) {
                    decoded.repeatCount = 0
                    val callback = object : Animatable2.AnimationCallback() {
                        override fun onAnimationEnd(drawable: Drawable?) {
                            dispatchFinishedOnce()
                        }
                    }
                    animationCallback = callback
                    decoded.registerAnimationCallback(callback)
                    decoded.start()
                } else {
                    dispatchFinishedOnce()
                }
            }
            if (result.isFailure) {
                dispatchFinishedOnce()
            }
        } else {
            val result = runCatching {
                setLayerType(LAYER_TYPE_SOFTWARE, null)
                resources.openRawResource(rawResId).use { input ->
                    legacyMovie = Movie.decodeStream(input)
                }
                if (legacyMovie != null) {
                    movieStartUptimeMs = SystemClock.uptimeMillis()
                    isPlayingLegacyMovie = true
                    postInvalidateOnAnimation()
                } else {
                    dispatchFinishedOnce()
                }
            }
            if (result.isFailure) {
                dispatchFinishedOnce()
            }
        }
    }

    fun stopPlayback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val currentAnimated = animatedDrawable as? AnimatedImageDrawable
            animationCallback?.let { cb ->
                currentAnimated?.unregisterAnimationCallback(cb)
            }
            currentAnimated?.stop()
        }
        animationCallback = null
        animatedDrawable = null
        setImageDrawable(null)
        legacyMovie = null
        isPlayingLegacyMovie = false
        movieStartUptimeMs = 0L
        activeResId = 0
        onFinishedListener = null
    }

    private fun dispatchFinishedOnce() {
        if (hasDispatchedFinished) return
        hasDispatchedFinished = true
        val callback = onFinishedListener
        onFinishedListener = null
        callback?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            val movie = legacyMovie
            if (movie != null) {
                val mw = movie.width().toFloat()
                val mh = movie.height().toFloat()
                val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
                val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
                if (mw > 0f && mh > 0f) {
                    val duration = movie.duration().takeIf { it > 0 } ?: 5330
                    val now = SystemClock.uptimeMillis()
                    if (movieStartUptimeMs == 0L) {
                        movieStartUptimeMs = now
                    }
                    val elapsed = now - movieStartUptimeMs
                    val finished = elapsed >= duration
                    val frameTime = elapsed.coerceIn(0L, duration.toLong()).toInt()
                    movie.setTime(frameTime)

                    val scale = minOf(availW / mw, availH / mh)
                    val dx = paddingLeft + (availW - mw * scale) * 0.5f
                    val dy = paddingTop + (availH - mh * scale) * 0.5f
                    val saveCount = canvas.save()
                    canvas.translate(dx, dy)
                    canvas.scale(scale, scale)
                    movie.draw(canvas, 0f, 0f)
                    canvas.restoreToCount(saveCount)

                    if (isPlayingLegacyMovie) {
                        if (finished) {
                            isPlayingLegacyMovie = false
                            post { dispatchFinishedOnce() }
                        } else {
                            postInvalidateOnAnimation()
                        }
                    }
                    return
                }
            }
        }
        super.onDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        stopPlayback()
        super.onDetachedFromWindow()
    }
}
