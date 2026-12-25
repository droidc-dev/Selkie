package io.github.keplersj.selkie.display

import org.junit.Assert.assertEquals
import org.junit.Test

class StylusTest {
    @Test fun tilt_is_split_along_the_screens_axes_in_degrees() {
        val quarter = (Math.PI / 4).toFloat()
        val right = (Math.PI / 2).toFloat()
        // Upright: no lean either way.
        Stylus.tilt(0f, right).let { (x, y) -> assertEquals(0f, x, 0.01f); assertEquals(0f, y, 0.01f) }
        // Leaning 45 degrees, pointing up the screen.
        Stylus.tilt(quarter, 0f).let { (x, y) -> assertEquals(0f, x, 0.01f); assertEquals(-45f, y, 0.01f) }
        // Leaning 45 degrees, pointing right.
        Stylus.tilt(quarter, right).let { (x, y) -> assertEquals(45f, x, 0.01f); assertEquals(0f, y, 0.01f) }
        // Never past flat.
        Stylus.tilt(3f, right).let { (x, _) -> assertEquals(90f, x, 0.01f) }
    }
}
