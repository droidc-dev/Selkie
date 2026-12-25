package io.github.keplersj.selkie.platform

import android.content.Context

/**
 * The apps the person chose to open inside the container's desktop rather than in a window of their own
 * (canvas: Phone-AppSheet, "Opens as"). Selkie then starts the desktop, and the app is opened in it.
 */
object InsideDesktop {
    private const val PREFS = "inside_desktop"

    fun chosen(context: Context, container: String, app: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key(container, app), false)

    fun set(context: Context, container: String, app: String, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (on) putBoolean(key(container, app), true) else remove(key(container, app))
        }.apply()

    /** An app's actions open the way the app does. */
    internal fun key(container: String, app: String) = container + "/" + app.substringBeforeLast('#')
}
