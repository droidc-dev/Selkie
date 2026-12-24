package io.github.keplersj.selkie.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.FileObserver
import io.github.keplersj.selkie.service.SessionService
import java.io.File

/**
 * Linux timers that asked to wake the system (`WakeSystem=`), handed to Android's alarm clock
 * (canvas: Perm-Quiet, "Alarms and timers"). A container's user manager writes when its next timer
 * elapses to `next-timer` in its runtime directory (droidc `manager.rs`); Selkie sets one alarm for
 * the earliest that asked to wake, across the containers that run. When it rings, Selkie keeps the
 * phone awake a moment so the manager sees the time and starts the timer's service.
 *
 * A timer that didn't ask runs when the phone is next awake, as on any Linux machine that sleeps.
 *
 * In root mode the file is root's, in a directory Selkie made: it is read like any other, and a
 * file Selkie can't read counts as no timer.
 */
class TimerAlarms(private val context: Context) {
    /** When a container's next timer elapses, and whether it asked to wake the system. */
    data class Next(val atSeconds: Long, val wake: Boolean)

    private val _next = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    /** When the phone next rings for a Linux timer, in milliseconds, or null. */
    val next: kotlinx.coroutines.flow.StateFlow<Long?> = _next

    private val watched = HashMap<String, Pair<File, FileObserver>>()

    /** Watches [dir] (a container's `$XDG_RUNTIME_DIR/droidc`) from now on. */
    @Synchronized
    fun watch(container: String, dir: File) {
        unwatchOnly(container)
        if (!dir.isDirectory && !dir.mkdirs()) return
        val observer = object : FileObserver(dir, CLOSE_WRITE or MOVED_TO or DELETE) {
            override fun onEvent(event: Int, path: String?) { if (path == FILE) schedule() }
        }
        watched[container] = dir to observer
        observer.startWatching()
        schedule()
    }

    @Synchronized
    fun unwatch(container: String) {
        unwatchOnly(container)
        schedule()
    }

    private fun unwatchOnly(container: String) { watched.remove(container)?.second?.stopWatching() }

    /** Sets the alarm for the earliest waking timer of the watched containers, or cancels it. */
    @Synchronized
    fun schedule() {
        val nexts = watched.values.mapNotNull { (dir, _) -> runCatching { parse(File(dir, FILE).readText()) }.getOrNull() }
        val at = earliest(nexts, System.currentTimeMillis() / 1000)
        _next.value = at?.times(1000)
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(context, 0, Intent(context, Receiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            when {
                at == null -> alarms.cancel(intent)
                exact(context) -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, intent)
                // Without "Alarms and reminders": Android may ring this up to several minutes late.
                else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, intent)
            }
        }
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            // Only a running service has timers to wake for; Android allows the start while one is in the foreground.
            runCatching { context.startService(SessionService.intent(context).setAction(SessionService.ACTION_TIMER)) }
        }
    }

    companion object {
        const val FILE = "next-timer"
        /** How long the phone is kept awake for a timer: the manager looks at the clock every second. */
        const val AWAKE_MS = 15_000L

        /** `1800000000 wake`, as droidc's user manager writes it; null for anything else. */
        fun parse(text: String): Next? {
            val parts = text.trim().split(' ')
            if (parts.size != 2) return null
            val at = parts[0].toLongOrNull()?.takeIf { it > 0 } ?: return null
            return when (parts[1]) {
                "wake" -> Next(at, true)
                "sleep" -> Next(at, false)
                else -> null
            }
        }

        /**
         * When to ring: the earliest timer that asked to wake. One already due rings a second from
         * now, since a manager that had seen the time would have written a later one.
         */
        fun earliest(nexts: Collection<Next>, nowSeconds: Long): Long? =
            nexts.filter { it.wake }.minOfOrNull { it.atSeconds }?.coerceAtLeast(nowSeconds + 1)

        /** Whether Android lets Selkie ring on the second ("Alarms and reminders"). */
        fun exact(context: Context): Boolean =
            Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
    }
}
