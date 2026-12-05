package com.example.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.constraintlayout.widget.ConstraintLayout

/**
 * ConstraintLayout stage supporting intentional, non-conflicting downward pull-to-collapse
 * gestures (restricted to upper hit zones and guarded against horizontal/overlay conflicts).
 */
class PullDownConstraintLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    private val controller = PullDownTouchController(this)

    fun setOnPullDownListener(pullListener: TopDragHandleLayout.OnPullDownListener) {
        controller.listener = pullListener
    }

    fun setPullDownConfig(config: PullDownConfig) {
        controller.config = config
    }

    fun setCanStartPullPredicate(predicate: ((localX: Float, localY: Float) -> Boolean)?) {
        controller.canStartPull = predicate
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
