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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-stage Landscape Vinyl Deck for Ambient Mode:
 * - Left side: Active spinning grooved LP disc + center artwork + pivoting white tonearm.
 * - Right side: Next track's vinyl disc peeking smoothly on the right edge.
 * - Center artwork tap toggles Play/Pause; pushing current disc right skips to Previous
 *   (moving current disc into the right Next slot); sliding right disc left skips to Next
 *   (while retracting the white tonearm to give clearance).
 * - Rotating the black grooved ring clockwise/counter-clockwise scrubs playback time accurately.
 * - Smoothly tucks both discs toward screen edges when lyrics expand.
 */
class VinylAmbientTurntableView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onCenterDiscTap: (() -> Unit)? = null
    var onSkipNext: (() -> Unit)? = null
    var onSkipPrevious: (() -> Unit)? = null
    var onSeekPreview: ((Float) -> Unit)? = null
    var onSeekProgress: ((Float) -> Unit)? = null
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
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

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
    private var cachedCy = 0f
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
        val baseRadius = min(availH * 0.34f, availW * 0.165f).coerceAtLeast(44f * density)
        val rightRadius = baseRadius * 0.88f

        val leftRestCx = paddingLeft + baseRadius + 10f * density
        val rightRestCx = width - paddingRight - rightRadius * 0.82f

        val leftTuckedCx = leftRestCx - baseRadius * 1.08f
        val rightTuckedCx = rightRestCx + rightRadius * 1.08f

        cachedBaseRadius = baseRadius
        cachedRightRadius = rightRadius
        cachedCy = paddingTop + availH * 0.50f
        cachedLeftCx = lerp(leftRestCx, leftTuckedCx, lyricsExpandedProgress)
        cachedRightCx = lerp(rightRestCx, rightTuckedCx, lyricsExpandedProgress)

        val normalLeftSafe = (leftRestCx + baseRadius + 18f * density).toInt()
        val expandedLeftSafe = (leftTuckedCx + baseRadius + 12f * density).toInt().coerceAtLeast((18f * density).toInt())
        val leftSafe = lerp(normalLeftSafe.toFloat(), expandedLeftSafe.toFloat(), lyricsExpandedProgress).toInt()

        val normalRightEdge = if (hasNextTrack) {
            (width - (rightRestCx - rightRadius - 12f * density)).toInt()
        } else {
            (28f * density).toInt()
        }
        val expandedRightEdge = if (hasNextTrack) {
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

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                slideAnimator?.cancel()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                downX = event.x
                downY = event.y
                isDraggingSlide = false
                isScrubbingVinyl = false

                val distLeft = hypot(event.x - cachedLeftCx, event.y - cachedCy)
                val distRight = hypot(event.x - cachedRightCx, event.y - cachedCy)
                val labelRadius = cachedBaseRadius * 0.58f

                touchMode = when {
                    lyricsExpandedProgress > 0.65f &&
                        (distLeft <= cachedBaseRadius + 16f * density ||
                            (hasNextTrack && distRight <= cachedRightRadius + 16f * density)) -> {
                        TouchMode.PEEK_COLLAPSE
                    }
                    distLeft <= labelRadius -> TouchMode.CURRENT_CENTER
                    distLeft <= cachedBaseRadius + 20f * density -> {
                        lastRingAngleRad = atan2(event.y - cachedCy, event.x - cachedLeftCx)
                        TouchMode.CURRENT_BLACK_RING
                    }
                    hasNextTrack && distRight <= cachedRightRadius + 24f * density -> TouchMode.NEXT_DISC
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
                val spanPx = (cachedRightCx - cachedLeftCx).coerceAtLeast(160f * density)

                when (touchMode) {
                    TouchMode.CURRENT_CENTER -> {
                        if (!isDraggingSlide && dx > touchSlop && abs(dx) > abs(dy) * 1.1f) {
                            isDraggingSlide = true
                        }
                        if (isDraggingSlide) {
                            val rawRatio = (dx / spanPx).coerceIn(0f, 1f)
                            slideOffset = if (hasPreviousTrack) rawRatio else rawRatio * 0.22f
                            invalidate()
                        }
                    }

                    TouchMode.CURRENT_BLACK_RING -> {
                        if (!isScrubbingVinyl && hypot(dx, dy) > touchSlop * 0.5f) {
                            isScrubbingVinyl = true
                            onScrubStateChanged?.invoke(true)
                        }
                        if (isScrubbingVinyl) {
                            val newAngle = atan2(event.y - cachedCy, event.x - cachedLeftCx)
                            val deltaDeg = normalizeDeltaAngleDeg(lastRingAngleRad, newAngle)
                            lastRingAngleRad = newAngle
                            discRotationDeg = (discRotationDeg + deltaDeg) % 360f
                            progressFraction = computeVinylScrubProgress(
                                currentProgress = progressFraction,
                                deltaAngleDeg = deltaDeg,
                                durationMs = currentDurationMs
                            )
                            onSeekPreview?.invoke(progressFraction)
                            invalidate()
                        }
                    }

                    TouchMode.NEXT_DISC -> {
                        if (!isDraggingSlide && dx < -touchSlop && abs(dx) > abs(dy) * 1.1f) {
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
                        if (!cancelled && hypot(event.x - downX, event.y - downY) <= touchSlop * 1.5f) {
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
                        } else if (!cancelled && hypot(event.x - downX, event.y - downY) <= touchSlop * 1.4f) {
                            triggerCenterTapPulse()
                            onCenterDiscTap?.invoke()
                        }
                    }

                    TouchMode.CURRENT_BLACK_RING -> {
                        if (isScrubbingVinyl) {
                            isScrubbingVinyl = false
                            onScrubStateChanged?.invoke(false)
                            if (!cancelled) {
                                onSeekProgress?.invoke(progressFraction)
                            }
                            invalidate()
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
        val cy = cachedCy

        val slide = slideOffset
        when {
            slide < -0.001f -> {
                // Sliding NEXT disc (right) leftward into CURRENT slot (left)
                val t = (-slide).coerceIn(0f, 1f)
                val offLeftCx = -baseRadius * 1.25f

                // Outgoing current disc sliding off left
                drawVinylDisc(
                    canvas = canvas,
                    cx = lerp(leftCx, offLeftCx, t),
                    cy = cy,
                    discRadius = baseRadius * lerp(1f, 0.90f, t),
                    rotationDeg = discRotationDeg,
                    shader = currentShader,
                    bitmap = currentBitmap,
                    alpha = lerp(1f, 0.25f, t),
                    ringHighlight = false,
                    pulseFactor = 0f
                )

                // Incoming next disc sliding from right -> left slot
                if (hasNextTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(rightCx, leftCx, t),
                        cy = cy,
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
                // Pushing CURRENT disc (left) rightward into NEXT slot (right), PREVIOUS enters from left
                val t = slide.coerceIn(0f, 1f)
                val offLeftCx = -baseRadius * 1.25f
                val offRightCx = width + rightRadius * 1.30f

                // Old next disc sliding off right
                if (hasNextTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(rightCx, offRightCx, t),
                        cy = cy,
                        discRadius = rightRadius,
                        rotationDeg = 0f,
                        shader = nextShader,
                        bitmap = nextBitmap,
                        alpha = lerp(0.95f, 0f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                // Incoming previous disc from off-left -> left slot
                if (hasPreviousTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = lerp(offLeftCx, leftCx, t),
                        cy = cy,
                        discRadius = baseRadius,
                        rotationDeg = 0f,
                        shader = previousShader,
                        bitmap = previousBitmap,
                        alpha = lerp(0.30f, 1f, t),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                // Pushed current disc moving into right Next slot
                drawVinylDisc(
                    canvas = canvas,
                    cx = lerp(leftCx, rightCx, t),
                    cy = cy,
                    discRadius = lerp(baseRadius, rightRadius, t),
                    rotationDeg = discRotationDeg,
                    shader = currentShader,
                    bitmap = currentBitmap,
                    alpha = lerp(1f, 0.95f, t),
                    ringHighlight = false,
                    pulseFactor = 0f
                )
            }

            else -> {
                // Rest state: left current disc + right next disc
                if (hasNextTrack) {
                    drawVinylDisc(
                        canvas = canvas,
                        cx = rightCx,
                        cy = cy,
                        discRadius = rightRadius,
                        rotationDeg = 0f,
                        shader = nextShader,
                        bitmap = nextBitmap,
                        alpha = lerp(0.95f, 0.60f, lyricsExpandedProgress),
                        ringHighlight = false,
                        pulseFactor = 0f
                    )
                }

                drawVinylDisc(
                    canvas = canvas,
                    cx = leftCx,
                    cy = cy,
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

        // Articulated curved white tonearm anchored bottom-right of the left disc slot.
        // Retracts outward when sliding discs or hiding discs for expanded lyrics so it clears the way.
        val slideClearance = (abs(slide) * 2.2f).coerceIn(0f, 1f)
        val tuckClearance = lyricsExpandedProgress
        val combinedClearance = maxOf(slideClearance, tuckClearance)
        val effectiveEngagement = tonearmEngagement * (1f - combinedClearance)
        val pivotX = leftCx + baseRadius * 0.96f
        val pivotY = cy + baseRadius * 0.86f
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
        val tipY = cy + baseRadius * 0.06f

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
