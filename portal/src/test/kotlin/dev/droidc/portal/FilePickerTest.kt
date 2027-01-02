package dev.droidc.portal

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FilePickerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun body(line: String) = Json.parseToJsonElement(line).jsonObject

    @Test fun dialogsParseWithTheirFilters() {
        val r = FilePicker.parse(body(
            """{"kind":"file-chooser","id":"9-1","mode":"open","title":"Open","multiple":true,
               "filters":[{"name":"Images","patterns":["*.png"],"mime_types":["image/png"]},{"name":"Text","patterns":["*.txt"],"mime_types":["text/plain"]}],
               "dir":"/run/droidc-files/9-1"}""".replace("\n", "")))!!
        assertEquals(FilePicker.Mode.OPEN, r.mode)
        assertTrue(r.multiple)
        assertEquals(listOf("image/png", "text/plain"), r.mimeTypes)
        assertEquals("/run/droidc-files/9-1", r.guestDir)
        val save = FilePicker.parse(body(
            """{"kind":"file-chooser","id":"9-2","mode":"save","current_name":"a/b.txt","dir":"/run/droidc-files/9-2"}"""))!!
        assertEquals("a_b.txt", save.currentName)
        assertArrayEquals(arrayOf("*/*"), FilePicker.pickerTypes(save))
        assertNull(FilePicker.parse(body("""{"kind":"file-chooser","id":"9-3","mode":"folder","dir":"/run/droidc-files/9-3"}""")))
    }

    @Test fun onlyPlainGlobsBecomeTypes() {
        assertNull(FilePicker.mimeForPattern("*"))
        assertNull(FilePicker.mimeForPattern("notes.txt"))
        assertNull(FilePicker.mimeForPattern("*.t?t"))
        assertNull(FilePicker.mimeForPattern(null))
    }

    @Test fun onlyDroidcsPickDirectoriesAreWritten() {
        val run = File("/data/run")
        assertEquals(File(run, "droidc-files/9-1"), FilePicker.hostDir(run, "/run/droidc-files/9-1"))
        assertNull(FilePicker.hostDir(run, "/run/droidc-files/../etc"))
        assertNull(FilePicker.hostDir(run, "/run/droidc-files/9-1/sub"))
        assertNull(FilePicker.hostDir(run, "/run/other/9-1"))
        assertNull(FilePicker.hostDir(run, "/etc"))
        assertNull(FilePicker.hostDir(run, "/run/droidc-files/"))
    }

    @Test fun answersOnTheWire() {
        assertEquals("""{"kind":"file-chooser-result","id":"1-2","files":["/run/droidc-files/1-2/a.txt"]}""",
            FilePicker.filesLine("1-2", listOf("/run/droidc-files/1-2/a.txt")))
        assertEquals("""{"kind":"file-chooser-result","id":"1-2","cancelled":true}""", FilePicker.cancelledLine("1-2"))
        assertEquals("""{"kind":"file-chooser-result","id":"1-2","error":"no"}""", FilePicker.errorLine("1-2", "no"))
    }

    @Test fun twoPicksWithOneNameKeepBoth() {
        assertEquals(listOf("a.txt", "a (2).txt", "a (3).txt"), FilePicker.numbered("a.txt").take(3).toList())
        assertEquals(listOf(".b", ".b (2)"), FilePicker.numbered(".b").take(2).toList())
        assertNull(FilePicker.safeName(".."))
    }

    /** Serves one document, as a provider behind Android's picker would. */
    class Docs : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val f = File(context!!.cacheDir, uri.lastPathSegment!!)
            if (!f.exists()) f.writeText("from android")
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    }

    @Test fun picksAreCopiedForTheGuestAndSavesCopiedBack() {
        Robolectric.setupContentProvider(Docs::class.java, "test.docs")
        val context = RuntimeEnvironment.getApplication()
        val resolver = context.contentResolver
        val run = tmp.newFolder("run")
        // droidc makes each dialog's directory before it asks.
        File(run, "droidc-files/1-1").mkdirs()
        File(run, "droidc-files/1-2").mkdirs()
        val lines = mutableListOf<String>()
        // A pick whose name is taken goes beside it.
        File(run, "droidc-files/1-1/photo.png").writeText("already there")

        val open = FilePicker.parse(body("""{"kind":"file-chooser","id":"1-1","mode":"open","dir":"/run/droidc-files/1-1"}"""))!!
        assertTrue(FilePicker.begin(run, open) { lines += it })
        val p = FilePicker.show("1-1")!!
        FilePicker.deliverOpened(resolver, p, listOf(Uri.parse("content://test.docs/photo.png")))
        assertEquals(FilePicker.filesLine("1-1", listOf("/run/droidc-files/1-1/photo (2).png")), lines.single())
        assertEquals("from android", File(run, "droidc-files/1-1/photo (2).png").readText())
        assertEquals("already there", File(run, "droidc-files/1-1/photo.png").readText())
        // Answered once: the dialog is gone.
        assertNull(FilePicker.show("1-1"))

        lines.clear()
        val save = FilePicker.parse(body("""{"kind":"file-chooser","id":"1-2","mode":"save","current_name":"notes.txt","dir":"/run/droidc-files/1-2"}"""))!!
        assertTrue(FilePicker.begin(run, save) { lines += it })
        FilePicker.deliverCreated(resolver, FilePicker.show("1-2")!!, Uri.parse("content://test.docs/notes.txt"))
        assertEquals(FilePicker.filesLine("1-2", listOf("/run/droidc-files/1-2/notes.txt")), lines.single())
        val guestFile = File(run, "droidc-files/1-2/notes.txt")
        guestFile.writeText("written in the guest")
        FilePicker.saved(resolver, body("""{"kind":"file-saved","id":"1-2","path":"/run/droidc-files/1-2/notes.txt"}"""))
        assertEquals("written in the guest", File(context.cacheDir, "notes.txt").readText())
    }

    @Test fun anUnshownDialogIsAnsweredWithAnError() {
        val lines = mutableListOf<String>()
        val r = FilePicker.parse(body("""{"kind":"file-chooser","id":"2-1","mode":"open","dir":"/run/droidc-files/2-1"}"""))!!
        FilePicker.begin(tmp.newFolder(), r) { lines += it }
        FilePicker.abandonUnshown("2-1", "not shown")
        assertEquals(FilePicker.errorLine("2-1", "not shown"), lines.single())
        // A shown one is left to the picker.
        val r2 = r.copy(id = "2-2", guestDir = "/run/droidc-files/2-2")
        FilePicker.begin(tmp.newFolder(), r2) { lines += it }
        FilePicker.show("2-2")
        FilePicker.abandonUnshown("2-2", "not shown")
        assertEquals(1, lines.size)
    }

}
