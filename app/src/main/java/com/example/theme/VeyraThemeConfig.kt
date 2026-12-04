package com.example.theme

import android.content.Context
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.example.R

/**
 * Veyra Team visual customization system for Vixy.
 * Pairs a pure OLED black / high-contrast dark foundation with configurable
 * industrial signal accents and selectable custom progress indicators.
 */
enum class VeyraAccent(
    val id: String,
    val label: String,
    @ColorRes val colorRes: Int
) {
    SIGNAL_RED("signal_red", "Signal Red", R.color.veyra_accent_signal_red),
    AMBER_PULSE("amber_pulse", "Amber Pulse", R.color.veyra_accent_amber_pulse),
    ACID_LIME("acid_lime", "Acid Lime", R.color.veyra_accent_acid_lime),
    ICE_CYAN("ice_cyan", "Ice Cyan", R.color.veyra_accent_ice_cyan),
    MONO_WHITE("mono_white", "Mono White", R.color.veyra_accent_mono_white);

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

enum class ProgressVisualStyle(val id: String) {
    MINIMAL_LINE("minimal_line"),
    DOT_MATRIX("dot_matrix"),
    ORGANIC_WAVE("organic_wave");

    companion object {
        fun fromId(id: String?): ProgressVisualStyle =
            entries.firstOrNull { it.id == id } ?: MINIMAL_LINE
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

data class VeyraThemeState(
    val accent: VeyraAccent = VeyraAccent.SIGNAL_RED,
    val surfaceMode: VeyraSurfaceMode = VeyraSurfaceMode.OLED_BLACK,
    val progressStyle: ProgressVisualStyle = ProgressVisualStyle.MINIMAL_LINE,
    val displayMode: VeyraDisplayMode = VeyraDisplayMode.NORMAL,
    val artworkStyle: ArtworkDisplayStyle = ArtworkDisplayStyle.PHOTO_AMBIENT
)

data class VeyraResolvedColors(
    @ColorInt val background: Int,
    @ColorInt val elevatedSurface: Int,
    @ColorInt val hairline: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val textSecondary: Int,
    @ColorInt val accent: Int,
    @ColorInt val onAccent: Int,
    @ColorInt val trackInactive: Int,
    @ColorInt val trackBuffer: Int
)

object VeyraThemeResolver {
    fun resolve(context: Context, state: VeyraThemeState): VeyraResolvedColors {
        val accentColor = ContextCompat.getColor(context, state.accent.colorRes)
        val pureBlack = ContextCompat.getColor(context, R.color.vixy_pure_black)
        return VeyraResolvedColors(
            background = ContextCompat.getColor(context, state.surfaceMode.backgroundRes),
            elevatedSurface = ContextCompat.getColor(context, state.surfaceMode.elevatedSurfaceRes),
            hairline = ContextCompat.getColor(context, R.color.vixy_hairline_border),
            textPrimary = ContextCompat.getColor(context, R.color.vixy_text_primary),
            textSecondary = ContextCompat.getColor(context, R.color.vixy_text_secondary),
            accent = accentColor,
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
