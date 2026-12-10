package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.theme.HarmoniaVisualizerStyle
import kotlin.math.PI
import kotlin.math.sin

/**
 * Crisp static miniature glyph preview for the 4 Harmonia visualizer style selector cards.
 */
class HarmoniaMiniPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var previewStyle: HarmoniaVisualizerStyle = HarmoniaVisualizerStyle.REBOTE

    private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val path = Path()

    fun setStyle(style: HarmoniaVisualizerStyle) {
        previewStyle = style
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val top = paddingTop.toFloat()
        val bottom = (height - paddingBottom).toFloat()
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        val cy = top + h * 0.5f

        when (previewStyle) {
            HarmoniaVisualizerStyle.ARMONIA -> {
                path.reset()
                path.moveTo(left, bottom)
                for (i in 0..24) {
                    val t = i / 24f
                    val env = sin(t * PI).toFloat()
                    val y = bottom - h * 0.72f * env * (0.45f + 0.55f * sin(t * 7f).let { kotlin.math.abs(it) })
                    path.lineTo(left + w * t, y)
                }
                path.lineTo(right, bottom)
                path.close()
                canvas.drawPath(path, softPaint)

                path.reset()
                path.moveTo(left, bottom)
                for (i in 0..24) {
                    val t = i / 24f
                    val env = sin(t * PI).toFloat()
                    val y = bottom - h * 0.48f * env
                    path.lineTo(left + w * t, y)
                }
                path.lineTo(right, bottom)
                path.close()
                canvas.drawPath(path, primaryPaint)
            }
            HarmoniaVisualizerStyle.REBOTE -> {
                val heights = intArrayOf(2, 4, 3, 5, 4, 2, 3, 5, 4, 3, 2)
                val cols = heights.size
                val gap = 1.8f * density
                val colW = (w - gap * (cols - 1)) / cols
                val blockH = 2.2f * density
                val blockGap = 1.6f * density
                for (c in 0 until cols) {
                    val x = left + c * (colW + gap)
                    val paint = if (c <= 6) primaryPaint else softPaint
                    for (r in 0 until heights[c]) {
                        val bBot = bottom - r * (blockH + blockGap)
                        rect.set(x, bBot - blockH, x + colW, bBot)
                        canvas.drawRoundRect(rect, density, density, paint)
                    }
                }
            }
            HarmoniaVisualizerStyle.ASCENSO -> {
                val levels = floatArrayOf(0.28f, 0.52f, 0.85f, 0.62f, 0.94f, 0.70f, 0.42f, 0.78f, 0.55f, 0.34f)
                val cols = levels.size
                val gap = 2.0f * density
                val barW = (w - gap * (cols - 1)) / cols
                for (c in 0 until cols) {
                    val x = left + c * (barW + gap)
                    val half = (h * 0.45f) * levels[c]
                    val paint = if (c <= 5) primaryPaint else softPaint
                    rect.set(x, cy - half, x + barW, cy + half)
                    canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, paint)
                }
            }
            HarmoniaVisualizerStyle.FLUJO -> {
                path.reset()
                for (i in 0..24) {
                    val t = i / 24f
                    val env = sin(t * PI).toFloat()
                    val amp = h * 0.42f * env * (0.4f + 0.6f * kotlin.math.abs(sin(t * 9f)))
                    val x = left + w * t
                    val y = cy - amp
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                for (i in 24 downTo 0) {
                    val t = i / 24f
                    val env = sin(t * PI).toFloat()
                    val amp = h * 0.42f * env * (0.4f + 0.6f * kotlin.math.abs(sin(t * 9f)))
                    path.lineTo(left + w * t, cy + amp)
                }
                path.close()
                canvas.drawPath(path, primaryPaint)
            }
        }
    }
}
