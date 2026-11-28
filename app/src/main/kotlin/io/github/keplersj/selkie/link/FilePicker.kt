package io.github.keplersj.selkie.link

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Open and Save dialogs from the desktop, shown as Android's document picker. `droidc host-link` serves
 * the FileChooser portal and sends each dialog as a `file-chooser` line with a `dir`, a new directory in
 * the container's `/run`. [FilePickerActivity] shows the picker, the picked documents are copied into that
 * directory through Selkie's side of the `/run` bind, and the answer goes back as `file-chooser-result`.
 *
 * A save creates the document on Android and answers with an empty file of the same name in `dir`; each
 * `file-saved` line after that copies the file back to the document.
 */
object FilePicker {
    private const val TAG = "SelkieFilePicker"
    private const val GUEST_RUN = "/run/"

    enum class Mode { OPEN, SAVE }

    data class Request(
        val id: String,
        val mode: Mode,
        val title: String?,
        val multiple: Boolean,
        val mimeTypes: List<String>,
        val currentName: String?,
        /** Where picks go, as the guest sees it. */
        val guestDir: String,
    )

    /** A dialog the activity is showing, and where to answer it. */
    class Pending(val request: Request, val hostDir: File, private val send: (String) -> Unit) {
        /** The activity showed it; set from the main thread. */
        @Volatile var shown = false
        /** Answers once, and forgets the dialog. */
        fun answer(line: String) {
            if (pending.remove(request.id, this)) send(line)
        }
    }

    private val pending = ConcurrentHashMap<String, Pending>()
    /** Saved files by request id: the Android document and the file the guest writes. */
    private val saves = ConcurrentHashMap<String, Pair<Uri, File>>()

    fun parse(body: JsonObject): Request? = runCatching {
        val id = body["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val mode = when (body["mode"]?.jsonPrimitive?.contentOrNull) {
            "open" -> Mode.OPEN
            "save" -> Mode.SAVE
            else -> return null
        }
        val dir = body["dir"]?.jsonPrimitive?.contentOrNull ?: return null
        val filters = (body["filters"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val mimes = filters.flatMap { f ->
            val listed = (f["mime_types"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
            listed.ifEmpty {
                (f["patterns"] as? JsonArray).orEmpty().mapNotNull { mimeForPattern(it.jsonPrimitive.contentOrNull) }
            }
        }.distinct()
        Request(
            id = id,
            mode = mode,
            title = body["title"]?.jsonPrimitive?.contentOrNull,
            multiple = body["multiple"]?.jsonPrimitive?.booleanOrNull == true,
            mimeTypes = mimes,
            currentName = body["current_name"]?.jsonPrimitive?.contentOrNull?.let { safeName(it) },
            guestDir = dir,
        )
    }.getOrNull()

    /** A filter pattern's MIME type, for the few the picker needs to know (`*.png`); null otherwise. */
    fun mimeForPattern(pattern: String?): String? {
        val ext = pattern?.removePrefix("*.")?.takeIf { it != pattern && it.all(Char::isLetterOrDigit) } ?: return null
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
    }

    /** The MIME types to give the picker: everything when the dialog filters on nothing it knows. */
    fun pickerTypes(r: Request): Array<String> = r.mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray()

    /**
     * Selkie's side of [guestDir] in the container whose `/run` is [run], or null when it isn't a plain
     * directory under `/run/droidc-files`.
     */
    fun hostDir(run: File, guestDir: String): File? {
        if (!guestDir.startsWith("$GUEST_RUN$DIR/")) return null
        val rest = guestDir.removePrefix(GUEST_RUN)
        val parts = rest.split('/')
        if (parts.size != 2 || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return File(run, rest)
    }

    /** A display name as one plain file name. */
    fun safeName(name: String): String? {
        val n = name.replace('/', '_').filterNot { it.isISOControl() }.trim()
        return n.takeIf { it.isNotEmpty() && it != "." && it != ".." }?.take(MAX_NAME)
    }

    /** [name], or `name (2).ext` and on, so two picks with one name don't overwrite each other. */
    fun uniqueIn(dir: File, name: String): File {
        var f = File(dir, name)
        var n = 2
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        while (f.exists()) { f = File(dir, "${name.substring(0, dot)} ($n)${name.substring(dot)}"); n++ }
        return f
    }

    fun filesLine(id: String, files: List<String>): String = buildJsonObject {
        put("kind", "file-chooser-result"); put("id", id)
        put("files", buildJsonArray { files.forEach { add(JsonPrimitive(it)) } })
    }.toString()

    fun cancelledLine(id: String): String = buildJsonObject {
        put("kind", "file-chooser-result"); put("id", id); put("cancelled", true)
    }.toString()

    fun errorLine(id: String, error: String): String = buildJsonObject {
        put("kind", "file-chooser-result"); put("id", id); put("error", error)
    }.toString()

    /** Keeps [r] for the activity to show. False when its directory isn't one droidc would use. */
    fun begin(run: File, r: Request, answer: (String) -> Unit): Boolean {
        val dir = hostDir(run, r.guestDir) ?: return false
        pending[r.id] = Pending(r, dir, answer)
        return true
    }

    /** The dialog the activity was started for, marked as shown. */
    fun show(id: String): Pending? = pending[id]?.also { it.shown = true }

    /** Answers a dialog the activity never showed (Android didn't let it start). */
    fun abandonUnshown(id: String, why: String) {
        pending[id]?.takeIf { !it.shown }?.answer(errorLine(id, why))
    }

    /** Copies the picked documents into the dialog's directory and answers with their guest paths. */
    fun deliverOpened(resolver: ContentResolver, p: Pending, uris: List<Uri>) {
        val id = p.request.id
        if (uris.isEmpty()) return p.answer(cancelledLine(id))
        try {
            p.hostDir.mkdirs()
            val files = uris.map { uri ->
                val name = displayName(resolver, uri)?.let { safeName(it) } ?: "file"
                val target = uniqueIn(p.hostDir, name)
                val input = resolver.openInputStream(uri) ?: error("$uri can't be read")
                input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
                "${p.request.guestDir}/${target.name}"
            }
            p.answer(filesLine(id, files))
        } catch (e: Exception) {
            Log.w(TAG, "copying a pick failed", e)
            p.answer(errorLine(id, "the file couldn't be copied: ${e.message}"))
        }
    }

    /** Answers a save with an empty file named like the new document, and remembers the document. */
    fun deliverCreated(resolver: ContentResolver, p: Pending, uri: Uri?) {
        val id = p.request.id
        if (uri == null) return p.answer(cancelledLine(id))
        try {
            p.hostDir.mkdirs()
            val name = displayName(resolver, uri)?.let { safeName(it) } ?: p.request.currentName ?: "file"
            val target = File(p.hostDir, name)
            target.createNewFile()
            saves[id] = uri to target
            p.answer(filesLine(id, listOf("${p.request.guestDir}/${target.name}")))
        } catch (e: Exception) {
            Log.w(TAG, "preparing a save failed", e)
            p.answer(errorLine(id, "the file couldn't be prepared: ${e.message}"))
        }
    }

    /** A `file-saved` line: copies the guest's file back to the Android document it was saved as. */
    fun saved(resolver: ContentResolver, body: JsonObject) {
        val id = body["id"]?.jsonPrimitive?.contentOrNull ?: return
        val (uri, file) = saves[id] ?: run {
            Log.w(TAG, "a save nobody started ($id)")
            return
        }
        try {
            val out = resolver.openOutputStream(uri, "wt") ?: error("$uri can't be written")
            out.use { o -> file.inputStream().use { i -> i.copyTo(o) } }
            Log.i(TAG, "saved ${file.length()} bytes to Android")
        } catch (e: Exception) {
            Log.w(TAG, "copying a save back failed", e)
        }
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** droidc's directory for picks, under the container's `/run`. */
    const val DIR = "droidc-files"
    private const val MAX_NAME = 200
}
