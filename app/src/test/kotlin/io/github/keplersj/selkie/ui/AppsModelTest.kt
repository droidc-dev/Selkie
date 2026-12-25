package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.AppOrigin
import io.github.keplersj.selkie.engine.DroidcOutcome
import io.github.keplersj.selkie.engine.HiddenApp
import io.github.keplersj.selkie.engine.SelkieJson
import io.github.keplersj.selkie.engine.apps
import io.github.keplersj.selkie.engine.launchAvailabilityProblem
import io.github.keplersj.selkie.engine.unavailableDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsModelTest {
    private fun app(name: String, vararg categories: String, origin: AppOrigin = AppOrigin.IMAGE) =
        AppEntry(id = "$name.desktop", name = name, categories = categories.toList(), argv = listOf(name.lowercase()),
            origin = origin, path = "/usr/share/applications/$name.desktop")

    @Test fun readsDroidcsAppList() {
        val json = """{"container":"default","apps":[{"id":"org.gnome.TextEditor.desktop","name":"Text Editor",
            "generic_name":null,"comment":"Edit text files","categories":["Utility"],"keywords":[],"mime_types":["text/plain"],
            "exec":"gnome-text-editor %U","argv":["gnome-text-editor"],"terminal":false,"only_show_in":[],
            "needs_desktop":false,"dbus_activatable":true,"startup_wm_class":null,"origin":"user-flatpak",
            "path":"/usr/share/applications/org.gnome.TextEditor.desktop",
            "icon":{"name":"org.gnome.TextEditor","host_path":"/data/x.svg","format":"svg"},
            "actions":[{"id":"new-window","name":"New Window","argv":["gnome-text-editor","--new-window"]}]}],
            "hidden":[{"id":"mimeinfo.desktop","origin":"image","reason":"no-display"}]}"""
        val l = DroidcOutcome.Success(SelkieJson.parseToJsonElement(json)).apps()
        val a = l.apps.single()
        assertEquals(AppOrigin.USER_FLATPAK, a.origin)
        assertEquals("/data/x.svg", a.icon?.hostPath)
        assertEquals(listOf("text/plain"), a.mimeTypes)
        assertEquals("New Window", a.actions.single().name)
        assertEquals("no-display", l.hidden.single().reason)
        assertEquals(true, a.available)
        assertNull(a.unavailableReason)
    }

    @Test fun readsAvailabilityAndExplainsReasons() {
        val json = """{"apps":[
            {"id":"a.desktop","name":"A","available":true,"unavailable_reason":null},
            {"id":"b.desktop","name":"B","available":false,"unavailable_reason":"exec-not-found"},
            {"id":"c.desktop","name":"C","available":false,"unavailable_reason":"try-exec-not-found"},
            {"id":"d.desktop","name":"D","available":false,"unavailable_reason":"flatpak-not-installed"},
            {"id":"e.desktop","name":"E","available":false,"unavailable_reason":"new-reason"},
            {"id":"f.desktop","name":"F","available":false}]}"""
        val entries = DroidcOutcome.Success(SelkieJson.parseToJsonElement(json)).apps().apps
        assertEquals(true, entries[0].available)
        assertEquals("exec-not-found", entries[1].unavailableReason)
        assertEquals(listOf("The program in Exec was not found.", "The program in TryExec was not found.",
            "The Flatpak app is not installed.", "The app cannot start: new-reason", "The app cannot start."),
            entries.drop(1).map { it.unavailableDescription() })
        assertEquals(AppOpen.None, appOpen(entries[1].copy(argv = listOf("b"), needsDesktop = true)))
        assertNull(entries[0].launchAvailabilityProblem())
        assertEquals("The program in Exec was not found.", entries[1].launchAvailabilityProblem())
    }

    @Test fun appListRequiresAnExplicitArray() {
        assertEquals(emptyList<AppEntry>(), DroidcOutcome.Success(SelkieJson.parseToJsonElement("""{"apps":[]}""")).apps().apps)
        listOf("{}", """{"apps":null}""", """{"apps":{}}""").forEach { json ->
            assertThrows(IllegalArgumentException::class.java) {
                DroidcOutcome.Success(SelkieJson.parseToJsonElement(json)).apps()
            }
        }
    }

    @Test fun filtersAreTheMainCategoriesMostUsedFirst() {
        val apps = listOf(app("A", "GNOME", "Utility"), app("B", "Utility"), app("C", "Development"),
            app("D", "AudioVideo", "Player"), app("E", "Network"), app("F", "Game"), app("G", "X-Custom"))
        assertEquals(listOf("Utilities", "Development", "Games", "Internet"), categoryFilters(apps))
        assertNull(mainCategory(apps.last()))
    }

    @Test fun openingDependsOnTheEntry() {
        assertEquals(AppOpen.Alone, appOpen(app("Files")))
        assertEquals(AppOpen.Desktop, appOpen(app("Settings").copy(onlyShowIn = listOf("GNOME"), needsDesktop = true)))
        assertEquals(AppOpen.None, appOpen(app("Htop").copy(terminal = true)))
        assertEquals(AppOpen.None, appOpen(app("Broken").copy(argv = emptyList())))
    }

    @Test fun groupsAndSupportingLines() {
        assertEquals(AppGroup.Flatpak, appGroup(app("Calc", origin = AppOrigin.USER_FLATPAK)))
        val zed = app("Zed", origin = AppOrigin.USER).copy(path = "/var/home/kepler/.local/share/applications/dev.zed.Zed.desktop")
        assertEquals(AppGroup.User, appGroup(zed))
        assertEquals("From ~/.local/share/applications", appSupporting(zed))
        assertEquals("Utilities", appSupporting(app("Files", "Utility")))
        assertEquals("Needs the full desktop", appSupporting(app("Settings").copy(needsDesktop = true)))
    }

    @Test fun hiddenNoteSaysWhy() {
        assertNull(hiddenNote(emptyList()))
        assertEquals("1 entry is hidden: marked not for display.",
            hiddenNote(listOf(HiddenApp("a", reason = "no-display"))))
        assertEquals("12 entries are hidden: marked not for display, or program not installed.",
            hiddenNote(List(9) { HiddenApp("a$it", reason = "hidden") } + List(3) { HiddenApp("b$it", reason = "not-installed") }))
    }

    @Test fun searchTakesEveryWordFromAnyOfTheAppsNames() {
        val app = AppEntry(id = "org.gnome.TextEditor.desktop", name = "Text Editor", comment = "Edit text files")
        assertTrue(matchesApp(app, ""))
        assertTrue(matchesApp(app, "gnome editor"))
        assertTrue(matchesApp(app, " FILES "))
        assertFalse(matchesApp(app, "text browser"))
    }

    @Test fun anAppIsOnTheHomeScreenByItsOwnIconOrAnActions() {
        val app = AppEntry(id = "a.desktop", name = "A")
        assertTrue(isPinned(app, setOf("a.desktop")))
        assertTrue(isPinned(app, setOf("a.desktop#new")))
        assertFalse(isPinned(app, setOf("a.desktop.other")))
    }

    @Test fun containersAreFoundByNameOrImage() {
        val list = listOf(ContainerSummary(name = "work", imageRef = "quay.io/centos-bootc/centos-bootc:stream10", terminals = 0, desktop = false),
            ContainerSummary(name = "play", imageRef = null, terminals = 0, desktop = false))
        assertEquals(listOf("work"), matching(list, "centos").map { it.name })
        assertEquals(listOf("play"), matching(list, "PLA").map { it.name })
        assertEquals(2, matching(list, " ").size)
    }
}
