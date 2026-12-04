package com.example.ui.views

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt
import androidx.core.graphics.scale

/**
 * Dominant ambient palette extracted from track artwork for Vixy's Full Player.
 * Produces cohesive top, mid, and deep bottom tones so artwork bottom fades melt
 * seamlessly into the lower controls container without visible horizontal seams.
 */
data class ArtworkAmbientPalette(
    @ColorInt val ambientBase: Int,
    @ColorInt val ambientMid: Int,
    @ColorInt val ambientBottom: Int
)

object ArtworkColorExtractor {

    val DEFAULT_PALETTE = ArtworkAmbientPalette(
        ambientBase = 0xFF28192E.toInt(),
        ambientMid = 0xFF1A1120.toInt(),
        ambientBottom = 0xFF0E0912.toInt()
    )

    fun extractAmbientPalette(
        drawable: Drawable?,
        fallback: ArtworkAmbientPalette = DEFAULT_PALETTE
    ): ArtworkAmbientPalette {
        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return fallback
        return extractAmbientPalette(bitmap, fallback)
    }

    fun extractAmbientPalette(
        bitmap: Bitmap,
        fallback: ArtworkAmbientPalette = DEFAULT_PALETTE
    ): ArtworkAmbientPalette {
        val base = extractAmbientBase(bitmap, fallback.ambientBase)
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)

        val midHsv = floatArrayOf(
            hsv[0],
            (hsv[1] * 0.95f).coerceIn(0.18f, 0.82f),
            (hsv[2] * 0.60f).coerceIn(0.12f, 0.28f)
        )
        val bottomHsv = floatArrayOf(
            hsv[0],
            (hsv[1] * 0.86f).coerceIn(0.14f, 0.78f),
            (hsv[2] * 0.28f).coerceIn(0.05f, 0.14f)
        )
        return ArtworkAmbientPalette(
            ambientBase = base,
            ambientMid = Color.HSVToColor(midHsv),
            ambientBottom = Color.HSVToColor(bottomHsv)
        )
    }

    @ColorInt
    fun extractAmbientBase(drawable: Drawable?, @ColorInt fallback: Int = DEFAULT_PALETTE.ambientBase): Int {
        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return fallback
        return extractAmbientBase(bitmap, fallback)
    }

    @ColorInt
    fun extractAmbientBase(bitmap: Bitmap, @ColorInt fallback: Int = DEFAULT_PALETTE.ambientBase): Int {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return fallback
        val sample = bitmap.scale(20, 20, filter = false)
        var weightedR = 0f
        var weightedG = 0f
        var weightedB = 0f
        var totalWeight = 0f
        val hsv = FloatArray(3)

        for (y in 0 until sample.height) {
            // Bias slightly toward the lower two-thirds so downward artwork fades match cleanly
            val verticalBias = if (y >= sample.height / 3) 1.25f else 0.85f
            for (x in 0 until sample.width) {
                val pixel = sample.getPixel(x, y)
                if (Color.alpha(pixel) < 128) continue
                Color.colorToHSV(pixel, hsv)
                val saturation = hsv[1]
                val brightness = hsv[2]
                val brightnessBias = if (brightness in 0.10f..0.88f) 1.2f else 0.35f
                val weight = (0.35f + saturation * 2.6f) * brightnessBias * verticalBias
                weightedR += Color.red(pixel) * weight
                weightedG += Color.green(pixel) * weight
                weightedB += Color.blue(pixel) * weight
                totalWeight += weight
            }
        }
        if (sample !== bitmap) {
            sample.recycle()
        }
        if (totalWeight <= 0.001f) return fallback

        val avgColor = Color.rgb(
            (weightedR / totalWeight).toInt().coerceIn(0, 255),
            (weightedG / totalWeight).toInt().coerceIn(0, 255),
            (weightedB / totalWeight).toInt().coerceIn(0, 255)
        )
        Color.colorToHSV(avgColor, hsv)
        hsv[1] = if (hsv[1] < 0.08f) hsv[1] else (hsv[1] * 1.24f).coerceIn(0.28f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.22f, 0.46f)
        return Color.HSVToColor(hsv)
    }
}
