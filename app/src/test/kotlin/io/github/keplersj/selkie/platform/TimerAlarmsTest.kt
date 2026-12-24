package io.github.keplersj.selkie.platform

import io.github.keplersj.selkie.platform.TimerAlarms.Next
import org.junit.Assert.assertEquals
import org.junit.Test

class TimerAlarmsTest {
    @Test fun readsWhatTheManagerWrites() {
        assertEquals(Next(1_800_000_000, true), TimerAlarms.parse("1800000000 wake\n"))
        assertEquals(Next(1_800_000_000, false), TimerAlarms.parse("1800000000 sleep\n"))
        for (bad in listOf("", "soon wake", "1800000000", "1800000000 maybe", "-5 wake", "1 wake extra"))
            assertEquals(bad, null, TimerAlarms.parse(bad))
    }

    @Test fun ringsForTheEarliestTimerThatAskedToWake() {
        val now = 1_000L
        assertEquals(null, TimerAlarms.earliest(emptyList(), now))
        // A timer that didn't ask waits for the phone to be awake.
        assertEquals(null, TimerAlarms.earliest(listOf(Next(2_000, false)), now))
        assertEquals(3_000L, TimerAlarms.earliest(listOf(Next(2_000, false), Next(5_000, true), Next(3_000, true)), now))
        // One the manager hasn't run yet rings at once, not in the past.
        assertEquals(1_001L, TimerAlarms.earliest(listOf(Next(900, true)), now))
    }
}
