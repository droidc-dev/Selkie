package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TypedNameTest {
    @Test fun `a typed name is trimmed and lower case`() {
        assertEquals("weddell2", typedName("  Weddell2 "))
    }

    @Test fun `what is shown has the length of what was typed`() {
        assertEquals("weddell2", lowerCaseShown("WeDDell2"))
        // U+0130 lower-cases to two chars; it is left alone so the cursor's offsets stay valid
        val odd = "a\u0130b"
        assertEquals(odd.length, lowerCaseShown(odd).length)
    }
}
