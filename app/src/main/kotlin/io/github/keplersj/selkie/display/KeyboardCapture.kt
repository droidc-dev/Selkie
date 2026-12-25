package io.github.keplersj.selkie.display

import android.app.Activity
import android.os.Build

/**
 * Android 17's keyboard capture: while it is on for a window, shortcuts Android would take for itself
 * (Alt+Tab, the Meta key's) reach the window, so a Linux desktop gets its own. Android refuses it to a
 * window that isn't allowed; then nothing changes and the keys behave as before.
 */
object KeyboardCapture {
    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 37

    /** Turns capture on or off for [activity]'s window. True when Android took the request. */
    fun set(activity: Activity?, on: Boolean): Boolean {
        if (activity == null || !supported()) return false
        return try {
            val window = activity.window
            window.attributes = window.attributes.apply { setKeyboardCaptureEnabled(on) }
            true
        } catch (e: Exception) {
            android.util.Log.w("SelkieKeys", "keyboard capture not available: ${e.message}")
            false
        }
    }
}
