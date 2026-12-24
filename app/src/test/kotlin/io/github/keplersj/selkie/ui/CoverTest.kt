package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverTest {
    @Test fun only_a_small_whole_display_is_a_cover_screen() {
        assertTrue(Cover.isCover(360, 374, multiWindow = false))
        assertTrue(Cover.isCover(410, 340, multiWindow = false))
        // The smallest phones, an ordinary phone, a phone on its side, a tablet.
        assertFalse(Cover.isCover(320, 568, multiWindow = false))
        assertFalse(Cover.isCover(411, 891, multiWindow = false))
        assertFalse(Cover.isCover(891, 411, multiWindow = false))
        assertFalse(Cover.isCover(1280, 800, multiWindow = false))
        // Half of a phone's screen in split screen is small, and is not a cover screen.
        assertFalse(Cover.isCover(360, 374, multiWindow = true))
        assertFalse(Cover.isCover(0, 0, multiWindow = false))
    }

    @Test fun a_container_says_what_is_running_and_that_a_desktop_is_hidden() {
        assertEquals("Desktop hidden · 2 terminals", Cover.summary(ContainerSummary("default", null, 2, true)))
        assertEquals("1 terminal", Cover.summary(ContainerSummary("dev", null, 1, false)))
        assertEquals("Desktop hidden", Cover.summary(ContainerSummary("dev", null, 0, true)))
        assertEquals("Not running", Cover.summary(ContainerSummary("dev", null, 0, false)))
        assertEquals("Selkie · 2 running", Cover.title(2))
        assertEquals("Selkie", Cover.title(0))
    }
}
