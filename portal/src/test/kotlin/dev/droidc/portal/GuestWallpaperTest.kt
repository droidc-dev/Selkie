package dev.droidc.portal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class GuestWallpaperTest {
    @get:Rule val tmp = TemporaryFolder()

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
        fun body(s: String) = Json.parseToJsonElement(s).jsonObject
        assertEquals(GuestWallpaper.Request("image", 1), GuestWallpaper.parse(body("""{"kind":"set-wallpaper","name":"image","on":"background"}""")))
        assertEquals(3, GuestWallpaper.parse(body("""{"name":"image","on":"both"}"""))!!.which)
        assertEquals(2, GuestWallpaper.which("lockscreen"))
        assertEquals(1, GuestWallpaper.which(null))
        assertNull(GuestWallpaper.parse(body("""{"name":"../../etc/passwd"}""")))
        assertNull(GuestWallpaper.parse(body("""{"on":"both"}""")))
    }
}
