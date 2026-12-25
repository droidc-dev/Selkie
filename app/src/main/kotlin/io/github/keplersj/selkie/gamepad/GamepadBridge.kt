package io.github.keplersj.selkie.gamepad

import android.content.Context
import android.hardware.input.InputManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Build
import android.os.CombinedVibration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.platform.Gamepads
import java.io.File
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gives the guest the game controllers Android has (Selkie #110, droidc #74), as Linux input devices that SDL,
 * Steam and Proton games open themselves.
 *
 * An app can't create a kernel input device, so Selkie's proot plays one (`PROOT_EVDEV`, patch 0010): for each
 * controller this writes `eventN` into [EngineEnv.gamepadDir], which every container sees as `/dev/input`,
 * and listens on the abstract socket that file names. proot connects a guest's open of the device there and
 * answers its ioctls from the file; this end writes the `struct input_event`s and reads the rumble requests.
 * The buttons and sticks come from [key] and [motion], which the session's view calls with what Android
 * delivers to it, so a controller drives the guest only while its window has focus.
 *
 * One per process, for every container, as for USB.
 */
class GamepadBridge(private val context: Context, private val env: EngineEnv) {
    private val input = context.getSystemService(InputManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val dir: File = env.gamepadDir
    /** By Android device id. Touched on the main thread only. */
    private val pads = HashMap<Int, Pad>()
    @Volatile private var stopped = false

    private val listener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = added(deviceId)
        override fun onInputDeviceRemoved(deviceId: Int) = removed(deviceId)
        override fun onInputDeviceChanged(deviceId: Int) {
            // A controller's sources and axes can arrive after it does.
            if (deviceId !in pads) added(deviceId)
        }
    }

    fun start() {
        if (input == null) return
        current = this
        clear()
        input.registerInputDeviceListener(listener, main)
        for (id in input.inputDeviceIds) added(id)
    }

    fun stop() {
        stopped = true
        if (current === this) current = null
        input?.unregisterInputDeviceListener(listener)
        main.post {
            for (pad in pads.values) pad.close()
            pads.clear()
            clear()
        }
    }

    /** A button of a controller the guest has: true when it was passed on. */
    fun key(e: KeyEvent): Boolean {
        val pad = pads[e.deviceId] ?: return false
        if (e.action != KeyEvent.ACTION_DOWN && e.action != KeyEvent.ACTION_UP) return false
        val pressed = e.action == KeyEvent.ACTION_DOWN
        GamepadMap.button(e.keyCode)?.let { pad.send(pad.state.button(it, pressed)); return true }
        val (axis, value) = GamepadMap.keyAxis(e.keyCode, pressed) ?: return false
        // A trigger with an axis reports its travel there; its key is only the far end of it.
        if (axis in GamepadProtocol.TRIGGERS && pad.layout.analogTriggers) return true
        pad.send(pad.state.axes(mapOf(axis to value)))
        return true
    }

    /** A stick, trigger or d-pad movement of a controller the guest has: true when it was passed on. */
    fun motion(e: MotionEvent): Boolean {
        val pad = pads[e.deviceId] ?: return false
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.actionMasked != MotionEvent.ACTION_MOVE) return false
        pad.send(pad.state.axes(GamepadMap.axes(pad.layout) { e.getAxisValue(it) }))
        return true
    }

    /** Lets go of everything: the window lost focus, and the releases will go somewhere else. */
    fun releaseAll() {
        for (pad in pads.values) pad.send(pad.state.release())
    }

    private fun added(deviceId: Int) {
        if (stopped || deviceId in pads) return
        val device = input.getInputDevice(deviceId) ?: return
        // A device root made for a root-mode container comes back from Android as one more controller.
        if (device.isVirtual || Gamepads.ours(device.name) || !isController(device)) return
        val slot = (0 until MAX_PADS).firstOrNull { n -> pads.values.none { it.slot == n } } ?: return
        val socket = env.gamepadSocket(slot)
        val server = try { LocalServerSocket(socket) } catch (e: Exception) {
            Log.w(TAG, "can't listen on $socket: ${e.message}"); return
        }
        val axes = device.motionRanges.filter { it.isFromSource(InputDevice.SOURCE_JOYSTICK) }.map { it.axis }.toSet()
        val pad = Pad(slot, server, GamepadMap.layout(axes), Rumbler.of(context, device))
        pads[deviceId] = pad
        try {
            // Whole or not at all: a guest watching /dev/input opens the file the moment it appears.
            val tmp = File(dir, ".$slot.tmp")
            tmp.writeText(GamepadProtocol.description(socket, device.descriptor.orEmpty(), pad.rumbler != null))
            tmp.setReadable(true, false)
            tmp.setWritable(true, false)
            if (!tmp.renameTo(pad.node)) throw java.io.IOException("can't rename to ${pad.node}")
        } catch (e: Exception) {
            Log.w(TAG, "can't describe ${device.name}: ${e.message}")
            pads.remove(deviceId)
            pad.close()
            return
        }
        Thread({ pad.serve() }, "selkie-pad-$slot").apply { isDaemon = true }.start()
        Log.i(TAG, "${device.name} is /dev/input/event$slot in the guest" + if (pad.rumbler != null) ", with rumble" else "")
    }

    private fun removed(deviceId: Int) {
        pads.remove(deviceId)?.close()
    }

    private fun isController(device: InputDevice): Boolean =
        (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (device.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    private fun clear() {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
    }

    /** One controller: its device file, its socket and the guest processes that have it open. */
    private inner class Pad(val slot: Int, val server: LocalServerSocket, val layout: GamepadMap.Layout, val rumbler: Rumbler?) {
        val node = File(dir, "event$slot")
        val state = PadState()
        val readers = CopyOnWriteArrayList<Reader>()
        @Volatile var closed = false

        fun send(events: List<GamepadProtocol.Event>) {
            if (events.isEmpty()) return
            val bytes = GamepadProtocol.encode(events, System.currentTimeMillis() * 1000)
            for (r in readers) r.offer(bytes)
        }

        fun serve() {
            while (!closed) {
                val c = try { server.accept() } catch (_: Exception) { break }
                try {
                    // Only this app's own guest processes.
                    if (c.peerCredentials.uid != Process.myUid()) { c.close(); continue }
                } catch (_: Exception) { try { c.close() } catch (_: Exception) {}; continue }
                Reader(c).start()
            }
        }

        fun close() {
            closed = true
            node.delete()
            try { server.close() } catch (_: Exception) {}
            for (r in readers) r.close()
            rumbler?.play(RumbleEffects.Rumble(0, 0, 0))
        }

        /** One open of the device in the guest. */
        inner class Reader(private val socket: LocalSocket) {
            private val queue = ArrayBlockingQueue<ByteArray>(QUEUE)
            private val behind = AtomicBoolean(false)
            private val effects = RumbleEffects()

            fun start() {
                // What is held now, before anything that changes it.
                state.current().takeIf { it.isNotEmpty() }
                    ?.let { queue.offer(GamepadProtocol.encode(it, System.currentTimeMillis() * 1000)) }
                readers.add(this)
                Thread({ write() }, "selkie-pad-$slot-out").apply { isDaemon = true }.start()
                Thread({ read() }, "selkie-pad-$slot-in").apply { isDaemon = true }.start()
            }

            /** As the kernel does for a reader that doesn't keep up, events it has no room for are dropped. */
            fun offer(bytes: ByteArray) {
                if (!queue.offer(bytes)) behind.set(true)
            }

            fun close() {
                readers.remove(this)
                try { socket.close() } catch (_: Exception) {}
                queue.offer(ByteArray(0))
            }

            private fun write() {
                try {
                    val out = socket.outputStream
                    while (!closed) {
                        val bytes = queue.take()
                        if (bytes.isEmpty()) break
                        out.write(bytes)
                        // It missed some: everything as it stands puts it right.
                        if (behind.getAndSet(false)) {
                            out.write(GamepadProtocol.encode(state.everything(), System.currentTimeMillis() * 1000))
                        }
                    }
                } catch (_: Exception) {
                } finally { close() }
            }

            private fun read() {
                try {
                    val input = socket.inputStream
                    val event = ByteArray(GamepadProtocol.EVENT_SIZE)
                    while (readFully(input, event)) {
                        effects.handle(GamepadProtocol.decode(event))?.let { rumbler?.play(it) }
                    }
                } catch (_: Exception) {
                } finally {
                    effects.close()?.let { rumbler?.play(it) }
                    close()
                }
            }

            private fun readFully(input: InputStream, into: ByteArray): Boolean {
                var n = 0
                while (n < into.size) {
                    val r = input.read(into, n, into.size - n)
                    if (r <= 0) return false
                    n += r
                }
                return true
            }
        }
    }

    /** A controller's motors: two when Android can drive them apart, else one for both. */
    private class Rumbler(private val manager: VibratorManager?, private val ids: IntArray, private val single: Vibrator?) {
        fun play(r: RumbleEffects.Rumble) {
            try {
                // A length of 0 is "until stopped"; games re-send long before this runs out.
                val millis = if (r.millis > 0) r.millis.toLong() else FOREVER_MS
                if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (r.silent) { manager.cancel(); return }
                    // By convention the first is the heavy low-frequency motor and the second the light one.
                    val levels = if (ids.size >= 2) listOf(r.strong, r.weak) else listOf(maxOf(r.strong, r.weak))
                    val combined = CombinedVibration.startParallel()
                    var any = false
                    for ((i, level) in levels.withIndex()) amplitude(level)?.let {
                        combined.addVibrator(ids[i], VibrationEffect.createOneShot(millis, it)); any = true
                    }
                    if (any) manager.vibrate(combined.combine()) else manager.cancel()
                } else if (single != null) {
                    val level = amplitude(maxOf(r.strong, r.weak))
                    if (level == null) single.cancel() else single.vibrate(VibrationEffect.createOneShot(millis, level))
                }
            } catch (e: Exception) {
                Log.w(TAG, "rumble: ${e.message}")
            }
        }

        /** Android's 1..255 from Linux's 0..0xffff; null for off. */
        private fun amplitude(level: Int): Int? = if (level <= 0) null else (level * 255 / 0xffff).coerceIn(1, 255)

        companion object {
            private const val FOREVER_MS = 30_000L

            fun of(context: Context, device: InputDevice): Rumbler? {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val manager = device.vibratorManager
                    if (manager.vibratorIds.isNotEmpty()) return Rumbler(manager, manager.vibratorIds, null)
                } else {
                    @Suppress("DEPRECATION")
                    val v = device.vibrator
                    if (v.hasVibrator()) return Rumbler(null, IntArray(0), v)
                }
                // Controls built into the device (a handheld) shake the device itself.
                if (device.isExternal) return null
                val own = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
                return own?.takeIf { it.hasVibrator() }?.let { Rumbler(null, IntArray(0), it) }
            }
        }
    }

    companion object {
        private const val TAG = "SelkieGamepad"
        private const val MAX_PADS = 8
        /** Reports a slow reader may have waiting; a stick sweep is a few hundred. */
        private const val QUEUE = 512

        /** The running bridge, for the view that receives the controllers' events. */
        @Volatile var current: GamepadBridge? = null
            private set
    }
}
