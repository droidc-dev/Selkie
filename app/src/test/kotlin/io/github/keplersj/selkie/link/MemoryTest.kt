package io.github.keplersj.selkie.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTest {
    @Test fun `memory is measured against Android's own limit`() {
        val mb = 1L shl 20
        fun level(available: Long, low: Boolean = false) = MemoryPressure.level(available * mb, 200 * mb, low)
        assertNull(level(1000))
        assertEquals(MemoryLevel.Low, level(350))
        assertEquals(MemoryLevel.Medium, level(250))
        assertEquals(MemoryLevel.Critical, level(150))
        assertEquals(MemoryLevel.Critical, level(1000, low = true))
        assertEquals("""{"kind":"memory","level":"medium"}""", MemoryPressure.line(MemoryLevel.Medium))
    }

    @Test fun `a warning comes when it gets worse, and again while it stays bad`() {
        assertTrue(MemoryPressure.due(MemoryLevel.Low, null, 0))
        assertTrue(MemoryPressure.due(MemoryLevel.Critical, MemoryLevel.Low, 10_000))
        assertFalse(MemoryPressure.due(MemoryLevel.Low, MemoryLevel.Low, 10_000))
        assertFalse(MemoryPressure.due(MemoryLevel.Low, MemoryLevel.Critical, 10_000))
        assertTrue(MemoryPressure.due(MemoryLevel.Low, MemoryLevel.Low, MemoryPressure.REPEAT_MS))
        assertFalse(MemoryPressure.due(null, MemoryLevel.Low, MemoryPressure.REPEAT_MS))
    }
}
