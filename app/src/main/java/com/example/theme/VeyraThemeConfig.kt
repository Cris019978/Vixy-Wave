package com.example.theme

import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.example.R

/**
 * Veyra Team visual customization system for Vixy.
 * Anchored on Obsidian (#0A0908), Burgundy (#49111C), and Alabaster (#F2F4F3).
 */
enum class VeyraAccent(
    val id: String,
    val label: String,
    @ColorRes val colorRes: Int
) {
    SIGNAL_RED("signal_red", "Burdeos", R.color.veyra_accent_signal_red),
    AMBER_PULSE("amber_pulse", "Ámbar", R.color.veyra_accent_amber_pulse),
    ACID_LIME("acid_lime", "Lima", R.color.veyra_accent_acid_lime),
    ICE_CYAN("ice_cyan", "Cian", R.color.veyra_accent_ice_cyan),
    MONO_WHITE("mono_white", "Alabastro", R.color.veyra_accent_mono_white);

    companion object {
        fun fromId(id: String?): VeyraAccent =
            entries.firstOrNull { it.id == id } ?: SIGNAL_RED
    }
}

enum class VeyraSurfaceMode(
    val id: String,
    @ColorRes val backgroundRes: Int,
    @ColorRes val elevatedSurfaceRes: Int
) {
    OLED_BLACK("oled_black", R.color.vixy_pure_black, R.color.vixy_carbon_surface),
    CARBON_CONTRAST("carbon_contrast", R.color.vixy_carbon_surface, R.color.vixy_elevated_surface);

    companion object {
        fun fromId(id: String?): VeyraSurfaceMode =
            entries.firstOrNull { it.id == id } ?: OLED_BLACK
    }
}

enum class ProgressVisualStyle(val id: String, val labelEs: String) {
    MINIMAL_LINE("minimal_line", "Línea"),
    DOT_MATRIX("dot_matrix", "Puntos"),
    ORGANIC_WAVE("organic_wave", "Onda");

    companion object {
        fun fromId(id: String?): ProgressVisualStyle =
            entries.firstOrNull { it.id == id } ?: ORGANIC_WAVE
    }
}

enum class VeyraDisplayMode(val id: String) {
    NORMAL("normal"),
    FULLSCREEN("fullscreen");

    companion object {
        fun fromId(id: String?): VeyraDisplayMode =
            entries.firstOrNull { it.id == id } ?: NORMAL
    }
}

enum class ArtworkDisplayStyle(val id: String) {
    PHOTO_AMBIENT("photo_ambient"),
    EXPANDED_75_FADE("expanded_75_fade");

    companion object {
        fun fromId(id: String?): ArtworkDisplayStyle =
            entries.firstOrNull { it.id == id } ?: PHOTO_AMBIENT
    }
}

enum class PlayerVisualStyle(val id: String) {
    STYLE_ONE_IMMERSIVE("style_one_immersive"),
    STYLE_TWO_MODULAR("style_two_modular");

    companion object {
        fun fromId(id: String?): PlayerVisualStyle =
            entries.firstOrNull { it.id == id } ?: STYLE_ONE_IMMERSIVE
    }
}

data class VeyraThemeState(
    val accent: VeyraAccent = VeyraAccent.SIGNAL_RED,
    val surfaceMode: VeyraSurfaceMode = VeyraSurfaceMode.OLED_BLACK,
    val progressStyle: ProgressVisualStyle = ProgressVisualStyle.ORGANIC_WAVE,
    val displayMode: VeyraDisplayMode = VeyraDisplayMode.NORMAL,
    val artworkStyle: ArtworkDisplayStyle = ArtworkDisplayStyle.PHOTO_AMBIENT,
    val playerStyle: PlayerVisualStyle = PlayerVisualStyle.STYLE_ONE_IMMERSIVE
)

data class VeyraResolvedColors(
    @ColorInt val background: Int,
    @ColorInt val elevatedSurface: Int,
    @ColorInt val hairline: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val textSecondary: Int,
    @ColorInt val accent: Int,
    @ColorInt val deepAccent: Int,
    @ColorInt val onAccent: Int,
    @ColorInt val trackInactive: Int,
    @ColorInt val trackBuffer: Int
)

object VeyraThemeResolver {
    fun resolve(context: Context, state: VeyraThemeState): VeyraResolvedColors {
        val accentColor = ContextCompat.getColor(context, state.accent.colorRes)
        val deepAccent = if (state.accent == VeyraAccent.SIGNAL_RED) {
            ContextCompat.getColor(context, R.color.vixy_burgundy_deep)
        } else {
            Color.rgb(
                (Color.red(accentColor) * 0.45f).toInt().coerceIn(0, 255),
                (Color.green(accentColor) * 0.45f).toInt().coerceIn(0, 255),
                (Color.blue(accentColor) * 0.45f).toInt().coerceIn(0, 255)
            )
        }
        val pureBlack = ContextCompat.getColor(context, R.color.vixy_pure_black)
        return VeyraResolvedColors(
            background = ContextCompat.getColor(context, state.surfaceMode.backgroundRes),
            elevatedSurface = ContextCompat.getColor(context, state.surfaceMode.elevatedSurfaceRes),
            hairline = ContextCompat.getColor(context, R.color.vixy_hairline_border),
            textPrimary = ContextCompat.getColor(context, R.color.vixy_text_primary),
            textSecondary = ContextCompat.getColor(context, R.color.vixy_text_secondary),
            accent = accentColor,
            deepAccent = deepAccent,
            onAccent = pureBlack,
            trackInactive = ContextCompat.getColor(context, R.color.vixy_track_inactive),
            trackBuffer = ContextCompat.getColor(context, R.color.vixy_track_buffer)
        )
    }
}

object VeyraTimeFormatter {
    fun formatElapsed(ms: Long): String {
        val safeSec = (ms.coerceAtLeast(0L) / 1000L)
        val hours = safeSec / 3600L
        val minutes = (safeSec % 3600L) / 60L
        val seconds = safeSec % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatRemaining(positionMs: Long, durationMs: Long): String {
        if (durationMs <= 0L) return "-00:00"
        val remaining = (durationMs - positionMs).coerceAtLeast(0L)
        return "-${formatElapsed(remaining)}"
    }
}
