package io.github.keplersj.selkie.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The scripts root runs, run here by this machine's shell on real folders. */
class RootFilesTest {
    @org.junit.Rule @JvmField val tmp = org.junit.rules.TemporaryFolder()
    private val sh = listOf("/bin/sh", "-c")

    private fun home(): Pair<File, File> {
        val home = tmp.newFolder("home")
        val me = File(home, "kepler").apply { mkdir() }
        File(me, "Documents").mkdir()
        File(me, "Documents/notes it's.md").writeText("hello")
        File(me, "empty.txt").writeText("")
        File(me, ".ssh").mkdir()
        return home to me
    }

    @Test fun a_folder_lists_plain_files_and_folders_only() {
        val (home, me) = home()
        val secret = tmp.newFile("secret").apply { writeText("key") }
        Files.createSymbolicLink(File(me, "link").toPath(), secret.toPath())
        val top = RootFiles.entries(RootFiles.run(sh, RootFiles.listScript(home, "")).lines)!!
        assertEquals(listOf("Documents" to true, "empty.txt" to false), top.map { it.name to it.dir })
        val docs = RootFiles.entries(RootFiles.run(sh, RootFiles.listScript(home, "Documents")).lines)!!
        assertEquals(listOf(RootFiles.Entry("notes it's.md", false, 5, docs[0].modified)), docs)
        assertTrue(docs[0].modified > 1_000_000_000)
        val one = RootFiles.entries(RootFiles.run(sh, RootFiles.statScript(home, "Documents/notes it's.md")).lines)!!
        assertEquals("notes it's.md", one.single().name)
        // A folder that isn't there, and a script that never ran, are not an empty folder.
        assertEquals(RootFiles.NO_FOLDER, RootFiles.run(sh, RootFiles.listScript(home, "Gone")).code)
        assertNull(RootFiles.entries(listOf("su: denied")))
    }

    @Test fun with_two_people_the_home_offered_is_home_itself() {
        val (home, _) = home()
        File(home, "guest").mkdir()
        val top = RootFiles.entries(RootFiles.run(sh, RootFiles.listScript(home, "")).lines)!!
        assertEquals(listOf("guest", "kepler"), top.map { it.name })
        assertEquals(listOf("Documents", "empty.txt"),
            RootFiles.entries(RootFiles.run(sh, RootFiles.listScript(home, "kepler")).lines)!!.map { it.name })
    }

    @Test fun no_link_is_followed_out_of_the_home() {
        val (home, me) = home()
        val outside = tmp.newFolder("outside")
        val secret = File(outside, "secret").apply { writeText("key") }
        Files.createSymbolicLink(File(me, "Escape").toPath(), outside.toPath())
        Files.createSymbolicLink(File(me, "Documents/link.md").toPath(), secret.toPath())
        val to = tmp.newFile("staged")
        assertEquals(RootFiles.NO_FOLDER, RootFiles.run(sh, RootFiles.listScript(home, "Escape")).code)
        assertEquals(RootFiles.NO_FOLDER, RootFiles.run(sh, RootFiles.readScript(home, "Escape/secret", to)).code)
        assertEquals(RootFiles.NOT_A_FILE, RootFiles.run(sh, RootFiles.readScript(home, "Documents/link.md", to)).code)
        assertEquals("", to.readText())
        assertEquals(RootFiles.NOT_A_FILE, RootFiles.run(sh, RootFiles.readScript(home, "Documents", to)).code)
        // Writing where a link waits replaces the link: what it pointed at is untouched.
        val from = tmp.newFile("new").apply { writeText("mine") }
        assertEquals(0, RootFiles.run(sh, RootFiles.writeScript(home, "Documents/link.md", from)).code)
        assertEquals("key", secret.readText())
        assertEquals("mine", File(me, "Documents/link.md").readText())
        assertTrue(!Files.isSymbolicLink(File(me, "Documents/link.md").toPath()))
        assertEquals(RootFiles.NO_FOLDER, RootFiles.run(sh, RootFiles.writeScript(home, "Escape/x", from)).code)
        assertEquals(listOf("secret"), outside.list()!!.toList())
        // Deleting a link removes the link.
        assertEquals(0, RootFiles.run(sh, RootFiles.deleteScript(home, "Escape")).code)
        assertEquals("key", secret.readText())
    }

    @Test fun files_are_read_written_made_renamed_and_removed() {
        val (home, me) = home()
        val to = tmp.newFile("staged")
        assertEquals(0, RootFiles.run(sh, RootFiles.readScript(home, "Documents/notes it's.md", to)).code)
        assertEquals("hello", to.readText())
        to.writeText("changed")
        assertEquals(0, RootFiles.run(sh, RootFiles.writeScript(home, "Documents/notes it's.md", to)).code)
        assertEquals("changed", File(me, "Documents/notes it's.md").readText())
        assertEquals(listOf("notes it's.md"), File(me, "Documents").list()!!.toList())
        assertEquals(RootFiles.NOT_A_FILE, RootFiles.run(sh, RootFiles.writeScript(home, "Documents", to)).code)

        val names = RootFiles.candidates("notes it's.md")!!
        assertEquals(listOf("notes it's.md", "notes it's (1).md", "notes it's (2).md"), names.take(3))
        val made = RootFiles.run(sh, RootFiles.createScript(home, "Documents", names, dir = false))
        assertEquals("notes it's (1).md", RootFiles.made(made.lines))
        assertEquals("changed", File(me, "Documents/notes it's.md").readText())
        val folder = RootFiles.run(sh, RootFiles.createScript(home, "", RootFiles.candidates("Documents")!!, dir = true))
        assertEquals("Documents (1)", RootFiles.made(folder.lines))
        assertTrue(File(me, "Documents (1)").isDirectory)
        assertEquals(RootFiles.NO_NAME, RootFiles.run(sh, RootFiles.createScript(home, "", listOf("Documents"), dir = true)).code)
        assertNull(RootFiles.candidates(".."))
        assertNull(RootFiles.candidates(""))

        assertEquals(RootFiles.NO_NAME, RootFiles.run(sh, RootFiles.renameScript(home, "empty.txt", "Documents")).code)
        assertEquals(0, RootFiles.run(sh, RootFiles.renameScript(home, "empty.txt", "full.txt")).code)
        assertTrue(File(me, "full.txt").isFile && !File(me, "empty.txt").exists())
        assertEquals(RootFiles.NOT_A_FILE, RootFiles.run(sh, RootFiles.renameScript(home, "empty.txt", "x")).code)

        assertEquals(0, RootFiles.run(sh, RootFiles.deleteScript(home, "Documents")).code)
        assertTrue(!File(me, "Documents").exists())
        assertEquals(listOf(".ssh", "Documents (1)", "full.txt"), me.list()!!.sorted())
    }
}
