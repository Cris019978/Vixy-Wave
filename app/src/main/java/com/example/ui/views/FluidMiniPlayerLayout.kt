package com.example.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * Custom LinearLayout host for Vixy's Mini-Player that adds fluid horizontal
 * swipe-to-skip track gestures (left = next, right = previous) with velocity-aware
 * rubber-band damping and smooth spring return, without interfering with child
 * transport button clicks or parent vertical scrolling.
 */
class FluidMiniPlayerLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var isSwipeEnabled: Boolean = true
    var reduceAnimations: Boolean = false
    var onSwipeSkipListener: ((toNext: Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocityPx = 620f * density
    private val commitDistancePx = 56f * density
    private val fluidOutInterpolator = AccelerateInterpolator(1.35f)
    private val fluidInInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val springBackInterpolator = OvershootInterpolator(1.05f)

    private var downX = 0f
    private var downY = 0f
    private var isHorizontalDragging = false
    private var velocityTracker: VelocityTracker? = null
    private var isSkippingAnimation = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isSwipeEnabled || isSkippingAnimation) {
            return super.onInterceptTouchEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                isHorizontalDragging = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = abs(ev.rawX - downX)
                val dy = abs(ev.rawY - downY)
                if (dx > touchSlop && dx > dy * 1.15f) {
                    isHorizontalDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isHorizontalDragging = false
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isSwipeEnabled || isSkippingAnimation) {
            return super.onTouchEvent(event)
        }
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                isHorizontalDragging = false
                return super.onTouchEvent(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val rawDx = event.rawX - downX
                val rawDy = event.rawY - downY
                if (!isHorizontalDragging && abs(rawDx) > touchSlop && abs(rawDx) > abs(rawDy) * 1.15f) {
                    isHorizontalDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isPressed = false
                }
                if (isHorizontalDragging) {
                    animate().cancel()
                    val dampedDx = rawDx * 0.94f
                    val containerWidth = width.coerceAtLeast(1).toFloat()
                    val progress = (abs(dampedDx) / (containerWidth * 0.42f)).coerceIn(0f, 1f)
                    translationX = dampedDx
                    alpha = 1f - (0.24f * progress)
                    val scale = 1f - (0.025f * progress)
                    scaleX = scale
                    scaleY = scale
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (isHorizontalDragging) {
                    val totalDx = event.rawX - downX
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    recycleVelocityTracker()
                    isHorizontalDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)

                    val committed = abs(totalDx) >= commitDistancePx ||
                        (abs(vx) >= minFlingVelocityPx && abs(totalDx) > touchSlop * 2)
                    if (committed) {
                        val toNext = if (abs(totalDx) >= commitDistancePx) totalDx < 0f else vx < 0f
                        performFluidSwipeTransition(toNext)
                    } else {
                        springBackToRest()
                    }
                    return true
                }
                recycleVelocityTracker()
            }
            MotionEvent.ACTION_CANCEL -> {
                recycleVelocityTracker()
                if (isHorizontalDragging) {
                    isHorizontalDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    springBackToRest()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    /**
     * Plays a fluid edge-to-edge capsule slide transition matching Video 3 when skipping via swipe.
     */
    private fun performFluidSwipeTransition(toNext: Boolean) {
        if (reduceAnimations) {
            translationX = 0f
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            onSwipeSkipListener?.invoke(toNext)
            return
        }
        isSkippingAnimation = true
        val slideDistance = (width.takeIf { it > 0 }?.toFloat()?.times(0.32f) ?: (110f * density))
            .coerceIn(88f * density, 148f * density)
        val outTarget = if (toNext) -slideDistance else slideDistance
        val inStart = if (toNext) slideDistance * 0.85f else -slideDistance * 0.85f

        animate().cancel()
        animate()
            .translationX(outTarget)
            .alpha(0f)
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(110L)
            .setInterpolator(fluidOutInterpolator)
            .withEndAction {
                onSwipeSkipListener?.invoke(toNext)
                translationX = inStart
                alpha = 0f
                scaleX = 0.96f
                scaleY = 0.96f
                animate()
                    .translationX(0f)
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(260L)
                    .setInterpolator(fluidInInterpolator)
                    .withEndAction {
                        isSkippingAnimation = false
                    }
                    .start()
            }
            .start()
    }

    /**
     * Gentle horizontal glide when Next/Previous buttons are tapped.
     */
    fun pulseTrackChange(toNext: Boolean) {
        if (reduceAnimations || isHorizontalDragging || isSkippingAnimation) return
        val startOffset = if (toNext) 26f * density else -26f * density
        animate().cancel()
        translationX = startOffset
        alpha = 0.82f
        scaleX = 0.985f
        scaleY = 0.985f
        animate()
            .translationX(0f)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(fluidInInterpolator)
            .start()
    }

    private fun springBackToRest() {
        animate().cancel()
        if (reduceAnimations) {
            translationX = 0f
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            return
        }
        animate()
            .translationX(0f)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(260L)
            .setInterpolator(springBackInterpolator)
            .start()
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
