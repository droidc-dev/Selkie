package io.github.keplersj.selkie.engine

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineUpdaterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val old = "sha256:" + "a".repeat(64)
    private val new = "sha256:" + "b".repeat(64)
    private val root get() = File(tmp.root, "engines")
    private val store get() = EngineStore(root)

    private val pulled = mutableListOf<String>()
    private var release = EngineRegistry.Release("v0.7.1", new, index = true)
    private var signed = mapOf(
        "org.opencontainers.image.version" to "0.7.1",
        "org.opencontainers.image.revision" to "31821a323b81ffa6eb859798b921022acd150bb4",
    )
    private val bundledRev = "d8533ce" + "0".repeat(33)
    private var bundled = EngineUpdater.BundledEngine("0.6.1", bundledRev, stamp = "1 0.1.0-mvp.1 abc1234 build-1")
    private var probed: EngineVersion? = EngineVersion("0.7.1 (31821a3)", "31821a3", 1)
    private var discoveries = 0
    private var clockNow = 0L

    private fun engine(digest: String) {
        val dir = store.dirFor(digest).apply { mkdirs() }
        EngineArtifact.REQUIRED_FILES.forEach { File(dir, it).writeText(it) }
        store.seal(digest)
    }

    private fun updater(enabled: Boolean = true) = EngineUpdater(
        enabled = enabled,
        store = store,
        discover = { discoveries++; release },
        stage = { reference, accept ->
            pulled += reference
            val digest = EngineArtifact.digestOf(reference) ?: throw IllegalArgumentException("not pinned")
            // What EngineArtifact does: the caller's check runs before anything is published.
            accept(JsonObject(signed.mapValues { JsonPrimitive(it.value) }))
            engine(digest)
            digest
        },
        probe = { probed },
        bundled = bundled,
        clock = { clockNow },
    )

    /** An engine this build of the app staged and accepted earlier, at [version]. */
    private fun accepted(digest: String, version: String) {
        engine(digest)
        store.recordVersion(digest, version)
        store.setAppStamp(bundled.stamp)
    }

    private fun active() = EngineUpdater.activeEngineDir(true, store, bundled)

    @Test fun disabledNeverQueriesTheRegistryOrRunsADownloadedEngine() = runBlocking {
        accepted(new, "0.7.1")
        store.setCurrent(new)
        store.setPending(new)
        val u = updater(enabled = false)
        assertEquals(EngineUpdater.Check.Disabled, u.check())
        assertEquals(EngineUpdater.Activation.Disabled, u.activate { true })
        u.engineFailed(store.dirFor(new))
        assertEquals(0, discoveries)
        assertTrue(pulled.isEmpty())
        assertFalse(store.isBad(new))
        assertNull(EngineUpdater.activeEngineDir(false, store, bundled))
        assertEquals(store.dirFor(new), active())
        store.setCurrent(null); store.setPending(null); store.prune(emptySet())
    }

    @Test fun checkPullsByIndexDigestAndOnlyLeavesItPending() = runBlocking {
        val result = updater().check()
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), result)
        assertEquals(listOf("ghcr.io/droidc-dev/droidc-engine@$new"), pulled)
        assertEquals(new, store.pending())
        assertNull(store.current())
        assertNull(active())
        assertEquals("0.7.1", store.versionOf(new))
        // Checking again finds nothing new and pulls nothing.
        assertEquals(EngineUpdater.Check.UpToDate, updater().check())
        assertEquals(1, pulled.size)
        store.setPending(null); store.prune(emptySet())
    }

    @Test fun checkRejectsWhatIsNotANewerSignedIndex() = runBlocking {
        release = release.copy(index = false)
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        release = release.copy(index = true)

        store.markBad(new)
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        assertTrue(pulled.isEmpty())
        File(root, "bad").delete()

        // Already running 0.7.1 from another digest: a tag saying 0.7.1 is not pulled at all.
        accepted(old, "0.7.1"); store.setCurrent(old)
        assertEquals(EngineUpdater.Check.UpToDate, updater().check())
        assertTrue(pulled.isEmpty())

        // A tag claiming a newer release that is signed as an older one is pulled, then refused.
        release = release.copy(tag = "v0.8.0")
        signed = signed + ("org.opencontainers.image.version" to "0.7.0")
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        assertNull(store.pending())
        assertFalse(store.dirFor(new).exists())

        // No signed version, or not SemVer.
        for (v in listOf(null, "latest")) {
            signed = if (v == null) signed - "org.opencontainers.image.version" else signed + ("org.opencontainers.image.version" to v)
            assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        }
        assertNull(store.pending())
        assertEquals(old, store.current())
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun checkRefusesTheBundledRevisionAgain() = runBlocking {
        // Signed as newer than the bundled release, but built from the bundled revision.
        bundled = bundled.copy(revision = "31821a323b81ffa6eb859798b921022acd150bb4")
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        assertNull(store.pending())
        assertFalse(store.dirFor(new).exists())
        // A revision that merely starts the same way is a different engine.
        bundled = bundled.copy(revision = "31821a3")
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), updater().check())
        store.setPending(null); store.prune(emptySet())
    }

    @Test fun releasesNotNewerThanTheBundledEngineAreNeverPulled() = runBlocking {
        bundled = bundled.copy(version = "0.7.1")
        // The tag says the bundled release or an older one: nothing is pulled.
        for (tag in listOf("v0.7.1", "v0.6.0", "v0.1.0")) {
            release = release.copy(tag = tag)
            assertEquals(tag, EngineUpdater.Check.UpToDate, updater().check())
        }
        assertTrue(pulled.isEmpty())
        // The tag is unsigned: one claiming a newer release is pulled, and the signed version decides.
        release = release.copy(tag = "v0.9.0")
        for (v in listOf("0.7.1", "0.7.0", "0.5.0", "0.7.1-rc.1", "0.1.0")) {
            signed = signed + ("org.opencontainers.image.version" to v) + ("org.opencontainers.image.revision" to "f".repeat(40))
            val result = updater().check()
            assertTrue("$v: $result", result is EngineUpdater.Check.Rejected)
            assertNull(store.pending())
            assertFalse(store.dirFor(new).exists())
        }
        assertEquals(5, pulled.size)
        // Strictly newer than the bundled release: staged.
        signed = signed + ("org.opencontainers.image.version" to "0.7.2")
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.2"), updater().check())
        store.setPending(null); store.prune(emptySet())
    }

    @Test fun withoutABundledReleaseVersionNothingIsDownloadedOrRun() = runBlocking {
        accepted(old, "0.7.1"); store.setCurrent(old)
        bundled = bundled.copy(version = "")
        assertEquals(EngineUpdater.Check.NoBundledVersion, updater().check())
        assertEquals(0, discoveries)
        assertTrue(pulled.isEmpty())
        assertNull(active())
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun aStagedEngineNotNewerThanTheBundledOneIsNotReused() = runBlocking {
        accepted(new, "0.7.1")
        bundled = bundled.copy(version = "0.7.1")
        release = release.copy(tag = "v0.7.2")
        // The directory is dropped and pulled again, and its signed 0.7.1 is refused.
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        assertEquals(1, pulled.size)
        assertNull(store.pending())
        assertFalse(store.dirFor(new).exists())
    }

    @Test fun anActiveEngineNotNewerThanTheBundledOneIsNotRun() {
        accepted(new, "0.7.1"); store.setCurrent(new)
        assertEquals(store.dirFor(new), active())
        bundled = bundled.copy(version = "0.7.1")
        assertNull(active())
        bundled = bundled.copy(version = "0.8.0")
        assertNull(active())
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun anAppUpdateDropsDownloadedEnginesUntilTheyAreCheckedAgain() = runBlocking {
        assertTrue(updater().check() is EngineUpdater.Check.Staged)
        assertEquals(EngineUpdater.Activation.Activated(new), updater().activate { true })
        assertEquals(store.dirFor(new), active())
        // The same build keeps it.
        assertFalse(updater().reconcile())
        assertEquals(store.dirFor(new), active())

        // An app update that bundles 0.7.1 itself: the downloaded 0.7.1 is not run, even before reconciling.
        bundled = bundled.copy(version = "0.7.1", stamp = "2 0.2.0 def5678 build-2")
        assertNull(active())
        assertEquals(new, store.current())
        assertTrue(updater().reconcile())
        assertNull(store.current())
        assertNull(store.pending())
        assertNull(store.versionOf(new))
        assertFalse(store.isBad(new))
        assertFalse(updater().reconcile())
        // And it is not pulled again: the bundled engine is as new.
        assertEquals(EngineUpdater.Check.UpToDate, updater().check())
        assertEquals(1, pulled.size)
        assertNull(active())
        assertEquals(EngineUpdater.Activation.NothingPending, updater().activate { true })
        assertFalse("the dropped engine is pruned once idle", store.dirFor(new).exists())
    }

    @Test fun anAppUpdatePullsAndChecksADownloadedEngineAgain() = runBlocking {
        assertTrue(updater().check() is EngineUpdater.Check.Staged)
        assertEquals(EngineUpdater.Activation.Activated(new), updater().activate { true })
        // A newer app whose bundled engine is older than the download: the download is still pulled again,
        // so the new build's protocol and minimum-version checks (in the pull) run before it is used.
        bundled = bundled.copy(stamp = "2 0.2.0 def5678 build-2")
        var refuse = true
        val rechecking = EngineUpdater(true, store, { release }, { reference, accept ->
            pulled += reference
            if (refuse) throw IOException("Unsupported engine host-link protocol")
            accept(JsonObject(signed.mapValues { JsonPrimitive(it.value) }))
            EngineArtifact.digestOf(reference)!!.also { engine(it) }
        }, { probed }, bundled)
        assertTrue(rechecking.check() is EngineUpdater.Check.Rejected)
        assertEquals(2, pulled.size)
        assertNull(store.current())
        assertNull(active())
        assertEquals(EngineUpdater.Activation.NothingPending, rechecking.activate { true })
        // Once the new build accepts it, it is staged and activated again.
        refuse = false
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), rechecking.check())
        assertEquals(EngineUpdater.Activation.Activated(new), rechecking.activate { true })
        assertEquals(store.dirFor(new), active())
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun discoveryAndPullFailuresChangeNothing() = runBlocking {
        val failing = EngineUpdater(true, store, { throw IOException("offline") }, { _, _ -> throw AssertionError("unexpected pull") },
            { probed }, bundled)
        assertTrue(failing.check() is EngineUpdater.Check.Failed)
        val refusing = EngineUpdater(true, store, { release }, { _, _ -> throw IOException("signature") },
            { probed }, bundled)
        assertTrue(refusing.check() is EngineUpdater.Check.Rejected)
        assertNull(store.pending())
        assertNull(store.current())
        assertFalse(store.isBad(new))
    }

    @Test fun activationWaitsUntilNothingRuns() = runBlocking {
        accepted(old, "0.7.0"); store.setCurrent(old)
        updater().check()
        assertEquals(EngineUpdater.Activation.Busy, updater().activate { false })
        assertEquals(old, store.current())
        assertEquals(new, store.pending())
        assertEquals(store.dirFor(old), active())

        // Something starts while the new engine is being probed: still not switched.
        var calls = 0
        assertEquals(EngineUpdater.Activation.Busy, updater().activate { calls++ == 0 })
        assertEquals(old, store.current())

        assertEquals(EngineUpdater.Activation.Activated(new), updater().activate { true })
        assertEquals(new, store.current())
        assertNull(store.pending())
        assertEquals(store.dirFor(new), active())
        assertFalse("the old engine is pruned", store.dirFor(old).exists())
        assertEquals(EngineUpdater.Activation.NothingPending, updater().activate { true })
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun anEngineThatDoesNotStartIsMarkedBadAndTheBundledOneStays() = runBlocking {
        for (bad in listOf(null, EngineVersion("0.7.1", null, null), EngineVersion("0.7.1", null, 2))) {
            File(root, "bad").delete()
            probed = bad
            assertTrue(updater().check() is EngineUpdater.Check.Staged)
            val result = updater().activate { true }
            assertTrue("$bad: $result", result is EngineUpdater.Activation.Failed)
            assertTrue(store.isBad(new))
            assertNull(store.current())
            assertNull(store.pending())
            assertNull(active())
            assertFalse(store.dirFor(new).exists())
            // The same digest is never pulled again.
            val before = pulled.size
            assertTrue(updater().check() is EngineUpdater.Check.Rejected)
            assertEquals(before, pulled.size)
        }
    }

    @Test fun aRunningEngineThatFailsFallsBackToBundled() = runBlocking {
        updater().check()
        assertEquals(EngineUpdater.Activation.Activated(new), updater().activate { true })
        val dir = active()!!
        updater().engineFailed(File(tmp.root, "not-an-engine"))
        assertEquals(new, store.current())
        updater().engineFailed(dir)
        assertTrue(store.isBad(new))
        assertNull(store.current())
        assertNull(active())
        // The directory stays until nothing runs, since the failing session may still use it.
        assertTrue(dir.exists())
        assertEquals(EngineUpdater.Activation.NothingPending, updater().activate { true })
        assertFalse(dir.exists())
    }

    @Test fun activeEngineDirIgnoresBadOrIncompleteEngines() {
        accepted(new, "0.7.1")
        store.setCurrent(new)
        assertEquals(store.dirFor(new), active())
        File(store.dirFor(new), "libdroidc.so").let { it.parentFile!!.setWritable(true); it.delete() }
        assertNull(active())
        store.setCurrent(old)
        assertNull(active())
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun previouslyStagedDigestIsReusedWithoutPulling() = runBlocking {
        accepted(new, "0.7.1")
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), updater().check())
        assertTrue(pulled.isEmpty())
        // A staged directory without a recorded version is removed and pulled again.
        store.setPending(null)
        File(root, "versions").delete()
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), updater().check())
        assertEquals(1, pulled.size)
        store.setPending(null); store.prune(emptySet())
    }

    @Test fun checkRecordsWhenAndHowItEnded() = runBlocking {
        clockNow = 1_000L
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), updater().check())
        assertEquals(EngineStore.CheckRecord(1_000L, EngineStore.CheckKind.STAGED, "0.7.1"), store.lastCheck())
        assertEquals("31821a323b81ffa6eb859798b921022acd150bb4", store.revisionOf(new))

        clockNow = 2_000L
        assertEquals(EngineUpdater.Check.UpToDate, updater().check())
        assertEquals(EngineStore.CheckRecord(2_000L, EngineStore.CheckKind.UP_TO_DATE, ""), store.lastCheck())

        clockNow = 3_000L
        store.setPending(null); store.prune(emptySet())
        release = release.copy(index = false)
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        assertEquals(EngineStore.CheckRecord(3_000L, EngineStore.CheckKind.REJECTED, "v0.7.1 is not an image index"), store.lastCheck())

        clockNow = 4_000L
        val failing = EngineUpdater(true, store, discover = { throw IOException("registry unreachable") },
            stage = { _, _ -> error("not pulled") }, probe = { probed }, bundled = bundled, clock = { clockNow })
        assertTrue(failing.check() is EngineUpdater.Check.Failed)
        assertEquals(EngineStore.CheckRecord(4_000L, EngineStore.CheckKind.FAILED, "registry unreachable"), store.lastCheck())
    }

    @Test fun aCancelledCheckAndABuildThatNeverChecksRecordNothing() = runBlocking {
        val cancelled = EngineUpdater(true, store, discover = { throw kotlinx.coroutines.CancellationException("operation") },
            stage = { _, _ -> error("not pulled") }, probe = { probed }, bundled = bundled, clock = { clockNow })
        try { cancelled.check() } catch (_: kotlinx.coroutines.CancellationException) {}
        assertNull(store.lastCheck())
        assertEquals(EngineUpdater.Check.Disabled, updater(enabled = false).check())
        bundled = bundled.copy(version = "")
        assertEquals(EngineUpdater.Check.NoBundledVersion, updater().check())
        assertNull(store.lastCheck())
    }

    @Test fun anAppUpdateForgetsTheLastCheck() = runBlocking {
        updater().check()
        assertTrue(store.lastCheck() != null)
        bundled = bundled.copy(stamp = "2 0.1.0-mvp.2 def5678 build-2")
        assertTrue(updater().reconcile())
        assertNull(store.lastCheck())
        assertNull(store.revisionOf(new))
    }

    @Test fun anEngineThatFailsActivationIsMarkedBadWithWhy() = runBlocking {
        accepted(new, "0.7.1"); store.setPending(new)
        probed = EngineVersion("0.7.1", "31821a3", 99)
        assertTrue(updater().activate { true } is EngineUpdater.Activation.Failed)
        val bad = store.badEngines().single()
        assertEquals(new, bad.digest)
        assertEquals("0.7.1", bad.version)
        assertEquals("Engine did not report a supported host-link protocol", bad.reason)

        accepted(old, "0.7.2"); store.setCurrent(old)
        updater().engineFailed(store.dirFor(old))
        assertEquals("Engine did not come up when a session started", store.badEngines().last().reason)
        assertEquals("0.7.2", store.badEngines().last().version)
    }
}
