package com.example.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.ColorInt
import com.example.data.preferences.AmbientCustomConfig
import com.example.data.preferences.AmbientElementConfig
import com.example.data.preferences.AmbientElementId
import kotlin.math.hypot
import kotlin.math.min

/**
 * Interactive mini-landscape stage editor showing all Ambient Mode elements and their live
 * movable touchboxes. Users can drag any button, disc, header, seekbar, or lyrics zone directly
 * and watch the touchbox move 1:1 with the element.
 */
class AmbientLayoutEditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onElementTapped: ((AmbientElementId) -> Unit)? = null
    var onElementMovedLive: ((AmbientElementId, Float, Float) -> Unit)? = null
    var onElementMoveCommitted: ((AmbientElementId, Float, Float) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var config: AmbientCustomConfig = AmbientCustomConfig()
    private var selectedId: AmbientElementId? = null

    @ColorInt
    private var accentColor: Int = 0xFF39C5BB.toInt()
    @ColorInt
    private var stageBgColor: Int = 0xFF151817.toInt()
    @ColorInt
    private var fgColor: Int = Color.WHITE
    @ColorInt
    private var borderColor: Int = 0x26FFFFFF

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stageBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val gridLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
        color = 0x16FFFFFF
    }
    private val touchboxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val touchboxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val vinylPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E2124.toInt()
        style = Paint.Style.FILL
    }
    private val vinylLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 9.5f * density
        textAlign = Paint.Align.CENTER
    }

    private val stageRect = RectF()
    private val elementBoxes = mutableMapOf<AmbientElementId, RectF>()

    private var draggingId: AmbientElementId? = null
    private var downX = 0f
    private var downY = 0f
    private var dragStartXNorm = 0f
    private var dragStartYNorm = 0f
    private var hasDragged = false

    fun setThemeColors(
        @ColorInt accent: Int,
        @ColorInt stageBg: Int,
        @ColorInt foreground: Int,
        @ColorInt stroke: Int
    ) {
        accentColor = accent
        stageBgColor = stageBg
        fgColor = foreground
        borderColor = stroke
        invalidate()
    }

    fun setConfig(newConfig: AmbientCustomConfig, selected: AmbientElementId? = selectedId) {
        config = newConfig
        selectedId = selected
        invalidate()
    }

    fun setSelectedElement(id: AmbientElementId?) {
        if (selectedId == id) return
        selectedId = id
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val pad = 4f * density
        stageRect.set(pad, pad, w - pad, h - pad)

        bgPaint.color = stageBgColor
        canvas.drawRoundRect(stageRect, 16f * density, 16f * density, bgPaint)
        stageBorderPaint.color = borderColor
        canvas.drawRoundRect(stageRect, 16f * density, 16f * density, stageBorderPaint)

        // Subtle alignment guides (center crosshairs)
        canvas.drawLine(stageRect.centerX(), stageRect.top + 8f * density, stageRect.centerX(), stageRect.bottom - 8f * density, gridLinePaint)
        canvas.drawLine(stageRect.left + 8f * density, stageRect.centerY(), stageRect.right - 8f * density, stageRect.centerY(), gridLinePaint)

        val stageW = stageRect.width()
        val stageH = stageRect.height()

        // Draw non-button elements first, then circular buttons on top so buttons remain draggable
        val drawOrder = listOf(
            AmbientElementId.NEXT_DISC,
            AmbientElementId.CURRENT_DISC,
            AmbientElementId.LYRICS,
            AmbientElementId.TIME_BAR,
            AmbientElementId.TOP_HEADER,
            AmbientElementId.FAVORITE_BTN,
            AmbientElementId.EXIT_BTN,
            AmbientElementId.EXTRA_ACTION_BTN
        )

        drawOrder.forEach { id ->
            val el = config.element(id)
            val rect = computeElementRect(id, el, stageRect.left, stageRect.top, stageW, stageH)
            elementBoxes[id] = rect
            drawElementAndTouchbox(canvas, id, el, rect, isSelected = id == selectedId)
        }
    }

    private fun computeElementRect(
        id: AmbientElementId,
        el: AmbientElementConfig,
        left: Float,
        top: Float,
        stageW: Float,
        stageH: Float
    ): RectF {
        val cx = left + el.xNorm * stageW
        val cy = top + el.yNorm * stageH
        val baseDiscR = min(stageH * 0.34f, stageW * 0.165f)
        val halfW: Float
        val halfH: Float
        when (id) {
            AmbientElementId.CURRENT_DISC -> {
                val r = baseDiscR * el.scale
                halfW = r
                halfH = r
            }
            AmbientElementId.NEXT_DISC -> {
                val r = baseDiscR * 0.88f * el.scale
                halfW = r
                halfH = r
            }
            AmbientElementId.TOP_HEADER -> {
                halfW = stageW * 0.21f * el.scale
                halfH = stageH * 0.11f * el.scale
            }
            AmbientElementId.TIME_BAR -> {
                halfW = stageW * 0.22f * el.scale
                halfH = stageH * 0.065f * el.scale
            }
            AmbientElementId.LYRICS -> {
                halfW = stageW * 0.23f * el.scale
                halfH = stageH * 0.22f * el.scale
            }
            AmbientElementId.FAVORITE_BTN,
            AmbientElementId.EXIT_BTN,
            AmbientElementId.EXTRA_ACTION_BTN -> {
                val r = (17f * density) * el.scale
                halfW = r
                halfH = r
            }
        }
        return RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    }

    private fun drawElementAndTouchbox(
        canvas: Canvas,
        id: AmbientElementId,
        el: AmbientElementConfig,
        rect: RectF,
        isSelected: Boolean
    ) {
        val alphaFactor = if (el.visible) 1f else 0.30f
        val cx = rect.centerX()
        val cy = rect.centerY()

        // Visual representation
        when (id) {
            AmbientElementId.CURRENT_DISC, AmbientElementId.NEXT_DISC -> {
                val r = min(rect.width(), rect.height()) * 0.5f
                vinylPaint.alpha = (230 * alphaFactor).toInt()
                canvas.drawCircle(cx, cy, r, vinylPaint)
                vinylLabelPaint.color = if (id == AmbientElementId.CURRENT_DISC) accentColor else 0xFF7B8582.toInt()
                vinylLabelPaint.alpha = (185 * alphaFactor).toInt()
                canvas.drawCircle(cx, cy, r * 0.54f, vinylLabelPaint)
            }
            AmbientElementId.TOP_HEADER -> {
                pillPaint.color = fgColor
                pillPaint.alpha = (46 * alphaFactor).toInt()
                canvas.drawRoundRect(
                    rect.left + 8f * density,
                    rect.top + 6f * density,
                    rect.right - 8f * density,
                    rect.centerY(),
                    4f * density,
                    4f * density,
                    pillPaint
                )
                pillPaint.alpha = (28 * alphaFactor).toInt()
                canvas.drawRoundRect(
                    rect.left + 20f * density,
                    rect.centerY() + 3f * density,
                    rect.right - 20f * density,
                    rect.bottom - 5f * density,
                    3f * density,
                    3f * density,
                    pillPaint
                )
            }
            AmbientElementId.TIME_BAR -> {
                pillPaint.color = accentColor
                pillPaint.alpha = (180 * alphaFactor).toInt()
                val barY = cy
                canvas.drawRoundRect(
                    rect.left + 6f * density,
                    barY - 2f * density,
                    rect.right - 6f * density,
                    barY + 2f * density,
                    2f * density,
                    2f * density,
                    pillPaint
                )
            }
            AmbientElementId.LYRICS -> {
                pillPaint.color = fgColor
                pillPaint.alpha = (34 * alphaFactor).toInt()
                for (i in 0..2) {
                    val ly = rect.top + rect.height() * (0.24f + i * 0.26f)
                    val inset = (10f + i * 6f) * density
                    canvas.drawRoundRect(rect.left + inset, ly - 2.5f * density, rect.right - inset, ly + 2.5f * density, 2.5f * density, 2.5f * density, pillPaint)
                }
            }
            AmbientElementId.FAVORITE_BTN,
            AmbientElementId.EXIT_BTN,
            AmbientElementId.EXTRA_ACTION_BTN -> {
                val r = min(rect.width(), rect.height()) * 0.44f
                pillPaint.color = if (isSelected) accentColor else fgColor
                pillPaint.alpha = ((if (isSelected) 110 else 44) * alphaFactor).toInt()
                canvas.drawCircle(cx, cy, r, pillPaint)
            }
        }

        // Dashed Touchbox outline moving 1:1 with the element
        touchboxFillPaint.color = if (isSelected) accentColor else fgColor
        touchboxFillPaint.alpha = if (isSelected) 34 else if (el.visible) 12 else 6
        canvas.drawRoundRect(rect, 8f * density, 8f * density, touchboxFillPaint)

        touchboxPaint.color = if (isSelected) accentColor else fgColor
        touchboxPaint.alpha = when {
            isSelected -> 240
            el.visible -> 125
            else -> 55
        }
        canvas.drawRoundRect(rect, 8f * density, 8f * density, touchboxPaint)

        tagPaint.color = if (isSelected) accentColor else fgColor
        tagPaint.alpha = if (el.visible) 225 else 115
        val shortCode = when (id) {
            AmbientElementId.CURRENT_DISC -> "Disco 1"
            AmbientElementId.NEXT_DISC -> "Disco 2"
            AmbientElementId.TOP_HEADER -> "Título"
            AmbientElementId.TIME_BAR -> "Tiempo"
            AmbientElementId.LYRICS -> "Letras"
            AmbientElementId.FAVORITE_BTN -> "Fav"
            AmbientElementId.EXIT_BTN -> "Salir"
            AmbientElementId.EXTRA_ACTION_BTN -> "DJ"
        }
        canvas.drawText(shortCode, cx, rect.bottom - 3f * density, tagPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val stageW = stageRect.width().coerceAtLeast(1f)
        val stageH = stageRect.height().coerceAtLeast(1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitOrder = listOf(
                    AmbientElementId.FAVORITE_BTN,
                    AmbientElementId.EXIT_BTN,
                    AmbientElementId.EXTRA_ACTION_BTN,
                    AmbientElementId.TOP_HEADER,
                    AmbientElementId.TIME_BAR,
                    AmbientElementId.LYRICS,
                    AmbientElementId.CURRENT_DISC,
                    AmbientElementId.NEXT_DISC
                )
                val target = hitOrder.firstOrNull { id ->
                    val rect = elementBoxes[id] ?: return@firstOrNull false
                    val pad = 8f * density
                    event.x >= rect.left - pad && event.x <= rect.right + pad &&
                        event.y >= rect.top - pad && event.y <= rect.bottom + pad
                }
                if (target != null) {
                    draggingId = target
                    selectedId = target
                    downX = event.x
                    downY = event.y
                    val el = config.element(target)
                    dragStartXNorm = el.xNorm
                    dragStartYNorm = el.yNorm
                    hasDragged = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val id = draggingId ?: return false
                val dx = event.x - downX
                val dy = event.y - downY
                if (!hasDragged && hypot(dx, dy) > touchSlop * 0.6f) {
                    hasDragged = true
                }
                if (hasDragged) {
                    val nx = (dragStartXNorm + dx / stageW).coerceIn(0.05f, 0.95f)
                    val ny = (dragStartYNorm + dy / stageH).coerceIn(0.06f, 0.94f)
                    config = config.withUpdatedElement(id) { it.copy(xNorm = nx, yNorm = ny) }
                    onElementMovedLive?.invoke(id, nx, ny)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val id = draggingId
                parent?.requestDisallowInterceptTouchEvent(false)
                draggingId = null
                if (id != null) {
                    val el = config.element(id)
                    if (hasDragged) {
                        onElementMoveCommitted?.invoke(id, el.xNorm, el.yNorm)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        onElementTapped?.invoke(id)
                    }
                }
                hasDragged = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
