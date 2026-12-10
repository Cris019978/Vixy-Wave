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

data class MiniPlayerDynamicPalette(
    @ColorInt val containerStart: Int,
    @ColorInt val containerEnd: Int,
    @ColorInt val borderColor: Int,
    @ColorInt val titleColor: Int,
    @ColorInt val subtitleColor: Int,
    @ColorInt val controlIconColor: Int,
    @ColorInt val playCircleFill: Int,
    @ColorInt val playCircleIcon: Int
)

data class SimpleAdaptiveTheme(
    @ColorInt val background: Int,
    @ColorInt val cardSurface: Int,
    @ColorInt val pillSurface: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val textSecondary: Int,
    @ColorInt val dividerColor: Int,
    val isLightSurface: Boolean
)

object ArtworkColorExtractor {

    const val DEFAULT_STYLE4_PLAY_BUTTON_COLOR = 0xFFF2F4F3.toInt()

    val DEFAULT_HARMONIA_THEME = SimpleAdaptiveTheme(
        background = 0xFF232825.toInt(),
        cardSurface = 0x1EFFFFFF,
        pillSurface = 0x26FFFFFF,
        textPrimary = 0xFFF5F7F6.toInt(),
        textSecondary = 0xB3F5F7F6.toInt(),
        dividerColor = 0x24FFFFFF,
        isLightSurface = false
    )

    val DEFAULT_AMBIENT_THEME = SimpleAdaptiveTheme(
        background = 0xFF313936.toInt(),
        cardSurface = 0x22FFFFFF,
        pillSurface = 0x28FFFFFF,
        textPrimary = 0xFFF7F9F8.toInt(),
        textSecondary = 0xB8F7F9F8.toInt(),
        dividerColor = 0x28FFFFFF,
        isLightSurface = false
    )

    val DEFAULT_PALETTE = ArtworkAmbientPalette(
        ambientBase = 0xFF28192E.toInt(),
        ambientMid = 0xFF1A1120.toInt(),
        ambientBottom = 0xFF0E0912.toInt()
    )

    fun extractSimpleAdaptiveTheme(
        palette: ArtworkAmbientPalette?,
        isAmbientMode: Boolean = false
    ): SimpleAdaptiveTheme {
        val fallback = if (isAmbientMode) DEFAULT_AMBIENT_THEME else DEFAULT_HARMONIA_THEME
        if (palette == null || palette == DEFAULT_PALETTE) {
            return fallback
        }
        val hsv = FloatArray(3)
        Color.colorToHSV(palette.ambientBase, hsv)
        val hue = hsv[0]
        val rawSat = hsv[1]
        val bgColor = if (isAmbientMode) {
            val sat = if (rawSat < 0.08f) rawSat else (rawSat * 0.62f).coerceIn(0.14f, 0.44f)
            val value = (hsv[2] * 0.92f).coerceIn(0.24f, 0.46f)
            Color.HSVToColor(floatArrayOf(hue, sat, value))
        } else {
            // Simple matte Harmonia backdrop: low-saturation dark tint derived smoothly from cover
            val sat = if (rawSat < 0.06f) rawSat else (rawSat * 0.42f).coerceIn(0.10f, 0.28f)
            val value = (hsv[2] * 0.56f).coerceIn(0.14f, 0.24f)
            Color.HSVToColor(floatArrayOf(hue, sat, value))
        }

        val lum = (0.299 * Color.red(bgColor) +
            0.587 * Color.green(bgColor) +
            0.114 * Color.blue(bgColor)) / 255.0
        val isLight = lum > 0.64

        return if (isLight) {
            SimpleAdaptiveTheme(
                background = bgColor,
                cardSurface = 0x16000000,
                pillSurface = 0x1E000000,
                textPrimary = 0xFF141615.toInt(),
                textSecondary = 0xA8141615.toInt(),
                dividerColor = 0x1F000000,
                isLightSurface = true
            )
        } else {
            SimpleAdaptiveTheme(
                background = bgColor,
                cardSurface = 0x1CFFFFFF,
                pillSurface = 0x26FFFFFF,
                textPrimary = 0xFFF5F7F6.toInt(),
                textSecondary = 0xB3F5F7F6.toInt(),
                dividerColor = 0x22FFFFFF,
                isLightSurface = false
            )
        }
    }

    @ColorInt
    fun extractStyle4PlayButtonColor(palette: ArtworkAmbientPalette?): Int {
        if (palette == null || palette == DEFAULT_PALETTE) {
            return DEFAULT_STYLE4_PLAY_BUTTON_COLOR
        }
        val hsv = FloatArray(3)
        Color.colorToHSV(palette.ambientBase, hsv)
        if (hsv[1] < 0.08f) {
            return DEFAULT_STYLE4_PLAY_BUTTON_COLOR
        }
        hsv[1] = (hsv[1] * 0.56f).coerceIn(0.22f, 0.44f)
        hsv[2] = 0.94f
        return Color.HSVToColor(hsv)
    }

    val DEFAULT_MINI_PALETTE_DARK = MiniPlayerDynamicPalette(
        containerStart = 0xFF2E3431.toInt(),
        containerEnd = 0xFF222725.toInt(),
        borderColor = 0x2EEEF3F1.toInt(),
        titleColor = 0xFFF3F6F4.toInt(),
        subtitleColor = 0xFFC0C9C5.toInt(),
        controlIconColor = 0xFFECEFED.toInt(),
        playCircleFill = 0xFFE5EAE7.toInt(),
        playCircleIcon = 0xFF121514.toInt()
    )

    val DEFAULT_MINI_PALETTE_LIGHT = MiniPlayerDynamicPalette(
        containerStart = 0xFFE7ECEA.toInt(),
        containerEnd = 0xFFD9E1DE.toInt(),
        borderColor = 0x260E1210.toInt(),
        titleColor = 0xFF111513.toInt(),
        subtitleColor = 0xFF4B5551.toInt(),
        controlIconColor = 0xFF151917.toInt(),
        playCircleFill = 0xFF161A18.toInt(),
        playCircleIcon = 0xFFF5F7F6.toInt()
    )

    fun extractMiniPlayerPalettes(
        drawable: Drawable?
    ): Pair<MiniPlayerDynamicPalette, MiniPlayerDynamicPalette> {
        val bitmap = (drawable as? BitmapDrawable)?.bitmap
            ?: return DEFAULT_MINI_PALETTE_DARK to DEFAULT_MINI_PALETTE_LIGHT
        return extractMiniPlayerPalettes(bitmap)
    }

    fun extractMiniPlayerPalettes(
        bitmap: Bitmap
    ): Pair<MiniPlayerDynamicPalette, MiniPlayerDynamicPalette> {
        val base = extractAmbientBase(bitmap, DEFAULT_MINI_PALETTE_DARK.containerStart)
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)

        val hue = hsv[0]
        val sat = if (hsv[1] < 0.08f) hsv[1] else hsv[1].coerceIn(0.12f, 0.56f)

        val darkStart = Color.HSVToColor(floatArrayOf(hue, sat * 0.85f, (hsv[2] * 0.72f).coerceIn(0.20f, 0.34f)))
        val darkEnd = Color.HSVToColor(floatArrayOf(hue, sat * 0.90f, (hsv[2] * 0.52f).coerceIn(0.14f, 0.25f)))
        val darkBorder = Color.HSVToColor(92, floatArrayOf(hue, (sat * 0.45f).coerceIn(0f, 0.35f), 0.78f))
        val darkPlayFill = Color.HSVToColor(floatArrayOf(hue, (sat * 0.16f).coerceIn(0f, 0.14f), 0.92f))

        val darkPalette = MiniPlayerDynamicPalette(
            containerStart = darkStart,
            containerEnd = darkEnd,
            borderColor = darkBorder,
            titleColor = 0xFFF5F8F6.toInt(),
            subtitleColor = 0xFFC7D0CC.toInt(),
            controlIconColor = 0xFFF0F4F2.toInt(),
            playCircleFill = darkPlayFill,
            playCircleIcon = 0xFF111514.toInt()
        )

        val lightStart = Color.HSVToColor(floatArrayOf(hue, (sat * 0.32f).coerceIn(0f, 0.28f), 0.93f))
        val lightEnd = Color.HSVToColor(floatArrayOf(hue, (sat * 0.40f).coerceIn(0f, 0.34f), 0.87f))
        val lightBorder = Color.HSVToColor(58, floatArrayOf(hue, (sat * 0.50f).coerceIn(0f, 0.40f), 0.30f))
        val lightPlayFill = Color.HSVToColor(floatArrayOf(hue, (sat * 0.42f).coerceIn(0f, 0.35f), 0.18f))

        val lightPalette = MiniPlayerDynamicPalette(
            containerStart = lightStart,
            containerEnd = lightEnd,
            borderColor = lightBorder,
            titleColor = 0xFF111513.toInt(),
            subtitleColor = 0xFF47514D.toInt(),
            controlIconColor = 0xFF141816.toInt(),
            playCircleFill = lightPlayFill,
            playCircleIcon = 0xFFF5F7F6.toInt()
        )

        return darkPalette to lightPalette
    }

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
