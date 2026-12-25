package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalTabTest {
    @Test
    fun anEndedShellSaysSoInsteadOfItsLastTitle() {
        assertEquals("harbor · selkie@harbor:/var/root", TerminalTab("harbor", "selkie@harbor:/var/root", home = true).label)
        assertEquals("harbor · ended", TerminalTab("harbor", "selkie@harbor:/var/root", home = true, ended = true).label)
    }

    @Test fun `the Terminal button skips a tab whose shell has ended`() {
        val tabs = listOf("monk", "harbor", "harbor")
        assertEquals(2, firstTerminalOf("harbor", tabs, running = listOf(true, false, true)))
        // only ended ones: none, so a new shell is opened
        assertEquals(null, firstTerminalOf("harbor", tabs, running = listOf(true, false, false)))
        assertEquals(1, firstTerminalOf("harbor", tabs))
    }
}
