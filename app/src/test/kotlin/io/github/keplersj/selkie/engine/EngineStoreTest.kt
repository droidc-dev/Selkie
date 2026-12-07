package io.github.keplersj.selkie.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val first = "sha256:" + "a".repeat(64)
    private val second = "sha256:" + "b".repeat(64)
    private val third = "sha256:" + "0".repeat(64)
    private val root get() = File(tmp.root, "engines")
    private val store get() = EngineStore(root)

    @Test
    fun digestValidationAndPaths() {
        assertEquals(File(root, "sha256-" + "a".repeat(64)), store.dirFor(first))
        val env = EngineEnv(tmp.root, tmp.root, tmp.root, 1, 1)
        assertEquals(root, env.enginesDir)
        assertEquals(root, env.forContainer("other").enginesDir)
        for (digest in listOf(
            "", "../escape", "sha512:" + "a".repeat(64), "sha256:" + "A".repeat(64),
            "sha256:" + "g".repeat(64), "sha256:" + "a".repeat(63),
            "sha256:" + "a".repeat(65), "$first\n", "$first/../escape",
        )) {
            assertThrows(IllegalArgumentException::class.java) { store.dirFor(digest) }
            assertThrows(IllegalArgumentException::class.java) { store.seal(digest) }
            assertThrows(IllegalArgumentException::class.java) { store.setCurrent(digest) }
            assertThrows(IllegalArgumentException::class.java) { store.markBad(digest) }
            assertThrows(IllegalArgumentException::class.java) { store.isBad(digest) }
            assertThrows(IllegalArgumentException::class.java) { store.prune(setOf(digest)) }
        }
        assertFalse(root.exists())
    }

    @Test
    fun currentRoundTripReplacesAtomicallyAndDeletes() {
        assertNull(store.current())
        store.setCurrent(null)
        store.setCurrent(first)
        val pointer = File(root, "current")
        val oldPointer = Files.newInputStream(pointer.toPath())
        oldPointer.use {
            store.setCurrent(second)
            assertEquals("$first\n", it.bufferedReader().readText())
        }
        assertEquals(second, EngineStore(root).current())
        assertEquals("$second\n", pointer.readText())
        assertEquals(listOf("current"), root.list()!!.toList())
        store.setCurrent(null)
        assertNull(store.current())
        assertFalse(pointer.exists())
    }

    @Test
    fun corruptCurrentIsIgnored() {
        root.mkdirs()
        for (text in listOf("", "broken\n", " $first\n", "$first\n$second\n", "$first\n\n")) {
            File(root, "current").writeText(text)
            assertNull(store.current())
        }
        File(root, "current").writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
        assertNull(store.current())
    }

    @Test
    fun badListPersistsWithoutDuplicatesAndClearsOnlyMatchingCurrent() {
        assertFalse(store.isBad(first))
        store.setCurrent(first)
        store.markBad(second)
        assertEquals(first, store.current())
        store.markBad(second)
        store.markBad(first)
        assertNull(store.current())
        assertTrue(EngineStore(root).isBad(first))
        assertTrue(store.isBad(second))
        assertFalse(store.isBad(third))
        assertEquals(listOf(second, first), File(root, "bad").readLines())
        assertEquals(setOf("bad"), root.list()!!.toSet())
    }

    @Test
    fun sealRemovesAllWriteBitsAndPreservesExecutableBits() {
        val dir = store.dirFor(first).apply { mkdirs() }
        val nested = File(dir, "nested").apply { mkdir() }
        val engine = File(nested, "libdroidc.so").apply {
            writeText("engine")
            assertTrue(setExecutable(true))
            assertTrue(setWritable(true, false))
        }
        store.seal(first)
        for (file in listOf(dir, nested, engine)) {
            val permissions = Files.getPosixFilePermissions(file.toPath())
            assertFalse(permissions.any { it in setOf(
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.OTHERS_WRITE,
            ) })
        }
        assertTrue(engine.canRead())
        assertTrue(engine.canExecute())
        store.prune(emptySet())
        assertFalse(dir.exists())
    }

    @Test
    fun pruneKeepsCurrentAndExplicitKeepAndLeavesMetadataAlone() {
        store.prune(emptySet())
        for (digest in listOf(first, second, third)) {
            val dir = store.dirFor(digest).apply { mkdirs() }
            File(dir, "libdroidc.so").writeText(digest)
            store.seal(digest)
        }
        val unrelated = File(root, "other").apply { mkdir() }
        store.setCurrent(first)
        store.markBad(third)
        store.prune(setOf(second))
        assertTrue(store.dirFor(first).exists())
        assertTrue(store.dirFor(second).exists())
        assertFalse(store.dirFor(third).exists())
        assertTrue(unrelated.exists())
        assertEquals(first, store.current())
        assertTrue(store.isBad(third))
        store.setCurrent(null)
        store.prune(emptySet())
    }

    @Test
    fun sealAndPruneDoNotFollowSymlinks() {
        val outside = tmp.newFolder("outside")
        val file = File(outside, "untouched").apply { writeText("keep") }
        val permissions = Files.getPosixFilePermissions(file.toPath())
        val dir = store.dirFor(first).apply { mkdirs() }
        Files.createSymbolicLink(File(dir, "link").toPath(), outside.toPath())
        Files.createSymbolicLink(store.dirFor(second).toPath(), outside.toPath())
        store.seal(first)
        assertEquals(permissions, Files.getPosixFilePermissions(file.toPath()))
        store.prune(emptySet())
        assertFalse(dir.exists())
        assertEquals("keep", file.readText())
        assertEquals(permissions, Files.getPosixFilePermissions(file.toPath()))
    }

    private fun engine(digest: String, omit: String? = null): File {
        val dir = store.dirFor(digest).apply { mkdirs() }
        EngineArtifact.REQUIRED_FILES.filterNot { it == omit }.forEach { File(dir, it).writeText(it) }
        store.seal(digest)
        return dir
    }

    @Test
    fun pendingRoundTripAndMarkBadClearsIt() {
        assertNull(store.pending())
        store.setPending(first)
        assertEquals(first, EngineStore(root).pending())
        store.setCurrent(second)
        store.markBad(first)
        assertNull(store.pending())
        assertEquals(second, store.current())
        assertThrows(IllegalArgumentException::class.java) { store.setPending("../x") }
    }

    @Test
    fun versionsAreRecordedPerStagedDigest() {
        engine(first); engine(second)
        assertNull(store.versionOf(first))
        store.recordVersion(first, "0.7.0")
        store.recordVersion(second, "0.7.1")
        store.recordVersion(first, "0.7.0")
        assertEquals("0.7.0", EngineStore(root).versionOf(first))
        assertEquals("0.7.1", store.versionOf(second))
        assertThrows(IllegalArgumentException::class.java) { store.recordVersion(first, "1 2") }
        store.prune(emptySet())
        // A digest whose directory is gone loses its version on the next write.
        engine(third)
        store.recordVersion(third, "1.0.0")
        assertEquals(listOf("$third 1.0.0"), File(root, "versions").readLines())
        store.prune(emptySet())
    }

    @Test
    fun engineDirNeedsEveryFileAsARegularFile() {
        assertEquals(engine(first), store.engineDir(first))
        engine(second, omit = "libusbshim.so")
        assertNull(store.engineDir(second))
        assertNull(store.engineDir(third))
        val outside = tmp.newFolder("elsewhere")
        Files.createSymbolicLink(store.dirFor(third).toPath(), outside.toPath())
        assertNull(store.engineDir(third))
        assertEquals(first, store.digestOfDir(store.dirFor(first)))
        assertNull(store.digestOfDir(File(tmp.root, "sha256-" + "a".repeat(64))))
        assertNull(store.digestOfDir(File(root, "current")))
        store.prune(emptySet())
    }

    @Test
    fun removeAndLeftoversCleanUpWithoutTouchingOthers() {
        engine(first); engine(second)
        val pull = File(root, ".pull-1234").apply { mkdirs() }
        File(pull, "libdroidc.so").writeText("x")
        pull.setWritable(false)
        val partial = File(root, ".droidc-artifact.partial-1-0").apply { mkdirs() }
        store.setCurrent(second)
        store.remove(first)
        store.removeLeftovers()
        assertFalse(store.dirFor(first).exists())
        assertFalse(pull.exists())
        assertFalse(partial.exists())
        assertTrue(store.dirFor(second).exists())
        assertEquals(second, store.current())
        store.setCurrent(null)
        store.prune(emptySet())
    }

    @Test
    fun appStampAndClearedVersions() {
        assertNull(store.appStamp())
        store.setAppStamp("1 0.1.0-mvp.1 abc1234 sha256:x 0.7.1")
        assertEquals("1 0.1.0-mvp.1 abc1234 sha256:x 0.7.1", store.appStamp())
        assertThrows(IllegalArgumentException::class.java) { store.setAppStamp("") }
        assertThrows(IllegalArgumentException::class.java) { store.setAppStamp("a\nb") }
        store.dirFor(first).mkdirs()
        store.recordVersion(first, "0.7.1")
        assertEquals("0.7.1", store.versionOf(first))
        store.clearVersions()
        assertNull(store.versionOf(first))
        store.clearVersions()
        store.prune(emptySet())
    }

    @Test
    fun badEnginesKeepTheirReasonAndVersion() {
        store.markBad(first) // marked before reasons were kept, or without one
        store.recordVersion(second, "0.7.1")
        store.markBad(second, "Engine did not report\na supported host-link protocol  ")
        val bad = store.badEngines()
        assertEquals(listOf(first, second), bad.map { it.digest })
        assertNull(bad[0].version)
        assertNull(bad[0].reason)
        assertEquals("0.7.1", bad[1].version)
        assertEquals("Engine did not report a supported host-link protocol", bad[1].reason)
        assertTrue(store.isBad(first))
        assertTrue(store.isBad(second))
        // Marking again replaces the reason instead of listing the engine twice.
        store.markBad(second, "Failed again")
        assertEquals(listOf("Failed again"), store.badEngines().filter { it.digest == second }.map { it.reason })
        assertEquals(2, store.badEngines().size)
    }

    @Test
    fun aBadFileFromBeforeReasonsWasKeptStillReads() {
        root.mkdirs()
        File(root, "bad").writeText("$first\nnot a digest\n$second\n")
        assertEquals(listOf(first, second), store.badEngines().map { it.digest })
        assertTrue(store.badEngines().all { it.version == null && it.reason == null })
        assertTrue(EngineStore(File(tmp.root, "none")).badEngines().isEmpty())
    }

    @Test
    fun aVeryLongReasonIsCutShort() {
        store.markBad(first, "x".repeat(5000))
        assertEquals(300, store.badEngines().single().reason!!.length)
    }

    @Test
    fun theLastCheckIsKeptUntilCleared() {
        assertNull(store.lastCheck())
        store.recordCheck(1_700_000_000_000L, EngineStore.CheckKind.REJECTED, "0.7.0 is not newer\nthan 0.7.1")
        assertEquals(EngineStore.CheckRecord(1_700_000_000_000L, EngineStore.CheckKind.REJECTED, "0.7.0 is not newer than 0.7.1"),
            store.lastCheck())
        store.recordCheck(5L, EngineStore.CheckKind.UP_TO_DATE, "")
        assertEquals(EngineStore.CheckRecord(5L, EngineStore.CheckKind.UP_TO_DATE, ""), store.lastCheck())
        store.clearCheck()
        assertNull(store.lastCheck())
        File(root, "check").writeText("soon STAGED 0.7.1\n")
        assertNull(store.lastCheck())
        File(root, "check").writeText("5 SOMETHING 0.7.1\n")
        assertNull(store.lastCheck())
    }

    @Test
    fun aStagedEnginesRevisionIsKeptWhileItsDirectoryExists() {
        store.dirFor(first).mkdirs()
        store.recordRevision(first, "31821a323b81ffa6eb859798b921022acd150bb4")
        store.recordRevision(second, "d8533ce")
        assertEquals("31821a323b81ffa6eb859798b921022acd150bb4", store.revisionOf(first))
        assertEquals("d8533ce", store.revisionOf(second))
        // Recording another drops the one whose directory is gone.
        store.recordRevision(third, "abcdef0")
        assertNull(store.revisionOf(second))
        assertEquals("abcdef0", store.revisionOf(third))
        assertThrows(IllegalArgumentException::class.java) { store.recordRevision(first, "short") }
        store.clearVersions()
        assertNull(store.revisionOf(first))
    }
}
