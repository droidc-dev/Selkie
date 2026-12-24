package io.github.keplersj.selkie.trust

import io.github.keplersj.selkie.engine.SelkieJson
import io.github.keplersj.selkie.engine.parseEngineVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SealingTest {
    @Test fun theEngineIsAskedOnlyWhereItCouldSeal() {
        val has = setOf(Sealing.FEATURE)
        assertTrue(Sealing.mayAsk(rootMode = true, su = true, features = has))
        assertFalse(Sealing.mayAsk(rootMode = false, su = true, features = has))
        assertFalse(Sealing.mayAsk(rootMode = true, su = false, features = has))
        assertFalse(Sealing.mayAsk(rootMode = true, su = true, features = emptySet()))
    }

    @Test fun onlyAPlainYesCounts() {
        fun answer(json: String) = Sealing.answer(SelkieJson.parseToJsonElement(json))
        assertTrue(answer("""{"sealed":true,"base":1073741824}"""))
        assertFalse(answer("""{"sealed":false,"reason":"this kernel or filesystem has no id-mapped mounts"}"""))
        for (bad in listOf("""{"sealed":"true"}""", """{"sealed":1}""", "{}", "[true]", "true", "null")) {
            assertFalse(bad, answer(bad))
        }
        assertFalse(Sealing.answer(null))
    }

    @Test fun theEnginesFeaturesAreRead() {
        assertEquals(setOf("enter-seal"),
            parseEngineVersion("""{"version":"0.9.0","host_link_protocol":1,"features":["enter-seal",7,null]}""")?.features)
        assertEquals(emptySet<String>(), parseEngineVersion("""{"version":"0.8.0","host_link_protocol":1}""")?.features)
        assertEquals(emptySet<String>(), parseEngineVersion("""{"version":"0.8.0","features":"enter-seal"}""")?.features)
    }

    @Test fun aSealedContainerHasALevelOfItsOwn() {
        // The design's case: dev is unsigned. In the group it lowers everybody; sealed, only itself.
        val grouped = listOf(Trust.Member("default", true), Trust.Member("dev", false))
        assertEquals(TrustLevel.Unsigned, Trust.level("default", grouped, Trust.Choices(group = true)))
        val sealed = listOf(Trust.Member("default", true), Trust.Member("dev", false, root = true))
        assertEquals(TrustLevel.Connected, Trust.level("default", sealed, Trust.Choices(group = true)))
        assertEquals(TrustLevel.Unsigned, Trust.level("dev", sealed, Trust.Choices(group = true, root = setOf("dev"))))
    }
}
