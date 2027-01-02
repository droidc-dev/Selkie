package dev.droidc.portal

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

/**
 * A Linux app's Print (canvas: Perm-Quiet, Printing). droidc's Print portal copies the app's PDF to
 * `print/<n>.pdf` under the container's picks directory and sends a `print` line; the host copies that one
 * file out without following links and opens Android's print screen on its copy. Only for a container
 * connected to Android (the caller checks).
 */
object GuestPrint {
    /** droidc `print.rs`: the folder, and the most it hands over. */
    const val DIR = "print"
    const val MAX_BYTES = 256L shl 20
    private const val MAX_TITLE = 120
    private val NAME = Regex("[0-9]{1,10}\\.pdf")

    data class Request(val name: String, val title: String)

    /** The line's request, or null when it names anything but one of droidc's files. */
    fun parse(body: JsonObject): Request? {
        fun text(k: String) = runCatching { body[k]?.jsonPrimitive?.contentOrNull }.getOrNull()
        val name = text("name")?.takeIf(NAME::matches) ?: return null
        val title = text("title").orEmpty().map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(MAX_TITLE)
        return Request(name, title.ifEmpty { "Document" })
    }

    /** `Report · default`, as Android's print queue lists it: the document, and [from] where it came. */
    fun jobTitle(r: Request, from: String): String = "${r.title} · $from"

    private fun folder(context: Context) = File(context.cacheDir, "printing")

    /**
     * Copies the document the guest staged under [run] (the container's `/run`) to the app's cache, and takes the
     * guest's copy away. Null when there is no such PDF. Not for the main thread.
     */
    fun take(context: Context, run: File, r: Request): File? {
        val to = File(folder(context).apply { mkdirs() }, "${UUID.randomUUID()}.pdf")
        val ok = runCatching { to.outputStream().use { FilePicker.takeStaged(run, DIR, r.name, MAX_BYTES, it) } }.getOrDefault(false)
        if (ok && isPdf(to)) return to
        to.delete()
        return null
    }

    internal fun isPdf(f: File): Boolean = runCatching {
        val start = ByteArray(5)
        f.inputStream().use { it.read(start) } == 5 && String(start, Charsets.US_ASCII) == "%PDF-"
    }.getOrDefault(false)

    /**
     * Opens Android's print screen on [r] as [title]. False when there is nothing to print or Android
     * didn't let the screen start. Not for the main thread.
     */
    fun show(context: Context, run: File, r: Request, title: String): Boolean {
        val file = take(context, run, r) ?: return false
        return runCatching { context.startActivity(PrintActivity.intent(context, file, title)) }
            .onFailure { file.delete() }.isSuccess
    }

    /** The copy called [name] waiting to be printed, by its plain name only. */
    fun waiting(context: Context, name: String): File? =
        folder(context).listFiles()?.firstOrNull { it.name == name && it.isFile }

    /** Forgets copies left from a print screen that never opened or never finished. */
    fun clear(context: Context) { folder(context).listFiles()?.forEach { it.delete() } }
}
