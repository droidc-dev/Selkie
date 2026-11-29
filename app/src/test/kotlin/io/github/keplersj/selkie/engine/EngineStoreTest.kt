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
}
