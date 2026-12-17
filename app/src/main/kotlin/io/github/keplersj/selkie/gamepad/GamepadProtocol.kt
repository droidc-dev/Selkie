package io.github.keplersj.selkie.gamepad

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * What Selkie and its proot agree on for game controllers (third_party/proot/patches/0010-evdev-emulation.patch):
 * the text that describes a controller in the guest's `/dev/input/eventN`, the `struct input_event`s written to
 * each guest process that opened it, and the rumble requests read back.
 *
 * Every controller is shown to the guest as a wired Xbox 360 pad with the kernel xpad driver's layout,
 * whatever it is in Android. Android has already turned each model's buttons and axes into its own standard
 * ones ([android.view.KeyEvent.KEYCODE_BUTTON_A], [android.view.MotionEvent.AXIS_X]...), and that pad is the one
 * layout SDL, Steam and Proton games all know without a mapping of their own.
 *
 * No Android types here, so the JVM tests cover it.
 */
object GamepadProtocol {
    const val EV_SYN = 0
    const val EV_KEY = 1
    const val EV_ABS = 3
    const val EV_FF = 0x15

    const val BTN_A = 0x130
    const val BTN_B = 0x131
    const val BTN_X = 0x133
    const val BTN_Y = 0x134
    const val BTN_TL = 0x136
    const val BTN_TR = 0x137
    const val BTN_SELECT = 0x13a
    const val BTN_START = 0x13b
    const val BTN_MODE = 0x13c
    const val BTN_THUMBL = 0x13d
    const val BTN_THUMBR = 0x13e

    const val ABS_X = 0
    const val ABS_Y = 1
    const val ABS_Z = 2
    const val ABS_RX = 3
    const val ABS_RY = 4
    const val ABS_RZ = 5
    const val ABS_HAT0X = 16
    const val ABS_HAT0Y = 17

    const val FF_RUMBLE = 0x50
    const val FF_GAIN = 0x60

    /** proot's private events for a rumble effect the guest uploaded or erased (`EVDEV_*` in the patch). */
    const val EVDEV_UPLOAD = 0x7f01
    const val EVDEV_LENGTH = 0x7f02
    const val EVDEV_ERASE = 0x7f03

    const val STICK_MAX = 32767
    const val TRIGGER_MAX = 255

    /** `sizeof(struct input_event)` for a 64-bit guest: two 64-bit time fields, type, code, value. */
    const val EVENT_SIZE = 24

    val BUTTONS = listOf(BTN_A, BTN_B, BTN_X, BTN_Y, BTN_TL, BTN_TR, BTN_SELECT, BTN_START, BTN_MODE, BTN_THUMBL, BTN_THUMBR)
    val STICKS = listOf(ABS_X, ABS_Y, ABS_RX, ABS_RY)
    val TRIGGERS = listOf(ABS_Z, ABS_RZ)
    val HATS = listOf(ABS_HAT0X, ABS_HAT0Y)

    /**
     * The description proot reads when a guest process opens the device. [socket] is the abstract socket that
     * serves it, [uniq] tells two controllers of the same model apart.
     */
    fun description(socket: String, uniq: String, rumble: Boolean): String = buildString {
        append("selkie-evdev 1\n")
        append("socket ").append(clean(socket)).append('\n')
        append("name Microsoft X-Box 360 pad\n")
        if (uniq.isNotBlank()) append("uniq ").append(clean(uniq)).append('\n')
        // BUS_USB, Microsoft, Xbox 360 wired controller, the version xpad reports.
        append("id 3 45e 28e 114\n")
        append("key ").append(BUTTONS.joinToString(" ")).append('\n')
        // code, minimum, maximum, fuzz, flat, resolution, value at rest: as xpad declares them.
        for (axis in STICKS) append("abs $axis -32768 $STICK_MAX 16 128 0 0\n")
        for (axis in TRIGGERS) append("abs $axis 0 $TRIGGER_MAX 0 0 0 0\n")
        for (axis in HATS) append("abs $axis -1 1 0 0 0 0\n")
        if (rumble) append("ff $FF_RUMBLE\n")
    }

    /** One line of the description can't hold a line break; proot reads up to the first one. */
    private fun clean(text: String) = text.replace(Regex("[\\r\\n]"), " ").trim()

    data class Event(val type: Int, val code: Int, val value: Int)

    /** [events] as the guest reads them, stamped [micros] (the kernel uses the wall clock by default). */
    fun encode(events: List<Event>, micros: Long): ByteArray {
        val out = ByteBuffer.allocate(events.size * EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        for (e in events) {
            out.putLong(micros / 1_000_000).putLong(micros % 1_000_000)
            out.putShort(e.type.toShort()).putShort(e.code.toShort()).putInt(e.value)
        }
        return out.array()
    }

    /** The event in the [EVENT_SIZE] bytes at [offset] of what the guest wrote. */
    fun decode(bytes: ByteArray, offset: Int = 0): Event {
        val b = ByteBuffer.wrap(bytes, offset, EVENT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.position(offset + 16)
        return Event(b.short.toInt() and 0xffff, b.short.toInt() and 0xffff, b.int)
    }

    /** A stick axis from Android's -1..1. */
    fun stick(value: Float): Int = (value.coerceIn(-1f, 1f) * STICK_MAX).roundToInt()

    /** A trigger axis from Android's 0..1. */
    fun trigger(value: Float): Int = (value.coerceIn(0f, 1f) * TRIGGER_MAX).roundToInt()

    /** A hat axis from Android's -1..1, where a d-pad reports only the ends and the middle. */
    fun hat(value: Float): Int = when {
        value > 0.5f -> 1
        value < -0.5f -> -1
        else -> 0
    }
}

/**
 * What a controller's buttons and axes are now, as the guest knows them. [button] and [axis] return the events
 * to send for a change (ending in a `SYN_REPORT`), or nothing when the guest already has that value; [current]
 * is what a process that has just opened the device needs to catch up.
 */
class PadState {
    private val buttons = HashMap<Int, Boolean>()
    private val axes = HashMap<Int, Int>()

    @Synchronized
    fun button(code: Int, pressed: Boolean): List<GamepadProtocol.Event> {
        if ((buttons[code] ?: false) == pressed) return emptyList()
        buttons[code] = pressed
        return listOf(GamepadProtocol.Event(GamepadProtocol.EV_KEY, code, if (pressed) 1 else 0), SYN)
    }

    /** Several axes read from one Android motion event: one report for those that changed. */
    @Synchronized
    fun axes(values: Map<Int, Int>): List<GamepadProtocol.Event> {
        val changed = values.filter { (code, value) -> (axes[code] ?: 0) != value }
        if (changed.isEmpty()) return emptyList()
        axes.putAll(changed)
        return changed.toSortedMap().map { (code, value) -> GamepadProtocol.Event(GamepadProtocol.EV_ABS, code, value) } + SYN
    }

    @Synchronized
    fun current(): List<GamepadProtocol.Event> {
        val held = buttons.filterValues { it }.keys.sorted().map { GamepadProtocol.Event(GamepadProtocol.EV_KEY, it, 1) }
        val moved = axes.filterValues { it != 0 }.toSortedMap().map { (code, value) ->
            GamepadProtocol.Event(GamepadProtocol.EV_ABS, code, value)
        }
        return if (held.isEmpty() && moved.isEmpty()) emptyList() else held + moved + SYN
    }

    /** Every button and axis the guest has heard of, for a reader that fell behind and missed some. */
    @Synchronized
    fun everything(): List<GamepadProtocol.Event> {
        if (buttons.isEmpty() && axes.isEmpty()) return emptyList()
        return buttons.toSortedMap().map { (code, down) -> GamepadProtocol.Event(GamepadProtocol.EV_KEY, code, if (down) 1 else 0) } +
            axes.toSortedMap().map { (code, value) -> GamepadProtocol.Event(GamepadProtocol.EV_ABS, code, value) } + SYN
    }

    /** Everything back at rest, as when the controller is disconnected or Selkie loses focus. */
    @Synchronized
    fun release(): List<GamepadProtocol.Event> {
        val up = buttons.filterValues { it }.keys.sorted().map { GamepadProtocol.Event(GamepadProtocol.EV_KEY, it, 0) }
        val centre = axes.filterValues { it != 0 }.keys.sorted().map { GamepadProtocol.Event(GamepadProtocol.EV_ABS, it, 0) }
        for (code in buttons.keys) buttons[code] = false
        for (code in axes.keys) axes[code] = 0
        return if (up.isEmpty() && centre.isEmpty()) emptyList() else up + centre + SYN
    }

    private companion object {
        val SYN = GamepadProtocol.Event(GamepadProtocol.EV_SYN, 0, 0)
    }
}

/**
 * The rumble effects one guest process keeps on a controller, and what its events ask the motors to do.
 *
 * Linux force feedback has the program upload an effect (two magnitudes and a length), then start and stop
 * it by number. proot hands the upload over as [GamepadProtocol.EVDEV_UPLOAD] and
 * [GamepadProtocol.EVDEV_LENGTH] events; starting and stopping are the guest's own `EV_FF` events.
 */
class RumbleEffects {
    /** [strong] and [weak] are 0..0xffff for the low- and high-frequency motor; [millis] 0 means until stopped. */
    data class Rumble(val strong: Int, val weak: Int, val millis: Int) {
        val silent: Boolean get() = strong == 0 && weak == 0
    }

    private data class Effect(val strong: Int = 0, val weak: Int = 0, val millis: Int = 0)

    private val effects = HashMap<Int, Effect>()
    private var playing: Int? = null
    private var gain = 0xffff

    /** What the motors should do after the guest's [event]; null when nothing changes. */
    fun handle(event: GamepadProtocol.Event): Rumble? = when (event.type) {
        GamepadProtocol.EVDEV_UPLOAD -> {
            val effect = (effects[event.code] ?: Effect())
                .copy(strong = event.value ushr 16 and 0xffff, weak = event.value and 0xffff)
            effects[event.code] = effect
            // Changing an effect that is playing changes what is felt: SDL stops a rumble by uploading zeros.
            if (playing == event.code) rumble(effect) else null
        }
        GamepadProtocol.EVDEV_LENGTH -> {
            effects[event.code] = (effects[event.code] ?: Effect()).copy(millis = event.value and 0xffff)
            if (playing == event.code) rumble(effects.getValue(event.code)) else null
        }
        GamepadProtocol.EVDEV_ERASE -> {
            effects.remove(event.code)
            stopIfPlaying(event.code)
        }
        GamepadProtocol.EV_FF -> when {
            event.code == GamepadProtocol.FF_GAIN -> {
                gain = event.value.coerceIn(0, 0xffff)
                playing?.let { effects[it] }?.let { rumble(it) }
            }
            event.value > 0 -> effects[event.code]?.let { playing = event.code; rumble(it) }
            else -> stopIfPlaying(event.code)
        }
        else -> null
    }

    /** The motors off, if this process left them on (it closed the device or died). */
    fun close(): Rumble? = playing?.let { playing = null; STOP }

    private fun stopIfPlaying(id: Int): Rumble? = if (playing == id) { playing = null; STOP } else null

    private fun rumble(effect: Effect) =
        Rumble((effect.strong.toLong() * gain / 0xffff).toInt(), (effect.weak.toLong() * gain / 0xffff).toInt(), effect.millis)

    private companion object {
        val STOP = Rumble(0, 0, 0)
    }
}

/**
 * Android's standard gamepad buttons and axes as the Xbox pad the guest sees. Android's constants are plain
 * numbers, so this needs no device either.
 */
object GamepadMap {
    // android.view.KeyEvent.KEYCODE_*
    private const val KEYCODE_DPAD_UP = 19
    private const val KEYCODE_DPAD_DOWN = 20
    private const val KEYCODE_DPAD_LEFT = 21
    private const val KEYCODE_DPAD_RIGHT = 22
    private const val KEYCODE_BUTTON_A = 96
    private const val KEYCODE_BUTTON_B = 97
    private const val KEYCODE_BUTTON_X = 99
    private const val KEYCODE_BUTTON_Y = 100
    private const val KEYCODE_BUTTON_L1 = 102
    private const val KEYCODE_BUTTON_R1 = 103
    private const val KEYCODE_BUTTON_L2 = 104
    private const val KEYCODE_BUTTON_R2 = 105
    private const val KEYCODE_BUTTON_THUMBL = 106
    private const val KEYCODE_BUTTON_THUMBR = 107
    private const val KEYCODE_BUTTON_START = 108
    private const val KEYCODE_BUTTON_SELECT = 109
    private const val KEYCODE_BUTTON_MODE = 110

    // android.view.MotionEvent.AXIS_*
    const val AXIS_X = 0
    const val AXIS_Y = 1
    const val AXIS_Z = 11
    const val AXIS_RX = 12
    const val AXIS_RY = 13
    const val AXIS_RZ = 14
    const val AXIS_HAT_X = 15
    const val AXIS_HAT_Y = 16
    const val AXIS_LTRIGGER = 17
    const val AXIS_RTRIGGER = 18
    const val AXIS_GAS = 22
    const val AXIS_BRAKE = 23

    /** The guest's button for an Android key code, or null when it isn't a plain button. */
    fun button(keyCode: Int): Int? = when (keyCode) {
        KEYCODE_BUTTON_A -> GamepadProtocol.BTN_A
        KEYCODE_BUTTON_B -> GamepadProtocol.BTN_B
        KEYCODE_BUTTON_X -> GamepadProtocol.BTN_X
        KEYCODE_BUTTON_Y -> GamepadProtocol.BTN_Y
        KEYCODE_BUTTON_L1 -> GamepadProtocol.BTN_TL
        KEYCODE_BUTTON_R1 -> GamepadProtocol.BTN_TR
        KEYCODE_BUTTON_SELECT -> GamepadProtocol.BTN_SELECT
        KEYCODE_BUTTON_START -> GamepadProtocol.BTN_START
        KEYCODE_BUTTON_MODE -> GamepadProtocol.BTN_MODE
        KEYCODE_BUTTON_THUMBL -> GamepadProtocol.BTN_THUMBL
        KEYCODE_BUTTON_THUMBR -> GamepadProtocol.BTN_THUMBR
        else -> null
    }

    /**
     * The guest axis and value for a key that Xbox pads report as an axis: the d-pad, which some controllers
     * send as keys and not as a hat, and the triggers of controllers that only have them as buttons.
     */
    fun keyAxis(keyCode: Int, pressed: Boolean): Pair<Int, Int>? = when (keyCode) {
        KEYCODE_DPAD_LEFT -> GamepadProtocol.ABS_HAT0X to if (pressed) -1 else 0
        KEYCODE_DPAD_RIGHT -> GamepadProtocol.ABS_HAT0X to if (pressed) 1 else 0
        KEYCODE_DPAD_UP -> GamepadProtocol.ABS_HAT0Y to if (pressed) -1 else 0
        KEYCODE_DPAD_DOWN -> GamepadProtocol.ABS_HAT0Y to if (pressed) 1 else 0
        KEYCODE_BUTTON_L2 -> GamepadProtocol.ABS_Z to if (pressed) GamepadProtocol.TRIGGER_MAX else 0
        KEYCODE_BUTTON_R2 -> GamepadProtocol.ABS_RZ to if (pressed) GamepadProtocol.TRIGGER_MAX else 0
        else -> null
    }

    /**
     * Which Android axes are a controller's right stick and triggers, from the axes it has.
     *
     * Android's own layouts put the right stick on Z/RZ and the triggers on LTRIGGER/RTRIGGER or BRAKE/GAS.
     * A controller Android has no layout for comes through with the kernel's raw axes instead: right stick on
     * RX/RY and, on an Xbox-style pad, the triggers on Z/RZ.
     */
    data class Layout(val rightX: Int, val rightY: Int, val leftTrigger: List<Int>, val rightTrigger: List<Int>) {
        /** Whether the triggers are axes at all; if not, the L2/R2 keys stand in. */
        val analogTriggers: Boolean get() = leftTrigger.isNotEmpty() || rightTrigger.isNotEmpty()
    }

    fun layout(axes: Set<Int>): Layout {
        val named = AXIS_LTRIGGER in axes || AXIS_RTRIGGER in axes || AXIS_BRAKE in axes || AXIS_GAS in axes
        val raw = !named && AXIS_RX in axes && AXIS_RY in axes
        return when {
            raw -> Layout(AXIS_RX, AXIS_RY, listOf(AXIS_Z).filter { it in axes }, listOf(AXIS_RZ).filter { it in axes })
            else -> Layout(AXIS_Z, AXIS_RZ, listOf(AXIS_LTRIGGER, AXIS_BRAKE).filter { it in axes },
                listOf(AXIS_RTRIGGER, AXIS_GAS).filter { it in axes })
        }
    }

    /** The guest's axis values for one Android motion event, read with [value] (`MotionEvent.getAxisValue`). */
    fun axes(layout: Layout, value: (Int) -> Float): Map<Int, Int> = buildMap {
        put(GamepadProtocol.ABS_X, GamepadProtocol.stick(value(AXIS_X)))
        put(GamepadProtocol.ABS_Y, GamepadProtocol.stick(value(AXIS_Y)))
        put(GamepadProtocol.ABS_RX, GamepadProtocol.stick(value(layout.rightX)))
        put(GamepadProtocol.ABS_RY, GamepadProtocol.stick(value(layout.rightY)))
        // Android reports a trigger on both of its names; a raw Z/RZ trigger may rest at -1.
        if (layout.leftTrigger.isNotEmpty()) put(GamepadProtocol.ABS_Z, GamepadProtocol.trigger(layout.leftTrigger.maxOf(value)))
        if (layout.rightTrigger.isNotEmpty()) put(GamepadProtocol.ABS_RZ, GamepadProtocol.trigger(layout.rightTrigger.maxOf(value)))
        put(GamepadProtocol.ABS_HAT0X, GamepadProtocol.hat(value(AXIS_HAT_X)))
        put(GamepadProtocol.ABS_HAT0Y, GamepadProtocol.hat(value(AXIS_HAT_Y)))
    }
}
