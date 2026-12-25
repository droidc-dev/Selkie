package io.github.keplersj.selkie.wear

import io.github.keplersj.selkie.watch.WatchRootRequest
import io.github.keplersj.selkie.wear.RootNotice.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootNoticeTest {
    private val a = WatchRootRequest("dev", 1, "sudo dnf install x")
    private val b = WatchRootRequest("dev", 2, "sudo reboot")

    @Test fun eachRequestIsToldOfOnce() {
        assertEquals(Action.Tell(a, 0), RootNotice.decide(listOf(a), emptySet(), appOpen = false))
        assertNull(RootNotice.decide(listOf(a), setOf("dev" to 1L), appOpen = false))
        assertEquals(Action.Tell(b, 1), RootNotice.decide(listOf(a, b), setOf("dev" to 1L), appOpen = false))
    }

    @Test fun settledOrOnScreenThereIsNoNotice() {
        assertEquals(Action.Clear, RootNotice.decide(emptyList(), setOf("dev" to 1L), appOpen = false))
        assertEquals(Action.Clear, RootNotice.decide(listOf(a), emptySet(), appOpen = true))
    }
}
