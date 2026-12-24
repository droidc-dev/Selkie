package io.github.keplersj.selkie.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import io.github.keplersj.selkie.service.SessionService

/**
 * "Start with the phone" (canvas: Perm-Quiet): a per-container choice. After the phone has started
 * and been unlocked, each chosen container gets one terminal session in the background, which starts
 * its services as opening a terminal does. Nothing starts unless a container was chosen.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE)
        if (StartAtBoot.chosen(prefs).isEmpty()) return
        runCatching {
            context.startForegroundService(SessionService.intent(context).setAction(SessionService.ACTION_BOOT))
        }.onFailure { android.util.Log.w("SelkieBoot", "could not start with the phone", it) }
    }
}

object StartAtBoot {
    private const val PREFIX = "boot."

    fun enabled(prefs: SharedPreferences, container: String): Boolean = prefs.getBoolean(PREFIX + container, false)

    fun set(prefs: SharedPreferences, container: String, on: Boolean) =
        prefs.edit().apply { if (on) putBoolean(PREFIX + container, true) else remove(PREFIX + container) }.apply()

    /** The containers chosen, by name. One that was removed since is skipped by the service. */
    fun chosen(prefs: SharedPreferences): List<String> = chosen(prefs.all)

    internal fun chosen(all: Map<String, *>): List<String> =
        all.filter { (k, v) -> k.startsWith(PREFIX) && v == true }.keys.map { it.removePrefix(PREFIX) }
            .filter { it.isNotEmpty() }.sorted()
}
