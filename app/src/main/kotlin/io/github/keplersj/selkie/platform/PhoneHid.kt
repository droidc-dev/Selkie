package io.github.keplersj.selkie.platform

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * What a Bluetooth keyboard and mouse say, as this phone says it to a TV or a computer. The other side needs
 * nothing of Selkie's: to it, the phone is an ordinary keyboard and mouse.
 */
object HidReports {
    const val KEYBOARD = 1
    const val MOUSE = 2
    const val LEFT = 1
    const val RIGHT = 2

    const val ENTER = 0x28
    const val ESCAPE = 0x29
    const val BACKSPACE = 0x2a
    const val TAB = 0x2b
    const val ARROW_RIGHT = 0x4f
    const val ARROW_LEFT = 0x50
    const val ARROW_DOWN = 0x51
    const val ARROW_UP = 0x52
    const val SHIFT = 0x02
    /** The Super key, which opens a Linux desktop's overview. */
    const val SUPER = 0x08

    /** A boot-style keyboard (modifiers, a spare byte, six keys) and a three-button mouse with a wheel. */
    val DESCRIPTOR: ByteArray = intArrayOf(
        0x05, 0x01, 0x09, 0x06, 0xa1, 0x01, 0x85, KEYBOARD,
        0x05, 0x07, 0x19, 0xe0, 0x29, 0xe7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
        0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00, 0xc0,
        0x05, 0x01, 0x09, 0x02, 0xa1, 0x01, 0x85, MOUSE, 0x09, 0x01, 0xa1, 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7f, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
        0xc0, 0xc0,
    ).map { it.toByte() }.toByteArray()

    fun key(modifiers: Int, usage: Int): ByteArray = byteArrayOf(modifiers.toByte(), 0, usage.toByte(), 0, 0, 0, 0, 0)
    val NO_KEY: ByteArray get() = key(0, 0)

    /** The reports for a movement; one report carries at most 127 steps, so a fast one takes several. */
    fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int = 0): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var x = dx; var y = dy; var w = wheel
        do {
            val sx = x.coerceIn(-127, 127); val sy = y.coerceIn(-127, 127); val sw = w.coerceIn(-127, 127)
            out.add(byteArrayOf(buttons.toByte(), sx.toByte(), sy.toByte(), sw.toByte()))
            x -= sx; y -= sy; w -= sw
        } while (x != 0 || y != 0 || w != 0)
        return out
    }

    private const val PLAIN = "-=[]\\;'`,./"
    private const val SHIFTED = "_+{}|:\"~<>?"
    private val PUNCTUATION = intArrayOf(0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38)
    private const val SHIFTED_DIGITS = "!@#$%^&*()"

    /** Modifiers and usage for [c] on a US layout, or null for what such a keyboard can't type. */
    fun typed(c: Char): Pair<Int, Int>? = when (c) {
        in 'a'..'z' -> 0 to 0x04 + (c - 'a')
        in 'A'..'Z' -> SHIFT to 0x04 + (c - 'A')
        in '1'..'9' -> 0 to 0x1e + (c - '1')
        '0' -> 0 to 0x27
        ' ' -> 0 to 0x2c
        '\n' -> 0 to ENTER
        '\t' -> 0 to TAB
        in SHIFTED_DIGITS -> SHIFT to 0x1e + SHIFTED_DIGITS.indexOf(c)
        in PLAIN -> 0 to PUNCTUATION[PLAIN.indexOf(c)]
        in SHIFTED -> SHIFT to PUNCTUATION[SHIFTED.indexOf(c)]
        else -> null
    }

    /** What to press to turn what was typed, [before], into [after]: how many deletions, and then what text. */
    fun edit(before: String, after: String): Pair<Int, String> {
        val same = before.commonPrefixWith(after).length
        return before.length - same to after.substring(same)
    }
}

/** This phone as a Bluetooth keyboard and mouse, while the screen that uses it is open. */
@SuppressLint("MissingPermission")
class PhoneHid(private val context: Context, private val onChange: (State) -> Unit) {
    sealed interface State {
        data object Starting : State
        /** Bluetooth is off, or this phone can't act as a keyboard. */
        data class Unavailable(val why: String) : State
        data class Waiting(val paired: List<Host>) : State
        data class Connecting(val name: String) : State
        data class Connected(val name: String) : State
    }
    data class Host(val name: String, val address: String)

    private var hid: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private var closed = false
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            if (!registered) host = null
            if (!closed) onChange(if (registered) waiting() else State.Unavailable("Android stopped Selkie from being a keyboard. Open this screen again."))
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (closed) return
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> { host = device; onChange(State.Connected(label(device))) }
                BluetoothProfile.STATE_CONNECTING -> onChange(State.Connecting(label(device)))
                BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) { host = null; onChange(waiting()) }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            hid?.replyReport(device, type, id, if (id.toInt() == HidReports.MOUSE) ByteArray(4) else ByteArray(8))
        }
    }

    fun open() {
        val a = adapter
        when {
            a == null -> onChange(State.Unavailable("This device has no Bluetooth."))
            !a.isEnabled -> onChange(State.Unavailable("Bluetooth is off. Turn it on, then open this screen again."))
            !a.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (closed) { a.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy); return }
                    val h = proxy as BluetoothHidDevice
                    hid = h
                    val sdp = BluetoothHidDeviceAppSdpSettings("Selkie", "Trackpad and keyboard", "Selkie",
                        BluetoothHidDevice.SUBCLASS1_COMBO, HidReports.DESCRIPTOR)
                    if (!h.registerApp(sdp, null, null, context.mainExecutor, callback))
                        onChange(State.Unavailable("Android wouldn't let Selkie act as a keyboard."))
                }
                override fun onServiceDisconnected(profile: Int) { hid = null; host = null }
            }, BluetoothProfile.HID_DEVICE) -> onChange(State.Unavailable("This device can't act as a Bluetooth keyboard."))
        }
    }

    private fun label(d: BluetoothDevice): String = d.name?.take(60) ?: "the other device"

    private fun waiting() = State.Waiting(adapter?.bondedDevices.orEmpty().map { Host(label(it), it.address) }.sortedBy { it.name.lowercase() })

    fun connect(h: Host) {
        val d = adapter?.bondedDevices?.firstOrNull { it.address == h.address } ?: return
        if (hid?.connect(d) == true) onChange(State.Connecting(h.name))
    }

    fun disconnect() { host?.let { hid?.disconnect(it) } }

    fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int = 0) {
        val d = host ?: return
        for (r in HidReports.mouse(buttons, dx, dy, wheel)) hid?.sendReport(d, HidReports.MOUSE, r)
    }

    fun click(button: Int) { mouse(button, 0, 0); mouse(0, 0, 0) }

    fun press(usage: Int, modifiers: Int = 0) {
        val d = host ?: return
        hid?.sendReport(d, HidReports.KEYBOARD, HidReports.key(modifiers, usage))
        hid?.sendReport(d, HidReports.KEYBOARD, HidReports.NO_KEY)
    }

    fun type(text: String) { for (c in text) HidReports.typed(c)?.let { (m, u) -> press(u, m) } }

    fun close() {
        closed = true
        val h = hid ?: return
        runCatching { host?.let { h.disconnect(it) }; h.unregisterApp() }
        runCatching { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, h) }
        hid = null; host = null
    }

    companion object {
        fun offered(ctx: Context): Boolean = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)

        /** What Android has to allow first: being a keyboard, and being found by the TV. */
        val PERMISSIONS: Array<String> = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_ADVERTISE) else emptyArray()

        fun allowed(ctx: Context) = PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}
