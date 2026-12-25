package io.github.keplersj.selkie.transfer

import android.content.SharedPreferences

/**
 * Selkie's own settings, kept beside [ContainerMemo] in the file Android's backup carries. Only the ones
 * named here: how Selkie looks and behaves. Nothing about trust, root or what Linux may reach travels,
 * and nothing about one container.
 */
object SettingsMemo {
    private const val PREFIX = "settings."
    private const val RESTORED = "settings_restored"
    /** Terminal text size and keys, what a changed shape does, and pausing a desktop that is left. */
    val KEYS = listOf("terminal_text_size", "terminal_extra_keys", "shape_change", "desktop.pause")

    fun save(from: SharedPreferences, memo: SharedPreferences) {
        val now = KEYS.associateWith { from.all[it] }
        if (now.all { (k, v) -> memo.all[PREFIX + k] == v }) return
        memo.edit().apply { for ((k, v) in now) put(PREFIX + k, v) }.apply()
    }

    /** Once per install, before anything is saved: what a backup brought, where the person hasn't chosen yet. */
    fun restore(memo: SharedPreferences, to: SharedPreferences) {
        if (to.getBoolean(RESTORED, false)) return
        to.edit().apply {
            putBoolean(RESTORED, true)
            for (k in KEYS) if (!to.contains(k)) memo.all[PREFIX + k]?.takeIf { fits(k, it) }?.let { put(k, it) }
        }.apply()
    }

    /** Whether [v] is the kind of value [key] holds: the readers would fail on another. */
    private fun fits(key: String, v: Any): Boolean = when (key) {
        "terminal_text_size" -> v is Int
        "terminal_extra_keys" -> v is Set<*> && v.all { it is String }
        "shape_change" -> v is String
        else -> v is Boolean
    }

    private fun SharedPreferences.Editor.put(key: String, v: Any?) {
        when (v) {
            null -> remove(key)
            is Int -> putInt(key, v)
            is Boolean -> putBoolean(key, v)
            is String -> putString(key, v)
            is Set<*> -> putStringSet(key, v.filterIsInstance<String>().toSet())
        }
    }
}
