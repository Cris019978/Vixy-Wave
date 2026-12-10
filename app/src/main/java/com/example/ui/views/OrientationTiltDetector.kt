package com.example.ui.views

import android.view.OrientationEventListener

/**
 * Hysteresis helper converting raw accelerometer orientation angle (0..359 deg) into
 * landscape/portrait state without jitter near 45 deg boundaries.
 */
object OrientationTiltDetector {

    enum class TiltZone {
        PORTRAIT,
        LANDSCAPE,
        NEUTRAL
    }

    fun classifyAngle(orientationDeg: Int): TiltZone {
        if (orientationDeg == OrientationEventListener.ORIENTATION_UNKNOWN || orientationDeg < 0) {
            return TiltZone.NEUTRAL
        }
        val norm = ((orientationDeg % 360) + 360) % 360
        return when {
            norm in 62..118 || norm in 242..298 -> TiltZone.LANDSCAPE
            norm <= 28 || norm >= 332 || norm in 152..208 -> TiltZone.PORTRAIT
            else -> TiltZone.NEUTRAL
        }
    }

    /**
     * Updates the current latched landscape flag with deadband hysteresis.
     */
    fun updateLandscapeLatch(currentlyLandscape: Boolean, orientationDeg: Int): Boolean {
        return when (classifyAngle(orientationDeg)) {
            TiltZone.LANDSCAPE -> true
            TiltZone.PORTRAIT -> false
            TiltZone.NEUTRAL -> currentlyLandscape
        }
    }
}
