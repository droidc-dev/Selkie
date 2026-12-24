package io.github.keplersj.selkie.files

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import io.github.keplersj.selkie.R
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.platform.ContainerWidget
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.service.decodeRunRecords
import java.io.File
import java.io.FileNotFoundException

/**
 * Each container's home folder as a place in Android's Files app and in every app's open and save
 * chooser, running or stopped. Android shows these only to the person, through its own picker; an app
 * gets just the document they pick. [HomeFiles] holds the rules: the home folder only, nothing hidden,
 * no links followed.
 *
 * A root-mode container's files belong to its own users, so root does each step for Selkie
 * ([RootFiles]): a file is copied out to Selkie's cache to be opened, and copied back when the app
 * that wrote it closes it. Without root on the device such a container isn't listed.
 */
class ContainerDocuments : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    private val ctx: Context get() = context ?: throw FileNotFoundException("no context")
    private fun droidcRoot(): File = File(ctx.filesDir.canonicalFile, "droidc")

    private fun top(container: String): File? =
        if (rootModeEnabled(ctx, container)) null else HomeFiles.top(HomeFiles.homeDir(droidcRoot(), container))

    private fun file(doc: HomeFiles.Doc): File =
        top(doc.container)?.let { HomeFiles.resolve(it, doc.path) } ?: throw FileNotFoundException(doc.id)

    private fun doc(id: String?): HomeFiles.Doc = HomeFiles.parse(id) ?: throw FileNotFoundException("$id")

    // ---------------- root mode ----------------

    private val su: String? by lazy { io.github.keplersj.selkie.engine.RootShell.findSu() }
    private fun rooted(container: String): Boolean = rootModeEnabled(ctx, container)
    private fun home(container: String): File = HomeFiles.homeDir(droidcRoot(), container)

    private fun asRoot(script: String): RootFiles.Ran =
        RootFiles.run(RootFiles.su(su ?: throw FileNotFoundException("this device has no root")), script)

    private fun rootRow(out: MatrixCursor, d: HomeFiles.Doc, e: RootFiles.Entry) {
        var flags = if (e.dir) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        if (d.path.isNotEmpty()) flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        out.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, d.id)
            .add(Document.COLUMN_DISPLAY_NAME, if (d.path.isEmpty()) d.container else e.name)
            .add(Document.COLUMN_MIME_TYPE, if (e.dir) Document.MIME_TYPE_DIR else mime(e.name))
            .add(Document.COLUMN_SIZE, if (e.dir) null else e.size)
            .add(Document.COLUMN_LAST_MODIFIED, e.modified * 1000)
            .add(Document.COLUMN_FLAGS, flags)
    }

    /** Where files of root-mode containers wait while an app has them open. */
    private fun staged(): File {
        val dir = File(ctx.cacheDir, "root-documents")
        if (!dir.isDirectory && !dir.mkdirs()) throw FileNotFoundException("no room to open the file")
        return File(dir, java.util.UUID.randomUUID().toString()).also { if (!it.createNewFile()) throw FileNotFoundException("no room to open the file") }
    }

    private val closer by lazy { android.os.HandlerThread("root-documents").apply { start() } }

    private fun openRoot(d: HomeFiles.Doc, mode: String): ParcelFileDescriptor {
        val parent = d.parent ?: throw FileNotFoundException("${d.id} is a folder")
        val file = staged()
        try {
            // A mode that empties the file first has nothing to read.
            if (mode != "w" && mode != "wt" && asRoot(RootFiles.readScript(home(d.container), d.path, file)).code != 0)
                throw FileNotFoundException("could not read ${d.id}")
            if ('w' !in mode) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode), android.os.Handler(closer.looper)) { failed ->
                // The app closed it: what it wrote goes back, unless Android says the writer died midway.
                if (failed == null) asRoot(RootFiles.writeScript(home(d.container), d.path, file))
                file.delete()
                changed(parent)
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val out = MatrixCursor(projection ?: ROOT_COLUMNS)
        val prefs = ctx.getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE)
        val running = decodeRunRecords(prefs.getString(SessionService.KEY_RUNNING, null)).map { it.container }.toSet()
        for (name in runCatching { ContainerWidget.installed(droidcRoot()) }.getOrDefault(emptyList())) {
            if (!shown(ctx, name)) continue
            if (rooted(name)) {
                // What is free there is root's to ask, and isn't asked just to list the places.
                if (su != null) out.newRow()
                    .add(Root.COLUMN_ROOT_ID, name)
                    .add(Root.COLUMN_DOCUMENT_ID, HomeFiles.Doc(name, "").id)
                    .add(Root.COLUMN_TITLE, name)
                    .add(Root.COLUMN_SUMMARY, HomeFiles.summary(name in running))
                    .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                    .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
                continue
            }
            val top = top(name) ?: continue
            out.newRow()
                .add(Root.COLUMN_ROOT_ID, name)
                .add(Root.COLUMN_DOCUMENT_ID, HomeFiles.Doc(name, "").id)
                .add(Root.COLUMN_TITLE, name)
                .add(Root.COLUMN_SUMMARY, HomeFiles.summary(name in running))
                .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY or
                    Root.FLAG_SUPPORTS_RECENTS)
                .add(Root.COLUMN_AVAILABLE_BYTES, top.usableSpace)
        }
        return out
    }

    /** Recent files in Files, across the containers. Root-mode homes are left out: looking there takes root. */
    override fun queryRecentDocuments(rootId: String?, projection: Array<out String>?): Cursor {
        val out = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        val name = HomeFiles.parse(rootId?.let { HomeFiles.Doc(it, "").id })?.container ?: return out
        if (!shown(ctx, name)) return out
        val top = top(name) ?: return out
        for ((path, f) in HomeFiles.recent(top)) row(out, HomeFiles.Doc(name, path), f)
        return out
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val d = doc(documentId)
        if (rooted(d.container)) {
            val out = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
            // The home folder itself is shown without asking root: opening it is what asks.
            val e = if (d.path.isEmpty()) RootFiles.Entry(d.container, true, 0, 0)
                else RootFiles.entries(asRoot(RootFiles.statScript(home(d.container), d.path)).lines)?.singleOrNull()
                    ?: throw FileNotFoundException(d.id)
            return out.also { rootRow(it, d, e) }
        }
        return MatrixCursor(projection ?: DOCUMENT_COLUMNS).also { row(it, d, file(d)) }
    }

    override fun queryChildDocuments(parentDocumentId: String?, projection: Array<out String>?, sortOrder: String?): Cursor {
        val parent = doc(parentDocumentId)
        val out = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        if (rooted(parent.container)) {
            val all = RootFiles.entries(asRoot(RootFiles.listScript(home(parent.container), parent.path)).lines)
                ?: throw FileNotFoundException(parent.id)
            for (e in all) rootRow(out, parent.child(e.name), e)
        } else {
            for (f in HomeFiles.children(file(parent))) row(out, parent.child(f.name), f)
        }
        // Files asks again when a program in the container, or this provider, changes the folder.
        out.setNotificationUri(ctx.contentResolver, DocumentsContract.buildChildDocumentsUri(authority(ctx), parent.id))
        return out
    }

    private fun row(out: MatrixCursor, d: HomeFiles.Doc, f: File) {
        val dir = f.isDirectory
        var flags = 0
        if (dir) {
            if (f.canWrite()) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else if (f.canWrite()) flags = flags or Document.FLAG_SUPPORTS_WRITE
        // The home folder itself can't be renamed or deleted from Files.
        if (d.path.isNotEmpty() && f.parentFile?.canWrite() == true)
            flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        out.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, d.id)
            .add(Document.COLUMN_DISPLAY_NAME, if (d.path.isEmpty()) d.container else f.name)
            .add(Document.COLUMN_MIME_TYPE, if (dir) Document.MIME_TYPE_DIR else mime(f.name))
            .add(Document.COLUMN_SIZE, if (dir) null else f.length())
            .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun mime(name: String): String =
        name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() }
            ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) } ?: "application/octet-stream"

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        val parent = HomeFiles.parse(parentDocumentId) ?: return false
        val child = HomeFiles.parse(documentId) ?: return false
        return parent.container == child.container &&
            (parent.path.isEmpty() || child.path == parent.path || child.path.startsWith(parent.path + "/"))
    }

    override fun openDocument(documentId: String?, mode: String?, signal: CancellationSignal?): ParcelFileDescriptor {
        val d = doc(documentId)
        if (rooted(d.container)) return openRoot(d, mode ?: "r")
        val f = file(d)
        if (f.isDirectory) throw FileNotFoundException("$documentId is a folder")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode ?: "r"))
    }

    override fun createDocument(parentDocumentId: String?, mimeType: String?, displayName: String?): String {
        val parent = doc(parentDocumentId)
        if (rooted(parent.container)) {
            val names = RootFiles.candidates(displayName.orEmpty()) ?: throw FileNotFoundException("no name for $displayName")
            val made = RootFiles.made(asRoot(RootFiles.createScript(home(parent.container), parent.path, names,
                dir = mimeType == Document.MIME_TYPE_DIR)).lines) ?: throw FileNotFoundException("could not create $displayName")
            changed(parent)
            return parent.child(made).id
        }
        val dir = file(parent)
        if (!dir.isDirectory) throw FileNotFoundException("${parent.id} is not a folder")
        val name = HomeFiles.freeName(dir, displayName.orEmpty()) ?: throw FileNotFoundException("no name for $displayName")
        val made = File(dir, name)
        val ok = if (mimeType == Document.MIME_TYPE_DIR) made.mkdir() else made.createNewFile()
        if (!ok) throw FileNotFoundException("could not create $name")
        changed(parent)
        return parent.child(name).id
    }

    override fun deleteDocument(documentId: String?) {
        val d = doc(documentId)
        val parent = d.parent ?: throw FileNotFoundException("a home folder can't be deleted here")
        if (rooted(d.container)) {
            if (asRoot(RootFiles.deleteScript(home(d.container), d.path)).code != 0) throw FileNotFoundException("could not delete ${d.id}")
            changed(parent)
            return
        }
        val f = file(d)
        // Into the Linux desktop's own Trash, where there is one, to be put back or emptied there.
        val top = top(d.container)
        if (top != null) OpenWith.guestHome(home(d.container), top)?.let { guest ->
            if (HomeFiles.trash(top, f, "$guest/${d.path}")) { changed(parent); return }
        }
        // deleteRecursively doesn't follow links: one inside is removed as a link.
        if (!(if (f.isDirectory) f.deleteRecursively() else f.delete())) throw FileNotFoundException("could not delete ${d.id}")
        changed(parent)
    }

    override fun renameDocument(documentId: String?, displayName: String?): String {
        val d = doc(documentId)
        val parent = d.parent ?: throw FileNotFoundException("a home folder can't be renamed here")
        if (rooted(d.container)) {
            val to = displayName.orEmpty()
            if (to == d.name) return d.id
            if (!HomeFiles.isShown(to) || asRoot(RootFiles.renameScript(home(d.container), d.path, to)).code != 0)
                throw FileNotFoundException("could not rename to $to")
            changed(parent)
            return parent.child(to).id
        }
        val f = file(d)
        val name = displayName.orEmpty()
        if (name == f.name) return d.id
        val free = HomeFiles.freeName(f.parentFile ?: throw FileNotFoundException(d.id), name)
        // Renaming never takes another file's place, so only the exact name asked for will do.
        if (free != name || !f.renameTo(File(f.parentFile, name))) throw FileNotFoundException("could not rename to $name")
        changed(parent)
        return parent.child(name).id
    }

    private fun changed(folder: HomeFiles.Doc) {
        ctx.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(ctx), folder.id), null)
    }

    companion object {
        private const val PREFS = "files_app"

        /** Whether [container]'s home folder is one of the places in Android's Files app. On unless turned off. */
        fun shown(context: Context, container: String): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(container, true)

        fun setShown(context: Context, container: String, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .apply { if (on) remove(container) else putBoolean(container, false) }.apply()
            refresh(context)
        }

        fun authority(context: Context): String = context.packageName + ".documents"

        /** Opens [container]'s home folder in Android's Files app. */
        fun open(context: Context, container: String) {
            val root = DocumentsContract.buildRootUri(authority(context), container)
            runCatching {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(root, DocumentsContract.Root.MIME_TYPE_ITEM)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure {
                android.widget.Toast.makeText(context, "This device has no Files app that opens it", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        /** Tells Files that the containers, or whether they run, changed. */
        fun refresh(context: Context) {
            runCatching { context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(context)), null) }
        }

        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_AVAILABLE_BYTES)
        private val DOCUMENT_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    }
}
