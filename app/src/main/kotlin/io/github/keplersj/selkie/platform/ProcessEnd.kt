package io.github.keplersj.selkie.platform

/**
 * Ending a process for certain. proot ignores the polite signal `Process.destroy` sends, and Android's
 * `destroyForcibly` was seen to leave a session's proot running minutes after Stop on a tablet, so the
 * kill signal is sent to the process by its id as well.
 */
object ProcessEnd {
    const val SIGKILL = 9
    private val inText = Regex("pid=(\\d+)")

    /** The process's id: Java's `pid()` where there is one, Android's field, or what its description says. */
    fun pidOf(p: Process): Int? {
        val found = runCatching { (Process::class.java.getMethod("pid").invoke(p) as Long).toInt() }.getOrNull()
            ?: runCatching { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) }.getOrNull()
            ?: inText.find(p.toString())?.groupValues?.get(1)?.toIntOrNull()
        return found?.takeIf { it > 1 }
    }
}

/** Kills this process unless it has ended. Only a process Selkie started and still holds: its id can't have gone to another. */
fun Process.endNow(signal: (Int, Int) -> Unit = android.os.Process::sendSignal): Process {
    if (!isAlive) return this
    ProcessEnd.pidOf(this)?.let { pid -> runCatching { signal(pid, ProcessEnd.SIGKILL) } }
    return destroyForcibly()
}
