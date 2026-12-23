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
}
