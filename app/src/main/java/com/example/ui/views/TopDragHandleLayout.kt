package com.example.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.abs

data class PullDownConfig(
    val touchSlopMultiplier: Float = 0.75f,
    val verticalBiasRatio: Float = 1.1f
)

object PullDownGestureLogic {
    fun shouldStartPull(
        dy: Float,
        absDx: Float,
        touchSlopPx: Int,
        config: PullDownConfig
    ): Boolean {
        return dy > touchSlopPx * config.touchSlopMultiplier &&
            dy > absDx * config.verticalBiasRatio
    }

    fun shouldAbandonPullCandidate(
        dy: Float,
        absDx: Float,
        touchSlopPx: Int
    ): Boolean {
        val cancelSlop = touchSlopPx * 1.15f
        return dy < -cancelSlop || (absDx > cancelSlop && absDx > abs(dy) * 1.15f)
    }

    fun isInsideUpperZone(
        localY: Float,
        containerHeightPx: Int,
        maxFraction: Float = 0.70f,
        explicitMaxYPx: Float? = null
    ): Boolean {
        if (containerHeightPx <= 0 && (explicitMaxYPx == null || explicitMaxYPx <= 0f)) return false
        val limit = explicitMaxYPx?.takeIf { it > 0f } ?: (containerHeightPx * maxFraction)
        return localY in 0f..limit
    }

    fun shouldCommitCollapse(
        offsetY: Float,
        velocityY: Float,
        containerHeightPx: Float,
        thresholdDp: Float,
        maxFraction: Float,
        velocityThreshold: Float,
        minVelocityDistanceDp: Float,
        density: Float
    ): Boolean {
        val thresholdPx = (thresholdDp * density).coerceAtMost(containerHeightPx * maxFraction)
        val minVelocityDistancePx = minVelocityDistanceDp * density
        return offsetY > thresholdPx ||
            (velocityY > velocityThreshold && offsetY >= minVelocityDistancePx)
    }
}

internal class PullDownTouchController(
    private val host: ViewGroup,
    var config: PullDownConfig = PullDownConfig()
) {
    private val touchSlop = ViewConfiguration.get(host.context).scaledTouchSlop
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var startRawX = 0f
    private var startRawY = 0f
    private var dragOriginRawY = 0f
    private var eligibleForPull = false
    var isDragging: Boolean = false
        private set

    val isActivelyDragging: Boolean get() = isDragging

    private var velocityTracker: VelocityTracker? = null

    var listener: TopDragHandleLayout.OnPullDownListener? = null
    var canStartPull: ((localX: Float, localY: Float) -> Boolean)? = null

    fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                startRawX = ev.rawX
                startRawY = ev.rawY
                dragOriginRawY = ev.rawY
                isDragging = false
                eligibleForPull = canStartPull?.invoke(ev.x, ev.y) ?: true
                velocityTracker?.recycle()
                velocityTracker = if (eligibleForPull) {
                    VelocityTracker.obtain().apply { addMovement(ev) }
                } else {
                    null
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!eligibleForPull) return false
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return false
                velocityTracker?.addMovement(ev)
                val rawY = currentRawY(ev, pointerIndex)
                val rawX = currentRawX(ev, pointerIndex)
                val dy = rawY - startRawY
                val absDx = abs(rawX - startRawX)
                if (PullDownGestureLogic.shouldAbandonPullCandidate(dy, absDx, touchSlop)) {
                    eligibleForPull = false
                    return false
                }
                if (PullDownGestureLogic.shouldStartPull(dy, absDx, touchSlop, config)) {
                    isDragging = true
                    dragOriginRawY = rawY
                    host.parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> handlePointerUp(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resetGesture()
        }
        return false
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                eligibleForPull = canStartPull?.invoke(event.x, event.y) ?: true
                if (!eligibleForPull) return false
                activePointerId = event.getPointerId(0)
                startRawX = event.rawX
                startRawY = event.rawY
                dragOriginRawY = event.rawY
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!eligibleForPull && !isDragging) return false
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return isDragging
                velocityTracker?.addMovement(event)
                val rawY = currentRawY(event, pointerIndex)
                val rawX = currentRawX(event, pointerIndex)
                val rawDy = rawY - startRawY
                val absDx = abs(rawX - startRawX)
                if (!isDragging) {
                    if (PullDownGestureLogic.shouldAbandonPullCandidate(rawDy, absDx, touchSlop)) {
                        eligibleForPull = false
                        return false
                    }
                    if (PullDownGestureLogic.shouldStartPull(rawDy, absDx, touchSlop, config)) {
                        isDragging = true
                        dragOriginRawY = rawY
                        host.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (isDragging) {
                    listener?.onPullProgress((rawY - dragOriginRawY).coerceAtLeast(0f))
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                handlePointerUp(event)
                return isDragging || eligibleForPull
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pointerIndex = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.yVelocity ?: 0f
                val offsetY = if (isDragging) {
                    (currentRawY(event, pointerIndex) - dragOriginRawY).coerceAtLeast(0f)
                } else {
                    0f
                }
                val wasDragging = isDragging
                resetGesture()
                if (wasDragging) {
                    listener?.onPullReleased(offsetY, velocityY)
                    return true
                }
                return false
            }
        }
        return false
    }

    fun resetGesture() {
        velocityTracker?.recycle()
        velocityTracker = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isDragging = false
        eligibleForPull = false
    }

    private fun handlePointerUp(ev: MotionEvent) {
        val actionIndex = ev.actionIndex
        val pointerId = ev.getPointerId(actionIndex)
        if (pointerId == activePointerId) {
            val newIndex = if (actionIndex == 0) 1 else 0
            if (newIndex < ev.pointerCount) {
                activePointerId = ev.getPointerId(newIndex)
                val newX = currentRawX(ev, newIndex)
                val newY = currentRawY(ev, newIndex)
                val delta = newY - dragOriginRawY
                startRawX = newX
                startRawY = newY
                if (isDragging) {
                    dragOriginRawY = newY - delta.coerceAtLeast(0f)
                }
            } else {
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    private fun currentRawX(ev: MotionEvent, pointerIndex: Int): Float {
        return ev.getX(pointerIndex) + (ev.rawX - ev.x)
    }

    private fun currentRawY(ev: MotionEvent, pointerIndex: Int): Float {
        return ev.getY(pointerIndex) + (ev.rawY - ev.y)
    }
}

data class SwipeUpConfig(
    val touchSlopMultiplier: Float = 2.0f,
    val verticalBiasRatio: Float = 1.6f
)

object SwipeUpGestureLogic {
    fun shouldStartSwipeUp(
        dy: Float,
        absDx: Float,
        touchSlopPx: Int,
        config: SwipeUpConfig = SwipeUpConfig()
    ): Boolean {
        val upwardTravel = -dy
        return upwardTravel > touchSlopPx * config.touchSlopMultiplier &&
            upwardTravel > absDx * config.verticalBiasRatio
    }

    fun shouldAbandonSwipeUpCandidate(
        dy: Float,
        absDx: Float,
        touchSlopPx: Int
    ): Boolean {
        val cancelSlop = touchSlopPx * 1.15f
        return dy > cancelSlop || (absDx > cancelSlop && absDx > abs(dy) * 1.15f)
    }

    fun shouldCommitSwipeUp(
        upwardDistancePx: Float,
        velocityY: Float,
        thresholdDp: Float = 56f,
        flingVelocityThreshold: Float = 850f,
        minFlingDistanceDp: Float = 24f,
        density: Float
    ): Boolean {
        val upwardVelocity = -velocityY
        return upwardDistancePx >= thresholdDp * density ||
            (upwardVelocity >= flingVelocityThreshold && upwardDistancePx >= minFlingDistanceDp * density)
    }
}

class SwipeUpTouchController(
    private val host: ViewGroup,
    var config: SwipeUpConfig = SwipeUpConfig()
) {
    private val touchSlop = ViewConfiguration.get(host.context).scaledTouchSlop
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var startRawX = 0f
    private var startRawY = 0f
    private var dragOriginRawY = 0f
    private var eligibleForSwipeUp = false
    private var isDragging = false
    private var velocityTracker: VelocityTracker? = null

    val isActivelyDragging: Boolean get() = isDragging

    var listener: OnSwipeUpListener? = null
    var canStartSwipeUp: ((localX: Float, localY: Float) -> Boolean)? = null

    interface OnSwipeUpListener {
        fun onSwipeUpProgress(upwardOffsetY: Float)
        fun onSwipeUpReleased(upwardOffsetY: Float, velocityY: Float)
    }

    fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (listener == null) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                startRawX = ev.rawX
                startRawY = ev.rawY
                dragOriginRawY = ev.rawY
                isDragging = false
                eligibleForSwipeUp = canStartSwipeUp?.invoke(ev.x, ev.y) ?: true
                velocityTracker?.recycle()
                velocityTracker = if (eligibleForSwipeUp) {
                    VelocityTracker.obtain().apply { addMovement(ev) }
                } else {
                    null
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!eligibleForSwipeUp) return false
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return false
                velocityTracker?.addMovement(ev)
                val rawY = currentRawY(ev, pointerIndex)
                val rawX = currentRawX(ev, pointerIndex)
                val dy = rawY - startRawY
                val absDx = abs(rawX - startRawX)
                if (SwipeUpGestureLogic.shouldAbandonSwipeUpCandidate(dy, absDx, touchSlop)) {
                    eligibleForSwipeUp = false
                    return false
                }
                if (SwipeUpGestureLogic.shouldStartSwipeUp(dy, absDx, touchSlop, config)) {
                    isDragging = true
                    dragOriginRawY = rawY
                    host.parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> handlePointerUp(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resetGesture()
        }
        return false
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (listener == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                eligibleForSwipeUp = canStartSwipeUp?.invoke(event.x, event.y) ?: true
                if (!eligibleForSwipeUp) return false
                activePointerId = event.getPointerId(0)
                startRawX = event.rawX
                startRawY = event.rawY
                dragOriginRawY = event.rawY
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!eligibleForSwipeUp && !isDragging) return false
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return isDragging
                velocityTracker?.addMovement(event)
                val rawY = currentRawY(event, pointerIndex)
                val rawX = currentRawX(event, pointerIndex)
                val rawDy = rawY - startRawY
                val absDx = abs(rawX - startRawX)
                if (!isDragging) {
                    if (SwipeUpGestureLogic.shouldAbandonSwipeUpCandidate(rawDy, absDx, touchSlop)) {
                        eligibleForSwipeUp = false
                        return false
                    }
                    if (SwipeUpGestureLogic.shouldStartSwipeUp(rawDy, absDx, touchSlop, config)) {
                        isDragging = true
                        dragOriginRawY = rawY
                        host.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (isDragging) {
                    listener?.onSwipeUpProgress((dragOriginRawY - rawY).coerceAtLeast(0f))
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                handlePointerUp(event)
                return isDragging || eligibleForSwipeUp
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pointerIndex = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.yVelocity ?: 0f
                val upwardOffsetY = if (isDragging) {
                    (dragOriginRawY - currentRawY(event, pointerIndex)).coerceAtLeast(0f)
                } else {
                    0f
                }
                val wasDragging = isDragging
                resetGesture()
                if (wasDragging) {
                    listener?.onSwipeUpReleased(upwardOffsetY, velocityY)
                    return true
                }
                return false
            }
        }
        return false
    }

    fun resetGesture() {
        velocityTracker?.recycle()
        velocityTracker = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isDragging = false
        eligibleForSwipeUp = false
    }

    private fun handlePointerUp(ev: MotionEvent) {
        val actionIndex = ev.actionIndex
        val pointerId = ev.getPointerId(actionIndex)
        if (pointerId == activePointerId) {
            val newIndex = if (actionIndex == 0) 1 else 0
            if (newIndex < ev.pointerCount) {
                activePointerId = ev.getPointerId(newIndex)
                val newX = currentRawX(ev, newIndex)
                val newY = currentRawY(ev, newIndex)
                val delta = dragOriginRawY - newY
                startRawX = newX
                startRawY = newY
                if (isDragging) {
                    dragOriginRawY = newY + delta.coerceAtLeast(0f)
                }
            } else {
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    private fun currentRawX(ev: MotionEvent, pointerIndex: Int): Float {
        return ev.getX(pointerIndex) + (ev.rawX - ev.x)
    }

    private fun currentRawY(ev: MotionEvent, pointerIndex: Int): Float {
        return ev.getY(pointerIndex) + (ev.rawY - ev.y)
    }
}

/**
 * Top header container for the Full Player overlay.
 * Only downward drags initiated inside allowed top zones collapse the player,
 * keeping lower controls, seek bar, and overlays free from accidental swipe dismissal.
 */
class TopDragHandleLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface OnPullDownListener {
        fun onPullProgress(offsetY: Float)
        fun onPullReleased(offsetY: Float, velocityY: Float)
    }

    private val controller = PullDownTouchController(this)
    private val tempRect = Rect()

    fun setOnPullDownListener(pullListener: OnPullDownListener) {
        controller.listener = pullListener
    }

    fun setPullDownConfig(config: PullDownConfig) {
        controller.config = config
    }

    fun setCanStartPullPredicate(predicate: ((localX: Float, localY: Float) -> Boolean)?) {
        controller.canStartPull = predicate
    }

    fun isTouchInsideDescendant(child: View, localX: Float, localY: Float, extraPaddingPx: Int = 0): Boolean {
        if (!child.isShown) return false
        child.getDrawingRect(tempRect)
        offsetDescendantRectToMyCoords(child, tempRect)
        tempRect.inset(-extraPaddingPx, -extraPaddingPx)
        return tempRect.contains(localX.toInt(), localY.toInt())
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return controller.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        return controller.onTouchEvent(event) || super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        controller.resetGesture()
        super.onDetachedFromWindow()
    }
}
