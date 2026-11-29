package io.github.keplersj.selkie.display

import android.os.Build
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * A physical keyboard's layout, as guest apps should see it (#153): for each key in [KeyMap], what
 * Android's [KeyCharacterMap] types with no modifier, Shift, AltGr (Right Alt) and Shift+AltGr. The
 * compositor turns it into an XKB keymap. Soft keyboards and `adb input` keep the bundled US
 * layout, since [KeyMap] maps their text to US keys.
 */
data class HardwareLayout(val name: String, val keys: List<Int>) {
    companion object {
        private const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        private const val ALTGR = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
        private val LEVELS = intArrayOf(0, SHIFT, ALTGR, SHIFT or ALTGR)

        /** Whether [device] is a physical keyboard that types text. */
        fun isPhysical(device: InputDevice?): Boolean =
            device != null && !device.isVirtual && device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

        /** The layout of [device], or null for the US one (no device, a soft keyboard, or no text). */
        fun of(device: InputDevice?): HardwareLayout? {
            if (!isPhysical(device)) return null
            val d = device!!
            val keys = keys(d.keyCharacterMap)
            if (keys.isEmpty()) return null
            return HardwareLayout(name(d), keys)
        }

        /** evdev code then the four levels' [KeyCharacterMap.get] results, for each key that types. */
        fun keys(kcm: KeyCharacterMap): List<Int> = buildList {
            for ((keyCode, evdev) in KeyMap.entries()) {
                val levels = LEVELS.map { kcm.get(keyCode, it) }
                if (levels[0] == 0) continue
                add(evdev)
                addAll(levels)
            }
        }

        private fun name(d: InputDevice): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val parts = listOfNotNull(d.keyboardLanguageTag, d.keyboardLayoutType)
                if (parts.isNotEmpty()) return parts.joinToString(" ")
            }
            return d.name
        }
    }
}
