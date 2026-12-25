package io.github.keplersj.selkie

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalWindowTest {
    @Test fun a_window_is_named_for_its_terminal_and_container() {
        assertEquals("bash · default", TerminalWindowActivity.windowTitle("bash", "default"))
        assertEquals("Terminal · dev", TerminalWindowActivity.windowTitle(" ", "dev"))
        assertEquals("Terminal", TerminalWindowActivity.windowTitle(null, null))
    }

    @org.junit.Test fun the_desktops_window_is_named_for_its_container() {
        org.junit.Assert.assertEquals("Desktop · work", DesktopWindowActivity.windowTitle("work"))
        org.junit.Assert.assertEquals("Desktop", DesktopWindowActivity.windowTitle(null))
        org.junit.Assert.assertEquals("Desktop", DesktopWindowActivity.windowTitle(" "))
    }
}
