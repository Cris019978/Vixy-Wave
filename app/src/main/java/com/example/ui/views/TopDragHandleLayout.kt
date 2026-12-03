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
                velocityTracker?.addMovement(ev)
                val dy = ev.rawY - startRawY
                val dx = abs(ev.rawX - startRawX)
                if (dy > touchSlop && dy > dx * 1.15f) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                isDragging = false
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startRawX = event.rawX
                startRawY = event.rawY
                isDragging = true
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply {
                    addMovement(event)
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dy = (event.rawY - startRawY).coerceAtLeast(0f)
                if (!isDragging && dy > touchSlop) {
                    isDragging = true
                }
                if (isDragging) {
                    listener?.onPullProgress(dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val velocityY = velocityTracker?.yVelocity ?: 0f
                val dy = (event.rawY - startRawY).coerceAtLeast(0f)
                velocityTracker?.recycle()
                velocityTracker = null
                if (isDragging) {
                    listener?.onPullReleased(dy, velocityY)
                    isDragging = false
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}
