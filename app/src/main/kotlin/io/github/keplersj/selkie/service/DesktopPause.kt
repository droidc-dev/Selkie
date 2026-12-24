package io.github.keplersj.selkie.service

import android.content.SharedPreferences

/**
 * Pausing the desktop while Selkie is off the screen (canvas: Phone-Settings, "Leaving Selkie pauses
 * the desktop"), so Android has less reason to close it: the desktop's own process is stopped a
 * moment after its screen goes away and continued when it comes back. Terminals are separate
 * processes and keep running.
 *
 * The canvas makes this always on. It is a switch, off unless turned on, until it has been tried on
 * real devices: a desktop that doesn't come back would be worse than one Android closes.
 */
object DesktopPause {
    const val KEY = "desktop.pause"
    /** How long after the screen goes before pausing, so a rotation or a quick look away doesn't. */
    const val DELAY_MS = 10_000L
    const val SIGCONT = 18
    const val SIGSTOP = 19

    fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, false)
    fun set(prefs: SharedPreferences, on: Boolean) = prefs.edit().putBoolean(KEY, on).apply()

    /**
     * Whether the desktop should be paused now. Never while it is on screen, and never while it is
     * doing something for the person that has to go on without the screen: sharing the screen, or
     * feeding the camera or the microphone to a call.
     */
    fun shouldPause(enabled: Boolean, running: Boolean, shown: Boolean, busy: Boolean): Boolean =
        enabled && running && !shown && !busy

    /** The process's id, or null where Android's `Process` doesn't give one. */
    fun pidOf(p: Process): Int? = runCatching {
        val f = p.javaClass.getDeclaredField("pid")
        f.isAccessible = true
        f.getInt(p).takeIf { it > 1 }
    }.getOrNull()
}
