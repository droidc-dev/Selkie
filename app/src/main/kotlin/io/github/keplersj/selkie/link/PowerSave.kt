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
 * follows it through droidc's power-profiles-daemon stand-in (`power-saver` or `balanced`). A device that
 * gets hot asks for the same: it is the one signal Linux apps already know for "do less".
 */
object PowerSave {
    fun line(on: Boolean): String = buildJsonObject {
        put("kind", "power-save")
        put("on", on)
    }.toString()

    /**
     * Whether the device is hot enough that Linux apps should slow down: from Android's "severe", where Android itself starts holding back, until it is back under "moderate",
     * so the profile doesn't flap at the edge.
     */
    fun hot(thermal: Int, wasHot: Boolean): Boolean =
        thermal >= PowerManager.THERMAL_STATUS_SEVERE || (wasHot && thermal >= PowerManager.THERMAL_STATUS_MODERATE)
}

/**
 * Sends [onChange] the line each time the battery saver (`ACTION_POWER_SAVE_MODE_CHANGED`) or the heat changes it,
 * and [current] for a link that just came up.
 */
class PowerSaveWatcher(private val context: Context, private val onChange: (String) -> Unit) {
    @Volatile private var last: String? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = update(c)
    }

    /** The last line seen, sent again when the guest's link restarts. */
    val current: String? get() = last

    @Volatile private var hot = false
    private val heat = PowerManager.OnThermalStatusChangedListener { update(context) }

    private fun read(c: Context): String? = c.getSystemService(PowerManager::class.java)?.let {
        hot = PowerSave.hot(runCatching { it.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE), hot)
        PowerSave.line(it.isPowerSaveMode || hot)
    }

    @Synchronized private fun update(c: Context) {
        val line = read(c) ?: return
        if (line != last) { last = line; onChange(line) }
    }

    fun start() {
        runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        runCatching { context.getSystemService(PowerManager::class.java)?.addThermalStatusListener(heat) }
        last = read(context)
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { context.getSystemService(PowerManager::class.java)?.removeThermalStatusListener(heat) }
        hot = false
        last = null
    }
}
