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
        prefs.edit().putLong(whenKey(a, null), System.currentTimeMillis()).putStringSet(KEY, next.map { it.key }.toSet()).apply()
    }

    /**
     * A sealed-off container's own answers ([io.github.keplersj.selkie.trust.Sealing]): it can be given a
     * file the others are not, so it is asked on its own. [sealed] null is the group's one answer.
     */
    fun keyFor(sealed: String) = "$KEY.$sealed"

    fun chosen(prefs: SharedPreferences, sealed: String?): Set<Access> =
        if (sealed == null) chosen(prefs) else decode(prefs.getStringSet(keyFor(sealed), null))

    fun choose(prefs: SharedPreferences, a: Access, on: Boolean, sealed: String?) {
        if (sealed == null) return choose(prefs, a, on)
        val next = if (on) chosen(prefs, sealed) + a else chosen(prefs, sealed) - a
        prefs.edit().putLong(whenKey(a, sealed), System.currentTimeMillis()).putStringSet(keyFor(sealed), next.map { it.key }.toSet()).apply()
    }

    private const val KEY_THIS_TIME = "$KEY.this-time"

    /** A new answer for good replaces one given for this time. */
    fun forGood(prefs: SharedPreferences, a: Access, sealed: String?) {
        val now = prefs.getStringSet(KEY_THIS_TIME, null).orEmpty()
        prefs.edit().putStringSet(KEY_THIS_TIME, now - (a.key + "\n" + sealed.orEmpty())).apply()
    }

    /** Marks an answer as good only until everything has stopped; [endThisTime] then takes it back. */
    fun thisTime(prefs: SharedPreferences, a: Access, sealed: String?) {
        val now = prefs.getStringSet(KEY_THIS_TIME, null).orEmpty()
        prefs.edit().putStringSet(KEY_THIS_TIME, now + (a.key + "\n" + sealed.orEmpty())).apply()
    }

    fun isThisTime(prefs: SharedPreferences, a: Access, sealed: String?): Boolean =
        (a.key + "\n" + sealed.orEmpty()) in prefs.getStringSet(KEY_THIS_TIME, null).orEmpty()

    /** Takes back every answer given for this time only, so it is asked again. True if there was one. */
    fun endThisTime(prefs: SharedPreferences): Boolean {
        val given = prefs.getStringSet(KEY_THIS_TIME, null).orEmpty()
        if (given.isEmpty()) return false
        val e = prefs.edit().remove(KEY_THIS_TIME)
        for ((sealed, keys) in given.groupBy({ it.substringAfter('\n') }, { it.substringBefore('\n') })) {
            val who = sealed.ifEmpty { null }
            e.putStringSet(if (who == null) KEY else keyFor(who), chosen(prefs, who).map { it.key }.toSet() - keys.toSet())
            for (a in decode(keys.toSet())) e.remove(whenKey(a, who))
        }
        e.apply()
        return true
    }

    private fun whenKey(a: Access, sealed: String?) = "$KEY.when.${a.key}" + sealed?.let { ".$it" }.orEmpty()

    /** When the person last answered for [a], or null if they were never asked. */
    fun answeredAt(prefs: SharedPreferences, a: Access, sealed: String? = null): Long? =
        prefs.getLong(whenKey(a, sealed), 0L).takeIf { it > 0 }

    /** Takes back every answer, so each is asked again: for [sealed] alone, or for the group. */
    fun forget(prefs: SharedPreferences, sealed: String?) {
        val e = prefs.edit().remove(if (sealed == null) KEY else keyFor(sealed))
        for (a in Access.entries) e.remove(whenKey(a, sealed))
        e.apply()
    }

    /** Everything anyone was given: what Selkie has to read from Android at all. */
    fun union(prefs: SharedPreferences, sealed: Collection<String>): Set<Access> =
        sealed.fold(chosen(prefs)) { all, name -> all + chosen(prefs, name) }

    /** The files to keep from a container that was given [own], while Selkie reads [all] for somebody. */
    fun withheld(all: Set<Access>, own: Set<Access>): Set<String> = (all - own).flatMap { it.files }.toSet()

    /** What containers can read now. */
    fun active(context: Context, prefs: SharedPreferences): Set<Access> = chosen(prefs).filter { granted(context, it) }.toSet()
}
