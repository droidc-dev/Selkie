package io.github.keplersj.selkie.ui

import android.content.SharedPreferences

internal object TerminalSettings {
    const val MIN_SIZE = 8
    const val MAX_SIZE = 40
    const val DEFAULT_SIZE = 14
    private const val SIZE = "terminal_text_size"
    private const val KEYS = "terminal_extra_keys"

    val keys = listOf("Esc", "Tab", "Ctrl", "Alt", "Home", "End", "PgUp", "PgDn", "Left", "Up", "Down", "Right")
    val defaultKeys = keys.toSet()

    fun size(prefs: SharedPreferences): Int = prefs.getInt(SIZE, DEFAULT_SIZE).coerceIn(MIN_SIZE, MAX_SIZE)
    fun setSize(prefs: SharedPreferences, size: Int) {
        prefs.edit().putInt(SIZE, size.coerceIn(MIN_SIZE, MAX_SIZE)).apply()
    }

    fun selectedKeys(prefs: SharedPreferences): Set<String> =
        prefs.getStringSet(KEYS, null)?.intersect(defaultKeys) ?: defaultKeys

    fun setKeys(prefs: SharedPreferences, keys: Set<String>) {
        prefs.edit().putStringSet(KEYS, keys.intersect(defaultKeys)).apply()
    }

    fun scaledSize(size: Int, scale: Float): Int =
        (size + if (scale > 1f) 1 else -1).coerceIn(MIN_SIZE, MAX_SIZE)

    fun rows(selected: Set<String>, full: Boolean): Pair<List<String>, List<String>> {
        val ordered = if (full) keys else listOf("Esc", "Tab", "Ctrl", "Alt", "Up", "Down", "Left", "Right", "Home", "End", "PgUp", "PgDn")
        val visible = ordered.filter { it in selected }
        return if (full || visible.size <= 7) visible to emptyList() else visible.take(6) to visible.drop(6)
    }
}
