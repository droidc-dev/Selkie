package dev.droidc.portal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RestartPolicyTest {
    @Test fun quickFailuresBackOffThenGiveUp() {
        val p = RestartPolicy(healthyMs = 10_000, maxQuick = 3, baseDelayMs = 1_000)
        assertEquals(1_000L, p.next(200))
        assertEquals(2_000L, p.next(200))
        assertEquals(4_000L, p.next(200))
        assertNull(p.next(200))
    }

    @Test fun aLongRunResetsTheCount() {
        val p = RestartPolicy(healthyMs = 10_000, maxQuick = 2, baseDelayMs = 500)
        assertEquals(500L, p.next(100))
        assertEquals(1_000L, p.next(100))
        // It played for a minute, then the guest's PipeWire restarted: start again right away.
        assertEquals(500L, p.next(60_000))
        assertEquals(1_000L, p.next(100))
        assertNull(p.next(100))
    }
}
