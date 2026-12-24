package io.github.keplersj.selkie.transfer

import android.net.Uri
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.files.HomeFiles
import io.github.keplersj.selkie.service.SessionService
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** A backup that goes into a container once it is made. */
data class PendingRestore(val uri: Uri, val note: ContainerBackup.Note, val system: Boolean = false)

/** Files being copied for a backup or a restore, in words, and how far it is. */
data class Copying(val text: String, val done: Long = 0, val total: Long? = null) {
    /** From 0 to 100, or null when the size isn't known. */
    val percent: Int? get() = total?.takeIf { it > 0 }?.let { (done * 100 / it).toInt().coerceIn(0, 100) }
}

/**
 * Saves [name]'s backup to [out]. A root-mode container's files belong to its own users, so root makes
 * that one, with the container's own tar ([RootBackup]).
 */
internal suspend fun saveBackup(service: SessionService, root: File, name: String, note: ContainerBackup.Note,
                                out: OutputStream, system: Boolean): ContainerBackup.Saved =
    if (rootModeEnabled(service, name)) {
        service.rootOneOff(name, RootBackup.saveCommand(system)) { p -> RootBackup.save(note.copy(system = system), p, out) }
    } else ContainerBackup.save(HomeFiles.homeDir(root, name), note, out, system = if (system) HomeFiles.varDir(root, name) else null)

/**
 * Restores the backup in [input] into [note]'s container, with `/var` when [system] asks and the backup
 * has it. In root mode the container's own tar unpacks it inside the container; system changes are
 * only restored there from a backup that kept the files' owners.
 */
internal suspend fun restoreBackup(service: SessionService, root: File, note: ContainerBackup.Note,
                                   input: InputStream, system: Boolean): ContainerBackup.Restored =
    if (rootModeEnabled(service, note.container)) {
        val sys = system && note.system && note.owners
        service.rootOneOff(note.container, RootBackup.restoreCommand(note.owners, sys)) { p ->
            RootBackup.restore(input, p, leftOut = if (note.system && !sys) 1 else 0)
        }
    } else ContainerBackup.restore(input, HomeFiles.homeDir(root, note.container),
        system = if (system && note.system) HomeFiles.varDir(root, note.container) else null)

/** Tells [count] of every byte written; it throws to stop the copy. */
internal class CountingOutput(private val to: OutputStream, private val count: (Long) -> Unit) : OutputStream() {
    private var n = 0L
    override fun write(b: Int) { to.write(b); count(++n) }
    override fun write(b: ByteArray, off: Int, len: Int) { to.write(b, off, len); n += len; count(n) }
    override fun flush() = to.flush()
    override fun close() = to.close()
}

/** Tells [count] of every byte read; it throws to stop the copy. */
internal class CountingInput(private val from: InputStream, private val count: (Long) -> Unit) : InputStream() {
    private var n = 0L
    override fun read(): Int = from.read().also { if (it >= 0) count(++n) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = from.read(b, off, len).also { if (it > 0) { n += it; count(n) } }
    override fun close() = from.close()
}
