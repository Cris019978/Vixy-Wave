package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.ColorInt
import com.example.data.preferences.AmbientCustomGesture
import com.example.data.preferences.AmbientGestureSensitivity
import com.example.data.preferences.AmbientPoint

/**
 * Freehand drawing & live recognition pad for creating and testing Ambient Mode custom gestures.
 */
class AmbientGesturePadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var isTestMode: Boolean = false
    var savedGestures: List<AmbientCustomGesture> = emptyList()
    var sensitivity: AmbientGestureSensitivity = AmbientGestureSensitivity.NORMAL

    var onStrokeCaptured: ((List<AmbientPoint>) -> Unit)? = null
    var onGestureTested: ((AmbientGestureRecognizer.MatchResult?) -> Unit)? = null
    var onStrokeCleared: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val rawPoints = mutableListOf<AmbientPoint>()
    private var normalizedPoints: List<AmbientPoint> = emptyList()
    private val drawPath = Path()
    private val bgRect = RectF()

    @ColorInt
    private var accentColor: Int = 0xFF39C5BB.toInt()
    @ColorInt
    private var padBgColor: Int = 0xFF141716.toInt()
    @ColorInt
    private var guideColor: Int = 0x22FFFFFF
    @ColorInt
    private var hintColor: Int = 0x88FFFFFF.toInt()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 4.2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * density
        textAlign = Paint.Align.CENTER
    }

    var hintLabel: String = "Dibuja aquí tu gesto con un trazo"
        set(value) {
            field = value
            invalidate()
        }

    fun setThemeColors(
        @ColorInt accent: Int,
        @ColorInt bg: Int,
        @ColorInt guide: Int,
        @ColorInt hint: Int
    ) {
        accentColor = accent
        padBgColor = bg
        guideColor = guide
        hintColor = hint
        invalidate()
    }

    fun getCapturedNormalizedPoints(): List<AmbientPoint> = normalizedPoints

    fun clearStroke(notify: Boolean = true) {
        rawPoints.clear()
        normalizedPoints = emptyList()
        drawPath.reset()
        invalidate()
        if (notify) onStrokeCleared?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val pad = 3f * density
        bgRect.set(pad, pad, w - pad, h - pad)

        bgPaint.color = padBgColor
        canvas.drawRoundRect(bgRect, 16f * density, 16f * density, bgPaint)

        borderPaint.color = guideColor
        canvas.drawRoundRect(bgRect, 16f * density, 16f * density, borderPaint)

        gridPaint.color = guideColor
        canvas.drawLine(bgRect.centerX(), bgRect.top + 12f * density, bgRect.centerX(), bgRect.bottom - 12f * density, gridPaint)
        canvas.drawLine(bgRect.left + 12f * density, bgRect.centerY(), bgRect.right - 12f * density, bgRect.centerY(), gridPaint)

        if (rawPoints.size >= 2) {
            strokePaint.color = accentColor
            canvas.drawPath(drawPath, strokePaint)

            dotPaint.color = Color.WHITE
            canvas.drawCircle(rawPoints.first().x, rawPoints.first().y, 4.5f * density, dotPaint)
            dotPaint.color = accentColor
            canvas.drawCircle(rawPoints.last().x, rawPoints.last().y, 5.2f * density, dotPaint)
        } else {
            hintPaint.color = hintColor
            canvas.drawText(hintLabel, bgRect.centerX(), bgRect.centerY() + 4f * density, hintPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                rawPoints.clear()
                normalizedPoints = emptyList()
                drawPath.reset()
                rawPoints.add(AmbientPoint(event.x, event.y))
                drawPath.moveTo(event.x, event.y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                rawPoints.add(AmbientPoint(event.x, event.y))
                drawPath.lineTo(event.x, event.y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val normalized = AmbientGestureRecognizer.resampleAndNormalize(rawPoints)
                normalizedPoints = normalized
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (isTestMode) {
                        val match = AmbientGestureRecognizer.matchBestGesture(
                            rawStroke = rawPoints,
                            candidates = savedGestures,
                            sensitivity = sensitivity
                        )
                        onGestureTested?.invoke(match)
                    } else if (normalized.size >= AmbientGestureRecognizer.SAMPLE_COUNT) {
                        onStrokeCaptured?.invoke(normalized)
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Tiny thumbnail view drawing a saved 0..100 normalized gesture stroke inside lists.
 */
class AmbientGestureThumbnailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.6f * density
        color = Color.WHITE
    }
    private val startDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private var pts: List<AmbientPoint> = emptyList()

    fun setGesture(points: List<AmbientPoint>, @ColorInt accent: Int) {
        pts = points
        paint.color = accent
        startDotPaint.color = accent
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pts.size < 2 || width <= 0 || height <= 0) return
        val pad = 6f * density
        val availW = (width - pad * 2f).coerceAtLeast(1f)
        val availH = (height - pad * 2f).coerceAtLeast(1f)
        path.reset()
        pts.forEachIndexed { idx, p ->
            val x = pad + (p.x / 100f) * availW
            val y = pad + (p.y / 100f) * availH
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
        val sx = pad + (pts.first().x / 100f) * availW
        val sy = pad + (pts.first().y / 100f) * availH
        canvas.drawCircle(sx, sy, 2.8f * density, startDotPaint)
    }
}
