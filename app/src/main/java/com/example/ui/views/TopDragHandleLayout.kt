package com.example.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * Top header container for the Full Player overlay.
 * Only downward drags initiated inside this top zone collapse the player,
 * keeping lower controls, seek bar, and artwork completely free from accidental swipe dismissal.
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

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var startRawY = 0f
    private var startRawX = 0f
    private var isDragging = false
    private var velocityTracker: VelocityTracker? = null
    private var listener: OnPullDownListener? = null

    fun setOnPullDownListener(pullListener: OnPullDownListener) {
        listener = pullListener
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                startRawX = ev.rawX
                startRawY = ev.rawY
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply {
                    addMovement(ev)
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return false
                velocityTracker?.addMovement(ev)
                val dy = currentRawY(ev, pointerIndex) - startRawY
                val dx = abs(currentRawX(ev, pointerIndex) - startRawX)
                if (dy > touchSlop * 0.75f && dy > dx * 1.1f) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                handlePointerUp(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                resetGesture()
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                startRawX = event.rawX
                startRawY = event.rawY
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply {
                    addMovement(event)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return true
                velocityTracker?.addMovement(event)
                val rawDy = currentRawY(event, pointerIndex) - startRawY
                val absDx = abs(currentRawX(event, pointerIndex) - startRawX)
                if (!isDragging && rawDy > touchSlop * 0.75f && rawDy > absDx * 1.1f) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isDragging) {
                    listener?.onPullProgress(rawDy.coerceAtLeast(0f))
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                handlePointerUp(event)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pointerIndex = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.yVelocity ?: 0f
                val dy = (currentRawY(event, pointerIndex) - startRawY).coerceAtLeast(0f)
                val wasDragging = isDragging
                resetGesture()
                if (wasDragging) {
                    listener?.onPullReleased(dy, velocityY)
                    return true
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handlePointerUp(ev: MotionEvent) {
        val actionIndex = ev.actionIndex
        val pointerId = ev.getPointerId(actionIndex)
        if (pointerId == activePointerId) {
            val newIndex = if (actionIndex == 0) 1 else 0
            if (newIndex < ev.pointerCount) {
                activePointerId = ev.getPointerId(newIndex)
                startRawX = currentRawX(ev, newIndex)
                startRawY = currentRawY(ev, newIndex)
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

    private fun resetGesture() {
        velocityTracker?.recycle()
        velocityTracker = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isDragging = false
    }

    override fun onDetachedFromWindow() {
        resetGesture()
        super.onDetachedFromWindow()
    }
}
