package io.github.keplersj.selkie

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.keplersj.selkie.link.FilePicker
import kotlin.concurrent.thread

/**
 * Shows Android's document picker for one Open or Save dialog from the desktop ([FilePicker]), with no
 * window of its own, and finishes once the pick is copied for the guest.
 */
class FilePickerActivity : ComponentActivity() {
    private var id: String? = null

    private val open = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        deliver { p -> FilePicker.deliverOpened(contentResolver, p, listOfNotNull(uri)) }
    }
    private val openMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        deliver { p -> FilePicker.deliverOpened(contentResolver, p, uris) }
    }
    private val createContract = CreateDocument()
    private val create = registerForActivityResult(createContract) { uri ->
        deliver { p -> FilePicker.deliverCreated(contentResolver, p, uri) }
    }

    /** `ACTION_CREATE_DOCUMENT` with the dialog's type, since the stock contract fixes one up front. */
    private class CreateDocument : ActivityResultContracts.CreateDocument("*/*") {
        var type: String = "*/*"
        override fun createIntent(context: Context, input: String): Intent =
            super.createIntent(context, input).setType(type)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID)
        if (savedInstanceState != null) return // The picker is already up; its result still comes here.
        val p = id?.let { FilePicker.show(it) } ?: return finish()
        val r = p.request
        try {
            when {
                r.mode == FilePicker.Mode.SAVE -> {
                    createContract.type = FilePicker.pickerTypes(r).first()
                    create.launch(r.currentName ?: "")
                }
                r.multiple -> openMany.launch(FilePicker.pickerTypes(r))
                else -> open.launch(FilePicker.pickerTypes(r))
            }
        } catch (e: android.content.ActivityNotFoundException) {
            p.answer(FilePicker.errorLine(r.id, "this device has no document picker"))
            finish()
        }
    }

    private fun deliver(work: (FilePicker.Pending) -> Unit) {
        val p = id?.let { FilePicker.show(it) }
        if (p == null) return finish()
        // Copies can be large: off the main thread, then done.
        thread(name = "selkie-file-pick") { work(p) }
        finish()
    }

    companion object {
        const val EXTRA_ID = "io.github.keplersj.selkie.extra.PICK_ID"

        fun start(context: Context, id: String) {
            context.startActivity(
                Intent(context, FilePickerActivity::class.java)
                    .putExtra(EXTRA_ID, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
