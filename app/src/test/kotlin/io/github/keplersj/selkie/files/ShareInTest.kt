package io.github.keplersj.selkie.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ShareInTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun the_folder_follows_what_is_shared() {
        assertEquals("Pictures", ShareIn.folder(listOf("image/jpeg", "image/png")))
        assertEquals("Videos", ShareIn.folder(listOf("video/mp4")))
        assertEquals("Music", ShareIn.folder(listOf("audio/ogg")))
        assertEquals("Downloads", ShareIn.folder(listOf("image/jpeg", "application/pdf")))
        assertEquals("Downloads", ShareIn.folder(listOf(null)))
        assertEquals("Downloads", ShareIn.folder(emptyList()))
        assertEquals("3 photos", ShareIn.count(listOf("image/a", "image/b", "image/c")))
        assertEquals("1 file", ShareIn.count(listOf("text/plain")))
        assertEquals("2 files", ShareIn.count(listOf("image/a", "text/plain")))
    }

    @Test fun the_result_says_what_happened() {
        assertEquals("Saved 3 photos to default's Pictures", ShareIn.result(3, 0, "3 photos", "default", "Pictures"))
        assertEquals("Couldn't save to work's Downloads", ShareIn.result(0, 2, "2 files", "work", "Downloads"))
        assertEquals("Saved 1 to work's Downloads. 1 couldn't be copied.", ShareIn.result(1, 1, "2 files", "work", "Downloads"))
    }

    @Test fun a_copy_goes_in_and_takes_nothings_place() {
        val top = File(tmp.root, "home/kepler").apply { mkdirs() }
        val a = ShareIn.save(top, "Pictures", "cat.jpg", "one".byteInputStream())!!
        assertEquals(File(top, "Pictures/cat.jpg"), a)
        assertEquals("one", a.readText())
        val b = ShareIn.save(top, "Pictures", "cat.jpg", "two".byteInputStream())!!
        assertEquals("cat (1).jpg", b.name)
        assertEquals("one", a.readText())
        // A name from another app can't climb out or hide.
        assertEquals("_.._.._etc_passwd", ShareIn.save(top, "Downloads", "/../../etc/passwd", "x".byteInputStream())!!.name)
        assertEquals("bashrc", ShareIn.save(top, "Downloads", ".bashrc", "x".byteInputStream())!!.name)
        assertEquals("shared", ShareIn.save(top, "Downloads", "", "x".byteInputStream())!!.name)
        assertNull(ShareIn.save(top, "../out", "a", "x".byteInputStream()))
        assertNull(ShareIn.save(top, ".config", "a", "x".byteInputStream()))
    }

    @Test fun a_planted_link_is_not_written_through() {
        val top = File(tmp.root, "home/kepler").apply { mkdirs() }
        val private = File(tmp.root, "private").apply { mkdirs() }
        // The container made Downloads a link to somewhere else.
        Files.createSymbolicLink(File(top, "Downloads").toPath(), private.toPath())
        assertNull(ShareIn.save(top, "Downloads", "a.txt", "x".byteInputStream()))
        assertEquals(0, private.list()!!.size)
        // And a file name that is a dangling link gets another name instead of being followed.
        File(top, "Pictures").mkdirs()
        Files.createSymbolicLink(File(top, "Pictures/cat.jpg").toPath(), File(private, "made").toPath())
        assertEquals("cat (1).jpg", ShareIn.save(top, "Pictures", "cat.jpg", "x".byteInputStream())!!.name)
        assertEquals(0, private.list()!!.size)
    }
}
