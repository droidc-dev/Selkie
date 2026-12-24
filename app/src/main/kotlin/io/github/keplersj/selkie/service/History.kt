package io.github.keplersj.selkie.service

/** One finished thing on the Activity screen: a task that ended, or a session that closed by itself. */
data class HistoryEntry(val at: Long, val title: String, val detail: String, val ok: Boolean,
                        /** The container it was about, where it was about one. */
                        val container: String? = null)

/** The last few of them, newest first. */
object History {
    const val KEY = "history"
    const val MAX = 20

    private fun clean(s: String) = s.map { if (it == '\t' || it == '\n' || it == '\r') ' ' else it }.joinToString("").take(200)

    fun add(l: List<HistoryEntry>, e: HistoryEntry): List<HistoryEntry> =
        (listOf(e.copy(title = clean(e.title), detail = clean(e.detail))) + l).take(MAX)

    fun encode(l: List<HistoryEntry>): String = l.joinToString("\n") { "${it.at}\t${it.ok}\t${it.title}\t${it.detail}\t${it.container.orEmpty()}" }

    fun decode(s: String?): List<HistoryEntry> = s.orEmpty().lines().mapNotNull { line ->
        val f = line.split('\t')
        // Written with four fields before entries named their container.
        if (f.size !in 4..5) null else f[0].toLongOrNull()?.let {
            HistoryEntry(it, f[2], f[3], f[1] == "true", f.getOrNull(4)?.ifEmpty { null })
        }
    }

    /** What to keep of a finished operation; null for one the person stopped, or that is still going. */
    fun of(op: Operation, at: Long): HistoryEntry? = when (op) {
        is Operation.Done -> HistoryEntry(at, when (op.kind) {
            OpKind.SWITCH -> if (op.creating) "Created ${op.container}" else "Changed ${op.container}'s image"
            OpKind.UPGRADE -> "Updated ${op.container}"
            OpKind.ROLLBACK -> "${op.container} went back a version"
            OpKind.FIX_OWNERSHIP -> "Root mode turned on for ${op.container}"
            OpKind.UNDO_OWNERSHIP -> "Root mode turned off for ${op.container}"
            OpKind.PULL -> "Downloaded an image"
        }, "", true, op.container.takeIf { op.kind != OpKind.PULL })
        is Operation.Failed -> HistoryEntry(at, when (op.kind) {
            OpKind.SWITCH -> if (op.creating) "Couldn't create ${op.container}" else "Couldn't change ${op.container}'s image"
            OpKind.UPGRADE -> "Couldn't update ${op.container}"
            OpKind.ROLLBACK -> "${op.container} couldn't go back"
            OpKind.FIX_OWNERSHIP, OpKind.UNDO_OWNERSHIP -> "Couldn't change root mode for ${op.container}"
            OpKind.PULL -> "Couldn't download an image"
        }, when (op.error.kind) {
            io.github.keplersj.selkie.engine.ErrorKind.SIGNATURE -> "the signature check failed"
            io.github.keplersj.selkie.engine.ErrorKind.NETWORK -> "the download stopped"
            io.github.keplersj.selkie.engine.ErrorKind.STORAGE -> "not enough space"
            io.github.keplersj.selkie.engine.ErrorKind.NOT_FOUND -> "the image wasn't found"
            else -> op.error.message
        }, false, op.container.takeIf { op.kind != OpKind.PULL })
        else -> null
    }

    fun of(c: Closed, at: Long): HistoryEntry = HistoryEntry(c.at ?: at,
        if (c.cause == ClosedCause.Crash) "Selkie stopped with ${c.container} open" else "Android closed ${c.container}",
        when (c.cause) {
            ClosedCause.ChildProcesses -> "its limit on child processes"
            ClosedCause.LowMemory -> "the device ran low on memory"
            ClosedCause.MemoryLimit -> "its limit on one app's memory"
            ClosedCause.Restart -> "the device restarted"
            ClosedCause.Crash -> "Selkie itself crashed"
            ClosedCause.Other -> if (c.background) "while Selkie was in the background" else ""
        }, false, c.container)
}
