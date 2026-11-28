package io.github.keplersj.selkie.link

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Android's lock screen and screen, as `droidc host-link` takes them in a `lock-state` line: the guest
 * session reads as locked in login1 while the keyguard shows, and idle while it does or the screen is off.
 */
data class LockState(val locked: Boolean, val screenOn: Boolean) {
    fun toLine(): String = buildJsonObject {
        put("kind", "lock-state")
        put("locked", locked)
        put("screen_on", screenOn)
    }.toString()

    companion object {
        fun read(c: Context): LockState? {
            val keyguard = c.getSystemService(KeyguardManager::class.java) ?: return null
            val power = c.getSystemService(PowerManager::class.java) ?: return null
            return LockState(locked = keyguard.isKeyguardLocked, screenOn = power.isInteractive)
        }
    }
}

/**
 * Sends [onChange] the lock state's line each time it changes (screen on and off, and the user unlocking),
 * and [current] for a link that just came up.
 */
class LockStateWatcher(private val context: Context, private val onChange: (String) -> Unit) {
    @Volatile private var last: String? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = update(c)
    }

    /** The last line seen, sent again when the guest's link restarts. */
    val current: String? get() = last

    private fun update(c: Context) {
        val line = LockState.read(c)?.toLine() ?: return
        if (line != last) { last = line; onChange(line) }
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // System broadcasts reach a NOT_EXPORTED receiver; nothing else can send them.
        runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        last = LockState.read(context)?.toLine()
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        last = null
    }
}
