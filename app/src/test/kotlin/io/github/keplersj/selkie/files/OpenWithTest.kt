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
}
