package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.trust.Trust.Choices
import io.github.keplersj.selkie.trust.Trust.Member
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustTextTest {
    private val pair = listOf(Member("default", true), Member("scratch", true))

    @Test fun names_read_as_a_sentence() {
        assertEquals("default", TrustText.names(listOf("default")))
        assertEquals("default and scratch", TrustText.names(listOf("default", "scratch")))
        assertEquals("a, b and c", TrustText.names(listOf("a", "b", "c")))
    }

    @Test fun the_switch_says_why_it_is_where_it_is() {
        assertEquals("On for every container. Both are from trusted publishers.", TrustText.groupSwitch(pair, Choices(group = true)))
        assertEquals("On. default is from a trusted publisher.", TrustText.groupSwitch(pair.take(1), Choices(group = true)))
        assertEquals("Off. Linux apps stay inside Selkie.", TrustText.groupSwitch(pair, Choices()))
        assertEquals("Off while dev has an image Selkie can't vouch for.",
            TrustText.groupSwitch(pair + Member("dev", false), Choices(group = true)))
        assertEquals("Off while dev and old have an image Selkie can't vouch for.",
            TrustText.groupSwitch(pair + Member("dev", false) + Member("old", null), Choices(group = true)))
    }

    @Test fun settings_sums_it_up() {
        assertEquals("Checking your images…", TrustText.summary(pair, Choices(group = true), loaded = false))
        assertEquals("Connected", TrustText.summary(pair, Choices(group = true), loaded = true))
        assertEquals("Not connected", TrustText.summary(pair, Choices(), loaded = true))
        assertEquals("Not connected", TrustText.summary(emptyList(), Choices(group = true), loaded = true))
        assertEquals("Off: dev is unsigned", TrustText.summary(pair + Member("dev", false), Choices(group = true), loaded = true))
    }

    @Test fun the_unsigned_question_names_who_loses() {
        assertNull(TrustText.unsignedEffect(null))
        assertTrue(TrustText.unsignedEffect(emptyList())!!.startsWith("While it is installed"))
        assertTrue(TrustText.unsignedEffect(listOf("default", "scratch"))!!.contains("default and scratch lose notifications"))
        assertTrue(TrustText.unsignedEffect(listOf("default"))!!.contains("default loses notifications"))
    }

    @org.junit.Test fun a_containers_access_says_where_it_stands_and_what_would_turn_each_part_on() {
        org.junit.Assert.assertEquals("work is unsigned, so nothing of Android's is shared with any container, default included.",
            AccessText.standing("default", io.github.keplersj.selkie.trust.TrustLevel.Unsigned, listOf("work")))
        org.junit.Assert.assertEquals("work's image is unsigned, so nothing of Android's is shared with any container.",
            AccessText.standing("work", io.github.keplersj.selkie.trust.TrustLevel.Unsigned, listOf("work")))
        org.junit.Assert.assertEquals("On", AccessText.bridgeState(io.github.keplersj.selkie.trust.Bridge.Sound, io.github.keplersj.selkie.trust.TrustLevel.Trusted))
        org.junit.Assert.assertEquals("Off until Selkie is connected to Android", AccessText.bridgeState(io.github.keplersj.selkie.trust.Bridge.Clipboard, io.github.keplersj.selkie.trust.TrustLevel.Trusted))
        org.junit.Assert.assertEquals("Off while an image is unsigned", AccessText.bridgeState(io.github.keplersj.selkie.trust.Bridge.Sound, io.github.keplersj.selkie.trust.TrustLevel.Unsigned))
        org.junit.Assert.assertEquals("On", AccessText.bridgeState(io.github.keplersj.selkie.trust.Bridge.Clipboard, io.github.keplersj.selkie.trust.TrustLevel.Connected))
        org.junit.Assert.assertEquals("Off", AccessText.accessState(false, true, io.github.keplersj.selkie.trust.TrustLevel.Connected))
        org.junit.Assert.assertEquals("Android's permission is off", AccessText.accessState(true, false, io.github.keplersj.selkie.trust.TrustLevel.Connected))
        org.junit.Assert.assertEquals("On, but not shown while an image is unsigned", AccessText.accessState(true, true, io.github.keplersj.selkie.trust.TrustLevel.Unsigned))
        // Every bridge has its own words.
        org.junit.Assert.assertEquals(io.github.keplersj.selkie.trust.Bridge.entries.size, io.github.keplersj.selkie.trust.Bridge.entries.map { AccessText.bridge(it).first }.toSet().size)
    }
}
