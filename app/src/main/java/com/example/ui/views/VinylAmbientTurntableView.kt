package com.example.ui.views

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
import android.view.View
import androidx.annotation.ColorInt
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Realistic Canvas vinyl turntable for Landscape Ambient Mode (Video 2):
 * - Smoothly spinning grooved LP disc with center circular cover art.
 * - Animated white curved tonearm that pivots onto the vinyl while playing and retracts when paused.
 * - Circular progress track & glowing progress dot orbiting the perimeter, supporting touch scrubbing.
 */
class VinylAmbientTurntableView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onSeekProgress: ((Float) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var discRotationDeg = 0f
    private var tonearmEngagement = 0f // 0f = parked, 1f = playing on groove
    private var isPlaying = false
    private var progressFraction = 0f
    private var lastFrameMs = 0L
    private var animRunning = false
    private var isScrubbingArc = false

    private var artworkBitmap: Bitmap? = null
    private var artworkShader: BitmapShader? = null
    private val shaderMatrix = Matrix()

    @ColorInt
    private var accentDotColor: Int = Color.WHITE
    @ColorInt
    private var trackColor: Int = 0x44FFFFFF

    private val vinylBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1B1D.toInt()
        style = Paint.Style.FILL
    }
    private val vinylSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isFilterBitmap = true
    }
    private val spindlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF141517.toInt()
        style = Paint.Style.FILL
    }
    private val progressTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.0f * density
        color = trackColor
    }
    private val progressDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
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
    private val arcBounds = RectF()
    private var lastDiscCenterX = 0f
    private var lastDiscCenterY = 0f
    private var lastOrbitRadius = 0f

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
            if (isPlaying) {
                discRotationDeg = (discRotationDeg + dt * 42f) % 360f
                tonearmEngagement = min(1f, tonearmEngagement + dt * 4.5f)
                needsMore = true
            } else {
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
        artworkBitmap = bitmap
        artworkShader = if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        } else {
            null
        }
        artPaint.shader = artworkShader
        invalidate()
    }

    fun setToneColors(@ColorInt primaryFg: Int, @ColorInt secondaryTrack: Int) {
        accentDotColor = primaryFg
        trackColor = secondaryTrack
        progressTrackPaint.color = secondaryTrack
        progressDotPaint.color = primaryFg
        invalidate()
    }

    fun updatePlayback(isPlaying: Boolean, progress: Float) {
        this.isPlaying = isPlaying
        if (!isScrubbingArc) {
            this.progressFraction = progress.coerceIn(0f, 1f)
        }
        startOrStopLoop()
        if (!animRunning) invalidate()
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || lastOrbitRadius <= 0f) return false
        val dx = event.x - lastDiscCenterX
        val dy = event.y - lastDiscCenterY
        val dist = hypot(dx, dy)
        // Allow scrubbing near the outer progress orbit
        val hitBand = 24f * density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (kotlin.math.abs(dist - lastOrbitRadius) <= hitBand) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isScrubbingArc = true
                    progressFraction = angleToProgress(dx, dy)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isScrubbingArc) {
                    progressFraction = angleToProgress(dx, dy)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isScrubbingArc) {
                    isScrubbingArc = false
                    progressFraction = angleToProgress(dx, dy)
                    onSeekProgress?.invoke(progressFraction)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun angleToProgress(dx: Float, dy: Float): Float {
        // Progress sweeps clockwise from -90 deg (top) -> 270 deg full circle
        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
        if (deg < 0f) deg += 360f
        return (deg / 360f).coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = (width - paddingLeft - paddingRight).toFloat().coerceAtLeast(1f)
        val availH = (height - paddingTop - paddingBottom).toFloat().coerceAtLeast(1f)
        val side = min(availW, availH)
        val cx = paddingLeft + availW * 0.46f
        val cy = paddingTop + availH * 0.50f
        val orbitRadius = side * 0.44f
        val discRadius = orbitRadius - 10f * density
        val labelRadius = discRadius * 0.58f

        lastDiscCenterX = cx
        lastDiscCenterY = cy
        lastOrbitRadius = orbitRadius

        // 1. Subtle outer circular progress track + moving dot (matches Video 2)
        arcBounds.set(cx - orbitRadius, cy - orbitRadius, cx + orbitRadius, cy + orbitRadius)
        canvas.drawCircle(cx, cy, orbitRadius, progressTrackPaint)

        val dotAngleRad = ((-90.0 + progressFraction * 360.0) * PI / 180.0)
        val dotX = cx + (orbitRadius * cos(dotAngleRad)).toFloat()
        val dotY = cy + (orbitRadius * sin(dotAngleRad)).toFloat()
        val dotR = if (isScrubbingArc) 6.5f * density else 4.8f * density
        canvas.drawCircle(dotX, dotY, dotR, progressDotPaint)

        // 2. Vinyl LP disc + grooves + sheen
        canvas.drawCircle(cx, cy, discRadius, vinylBasePaint)

        vinylSheenPaint.shader = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0x05FFFFFF,
                0x24FFFFFF,
                0x05FFFFFF,
                0x1EFFFFFF,
                0x05FFFFFF
            ),
            floatArrayOf(0f, 0.22f, 0.50f, 0.74f, 1f)
        )
        canvas.drawCircle(cx, cy, discRadius, vinylSheenPaint)

        // Grooves
        val grooveCount = 7
        for (i in 1..grooveCount) {
            val r = labelRadius + (discRadius - labelRadius) * (i.toFloat() / (grooveCount + 1))
            canvas.drawCircle(cx, cy, r, groovePaint)
        }

        // 3. Rotating circular album cover center label
        canvas.save()
        canvas.rotate(discRotationDeg, cx, cy)
        val shader = artworkShader
        val bmp = artworkBitmap
        if (shader != null && bmp != null && !bmp.isRecycled) {
            val scale = (labelRadius * 2f) / min(bmp.width, bmp.height).toFloat()
            shaderMatrix.reset()
            shaderMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
            shaderMatrix.postScale(scale, scale)
            shaderMatrix.postTranslate(cx, cy)
            shader.setLocalMatrix(shaderMatrix)
            artPaint.shader = shader
            canvas.drawCircle(cx, cy, labelRadius, artPaint)
        } else {
            artPaint.shader = null
            artPaint.color = 0xFF39423E.toInt()
            canvas.drawCircle(cx, cy, labelRadius, artPaint)
        }
        // Center vinyl spindle hole
        canvas.drawCircle(cx, cy, 5.5f * density, spindlePaint)
        canvas.restore()

        // 4. Articulated curved white tonearm anchored bottom-right of turntable
        val pivotX = cx + discRadius * 0.96f
        val pivotY = cy + discRadius * 0.86f
        val armAngleDeg = -18f + (1f - tonearmEngagement) * 16f // swings outward when paused

        canvas.save()
        canvas.rotate(armAngleDeg, pivotX, pivotY)

        val elbowX = pivotX + 8f * density
        val elbowY = pivotY - discRadius * 0.62f
        val tipX = cx + discRadius * 0.72f
        val tipY = cy + discRadius * 0.06f

        tonearmPath.reset()
        tonearmPath.moveTo(pivotX, pivotY)
        tonearmPath.quadTo(elbowX, elbowY, tipX, tipY)

        canvas.save()
        canvas.translate(0f, 2f * density)
        canvas.drawPath(tonearmPath, tonearmShadowPaint)
        canvas.restore()

        canvas.drawPath(tonearmPath, tonearmPaint)
        canvas.drawCircle(pivotX, pivotY, 8.5f * density, tonearmPivotPaint)
        canvas.drawCircle(pivotX, pivotY, 3.2f * density, spindlePaint)

        // Cartridge head at tip
        canvas.drawRoundRect(
            RectF(tipX - 5.5f * density, tipY - 3.5f * density, tipX + 4.5f * density, tipY + 6.5f * density),
            2.2f * density,
            2.2f * density,
            tonearmHeadPaint
        )
        canvas.restore()
    }
}
