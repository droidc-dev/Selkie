package io.github.keplersj.selkie.display

import android.view.KeyCharacterMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HardwareLayoutTest {
    @Test fun keysListEvdevCodesThenFourLevels() {
        val keys = HardwareLayout.keys(KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD))
        assertEquals(0, keys.size % 5)
        val a = (keys.indices step 5).first { keys[it] == 30 } // KEY_A
        assertEquals('a'.code, keys[a + 1])
        assertEquals('A'.code, keys[a + 2])
        val codes = (keys.indices step 5).map { keys[it] }
        assertTrue("letters, digits and space are there", codes.containsAll(listOf(16, 2, 11, 57)))
        assertFalse("keys that type nothing are left out", 29 in codes) // KEY_LEFTCTRL
    }

    @Test fun noDeviceMeansUs() {
        assertFalse(HardwareLayout.isPhysical(null))
        assertNull(HardwareLayout.of(null))
    }
}
