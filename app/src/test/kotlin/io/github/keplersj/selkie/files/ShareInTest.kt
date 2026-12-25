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

    /** Root mode's copy, run by this machine's shell as whoever runs the tests. */
    @Test fun theRootScriptCopiesWithoutReplacingOrFollowing() {
        val home = tmp.newFolder("home")
        val me = java.io.File(home, "me").apply { mkdir() }
        java.io.File(home, ".hidden").mkdir()
        val a = tmp.newFile("0").apply { writeText("one") }
        val b = tmp.newFile("1").apply { writeText("two") }
        fun run(script: String): Pair<Int, List<String>> {
            val p = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readLines()
            return p.waitFor() to out
        }
        val script = ShareIn.rootScript(home, "Downloads", listOf(a to "it's a note.txt", b to "it's a note.txt", a to "../up", b to ""))!!
        val (code, out) = run(script)
        val dir = java.io.File(me, "Downloads")
        assertEquals(0, code)
        assertEquals(listOf("it's a note.txt", "it's a note (1).txt", "_up", "shared").map { java.io.File(dir, it) }, ShareIn.saved(out))
        // Where the app finds the first one, and nothing outside one person's Downloads.
        assertEquals("/home/me/Downloads/it's a note.txt", OpenWith.guestPathOf(home, ShareIn.saved(out).first()))
        assertEquals(null, OpenWith.guestPathOf(home, java.io.File(home, "me/.ssh/x")))
        assertEquals(null, OpenWith.guestPathOf(home, java.io.File("/etc/passwd")))
        assertEquals("a b" to ".txt", ShareIn.nameParts("a\nb.txt".replace("\n", " ")))
        assertEquals("ab" to ".txt", ShareIn.nameParts("a\nb.txt"))
        assertEquals(listOf("_up", "it's a note (1).txt", "it's a note.txt", "shared"), dir.list()!!.sorted())
        assertEquals("one", java.io.File(dir, "it's a note.txt").readText())
        assertEquals("two", java.io.File(dir, "it's a note (1).txt").readText())

        // A link where the folder should be is refused, and so is a home with two people or none.
        val elsewhere = tmp.newFolder("elsewhere")
        java.nio.file.Files.createSymbolicLink(java.io.File(me, "Pictures").toPath(), elsewhere.toPath())
        assertEquals(4, run(ShareIn.rootScript(home, "Pictures", listOf(a to "x.png"))!!).first)
        assertEquals(emptyList<String>(), elsewhere.list()!!.toList())
        java.io.File(home, "other").mkdir()
        assertEquals(3, run(ShareIn.rootScript(home, "Downloads", listOf(a to "y"))!!).first)
        assertEquals(null, ShareIn.rootScript(home, ".ssh", listOf(a to "y")))
    }
}
