package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalTabTest {
    @Test
    fun anEndedShellSaysSoInsteadOfItsLastTitle() {
        assertEquals("harbor · selkie@harbor:/var/root", TerminalTab("harbor", "selkie@harbor:/var/root", home = true).label)
        assertEquals("harbor · ended", TerminalTab("harbor", "selkie@harbor:/var/root", home = true, ended = true).label)
    }
}
