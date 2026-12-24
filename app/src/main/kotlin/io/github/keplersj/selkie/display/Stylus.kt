package io.github.keplersj.selkie.display

import kotlin.math.cos
import kotlin.math.sin

/** A stylus on the desktop, as the compositor's tablet tool takes it (pressure and tilt for drawing apps). */
object Stylus {
    const val HOVER = 0
    const val DOWN = 1
    const val MOVE = 2
    const val UP = 3
    const val OUT = 4

    /**
     * Android's tilt (radians from upright) and orientation (radians clockwise from "up" on screen)
     * as degrees of lean along x (positive to the right) and y (positive towards the person).
     */
    fun tilt(tilt: Float, orientation: Float): Pair<Float, Float> {
        val degrees = Math.toDegrees(tilt.toDouble()).coerceIn(0.0, 90.0)
        return (sin(orientation.toDouble()) * degrees).toFloat() to (-cos(orientation.toDouble()) * degrees).toFloat()
    }
}
