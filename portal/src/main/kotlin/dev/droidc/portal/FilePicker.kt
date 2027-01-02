package dev.droidc.portal

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.util.concurrent.ConcurrentHashMap

/**
 * Open and Save dialogs from the desktop, shown as Android's document picker. `droidc host-link` serves
 * the FileChooser portal and sends each dialog as a `file-chooser` line with a `dir`, a new directory in
 * the container's `/run`. [FilePickerActivity] shows the picker, the picked documents are copied into that
 * directory through the host's side of the `/run` bind, and the answer goes back as `file-chooser-result`.
 *
 * A save creates the document on Android and answers with an empty file of the same name in `dir`; each
 * `file-saved` line after that copies the file back to the document.
 *
 * The guest can write everything under its `/run`, so what is there may be a link to anywhere the app can
 * reach. Files are created and read relative to directories opened one by one without following links.
 */
object FilePicker {
    private const val TAG = "PortalFiles"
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
    class Pending(val request: Request, val hostDir: File, val l2s: File?, private val send: (String) -> Unit) {
        /** The activity showed it; set from the main thread. */
        @Volatile var shown = false
        /** Answers once, and forgets the dialog. */
        fun answer(line: String) {
            if (pending.remove(request.id, this)) send(line)
        }
    }

    private val pending = ConcurrentHashMap<String, Pending>()
    /** An Android document, the file the guest writes for it, and PRoot's link2symlink directory. */
    private class Save(val document: Uri, val file: File, val l2s: File?)

    /** Saved files by request id. */
    private val saves = ConcurrentHashMap<String, Save>()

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
     * The host's side of [guestDir] in the container whose `/run` is [run], or null when it isn't a plain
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

    /** [name], then `name (2).ext` and on, so two picks with one name don't overwrite each other. */
    fun numbered(name: String): Sequence<String> {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return sequenceOf(name) +
            generateSequence(2) { it + 1 }.map { "${name.substring(0, dot)} ($it)${name.substring(dot)}" }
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

    /**
     * Keeps [r] for the activity to show. False when its directory isn't one droidc would use. [l2s] is
     * where PRoot's link2symlink keeps hard-linked files, which a saved file may have become a link to.
     */
    fun begin(run: File, r: Request, l2s: File? = null, answer: (String) -> Unit): Boolean {
        val dir = hostDir(run, r.guestDir) ?: return false
        pending[r.id] = Pending(r, dir, l2s, answer)
        return true
    }

    /**
     * Shows Android's document picker for [r], in the container whose `/run` is [run] on this side; [answer]
     * gets the one line that goes back. From any thread.
     */
    fun ask(context: Context, run: File, r: Request, l2s: File? = null, answer: (String) -> Unit) {
        if (!begin(run, r, l2s, answer)) return answer(errorLine(r.id, "not a directory picks are written to"))
        val main = Handler(Looper.getMainLooper())
        main.post {
            FilePickerActivity.start(context, r.id)
            // Android may not let a background start through; the dialog shouldn't wait forever on that.
            main.postDelayed({ abandonUnshown(r.id, "Android didn't show the document picker") }, START_TIMEOUT_MS)
        }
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
            val files = inPickDirectory(p.hostDir) { dir ->
                uris.map { uri ->
                    val name = displayName(resolver, uri)?.let { safeName(it) } ?: "file"
                    val input = resolver.openInputStream(uri) ?: error("$uri can't be read")
                    input.use { i ->
                        val (target, channel) = createUnique(dir, name)
                        Channels.newOutputStream(channel).use { o -> i.copyTo(o) }
                        "${p.request.guestDir}/$target"
                    }
                }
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
            val name = displayName(resolver, uri)?.let { safeName(it) } ?: p.request.currentName ?: "file"
            inPickDirectory(p.hostDir) { dir ->
                try {
                    create(dir, name).close()
                } catch (e: FileAlreadyExistsException) {
                    check(isRegularFile(dir, name)) { "$name is already there, and isn't a file" }
                }
            }
            saves[id] = Save(uri, File(p.hostDir, name), p.l2s)
            p.answer(filesLine(id, listOf("${p.request.guestDir}/$name")))
        } catch (e: Exception) {
            Log.w(TAG, "preparing a save failed", e)
            p.answer(errorLine(id, "the file couldn't be prepared: ${e.message}"))
        }
    }

    /** A `file-saved` line: copies the guest's file back to the Android document it was saved as. */
    fun saved(resolver: ContentResolver, body: JsonObject) {
        val id = body["id"]?.jsonPrimitive?.contentOrNull ?: return
        val save = saves[id] ?: run {
            Log.w(TAG, "a save nobody started ($id)")
            return
        }
        try {
            // The guest's file first: opening the document empties it.
            val bytes = openSaved(save).use { i ->
                val out = resolver.openOutputStream(save.document, "wt") ?: error("${save.document} can't be written")
                out.use { o -> i.copyTo(o) }
            }
            Log.i(TAG, "saved $bytes bytes to Android")
        } catch (e: Exception) {
            Log.w(TAG, "copying a save back failed", e)
        }
    }

    /** The dialog's directory, `<base>/run/droidc-files/<id>`: the guest can write from `run` down. */
    private fun <T> inPickDirectory(hostDir: File, use: (SecureDirectoryStream<Path>) -> T): T {
        val files = hostDir.parentFile!!
        val run = files.parentFile!!
        return inDirectory(run.parentFile!!, listOf(run.name, files.name, hostDir.name), use)
    }

    /**
     * The file [name] in the folder [folder] of the picks directory under [run], read whole: null when
     * it is missing, isn't a plain file, is empty or is over [max] bytes. No link is followed on the way.
     */
    fun readStaged(run: File, folder: String, name: String, max: Int): ByteArray? = runCatching {
        if (listOf(folder, name).any { it.isEmpty() || it == "." || it == ".." || '/' in it }) return null
        inDirectory(run.parentFile!!, listOf(run.name, DIR, folder)) { dir ->
            if (!isRegularFile(dir, name)) return@inDirectory null
            val options = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            Channels.newInputStream(dir.newByteChannel(Paths.get(name), options)).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > max) return@inDirectory null
                    out.write(buf, 0, n)
                }
                out.toByteArray().takeIf { it.isNotEmpty() }
            }
        }
    }.getOrNull()

    /**
     * [readStaged] for a file too big to hold: copies it to [out], up to [max] bytes, and removes the guest's.
     * False when there is no such regular file or it is too big.
     */
    fun takeStaged(run: File, folder: String, name: String, max: Long, out: java.io.OutputStream): Boolean = runCatching {
        if (listOf(folder, name).any { it.isEmpty() || it == "." || it == ".." || '/' in it }) return false
        inDirectory(run.parentFile!!, listOf(run.name, DIR, folder)) { dir ->
            if (!isRegularFile(dir, name)) return@inDirectory false
            val options = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            val whole = Channels.newInputStream(dir.newByteChannel(Paths.get(name), options)).use { input ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > max) return@use false
                    out.write(buf, 0, n)
                }
                total > 0
            }
            dir.deleteFile(Paths.get(name))
            whole
        }
    }.getOrDefault(false)

    /**
     * The file the guest wrote for [save]. droidc's document store moves a Flatpak app's file and leaves a
     * relative link where it was, and link2symlink does much the same for a hard-linked one, so links are
     * followed as far as they stay in `droidc-files` or end at one of link2symlink's files.
     */
    private fun openSaved(save: Save): InputStream {
        val files = save.file.parentFile!!.parentFile!!
        val run = files.parentFile!!
        val real = save.file.toPath().toRealPath()
        /** [real] read from the directory [names] below [base], or null when it isn't in there. */
        fun openIn(base: File, names: List<String>): InputStream? {
            val root = names.fold(base.toPath().toRealPath()) { path, name -> path.resolve(name) }
            if (!real.startsWith(root) || real == root) return null
            val below = root.relativize(real).map { it.toString() }
            return inDirectory(base, names + below.dropLast(1)) { dir ->
                check(isRegularFile(dir, below.last())) { "$real isn't a file" }
                val options = setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                Channels.newInputStream(dir.newByteChannel(Paths.get(below.last()), options))
            }
        }
        return openIn(run.parentFile!!, listOf(run.name, files.name))
            ?: save.l2s?.takeIf { real.fileName.toString().startsWith(".l2s.") }
                ?.let { openIn(it.parentFile!!, listOf(it.name)) }
            ?: error("${save.file} leads out of the container's picks")
    }

    /**
     * Opens [names] one below the other under [base], a directory the guest can't write, failing on a link
     * or anything else that isn't a directory. What [use] does is relative to the directory opened, so the
     * guest can't redirect it by replacing one of them meanwhile.
     */
    private fun <T> inDirectory(base: File, names: List<String>, use: (SecureDirectoryStream<Path>) -> T): T {
        val opened = mutableListOf<SecureDirectoryStream<Path>>()
        try {
            val first = Files.newDirectoryStream(base.toPath())
            if (first !is SecureDirectoryStream<Path>) {
                first.close()
                error("this device can't open a directory without following links")
            }
            opened.add(first)
            for (name in names) {
                opened.add(opened.last().newDirectoryStream(Paths.get(name), LinkOption.NOFOLLOW_LINKS))
            }
            return use(opened.last())
        } finally {
            opened.asReversed().forEach { it.close() }
        }
    }

    /** A new file [name] in [dir]; fails when anything has that name, a link included. */
    private fun create(dir: SecureDirectoryStream<Path>, name: String): SeekableByteChannel =
        dir.newByteChannel(Paths.get(name),
            setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))

    /** A new file in [dir] under the first of [name]'s [numbered] forms that is free. */
    private fun createUnique(dir: SecureDirectoryStream<Path>, name: String): Pair<String, SeekableByteChannel> =
        numbered(name).firstNotNullOf { candidate ->
            try {
                candidate to create(dir, candidate)
            } catch (_: FileAlreadyExistsException) {
                null
            }
        }

    private fun isRegularFile(dir: SecureDirectoryStream<Path>, name: String): Boolean =
        dir.getFileAttributeView(Paths.get(name), BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
            .readAttributes().isRegularFile

    private fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** droidc's directory for picks, under the container's `/run`. */
    const val DIR = "droidc-files"
    private const val MAX_NAME = 200
}
