package io.github.keplersj.selkie.platform

import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.roundToInt

/**
 * A game controller's input, worded for the engine (canvas: Perm-Quiet, "Game controllers"; droidc
 * `gamepad.rs`). Android gives a controller's buttons and sticks to the app on screen. While a
 * root-mode container's desktop or app is on screen, Selkie writes them as lines to `droidc
 * gamepad`, which root runs: there each controller is a kernel input device with the usual PC
 * gamepad layout. Rumble a game plays comes back as lines, for the same controller's motors.
 *
 * Without root there is no kernel device to make. Selkie then writes a placeholder file for each
 * controller in the container's `/dev/input`, and the engine's `padshim` library, loaded into Linux
 * programs, makes it read as a controller: it connects to Selkie, which writes the same input as
 * `struct input_event`s ([event]) and reads rumble back ([Record]).
 */
object Gamepads {
    /** The engine's name for this in `version`. */
    const val FEATURE = "gamepad"

    /**
     * Ends the name of every device made here. Android sees a device root makes as one more
     * controller and would hand its input back to Selkie: one with this name is never passed on.
     */
    const val SUFFIX = " (Selkie)"

    fun ours(name: String?): Boolean = name?.endsWith(SUFFIX) == true

    /** The name for the device that stands in for the controller Android calls [name]. */
    fun name(name: String?): String =
        (name.orEmpty().map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(48).ifEmpty { "Game controller" }) + SUFFIX

    /** The Linux button for an Android key code, laid out as the kernel's Xbox driver does. */
    fun button(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> 0x130
        KeyEvent.KEYCODE_BUTTON_B -> 0x131
        KeyEvent.KEYCODE_BUTTON_X -> 0x133
        KeyEvent.KEYCODE_BUTTON_Y -> 0x134
        KeyEvent.KEYCODE_BUTTON_L1 -> 0x136
        KeyEvent.KEYCODE_BUTTON_R1 -> 0x137
        KeyEvent.KEYCODE_BUTTON_L2 -> 0x138
        KeyEvent.KEYCODE_BUTTON_R2 -> 0x139
        KeyEvent.KEYCODE_BUTTON_SELECT -> 0x13a
        KeyEvent.KEYCODE_BUTTON_START -> 0x13b
        KeyEvent.KEYCODE_BUTTON_MODE -> 0x13c
        KeyEvent.KEYCODE_BUTTON_THUMBL -> 0x13d
        KeyEvent.KEYCODE_BUTTON_THUMBR -> 0x13e
        else -> null
    }

    /** A D-pad key as the hat axis it moves and which way: some controllers send keys, not the hat. */
    fun hatKey(keyCode: Int): Pair<Int, Int>? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> ABS_HAT0X to -1
        KeyEvent.KEYCODE_DPAD_RIGHT -> ABS_HAT0X to 1
        KeyEvent.KEYCODE_DPAD_UP -> ABS_HAT0Y to -1
        KeyEvent.KEYCODE_DPAD_DOWN -> ABS_HAT0Y to 1
        else -> null
    }

    const val ABS_X = 0x00
    const val ABS_Y = 0x01
    const val ABS_Z = 0x02
    const val ABS_RX = 0x03
    const val ABS_RY = 0x04
    const val ABS_RZ = 0x05
    const val ABS_HAT0X = 0x10
    const val ABS_HAT0Y = 0x11

    fun stick(v: Float): Int = (v.coerceIn(-1f, 1f) * 32767).roundToInt()
    fun trigger(v: Float): Int = (v.coerceIn(0f, 1f) * 255).roundToInt()
    fun hat(v: Float): Int = if (v > 0.5f) 1 else if (v < -0.5f) -1 else 0

    /**
     * Where each Linux axis stands, from what Android reports through [axis] (a `MotionEvent` axis).
     * A controller reports its triggers as one pair of axes or the other, so the larger is taken.
     */
    fun axes(axis: (Int) -> Float): Map<Int, Int> = linkedMapOf(
        ABS_X to stick(axis(MotionEvent.AXIS_X)),
        ABS_Y to stick(axis(MotionEvent.AXIS_Y)),
        ABS_RX to stick(axis(MotionEvent.AXIS_Z)),
        ABS_RY to stick(axis(MotionEvent.AXIS_RZ)),
        ABS_Z to trigger(maxOf(axis(MotionEvent.AXIS_LTRIGGER), axis(MotionEvent.AXIS_BRAKE))),
        ABS_RZ to trigger(maxOf(axis(MotionEvent.AXIS_RTRIGGER), axis(MotionEvent.AXIS_GAS))),
        ABS_HAT0X to hat(axis(MotionEvent.AXIS_HAT_X)),
        ABS_HAT0Y to hat(axis(MotionEvent.AXIS_HAT_Y)),
    )

    /** What the engine wrote back. */
    sealed interface Reply {
        data class Ready(val id: Int, val node: String) : Reply
        data class Failed(val id: Int, val why: String) : Reply
        /** Magnitudes 0..65535; [ms] 0 for until [Stop]. */
        data class Rumble(val id: Int, val strong: Int, val weak: Int, val ms: Int) : Reply
        data class Stop(val id: Int) : Reply
    }

    fun reply(line: String): Reply? {
        val w = line.trim().split(' ', limit = 3)
        val id = w.getOrNull(1)?.toIntOrNull() ?: return null
        return when (w[0]) {
            "ready" -> Reply.Ready(id, w.getOrNull(2) ?: return null)
            "failed" -> Reply.Failed(id, w.getOrNull(2).orEmpty())
            "stop" -> Reply.Stop(id).takeIf { w.size == 2 }
            "rumble" -> {
                val n = w.getOrNull(2)?.split(' ')?.map { it.toIntOrNull() ?: return null } ?: return null
                if (n.size != 3 || n.any { it < 0 || it > 65535 }) return null
                Reply.Rumble(id, n[0], n[1], n[2])
            }
            else -> null
        }
    }

    // ---- without root: placeholders and records (droidc `crates/padshim`) ----

    const val EVENT = 24
    const val EV_FF = 0x15
    const val HELLO = 0x7f00
    const val UPLOAD = 0x7f01
    const val ERASE = 0x7f02

    /** The file that stands for a controller. [token] (16 bytes) is this container's alone. */
    fun placeholder(id: Int, vendor: Int, product: Int, token: ByteArray, name: String): String =
        "selkie-pad 1 $id %04x %04x ${token.joinToString("") { "%02x".format(it) }} $name\n".format(vendor and 0xffff, product and 0xffff)

    /** A `struct input_event` as 64-bit Linux lays it out. */
    fun event(type: Int, code: Int, value: Int, micros: Long = 0): ByteArray =
        java.nio.ByteBuffer.allocate(EVENT).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(micros / 1_000_000).putLong(micros % 1_000_000)
            .putShort(type.toShort()).putShort(code.toShort()).putInt(value).array()

    /** One of [Lines]' lines as the event it is, and whose; null for `add` and `remove`. */
    fun event(line: String, micros: Long = 0): Pair<Int, ByteArray>? {
        val w = line.split(' ')
        val id = w.getOrNull(1)?.toIntOrNull() ?: return null
        return when (w[0]) {
            "key" -> id to event(0x01, w[2].toInt(), w[3].toInt(), micros)
            "abs" -> id to event(0x03, w[2].toInt(), w[3].toInt(), micros)
            "syn" -> id to event(0, 0, 0, micros)
            else -> null
        }
    }

    /** What a program wrote: the first [EVENT] bytes of [bytes]. */
    data class Record(val head: ByteArray, val type: Int, val code: Int, val value: Int) {
        override fun equals(other: Any?) = other is Record && head.contentEquals(other.head) && type == other.type && code == other.code && value == other.value
        override fun hashCode() = type * 31 + code
    }

    fun record(bytes: ByteArray): Record? {
        if (bytes.size < EVENT) return null
        val b = java.nio.ByteBuffer.wrap(bytes, 16, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return Record(bytes.copyOf(16), b.short.toInt() and 0xffff, b.short.toInt() and 0xffff, b.int)
    }

    /**
     * A program's rumble, as it uploads, plays and erases effects: feed it each [Record] after the
     * first and it says what to do with controller [id]'s motors, if anything.
     */
    class Effects(private val id: Int) {
        private val known = HashMap<Int, Reply.Rumble>()

        fun take(r: Record): Reply? = when (r.type) {
            UPLOAD -> {
                // A byte each of strong and weak, then the milliseconds.
                known[r.code] = Reply.Rumble(id, (r.value and 0xff) * 257, (r.value ushr 8 and 0xff) * 257, r.value ushr 16)
                null
            }
            ERASE -> { known.remove(r.code); null }
            EV_FF -> known[r.code]?.takeIf { r.value > 0 && (it.strong > 0 || it.weak > 0) } ?: Reply.Stop(id)
            else -> null
        }
    }

    /** How hard Android's vibrator should run for a rumble, 1..255, or null for none. */
    fun amplitude(strong: Int, weak: Int): Int? =
        maxOf(strong, weak).takeIf { it > 0 }?.let { (it * 255 / 65535).coerceIn(1, 255) }

    /** How long to run it: what the game said, or until stopped, which Android wants a length for. */
    fun duration(ms: Int): Long = if (ms <= 0) 5_000L else ms.toLong().coerceAtMost(60_000L)

    /**
     * What each controller last said, so only changes are written, and each controller is
     * announced before its first input. Not thread-safe: one caller at a time.
     */
    class Lines {
        private val known = HashMap<Int, HashMap<Int, Int>>()

        val ids: Set<Int> get() = known.keys.toSet()

        /** Announces controller [id] once; null when it already was, or isn't one to pass on. */
        fun add(id: Int, vendor: Int, product: Int, name: String?): String? {
            if (ours(name) || id in known) return null
            known[id] = HashMap()
            return "add $id %04x %04x ${name(name)}".format(vendor and 0xffff, product and 0xffff)
        }

        fun key(id: Int, code: Int, down: Boolean): List<String> =
            if (id !in known) emptyList() else listOf("key $id $code ${if (down) 1 else 0}", "syn $id")

        /** The axes of [now] that moved since last time, and the end of the report if any did. */
        fun axes(id: Int, now: Map<Int, Int>): List<String> {
            val last = known[id] ?: return emptyList()
            val out = now.filter { (code, v) -> (last[code] ?: 0) != v }.map { (code, v) -> last[code] = v; "abs $id $code $v" }
            return if (out.isEmpty()) out else out + "syn $id"
        }

        fun remove(id: Int): String? = if (known.remove(id) != null) "remove $id" else null

        fun clear() = known.clear()
    }
}
