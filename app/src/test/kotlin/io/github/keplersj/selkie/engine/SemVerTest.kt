package io.github.keplersj.selkie.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {
    private fun v(s: String) = SemVer.parse(s) ?: error("not SemVer: $s")

    @Test fun parsesOnlyStrictSemVer() {
        for (ok in listOf("0.0.0", "0.1.0-mvp.1", "1.2.3+g455770d", "10.20.30-rc.1+build.5", "1.0.0-0A.is.legal")) {
            assertNotNull(ok, SemVer.parse(ok))
        }
        for (bad in listOf("", "v1.2.3", "1.2", "1.2.3.4", "01.2.3", "1.2.3-01", "1.2.3-", "1.2.3+", " 1.2.3",
            "1.2.3\n", "1.2.3-a..b", "0.1.0 (9cf69ff)")) {
            assertNull(bad, SemVer.parse(bad))
        }
    }

    @Test fun ordersBySemVerPrecedence() {
        // The SemVer 2.0.0 spec's own example, in order.
        val ordered = listOf("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2",
            "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.0.1", "1.1.0", "2.0.0", "10.0.0")
        for (i in ordered.indices) for (j in ordered.indices) {
            assertEquals("${ordered[i]} vs ${ordered[j]}", i.compareTo(j).coerceIn(-1, 1),
                v(ordered[i]).compareTo(v(ordered[j])).coerceIn(-1, 1))
        }
        assertTrue(v("0.1.0-mvp.1") < v("0.1.0"))
        assertTrue(v("0.1.0-mvp.1") < v("0.7.1"))
        assertEquals(v("0.1.0-mvp.1+a"), v("0.1.0-mvp.1+b"))
        assertTrue(v("99999999999999999999.0.0") > v("9999999999999999999.0.0"))
    }
}
