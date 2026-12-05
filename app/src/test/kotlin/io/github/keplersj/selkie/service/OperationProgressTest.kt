package io.github.keplersj.selkie.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationProgressTest {
    @Test
    fun phasesHaveSegmentsAndBoundaryPoints() {
        assertEquals(listOf(100, 100, 100), OperationProgress.segments)
        assertEquals(listOf(100, 200), OperationProgress.boundaries)
        assertEquals(50, OperationProgress.position("download", 1, 2))
        assertEquals(150, OperationProgress.position("unpack", 1, 2))
        assertEquals(250, OperationProgress.position("deploy", 1, 2))
        assertEquals(50, OperationProgress.percent(150))
        assertEquals(100, OperationProgress.position("download", Long.MAX_VALUE, 1))
        assertEquals(200, OperationProgress.position("deploy", -1, 100))
        assertNull(OperationProgress.position("unpack", 0, null))
        assertNull(OperationProgress.position("unpack", 0, 0))
    }

    @Test
    fun dismissalIsScopedToOneOperationAndPermission() {
        val state = OperationPromotion()
        state.start("first")
        assertTrue(state.canPromote("first", true))
        assertFalse(state.canPromote("first", false))
        state.dismiss("first")
        assertFalse(state.canPromote("first", true))
        state.finish("first")
        assertFalse(state.canPromote("first", true))
        state.start("second")
        state.dismiss("first")
        assertTrue(state.canPromote("second", true))
        state.finish("first")
        assertTrue(state.canPromote("second", true))
    }
}
