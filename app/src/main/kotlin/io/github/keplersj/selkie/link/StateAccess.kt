package io.github.keplersj.selkie.link

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import io.github.keplersj.selkie.link.AndroidState.Access

/**
 * Which of [AndroidState.Access] containers have: the ones the person turned on in Selkie that Android
 * has also granted Selkie. Two answers, so one can be taken back in Selkie without a trip to Android's
 * settings, and a permission Android granted for one thing doesn't quietly open another.
 */
object StateAccess {
    const val KEY = "state.access"
    /** `Manifest.permission.ACCESS_LOCAL_NETWORK`, new in Android 17. */
    const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    /** The Android permissions each needs. For location either precision will do. */
    fun permissions(a: Access): List<String> = when (a) {
        Access.Location -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        // Android counts the name of the network you are on as location, and wants the precise kind.
        Access.WifiDetails -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        Access.PhoneStatus -> listOf(Manifest.permission.READ_PHONE_STATE)
        Access.BodySensors -> listOf(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.BODY_SENSORS)
        Access.Contacts -> listOf(Manifest.permission.READ_CONTACTS)
        Access.Calendar -> listOf(Manifest.permission.READ_CALENDAR)
        Access.Microphone -> listOf(Manifest.permission.RECORD_AUDIO)
        // Before Android 17 an app with internet access reaches the local network without asking.
        Access.LocalNetwork -> if (android.os.Build.VERSION.SDK_INT >= 37) listOf(LOCAL_NETWORK) else emptyList()
        // Before Android 12 the list of paired devices needed only a permission Android grants silently.
        Access.Bluetooth -> if (android.os.Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
    }

    /** Whether what Android answered is enough: [held] says which permissions Selkie has. */
    fun granted(a: Access, held: (String) -> Boolean): Boolean = when (a) {
        // Approximate location alone still gives a position; steps or heart rate alone still gives one file.
        Access.Location, Access.BodySensors -> permissions(a).any(held)
        else -> permissions(a).all(held)
    }

    fun granted(context: Context, a: Access): Boolean =
        granted(a) { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun decode(keys: Set<String>?): Set<Access> = Access.entries.filter { it.key in keys.orEmpty() }.toSet()

    /** What the person turned on in Selkie. */
    fun chosen(prefs: SharedPreferences): Set<Access> = decode(prefs.getStringSet(KEY, null))

    fun choose(prefs: SharedPreferences, a: Access, on: Boolean) {
        val next = if (on) chosen(prefs) + a else chosen(prefs) - a
        prefs.edit().putStringSet(KEY, next.map { it.key }.toSet()).apply()
    }

    /** What containers can read now. */
    fun active(context: Context, prefs: SharedPreferences): Set<Access> = chosen(prefs).filter { granted(context, it) }.toSet()
}
