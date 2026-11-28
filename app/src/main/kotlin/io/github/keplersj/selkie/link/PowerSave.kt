package io.github.keplersj.selkie.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Android's battery saver, as `droidc host-link` takes it in a `power-save` line: GNOME's power mode
 * follows it through droidc's power-profiles-daemon stand-in (`power-saver` or `balanced`).
 */
object PowerSave {
    fun line(on: Boolean): String = buildJsonObject {
        put("kind", "power-save")
        put("on", on)
    }.toString()
}

/**
 * Sends [onChange] the battery saver's line each time it changes (`ACTION_POWER_SAVE_MODE_CHANGED`),
 * and [current] for a link that just came up.
 */
class PowerSaveWatcher(private val context: Context, private val onChange: (String) -> Unit) {
    @Volatile private var last: String? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = update(c)
    }

    /** The last line seen, sent again when the guest's link restarts. */
    val current: String? get() = last

    private fun read(c: Context): String? =
        c.getSystemService(PowerManager::class.java)?.let { PowerSave.line(it.isPowerSaveMode) }

    private fun update(c: Context) {
        val line = read(c) ?: return
        if (line != last) { last = line; onChange(line) }
    }

    fun start() {
        runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        last = read(context)
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        last = null
    }
}
