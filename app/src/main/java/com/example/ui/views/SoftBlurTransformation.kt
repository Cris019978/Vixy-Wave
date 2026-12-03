package com.example.ui.views

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import coil.size.Size
import coil.transform.Transformation
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight, dependency-free Coil transformation that downsamples album artwork
 * and applies a multi-pass separable box blur to produce a soft ambient aura across
 * all supported Android API levels (24–36).
 */
class SoftBlurTransformation(
    private val targetSize: Int = 72,
    private val blurRadius: Int = 8,
    private val passes: Int = 3
) : Transformation {

    override val cacheKey: String = "vixy_soft_blur_${targetSize}_${blurRadius}_${passes}"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val aspect = input.width.coerceAtLeast(1).toFloat() / input.height.coerceAtLeast(1).toFloat()
        val outW: Int
        val outH: Int
        if (aspect >= 1f) {
            outW = targetSize
            outH = max(16, (targetSize / aspect).toInt())
        } else {
            outH = targetSize
            outW = max(16, (targetSize * aspect).toInt())
        }

        val working = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(working)
        val srcBitmap = if (input.config == Bitmap.Config.HARDWARE) {
            input.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            input
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            srcBitmap,
            null,
            android.graphics.Rect(0, 0, outW, outH),
            paint
        )
        if (srcBitmap !== input) {
            srcBitmap.recycle()
        }

        repeat(passes) {
            applySeparableBoxBlur(working, blurRadius)
        }
        return working
    }

    private fun applySeparableBoxBlur(bitmap: Bitmap, radius: Int) {
        if (radius < 1) return
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val div = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until h) {
            val rowOffset = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -radius..radius) {
                val px = pixels[rowOffset + i.coerceIn(0, w - 1)]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                temp[rowOffset + x] =
                    (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val removeX = max(0, x - radius)
                val addX = min(w - 1, x + radius + 1)
                val removePx = pixels[rowOffset + removeX]
                val addPx = pixels[rowOffset + addX]
                rSum += ((addPx shr 16) and 0xFF) - ((removePx shr 16) and 0xFF)
                gSum += ((addPx shr 8) and 0xFF) - ((removePx shr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -radius..radius) {
                val px = temp[i.coerceIn(0, h - 1) * w + x]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                pixels[y * w + x] =
                    (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val removeY = max(0, y - radius)
                val addY = min(h - 1, y + radius + 1)
                val removePx = temp[removeY * w + x]
                val addPx = temp[addY * w + x]
                rSum += ((addPx shr 16) and 0xFF) - ((removePx shr 16) and 0xFF)
                gSum += ((addPx shr 8) and 0xFF) - ((removePx shr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (removePx and 0xFF)
            }
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }
}
