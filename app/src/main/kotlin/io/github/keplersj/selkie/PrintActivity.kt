package io.github.keplersj.selkie

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import io.github.keplersj.selkie.link.GuestPrint
import java.io.File

/**
 * A Linux app printed something: opens Android's own print screen on it, with no window of its own, since
 * Android prints only from an activity. The printer, copies and pages are picked there, and nothing is
 * printed before the person says so. The copy goes when that screen is done with it.
 */
class PrintActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = intent.getStringExtra(FILE)?.let { GuestPrint.waiting(this, it) }
        val title = intent.getStringExtra(TITLE)
        // Made again after Android closed Selkie: the print screen lost what it was showing with it.
        if (savedInstanceState != null || file == null || title == null) { file?.delete(); finish(); return }
        runCatching { getSystemService(PrintManager::class.java).print(title, Document(file, title), null) }
            .onFailure { file.delete(); finish() }
    }

    private inner class Document(private val file: File, private val title: String) : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, now: PrintAttributes, cancel: CancellationSignal, done: LayoutResultCallback, extras: Bundle?) {
            if (cancel.isCanceled) return done.onLayoutCancelled()
            // The app already laid it out, so a change of paper changes nothing in it.
            done.onLayoutFinished(PrintDocumentInfo.Builder("$title.pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build(), old == null)
        }

        override fun onWrite(pages: Array<out PageRange>, to: ParcelFileDescriptor, cancel: CancellationSignal, done: WriteResultCallback) {
            Thread {
                val written = runCatching {
                    file.inputStream().use { src -> ParcelFileDescriptor.AutoCloseOutputStream(to).use { src.copyTo(it) } }
                }
                runOnUiThread {
                    if (cancel.isCanceled) done.onWriteCancelled()
                    else if (written.isSuccess) done.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    else done.onWriteFailed(written.exceptionOrNull()?.message)
                }
            }.start()
        }

        override fun onFinish() { file.delete(); finish() }
    }

    companion object {
        private const val FILE = "file"
        private const val TITLE = "title"

        fun intent(context: Context, file: File, title: String): Intent = Intent(context, PrintActivity::class.java)
            .putExtra(FILE, file.name).putExtra(TITLE, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
