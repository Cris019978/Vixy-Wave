package com.example.ui.views

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import com.example.data.preferences.AmbientCustomConfig
import com.example.data.preferences.AmbientElementId
import com.example.data.preferences.AmbientRingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-stage Landscape Vinyl Deck for Ambient Mode:
 * - Left side: Active spinning grooved LP disc + center artwork + pivoting white tonearm.
 * - Right side: Next track's vinyl disc peeking smoothly on the right edge.
 * - Supports customizable disc positions/scales/visibility where Canvas touchboxes move 1:1 with each disc,
 *   configurable sensitivity, and configurable black-ring mode (seek scrub, volume, or disabled).
 */
class VinylAmbientTurntableView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onCenterDiscTap: (() -> Unit)? = null
    var onNextDiscTap: (() -> Unit)? = null
    var onSkipNext: (() -> Unit)? = null
    var onSkipPrevious: (() -> Unit)? = null
    var onSeekPreview: ((Float) -> Unit)? = null
    var onSeekProgress: ((Float) -> Unit)? = null
    var onVolumeDeltaSteps: ((Int) -> Unit)? = null
    var onScrubStateChanged: ((Boolean) -> Unit)? = null
    var onPeekDiscTappedWhileExpanded: (() -> Unit)? = null
    var onDiscSafeAreaChanged: ((leftSafePx: Int, rightSafePx: Int) -> Unit)? = null

    private enum class TouchMode {
        NONE,
        CURRENT_CENTER,
        CURRENT_BLACK_RING,
        NEXT_DISC,
        PEEK_COLLAPSE
    }

    private val density = resources.displayMetrics.density
    private val baseTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var sensitivityMultiplier = 1.0f
    private val effectiveTouchSlop get() = (baseTouchSlop * sensitivityMultiplier).coerceAtLeast(8f * density)

    private var customLeftVisible = true
    private var customLeftXNorm = 0.165f
    private var customLeftYNorm = 0.50f
    private var customLeftScale = 1.0f

    private var customRightVisible = true
    private var customRightXNorm = 0.895f
    private var customRightYNorm = 0.50f
    private var customRightScale = 1.0f

    private var ringMode: AmbientRingMode = AmbientRingMode.SEEK_SCRUB
    private var accumulatedVolumeDeg = 0f

    private var discRotationDeg = 0f
    private var tonearmEngagement = 0f // 0f = parked, 1f = playing on groove
    private var isPlaying = false
    private var progressFraction = 0f
    private var currentDurationMs = 0L
    private var lastFrameMs = 0L
    private var animRunning = false

    private var hasPreviousTrack = false
    private var hasNextTrack = false

    // Horizontal slide transition: -1f (next->current), 0f (rest), +1f (current->next / prev->current)
    private var slideOffset = 0f
    private var slideAnimator: ValueAnimator? = null

    // Lyrics expanded tuck progress: 0f (normal) -> 1f (discs tucked aside for large lyrics)
    private var lyricsExpandedProgress = 0f
    private var tuckAnimator: ValueAnimator? = null

    // Center tap feedback pulse
    private var centerTapPulse = 0f
    private var pulseAnimator: ValueAnimator? = null

    private var currentBitmap: Bitmap? = null
    private var currentShader: BitmapShader? = null
    private var nextBitmap: Bitmap? = null
    private var nextShader: BitmapShader? = null
    private var previousBitmap: Bitmap? = null
    private var previousShader: BitmapShader? = null
    private val shaderMatrix = Matrix()

    @ColorInt
    private var accentDotColor: Int = Color.WHITE
    @ColorInt
    private var trackColor: Int = 0x44FFFFFF

    private val vinylBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF17181B.toInt()
        style = Paint.Style.FILL
    }
    private val vinylRingHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x00FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val vinylSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x24FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isFilterBitmap = true
    }
    private val spindlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF121316.toInt()
        style = Paint.Style.FILL
    }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val tapOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.FILL
    }
    private val tonearmShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44000000
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 5.5f * density
    }
    private val tonearmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEBEFEF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.6f * density
    }
    private val tonearmHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F7F7.toInt()
        style = Paint.Style.FILL
    }
    private val tonearmPivotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD9DFDF.toInt()
        style = Paint.Style.FILL
    }
    private val tonearmPath = Path()
    private val headRect = RectF()

    // Cached geometry
    private var cachedLeftCx = 0f
    private var cachedRightCx = 0f
    private var cachedLeftCy = 0f
    private var cachedRightCy = 0f
    private var cachedBaseRadius = 0f
    private var cachedRightRadius = 0f
    private var lastReportedLeftSafe = -1
    private var lastReportedRightSafe = -1

    // Touch state
    private var touchMode = TouchMode.NONE
    private var downX = 0f
    private var downY = 0f
    private var isDraggingSlide = false
    private var isScrubbingVinyl = false
    private var lastRingAngleRad = 0f
    private var velocityTracker: VelocityTracker? = null

    private val animRunnable = object : Runnable {
        override fun run() {
            if (!animRunning) return
            if (!isAttachedToWindow || visibility != VISIBLE) {
                animRunning = false
                return
            }
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(4L, 64L)) / 1000f
            lastFrameMs = now

            var needsMore = false
            if (isPlaying && !isScrubbingVinyl) {
                discRotationDeg = (discRotationDeg + dt * 42f) % 360f
                tonearmEngagement = min(1f, tonearmEngagement + dt * 4.5f)
                needsMore = true
            } else if (!isPlaying) {
                tonearmEngagement = (tonearmEngagement - dt * 4.0f).coerceAtLeast(0f)
                if (tonearmEngagement > 0.005f) needsMore = true
            }

            invalidate()
            if (needsMore) {
                postOnAnimation(this)
            } else {
                animRunning = false
            }
        }
    }

    fun setArtworkBitmap(bitmap: Bitmap?) {
        currentBitmap = bitmap
        currentShader = createBitmapShader(bitmap)
        invalidate()
    }

    fun setAdjacentArtworks(previous: Bitmap?, next: Bitmap?) {
        previousBitmap = previous
        previousShader = createBitmapShader(previous)
        nextBitmap = next
        nextShader = createBitmapShader(next)
        invalidate()
    }

    fun setQueueAvailability(hasPrevious: Boolean, hasNext: Boolean) {
        if (hasPreviousTrack == hasPrevious && hasNextTrack == hasNext) return
        hasPreviousTrack = hasPrevious
        hasNextTrack = hasNext
        updateGeometryAndReportSafeArea()
        invalidate()
    }

    fun setToneColors(@ColorInt primaryFg: Int, @ColorInt secondaryTrack: Int) {
        accentDotColor = primaryFg
        trackColor = secondaryTrack
        invalidate()
    }

    fun applyCustomLayout(config: AmbientCustomConfig) {
        val leftEl = config.element(AmbientElementId.CURRENT_DISC)
        val rightEl = config.element(AmbientElementId.NEXT_DISC)
        customLeftVisible = leftEl.visible
        customLeftXNorm = leftEl.xNorm
        customLeftYNorm = leftEl.yNorm
        customLeftScale = leftEl.scale
        customRightVisible = rightEl.visible
        customRightXNorm = rightEl.xNorm
        customRightYNorm = rightEl.yNorm
        customRightScale = rightEl.scale
        sensitivityMultiplier = config.gestureSensitivity.touchSlopMultiplier
        ringMode = config.ringMode
        updateGeometryAndReportSafeArea()
        invalidate()
    }

    fun getDiscTouchboxes(): List<AmbientTouchboxOverlayView.BoxItem> {
        if (cachedBaseRadius <= 0f) return emptyList()
        val items = mutableListOf<AmbientTouchboxOverlayView.BoxItem>()
        if (customLeftVisible) {
            val r = cachedBaseRadius
            items.add(
                AmbientTouchboxOverlayView.BoxItem(
                    label = "Disco 1",
                    rect = RectF(cachedLeftCx - r, cachedLeftCy - r, cachedLeftCx + r, cachedLeftCy + r)
                )
            )
        }
        if (customRightVisible && hasNextTrack) {
            val r = cachedRightRadius
            items.add(
                AmbientTouchboxOverlayView.BoxItem(
                    label = "Disco 2",
                    rect = RectF(cachedRightCx - r, cachedRightCy - r, cachedRightCx + r, cachedRightCy + r)
                )
            )
        }
        return items
    }

    fun updatePlayback(isPlaying: Boolean, progress: Float, durationMs: Long = currentDurationMs) {
        this.isPlaying = isPlaying
        this.currentDurationMs = durationMs
        if (!isScrubbingVinyl) {
            this.progressFraction = progress.coerceIn(0f, 1f)
        }
        startOrStopLoop()
        if (!animRunning) invalidate()
    }

    fun setLyricsExpanded(expanded: Boolean, animate: Boolean = true) {
        val target = if (expanded) 1f else 0f
        if (abs(lyricsExpandedProgress - target) < 0.005f && tuckAnimator?.isRunning != true) return
        tuckAnimator?.cancel()
        if (!animate || !isAttachedToWindow) {
            lyricsExpandedProgress = target
            updateGeometryAndReportSafeArea()
            invalidate()
            return
        }
        tuckAnimator = ValueAnimator.ofFloat(lyricsExpandedProgress, target).apply {
            duration = 320L
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener { anim ->
                lyricsExpandedProgress = anim.animatedValue as Float
                updateGeometryAndReportSafeArea()
                invalidate()
            }
            start()
        }
    }

    private fun triggerCenterTapPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                centerTapPulse = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun createBitmapShader(bitmap: Bitmap?): BitmapShader? {
        return if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        } else {
            null
        }
    }

    private fun startOrStopLoop() {
        val shouldRun = isAttachedToWindow && visibility == VISIBLE &&
            (isPlaying || tonearmEngagement > 0.005f)
        if (shouldRun && !animRunning) {
            animRunning = true
            lastFrameMs = SystemClock.elapsedRealtime()
            postOnAnimation(animRunnable)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startOrStopLoop()
    }

    override fun onDetachedFromWindow() {
        animRunning = false
        removeCallbacks(animRunnable)
        slideAnimator?.cancel()
        tuckAnimator?.cancel()
        pulseAnimator?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            startOrStopLoop()
        } else {
            animRunning = false
            removeCallbacks(animRunnable)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometryAndReportSafeArea()
    }

    private fun updateGeometryAndReportSafeArea() {
        if (width <= 0 || height <= 0) return
        val availW = (width - paddingLeft - paddingRight).toFloat().coerceAtLeast(1f)
        val availH = (height - paddingTop - paddingBottom).toFloat().coerceAtLeast(1f)
        val rawBaseRadius = min(availH * 0.34f, availW * 0.165f).coerceAtLeast(44f * density)
        val baseRadius = rawBaseRadius * customLeftScale
        val rightRadius = rawBaseRadius * 0.88f * customRightScale

        val leftIsDefault = abs(customLeftXNorm - 0.165f) < 0.012f && abs(customLeftYNorm - 0.50f) < 0.012f
        val rightIsDefault = abs(customRightXNorm - 0.895f) < 0.012f && abs(customRightYNorm - 0.50f) < 0.012f

        val leftRestCx = if (leftIsDefault) {
            paddingLeft + baseRadius + 10f * density
        } else {
            paddingLeft + availW * customLeftXNorm
        }
        val rightRestCx = if (rightIsDefault) {
            width - paddingRight - rightRadius * 0.82f
        } else {
            paddingLeft + availW * customRightXNorm
        }

        val leftTuckedCx = leftRestCx - baseRadius * 1.08f
        val rightTuckedCx = rightRestCx + rightRadius * 1.08f

        cachedBaseRadius = baseRadius
        cachedRightRadius = rightRadius
        cachedLeftCy = paddingTop + availH * customLeftYNorm
        cachedRightCy = paddingTop + availH * customRightYNorm
        cachedLeftCx = lerp(leftRestCx, leftTuckedCx, lyricsExpandedProgress)
        cachedRightCx = lerp(rightRestCx, rightTuckedCx, lyricsExpandedProgress)

        val normalLeftSafe = if (customLeftVisible && leftRestCx < availW * 0.45f) {
            (leftRestCx + baseRadius + 18f * density).toInt().coerceAtLeast((24f * density).toInt())
        } else {
            (28f * density).toInt()
        }
        val expandedLeftSafe = if (customLeftVisible && leftTuckedCx < availW * 0.45f) {
            (leftTuckedCx + baseRadius + 12f * density).toInt().coerceAtLeast((18f * density).toInt())
        } else {
            (20f * density).toInt()
        }
        val leftSafe = lerp(normalLeftSafe.toFloat(), expandedLeftSafe.toFloat(), lyricsExpandedProgress).toInt()

        val normalRightEdge = if (customRightVisible && hasNextTrack && rightRestCx > availW * 0.55f) {
            (width - (rightRestCx - rightRadius - 12f * density)).toInt().coerceAtLeast((28f * density).toInt())
        } else {
            (28f * density).toInt()
        }
        val expandedRightEdge = if (customRightVisible && hasNextTrack && rightTuckedCx > availW * 0.55f) {
            (width - (rightTuckedCx - rightRadius - 8f * density)).toInt().coerceAtLeast((20f * density).toInt())
        } else {
            (24f * density).toInt()
        }
        val rightSafe = lerp(normalRightEdge.toFloat(), expandedRightEdge.toFloat(), lyricsExpandedProgress).toInt()

        if (leftSafe != lastReportedLeftSafe || rightSafe != lastReportedRightSafe) {
            lastReportedLeftSafe = leftSafe
            lastReportedRightSafe = rightSafe
            post { onDiscSafeAreaChanged?.invoke(leftSafe, rightSafe) }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || cachedBaseRadius <= 0f) return false
        val slop = effectiveTouchSlop

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                slideAnimator?.cancel()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                downX = event.x
                downY = event.y
                isDraggingSlide = false
                isScrubbingVinyl = false
                accumulatedVolumeDeg = 0f

                val distLeft = if (customLeftVisible) hypot(event.x - cachedLeftCx, event.y - cachedLeftCy) else Float.MAX_VALUE
                val distRight = if (customRightVisible) hypot(event.x - cachedRightCx, event.y - cachedRightCy) else Float.MAX_VALUE
                val labelRadius = cachedBaseRadius * 0.58f

                touchMode = when {
                    lyricsExpandedProgress > 0.65f &&
                        ((customLeftVisible && distLeft <= cachedBaseRadius + 16f * density) ||
                            (customRightVisible && hasNextTrack && distRight <= cachedRightRadius + 16f * density)) -> {
                        TouchMode.PEEK_COLLAPSE
                    }
                    customLeftVisible && distLeft <= labelRadius -> TouchMode.CURRENT_CENTER
                    customLeftVisible && distLeft <= cachedBaseRadius + 20f * density -> {
                        lastRingAngleRad = atan2(event.y - cachedLeftCy, event.x - cachedLeftCx)
                        if (ringMode == AmbientRingMode.NONE) TouchMode.CURRENT_CENTER else TouchMode.CURRENT_BLACK_RING
                    }
                    customRightVisible && hasNextTrack && distRight <= cachedRightRadius + 24f * density -> TouchMode.NEXT_DISC
                    else -> TouchMode.NONE
                }

                if (touchMode != TouchMode.NONE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                val spanPx = abs(cachedRightCx - cachedLeftCx).coerceAtLeast(160f * density)

                when (touchMode) {
                    TouchMode.CURRENT_CENTER -> {
                        if (!isDraggingSlide && dx > slop && abs(dx) > abs(dy) * 1.1f) {
                            isDraggingSlide = true
                        }
                        if (isDraggingSlide) {
                            val rawRatio = (dx / spanPx).coerceIn(0f, 1f)
                            slideOffset = if (hasPreviousTrack) rawRatio else rawRatio * 0.22f
                            invalidate()
                        }
                    }

                    TouchMode.CURRENT_BLACK_RING -> {
                        if (!isScrubbingVinyl && hypot(dx, dy) > slop * 0.5f) {
                            isScrubbingVinyl = true
                            onScrubStateChanged?.invoke(ringMode == AmbientRingMode.SEEK_SCRUB)
                        }
                        if (isScrubbingVinyl) {
                            val newAngle = atan2(event.y - cachedLeftCy, event.x - cachedLeftCx)
                            val deltaDeg = normalizeDeltaAngleDeg(lastRingAngleRad, newAngle)
                            lastRingAngleRad = newAngle
                            discRotationDeg = (discRotationDeg + deltaDeg) % 360f
                            when (ringMode) {
                                AmbientRingMode.SEEK_SCRUB -> {
                                    progressFraction = computeVinylScrubProgress(
                                        currentProgress = progressFraction,
                                        deltaAngleDeg = deltaDeg,
                                        durationMs = currentDurationMs
                                    )
                                    onSeekPreview?.invoke(progressFraction)
                                }
                                AmbientRingMode.VOLUME_CONTROL -> {
                                    accumulatedVolumeDeg += deltaDeg
                                    val stepDeg = 20f
                                    if (abs(accumulatedVolumeDeg) >= stepDeg) {
                                        val steps = (accumulatedVolumeDeg / stepDeg).toInt()
                                        accumulatedVolumeDeg -= steps * stepDeg
                                        onVolumeDeltaSteps?.invoke(steps)
                                    }
                                }
                                AmbientRingMode.NONE -> Unit
                            }
                            invalidate()
                        }
                    }

                    TouchMode.NEXT_DISC -> {
                        if (!isDraggingSlide && dx < -slop && abs(dx) > abs(dy) * 1.1f) {
                            isDraggingSlide = true
                        }
                        if (isDraggingSlide) {
                            val rawRatio = (dx / spanPx).coerceIn(-1f, 0f)
                            slideOffset = rawRatio
                            invalidate()
                        }
                    }

                    else -> Unit
                }
                return touchMode != TouchMode.NONE
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null
                parent?.requestDisallowInterceptTouchEvent(false)

                when (touchMode) {
                    TouchMode.PEEK_COLLAPSE -> {
                        if (!cancelled && hypot(event.x - downX, event.y - downY) <= slop * 1.5f) {
                            onPeekDiscTappedWhileExpanded?.invoke()
                        }
                    }

                    TouchMode.CURRENT_CENTER -> {
                        if (isDraggingSlide) {
                            val shouldCommitPrev = !cancelled && hasPreviousTrack &&
                                (slideOffset >= 0.24f || vx > 520f)
                            if (shouldCommitPrev) {
                                animateSlideAndCommit(targetOffset = 1f, isNext = false)
                            } else {
                                animateSlideBackToRest()
                            }
                        } else if (!cancelled && hypot(event.x - downX, event.y - downY) <= slop * 1.4f) {
                            triggerCenterTapPulse()
                            onCenterDiscTap?.invoke()
                        }
                    }

                    TouchMode.CURRENT_BLACK_RING -> {
                        if (isScrubbingVinyl) {
                            isScrubbingVinyl = false
                            onScrubStateChanged?.invoke(false)
                            if (!cancelled && ringMode == AmbientRingMode.SEEK_SCRUB) {
                                onSeekProgress?.invoke(progressFraction)
                            }
                            invalidate()
                        } else if (!cancelled && hypot(event.x - downX, event.y - downY) <= slop * 1.4f) {
                            triggerCenterTapPulse()
                            onCenterDiscTap?.invoke()
                        }
                    }

                    TouchMode.NEXT_DISC -> {
                        if (isDraggingSlide) {
                            val shouldCommitNext = !cancelled && hasNextTrack &&
                                (slideOffset <= -0.24f || vx < -520f)
                            if (shouldCommitNext) {
                                animateSlideAndCommit(targetOffset = -1f, isNext = true)
                            } else {
                                animateSlideBackToRest()
                            }
                        } else if (!cancelled && hypot(event.x - downX, event.y - downY) <= slop * 1.4f) {
                            onNextDiscTap?.invoke()
                        }
                    }

                    TouchMode.NONE -> Unit
                }

                touchMode = TouchMode.NONE
                isDraggingSlide = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun animateSlideAndCommit(targetOffset: Float, isNext: Boolean) {
        slideAnimator?.cancel()
        slideAnimator = ValueAnimator.ofFloat(slideOffset, targetOffset).apply {
            duration = 240L
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { anim ->
                slideOffset = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (isNext) {
                        currentBitmap = nextBitmap
                        currentShader = nextShader
                        onSkipNext?.invoke()
                    } else {
                        nextBitmap = currentBitmap
                        nextShader = currentShader
                        currentBitmap = previousBitmap
                        currentShader = previousShader
                        onSkipPrevious?.invoke()
                    }
                    slideOffset = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    private fun animateSlideBackToRest() {
        slideAnimator?.cancel()
        slideAnimator = ValueAnimator.ofFloat(slideOffset, 0f).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                slideOffset = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cachedBaseRadius <= 0f) {
            updateGeometryAndReportSafeArea()
        }
        val baseRadius = cachedBaseRadius
        val rightRadius = cachedRightRadius
        val leftCx = cachedLeftCx
        val rightCx = cachedRightCx
        val leftCy = cachedLeftCy
        val rightCy = cachedRightCy

        val slide = slideOffset
        when {
            slide < -0.001f -> {
                val t = (-slide).coerceIn(0f, 1f)
                val offLeftCx = -baseRadius * 1.25f

                if (customLeftVisible) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(leftCx, offLeftCx, t),
                        cy = leftCy,
                        discRadius = baseRadius * lerp(1f, 0.90f, t),
                        rotationDeg = discRotationDeg,
                        shader = currentShader,
                        bitmap = currentBitmap,
                        alpha = lerp(1f, 0.25f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                if (customRightVisible && hasNextTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(rightCx, leftCx, t),
                        cy = lerp(rightCy, leftCy, t),
                        discRadius = lerp(rightRadius, baseRadius, t),
                        rotationDeg = 0f,
                        shader = nextShader,
                        bitmap = nextBitmap,
                        alpha = lerp(0.95f, 1f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }
            }

            slide > 0.001f -> {
                val t = slide.coerceIn(0f, 1f)
                val offLeftCx = -baseRadius * 1.25f
                val offRightCx = width + rightRadius * 1.30f

                if (customRightVisible && hasNextTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(rightCx, offRightCx, t),
                        cy = rightCy,
                        discRadius = rightRadius,
                        rotationDeg = 0f,
                        shader = nextShader,
                        bitmap = nextBitmap,
                        alpha = lerp(0.95f, 0f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                if (customLeftVisible && hasPreviousTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(offLeftCx, leftCx, t),
                        cy = leftCy,
                        discRadius = baseRadius,
                        rotationDeg = 0f,
                        shader = previousShader,
                        bitmap = previousBitmap,
                        alpha = lerp(0.30f, 1f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                if (customLeftVisible) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(leftCx, rightCx, t),
                        cy = lerp(leftCy, rightCy, t),
                        discRadius = lerp(baseRadius, rightRadius, t),
                        rotationDeg = discRotationDeg,
                        shader = currentShader,
                        bitmap = currentBitmap,
                        alpha = lerp(1f, 0.95f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }
            }

            else -> {
                if (customRightVisible && hasNextTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = rightCx,
                        cy = rightCy,
                        discRadius = rightRadius,
                        rotationDeg = 0f,
                        shader = nextShader,
                        bitmap = nextBitmap,
                        alpha = lerp(0.95f, 0.60f, lyricsExpandedProgress),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                if (customLeftVisible) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = leftCx,
                        cy = leftCy,
                        discRadius = baseRadius,
                        rotationDeg = discRotationDeg,
                        shader = currentShader,
                        bitmap = currentBitmap,
                        alpha = lerp(1f, 0.65f, lyricsExpandedProgress),
                        ringHighlight = isScrubbingVinyl,
                        pulseFactor = centerTapPulse
                    )
                }
            }
        }

        if (customLeftVisible) {
            val slideClearance = (abs(slide) * 2.2f).coerceIn(0f, 1f)
            val tuckClearance = lyricsExpandedProgress
            val combinedClearance = maxOf(slideClearance, tuckClearance)
            val effectiveEngagement = tonearmEngagement * (1f - combinedClearance)
            val pivotX = leftCx + baseRadius * 0.96f
            val pivotY = leftCy + baseRadius * 0.86f
            val armAngleDeg = -18f + (1f - effectiveEngagement) * 18f + combinedClearance * 14f

            canvas.save()
            val tonearmAlpha = (255 * (1f - lyricsExpandedProgress * 0.65f)).toInt().coerceIn(0, 255)
            tonearmPaint.alpha = tonearmAlpha
            tonearmShadowPaint.alpha = (68 * (1f - lyricsExpandedProgress * 0.65f)).toInt().coerceIn(0, 255)
            tonearmHeadPaint.alpha = tonearmAlpha
            tonearmPivotPaint.alpha = tonearmAlpha
            canvas.rotate(armAngleDeg, pivotX, pivotY)

            val elbowX = pivotX + 8f * density
            val elbowY = pivotY - baseRadius * 0.62f
            val tipX = leftCx + baseRadius * 0.72f
            val tipY = leftCy + baseRadius * 0.06f

            tonearmPath.reset()
            tonearmPath.moveTo(pivotX, pivotY)
            tonearmPath.quadTo(elbowX, elbowY, tipX, tipY)

            canvas.save()
            canvas.translate(0f, 2f * density)
            canvas.drawPath(tonearmPath, tonearmShadowPaint)
            canvas.restore()

            canvas.drawPath(tonearmPath, tonearmPaint)
            canvas.drawCircle(pivotX, pivotY, 8.2f * density, tonearmPivotPaint)
            canvas.drawCircle(pivotX, pivotY, 3.0f * density, spindlePaint)

            headRect.set(
                tipX - 5.2f * density,
                tipY - 3.3f * density,
                tipX + 4.3f * density,
                tipY + 6.2f * density
            )
            canvas.drawRoundRect(headRect, 2.2f * density, 2.2f * density, tonearmHeadPaint)
            canvas.restore()
        }
    }

    private fun drawVinylDisc(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        discRadius: Float,
        rotationDeg: Float,
        shader: BitmapShader?,
        bitmap: Bitmap?,
        alpha: Float,
        ringHighlight: Boolean,
        pulseFactor: Float
    ) {
        if (alpha <= 0.01f) return
        val alphaInt = (alpha * 255f).toInt().coerceIn(0, 255)
        val labelRadius = discRadius * 0.56f

        canvas.save()
        if (alphaInt < 255) {
            canvas.saveLayerAlpha(
                cx - discRadius - 12f * density,
                cy - discRadius - 12f * density,
                cx + discRadius + 12f * density,
                cy + discRadius + 12f * density,
                alphaInt
            )
        }

        // Base vinyl body
        canvas.drawCircle(cx, cy, discRadius, vinylBasePaint)

        // Metallic sheen
        vinylSheenPaint.shader = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0x06FFFFFF,
                0x26FFFFFF,
                0x06FFFFFF,
                0x20FFFFFF,
                0x06FFFFFF
            ),
            floatArrayOf(0f, 0.22f, 0.50f, 0.74f, 1f)
        )
        canvas.drawCircle(cx, cy, discRadius, vinylSheenPaint)

        // Subtle outer glow while rotating black ring to scrub
        if (ringHighlight) {
            vinylRingHighlightPaint.color = Color.argb(
                140,
                Color.red(accentDotColor),
                Color.green(accentDotColor),
                Color.blue(accentDotColor)
            )
            canvas.drawCircle(cx, cy, discRadius - 2f * density, vinylRingHighlightPaint)
        }

        // Grooves
        val grooveCount = 7
        for (i in 1..grooveCount) {
            val r = labelRadius + (discRadius - labelRadius) * (i.toFloat() / (grooveCount + 1))
            canvas.drawCircle(cx, cy, r, groovePaint)
        }

        // Rotating cover label
        canvas.save()
        canvas.rotate(rotationDeg, cx, cy)
        if (shader != null && bitmap != null && !bitmap.isRecycled) {
            val scale = (labelRadius * 2f) / min(bitmap.width, bitmap.height).toFloat()
            shaderMatrix.reset()
            shaderMatrix.postTranslate(-bitmap.width * 0.5f, -bitmap.height * 0.5f)
            shaderMatrix.postScale(scale, scale)
            shaderMatrix.postTranslate(cx, cy)
            shader.setLocalMatrix(shaderMatrix)
            artPaint.shader = shader
            canvas.drawCircle(cx, cy, labelRadius, artPaint)
        } else {
            artPaint.shader = null
            artPaint.color = 0xFF343B38.toInt()
            canvas.drawCircle(cx, cy, labelRadius, artPaint)
        }
        canvas.drawCircle(cx, cy, labelRadius, labelBorderPaint)

        if (pulseFactor > 0.01f) {
            tapOverlayPaint.alpha = (pulseFactor * 110f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, labelRadius * (0.85f + (1f - pulseFactor) * 0.15f), tapOverlayPaint)
        }

        // Center spindle hole
        canvas.drawCircle(cx, cy, 5.2f * density, spindlePaint)
        canvas.restore()

        if (alphaInt < 255) {
            canvas.restore()
        }
        canvas.restore()
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float =
        start + (end - start) * fraction.coerceIn(0f, 1f)

    companion object {
        internal fun normalizeDeltaAngleDeg(prevRad: Float, nextRad: Float): Float {
            var diff = Math.toDegrees((nextRad - prevRad).toDouble()).toFloat()
            while (diff > 180f) diff -= 360f
            while (diff < -180f) diff += 360f
            return diff
        }

        internal fun computeVinylScrubProgress(
            currentProgress: Float,
            deltaAngleDeg: Float,
            durationMs: Long
        ): Float {
            if (durationMs <= 0L) return currentProgress.coerceIn(0f, 1f)
            val msPerFullTurn = durationMs.coerceIn(12_000L, 45_000L).toFloat()
            val deltaProgress = (deltaAngleDeg / 360f) * (msPerFullTurn / durationMs.toFloat())
            return (currentProgress + deltaProgress).coerceIn(0f, 1f)
        }
    }
}
