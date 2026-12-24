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

    @Test fun nearbyNetworksAreListedOnceStrongestFirst() {
        val s = io.github.keplersj.selkie.link.AndroidState
        fun n(ssid: String, level: Int, secured: Boolean) = io.github.keplersj.selkie.link.AndroidState.NearbyNetwork(ssid, level, secured)
        val (file, text) = s.wifiNearby(listOf(n("\"Cafe\"", 2, false), n("Home", 1, true), n("", 4, true),
            n("Home", 4, true), n("<unknown ssid>", 3, false), n("Tab\tby", 9, true)))
        assertEquals("wifi/nearby", file)
        assertEquals("4\tsecured\tTabby\n4\tsecured\tHome\n2\topen\tCafe", text)
        assertEquals(s.WIFI_NEARBY_MOST, s.wifiNearby(List(50) { n("net$it", 1, false) }).second.lines().size)
        assertEquals(true, s.wifiSecured("[WPA2-PSK-CCMP][ESS]"))
        assertEquals(true, s.wifiSecured("[RSN-SAE-CCMP][ESS]"))
        assertEquals(false, s.wifiSecured("[ESS]"))
        assertEquals(false, s.wifiSecured(null))
    }
}
