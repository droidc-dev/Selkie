package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

class SessionEndedTest {
    @Test fun says_which_session_closed_and_when() {
        assertEquals("GNOME in default closed by itself at 14:02, without an error.",
            sessionEndedText("GNOME", "default", 1_763_474_520_000, ZoneOffset.UTC))
        assertEquals("The session in work closed by itself at 07:02, without an error.",
            sessionEndedText(null, "work", 1_763_474_520_000, ZoneId.of("America/Denver")))
    }
}
