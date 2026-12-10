package com.example.theme

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.example.R

/**
 * Veyra Team visual customization system for Vixy.
 * Supports Dark, Light, and Auto themes, 8 accent swatches, dynamic backgrounds,
 * reduced animations, LRC lyrics toggle, and player visual styles.
 */
enum class VeyraAccent(
    val id: String,
    val label: String,
    @ColorRes val colorRes: Int
) {
    SIGNAL_RED("signal_red", "Burdeos", R.color.veyra_accent_signal_red),
    MONO_WHITE("mono_white", "Alabastro", R.color.veyra_accent_mono_white),
    COBALT_BLUE("cobalt_blue", "Azul", R.color.veyra_accent_cobalt_blue),
    ACID_LIME("acid_lime", "Verde", R.color.veyra_accent_acid_lime),
    AMBER_PULSE("amber_pulse", "Ámbar", R.color.veyra_accent_amber_pulse),
    ICE_CYAN("ice_cyan", "Cian", R.color.veyra_accent_ice_cyan),
    VIOLET_PULSE("violet_pulse", "Violeta", R.color.veyra_accent_violet),
    CORAL_ROSE("coral_rose", "Coral", R.color.veyra_accent_coral);

    companion object {
        fun fromId(id: String?): VeyraAccent =
            entries.firstOrNull { it.id == id } ?: SIGNAL_RED
    }
}

enum class VeyraThemeMode(val id: String, val labelEs: String) {
    LIGHT("light", "Tema claro"),
    DARK("dark", "Tema oscuro"),
    AUTO("auto", "Automático");

    companion object {
        fun fromId(id: String?): VeyraThemeMode =
            entries.firstOrNull { it.id == id } ?: DARK
    }
}

enum class VeyraSurfaceMode(
    val id: String,
    @ColorRes val backgroundRes: Int,
    @ColorRes val elevatedSurfaceRes: Int
) {
    OLED_BLACK("oled_black", R.color.vixy_pure_black, R.color.vixy_soft_card_surface),
    CARBON_CONTRAST("carbon_contrast", R.color.vixy_carbon_surface, R.color.vixy_soft_card_elevated);

    companion object {
        fun fromId(id: String?): VeyraSurfaceMode =
            entries.firstOrNull { it.id == id } ?: OLED_BLACK
    }
}

enum class ProgressVisualStyle(val id: String, val labelEs: String) {
    MINIMAL_LINE("minimal_line", "Línea"),
    DOT_MATRIX("dot_matrix", "Puntos"),
    ORGANIC_WAVE("organic_wave", "Onda"),
    PILL_CAPSULE("pill_capsule", "Pastilla");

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
    STYLE_TWO_MODULAR("style_two_modular"),
    STYLE_THREE_CAPSULE("style_three_capsule"),
    STYLE_FOUR_TECHNICAL("style_four_technical"),
    STYLE_FIVE_HARMONIA("style_five_harmonia");

    companion object {
        fun fromId(id: String?): PlayerVisualStyle =
            entries.firstOrNull { it.id == id } ?: STYLE_ONE_IMMERSIVE
    }
}

enum class HarmoniaVisualizerStyle(val id: String, val labelEs: String) {
    ARMONIA("armonia", "Armonía"),
    REBOTE("rebote", "Rebote"),
    ASCENSO("ascenso", "Ascenso"),
    FLUJO("flujo", "Flujo");

    companion object {
        fun fromId(id: String?): HarmoniaVisualizerStyle =
            entries.firstOrNull { it.id == id } ?: REBOTE
    }
}

enum class NavBarVisualStyle(val id: String) {
    WIREFRAME_CLASSIC("wireframe_classic"),
    FLOATING_PILL("floating_pill");

    companion object {
        fun fromId(id: String?): NavBarVisualStyle =
            entries.firstOrNull { it.id == id } ?: FLOATING_PILL
    }
}

enum class MiniPlayerVisualStyle(val id: String) {
    CLASSIC_BAR("classic_bar"),
    CAPSULE_TRANSPORT("capsule_transport");

    companion object {
        fun fromId(id: String?): MiniPlayerVisualStyle =
            entries.firstOrNull { it.id == id } ?: CAPSULE_TRANSPORT
    }
}

data class VeyraThemeState(
    val accent: VeyraAccent = VeyraAccent.SIGNAL_RED,
    val themeMode: VeyraThemeMode = VeyraThemeMode.DARK,
    val surfaceMode: VeyraSurfaceMode = VeyraSurfaceMode.OLED_BLACK,
    val progressStyle: ProgressVisualStyle = ProgressVisualStyle.ORGANIC_WAVE,
    val displayMode: VeyraDisplayMode = VeyraDisplayMode.NORMAL,
    val artworkStyle: ArtworkDisplayStyle = ArtworkDisplayStyle.PHOTO_AMBIENT,
    val playerStyle: PlayerVisualStyle = PlayerVisualStyle.STYLE_ONE_IMMERSIVE,
    val navBarStyle: NavBarVisualStyle = NavBarVisualStyle.FLOATING_PILL,
    val miniPlayerStyle: MiniPlayerVisualStyle = MiniPlayerVisualStyle.CAPSULE_TRANSPORT,
    val miniPlayerDynamicPalette: Boolean = true,
    val dynamicBackground: Boolean = true,
    val reduceAnimations: Boolean = false,
    val syncLyricsEnabled: Boolean = true,
    val harmoniaVisualizerEnabled: Boolean = true,
    val harmoniaVisualizerStyle: HarmoniaVisualizerStyle = HarmoniaVisualizerStyle.REBOTE,
    val harmoniaLyricsAutoScroll: Boolean = true,
    val userName: String = "Usuario"
)

data class VeyraResolvedColors(
    val isLightTheme: Boolean,
    @ColorInt val background: Int,
    @ColorInt val elevatedSurface: Int,
    @ColorInt val cardElevated: Int,
    @ColorInt val hairline: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val textSecondary: Int,
    @ColorInt val textMuted: Int,
    @ColorInt val accent: Int,
    @ColorInt val deepAccent: Int,
    @ColorInt val onAccent: Int,
    @ColorInt val trackInactive: Int,
    @ColorInt val trackBuffer: Int,
    @ColorInt val navBarBackground: Int
)

object VeyraThemeResolver {
    fun resolve(context: Context, state: VeyraThemeState): VeyraResolvedColors {
        val systemNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val useLight = when (state.themeMode) {
            VeyraThemeMode.LIGHT -> true
            VeyraThemeMode.DARK -> false
            VeyraThemeMode.AUTO -> !systemNight
        }

        val rawAccent = ContextCompat.getColor(context, state.accent.colorRes)
        val accentColor = if (useLight && state.accent == VeyraAccent.MONO_WHITE) {
            ContextCompat.getColor(context, R.color.vixy_light_text_primary)
        } else {
            rawAccent
        }

        val deepAccent = if (state.accent == VeyraAccent.SIGNAL_RED) {
            ContextCompat.getColor(context, R.color.vixy_burgundy_deep)
        } else {
            Color.rgb(
                (Color.red(accentColor) * 0.45f).toInt().coerceIn(0, 255),
                (Color.green(accentColor) * 0.45f).toInt().coerceIn(0, 255),
                (Color.blue(accentColor) * 0.45f).toInt().coerceIn(0, 255)
            )
        }

        val luminance = (0.299 * Color.red(accentColor) +
            0.587 * Color.green(accentColor) +
            0.114 * Color.blue(accentColor)) / 255.0
        val onAccent = if (luminance > 0.62) Color.BLACK else Color.WHITE

        return if (useLight) {
            VeyraResolvedColors(
                isLightTheme = true,
                background = ContextCompat.getColor(context, R.color.vixy_light_bg),
                elevatedSurface = ContextCompat.getColor(context, R.color.vixy_light_card),
                cardElevated = ContextCompat.getColor(context, R.color.vixy_light_elevated),
                hairline = ContextCompat.getColor(context, R.color.vixy_light_border),
                textPrimary = ContextCompat.getColor(context, R.color.vixy_light_text_primary),
                textSecondary = ContextCompat.getColor(context, R.color.vixy_light_text_secondary),
                textMuted = ContextCompat.getColor(context, R.color.vixy_light_text_muted),
                accent = accentColor,
                deepAccent = deepAccent,
                onAccent = onAccent,
                trackInactive = 0x260A0908,
                trackBuffer = 0x440A0908,
                navBarBackground = 0xF8FFFFFF.toInt()
            )
        } else {
            VeyraResolvedColors(
                isLightTheme = false,
                background = ContextCompat.getColor(context, state.surfaceMode.backgroundRes),
                elevatedSurface = ContextCompat.getColor(context, state.surfaceMode.elevatedSurfaceRes),
                cardElevated = ContextCompat.getColor(context, R.color.vixy_soft_card_elevated),
                hairline = ContextCompat.getColor(context, R.color.vixy_hairline_border),
                textPrimary = ContextCompat.getColor(context, R.color.vixy_text_primary),
                textSecondary = ContextCompat.getColor(context, R.color.vixy_text_secondary),
                textMuted = ContextCompat.getColor(context, R.color.vixy_text_muted),
                accent = accentColor,
                deepAccent = deepAccent,
                onAccent = onAccent,
                trackInactive = ContextCompat.getColor(context, R.color.vixy_track_inactive),
                trackBuffer = ContextCompat.getColor(context, R.color.vixy_track_buffer),
                navBarBackground = 0xFA0E0E10.toInt()
            )
        }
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
