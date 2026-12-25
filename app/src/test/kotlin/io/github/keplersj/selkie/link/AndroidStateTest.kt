package io.github.keplersj.selkie.link

import android.app.NotificationManager
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermissions

class AndroidStateTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun battery_uses_the_words_sysfs_uses() {
        val b = AndroidState.battery(level = 41, scale = 50, status = BatteryManager.BATTERY_STATUS_CHARGING,
            health = BatteryManager.BATTERY_HEALTH_GOOD, temperatureTenths = 315,
            plugged = BatteryManager.BATTERY_PLUGGED_USB, timeToFullMs = 90_500)
        assertEquals("82", b["battery/capacity"])
        assertEquals("Charging", b["battery/status"])
        assertEquals("Good", b["battery/health"])
        assertEquals("31.5", b["battery/temperature"])
        assertEquals("90", b["battery/time_to_full"])
        assertEquals("yes", b["power/charging"])
        assertEquals("usb", b["power/plugged"])
    }

    @Test fun battery_says_unknown_for_what_android_does_not_report() {
        val b = AndroidState.battery(level = -1, scale = 100, status = BatteryManager.BATTERY_STATUS_UNKNOWN,
            health = BatteryManager.BATTERY_HEALTH_UNKNOWN, temperatureTenths = null, plugged = 0, timeToFullMs = -1)
        assertEquals("unknown", b["battery/capacity"])
        assertEquals("Unknown", b["battery/status"])
        assertEquals("Unknown", b["battery/health"])
        assertEquals("unknown", b["battery/temperature"])
        assertEquals("unknown", b["battery/time_to_full"])
        assertEquals("no", b["power/charging"])
        assertEquals("no", b["power/plugged"])
    }

    @Test fun thermal_status_in_androids_words() {
        assertEquals("none", AndroidState.thermal(PowerManager.THERMAL_STATUS_NONE)["thermal/status"])
        assertEquals("severe", AndroidState.thermal(PowerManager.THERMAL_STATUS_SEVERE)["thermal/status"])
        assertEquals("shutdown", AndroidState.thermal(PowerManager.THERMAL_STATUS_SHUTDOWN)["thermal/status"])
        assertEquals("unknown", AndroidState.thermal(-1)["thermal/status"])
    }

    @Test fun network_states() {
        val wifi = NetworkState.of(validated = true, portal = false, notMetered = true, wifi = true)
        val n = AndroidState.network(wifi, signalDbm = -58)
        assertEquals("connected", n["network/state"])
        assertEquals("wifi", n["network/type"])
        assertEquals("no", n["network/metered"])
        assertEquals("no", n["network/vpn"])
        assertEquals("-58", n["wifi/signal"])

        val portal = AndroidState.network(NetworkState.of(validated = false, portal = true, notMetered = true, wifi = true))
        assertEquals("portal", portal["network/state"])
        val limited = AndroidState.network(NetworkState.of(validated = false, portal = false, notMetered = false, cellular = true),
            roaming = true, signalDbm = -90)
        assertEquals("limited", limited["network/state"])
        assertEquals("cellular", limited["network/type"])
        assertEquals("yes", limited["network/metered"])
        assertEquals("yes", limited["network/roaming"])
        // A signal on anything but Wi-Fi is not Wi-Fi's.
        assertEquals("unknown", limited["wifi/signal"])
    }

    @Test fun no_network_is_disconnected_and_nothing_else() {
        for (state in listOf(null, NetworkState.NONE)) {
            val n = AndroidState.network(state, vpn = true, roaming = true, signalDbm = -40)
            assertEquals("disconnected", n["network/state"])
            assertEquals("none", n["network/type"])
            assertEquals("no", n["network/metered"])
            assertEquals("no", n["network/vpn"])
            assertEquals("no", n["network/roaming"])
            assertEquals("unknown", n["wifi/signal"])
        }
    }

    @Test fun display_values() {
        val d = AndroidState.display(brightness = 300, rotation = 1, refreshRate = 119.88f, hdr = true, densityDpi = 420, cutout = true)
        assertEquals("255", d["display/brightness"])
        assertEquals("unknown", d["display/timeout"])
        assertEquals("30", AndroidState.display(1, 0, 0f, false, 0, false, timeoutMs = 30_000)["display/timeout"])
        assertEquals("90", d["display/rotation"])
        assertEquals("120", d["display/refresh_rate"])
        assertEquals("yes", d["display/hdr"])
        assertEquals("420", d["display/density"])
        assertEquals("yes", d["display/cutout"])
        assertEquals("unknown", AndroidState.display(null, 0, 0f, false, 0, false)["display/brightness"])
        assertEquals("unknown", AndroidState.display(null, 0, 0f, false, 0, false)["display/recording"])
        assertEquals("yes", AndroidState.display(null, 0, 0f, false, 0, false, recording = true)["display/recording"])
        assertEquals("no", AndroidState.display(null, 0, 0f, false, 0, false, recording = false)["display/recording"])
    }

    @Test fun audio_output_prefers_what_is_plugged_in() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertEquals("speaker", AndroidState.audioOutput(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, speaker)))
        assertEquals("headphones", AndroidState.audioOutput(listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        assertEquals("bluetooth", AndroidState.audioOutput(listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)))
        assertEquals("usb", AndroidState.audioOutput(listOf(speaker, AudioDeviceInfo.TYPE_USB_HEADSET)))
        assertEquals("hdmi", AndroidState.audioOutput(listOf(AudioDeviceInfo.TYPE_HDMI)))
        assertEquals("none", AndroidState.audioOutput(emptyList()))
        val a = AndroidState.audio(volume = 5, maxVolume = 15, outputs = listOf(speaker), ringerMode = AudioManager.RINGER_MODE_VIBRATE)
        assertEquals("33", a["audio/volume"])
        assertEquals("vibrate", a["audio/ringer_mode"])
    }

    @Test fun form_factor_and_posture() {
        val normal = Configuration.UI_MODE_TYPE_NORMAL
        assertEquals("phone", AndroidState.formFactor(normal, 411, hasHinge = false))
        assertEquals("tablet", AndroidState.formFactor(normal, 800, hasHinge = false))
        assertEquals("foldable", AndroidState.formFactor(normal, 600, hasHinge = true))
        assertEquals("tv", AndroidState.formFactor(Configuration.UI_MODE_TYPE_TELEVISION, 540, hasHinge = false))
        assertEquals("car", AndroidState.formFactor(Configuration.UI_MODE_TYPE_CAR, 540, hasHinge = false))
        assertEquals("none", AndroidState.posture(null, hasHinge = false))
        assertEquals("unknown", AndroidState.posture(null, hasHinge = true))
        assertEquals("closed", AndroidState.posture(4f, hasHinge = true))
        assertEquals("half-open", AndroidState.posture(95f, hasHinge = true))
        assertEquals("open", AndroidState.posture(180f, hasHinge = true))
    }

    @Test fun device_values_are_one_printable_line() {
        val d = AndroidState.device(model = "motorola razr\nultra", androidVersion = "16", securityPatch = "",
            uiModeType = Configuration.UI_MODE_TYPE_NORMAL, smallestWidthDp = 411, hingeAngle = 90f, hasHinge = true, docked = false)
        assertEquals("motorola razrultra", d["device/model"])
        assertEquals("unknown", d["device/security_patch"])
        assertEquals("half-open", d["device/posture"])
        assertEquals("no", d["device/docked"])
    }

    @Test fun theme_follows_appearance() {
        val t = AndroidState.theme(Appearance(dark = true, accent = "#3a7d6f", textScale = 1.15f, animations = false, highContrast = true))
        assertEquals("yes", t["theme/dark"])
        assertEquals("#3a7d6f", t["theme/accent"])
        assertEquals("1.15", t["theme/font_scale"])
        assertEquals("high", t["theme/contrast"])
        assertEquals("yes", t["theme/reduced_motion"])
        assertEquals("unknown", AndroidState.theme(Appearance())["theme/accent"])
    }

    @Test fun do_not_disturb_modes() {
        assertEquals("off", AndroidState.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_ALL)["dnd/mode"])
        assertEquals("priority", AndroidState.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_PRIORITY)["dnd/mode"])
        assertEquals("alarms", AndroidState.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_ALARMS)["dnd/mode"])
        assertEquals("silent", AndroidState.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_NONE)["dnd/mode"])
    }

    @Test fun sensor_readings() {
        assertEquals("sensors/light" to "120.5", AndroidState.light(120.5f))
        assertEquals("sensors/proximity" to "near", AndroidState.proximity(true))
        assertEquals("sensors/accelerometer" to "0.10 9.81 -0.25", AndroidState.accelerometer(0.1f, 9.81f, -0.25f))
        assertEquals("sensors/compass" to "270", AndroidState.compass((-Math.PI / 2).toFloat()))
        assertEquals("sensors/compass" to "0", AndroidState.compass(0f))
    }

    @Test fun only_a_checked_image_gets_the_state() {
        assertTrue(AndroidState.shared(insecure = false, verified = true))
        assertTrue(AndroidState.shared(insecure = false, verified = null))
        assertFalse(AndroidState.shared(insecure = true, verified = null))
        assertFalse(AndroidState.shared(insecure = false, verified = false))
    }

    @Test fun one_unchecked_image_stops_the_sharing_for_all() {
        assertTrue(AndroidState.groupShares(listOf(true, true)))
        assertTrue(AndroidState.groupShares(listOf(true)))
        assertFalse(AndroidState.groupShares(listOf(true, false)))
        // An image whose state couldn't be read is not known to be checked.
        assertFalse(AndroidState.groupShares(listOf(true, null)))
    }

    @Test fun a_tree_stops_sharing_when_told() {
        val root = File(tmp.root, "android")
        val tree = AndroidStateTree(root, share = true)
        tree.write(mapOf("power/saver" to "no"))
        tree.share = false
        tree.write(mapOf("power/saver" to "no"))
        assertEquals(emptyList<String>(), root.list()!!.toList())
        tree.share = true
        tree.write(mapOf("power/saver" to "no"))
        assertEquals("no\n", File(root, "power/saver").readText())
    }

    @Test fun every_file_has_a_name_the_tree_takes_and_a_line_in_the_readme() {
        val names = AndroidState.battery(1, 100, 0, 0, null, 0, -1).keys + AndroidState.powerSaver(false).keys +
            AndroidState.thermal(0).keys + AndroidState.network(null).keys +
            AndroidState.display(null, 0, 0f, false, 0, false).keys + AndroidState.audio(0, 0, emptyList(), 0).keys +
            AndroidState.device("", "", "", 0, 0, null, false, false).keys + AndroidState.theme(Appearance()).keys +
            AndroidState.doNotDisturb(0).keys + AndroidState.region("en-US", "UTC").keys + AndroidState.storage(1, 2).keys +
            listOf(AndroidState.light(0f), AndroidState.proximity(false), AndroidState.pressure(0f),
                AndroidState.accelerometer(0f, 0f, 0f), AndroidState.gyroscope(0f, 0f, 0f), AndroidState.compass(0f)).map { it.first } +
            AndroidState.REFUSED
        assertEquals(names.size, names.toSet().size)
        for (name in names) {
            assertTrue(name, AndroidStateTree.isName(name))
            assertTrue("$name is not in the README", name.substringAfter('/') in AndroidState.README_TEXT)
        }
    }

    @Test fun sections_follow_the_readme_order_and_leave_the_readme_out() {
        val s = AndroidState.sections(mapOf("power/saver" to "no", "battery/status" to "Full", "battery/capacity" to "82",
            "location/latitude" to null, "README" to "text", "zzz/new" to "1"))
        assertEquals(listOf("battery", "power", "location", "zzz"), s.map { it.first })
        assertEquals(listOf("capacity" to "82", "status" to "Full"), s[0].second)
        assertEquals(listOf("latitude" to null), s[2].second)
        // Every directory a file can be in has a place in the order.
        for (name in AndroidState.REFUSED + AndroidState.network(null).keys) assertTrue(name.substringBefore('/') in AndroidState.ORDER)
    }

    @Test fun names_cannot_climb_out_of_the_tree() {
        for (bad in listOf("../x", "/etc/passwd", "a/b/c", "a/../b", "", "a/", ".hidden", "A")) assertFalse(bad, AndroidStateTree.isName(bad))
    }

    private fun mode(f: File) = PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath(), NOFOLLOW_LINKS))

    @Test fun tree_writes_values_and_refused_files() {
        val root = File(tmp.root, "run/android")
        AndroidStateTree(root, share = true).write(mapOf("battery/capacity" to "82", "location/latitude" to null))
        assertEquals("82\n", File(root, "battery/capacity").readText())
        assertEquals("r--r--r--", mode(File(root, "battery/capacity")))
        assertEquals("rwxr-xr-x", mode(File(root, "battery")))
        assertEquals("---------", mode(File(root, "location/latitude")))
        assertEquals(0L, File(root, "location/latitude").length())
        assertEquals(AndroidState.README_TEXT, File(root, "README").readText())
    }

    @Test fun an_untrusted_image_gets_an_empty_directory() {
        val root = File(tmp.root, "android")
        File(root, "battery").mkdirs()
        File(root, "battery/capacity").writeText("left over\n")
        AndroidStateTree(root, share = false).write(mapOf("battery/capacity" to "82"))
        assertTrue(root.isDirectory)
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    @Test fun unchanged_files_are_left_alone_and_changed_ones_replaced() {
        val root = File(tmp.root, "android")
        val tree = AndroidStateTree(root, share = true)
        tree.write(mapOf("battery/capacity" to "82", "power/saver" to "no"))
        val capacity = File(root, "battery/capacity")
        val saver = File(root, "power/saver")
        val before = Files.readAttributes(capacity.toPath(), "unix:ino")["ino"]
        val saverBefore = Files.readAttributes(saver.toPath(), "unix:ino")["ino"]
        tree.write(mapOf("battery/capacity" to "82", "power/saver" to "yes"))
        assertEquals(before, Files.readAttributes(capacity.toPath(), "unix:ino")["ino"])
        assertTrue(saverBefore != Files.readAttributes(saver.toPath(), "unix:ino")["ino"])
        assertEquals("yes\n", saver.readText())
    }

    @Test fun a_value_that_goes_away_takes_its_file() {
        val root = File(tmp.root, "android")
        val tree = AndroidStateTree(root, share = true)
        tree.write(mapOf("sensors/light" to "3.0", "power/saver" to "no"))
        tree.write(mapOf("power/saver" to "no"))
        assertFalse(File(root, "sensors/light").exists())
        assertTrue(File(root, "power/saver").exists())
    }

    @Test fun a_file_the_guest_removed_comes_back() {
        val root = File(tmp.root, "android")
        val tree = AndroidStateTree(root, share = true)
        tree.write(mapOf("power/saver" to "no"))
        assertTrue(File(root, "power/saver").delete())
        tree.write(mapOf("power/saver" to "no"))
        assertEquals("no\n", File(root, "power/saver").readText())
    }

    @Test fun nothing_is_written_through_a_link_the_guest_left() {
        val root = File(tmp.root, "android")
        val outside = tmp.newFolder("outside")
        val victim = File(outside, "capacity").apply { writeText("mine\n") }
        val tree = AndroidStateTree(root, share = true)
        tree.write(mapOf("battery/capacity" to "82", "power/saver" to "no"))

        // The guest swaps a file for a link to another file, and a directory for a link to another directory.
        File(root, "power/saver").delete()
        Files.createSymbolicLink(File(root, "power/saver").toPath(), victim.toPath())
        File(root, "battery/capacity").delete()
        File(root, "battery").delete()
        Files.createSymbolicLink(File(root, "battery").toPath(), outside.toPath())

        tree.write(mapOf("battery/capacity" to "83", "power/saver" to "yes"))
        assertEquals("mine\n", victim.readText())
        assertEquals(listOf("capacity"), outside.list()!!.toList())
        assertFalse(Files.isSymbolicLink(File(root, "battery").toPath()))
        assertFalse(Files.isSymbolicLink(File(root, "power/saver").toPath()))
        assertEquals("83\n", File(root, "battery/capacity").readText())
        assertEquals("yes\n", File(root, "power/saver").readText())
    }

    @Test fun a_link_where_the_tree_belongs_is_replaced_not_followed() {
        val outside = tmp.newFolder("elsewhere")
        File(outside, "keep").writeText("x")
        val root = File(tmp.root, "android")
        Files.createSymbolicLink(root.toPath(), outside.toPath())
        AndroidStateTree(root, share = true).write(mapOf("power/saver" to "no"))
        assertFalse(Files.isSymbolicLink(root.toPath()))
        assertEquals(listOf("keep"), outside.list()!!.toList())
        assertEquals("no\n", File(root, "power/saver").readText())
    }

    @Test fun remove_takes_the_tree_away() {
        val root = File(tmp.root, "android")
        val tree = AndroidStateTree(root, share = true)
        tree.write(mapOf("power/saver" to "no", "location/latitude" to null))
        tree.remove()
        assertFalse(root.exists())
    }

    // ---------------- the writable files ----------------

    @Test fun only_connected_containers_get_writable_files() {
        assertEquals(emptySet<String>(), AndroidState.writable(connected = false, canWriteSettings = true))
        assertEquals(setOf("audio/volume", "haptics/vibrate"), AndroidState.writable(connected = true, canWriteSettings = false))
        assertEquals(setOf("display/brightness", "display/timeout", "audio/volume", "haptics/vibrate"),
            AndroidState.writable(connected = true, canWriteSettings = true))
    }

    @Test fun a_write_is_one_number_in_range() {
        assertEquals(AndroidState.Write.Brightness(40), AndroidState.parseWrite("display/brightness", "40\n"))
        assertEquals(AndroidState.Write.Volume(100), AndroidState.parseWrite("audio/volume", " 100 "))
        assertEquals(AndroidState.Write.Vibrate(250), AndroidState.parseWrite("haptics/vibrate", "250"))
        for (bad in listOf("", "loud", "-1", "4 0", "1e2", "40\n50", "999999"))
            assertEquals(bad, null, AndroidState.parseWrite("audio/volume", bad))
        assertEquals(null, AndroidState.parseWrite("display/brightness", "256"))
        assertEquals(AndroidState.Write.Timeout(60), AndroidState.parseWrite("display/timeout", "60"))
        // Neither a screen that goes off at once nor one that never does.
        assertEquals(null, AndroidState.parseWrite("display/timeout", "0"))
        assertEquals(null, AndroidState.parseWrite("display/timeout", "1801"))
        assertEquals(null, AndroidState.parseWrite("audio/volume", "101"))
        assertEquals(null, AndroidState.parseWrite("haptics/vibrate", "0"))
        assertEquals(null, AndroidState.parseWrite("haptics/vibrate", "5001"))
        // Nothing else is ever acted on, whatever its mode says.
        assertEquals(null, AndroidState.parseWrite("battery/capacity", "50"))
    }

    @Test fun volume_percent_maps_to_steps_without_silencing_a_quiet_level() {
        assertEquals(0, AndroidState.volumeSteps(0, 15))
        assertEquals(1, AndroidState.volumeSteps(1, 15))
        assertEquals(8, AndroidState.volumeSteps(50, 15))
        assertEquals(15, AndroidState.volumeSteps(100, 15))
        assertEquals(0, AndroidState.volumeSteps(50, 0))
    }

    @Test fun the_tree_marks_writable_files_and_takes_what_was_written() {
        val root = java.io.File(tmp.root, "writes")
        val tree = AndroidStateTree(root, share = true)
        val values = mapOf("audio/volume" to "40", "display/brightness" to "128", "battery/capacity" to "82")
        tree.writable = setOf("audio/volume")
        tree.write(values)
        fun mode(name: String) = java.nio.file.attribute.PosixFilePermissions.toString(
            java.nio.file.Files.getPosixFilePermissions(java.io.File(root, name).toPath()))
        assertEquals("rw-r--r--", mode("audio/volume"))
        assertEquals("r--r--r--", mode("display/brightness"))
        assertEquals(emptyMap<String, String>(), tree.takeWrites())

        java.io.File(root, "audio/volume").writeText("65\n")
        assertEquals(mapOf("audio/volume" to "65\n"), tree.takeWrites())
        // Put back until the phone itself reports the new level; taken once.
        assertEquals("40\n", java.io.File(root, "audio/volume").readText())
        assertEquals(emptyMap<String, String>(), tree.takeWrites())

        // A file that was never writable is not read back, whatever the guest did to it.
        java.io.File(root, "battery/capacity").apply { setWritable(true); writeText("1\n") }
        assertEquals(emptyMap<String, String>(), tree.takeWrites())

        // Allowing brightness later changes its mode at the next write, though its value is the same.
        tree.writable = setOf("audio/volume", "display/brightness")
        tree.write(values)
        assertEquals("rw-r--r--", mode("display/brightness"))
        tree.writable = emptySet()
        tree.write(values)
        assertEquals("r--r--r--", mode("audio/volume"))
        java.io.File(root, "audio/volume").apply { setWritable(true); writeText("90\n") }
        assertEquals(emptyMap<String, String>(), tree.takeWrites())
    }

    @Test fun a_link_or_a_flood_in_a_writable_file_is_not_followed() {
        val root = java.io.File(tmp.root, "hostile")
        val tree = AndroidStateTree(root, share = true)
        tree.writable = setOf("audio/volume")
        tree.write(mapOf("audio/volume" to "40"))
        val secret = java.io.File(tmp.root, "secret").apply { writeText("77\n") }
        val file = java.io.File(root, "audio/volume")
        file.delete()
        java.nio.file.Files.createSymbolicLink(file.toPath(), secret.toPath())
        assertEquals(emptyMap<String, String>(), tree.takeWrites())
        assertEquals("40\n", file.readText())
        assertTrue(!java.nio.file.Files.isSymbolicLink(file.toPath()))

        file.writeText("9".repeat(4096))
        assertEquals(mapOf("audio/volume" to ""), tree.takeWrites())
        assertEquals("40\n", file.readText())
    }

    // ---------------- the files a permission opens ----------------

    @Test fun every_access_is_refused_until_allowed() {
        assertEquals(AndroidState.Access.entries.flatMap { it.files }, AndroidState.refused(emptySet()))
        val left = AndroidState.refused(setOf(AndroidState.Access.Location, AndroidState.Access.WifiDetails))
        assertTrue(left.none { it.startsWith("location/") || it == "wifi/ssid" })
        assertTrue("telephony/call_state" in left && "sensors/steps" in left)
        assertEquals(emptyList<String>(), AndroidState.refused(AndroidState.Access.entries.toSet()))
    }

    @Test fun location_is_rounded_and_unknown_without_a_fix() {
        assertEquals(mapOf("location/latitude" to "47.60621", "location/longitude" to "-122.33207", "location/accuracy" to "12"),
            AndroidState.location(47.6062095, -122.3320708, 12.4f))
        assertEquals(setOf("unknown"), AndroidState.location(null, null, null).values.toSet())
        // The same three files as the ones refused: allowing never adds or renames one.
        assertEquals(AndroidState.Access.Location.files.toSet(), AndroidState.location(null, null, null).keys)
    }

    @Test fun a_wifi_name_loses_its_quotes_and_androids_placeholder() {
        assertEquals("wifi/ssid" to "Home Net", AndroidState.wifiSsid("\"Home Net\""))
        assertEquals("wifi/ssid" to "unknown", AndroidState.wifiSsid("<unknown ssid>"))
        assertEquals("wifi/ssid" to "unknown", AndroidState.wifiSsid(null))
        // A name is one line whatever the network calls itself.
        assertFalse(AndroidState.wifiSsid("\"evil\nname\"").second.contains('\n'))
    }

    @Test fun telephony_names_states_and_never_a_number() {
        assertEquals(mapOf("telephony/operator" to "Example Mobile", "telephony/signal" to "3", "telephony/call_state" to "ringing"),
            AndroidState.telephony("Example Mobile", 3, 1))
        assertEquals(mapOf("telephony/operator" to "unknown", "telephony/signal" to "unknown", "telephony/call_state" to "unknown"),
            AndroidState.telephony("", 9, null))
        assertEquals("idle", AndroidState.telephony(null, null, 0)["telephony/call_state"])
        assertEquals("offhook", AndroidState.telephony(null, null, 2)["telephony/call_state"])
        assertEquals(AndroidState.Access.PhoneStatus.files.toSet(), AndroidState.telephony(null, null, null).keys)
    }

    @Test fun selkies_switch_and_androids_answer_are_both_needed() {
        val fine = android.Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = android.Manifest.permission.ACCESS_COARSE_LOCATION
        // Approximate location is enough for a position, but not for the network's name.
        assertTrue(StateAccess.granted(AndroidState.Access.Location) { it == coarse })
        assertFalse(StateAccess.granted(AndroidState.Access.WifiDetails) { it == coarse })
        assertTrue(StateAccess.granted(AndroidState.Access.WifiDetails) { it == fine })
        assertFalse(StateAccess.granted(AndroidState.Access.PhoneStatus) { false })
        assertTrue(StateAccess.granted(AndroidState.Access.BodySensors) { it == android.Manifest.permission.ACTIVITY_RECOGNITION })
        assertEquals(setOf(AndroidState.Access.Location), StateAccess.decode(setOf("location", "made-up")))
        assertEquals(emptySet<AndroidState.Access>(), StateAccess.decode(null))
    }

    @org.junit.Test fun contacts_are_vcards_with_nothing_that_could_start_another_line() {
        val (name, text) = AndroidState.contacts(listOf(
            AndroidState.Contact("Ada Lovelace", listOf("+44 20 7946 0000", "+44 20 7946 0000"), listOf("ada@example.org")),
            AndroidState.Contact("Smith; Jo, Jr\nEND:VCARD", listOf("555\nTEL:1"), listOf("a b@x;y")),
            AndroidState.Contact("  ", listOf("1")),
        ))
        org.junit.Assert.assertEquals("contacts/all", name)
        org.junit.Assert.assertEquals(listOf(
            "BEGIN:VCARD", "VERSION:3.0", "FN:Ada Lovelace", "TEL:+442079460000", "EMAIL:ada@example.org", "END:VCARD",
            "BEGIN:VCARD", "VERSION:3.0", "FN:Smith\\; Jo\\, Jr\\nEND:VCARD", "TEL:555TEL1", "EMAIL:ab@xy", "END:VCARD",
        ), text.lines())
        org.junit.Assert.assertEquals("", AndroidState.contacts(emptyList()).second)
        org.junit.Assert.assertTrue(io.github.keplersj.selkie.link.AndroidStateTree.isName(name))
    }

    @org.junit.Test fun the_calendar_is_one_icalendar_file_in_time_order() {
        val day = 86_400_000L
        val (name, text) = AndroidState.calendar(listOf(
            AndroidState.Event("Review, part 2", 1_800_003_600_000, 1_800_007_200_000, location = "Room 4; upstairs"),
            AndroidState.Event("", 1_800_000_000_000 - 1_800_000_000_000 % day, 1_800_000_000_000 - 1_800_000_000_000 % day + day, allDay = true),
        ))
        org.junit.Assert.assertEquals("calendar/upcoming", name)
        val lines = text.lines()
        org.junit.Assert.assertEquals("BEGIN:VCALENDAR", lines.first())
        org.junit.Assert.assertEquals("END:VCALENDAR", lines.last())
        org.junit.Assert.assertEquals(2, lines.count { it == "BEGIN:VEVENT" })
        // The all-day one starts earlier, so it comes first, with dates and no times.
        org.junit.Assert.assertTrue(lines.indexOf("SUMMARY:(no title)") < lines.indexOf("SUMMARY:Review\\, part 2"))
        org.junit.Assert.assertTrue(lines.contains("DTSTART;VALUE=DATE:20270115"))
        org.junit.Assert.assertTrue(lines.contains("DTEND;VALUE=DATE:20270116"))
        org.junit.Assert.assertTrue(lines.contains("DTSTART:20270115T090000Z"))
        org.junit.Assert.assertTrue(lines.contains("DTEND:20270115T100000Z"))
        org.junit.Assert.assertTrue(lines.contains("LOCATION:Room 4\\; upstairs"))
        org.junit.Assert.assertEquals(listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Selkie//Android calendar//EN", "END:VCALENDAR"),
            AndroidState.calendar(emptyList()).second.lines())
    }

    @org.junit.Test fun contacts_and_calendar_are_refused_until_allowed() {
        org.junit.Assert.assertTrue(AndroidState.refused(emptySet()).containsAll(listOf("contacts/all", "calendar/upcoming")))
        org.junit.Assert.assertFalse(AndroidState.refused(setOf(AndroidState.Access.Contacts)).contains("contacts/all"))
        org.junit.Assert.assertEquals(listOf(android.Manifest.permission.READ_CALENDAR), StateAccess.permissions(AndroidState.Access.Calendar))
    }

    @org.junit.Test fun a_whole_file_is_counted_on_the_screen_not_printed() {
        org.junit.Assert.assertEquals("87", io.github.keplersj.selkie.ui.shownValue("capacity", "87"))
        org.junit.Assert.assertEquals("2 contacts", io.github.keplersj.selkie.ui.shownValue("all",
            AndroidState.contacts(listOf(AndroidState.Contact("A"), AndroidState.Contact("B"))).second))
        org.junit.Assert.assertEquals("0 events", io.github.keplersj.selkie.ui.shownValue("upcoming", AndroidState.calendar(emptyList()).second))
    }

    @org.junit.Test fun bluetooth_is_a_state_and_one_paired_device_a_line() {
        val m = AndroidState.bluetooth(true, listOf(
            AndroidState.PairedDevice("f0:11:22:33:44:55", "Buds\nPro", 0x400),
            AndroidState.PairedDevice("00:AA:BB:CC:DD:EE", null, null),
            AndroidState.PairedDevice("not an address", "x", 0x100),
        ))
        org.junit.Assert.assertEquals("on", m["bluetooth/state"])
        org.junit.Assert.assertEquals(listOf("00:AA:BB:CC:DD:EE other unknown", "F0:11:22:33:44:55 audio BudsPro"), m["bluetooth/paired"]!!.lines())
        org.junit.Assert.assertEquals("unknown", AndroidState.bluetooth(null, emptyList())["bluetooth/state"])
        org.junit.Assert.assertEquals("off", AndroidState.bluetooth(false, emptyList())["bluetooth/state"])
        org.junit.Assert.assertTrue(AndroidState.refused(emptySet()).containsAll(m.keys))
    }

    @org.junit.Test fun the_local_network_is_an_access_with_no_files() {
        org.junit.Assert.assertEquals(emptyList<String>(), AndroidState.Access.LocalNetwork.files)
        org.junit.Assert.assertEquals("Printers, file servers and other devices on your Wi-Fi",
            io.github.keplersj.selkie.ui.StateAccessText.files(AndroidState.Access.LocalNetwork))
        org.junit.Assert.assertEquals(setOf(AndroidState.Access.LocalNetwork), StateAccess.decode(setOf("lan")))
        org.junit.Assert.assertFalse(io.github.keplersj.selkie.display.KeyboardCapture.supported(36))
        org.junit.Assert.assertTrue(io.github.keplersj.selkie.display.KeyboardCapture.supported(37))
    }

    @org.junit.Test fun the_microphone_is_an_access_with_no_files() {
        org.junit.Assert.assertEquals(emptyList<String>(), AndroidState.Access.Microphone.files)
        org.junit.Assert.assertEquals(listOf(android.Manifest.permission.RECORD_AUDIO), StateAccess.permissions(AndroidState.Access.Microphone))
        org.junit.Assert.assertEquals("A microphone for programs in a desktop", io.github.keplersj.selkie.ui.StateAccessText.files(AndroidState.Access.Microphone))
        org.junit.Assert.assertEquals(0, io.github.keplersj.selkie.audio.GuestMic.wholeFrames(1, 2))
        org.junit.Assert.assertEquals(4, io.github.keplersj.selkie.audio.GuestMic.wholeFrames(5, 2))
        org.junit.Assert.assertEquals(0, io.github.keplersj.selkie.audio.GuestMic.wholeFrames(-3, 2))
    }

    @org.junit.Test fun do_not_disturb_is_writable_only_with_androids_access_and_takes_its_own_words() {
        org.junit.Assert.assertFalse(AndroidState.DND in AndroidState.writable(connected = true, canWriteSettings = true))
        org.junit.Assert.assertTrue(AndroidState.DND in AndroidState.writable(connected = true, canWriteSettings = false, canSetDnd = true))
        org.junit.Assert.assertEquals(emptySet<String>(), AndroidState.writable(connected = false, canWriteSettings = true, canSetDnd = true))
        org.junit.Assert.assertEquals(AndroidState.Write.DoNotDisturb(android.app.NotificationManager.INTERRUPTION_FILTER_ALL),
            AndroidState.parseWrite(AndroidState.DND, "off\n"))
        org.junit.Assert.assertEquals(AndroidState.Write.DoNotDisturb(android.app.NotificationManager.INTERRUPTION_FILTER_NONE),
            AndroidState.parseWrite(AndroidState.DND, "silent"))
        org.junit.Assert.assertNull(AndroidState.parseWrite(AndroidState.DND, "unknown"))
        org.junit.Assert.assertNull(AndroidState.parseWrite(AndroidState.DND, "1"))
        // What it shows is what it takes.
        for (f in listOf(1, 2, 3, 4)) {
            val word = AndroidState.doNotDisturb(f).getValue(AndroidState.DND)
            org.junit.Assert.assertEquals(AndroidState.Write.DoNotDisturb(f), AndroidState.parseWrite(AndroidState.DND, word))
        }
    }
}
