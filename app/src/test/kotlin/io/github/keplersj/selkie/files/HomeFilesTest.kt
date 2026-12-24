package io.github.keplersj.selkie.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class HomeFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun home(): File = File(tmp.root, "droidc/home").apply {
        File(this, "kepler/Documents").mkdirs()
        File(this, "kepler/Documents/notes.txt").writeText("hi")
        File(this, "kepler/Documents/Zeta").mkdirs()
        File(this, "kepler/.ssh").mkdirs()
        File(this, "kepler/.ssh/id_ed25519").writeText("secret")
        File(this, "kepler/.bashrc").writeText("x")
    }

    @Test fun ids_round_trip_and_bad_ones_are_refused() {
        val d = HomeFiles.parse("default:Documents/notes.txt")!!
        assertEquals("default", d.container)
        assertEquals("notes.txt", d.name)
        assertEquals("default:Documents", d.parent!!.id)
        assertEquals("default:", d.parent!!.parent!!.id)
        assertNull(HomeFiles.parse("default:").let { it!!.parent })
        assertEquals("work:a/b", HomeFiles.parse("work:a")!!.child("b").id)
        for (bad in listOf(null, "", "default", ":x", "Bad Name:x", "default:../etc", "default:a/../b", "default:.ssh/id",
            "default:a//b", "default:/abs", "default:a/.hidden", "../x:a"))
            assertNull("$bad", HomeFiles.parse(bad))
    }

    @Test fun the_one_persons_folder_is_the_top() {
        val h = home()
        assertEquals(File(h, "kepler"), HomeFiles.top(h))
        File(h, "guest").mkdirs()
        assertEquals(h, HomeFiles.top(h))
        assertNull(HomeFiles.top(File(tmp.root, "none")))
        assertEquals(File("/r/home"), HomeFiles.homeDir(File("/r"), "default"))
        assertEquals(File("/r/containers/work/home"), HomeFiles.homeDir(File("/r"), "work"))
    }

    @Test fun hidden_files_stay_out() {
        val top = HomeFiles.top(home())!!
        assertEquals(listOf("Documents"), HomeFiles.children(top).map { it.name })
        assertEquals(listOf("Zeta", "notes.txt"), HomeFiles.children(File(top, "Documents")).map { it.name })
        assertNull(HomeFiles.resolve(top, ".ssh/id_ed25519"))
        assertNull(HomeFiles.resolve(top, ".bashrc"))
        assertEquals(File(top, "Documents/notes.txt"), HomeFiles.resolve(top, "Documents/notes.txt"))
        assertEquals(top, HomeFiles.resolve(top, ""))
        assertNull(HomeFiles.resolve(top, "Documents/missing"))
        assertNull(HomeFiles.resolve(top, "Documents/notes.txt/deeper"))
    }

    @Test fun a_link_planted_by_the_container_leads_nowhere() {
        val top = HomeFiles.top(home())!!
        val private = File(tmp.root, "selkie-private").apply { mkdirs(); File(this, "prefs.xml").writeText("token") }
        Files.createSymbolicLink(File(top, "Documents/out").toPath(), private.toPath())
        Files.createSymbolicLink(File(top, "Documents/file-link").toPath(), File(private, "prefs.xml").toPath())
        Files.createSymbolicLink(File(top, "Documents/up").toPath(), File("..").toPath())
        // Not listed, and not reachable by name either.
        assertEquals(listOf("Zeta", "notes.txt"), HomeFiles.children(File(top, "Documents")).map { it.name })
        assertNull(HomeFiles.resolve(top, "Documents/out"))
        assertNull(HomeFiles.resolve(top, "Documents/out/prefs.xml"))
        assertNull(HomeFiles.resolve(top, "Documents/file-link"))
        assertNull(HomeFiles.resolve(top, "Documents/up/.ssh"))
        // A home folder that is itself a link is not offered at all.
        val linked = File(tmp.root, "linked-home")
        Files.createSymbolicLink(linked.toPath(), private.toPath())
        assertNull(HomeFiles.top(linked))
        assertNull(HomeFiles.resolve(linked, ""))
    }

    @Test fun a_new_file_takes_nothings_place() {
        val docs = File(HomeFiles.top(home())!!, "Documents")
        assertEquals("new.md", HomeFiles.freeName(docs, "new.md"))
        assertEquals("notes (1).txt", HomeFiles.freeName(docs, "notes.txt"))
        File(docs, "notes (1).txt").writeText("")
        assertEquals("notes (2).txt", HomeFiles.freeName(docs, "notes.txt"))
        assertEquals("Zeta (1)", HomeFiles.freeName(docs, "Zeta"))
        // A name can't make a hidden file or climb out.
        assertEquals("bashrc", HomeFiles.freeName(docs, ".bashrc"))
        assertEquals("_.._x", HomeFiles.freeName(docs, "/../x"))
        assertNull(HomeFiles.freeName(docs, ""))
        assertNull(HomeFiles.freeName(docs, "..."))
        // A dangling link's name is taken too: writing through it would follow it.
        Files.createSymbolicLink(File(docs, "trap.txt").toPath(), File(tmp.root, "elsewhere").toPath())
        assertEquals("trap (1).txt", HomeFiles.freeName(docs, "trap.txt"))
    }

    @Test fun the_summary_says_whether_it_runs() {
        assertEquals("Linux home folder · running", HomeFiles.summary(true))
        assertEquals("Linux home folder · stopped", HomeFiles.summary(false))
    }

    private fun person(): File = tmp.newFolder("person")

    @Test fun `recent files come newest first, without hidden ones or links`() {
        val top = person()
        val docs = File(top, "Documents").apply { mkdir() }
        fun file(at: File, time: Long) = at.apply { writeText("x"); setLastModified(time) }
        file(File(top, "old.txt"), 1_000_000); file(File(docs, "new.txt"), 3_000_000); file(File(top, "mid.txt"), 2_000_000)
        file(File(top, ".bash_history"), 9_000_000)
        java.nio.file.Files.createSymbolicLink(File(top, "link.txt").toPath(), File(docs, "new.txt").toPath())
        assertEquals(listOf("Documents/new.txt", "mid.txt", "old.txt"), HomeFiles.recent(top).map { it.first })
        assertEquals(1, HomeFiles.recent(top, most = 1).size)
        assertEquals(listOf("mid.txt", "old.txt"), HomeFiles.recent(top, depth = 0).map { it.first })
    }

    @Test fun `deleting moves to the desktop's Trash when it has one`() {
        val top = person()
        val f = File(top, "a b.txt").apply { writeText("one") }
        val at = java.time.LocalDateTime.of(2026, 12, 24, 10, 5, 7)
        assertEquals(false, HomeFiles.trash(top, f, "/home/me/a b.txt", at))
        assertEquals(true, f.exists())
        val bin = File(top, ".local/share/Trash")
        File(bin, "files").mkdirs(); File(bin, "info").mkdirs()
        assertEquals(true, HomeFiles.trash(top, f, "/home/me/a b.txt", at))
        assertEquals("one", File(bin, "files/a b.txt").readText())
        assertEquals("[Trash Info]\nPath=/home/me/a%20b.txt\nDeletionDate=2026-12-24T10:05:07\n", File(bin, "info/a b.txt.trashinfo").readText())
        // A second of the same name takes nobody's place.
        f.writeText("two")
        assertEquals(true, HomeFiles.trash(top, f, "/home/me/a b.txt", at))
        assertEquals("two", File(bin, "files/a b.txt.1").readText())
        assertEquals("one", File(bin, "files/a b.txt").readText())
    }
}
