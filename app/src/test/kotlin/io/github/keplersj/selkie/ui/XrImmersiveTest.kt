package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.platform.XrEye
import io.github.keplersj.selkie.platform.XrPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XrImmersiveTest {
    private fun eye(left: Float, right: Float, up: Float, down: Float) = XrEye(XrPose.IDENTITY, left, right, up, down)

    @Test fun `the picture covers what the eye sees`() {
        // 45 degrees to every side, half a metre away: a metre square.
        val square = xrViewSize(eye(-0.7853982f, 0.7853982f, 0.7853982f, -0.7853982f))
        assertEquals(1151.856f, square.width.value, 0.5f)
        assertEquals(1151.856f, square.height.value, 0.5f)
        // Twice as far, twice the size.
        assertEquals(2 * 1151.856f, xrViewSize(eye(-0.7853982f, 0.7853982f, 0.7853982f, -0.7853982f), distance = 1f).width.value, 1f)
        // An eye that sees further to one side: the centred picture reaches that far on both.
        val wide = xrViewSize(eye(-0.9f, 0.7f, 0.7f, -0.8f))
        assertEquals(xrViewSize(eye(-0.9f, 0.9f, 0.8f, -0.8f)), wide)
        // The signs don't matter, and no angle makes a picture without size or without end.
        assertEquals(square, xrViewSize(eye(0.7853982f, -0.7853982f, -0.7853982f, 0.7853982f)))
        assertTrue(xrViewSize(eye(0f, 0f, 0f, 0f)).width.value > 50f)
        assertTrue(xrViewSize(eye(-1.57f, 1.57f, 1.57f, -1.57f)).width.value < 8000f)
    }

    @Test fun `how long an app has run reads plainly`() {
        assertEquals("less than a minute", xrMinutes(0))
        assertEquals("12 min", xrMinutes(12))
        assertEquals("1 h 15 min", xrMinutes(75))
    }
}
