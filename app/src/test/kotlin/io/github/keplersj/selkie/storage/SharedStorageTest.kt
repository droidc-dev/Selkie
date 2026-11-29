package io.github.keplersj.selkie.storage

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.SelkieJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedStorageTest {
    private val internal = AndroidVolume("/storage/emulated/0", "Internal shared storage", primary = true, removable = false)
    private val sd = AndroidVolume("/storage/1234-ABCD", "SanDisk SD card", primary = false, removable = true, uuid = "1234-ABCD")

    private fun json(line: String) = SelkieJson.parseToJsonElement(line) as JsonObject

    @Test fun theDefaultIsTermuxsSetWhereALinuxDesktopKeepsIt() {
        val l = SharedStorage.layout(StorageSettings(), listOf(sd, internal), "selkie", granted = true)
        assertEquals(listOf(
            Bind("/storage/emulated/0", "/run/media/selkie/Internal"),
            Bind("/storage/1234-ABCD", "/run/media/selkie/1234-ABCD"),
        ), l.binds)
        val o = json(l.line)
        assertEquals("storage", o["kind"]!!.jsonPrimitive.content)
        val vols = o["volumes"]!!.jsonArray.map { it.jsonObject }
        assertEquals("Internal shared storage", vols[0]["label"]!!.jsonPrimitive.content)
        assertTrue(vols[0]["primary"]!!.jsonPrimitive.boolean)
        assertEquals("/run/media/selkie/1234-ABCD", vols[1]["path"]!!.jsonPrimitive.content)
        assertTrue(vols[1]["removable"]!!.jsonPrimitive.boolean)
        val dirs = o["user_dirs"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(mapOf(
            "DOWNLOAD" to "/run/media/selkie/Internal/Download",
            "DOCUMENTS" to "/run/media/selkie/Internal/Documents",
            "PICTURES" to "/run/media/selkie/Internal/Pictures",
            "MUSIC" to "/run/media/selkie/Internal/Music",
            "VIDEOS" to "/run/media/selkie/Internal/Movies",
        ), dirs)
    }

    @Test fun withoutAccessNothingIsBoundAndTheLineTakesItAllBack() {
        val l = SharedStorage.layout(StorageSettings(), listOf(internal), "selkie", granted = false)
        assertTrue(l.binds.isEmpty())
        val o = json(l.line)
        assertTrue(o["volumes"]!!.jsonArray.isEmpty())
        assertTrue(o["user_dirs"]!!.jsonObject.isEmpty())
    }

    @Test fun theUsersOwnChoicesApply() {
        val s = StorageSettings(volumes = true, userDirs = mapOf("DOWNLOAD" to "Download", "PICTURES" to "DCIM/Camera"),
            extra = listOf(Bind("/storage/emulated/0/Projects", "/mnt/projects/")))
        val l = SharedStorage.layout(s, listOf(internal), "kepler", granted = true)
        assertEquals(listOf(Bind("/storage/emulated/0", "/run/media/kepler/Internal"),
            Bind("/storage/emulated/0/Projects", "/mnt/projects")), l.binds)
        val o = json(l.line)
        assertEquals("/run/media/kepler/Internal/DCIM/Camera", o["user_dirs"]!!.jsonObject["PICTURES"]!!.jsonPrimitive.content)
        assertEquals("projects", o["volumes"]!!.jsonArray[1].jsonObject["label"]!!.jsonPrimitive.content)
    }

    @Test fun drivesOffLeavesOnlyTheUsersOwnFolders() {
        val s = StorageSettings(volumes = false, extra = listOf(Bind("/storage/1234-ABCD/Music", "/root/Music")))
        val l = SharedStorage.layout(s, listOf(internal, sd), "selkie", granted = true)
        assertEquals(listOf(Bind("/storage/1234-ABCD/Music", "/root/Music")), l.binds)
        assertTrue(json(l.line)["user_dirs"]!!.jsonObject.isEmpty())
    }

    @Test fun badEntriesAreLeftOut() {
        val s = StorageSettings(userDirs = mapOf("DOWNLOAD" to "../etc", "NOPE" to "Music", "MUSIC" to "/abs"),
            extra = listOf(Bind("/data/data/other.app", "/mnt/x"), Bind("/storage/emulated/0/a", "/usr/local")))
        val l = SharedStorage.layout(s, listOf(internal), "../evil", granted = true)
        assertEquals(listOf(Bind("/storage/emulated/0", "/run/media/selkie/Internal")), l.binds)
        assertTrue(json(l.line)["user_dirs"]!!.jsonObject.isEmpty())
    }

    @Test fun aSecondDriveWithoutAUuidGetsANameOfItsOwn() {
        val usb = AndroidVolume("/storage/usb", "USB drive", primary = false, removable = true)
        val l = SharedStorage.layout(StorageSettings(), listOf(internal, usb), "selkie", granted = true)
        assertEquals("/run/media/selkie/external-1", l.binds[1].guest)
    }

    @Test fun problemsSayWhatIsWrong() {
        val vols = listOf(internal)
        assertNull(SharedStorage.problem(Bind("/storage/emulated/0/Projects", "/mnt/projects"), vols))
        assertNull(SharedStorage.problem(Bind("/storage/emulated/0", "/root/storage"), vols))
        assertNotNull(SharedStorage.problem(Bind("Projects", "/mnt/projects"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/0/../../data", "/mnt/x"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/01", "/mnt/x"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/0/a", "/proc/self"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/0/a", "/"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/0/a", "/mnt/a:b"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/0/a", "/etc"), vols))
        assertNotNull(SharedStorage.problem(Bind("/storage/emulated/0/a", "/run/media/selkie"), vols))
        assertNull(SharedStorage.problem(Bind("/storage/emulated/0/a", "/run/media/selkie/Projects"), vols))
    }

    @Test fun aBindInsideOrOverAnotherIsLeftOut() {
        val s = StorageSettings(extra = listOf(
            Bind("/storage/emulated/0/a", "/run/media/selkie/Internal/a"),
            Bind("/storage/emulated/0/b", "/mnt/b"),
            Bind("/storage/emulated/0/c", "/mnt/b/c"),
            Bind("/storage/emulated/0/d", "/mnt"),
            Bind("/storage/emulated/0/e", "/mnt/bee"),
        ))
        val l = SharedStorage.layout(s, listOf(internal), "selkie", granted = true)
        assertEquals(listOf("/run/media/selkie/Internal", "/mnt/b", "/mnt/bee"), l.binds.map { it.guest })
    }

    @Test fun paths() {
        assertTrue(SharedStorage.isCleanFolder("DCIM/Camera"))
        assertTrue(!SharedStorage.isCleanFolder(""))
        assertTrue(!SharedStorage.isCleanFolder("a/./b"))
        assertTrue(!SharedStorage.isCleanFolder("a\nb"))
        assertTrue(SharedStorage.isCleanPath("/"))
        assertTrue(!SharedStorage.isCleanPath("/a//b"))
    }

    @Test fun theGuestUserComesFromTheImagesPasswd() {
        val passwd = "root:x:0:0:root:/root:/bin/bash\nkepler:x:10234:10234::/home/kepler:/bin/bash\n"
        assertEquals("kepler", SharedStorage.userName(passwd, 10234))
        assertNull(SharedStorage.userName(passwd, 10500))
    }

    @Test fun settingsRoundTripAndOldFieldsDefault() {
        val s = StorageSettings(volumes = false, userDirs = emptyMap(), extra = listOf(Bind("/storage/emulated/0/a", "/mnt/a")))
        assertEquals(s, SelkieJson.decodeFromString(StorageSettings.serializer(), SelkieJson.encodeToString(StorageSettings.serializer(), s)))
        assertEquals(StorageSettings(), SelkieJson.decodeFromString(StorageSettings.serializer(), "{}"))
    }
}
