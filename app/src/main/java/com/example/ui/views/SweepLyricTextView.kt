package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Gravity
import androidx.annotation.ColorInt
import androidx.appcompat.widget.AppCompatTextView

/**
 * TextView that paints a smooth progressive left-to-right highlight sweep
 * line by line over a dimmed base color without double-alpha overlap.
 */
class SweepLyricTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val featherPx = 12f * density
    private val shaderMatrix = Matrix()

    @ColorInt
    private var baseTextColor: Int = 0x55FFFFFF

    @ColorInt
    private var highlightTextColor: Int = Color.WHITE

    private var sweepEnabled: Boolean = false
    private var sweepFraction: Float = 0f

    private var cachedShaderHighlight: Int = Int.MIN_VALUE
    private var cachedSweepShader: LinearGradient? = null

    fun setSweepColors(@ColorInt baseColor: Int, @ColorInt highlightColor: Int) {
        var changed = false
        if (baseTextColor != baseColor) {
            baseTextColor = baseColor
            setTextColor(baseColor)
            changed = true
        }
        if (highlightTextColor != highlightColor) {
            highlightTextColor = highlightColor
            cachedShaderHighlight = Int.MIN_VALUE
            changed = true
        }
        if (changed) {
            invalidate()
        }
    }

    fun setSweepState(enabled: Boolean, fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        val stateChanged = sweepEnabled != enabled
        val fracChanged = kotlin.math.abs(sweepFraction - clamped) >= 0.002f ||
            (clamped <= 0.001f && sweepFraction > 0.001f) ||
            (clamped >= 0.999f && sweepFraction < 0.999f)
        if (!stateChanged && !fracChanged) return
        sweepEnabled = enabled
        sweepFraction = clamped
        if (currentTextColor != baseTextColor) {
            setTextColor(baseTextColor)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (currentTextColor != baseTextColor) {
            setTextColor(baseTextColor)
        }
        super.onDraw(canvas)

        if (!sweepEnabled || sweepFraction <= 0.001f) return
        val textLayout = layout ?: return
        val lineCount = textLayout.lineCount
        if (lineCount <= 0) return

        var totalWidth = 0f
        for (i in 0 until lineCount) {
            totalWidth += (textLayout.getLineRight(i) - textLayout.getLineLeft(i)).coerceAtLeast(1f)
        }
        if (totalWidth <= 0f) return

        val offsetX = totalPaddingLeft.toFloat() - scrollX
        val offsetY = getVerticalTextOffset() - scrollY
        val textPaint = paint
        val prevColor = textPaint.color
        val prevShader = textPaint.shader

        val sweepShader = ensureSweepShader()
        var accumulated = 0f

        for (i in 0 until lineCount) {
            val lineLeft = textLayout.getLineLeft(i)
            val lineRight = textLayout.getLineRight(i)
            val lineWidth = (lineRight - lineLeft).coerceAtLeast(1f)
            val startFrac = accumulated / totalWidth
            accumulated += lineWidth
            val endFrac = accumulated / totalWidth
            val span = (endFrac - startFrac).coerceAtLeast(0.0001f)
            val lineFrac = ((sweepFraction - startFrac) / span).coerceIn(0f, 1f)
            if (lineFrac <= 0.001f) break

            val lineTop = offsetY + textLayout.getLineTop(i) - 2f * density
            val lineBottom = offsetY + textLayout.getLineBottom(i) + 2f * density

            canvas.save()
            canvas.clipRect(0f, lineTop, width.toFloat(), lineBottom)
            canvas.translate(offsetX, offsetY)

            if (lineFrac >= 0.998f) {
                textPaint.shader = null
                textPaint.color = highlightTextColor
            } else {
                val sweepX = lineLeft + lineWidth * lineFrac
                shaderMatrix.setTranslate(sweepX, 0f)
                sweepShader.setLocalMatrix(shaderMatrix)
                textPaint.shader = sweepShader
                textPaint.color = highlightTextColor
            }
            textLayout.draw(canvas)
            canvas.restore()
        }

        textPaint.shader = prevShader
        textPaint.color = prevColor
    }

    private fun ensureSweepShader(): LinearGradient {
        val existing = cachedSweepShader
        if (existing != null && cachedShaderHighlight == highlightTextColor) {
            return existing
        }
        val created = LinearGradient(
            -featherPx,
            0f,
            featherPx,
            0f,
            highlightTextColor,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        cachedShaderHighlight = highlightTextColor
        cachedSweepShader = created
        return created
    }

    private fun getVerticalTextOffset(): Float {
        val textLayout = layout ?: return compoundPaddingTop.toFloat()
        val vGrav = gravity and Gravity.VERTICAL_GRAVITY_MASK
        if (vGrav == Gravity.TOP) return compoundPaddingTop.toFloat()
        val boxHeight = height - compoundPaddingTop - compoundPaddingBottom
        val textHeight = textLayout.height
        return when (vGrav) {
            Gravity.CENTER_VERTICAL -> compoundPaddingTop + (boxHeight - textHeight) * 0.5f
            Gravity.BOTTOM -> (height - compoundPaddingBottom - textHeight).toFloat()
            else -> compoundPaddingTop.toFloat()
        }
    }
}
