package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.platform.AppShortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareToAppTest {
    private val viewer = AppEntry(id = "v.desktop", name = "Viewer", exec = "viewer %U", mimeTypes = listOf("image/png", "image/jpeg"))
    private val single = viewer.copy(id = "s.desktop", name = "Single", exec = "single %f")

    @Test fun an_app_is_offered_only_for_what_it_opens_at_once() {
        val all = listOf(viewer, single)
        assertEquals(listOf(single, viewer), OpenWith.appsForAll(all, listOf("image/png")))
        assertEquals(listOf(viewer), OpenWith.appsForAll(all, listOf("image/png", "image/jpeg")))
        assertEquals(emptyList<AppEntry>(), OpenWith.appsForAll(all, listOf("image/png", "text/plain")))
        assertEquals(emptyList<AppEntry>(), OpenWith.appsForAll(all, emptyList()))
    }

    @Test fun paths_at_the_prompt_run_nothing() {
        assertEquals("'/home/k/a b.png' '/home/k/it'\\''s \$(x).png' ", OpenWith.promptLine(listOf("/home/k/a b.png", "/home/k/it's \$(x).png")))
        // A name with a line break would run what comes before it.
        assertEquals(" ", OpenWith.promptLine(listOf("/home/k/a\nreboot")))
    }

    @Test fun the_containers_default_is_read() {
        val list = "[Added Associations]\ntext/markdown=x.desktop\n[Default Applications]\ntext/plain=\ntext/markdown = org.a.desktop;b.desktop;\n"
        assertEquals("org.a.desktop", OpenWith.defaultApp(list, "text/markdown"))
        assertNull(OpenWith.defaultApp(list, "text/plain"))
        assertNull(OpenWith.defaultApp(null, "text/plain"))
    }

    @Test fun a_shortcut_id_names_its_app() {
        assertEquals("default" to "org.a.desktop", AppShortcuts.fromId(AppShortcuts.id("default", "org.a.desktop")))
        assertNull(AppShortcuts.fromId("place:terminal"))
        assertNull(AppShortcuts.fromId("app:default"))
    }

    @Test fun the_header_leaves_out_what_isn_t_known() {
        assertEquals("3 photos", OpenWith.line("3 photos", null, null))
        assertEquals("a.md · 4.0 KB · from Files", OpenWith.line("a.md", 4096, "Files"))
    }
}
