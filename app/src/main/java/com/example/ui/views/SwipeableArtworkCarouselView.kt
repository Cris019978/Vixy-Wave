package com.example.ui.views

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import coil.load
import com.example.R
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel
import kotlin.math.abs
import kotlin.math.max

/**
 * Live horizontal peeking artwork carousel for Vixy's Full Player skins (Video 2 behavior).
 * Shows previous and next album covers peeking smoothly beside the active cover while
 * dragging horizontally 1:1 with the user's finger, snapping with spring physics and
 * triggering [onSwipeTrackListener] cleanly.
 */
class SwipeableArtworkCarouselView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var onSwipeTrackListener: ((toNext: Boolean) -> Unit)? = null
    var onDoubleTapListener: (() -> Unit)? = null
    var reduceAnimations: Boolean = false
    var isSwipeEnabled: Boolean = true
    var allowPreviousSwipe: Boolean = true

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocityPx = 560f * density
    private val gapPx = 16f * density
    private val fluidInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val springBackInterpolator = OvershootInterpolator(0.75f)

    private var cornerRadiusPx = 18f * density

    private val prevCard: FrameLayout
    private val currentCard: FrameLayout
    private val nextCard: FrameLayout

    private val ivPrev: ShapeableImageView
    private val ivCurrent: ShapeableImageView
    private val ivNext: ShapeableImageView

    private var prevKey: String? = null
    private var currentKey: String? = null
    private var nextKey: String? = null
    private var prevUri: Uri? = null
    private var currentUri: Uri? = null
    private var nextUri: Uri? = null

    private var hasPrevious = false
    private var hasNext = false

    private var dragOffsetPx = 0f
    private var downX = 0f
    private var downY = 0f
    private var startOffsetOnDown = 0f
    private var isHorizontalDragging = false
    private var gestureAbortedForVertical = false
    private var velocityTracker: VelocityTracker? = null
    private var settleAnimator: ValueAnimator? = null
    private var isCommittingTransition = false

    private val doubleTapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isHorizontalDragging && !isCommittingTransition) {
                    onDoubleTapListener?.invoke()
                    return true
                }
                return false
            }
        }
    )

    init {
        clipChildren = false
        clipToPadding = false

        val prevPair = buildArtworkCard()
        prevCard = prevPair.first
        ivPrev = prevPair.second
        prevCard.visibility = View.INVISIBLE

        val nextPair = buildArtworkCard()
        nextCard = nextPair.first
        ivNext = nextPair.second
        nextCard.visibility = View.INVISIBLE

        val curPair = buildArtworkCard()
        currentCard = curPair.first
        ivCurrent = curPair.second

        addView(prevCard)
        addView(nextCard)
        addView(currentCard)
    }

    private fun buildArtworkCard(): Pair<FrameLayout, ShapeableImageView> {
        val container = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(0xFF171A19.toInt())
                setStroke(max(1, (1f * density).toInt()), 0x22FFFFFF)
            }
            elevation = 10f * density
            clipToOutline = true
        }
        val shapeModel = ShapeAppearanceModel.builder()
            .setAllCornerSizes(cornerRadiusPx)
            .build()
        val image = ShapeableImageView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            shapeAppearanceModel = shapeModel
            contentDescription = context.getString(R.string.cd_album_art)
            setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
        container.addView(image)
        return container to image
    }

    fun setCornerRadiusDp(radiusDp: Float) {
        cornerRadiusPx = radiusDp * density
        val shapeModel = ShapeAppearanceModel.builder()
            .setAllCornerSizes(cornerRadiusPx)
            .build()
        listOf(prevCard to ivPrev, currentCard to ivCurrent, nextCard to ivNext).forEach { (card, iv) ->
            card.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(0xFF171A19.toInt())
                setStroke(max(1, (1f * density).toInt()), 0x22FFFFFF)
            }
            iv.shapeAppearanceModel = shapeModel
        }
    }

    fun bindTracks(
        previousArtworkUri: Uri?,
        previousKey: String?,
        currentArtworkUri: Uri?,
        currentKey: String?,
        nextArtworkUri: Uri?,
        nextKey: String?,
        hasPrevious: Boolean,
        hasNext: Boolean
    ) {
        this.hasPrevious = hasPrevious
        this.hasNext = hasNext

        val resolvedCurrentKey = currentKey ?: "__empty_current__"
        if (this.currentKey != resolvedCurrentKey) {
            this.currentKey = resolvedCurrentKey
            this.currentUri = currentArtworkUri
            loadInto(ivCurrent, currentArtworkUri, crossfade = !isCommittingTransition && !reduceAnimations)
        }

        val resolvedPrevKey = if (hasPrevious) (previousKey ?: "__prev_placeholder__") else "__none_prev__"
        if (this.prevKey != resolvedPrevKey) {
            this.prevKey = resolvedPrevKey
            this.prevUri = if (hasPrevious) previousArtworkUri else null
            if (hasPrevious) {
                loadInto(ivPrev, previousArtworkUri, crossfade = false)
            } else {
                ivPrev.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
        }

        val resolvedNextKey = if (hasNext) (nextKey ?: "__next_placeholder__") else "__none_next__"
        if (this.nextKey != resolvedNextKey) {
            this.nextKey = resolvedNextKey
            this.nextUri = if (hasNext) nextArtworkUri else null
            if (hasNext) {
                loadInto(ivNext, nextArtworkUri, crossfade = false)
            } else {
                ivNext.setImageResource(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
        }
    }

    private fun loadInto(target: ShapeableImageView, uri: Uri?, crossfade: Boolean) {
        target.load(uri) {
            if (crossfade) {
                crossfade(220)
            } else {
                crossfade(false)
            }
            placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
            error(R.drawable.artwork_vixy_placeholder_1796229770135)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applyOffsetTransforms(dragOffsetPx)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isSwipeEnabled || isCommittingTransition) {
            return super.onInterceptTouchEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                startOffsetOnDown = dragOffsetPx
                isHorizontalDragging = false
                gestureAbortedForVertical = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                if (gestureAbortedForVertical) return false
                velocityTracker?.addMovement(ev)
                val dx = abs(ev.rawX - downX)
                val dy = abs(ev.rawY - downY)
                if (dy > touchSlop * 1.4f && dy > dx * 1.35f) {
                    gestureAbortedForVertical = true
                    return false
                }
                if (dx > touchSlop && dx > dy * 1.15f) {
                    settleAnimator?.cancel()
                    isHorizontalDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isHorizontalDragging = false
                gestureAbortedForVertical = false
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isCommittingTransition) {
            doubleTapDetector.onTouchEvent(event)
        }
        if (!isSwipeEnabled || isCommittingTransition) {
            return false
        }
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = evX(event)
                downY = evY(event)
                startOffsetOnDown = dragOffsetPx
                isHorizontalDragging = false
                gestureAbortedForVertical = false
                settleAnimator?.cancel()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (gestureAbortedForVertical) return false
                val rawDx = evX(event) - downX
                val rawDy = evY(event) - downY
                if (!isHorizontalDragging && abs(rawDy) > touchSlop * 1.4f && abs(rawDy) > abs(rawDx) * 1.35f) {
                    gestureAbortedForVertical = true
                    return false
                }
                if (!isHorizontalDragging && abs(rawDx) > touchSlop && abs(rawDx) > abs(rawDy) * 1.15f) {
                    isHorizontalDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isHorizontalDragging) {
                    val candidate = startOffsetOnDown + rawDx
                    val canSwipePrev = hasPrevious && allowPreviousSwipe
                    val damped = when {
                        candidate > 0f && !canSwipePrev -> candidate * 0.28f
                        candidate < 0f && !hasNext -> candidate * 0.28f
                        else -> candidate
                    }
                    applyOffsetTransforms(damped)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (isHorizontalDragging) {
                    val totalDx = evX(event) - downX
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    recycleVelocityTracker()
                    isHorizontalDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)

                    val containerWidth = width.coerceAtLeast(1).toFloat()
                    val threshold = containerWidth * 0.22f
                    val canSwipePrev = hasPrevious && allowPreviousSwipe
                    val commitNext = hasNext && (dragOffsetPx <= -threshold || (vx <= -minFlingVelocityPx && totalDx < -touchSlop))
                    val commitPrev = canSwipePrev && (dragOffsetPx >= threshold || (vx >= minFlingVelocityPx && totalDx > touchSlop))

                    when {
                        commitNext -> commitSwipeTransition(toNext = true)
                        commitPrev -> commitSwipeTransition(toNext = false)
                        else -> springBackToCenter()
                    }
                    return true
                }
                recycleVelocityTracker()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                recycleVelocityTracker()
                if (isHorizontalDragging) {
                    isHorizontalDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    springBackToCenter()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun evX(ev: MotionEvent): Float = ev.rawX
    private fun evY(ev: MotionEvent): Float = ev.rawY

    private fun commitSwipeTransition(toNext: Boolean) {
        val cardStep = (width.takeIf { it > 0 }?.toFloat() ?: (300f * density)) + gapPx
        val targetOffset = if (toNext) -cardStep else cardStep

        if (reduceAnimations) {
            promoteCommittedArtwork(toNext)
            applyOffsetTransforms(0f)
            onSwipeTrackListener?.invoke(toNext)
            return
        }

        isCommittingTransition = true
        settleAnimator?.cancel()
        val start = dragOffsetPx
        settleAnimator = ValueAnimator.ofFloat(start, targetOffset).apply {
            duration = 230L
            interpolator = fluidInterpolator
            addUpdateListener { anim ->
                applyOffsetTransforms(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    isCommittingTransition = false
                    promoteCommittedArtwork(toNext)
                    applyOffsetTransforms(0f)
                    onSwipeTrackListener?.invoke(toNext)
                }

                override fun onAnimationCancel(animation: Animator) {
                    isCommittingTransition = false
                }
            })
            start()
        }
    }

    private fun promoteCommittedArtwork(toNext: Boolean) {
        val targetUri = if (toNext) nextUri else prevUri
        val targetKey = if (toNext) nextKey else prevKey
        if (targetKey != null && !targetKey.startsWith("__none")) {
            currentKey = targetKey
            currentUri = targetUri
            loadInto(ivCurrent, targetUri, crossfade = false)
        }
    }

    private fun springBackToCenter() {
        val start = dragOffsetPx
        if (abs(start) < 0.5f || reduceAnimations) {
            applyOffsetTransforms(0f)
            return
        }
        settleAnimator?.cancel()
        settleAnimator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = 250L
            interpolator = springBackInterpolator
            addUpdateListener { anim ->
                applyOffsetTransforms(anim.animatedValue as Float)
            }
            start()
        }
    }

    private fun applyOffsetTransforms(offsetPx: Float) {
        dragOffsetPx = offsetPx
        val w = width.coerceAtLeast(1).toFloat()
        val step = w + gapPx
        val fraction = (abs(offsetPx) / step).coerceIn(0f, 1f)

        currentCard.translationX = offsetPx
        val curScale = 1f - 0.03f * fraction
        currentCard.scaleX = curScale
        currentCard.scaleY = curScale

        if (offsetPx > 1f && hasPrevious && allowPreviousSwipe) {
            prevCard.visibility = View.VISIBLE
            prevCard.translationX = offsetPx - step
            val prevScale = 0.96f + 0.04f * fraction
            prevCard.scaleX = prevScale
            prevCard.scaleY = prevScale
        } else {
            prevCard.visibility = View.INVISIBLE
        }

        if (offsetPx < -1f && hasNext) {
            nextCard.visibility = View.VISIBLE
            nextCard.translationX = offsetPx + step
            val nextScale = 0.96f + 0.04f * fraction
            nextCard.scaleX = nextScale
            nextCard.scaleY = nextScale
        } else {
            nextCard.visibility = View.INVISIBLE
        }
    }

    override fun onDetachedFromWindow() {
        settleAnimator?.cancel()
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
