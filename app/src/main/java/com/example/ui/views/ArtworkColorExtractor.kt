package com.example.ui.views

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt
import androidx.core.graphics.scale

/**
 * Lightweight, zero-dependency dominant ambient color extractor for Vixy's Full Player.
 * Produces a rich, darkened color suitable for white foreground text and smooth artwork bottom fades.
 */
object ArtworkColorExtractor {

    @ColorInt
    fun extractAmbientBase(drawable: Drawable?, @ColorInt fallback: Int = 0xFF141824.toInt()): Int {
        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return fallback
        return extractAmbientBase(bitmap, fallback)
    }

    @ColorInt
    fun extractAmbientBase(bitmap: Bitmap, @ColorInt fallback: Int = 0xFF141824.toInt()): Int {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return fallback
        val sample = bitmap.scale(18, 18, filter = false)
        var weightedR = 0f
        var weightedG = 0f
        var weightedB = 0f
        var totalWeight = 0f
        val hsv = FloatArray(3)

        for (y in 0 until sample.height) {
            for (x in 0 until sample.width) {
                val pixel = sample.getPixel(x, y)
                if (Color.alpha(pixel) < 128) continue
                Color.colorToHSV(pixel, hsv)
                val saturation = hsv[1]
                val brightness = hsv[2]
                // Favor colorful mid-bright regions over washed-out white or pure black
                val brightnessBias = if (brightness in 0.12f..0.88f) 1.2f else 0.35f
                val weight = (0.35f + saturation * 2.4f) * brightnessBias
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
        // Boost saturation gently and keep rich mid-dark luminosity so gradients stay vibrant and white text crisp
        hsv[1] = (hsv[1] * 1.24f).coerceIn(0.32f, 0.84f)
        hsv[2] = hsv[2].coerceIn(0.24f, 0.48f)
        return Color.HSVToColor(hsv)
    }
}
