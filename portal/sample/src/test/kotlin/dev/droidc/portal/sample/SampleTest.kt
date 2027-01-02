package dev.droidc.portal.sample

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import dev.droidc.portal.FilePickerActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** The whole way round: a process asks, Android's picker opens, and the process reads what was picked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SampleTest {
    /** Serves one document, as a provider behind Android's picker would. */
    class Docs : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val f = File(context!!.cacheDir, "doc").apply { writeText("from android") }
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    }

    private fun <T : Any> wait(what: String, get: () -> T?): T {
        repeat(200) {
            ShadowLooper.idleMainLooper()
            get()?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError("no $what")
    }

    @Test fun a_process_asks_for_a_file_and_reads_the_one_picked() {
        Robolectric.setupContentProvider(Docs::class.java, "test.docs")
        val sample = Robolectric.buildActivity(SampleActivity::class.java).setup().get()
        sample.button.performClick()
        val started = wait("picker") { shadowOf(sample).nextStartedActivity }
        assertEquals(FilePickerActivity::class.java.name, started.component!!.className)

        val picker = Robolectric.buildActivity(FilePickerActivity::class.java, started).setup().get()
        val asked = shadowOf(picker).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        shadowOf(picker).receiveResult(asked.intent, Activity.RESULT_OK,
            Intent().setData(Uri.parse("content://test.docs/photo.png")))

        val said = wait("answer") { sample.text.text.toString().takeIf { "done" in it } }
        assertTrue(said, "Linux reads photo.png: 12 bytes" in said)
        sample.finish()
    }
}
