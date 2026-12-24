package io.github.keplersj.selkie.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class AndroidAppsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun an_app_link_names_a_package_and_nothing_else() {
        assertEquals("org.example.app", AndroidApps.packageFrom("android-app://org.example.app"))
        assertEquals("org.example.app", AndroidApps.packageFrom("android-app://org.example.app/"))
        assertNull(AndroidApps.packageFrom("android-app://org.example.app/http/evil.example/x"))
        assertNull(AndroidApps.packageFrom("android-app://org.example.app#Intent;end"))
        assertNull(AndroidApps.packageFrom("android-app://nodots"))
        assertNull(AndroidApps.packageFrom("https://org.example.app"))
        assertTrue(OpenUri.allowed("android-app://org.example.app"))
        assertFalse(OpenUri.allowed("android-app://org.example.app?x=1"))
        assertTrue(OpenUri.allowed("https://example.org/a"))
        assertFalse(OpenUri.allowed("intent://x"))
    }

    @Test fun an_entry_opens_the_app_and_a_label_cannot_add_lines() {
        val e = AndroidApps.desktopEntry(AndroidApps.Launcher("org.example.app", "Maps\nExec=rm -rf ~"))
        assertTrue(e.contains("Name=MapsExec=rm -rf ~\n"))
        assertEquals(1, e.lines().count { it.startsWith("Exec=") })
        assertTrue(e.contains("Exec=droidc open android-app://org.example.app\n"))
        assertTrue(AndroidApps.desktopEntry(AndroidApps.Launcher("org.example.app", " ")).contains("Name=org.example.app\n"))
    }

    @Test fun syncing_writes_selkies_entries_and_removes_only_selkies() {
        val home = tmp.newFolder("home"); File(home, "kepler").mkdirs()
        val dir = AndroidApps.appsDir(home)!!
        assertEquals(File(home, "kepler/.local/share/applications"), dir)
        assertEquals(2, AndroidApps.sync(dir, listOf(AndroidApps.Launcher("org.a.one", "One"), AndroidApps.Launcher("org.a.two", "Two"),
            AndroidApps.Launcher("bad pkg", "Bad"))))
        File(dir, "mine.desktop").writeText("[Desktop Entry]\n")
        assertEquals(1, AndroidApps.sync(dir, listOf(AndroidApps.Launcher("org.a.two", "Two"))))
        assertEquals(listOf("mine.desktop", "selkie-android-org.a.two.desktop"), dir.list()!!.sorted())
        assertEquals(0, AndroidApps.clear(dir))
        assertEquals(listOf("mine.desktop"), dir.list()!!.toList())
    }

    @Test fun nothing_is_written_through_a_link_or_without_one_person() {
        // No single person's folder: nowhere to put them.
        assertNull(AndroidApps.appsDir(tmp.newFolder("empty")))
        val home = tmp.newFolder("home2"); val person = File(home, "kepler"); person.mkdirs()
        val elsewhere = tmp.newFolder("elsewhere")
        Files.createSymbolicLink(File(person, ".local").toPath(), elsewhere.toPath())
        assertEquals(0, AndroidApps.sync(AndroidApps.appsDir(home)!!, listOf(AndroidApps.Launcher("org.a.one", "One"))))
        assertEquals(0, elsewhere.list()!!.size)
        // Turning it off where nothing was ever written creates nothing.
        val home3 = tmp.newFolder("home3"); File(home3, "kepler").mkdirs()
        AndroidApps.clear(AndroidApps.appsDir(home3)!!)
        assertFalse(File(home3, "kepler/.local").exists())
    }

    @Test fun a_staged_wallpaper_is_read_only_as_a_plain_file_in_its_folder() {
        val base = tmp.newFolder("guest"); val run = File(base, "run")
        val dir = File(run, "droidc-files/wallpaper"); dir.mkdirs()
        File(dir, "image").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(3, FilePicker.readStaged(run, "wallpaper", "image", 10)!!.size)
        assertNull("over the limit", FilePicker.readStaged(run, "wallpaper", "image", 2))
        assertNull(FilePicker.readStaged(run, "wallpaper", "../image", 10))
        assertNull(FilePicker.readStaged(run, "wallpaper", "missing", 10))
        // A link in place of the file, or of the folder, is not followed.
        val secret = tmp.newFile("secret"); secret.writeText("x")
        Files.createSymbolicLink(File(dir, "linked").toPath(), secret.toPath())
        assertNull(FilePicker.readStaged(run, "wallpaper", "linked", 10))
        val elsewhere = tmp.newFolder("elsewhere"); File(elsewhere, "image").writeText("x")
        Files.createSymbolicLink(File(run, "droidc-files/other").toPath(), elsewhere.toPath())
        assertNull(FilePicker.readStaged(run, "other", "image", 10))
    }

    @Test fun a_wallpaper_request_names_droidcs_one_file() {
        fun body(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
        assertEquals(GuestWallpaper.Request("image", 1), GuestWallpaper.parse(body("""{"kind":"set-wallpaper","name":"image","on":"background"}""")))
        assertEquals(3, GuestWallpaper.parse(body("""{"name":"image","on":"both"}"""))!!.which)
        assertEquals(2, GuestWallpaper.which("lockscreen"))
        assertEquals(1, GuestWallpaper.which(null))
        assertNull(GuestWallpaper.parse(body("""{"name":"../../etc/passwd"}""")))
        assertNull(GuestWallpaper.parse(body("""{"on":"both"}""")))
    }

    /** Root mode's sync, run by this machine's shell as whoever runs the tests. */
    @Test fun theRootScriptKeepsOnlyTheWantedEntries() {
        val base = java.nio.file.Files.createTempDirectory("android-apps").toFile()
        val home = java.io.File(base, "home").apply { mkdir() }
        val me = java.io.File(home, "me").apply { mkdir() }
        val stage = java.io.File(base, "stage").apply { mkdir() }
        fun staged(vararg pkgs: String) = pkgs.associate { p ->
            AndroidApps.fileName(p) to java.io.File(stage, AndroidApps.fileName(p)).apply {
                writeText(AndroidApps.desktopEntry(AndroidApps.Launcher(p, "App $p")))
            }
        }
        fun run(script: String): Int = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            .apply { inputStream.readBytes() }.waitFor()
        val dir = java.io.File(me, ".local/share/applications")

        // Nothing wanted and nothing there: nothing is made.
        assertEquals(0, run(AndroidApps.rootScript(home, emptyMap())))
        assertFalse(java.io.File(me, ".local").exists())

        assertEquals(0, run(AndroidApps.rootScript(home, staged("org.example.one", "org.example.two"))))
        java.io.File(dir, "mine.desktop").writeText("[Desktop Entry]\n")
        assertEquals(listOf("mine.desktop", "selkie-android-org.example.one.desktop", "selkie-android-org.example.two.desktop"),
            dir.list()!!.sorted())
        assertEquals(AndroidApps.desktopEntry(AndroidApps.Launcher("org.example.one", "App org.example.one")),
            java.io.File(dir, "selkie-android-org.example.one.desktop").readText())

        // One uninstalled: its entry goes, the person's own stays.
        assertEquals(0, run(AndroidApps.rootScript(home, staged("org.example.two"))))
        assertEquals(listOf("mine.desktop", "selkie-android-org.example.two.desktop"), dir.list()!!.sorted())
        assertEquals(0, run(AndroidApps.rootScript(home, emptyMap())))
        assertEquals(listOf("mine.desktop"), dir.list()!!.sorted())

        // A link where a directory should be is refused, and nothing is written through it.
        val other = java.io.File(home, "other-place").apply { mkdir() }
        val linked = java.io.File(base, "home2").apply { mkdir() }
        val you = java.io.File(linked, "you").apply { mkdir() }
        java.nio.file.Files.createSymbolicLink(java.io.File(you, ".local").toPath(), other.toPath())
        assertEquals(4, run(AndroidApps.rootScript(linked, staged("org.example.one"))))
        assertEquals(emptyList<String>(), other.list()!!.toList())
        // Two people: Selkie can't tell whose grid it is.
        assertEquals(3, run(AndroidApps.rootScript(home, staged("org.example.one"))))
    }
}
