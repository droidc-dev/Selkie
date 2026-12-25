package io.github.keplersj.selkie.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class ContainerBackupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val note = ContainerBackup.Note(container = "work", image = "ghcr.io/projectbluefin/bluefin-lts:stable", created = "2026-12-24")

    private fun home(): File = File(tmp.root, "src/home").apply {
        File(this, "kepler/Documents").mkdirs()
        File(this, "kepler/Documents/notes.txt").writeText("hello")
        File(this, "kepler/.bashrc").writeText("alias ll='ls -l'\n")
        File(this, "kepler/empty").mkdirs()
        File(this, "kepler/big.bin").writeBytes(ByteArray(70_000) { (it % 251).toByte() })
        File(this, "kepler/run.sh").apply { writeText("#!/bin/sh\n"); Files.setPosixFilePermissions(toPath(), PosixFilePermissions.fromString("rwxr-x---")) }
        Files.createSymbolicLink(File(this, "kepler/link").toPath(), File("Documents/notes.txt").toPath())
        val long = "d".repeat(60)
        File(this, "kepler/$long/$long").mkdirs()
        File(this, "kepler/$long/$long/ünïcode name.txt").writeText("long")
    }

    private fun archive(h: File = home()): ByteArray = ByteArrayOutputStream().also { ContainerBackup.save(h, note, it) }.toByteArray()

    @Test fun a_backup_round_trips_files_folders_links_modes_and_long_names() {
        val src = home()
        val bytes = archive(src)
        assertEquals(0, bytes.size % 512)
        assertEquals(note, ContainerBackup.readNote(ByteArrayInputStream(bytes)))
        val dst = File(tmp.root, "dst/home")
        val r = ContainerBackup.restore(ByteArrayInputStream(bytes), dst)
        assertEquals(0, r.refused)
        assertEquals("hello", File(dst, "kepler/Documents/notes.txt").readText())
        assertEquals("alias ll='ls -l'\n", File(dst, "kepler/.bashrc").readText())
        assertTrue(File(dst, "kepler/empty").isDirectory)
        assertTrue(File(src, "kepler/big.bin").readBytes().contentEquals(File(dst, "kepler/big.bin").readBytes()))
        assertEquals("rwxr-x---", PosixFilePermissions.toString(Files.getPosixFilePermissions(File(dst, "kepler/run.sh").toPath())))
        assertEquals("Documents/notes.txt", Files.readSymbolicLink(File(dst, "kepler/link").toPath()).toString())
        val long = "d".repeat(60)
        assertEquals("long", File(dst, "kepler/$long/$long/ünïcode name.txt").readText())
    }

    @Test fun restoring_replaces_same_named_files_and_leaves_the_rest() {
        val bytes = archive()
        val dst = File(tmp.root, "dst/home").apply {
            File(this, "kepler/Documents").mkdirs()
            File(this, "kepler/Documents/notes.txt").writeText("older")
            File(this, "kepler/Documents/only-here.txt").writeText("keep")
        }
        ContainerBackup.restore(ByteArrayInputStream(bytes), dst)
        assertEquals("hello", File(dst, "kepler/Documents/notes.txt").readText())
        assertEquals("keep", File(dst, "kepler/Documents/only-here.txt").readText())
    }

    private fun hostile(build: (Tar.Writer) -> Unit): ByteArray = ByteArrayOutputStream().also { o ->
        val w = Tar.Writer(o); build(w); w.finish()
    }.toByteArray()

    private fun file(w: Tar.Writer, name: String, text: String) =
        w.put(Tar.Entry(name, Tar.Kind.File, 0x1a4, text.length.toLong()), text.byteInputStream())

    @Test fun a_hostile_backup_cannot_write_outside_the_home_folder() {
        val outside = File(tmp.root, "outside").apply { mkdirs() }
        val bytes = hostile { w ->
            file(w, "home/../../outside/a", "x")
            file(w, "/etc/passwd", "x")
            file(w, "etc/passwd", "x")
            file(w, "home/ok/./b", "x")
            // A link out, then a file through it.
            w.put(Tar.Entry("home/kepler/out", Tar.Kind.Link, 0x1ff, target = outside.path))
            file(w, "home/kepler/out/planted", "x")
            file(w, "home/kepler/fine.txt", "ok")
        }
        val dst = File(tmp.root, "dst/home")
        val r = ContainerBackup.restore(ByteArrayInputStream(bytes), dst)
        assertEquals(0, outside.list()!!.size)
        assertEquals("ok", File(dst, "kepler/fine.txt").readText())
        assertEquals(5, r.refused)
        assertFalse(File(tmp.root, "dst/etc").exists())
    }

    @Test fun a_link_already_in_the_container_is_not_written_through() {
        val outside = File(tmp.root, "outside").apply { mkdirs(); File(this, "victim").writeText("mine") }
        val dst = File(tmp.root, "dst/home").apply { mkdirs() }
        Files.createSymbolicLink(File(dst, "kepler").toPath(), outside.toPath())
        Files.createSymbolicLink(File(dst, "victim").toPath(), File(outside, "victim").toPath())
        val bytes = hostile { w -> file(w, "home/kepler/a", "x"); file(w, "home/victim", "replaced") }
        val r = ContainerBackup.restore(ByteArrayInputStream(bytes), dst)
        assertEquals(1, r.refused)
        assertEquals(listOf("victim"), outside.list()!!.toList())
        // The link itself was replaced by the file; what it pointed at is untouched.
        assertEquals("mine", File(outside, "victim").readText())
        assertEquals("replaced", File(dst, "victim").readText())
        assertFalse(Files.isSymbolicLink(File(dst, "victim").toPath()))
    }

    @Test fun only_a_real_note_is_accepted() {
        assertNull(ContainerBackup.readNote(ByteArrayInputStream(ByteArray(2048))))
        assertNull(ContainerBackup.readNote(ByteArrayInputStream("not a tar".toByteArray())))
        assertNull(ContainerBackup.readNote(ByteArrayInputStream(hostile { w -> file(w, "home/a", "x") })))
        assertNull(ContainerBackup.parseNote("""{"version":1,"container":"../x","image":"ghcr.io/a/b"}"""))
        assertNull(ContainerBackup.parseNote("""{"version":1,"container":"work","image":"a b; rm"}"""))
        assertNull(ContainerBackup.parseNote("""{"version":2,"container":"work","image":"ghcr.io/a/b"}"""))
        assertEquals("work", ContainerBackup.parseNote("""{"version":1,"container":"work","image":"ghcr.io/a/b:1","extra":1}""")!!.container)
        assertEquals("work.selkie-backup.tar", ContainerBackup.fileName("work"))
    }

    @Test fun pax_records_count_their_own_length() {
        assertEquals("12 path=abc\n", Tar.record("path", "abc"))
        val long = Tar.record("path", "x".repeat(200))
        assertEquals(long.length, long.substringBefore(' ').toInt())
        assertEquals(listOf("path" to "a b=c", "linkpath" to "é"), Tar.records(Tar.record("path", "a b=c") + Tar.record("linkpath", "é")))
    }

    @Test fun the_systems_tar_can_read_a_backup() {
        val f = File(tmp.root, "b.tar").apply { writeBytes(archive()) }
        val p = runCatching { ProcessBuilder("tar", "-tf", f.path).redirectErrorStream(true).start() }.getOrNull() ?: return
        val listing = p.inputStream.bufferedReader().readText()
        assertEquals(listing, 0, p.waitFor())
        assertTrue(listing, "selkie-backup.json" in listing && "home/kepler/Documents/notes.txt" in listing)
        assertTrue(listing, "ünïcode name.txt" in listing || "name.txt" in listing)
    }

    @Test fun the_screen_says_what_happened_and_why_a_backup_must_wait() {
        assertEquals("Saved 12 files from work", io.github.keplersj.selkie.ui.backupResult("work", ContainerBackup.Saved(12, 0)))
        assertEquals("Saved 12 files from work. 2 couldn't be read and were left out.",
            io.github.keplersj.selkie.ui.backupResult("work", ContainerBackup.Saved(12, 2)))
        assertEquals("Restored 3 files into work. 1 entries were refused.",
            io.github.keplersj.selkie.ui.restoreResult("work", ContainerBackup.Restored(3, 1)))
        assertNull(io.github.keplersj.selkie.ui.backupBlocked(running = false))
        assertTrue(io.github.keplersj.selkie.ui.backupBlocked(running = true)!!.startsWith("Running"))
        assertEquals("Saved work's files, as root", io.github.keplersj.selkie.ui.backupResult("work", ContainerBackup.Saved(RootBackup.UNCOUNTED, 0)))
        assertEquals("Restored the backup into work, as root. The backup's system changes were left out.",
            io.github.keplersj.selkie.ui.restoreResult("work", ContainerBackup.Restored(RootBackup.UNCOUNTED, 0, 1)))
        assertEquals("Saved 2 backups", io.github.keplersj.selkie.ui.backupAllResult(
            mapOf("a" to ContainerBackup.Saved(RootBackup.UNCOUNTED, 0), "b" to ContainerBackup.Saved(3, 0)), emptyList()))
    }

    @Test fun backing_up_all_says_how_many_which_are_left_out_and_what_happened() {
        val rows = listOf(io.github.keplersj.selkie.ui.BackupRow("default", "", true), io.github.keplersj.selkie.ui.BackupRow("work", "", true),
            io.github.keplersj.selkie.ui.BackupRow("dev", "Running", false))
        assertEquals("Back up all 2", io.github.keplersj.selkie.ui.backupAllTitle(rows))
        assertEquals("One file each, in a folder you choose. Not dev: it is running.", io.github.keplersj.selkie.ui.backupAllNote(rows))
        assertEquals("One file each, in a folder you choose", io.github.keplersj.selkie.ui.backupAllNote(rows.take(2)))
        assertEquals("Saved 2 backups, 15 files in all. 1 couldn't be read and were left out. Couldn't save dev",
            io.github.keplersj.selkie.ui.backupAllResult(mapOf("default" to ContainerBackup.Saved(12, 1), "work" to ContainerBackup.Saved(3, 0)), listOf("dev")))
        assertEquals("Nothing to back up", io.github.keplersj.selkie.ui.backupAllResult(emptyMap(), emptyList()))
    }

    @get:org.junit.Rule val systemTmp = org.junit.rules.TemporaryFolder()

    @Test fun the_systems_changes_go_in_only_when_asked_and_come_out_only_when_asked() {
        val home = systemTmp.newFolder("home"); java.io.File(home, "kepler").mkdirs(); java.io.File(home, "kepler/notes.md").writeText("mine")
        val sys = systemTmp.newFolder("var"); java.io.File(sys, "lib").mkdirs(); java.io.File(sys, "lib/state").writeText("installed")
        val note = ContainerBackup.Note(container = "work", image = "ghcr.io/a/b:1", created = "now")

        val plain = java.io.ByteArrayOutputStream()
        ContainerBackup.save(home, note, plain)
        assertEquals(false, ContainerBackup.readNote(plain.toByteArray().inputStream())!!.system)

        val full = java.io.ByteArrayOutputStream()
        assertEquals(2, ContainerBackup.save(home, note, full, system = sys).files)
        assertEquals(true, ContainerBackup.readNote(full.toByteArray().inputStream())!!.system)

        // Not asked for at restore: the home comes back, /var is left out and said to be.
        val home2 = systemTmp.newFolder("home2"); val sys2 = java.io.File(systemTmp.root, "var2")
        val r = ContainerBackup.restore(full.toByteArray().inputStream(), home2)
        assertEquals(ContainerBackup.Restored(files = 2, refused = 0, leftOut = 2), r)
        assertEquals(false, sys2.exists())
        // Asked for: both come back.
        val r2 = ContainerBackup.restore(full.toByteArray().inputStream(), home2, system = sys2)
        assertEquals(0, r2.leftOut)
        assertEquals("installed", java.io.File(sys2, "lib/state").readText())
        assertEquals("mine", java.io.File(home2, "kepler/notes.md").readText())
        // A link where /var should be is not written through.
        val elsewhere = systemTmp.newFolder("elsewhere"); val link = java.io.File(systemTmp.root, "varlink")
        java.nio.file.Files.createSymbolicLink(link.toPath(), elsewhere.toPath())
        assertTrue(runCatching { ContainerBackup.restore(full.toByteArray().inputStream(), home2, system = link) }.isFailure)
        assertEquals(0, elsewhere.list()!!.size)

        assertTrue(io.github.keplersj.selkie.ui.systemRestoreWarning("ghcr.io/a/b:1", "ghcr.io/a/b:1").endsWith("has there."))
        assertTrue(io.github.keplersj.selkie.ui.systemRestoreWarning("ghcr.io/a/b:1", "ghcr.io/c/d:1").endsWith("may stop working."))
        assertEquals("Restored 2 files into work. The backup's system changes were left out.", io.github.keplersj.selkie.ui.restoreResult("work", r))
    }

    @Test fun the_share_folder_keeps_one_backup_at_a_time() {
        val cache = tmp.newFolder("cache")
        val dir = io.github.keplersj.selkie.ui.BackupShare.freshDir(cache)
        File(dir, "old.tar").writeText("x")
        val again = io.github.keplersj.selkie.ui.BackupShare.freshDir(cache)
        assertEquals(dir, again)
        assertEquals(0, again.list()!!.size)
    }

    @Test fun a_shared_backup_is_restored_only_into_a_container_that_is_here_and_stopped() {
        val ok = io.github.keplersj.selkie.ui.backupArrived("work", "Fedora", here = true, blocked = null)
        assertTrue(ok.canRestore)
        assertFalse(io.github.keplersj.selkie.ui.backupArrived("work", "Fedora", here = false, blocked = null).canRestore)
        val running = io.github.keplersj.selkie.ui.backupArrived("work", "Fedora", here = true, blocked = "Running.")
        assertFalse(running.canRestore)
        assertEquals("Running.", running.body)
    }

    private fun run(cmd: List<String>): Process = ProcessBuilder(cmd).start()

    /** Root mode's backup, with this machine's own tar standing in for the container's. */
    @Test fun a_root_backup_is_made_by_the_container_s_tar_and_restores_either_way() {
        val base = Files.createTempDirectory("root-backup").toFile()
        val guest = java.io.File(base, "guest").apply { mkdir() }
        val long = "d".repeat(120)
        java.io.File(guest, "home/me/$long").mkdirs()
        java.io.File(guest, "home/me/notes.txt").writeText("hello")
        java.io.File(guest, "home/me/$long/deep.txt").writeText("deep")
        Files.createSymbolicLink(java.io.File(guest, "home/me/link").toPath(), java.nio.file.Paths.get("notes.txt"))
        java.io.File(guest, "var/lib").mkdirs()
        java.io.File(guest, "var/lib/state").writeText("state")
        java.io.File(guest, "etc").mkdir()

        val file = java.io.File(base, "work.tar")
        val note = ContainerBackup.Note(container = "work", image = "docker.io/library/debian:stable", created = "now")
        file.outputStream().use { out ->
            assertEquals(RootBackup.UNCOUNTED, RootBackup.save(note.copy(system = true), run(RootBackup.saveCommand(true, guest.path)), out).files)
        }
        val read = file.inputStream().use(ContainerBackup::readNote)!!
        assertTrue(read.owners && read.system)
        assertEquals("work", read.container)

        // Into a container outside root mode: Selkie's own reader takes the other tar's long names.
        val home = java.io.File(base, "plain-home").apply { mkdir() }
        val sys = java.io.File(base, "plain-var").apply { mkdir() }
        val r = file.inputStream().use { ContainerBackup.restore(it, home, sys) }
        assertEquals(0, r.refused)
        assertEquals("hello", java.io.File(home, "me/notes.txt").readText())
        assertEquals("deep", java.io.File(home, "me/$long/deep.txt").readText())
        assertTrue(Files.isSymbolicLink(java.io.File(home, "me/link").toPath()))
        assertEquals("state", java.io.File(sys, "lib/state").readText())

        // Into a root-mode container, with and without the system's changes.
        val two = java.io.File(base, "guest2").apply { mkdir() }
        file.inputStream().use { RootBackup.restore(it, run(RootBackup.restoreCommand(owners = true, system = false, root = two.path))) }
        assertEquals("deep", java.io.File(two, "home/me/$long/deep.txt").readText())
        assertFalse(java.io.File(two, "var").exists())
        assertFalse(java.io.File(two, ContainerBackup.NOTE).exists())
        file.inputStream().use { RootBackup.restore(it, run(RootBackup.restoreCommand(owners = true, system = true, root = two.path))) }
        assertEquals("state", java.io.File(two, "var/lib/state").readText())
    }

    @Test fun a_backup_made_outside_root_mode_restores_into_a_root_container_s_home() {
        val base = Files.createTempDirectory("root-restore").toFile()
        val home = java.io.File(base, "home").apply { mkdir() }
        java.io.File(home, "me").mkdir()
        java.io.File(home, "me/a.txt").writeText("a")
        val sys = java.io.File(base, "var").apply { mkdir() }
        java.io.File(sys, "x").writeText("x")
        val file = java.io.File(base, "plain.tar")
        val note = ContainerBackup.Note(container = "work", image = "docker.io/library/debian:stable", created = "now")
        file.outputStream().use { ContainerBackup.save(home, note, it, sys) }

        val guest = java.io.File(base, "guest").apply { mkdir() }
        java.io.File(guest, "home/me").mkdirs()
        java.io.File(guest, "home/me/kept.txt").writeText("kept")
        // The system's changes are never asked of a backup without owners.
        assertEquals(listOf("home"), RootBackup.restoreCommand(owners = false, system = true).takeLast(1))
        val r = file.inputStream().use { RootBackup.restore(it, run(RootBackup.restoreCommand(false, false, guest.path)), leftOut = 1) }
        assertEquals(1, r.leftOut)
        assertEquals("a", java.io.File(guest, "home/me/a.txt").readText())
        assertEquals("kept", java.io.File(guest, "home/me/kept.txt").readText())
        assertFalse(java.io.File(guest, "var").exists())
    }

    @Test fun what_isn_t_a_tar_is_reported_not_saved() {
        val out = java.io.ByteArrayOutputStream()
        val note = ContainerBackup.Note(container = "work", image = "docker.io/library/debian:stable")
        val e = runCatching { RootBackup.save(note, run(listOf("sh", "-c", "echo 'su: permission denied' >&2; exit 1")), out) }.exceptionOrNull()
        assertEquals("su: permission denied", e?.message)
        assertEquals(0, out.size())
        // Its output can end before it says why.
        val late = runCatching { RootBackup.save(note, run(listOf("sh", "-c", "exec >&-; sleep 0.3; echo 'su: not now' >&2; exit 1")), out) }.exceptionOrNull()
        assertEquals("su: not now", late?.message)
        assertEquals("This container has no tar program. Install tar in it and try again.", RootBackup.failure(127, "sh: tar: not found"))
        val gone = runCatching { RootBackup.save(note, run(RootBackup.saveCommand(false, "/nonexistent-root")), out) }.exceptionOrNull()
        assertTrue(gone is java.io.IOException)
    }
}
