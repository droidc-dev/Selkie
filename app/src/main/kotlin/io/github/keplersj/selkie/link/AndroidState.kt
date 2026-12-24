package io.github.keplersj.selkie.link

import android.app.NotificationManager
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.PowerManager
import java.util.Locale

/**
 * Android's state as a container reads it under `/run/android`: one small text file per value, the way
 * Linux shows hardware in `/sys`, for scripts, prompts and status bars that have no desktop to ask.
 * Each function here turns what Android reports into files, by path below that directory. A value
 * Android doesn't know is `unknown`. [REFUSED] lists the files that need a permission Selkie doesn't
 * hold: they exist, and reading one is refused.
 */
object AndroidState {
    /** Below the guest's `/run`. */
    const val DIR = "android"
    const val UNKNOWN = "unknown"

    /** What explains the tree to whoever lists it. */
    const val README = "README"

    fun yesNo(v: Boolean): String = if (v) "yes" else "no"

    /**
     * Whether a container gets the tree's contents: only one whose image passed its signature check.
     * [insecure] is an install with the check skipped; [verified] is what the check found, if it ran.
     */
    fun shared(insecure: Boolean, verified: Boolean?): Boolean = !insecure && verified != false

    /**
     * Containers outside root mode all run as the one Android app and can reach each other's files, so
     * they share one trust level, set by the least trusted image: the state is shown to them only while
     * every one of their images passed its check. [images] holds [shared] for each, or null for one whose
     * state couldn't be read, which counts against them.
     */
    fun groupShares(images: List<Boolean?>): Boolean = images.all { it == true }

    /** A decimal with a point whatever the phone's language is. */
    private fun decimal(v: Double, digits: Int = 1): String = String.format(Locale.ROOT, "%.${digits}f", v)

    /** From `ACTION_BATTERY_CHANGED`'s extras; [temperatureTenths] is in tenths of a degree Celsius. */
    fun battery(
        level: Int,
        scale: Int,
        status: Int,
        health: Int,
        temperatureTenths: Int?,
        plugged: Int,
        timeToFullMs: Long,
    ): Map<String, String> = mapOf(
        "battery/capacity" to
            if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100).toString() else UNKNOWN,
        // The words /sys/class/power_supply uses, so a script written for a laptop reads them.
        "battery/status" to when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            else -> "Unknown"
        },
        "battery/health" to when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Unspecified failure"
            else -> "Unknown"
        },
        "battery/temperature" to (temperatureTenths?.let { decimal(it / 10.0) } ?: UNKNOWN),
        "battery/time_to_full" to if (timeToFullMs > 0) (timeToFullMs / 1000).toString() else UNKNOWN,
        "power/charging" to yesNo(status == BatteryManager.BATTERY_STATUS_CHARGING),
        "power/plugged" to when {
            plugged == 0 -> "no"
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "wireless"
            plugged and BATTERY_PLUGGED_DOCK != 0 -> "dock"
            else -> "yes"
        },
    )

    fun powerSaver(on: Boolean): Map<String, String> = mapOf("power/saver" to yesNo(on))

    /** `PowerManager.getCurrentThermalStatus()`, in Android's own words. */
    fun thermal(status: Int): Map<String, String> = mapOf(
        "thermal/status" to when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
            else -> UNKNOWN
        },
    )

    /**
     * The default network. [state] is null with none; [signalDbm] is Wi-Fi's, which Android gives
     * without a permission (the network's name needs one, so `wifi/ssid` is in [REFUSED]).
     */
    fun network(state: NetworkState?, vpn: Boolean = false, roaming: Boolean = false, signalDbm: Int? = null): Map<String, String> {
        val connected = state?.connected == true
        return mapOf(
            "network/state" to when {
                !connected -> "disconnected"
                state!!.portal -> "portal"
                !state.validated -> "limited"
                else -> "connected"
            },
            "network/type" to (state?.transport?.takeIf { connected } ?: "none"),
            "network/metered" to yesNo(connected && state!!.metered),
            "network/vpn" to yesNo(connected && vpn),
            "network/roaming" to yesNo(connected && roaming),
            "wifi/signal" to (signalDbm?.takeIf { connected && state!!.transport == "wifi" }?.toString() ?: UNKNOWN),
        )
    }

    /** [brightness] is Android's setting, 0 to 255; [rotation] is `Surface.ROTATION_*`. */
    fun display(
        brightness: Int?,
        rotation: Int,
        refreshRate: Float,
        hdr: Boolean,
        densityDpi: Int,
        cutout: Boolean,
        /** Android's "Screen timeout" in milliseconds, or null where it can't be read. */
        timeoutMs: Int? = null,
        /** Whether Selkie's windows are in a screen recording; null where Android doesn't say (before 15). */
        recording: Boolean? = null,
    ): Map<String, String> = mapOf(
        "display/recording" to (recording?.let(::yesNo) ?: UNKNOWN),
        "display/brightness" to (brightness?.coerceIn(0, 255)?.toString() ?: UNKNOWN),
        TIMEOUT to (timeoutMs?.takeIf { it > 0 }?.let { (it / 1000).toString() } ?: UNKNOWN),
        "display/rotation" to ((rotation.coerceIn(0, 3)) * 90).toString(),
        "display/refresh_rate" to if (refreshRate > 0f) decimal(refreshRate.toDouble(), 0) else UNKNOWN,
        "display/hdr" to yesNo(hdr),
        "display/density" to if (densityDpi > 0) densityDpi.toString() else UNKNOWN,
        "display/cutout" to yesNo(cutout),
    )

    /** Media volume as a percentage; [outputs] are the `AudioDeviceInfo` types Android can play to. */
    fun audio(volume: Int, maxVolume: Int, outputs: List<Int>, ringerMode: Int): Map<String, String> = mapOf(
        "audio/volume" to if (maxVolume > 0) (volume * 100 / maxVolume).coerceIn(0, 100).toString() else UNKNOWN,
        "audio/output" to audioOutput(outputs),
        "audio/ringer_mode" to when (ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_SILENT -> "silent"
            else -> UNKNOWN
        },
    )

    /** Where sound goes, as Android prefers them: a headset before the screen it's plugged beside. */
    fun audioOutput(types: List<Int>): String = when {
        types.any { it in BLUETOOTH_OUTPUTS } -> "bluetooth"
        types.any { it == AudioDeviceInfo.TYPE_WIRED_HEADSET || it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES } -> "headphones"
        types.any { it == AudioDeviceInfo.TYPE_USB_HEADSET || it == AudioDeviceInfo.TYPE_USB_DEVICE } -> "usb"
        types.any { it == AudioDeviceInfo.TYPE_HDMI || it == AudioDeviceInfo.TYPE_HDMI_ARC } -> "hdmi"
        types.any { it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } -> "speaker"
        types.isEmpty() -> "none"
        else -> "other"
    }

    /** [hingeAngle] is null on a device with no hinge. */
    fun device(
        model: String,
        androidVersion: String,
        securityPatch: String,
        uiModeType: Int,
        smallestWidthDp: Int,
        hingeAngle: Float?,
        hasHinge: Boolean,
        docked: Boolean,
    ): Map<String, String> = mapOf(
        "device/model" to oneLine(model),
        "device/android_version" to oneLine(androidVersion),
        "device/security_patch" to oneLine(securityPatch),
        "device/form_factor" to formFactor(uiModeType, smallestWidthDp, hasHinge),
        "device/posture" to posture(hingeAngle, hasHinge),
        "device/docked" to yesNo(docked),
    )

    fun formFactor(uiModeType: Int, smallestWidthDp: Int, hasHinge: Boolean): String = when (uiModeType) {
        Configuration.UI_MODE_TYPE_TELEVISION -> "tv"
        Configuration.UI_MODE_TYPE_CAR -> "car"
        Configuration.UI_MODE_TYPE_WATCH -> "watch"
        Configuration.UI_MODE_TYPE_DESK -> "desktop"
        Configuration.UI_MODE_TYPE_VR_HEADSET -> "headset"
        else -> when {
            hasHinge -> "foldable"
            smallestWidthDp >= 600 -> "tablet"
            else -> "phone"
        }
    }

    /** A fold's angle in words: `closed`, `half-open` or `open`; `none` without a hinge. */
    fun posture(hingeAngle: Float?, hasHinge: Boolean): String = when {
        !hasHinge -> "none"
        hingeAngle == null -> UNKNOWN
        hingeAngle < 30f -> "closed"
        hingeAngle < 150f -> "half-open"
        else -> "open"
    }

    fun theme(a: Appearance): Map<String, String> = mapOf(
        "theme/dark" to (a.dark?.let(::yesNo) ?: UNKNOWN),
        "theme/accent" to (a.accent ?: UNKNOWN),
        "theme/font_scale" to (a.textScale?.let { decimal(it.toDouble(), 2) } ?: UNKNOWN),
        "theme/contrast" to (a.highContrast?.let { if (it) "high" else "standard" } ?: UNKNOWN),
        "theme/reduced_motion" to (a.animations?.let { yesNo(!it) } ?: UNKNOWN),
    )

    /** `NotificationManager.getCurrentInterruptionFilter()`. */
    fun doNotDisturb(filter: Int): Map<String, String> = mapOf(
        "dnd/mode" to when (filter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "silent"
            else -> UNKNOWN
        },
    )

    fun region(languageTag: String, zone: String): Map<String, String> = mapOf(
        "locale/language" to oneLine(languageTag),
        "timezone/zone" to oneLine(zone),
    )

    /** Bytes on the volume Selkie's containers live on. */
    fun storage(free: Long, total: Long): Map<String, String> = mapOf(
        "storage/free" to free.coerceAtLeast(0).toString(),
        "storage/total" to total.coerceAtLeast(0).toString(),
    )

    /** One sensor's latest reading, under the name its file has. */
    fun light(lux: Float): Pair<String, String> = "sensors/light" to decimal(lux.toDouble())
    fun proximity(near: Boolean): Pair<String, String> = "sensors/proximity" to if (near) "near" else "far"
    fun pressure(hPa: Float): Pair<String, String> = "sensors/pressure" to decimal(hPa.toDouble())
    /** Metres per second squared on the device's x, y and z. */
    fun accelerometer(x: Float, y: Float, z: Float): Pair<String, String> = "sensors/accelerometer" to triple(x, y, z)
    /** Radians per second around the device's x, y and z. */
    fun gyroscope(x: Float, y: Float, z: Float): Pair<String, String> = "sensors/gyroscope" to triple(x, y, z)
    /** Degrees clockwise from magnetic north, 0 to 359. */
    fun compass(azimuthRadians: Float): Pair<String, String> =
        "sensors/compass" to ((Math.round(Math.toDegrees(azimuthRadians.toDouble())).toInt() % 360 + 360) % 360).toString()

    private fun triple(x: Float, y: Float, z: Float) =
        "${decimal(x.toDouble(), 2)} ${decimal(y.toDouble(), 2)} ${decimal(z.toDouble(), 2)}"

    /**
     * Files that need a permission Selkie doesn't ask for yet. They are there so a script finds the
     * path, and unreadable so it fails with "Permission denied" instead of reading a made-up value.
     */
    val REFUSED: List<String> get() = refused(emptySet())

    /**
     * What a person can allow Linux to read, each a few files. One answer covers every container: without
     * root mode they are one Android app, and Android grants a permission to the app.
     */
    enum class Access(val key: String, val files: List<String>) {
        WifiDetails("wifi", listOf("wifi/ssid", WIFI_NEARBY)),
        PhoneStatus("phone", listOf("telephony/operator", "telephony/signal", "telephony/call_state")),
        BodySensors("body", listOf("sensors/steps", "sensors/heart_rate")),
        Location("location", listOf("location/latitude", "location/longitude", "location/accuracy")),
        Contacts("contacts", listOf(CONTACTS)),
        Calendar("calendar", listOf(CALENDAR)),
        Bluetooth("bluetooth", listOf(BLUETOOTH_STATE, BLUETOOTH_DEVICES)),
        /**
         * Not files: printers, file servers and other devices on the Wi-Fi network, by ordinary
         * sockets. Android gives or refuses it to the whole app, so Selkie's own switch can't take
         * it back; Android's settings can.
         */
        LocalNetwork("lan", emptyList()),
        /** Not files: a microphone for the desktop's programs, through `droidc audio-in`. */
        Microphone("microphone", emptyList()),
    }

    // ---------------- Bluetooth: what the phone is paired with, not a radio for Linux ----------------

    const val BLUETOOTH_STATE = "bluetooth/state"
    const val BLUETOOTH_DEVICES = "bluetooth/paired"

    /** [kind] is Android's major device class, or null. */
    data class PairedDevice(val address: String, val name: String?, val kind: Int? = null)

    private fun deviceKind(major: Int?): String = when (major) {
        0x100 -> "computer"
        0x200 -> "phone"
        0x400 -> "audio"
        0x500 -> "input"
        0x600 -> "imaging"
        0x700 -> "wearable"
        0x900 -> "health"
        else -> "other"
    }

    /** `on` or `off`, and one paired device a line: address, kind, name. Addresses that aren't one are left out. */
    fun bluetooth(on: Boolean?, paired: List<PairedDevice>): Map<String, String> = mapOf(
        BLUETOOTH_STATE to (on?.let { if (it) "on" else "off" } ?: UNKNOWN),
        BLUETOOTH_DEVICES to paired.filter { Regex("[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}").matches(it.address) }
            .sortedBy { it.address.uppercase() }.take(200)
            .joinToString("\n") { "${it.address.uppercase()} ${deviceKind(it.kind)} ${oneLine(it.name.orEmpty())}" },
    )

    // ---------------- contacts and calendar: whole files in the formats Linux programs already read ----------------

    /** Every contact as vCards, one after another. */
    const val CONTACTS = "contacts/all"
    /** The next [CALENDAR_DAYS] days as one iCalendar file. */
    const val CALENDAR = "calendar/upcoming"
    const val CALENDAR_DAYS = 30
    const val MAX_CONTACTS = 5_000
    const val MAX_EVENTS = 500

    data class Contact(val name: String, val phones: List<String> = emptyList(), val emails: List<String> = emptyList())

    data class Event(val title: String, val startMillis: Long, val endMillis: Long, val allDay: Boolean = false,
                     val location: String? = null)

    /** A value in a vCard or iCalendar line: one line, with the format's own separators escaped. */
    internal fun cardText(v: String): String = v.replace("\\", "\\\\").replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || (it >= ' ' && it != '\u007f') }.trim().take(512)
        .replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")

    /** A phone number or address: no escapes to get wrong, so anything that isn't plain is dropped. */
    private fun cardToken(v: String): String? = v.filter { it > ' ' && it != '\u007f' && it !in ",;:\\\"" }.take(128).ifEmpty { null }

    /** [CONTACTS] as vCard 3.0. Contacts with no name are left out. */
    fun contacts(all: List<Contact>): Pair<String, String> = CONTACTS to all.asSequence()
        .filter { it.name.isNotBlank() }.take(MAX_CONTACTS).joinToString("\n") { c ->
            buildList {
                add("BEGIN:VCARD"); add("VERSION:3.0"); add("FN:" + cardText(c.name))
                c.phones.mapNotNull(::cardToken).distinct().forEach { add("TEL:$it") }
                c.emails.mapNotNull(::cardToken).distinct().forEach { add("EMAIL:$it") }
                add("END:VCARD")
            }.joinToString("\n")
        }

    private fun stamp(millis: Long, pattern: String): String =
        java.time.format.DateTimeFormatter.ofPattern(pattern).withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(millis))

    /** [CALENDAR] as iCalendar, times in UTC. Android stores an all-day event's days in UTC already. */
    fun calendar(events: List<Event>): Pair<String, String> = CALENDAR to buildList {
        add("BEGIN:VCALENDAR"); add("VERSION:2.0"); add("PRODID:-//Selkie//Android calendar//EN")
        for (e in events.sortedBy { it.startMillis }.take(MAX_EVENTS)) {
            add("BEGIN:VEVENT")
            add("UID:${e.startMillis}-${Integer.toHexString((e.title + e.endMillis).hashCode())}@selkie")
            if (e.allDay) {
                add("DTSTART;VALUE=DATE:" + stamp(e.startMillis, "yyyyMMdd"))
                add("DTEND;VALUE=DATE:" + stamp(maxOf(e.endMillis, e.startMillis), "yyyyMMdd"))
            } else {
                add("DTSTART:" + stamp(e.startMillis, "yyyyMMdd'T'HHmmss'Z'"))
                add("DTEND:" + stamp(maxOf(e.endMillis, e.startMillis), "yyyyMMdd'T'HHmmss'Z'"))
            }
            add("SUMMARY:" + cardText(e.title).ifEmpty { "(no title)" })
            e.location?.let(::cardText)?.takeIf { it.isNotEmpty() }?.let { add("LOCATION:$it") }
            add("END:VEVENT")
        }
        add("END:VCALENDAR")
    }.joinToString("\n")

    /** The files that stay unreadable while only [allowed] are allowed. */
    fun refused(allowed: Set<Access>): List<String> = Access.entries.filter { it !in allowed }.flatMap { it.files }

    /** Degrees to five places (about a metre), and the accuracy in whole metres. */
    fun location(latitude: Double?, longitude: Double?, accuracyMetres: Float?): Map<String, String> = mapOf(
        "location/latitude" to (latitude?.let { decimal(it, 5) } ?: UNKNOWN),
        "location/longitude" to (longitude?.let { decimal(it, 5) } ?: UNKNOWN),
        "location/accuracy" to (accuracyMetres?.takeIf { it >= 0f }?.let { Math.round(it).toString() } ?: UNKNOWN),
    )

    const val WIFI_NEARBY = "wifi/nearby"
    /** The most networks [WIFI_NEARBY] lists: the strongest. */
    const val WIFI_NEARBY_MOST = 30

    /** A network Android's last scan heard: its name, strength from 0 to 4, and whether it asks for a password. */
    data class NearbyNetwork(val ssid: String, val level: Int, val secured: Boolean)

    /** Whether a scan result's capabilities (`[WPA2-PSK-CCMP][ESS]`) name any protection. */
    fun wifiSecured(capabilities: String?): Boolean =
        capabilities.orEmpty().let { c -> listOf("WEP", "PSK", "EAP", "SAE", "OWE").any { it in c } }

    /**
     * The networks nearby, strongest first, a line each as `strength<TAB>open or secured<TAB>name`.
     * Hidden networks are left out, and a network heard from several access points is listed once.
     * Read only: joining one stays in Android.
     */
    fun wifiNearby(all: List<NearbyNetwork>): Pair<String, String> = WIFI_NEARBY to all.asSequence()
        .map { it.copy(ssid = it.ssid.removeSurrounding("\"").filter { c -> c >= ' ' && c != '\u007f' }.trim().take(64)) }
        .filter { it.ssid.isNotEmpty() && it.ssid != "<unknown ssid>" }
        .sortedByDescending { it.level }
        .distinctBy { it.ssid }
        .take(WIFI_NEARBY_MOST)
        .joinToString("\n") { "${it.level.coerceIn(0, 4)}\t${if (it.secured) "secured" else "open"}\t${it.ssid}" }

    /** The network's name as Android gives it: in quotes, or a placeholder when it won't say. */
    fun wifiSsid(raw: String?): Pair<String, String> = "wifi/ssid" to
        (raw?.takeIf { it != "<unknown ssid>" && it.isNotEmpty() }?.removeSurrounding("\"")?.let(::oneLine) ?: UNKNOWN)

    /** [level] is Android's 0 to 4; [callState] is `TelephonyManager.CALL_STATE_*`. Never a number. */
    fun telephony(operator: String?, level: Int?, callState: Int?): Map<String, String> = mapOf(
        "telephony/operator" to (operator?.takeIf { it.isNotBlank() }?.let(::oneLine) ?: UNKNOWN),
        "telephony/signal" to (level?.takeIf { it in 0..4 }?.toString() ?: UNKNOWN),
        "telephony/call_state" to when (callState) {
            0 -> "idle"
            1 -> "ringing"
            2 -> "offhook"
            else -> UNKNOWN
        },
    )

    /** Steps since the phone started. */
    fun steps(count: Float): Pair<String, String> = "sensors/steps" to Math.round(count).toString()
    fun heartRate(bpm: Float): Pair<String, String> = "sensors/heart_rate" to Math.round(bpm).toString()

    // ---------------- the three files a container may write ----------------

    const val BRIGHTNESS = "display/brightness"
    /** Seconds before the screen turns off by itself. */
    const val TIMEOUT = "display/timeout"
    const val VOLUME = "audio/volume"
    /** Holds 0; writing a number of milliseconds vibrates the phone that long. */
    const val VIBRATE = "haptics/vibrate"

    /** The longest one write may vibrate. */
    const val MAX_VIBRATE_MS = 5_000

    val haptics: Map<String, String> = mapOf(VIBRATE to "0")

    /** What a container asked for by writing one of those files. */
    sealed interface Write {
        /** Android's brightness setting, 0 to 255. */
        data class Brightness(val level: Int) : Write
        data class Timeout(val seconds: Int) : Write
        data class Volume(val percent: Int) : Write
        data class Vibrate(val ms: Int) : Write
        /** A `NotificationManager` interruption filter. */
        data class DoNotDisturb(val filter: Int) : Write
    }

    const val DND = "dnd/mode"

    /**
     * The files [connected] containers may write now. Volume and vibration act on the phone, so they wait
     * for "Connect Selkie to Android"; brightness also waits for Android's "Modify system settings".
     */
    fun writable(connected: Boolean, canWriteSettings: Boolean, canSetDnd: Boolean = false): Set<String> =
        if (!connected) emptySet()
        else setOf(VOLUME, VIBRATE) + (if (canWriteSettings) setOf(BRIGHTNESS, TIMEOUT) else emptySet()) +
            // Do Not Disturb waits for Android's "Do Not Disturb access".
            (if (canSetDnd) setOf(DND) else emptySet())

    /**
     * What writing [text] to [name] asks for; null for anything but one whole number in the file's range,
     * which changes nothing and leaves the file as it was.
     */
    fun parseWrite(name: String, text: String): Write? {
        // The one file that takes a word: the same four it shows.
        if (name == DND) return when (text.trim()) {
            "off" -> NotificationManager.INTERRUPTION_FILTER_ALL
            "priority" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            "alarms" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            "silent" -> NotificationManager.INTERRUPTION_FILTER_NONE
            else -> null
        }?.let(Write::DoNotDisturb)
        val n = text.trim().takeIf { it.length in 1..5 && it.all(Char::isDigit) }?.toInt() ?: return null
        return when (name) {
            BRIGHTNESS -> Write.Brightness(n).takeIf { n in 0..255 }
            TIMEOUT -> Write.Timeout(n).takeIf { n in 15..1800 }
            VOLUME -> Write.Volume(n).takeIf { n in 0..100 }
            VIBRATE -> Write.Vibrate(n).takeIf { n in 1..MAX_VIBRATE_MS }
            else -> null
        }
    }

    /** [percent] of [max] volume steps, never rounding a quiet level down to silence. */
    fun volumeSteps(percent: Int, max: Int): Int =
        if (percent <= 0 || max <= 0) 0 else Math.round(percent * max / 100f).coerceIn(1, max)

    val README_TEXT = """
        Android's state, one value per file. Selkie writes these; they change as the phone does.

        battery/    capacity (percent), status, health, temperature (Celsius), time_to_full (seconds)
        thermal/    status: none, light, moderate, severe, critical, emergency, shutdown
        power/      saver, charging, plugged (no, ac, usb, wireless, dock)
        network/    state (connected, limited, portal, disconnected), type, metered, vpn, roaming
        wifi/       signal (dBm); ssid, and nearby (strength 0-4, open or secured, name a line, tabs
                    between), need Wi-Fi network names allowed
        telephony/  operator, signal (0-4), call_state (idle, ringing, offhook): need phone status allowed
        display/    brightness (0-255), timeout (seconds until the screen turns off), rotation (degrees), refresh_rate (Hz), hdr, density (dpi), cutout,
                    recording (yes while the desktop is in a screen recording; Android 15 and later)
        audio/      volume (percent), output, ringer_mode
        haptics/    vibrate: write milliseconds (1-5000) to vibrate the phone
        sensors/    light (lux), proximity, pressure (hPa), accelerometer, gyroscope, compass (degrees);
                    steps and heart_rate (bpm) need steps and heart rate allowed
        device/     model, android_version, security_patch, form_factor, posture, docked
        theme/      dark, accent, font_scale, contrast, reduced_motion
        dnd/mode    off, priority, alarms, silent
        locale/language, timezone/zone, storage/free and storage/total (bytes)
        location/   latitude, longitude (degrees), accuracy (metres): need location allowed
        contacts/all        every contact as vCards: needs contacts allowed
        calendar/upcoming   the next 30 days as iCalendar: needs the calendar allowed
        bluetooth/  state (on, off), paired (address, kind, name a line): need Bluetooth allowed
        notifications/  count, list (seconds since 1970, app, title, text a line, tabs between):
                    only in the one root-mode container you gave Android's notifications to

        A file you cannot read needs something allowed in Selkie: Settings, Android integration,
        Android permissions.
        "unknown" means Android did not say.

        Read-only, with three exceptions once Selkie is connected to Android: write 0-100 to
        audio/volume, milliseconds to haptics/vibrate and, with "Modify system settings" allowed
        for Selkie, 0-255 to display/brightness and 15-1800 to display/timeout. A file that is not writable yet says so:
        the write fails with "Permission denied".
    """.trimIndent() + "\n"

    /** The directories in the order the README lists them, for a screen that shows the tree. */
    val ORDER = listOf("battery", "thermal", "power", "network", "wifi", "telephony", "display", "audio", "haptics", "sensors",
        "device", "theme", "dnd", "locale", "timezone", "storage", "location", "contacts", "calendar", "bluetooth")

    /**
     * [values] by directory, in [ORDER], each with its files by name. A null value is a refused file.
     * The README is left out.
     */
    fun sections(values: Map<String, String?>): List<Pair<String, List<Pair<String, String?>>>> =
        values.filterKeys { '/' in it }.entries
            .groupBy({ it.key.substringBefore('/') }, { it.key.substringAfter('/') to it.value })
            .toList()
            .sortedBy { (dir, _) -> ORDER.indexOf(dir).let { if (it < 0) ORDER.size else it } }
            .map { (dir, files) -> dir to files.sortedBy { it.first } }

    /** One printable line: these end up as a file a script reads with `cat`. */
    fun oneLine(v: String): String = v.filter { it >= ' ' && it != '\u007f' }.trim().take(128).ifEmpty { UNKNOWN }

    // BatteryManager.BATTERY_PLUGGED_DOCK is API 33.
    private const val BATTERY_PLUGGED_DOCK = 8
    private val BLUETOOTH_OUTPUTS = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        26 /* TYPE_BLE_HEADSET */, 27 /* TYPE_BLE_SPEAKER */, 23 /* TYPE_HEARING_AID */,
    )
}
