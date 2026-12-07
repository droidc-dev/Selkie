package io.github.keplersj.selkie.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineStatusTest {
    @get:Rule val tmp = TemporaryFolder()

    private val running = "sha256:" + "a".repeat(64)
    private val staged = "sha256:" + "b".repeat(64)
    private val rejected = "sha256:" + "c".repeat(64)
    private val store get() = EngineStore(File(tmp.root, "engines"))
    private val bundled = EngineUpdater.BundledEngine("0.6.1", "d8533ce" + "0".repeat(33), stamp = "1 build-1")

    private fun engine(digest: String, version: String, revision: String? = null) {
        val dir = store.dirFor(digest).apply { mkdirs() }
        EngineArtifact.REQUIRED_FILES.forEach { File(dir, it).writeText(it) }
        store.seal(digest)
        store.recordVersion(digest, version)
        revision?.let { store.recordRevision(digest, it) }
    }

    private fun read(
        enabled: Boolean = true,
        engine: EngineUpdater.BundledEngine = bundled,
        blockers: Set<EngineBlocker> = emptySet(),
    ) = EngineStatus.read(enabled, store, engine, blockers)

    @Test fun aBuildWithoutDownloadsRunsTheBundledEngineWhateverIsOnDisk() {
        engine(running, "0.7.1", "31821a3")
        store.setAppStamp(bundled.stamp)
        store.setCurrent(running)
        store.setPending(staged)
        store.recordCheck(1L, EngineStore.CheckKind.STAGED, "0.7.1")
        store.markBad(rejected, "x")
        val status = read(enabled = false)
        assertEquals(EngineStatus.Updates.Off(EngineStatus.Why.PLAY_BUILD), status.updates)
        assertTrue(status.running.bundled)
        assertEquals("0.6.1", status.running.version)
        assertNull(status.pending)
        assertNull(status.lastCheck)
        assertTrue(status.bad.isEmpty())
    }

    @Test fun aBundledEngineWithoutAReleaseVersionNeverUpdatesAndSaysWhy() {
        engine(running, "0.7.1")
        store.setAppStamp(bundled.stamp)
        store.setCurrent(running)
        val status = read(engine = bundled.copy(version = ""))
        assertEquals(EngineStatus.Updates.Off(EngineStatus.Why.NO_BUNDLED_VERSION), status.updates)
        assertTrue(status.running.bundled)
        assertNull(status.running.version)
        assertEquals(bundled.revision, status.running.revision)
        assertNull(status.pending)
    }

    @Test fun nothingDownloadedMeansTheBundledEngineRunsAndNothingWasChecked() {
        val status = read()
        assertEquals(EngineStatus.Updates.On, status.updates)
        assertEquals(EngineStatus.Running("0.6.1", bundled.revision, null), status.running)
        assertTrue(status.running.bundled)
        assertNull(status.pending)
        assertNull(status.lastCheck)
        assertTrue(status.bad.isEmpty())
    }

    @Test fun aDownloadedEngineThisBuildAcceptedIsTheRunningOne() {
        engine(running, "0.7.1", "31821a323b81ffa6eb859798b921022acd150bb4")
        store.setAppStamp(bundled.stamp)
        store.setCurrent(running)
        assertEquals(EngineStatus.Running("0.7.1", "31821a323b81ffa6eb859798b921022acd150bb4", running), read().running)
    }

    @Test fun aDownloadedEngineThatIsNotNewerOrWasAcceptedByAnotherBuildIsNotRunning() {
        engine(running, "0.6.1")
        store.setAppStamp(bundled.stamp)
        store.setCurrent(running)
        assertTrue(read().running.bundled)
        engine(staged, "0.7.1")
        store.setCurrent(staged)
        assertFalse(read().running.bundled)
        assertTrue(read(engine = bundled.copy(stamp = "2 build-2")).running.bundled)
    }

    @Test fun aPendingEngineShowsWhatBlocksIt() {
        engine(staged, "0.7.1", "31821a3")
        store.setAppStamp(bundled.stamp)
        store.setPending(staged)
        val idle = read().pending!!
        assertEquals(EngineStatus.Pending("0.7.1", "31821a3", staged, emptySet()), idle)
        val busy = read(blockers = setOf(EngineBlocker.TERMINALS, EngineBlocker.DESKTOP)).pending!!
        assertEquals(setOf(EngineBlocker.TERMINALS, EngineBlocker.DESKTOP), busy.blockers)
    }

    @Test fun whatAnOlderBuildStagedAndCheckedIsNotShownAsThisBuilds() {
        engine(staged, "0.7.1")
        store.setAppStamp("1 build-0")
        store.setPending(staged)
        store.recordCheck(1L, EngineStore.CheckKind.STAGED, "0.7.1")
        val status = read()
        assertNull(status.pending)
        assertNull(status.lastCheck)
    }

    @Test fun theLastCheckIsShownWhateverItFound() {
        store.setAppStamp(bundled.stamp)
        for (kind in EngineStore.CheckKind.entries) {
            store.recordCheck(7L, kind, "detail")
            assertEquals(EngineStore.CheckRecord(7L, kind, "detail"), read().lastCheck)
        }
    }

    @Test fun badEnginesShowWithAndWithoutAReason() {
        store.setAppStamp(bundled.stamp)
        store.markBad(rejected)
        engine(staged, "0.7.1")
        store.markBad(staged, "Engine did not come up when a session started")
        assertEquals(
            listOf(EngineStore.BadEngine(rejected, null, null),
                EngineStore.BadEngine(staged, "0.7.1", "Engine did not come up when a session started")),
            read().bad)
    }
}
