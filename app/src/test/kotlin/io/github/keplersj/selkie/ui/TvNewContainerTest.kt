package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.SessionEntry
import io.github.keplersj.selkie.engine.SessionPick
import io.github.keplersj.selkie.service.ServiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TV picker's rows, names and wording. */
class TvNewContainerTest {
    @Test fun theRowsHoldWhatATvCanUse() {
        val (tuned, other) = tvTunedRows()
        assertEquals(listOf("Elephant", "Leopard", "Monk", "Harbor", "Ringed", "Weddell"), tuned.map { it.name })
        assertEquals("Hooded, Harp, Ribbon and Baikal are for other devices", tvMoreLine(other.map { it.name }))
        assertEquals(setOf("Pocketblue", "TunaOS"),
            tvFamilies(ImageCatalog.featuredFor(DeviceClass.Tv, Arch.AARCH64)).keys)
    }

    @Test fun onlyAMissingInputIsNamed() {
        assertEquals("Needs a keyboard", tvImageNeed(terminalOnly = true, TvInputs()))
        assertEquals("Needs a pointer", tvImageNeed(terminalOnly = false, TvInputs(keyboard = true)))
        assertEquals(null, tvImageNeed(terminalOnly = false, TvInputs(pointer = true)))
        assertTrue(ImageCatalog.tuned.first { it.name == "Monk" }.terminalOnly)
        assertEquals("a remote is enough", null, tvImageNeed(terminalOnly = false, TvInputs(), forTv = true))
    }

    @Test fun onlyADesktopMadeForATvOpensWithARemoteAlone() {
        val big = SessionEntry("big", formFactors = listOf("tv"), runnable = true)
        val plasma = SessionEntry("plasma", formFactors = listOf("tablet", "desktop"), runnable = true)
        fun state(vararg s: SessionEntry) = ServiceState(graphicalSessions = s.toList(), sessionPick = SessionPick(formFactor = "tv"))
        assertTrue(tvDesktop(state(plasma, big)))
        assertFalse(tvDesktop(state(plasma)))
        assertFalse(tvDesktop(state(SessionEntry("any", runnable = true))))
        assertFalse(tvDesktop(state()))
    }

    @Test fun containerNamesAreValidAndFree() {
        assertEquals("default", tvContainerName("Monk", emptyList()))
        assertEquals("monk", tvContainerName("Monk", listOf("default")))
        assertEquals("monk-2", tvContainerName("Monk", listOf("default", "monk")))
        assertEquals("linux", tvContainerName("---", listOf("default")))
        val long = "a-very-long-image-name-indeed:latest"
        val first = tvContainerName(long, listOf("default"))
        for (name in listOf(first, tvContainerName(long, listOf("default", first)))) {
            assertTrue(name, EngineEnv.isValidContainerName(name))
        }
    }

    @Test fun runningTimeReadsInMinutesThenHours() {
        assertEquals("running", tvRunningFor(null, 10_000_000))
        assertEquals("running", tvRunningFor(0, 59_000))
        assertEquals("running for 42 min", tvRunningFor(0, 42 * 60_000))
        assertEquals("running for 2 h 5 min", tvRunningFor(0, 125 * 60_000))
    }
}
