package com.example.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout

/**
 * ConstraintLayout stage supporting intentional, non-conflicting downward pull-to-collapse
 * and upward swipe-for-info gestures (mutually exclusive and guarded against scrollbars/seekbars).
 */
class PullDownConstraintLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    private val pullController = PullDownTouchController(this)
    private val swipeUpController = SwipeUpTouchController(this)
    private val tempRect = Rect()

    fun setOnPullDownListener(pullListener: TopDragHandleLayout.OnPullDownListener) {
        pullController.listener = pullListener
    }

    fun setPullDownConfig(config: PullDownConfig) {
        pullController.config = config
    }

    fun setCanStartPullPredicate(predicate: ((localX: Float, localY: Float) -> Boolean)?) {
        pullController.canStartPull = predicate
    }

    fun setOnSwipeUpListener(swipeListener: SwipeUpTouchController.OnSwipeUpListener) {
        swipeUpController.listener = swipeListener
    }

    fun setSwipeUpConfig(config: SwipeUpConfig) {
        swipeUpController.config = config
    }

    fun setCanStartSwipeUpPredicate(predicate: ((localX: Float, localY: Float) -> Boolean)?) {
        swipeUpController.canStartSwipeUp = predicate
    }

    fun isTouchInsideDescendant(child: View, localX: Float, localY: Float, extraPaddingPx: Int = 0): Boolean {
        if (!child.isShown) return false
        child.getDrawingRect(tempRect)
        offsetDescendantRectToMyCoords(child, tempRect)
        tempRect.inset(-extraPaddingPx, -extraPaddingPx)
        return tempRect.contains(localX.toInt(), localY.toInt())
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val pullIntercept = pullController.onInterceptTouchEvent(ev)
        if (pullIntercept) {
            swipeUpController.resetGesture()
            return true
        }
        val swipeIntercept = swipeUpController.onInterceptTouchEvent(ev)
        if (swipeIntercept) {
            pullController.resetGesture()
            return true
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pullController.isActivelyDragging) {
            return pullController.onTouchEvent(event)
        }
        if (swipeUpController.isActivelyDragging) {
            return swipeUpController.onTouchEvent(event)
        }
        val pullHandled = pullController.onTouchEvent(event)
        if (pullController.isActivelyDragging) {
            swipeUpController.resetGesture()
            return true
        }
        val swipeHandled = swipeUpController.onTouchEvent(event)
        if (swipeUpController.isActivelyDragging) {
            pullController.resetGesture()
            return true
        }
        return pullHandled || swipeHandled || super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        pullController.resetGesture()
        swipeUpController.resetGesture()
        super.onDetachedFromWindow()
    }
}
