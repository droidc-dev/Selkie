package io.github.keplersj.selkie.link

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Android's Do Not Disturb, as `droidc host-link` takes it in a `do-not-disturb` line: the guest desktop
 * stops showing notification banners while it is on, and its own Do Not Disturb toggle shows the same.
 */
object DoNotDisturb {
    fun line(on: Boolean): String = buildJsonObject {
        put("kind", "do-not-disturb")
        put("on", on)
    }.toString()

    /** On for any interruption filter but "all" (priority only, alarms only, total silence). */
    fun isOn(filter: Int): Boolean =
        filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

    fun read(c: Context): Boolean? =
        c.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter?.let(::isOn)
}

/**
 * Sends [onChange] the Do Not Disturb line each time Android's interruption filter changes, and [current]
 * for a link that just came up. Reading the filter needs no special access.
 */
class DoNotDisturbWatcher(private val context: Context, private val onChange: (String) -> Unit) {
    @Volatile private var last: String? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = update(c)
    }

    /** The last line seen, sent again when the guest's link restarts. */
    val current: String? get() = last

    private fun update(c: Context) {
        val line = DoNotDisturb.read(c)?.let(DoNotDisturb::line) ?: return
        if (line != last) { last = line; onChange(line) }
    }

    fun start() {
        val filter = IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        // A system broadcast reaches a NOT_EXPORTED receiver; nothing else can send it.
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        last = DoNotDisturb.read(context)?.let(DoNotDisturb::line)
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        last = null
    }
}
