package dev.droidc.portal

import android.net.Uri
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * The guest can write everything under its `/run`, where picks and saves go, so any of it may be a link to
 * anywhere the app can reach. `outside` stands in for such a place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FilePickerLinksTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun body(line: String) = Json.parseToJsonElement(line).jsonObject
    private val context get() = RuntimeEnvironment.getApplication()
    private val resolver get() = context.contentResolver
    private val lines = mutableListOf<String>()
    private lateinit var run: File
    private lateinit var outside: File
    private lateinit var l2s: File

    @Before fun setUp() {
        Robolectric.setupContentProvider(FilePickerTest.Docs::class.java, "test.docs")
        run = tmp.newFolder("guest", "run")
        outside = tmp.newFolder("outside")
        l2s = tmp.newFolder("proot-l2s")
    }

    private fun link(at: File, to: File) = link(at, to.absolutePath)

    private fun link(at: File, to: String) {
        at.parentFile!!.mkdirs()
        Files.createSymbolicLink(at.toPath(), File(to).toPath())
    }

    private fun pending(id: String, mode: String): FilePicker.Pending {
        val r = FilePicker.parse(body(
            """{"kind":"file-chooser","id":"$id","mode":"$mode","dir":"/run/droidc-files/$id"}"""))!!
        assertTrue(FilePicker.begin(run, r, l2s) { lines += it })
        return FilePicker.show(id)!!
    }

    private fun open(id: String) =
        FilePicker.deliverOpened(resolver, pending(id, "open"), listOf(Uri.parse("content://test.docs/photo.png")))

    private fun create(id: String) =
        FilePicker.deliverCreated(resolver, pending(id, "save"), Uri.parse("content://test.docs/$id.txt"))

    /** The Android document behind [id]'s save. */
    private fun document(id: String) = File(context.cacheDir, "$id.txt")

    private fun saved(id: String) = FilePicker.saved(resolver,
        body("""{"kind":"file-saved","id":"$id"}"""))

    private fun assertRefused() = assertTrue(lines.toString(), "\"error\"" in lines.single())

    private fun assertNothingOutside() = assertEquals(emptyList<String>(), outside.walk().drop(1).map { it.name }.toList())

    @Test fun aPickDoesNotFollowALinkAtTheFilesDirectory() {
        File(outside, "1-1").mkdirs()
        link(File(run, "droidc-files"), outside)
        open("1-1")
        assertEquals(emptyList<String>(), File(outside, "1-1").list()!!.toList())
        assertRefused()
    }

    @Test fun aPickDoesNotFollowALinkAtTheDialogsDirectory() {
        link(File(run, "droidc-files/1-2"), outside)
        open("1-2")
        assertNothingOutside()
        assertRefused()
    }

    @Test fun aPickDoesNotFollowALinkAtRunItself() {
        File(outside, "droidc-files/1-3").mkdirs()
        run.delete()
        link(run, outside)
        open("1-3")
        assertEquals(emptyList<String>(), File(outside, "droidc-files/1-3").list()!!.toList())
        assertRefused()
    }

    @Test fun aPickGoesBesideADanglingLinkOfItsName() {
        link(File(run, "droidc-files/1-4/photo.png"), File(outside, "planted"))
        open("1-4")
        assertNothingOutside()
        assertEquals(FilePicker.filesLine("1-4", listOf("/run/droidc-files/1-4/photo (2).png")), lines.single())
        assertEquals("from android", File(run, "droidc-files/1-4/photo (2).png").readText())
    }

    @Test fun aSaveIsNotPreparedThroughALinkedDirectory() {
        link(File(run, "droidc-files/2-1"), outside)
        create("2-1")
        assertNothingOutside()
        assertRefused()
    }

    @Test fun aSaveIsNotPreparedOnALinkAlreadyThere() {
        val private = File(outside, "private").apply { writeText("the app's own") }
        link(File(run, "droidc-files/2-2/2-2.txt"), private)
        create("2-2")
        assertRefused()
        document("2-2").writeText("before")
        saved("2-2")
        assertEquals("before", document("2-2").readText())
    }

    @Test fun aSaveThatBecameALinkOutOfTheFilesDirectoryIsNotCopiedBack() {
        val private = File(outside, "private").apply { writeText("the app's own") }
        File(run, "droidc-files/2-3").mkdirs()
        create("2-3")
        val file = File(run, "droidc-files/2-3/2-3.txt")
        file.delete()
        link(file, private)
        document("2-3").writeText("before")
        saved("2-3")
        // Neither copied nor emptied.
        assertEquals("before", document("2-3").readText())
    }

    @Test fun aSaveWhoseDirectoryBecameALinkIsNotCopiedBack() {
        File(outside, "2-4.txt").writeText("the app's own")
        val dir = File(run, "droidc-files/2-4").apply { mkdirs() }
        create("2-4")
        assertTrue(File(dir, "2-4.txt").delete() && dir.delete())
        link(dir, outside)
        document("2-4").writeText("before")
        saved("2-4")
        assertEquals("before", document("2-4").readText())
    }

    /** droidc's document store moves a Flatpak app's file and leaves a relative link where it was. */
    @Test fun aSaveMovedIntoDroidcsDocumentStoreIsStillCopiedBack() {
        File(run, "droidc-files/3-1").mkdirs()
        create("3-1")
        val file = File(run, "droidc-files/3-1/3-1.txt")
        val moved = File(run, "droidc-files/doc/by-app/org.example.App/abc/3-1.txt")
        moved.parentFile!!.mkdirs()
        assertTrue(file.renameTo(moved))
        link(file, "../doc/by-app/org.example.App/abc/3-1.txt")
        moved.writeText("written by the app")
        saved("3-1")
        assertEquals("written by the app", document("3-1").readText())
    }

    /** PRoot's link2symlink turns a hard-linked file into a link, through another, into its own directory. */
    @Test fun aSaveThatWasHardLinkedIsStillCopiedBack() {
        File(run, "droidc-files/3-2").mkdirs()
        create("3-2")
        val file = File(run, "droidc-files/3-2/3-2.txt")
        File(l2s, ".l2s.3-2.txt0001.0002").writeText("hard-linked")
        link(File(l2s, ".l2s.3-2.txt0001"), File(l2s, ".l2s.3-2.txt0001.0002"))
        file.delete()
        link(file, File(l2s, ".l2s.3-2.txt0001"))
        saved("3-2")
        assertEquals("hard-linked", document("3-2").readText())
    }

    @Test fun aLinkIntoTheLink2symlinkDirectoryReachesOnlyItsFiles() {
        File(l2s, "other").writeText("not one of PRoot's")
        File(run, "droidc-files/3-3").mkdirs()
        create("3-3")
        val file = File(run, "droidc-files/3-3/3-3.txt")
        file.delete()
        link(file, File(l2s, "other"))
        document("3-3").writeText("before")
        saved("3-3")
        assertEquals("before", document("3-3").readText())
    }
}
