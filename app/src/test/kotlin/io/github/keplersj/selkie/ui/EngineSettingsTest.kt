package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.engine.EngineBlocker
import io.github.keplersj.selkie.engine.EngineStatus
import io.github.keplersj.selkie.engine.EngineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSettingsTest {
    private val digest = "sha256:0123456789abcdef" + "0".repeat(48)
    private val bundledRunning = EngineStatus.Running("0.10.0", "438b052" + "0".repeat(33), null)
    private val on = EngineStatus.Updates.On
    private fun status(
        updates: EngineStatus.Updates = on,
        running: EngineStatus.Running = bundledRunning,
        pending: EngineStatus.Pending? = null,
        lastCheck: EngineStore.CheckRecord? = null,
        bad: List<EngineStore.BadEngine> = emptyList(),
    ) = EngineStatus(updates, running, pending, lastCheck, bad)

    private fun rows(s: EngineStatus) = engineRows(s) { "T$it" }

    @Test fun bundledEngineNeverCheckedYet() {
        assertEquals(listOf(
            EngineRow("droidc 0.10.0, bundled with Selkie", "Revision 438b052"),
            EngineRow("Not checked yet", "Selkie checks when it starts, at most once a day."),
        ), rows(status()))
    }

    @Test fun downloadedEngineShowsItsRevisionAndIndexDigest() {
        val r = rows(status(running = EngineStatus.Running("0.11.0", "31821a3" + "0".repeat(33), digest))).first()
        assertEquals("droidc 0.11.0, downloaded", r.title)
        assertEquals("Revision 31821a3 · index sha256:0123456789ab", r.supporting)
    }

    @Test fun anUnrecordedRevisionAndAnUnreleasedBundledEngineSaySoPlainly() {
        assertEquals(EngineRow("droidc 0.11.0, downloaded", "Revision unknown · index sha256:0123456789ab"),
            rows(status(running = EngineStatus.Running("0.11.0", null, digest))).first())
        val r = rows(status(updates = EngineStatus.Updates.Off(EngineStatus.Why.NO_BUNDLED_VERSION),
            running = EngineStatus.Running(null, "438b052" + "0".repeat(33), null)))
        assertEquals(EngineRow("droidc, bundled with Selkie", "Revision 438b052. This revision has no release version."), r[0])
    }

    @Test fun aPlayBuildSaysItNeverUpdatesAndShowsNothingElse() {
        val r = rows(status(updates = EngineStatus.Updates.Off(EngineStatus.Why.PLAY_BUILD)))
        assertEquals(2, r.size)
        assertEquals("Engine updates are off", r[1].title)
        assertEquals("This build never downloads code, so it always runs the engine bundled in the app.", r[1].supporting)
    }

    @Test fun aBuildWithoutABundledReleaseVersionSaysWhy() {
        val r = rows(status(updates = EngineStatus.Updates.Off(EngineStatus.Why.NO_BUNDLED_VERSION)))
        assertEquals(2, r.size)
        assertEquals("Engine updates are off", r[1].title)
        assertTrue(r[1].supporting.contains("no release version"))
        assertTrue(r[1].supporting.contains("never checks"))
    }

    @Test fun aPendingEngineWithNothingRunningTakesOverSoon() {
        val r = rows(status(pending = EngineStatus.Pending("0.11.0", "31821a3" + "0".repeat(33), digest, emptySet())))[1]
        assertEquals(EngineRow("droidc 0.11.0 is ready", "Revision 31821a3 · Nothing is using the engine, so it takes over in a moment"), r)
    }

    @Test fun aPendingEngineNamesWhatBlocksIt() {
        fun supporting(vararg b: EngineBlocker) =
            rows(status(pending = EngineStatus.Pending("0.11.0", null, digest, b.toSet())))[1].supporting
        assertEquals("It takes over once terminals have stopped", supporting(EngineBlocker.TERMINALS))
        assertEquals("It takes over once terminals and the desktop have stopped",
            supporting(EngineBlocker.DESKTOP, EngineBlocker.TERMINALS))
        assertEquals("It takes over once terminals, the desktop, container services and a container operation have stopped",
            supporting(*EngineBlocker.entries.toTypedArray()))
        assertEquals("droidc 0.11.0 is waiting",
            rows(status(pending = EngineStatus.Pending("0.11.0", null, digest, setOf(EngineBlocker.SERVICES))))[1].title)
    }

    @Test fun aPendingEngineWithoutARecordedVersionIsStillShown() {
        assertEquals("droidc is waiting",
            rows(status(pending = EngineStatus.Pending(null, null, digest, setOf(EngineBlocker.TERMINALS))))[1].title)
    }

    @Test fun eachKindOfLastCheck() {
        fun check(kind: EngineStore.CheckKind, detail: String) = rows(status(lastCheck = EngineStore.CheckRecord(9, kind, detail)))[1]
        assertEquals(EngineRow("Up to date", "Checked T9. No newer droidc release.", good = true), check(EngineStore.CheckKind.UP_TO_DATE, ""))
        assertEquals(EngineRow("Found droidc 0.11.0", "Checked T9. Downloaded and verified.", good = true),
            check(EngineStore.CheckKind.STAGED, "0.11.0"))
        assertEquals(EngineRow("Newest release rejected", "Checked T9. Engine 0.9.0 is not newer than 0.10.0", warn = true),
            check(EngineStore.CheckKind.REJECTED, "Engine 0.9.0 is not newer than 0.10.0"))
        assertEquals(EngineRow("Check failed", "Checked T9. registry unreachable", warn = true),
            check(EngineStore.CheckKind.FAILED, "registry unreachable"))
        assertEquals(EngineRow("Check failed", "Checked T9", warn = true), check(EngineStore.CheckKind.FAILED, ""))
    }

    @Test fun badEnginesNameTheirReasonOrSayNoneWasRecorded() {
        val bad = "sha256:" + "f".repeat(64)
        val r = rows(status(bad = listOf(
            EngineStore.BadEngine(bad, "0.10.1", "Engine did not report a supported host-link protocol"),
            EngineStore.BadEngine(bad.replace('f', 'e'), null, null))))
        assertEquals(EngineRow("droidc 0.10.1 is marked bad",
            "Engine did not report a supported host-link protocol · sha256:ffffffffffff · Never used again", warn = true), r[2])
        assertEquals(EngineRow("An engine is marked bad",
            "No reason was recorded · sha256:eeeeeeeeeeee · Never used again", warn = true), r[3])
    }

    @Test fun onlyWhatNeedsALookIsFlagged() {
        val r = rows(status(running = EngineStatus.Running("0.11.0", null, digest)))
        assertFalse(r.any { it.warn })
    }
}
