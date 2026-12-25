package io.github.keplersj.selkie

import io.github.keplersj.selkie.service.DesktopState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopWindowTest {
    @Test
    fun aWindowOpenedToStartADesktopStays() {
        assertFalse(leavesWindowEmpty(wasActive = false, DesktopState.Stopped))
    }

    @Test
    fun aDesktopThatWasHereAndIsStoppedLeavesNothingToShow() {
        assertTrue(leavesWindowEmpty(wasActive = true, DesktopState.Stopped))
        assertFalse(leavesWindowEmpty(wasActive = true, DesktopState.Starting))
        assertFalse(leavesWindowEmpty(wasActive = true, DesktopState.Running(1280, 720)))
    }
}
