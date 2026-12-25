package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.AppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class OpenWithTest {
    private val editor = AppEntry(id = "org.gnome.TextEditor.desktop", name = "Text Editor", mimeTypes = listOf("text/plain", "text/markdown"))
    private val zed = AppEntry(id = "dev.zed.Zed.desktop", name = "Zed", mimeTypes = listOf("text/plain"))
    private val broken = AppEntry(id = "x.desktop", name = "Broken", mimeTypes = listOf("text/plain"), available = false)
    private val shell = AppEntry(id = "shell.desktop", name = "Shell part", mimeTypes = listOf("text/plain"), needsDesktop = true)

    @Test fun only_apps_that_say_they_open_the_type_are_listed() {
        val all = listOf(zed, editor, broken, shell)
        assertEquals(listOf("Text Editor", "Zed"), OpenWith.apps(all, "text/plain").map { it.name })
        assertEquals(listOf("Text Editor"), OpenWith.apps(all, "TEXT/Markdown").map { it.name })
        assertEquals(emptyList<AppEntry>(), OpenWith.apps(all, "image/png"))
        assertEquals(emptyList<AppEntry>(), OpenWith.apps(all, null))
    }

    @Test fun the_path_is_named_as_the_container_sees_it() {
        val home = File("/data/droidc/home")
        assertEquals("/home/kepler", OpenWith.guestHome(home, File(home, "kepler")))
        // Several people, or none: Selkie can't say whose Downloads the app would look in.
        assertNull(OpenWith.guestHome(home, home))
        assertNull(OpenWith.guestHome(home, File("/elsewhere/kepler")))
        assertEquals("/home/kepler/Downloads/notes (1).md", OpenWith.guestPath("/home/kepler", File("/x/Downloads/notes (1).md")))
    }

    @Test fun an_unknown_type_is_worded_plainly() {
        assertEquals("this kind of file", OpenWith.kind(null))
        assertEquals("this kind of file", OpenWith.kind("application/octet-stream"))
        assertEquals("text/markdown", OpenWith.kind("text/markdown"))
    }

    @org.junit.Rule @JvmField val tmp = org.junit.rules.TemporaryFolder()

    @org.junit.Test fun a_copy_goes_back_only_when_it_changed_and_is_still_a_plain_file_in_the_home() {
        val home = tmp.newFolder("home")
        val downloads = java.io.File(home, "kepler/Downloads").apply { mkdirs() }
        val copy = java.io.File(downloads, "notes.md").apply { writeText("one") }
        val before = OpenWith.fingerprint(copy)!!
        org.junit.Assert.assertEquals(64, before.length)
        org.junit.Assert.assertNull("unchanged", OpenWith.changedCopy(home, copy.path, before))
        copy.writeText("two")
        org.junit.Assert.assertEquals(copy.canonicalFile, OpenWith.changedCopy(home, copy.path, before))
        val out = java.io.ByteArrayOutputStream()
        org.junit.Assert.assertEquals(3L, OpenWith.sendBack(copy, out))
        org.junit.Assert.assertEquals("two", out.toString())

        // Nothing to compare with, or nothing there.
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, copy.path, null))
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, null, before))
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, java.io.File(downloads, "gone.md").path, before))
        // Outside the home, by name or by dots.
        val secret = tmp.newFile("secret").apply { writeText("key") }
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, secret.path, before))
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, java.io.File(downloads, "../../../secret").path, before))
        // The copy swapped for a link, and a folder on the way swapped for one.
        copy.delete()
        java.nio.file.Files.createSymbolicLink(copy.toPath(), secret.toPath())
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, copy.path, before))
        val inside = java.io.File(home, "kepler/real.md").apply { writeText("x") }
        val link = java.io.File(home, "kepler/Linked")
        java.nio.file.Files.createSymbolicLink(link.toPath(), inside.parentFile.toPath())
        org.junit.Assert.assertNull(OpenWith.changedCopy(home, java.io.File(link, "real.md").path, before))
        org.junit.Assert.assertNotNull(OpenWith.changedCopy(home, inside.path, before))
    }

    /** Root mode's read-back, with the command run by this machine's shell as the container's would. */
    @Test fun a_root_copy_is_read_back_through_the_container_s_shell() {
        val dir = tmp.newFolder("guest")
        val copy = File(dir, "notes it's.md").apply { writeBytes(byteArrayOf(0, 1, 2, '\n'.code.toByte(), -1)) }
        val back = File(tmp.newFolder("cache"), "back")
        fun run(path: String) = ProcessBuilder(OpenWith.readCommand(path)).start()

        assertEquals(true, OpenWith.readBack(run(copy.path), back))
        assertEquals(copy.readBytes().toList(), back.readBytes().toList())
        assertEquals(OpenWith.fingerprint(copy), OpenWith.fingerprint(back))

        // Past the most Selkie takes, nothing is kept.
        assertEquals(false, OpenWith.readBack(run(copy.path), back, most = 2))
        assertEquals(false, back.exists())
        // A link where the copy was, a folder, and nothing at all are refused by the command.
        val link = File(dir, "link.md")
        java.nio.file.Files.createSymbolicLink(link.toPath(), copy.toPath())
        for (path in listOf(link.path, dir.path, File(dir, "gone").path)) {
            assertEquals(path, false, OpenWith.readBack(run(path), back))
            assertEquals(false, back.exists())
        }
        // What didn't come from the command (a message from su, say) isn't taken for the file.
        assertEquals(false, OpenWith.readBack(ProcessBuilder("/bin/sh", "-c", "echo 'su: denied'; cat '${copy.path.replace("'", "'\\''")}'").start(), back))
        assertEquals(false, back.exists())
    }

    @Test fun the_image_s_defaults_are_read_desktop_first_and_never_through_a_link_out() {
        val root = java.nio.file.Files.createTempDirectory("rootfs").toFile()
        val apps = File(root, "usr/share/applications").apply { mkdirs() }
        val outside = java.nio.file.Files.createTempFile("mimeapps", ".list").toFile().apply { writeText("[Default Applications]\ntext/plain=evil.desktop\n") }
        val plain = File(apps, "mimeapps.list").apply { writeText("[Default Applications]\ntext/plain=dev.zed.Zed.desktop\n") }
        val gnome = File(apps, "gnome-mimeapps.list").apply { writeText("[Default Applications]\ntext/plain=org.gnome.TextEditor.desktop;\n") }
        val link = File(apps, "a-mimeapps.list")
        java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
        try {
            val lists = OpenWith.imageDefaults(root)
            assertEquals(listOf("org.gnome.TextEditor.desktop", "dev.zed.Zed.desktop"), lists.map { OpenWith.defaultApp(it, "text/plain") })
            assertEquals(emptyList<String>(), OpenWith.imageDefaults(File(root, "missing")))
        } finally {
            listOf(link, plain, gnome, apps, apps.parentFile!!, apps.parentFile!!.parentFile!!, root, outside).forEach { it.delete() }
        }
    }
}
