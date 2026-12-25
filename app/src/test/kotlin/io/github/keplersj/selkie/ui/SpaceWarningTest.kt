package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceWarningTest {
    private val gb = 1L shl 30

    @Test fun `less free than needed may not fit`() {
        assertTrue(mayNotFit(7 * gb, 3 * gb))
        assertFalse(mayNotFit(7 * gb, 7 * gb))
        assertFalse(mayNotFit(7 * gb, 45 * gb))
    }

    @Test fun `an unknown size or unknown free space gives no warning`() {
        assertFalse(mayNotFit(null, 3 * gb))
        assertFalse(mayNotFit(0, 3 * gb))
        assertFalse(mayNotFit(7 * gb, 0))
    }

    @Test fun `an update needs what the installed version takes`() {
        assertEquals(7 * gb, updateNeeds(7 * gb, 2 * gb))
    }

    @Test fun `without that figure it is twice the download`() {
        assertEquals(4 * gb, updateNeeds(null, 2 * gb))
        assertEquals(4 * gb, updateNeeds(0, 2 * gb))
        assertNull(updateNeeds(null, 0))
        assertNull(updateNeeds(null, null))
    }
}
