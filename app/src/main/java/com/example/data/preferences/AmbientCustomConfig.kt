package com.example.data.preferences

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.example.R

enum class AmbientAction(
    val code: String,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int
) {
    NONE("no", R.string.ambient_action_none, R.drawable.ic_close),
    PLAY_PAUSE("pp", R.string.ambient_action_play_pause, R.drawable.ic_play),
    NEXT_TRACK("nx", R.string.ambient_action_next, R.drawable.ic_skip_next),
    PREV_TRACK("pv", R.string.ambient_action_prev, R.drawable.ic_skip_previous),
    TOGGLE_EQ("eq", R.string.ambient_action_eq, R.drawable.ic_graphic_eq),
    TOGGLE_LYRICS("ly", R.string.ambient_action_lyrics, R.drawable.ic_lyrics),
    TOGGLE_FAVORITE("fv", R.string.ambient_action_favorite, R.drawable.ic_heart_outline),
    TOGGLE_CROSSFADE("xf", R.string.ambient_action_crossfade, R.drawable.ic_crossfade),
    SEEK_FORWARD_10("fw", R.string.ambient_action_seek_fwd, R.drawable.ic_forward_10),
    SEEK_BACK_10("bw", R.string.ambient_action_seek_back, R.drawable.ic_replay_10),
    TOGGLE_SHUFFLE("sh", R.string.ambient_action_shuffle, R.drawable.ic_shuffle),
    VOLUME_UP("vu", R.string.ambient_action_vol_up, R.drawable.ic_volume_up),
    VOLUME_DOWN("vd", R.string.ambient_action_vol_down, R.drawable.ic_volume_down),
    EXIT_AMBIENT("ex", R.string.ambient_action_exit, R.drawable.ic_screen_rotation);

    companion object {
        fun fromCode(code: String?): AmbientAction =
            entries.firstOrNull { it.code == code } ?: NONE
    }
}

enum class AmbientElementId(
    val code: String,
    @StringRes val titleRes: Int,
    @DrawableRes val iconRes: Int,
    val supportsActions: Boolean = true
) {
    CURRENT_DISC("cd", R.string.ambient_el_current_disc, R.drawable.ic_album, true),
    NEXT_DISC("nd", R.string.ambient_el_next_disc, R.drawable.ic_skip_next, true),
    TOP_HEADER("hd", R.string.ambient_el_header, R.drawable.ic_music_note, true),
    TIME_BAR("tb", R.string.ambient_el_time_bar, R.drawable.ic_waves, false),
    LYRICS("ly", R.string.ambient_el_lyrics, R.drawable.ic_lyrics, true),
    FAVORITE_BTN("fv", R.string.ambient_el_favorite_btn, R.drawable.ic_heart_filled, true),
    EXIT_BTN("ex", R.string.ambient_el_exit_btn, R.drawable.ic_screen_rotation, true),
    EXTRA_ACTION_BTN("dj", R.string.ambient_el_extra_btn, R.drawable.ic_tune, true);

    companion object {
        fun fromCode(code: String?): AmbientElementId? =
            entries.firstOrNull { it.code == code }
    }
}

enum class AmbientGestureSensitivity(
    val code: String,
    @StringRes val labelRes: Int,
    val touchSlopMultiplier: Float,
    val matchThreshold: Float
) {
    SENSITIVE("s", R.string.ambient_sens_sensitive, 0.72f, 0.56f),
    NORMAL("n", R.string.ambient_sens_normal, 1.0f, 0.66f),
    RELAXED("r", R.string.ambient_sens_relaxed, 1.35f, 0.75f);

    companion object {
        fun fromCode(code: String?): AmbientGestureSensitivity =
            entries.firstOrNull { it.code == code } ?: NORMAL
    }
}

enum class AmbientRingMode(
    val code: String,
    @StringRes val labelRes: Int
) {
    SEEK_SCRUB("sk", R.string.ambient_ring_seek),
    VOLUME_CONTROL("vl", R.string.ambient_ring_volume),
    NONE("no", R.string.ambient_ring_none);

    companion object {
        fun fromCode(code: String?): AmbientRingMode =
            entries.firstOrNull { it.code == code } ?: SEEK_SCRUB
    }
}

data class AmbientElementConfig(
    val xNorm: Float,
    val yNorm: Float,
    val scale: Float = 1.0f,
    val visible: Boolean = true,
    val primaryAction: AmbientAction = AmbientAction.NONE,
    val secondaryAction: AmbientAction = AmbientAction.NONE
) {
    fun clamped(): AmbientElementConfig = copy(
        xNorm = xNorm.coerceIn(0.05f, 0.95f),
        yNorm = yNorm.coerceIn(0.06f, 0.94f),
        scale = scale.coerceIn(0.65f, 1.45f)
    )
}

data class AmbientPoint(
    val x: Float,
    val y: Float
)

data class AmbientCustomGesture(
    val id: String,
    val name: String,
    val action: AmbientAction,
    val points: List<AmbientPoint>,
    val enabled: Boolean = true
)

data class AmbientCustomConfig(
    val elements: Map<AmbientElementId, AmbientElementConfig> = defaultElements(),
    val autoTiltPromptEnabled: Boolean = true,
    val autoEnterOnLandscape: Boolean = false,
    val portraitDoubleTapEnter: Boolean = true,
    val gestureSensitivity: AmbientGestureSensitivity = AmbientGestureSensitivity.NORMAL,
    val ringMode: AmbientRingMode = AmbientRingMode.SEEK_SCRUB,
    val headerDoubleTapAction: AmbientAction = AmbientAction.TOGGLE_EQ,
    val headerSwipeDownAction: AmbientAction = AmbientAction.TOGGLE_EQ,
    val discSwipeLeftAction: AmbientAction = AmbientAction.NEXT_TRACK,
    val discSwipeRightAction: AmbientAction = AmbientAction.PREV_TRACK,
    val lyricsTapAction: AmbientAction = AmbientAction.TOGGLE_LYRICS,
    val showTouchboxesInAmbient: Boolean = false,
    val customGestures: List<AmbientCustomGesture> = emptyList()
) {
    fun element(id: AmbientElementId): AmbientElementConfig =
        elements[id] ?: defaultElements().getValue(id)

    fun withUpdatedElement(id: AmbientElementId, transform: (AmbientElementConfig) -> AmbientElementConfig): AmbientCustomConfig {
        val current = element(id)
        val updated = transform(current).clamped()
        return copy(elements = elements + (id to updated))
    }

    val customizedCount: Int
        get() {
            val defaults = defaultElements()
            var count = customGestures.count { it.enabled }
            AmbientElementId.entries.forEach { id ->
                val cur = element(id)
                val def = defaults.getValue(id)
                if (cur != def) count++
            }
            if (!autoTiltPromptEnabled || autoEnterOnLandscape || !portraitDoubleTapEnter ||
                gestureSensitivity != AmbientGestureSensitivity.NORMAL ||
                ringMode != AmbientRingMode.SEEK_SCRUB ||
                headerDoubleTapAction != AmbientAction.TOGGLE_EQ ||
                headerSwipeDownAction != AmbientAction.TOGGLE_EQ ||
                discSwipeLeftAction != AmbientAction.NEXT_TRACK ||
                discSwipeRightAction != AmbientAction.PREV_TRACK ||
                lyricsTapAction != AmbientAction.TOGGLE_LYRICS ||
                showTouchboxesInAmbient
            ) {
                count++
            }
            return count
        }

    companion object {
        fun defaultElements(): Map<AmbientElementId, AmbientElementConfig> = mapOf(
            AmbientElementId.CURRENT_DISC to AmbientElementConfig(
                xNorm = 0.165f,
                yNorm = 0.50f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.PLAY_PAUSE,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.NEXT_DISC to AmbientElementConfig(
                xNorm = 0.895f,
                yNorm = 0.50f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.NEXT_TRACK,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.TOP_HEADER to AmbientElementConfig(
                xNorm = 0.50f,
                yNorm = 0.13f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.TOGGLE_EQ,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.TIME_BAR to AmbientElementConfig(
                xNorm = 0.50f,
                yNorm = 0.28f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.NONE,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.LYRICS to AmbientElementConfig(
                xNorm = 0.50f,
                yNorm = 0.64f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.TOGGLE_LYRICS,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.FAVORITE_BTN to AmbientElementConfig(
                xNorm = 0.665f,
                yNorm = 0.165f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.TOGGLE_FAVORITE,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.EXIT_BTN to AmbientElementConfig(
                xNorm = 0.945f,
                yNorm = 0.09f,
                scale = 1.0f,
                visible = true,
                primaryAction = AmbientAction.EXIT_AMBIENT,
                secondaryAction = AmbientAction.NONE
            ),
            AmbientElementId.EXTRA_ACTION_BTN to AmbientElementConfig(
                xNorm = 0.06f,
                yNorm = 0.09f,
                scale = 1.0f,
                visible = false,
                primaryAction = AmbientAction.TOGGLE_CROSSFADE,
                secondaryAction = AmbientAction.TOGGLE_EQ
            )
        )
    }
}
