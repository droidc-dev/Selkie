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
    private var bundledVersion: EngineVersion? = EngineVersion("0.1.0 (d8533ce)", "d8533ce", 1)
    private var probed: EngineVersion? = EngineVersion("0.7.1 (31821a3)", "31821a3", 1)
    private var discoveries = 0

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
        bundled = { bundledVersion },
    )

    @Test fun disabledNeverQueriesTheRegistryOrRunsADownloadedEngine() = runBlocking {
        engine(new)
        store.setCurrent(new)
        store.setPending(new)
        val u = updater(enabled = false)
        assertEquals(EngineUpdater.Check.Disabled, u.check())
        assertEquals(EngineUpdater.Activation.Disabled, u.activate { true })
        u.engineFailed(store.dirFor(new))
        assertEquals(0, discoveries)
        assertTrue(pulled.isEmpty())
        assertFalse(store.isBad(new))
        assertNull(EngineUpdater.activeEngineDir(false, store))
        assertEquals(store.dirFor(new), EngineUpdater.activeEngineDir(true, store))
        store.setCurrent(null); store.setPending(null); store.prune(emptySet())
    }

    @Test fun checkPullsByIndexDigestAndOnlyLeavesItPending() = runBlocking {
        val result = updater().check()
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), result)
        assertEquals(listOf("ghcr.io/droidc-dev/droidc-engine@$new"), pulled)
        assertEquals(new, store.pending())
        assertNull(store.current())
        assertNull(EngineUpdater.activeEngineDir(true, store))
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
        engine(old); store.recordVersion(old, "0.7.1"); store.setCurrent(old)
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

    @Test fun checkRefusesTheBundledEngineAgain() = runBlocking {
        bundledVersion = EngineVersion("0.1.0 (31821a3)", "31821a3", 1)
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        bundledVersion = EngineVersion("0.8.0 (aaaaaaa)", "aaaaaaa", 1)
        assertTrue(updater().check() is EngineUpdater.Check.Rejected)
        assertNull(store.pending())
    }

    @Test fun discoveryAndPullFailuresChangeNothing() = runBlocking {
        val failing = EngineUpdater(true, store, { throw IOException("offline") }, { _, _ -> throw AssertionError("unexpected pull") },
            { probed }, { bundledVersion })
        assertTrue(failing.check() is EngineUpdater.Check.Failed)
        val refusing = EngineUpdater(true, store, { release }, { _, _ -> throw IOException("signature") },
            { probed }, { bundledVersion })
        assertTrue(refusing.check() is EngineUpdater.Check.Rejected)
        assertNull(store.pending())
        assertNull(store.current())
        assertFalse(store.isBad(new))
    }

    @Test fun activationWaitsUntilNothingRuns() = runBlocking {
        engine(old); store.recordVersion(old, "0.7.0"); store.setCurrent(old)
        updater().check()
        assertEquals(EngineUpdater.Activation.Busy, updater().activate { false })
        assertEquals(old, store.current())
        assertEquals(new, store.pending())
        assertEquals(store.dirFor(old), EngineUpdater.activeEngineDir(true, store))

        // Something starts while the new engine is being probed: still not switched.
        var calls = 0
        assertEquals(EngineUpdater.Activation.Busy, updater().activate { calls++ == 0 })
        assertEquals(old, store.current())

        assertEquals(EngineUpdater.Activation.Activated(new), updater().activate { true })
        assertEquals(new, store.current())
        assertNull(store.pending())
        assertEquals(store.dirFor(new), EngineUpdater.activeEngineDir(true, store))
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
            assertNull(EngineUpdater.activeEngineDir(true, store))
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
        val dir = EngineUpdater.activeEngineDir(true, store)!!
        updater().engineFailed(File(tmp.root, "not-an-engine"))
        assertEquals(new, store.current())
        updater().engineFailed(dir)
        assertTrue(store.isBad(new))
        assertNull(store.current())
        assertNull(EngineUpdater.activeEngineDir(true, store))
        // The directory stays until nothing runs, since the failing session may still use it.
        assertTrue(dir.exists())
        assertEquals(EngineUpdater.Activation.NothingPending, updater().activate { true })
        assertFalse(dir.exists())
    }

    @Test fun activeEngineDirIgnoresBadOrIncompleteEngines() {
        engine(new)
        store.setCurrent(new)
        assertEquals(store.dirFor(new), EngineUpdater.activeEngineDir(true, store))
        File(store.dirFor(new), "libdroidc.so").let { it.parentFile!!.setWritable(true); it.delete() }
        assertNull(EngineUpdater.activeEngineDir(true, store))
        store.setCurrent(old)
        assertNull(EngineUpdater.activeEngineDir(true, store))
        store.setCurrent(null); store.prune(emptySet())
    }

    @Test fun previouslyStagedDigestIsReusedWithoutPulling() = runBlocking {
        engine(new); store.recordVersion(new, "0.7.1")
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), updater().check())
        assertTrue(pulled.isEmpty())
        // A staged directory without a recorded version is removed and pulled again.
        store.setPending(null)
        File(root, "versions").delete()
        assertEquals(EngineUpdater.Check.Staged(new, "0.7.1"), updater().check())
        assertEquals(1, pulled.size)
        store.setPending(null); store.prune(emptySet())
    }
}
