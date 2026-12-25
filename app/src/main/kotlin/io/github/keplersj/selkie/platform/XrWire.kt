package io.github.keplersj.selkie.platform

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Where something is and which way it faces: metres, and a quaternion (x, y, z, w). */
data class XrPose(val x: Float, val y: Float, val z: Float, val qx: Float, val qy: Float, val qz: Float, val qw: Float) {
    companion object { val IDENTITY = XrPose(0f, 0f, 0f, 0f, 0f, 0f, 1f) }
}

/** One eye: where it is, and how far it sees to each side, in radians (left and down are negative). */
data class XrEye(val pose: XrPose, val left: Float, val right: Float, val up: Float, val down: Float)

/** What the headset reports for a frame. */
data class XrView(val tracked: Boolean, val head: XrPose, val leftEye: XrEye, val rightEye: XrEye) {
    companion object {
        /** A head that isn't followed: looking straight ahead from where the app started. */
        val STILL = XrView(false, XrPose.IDENTITY,
            XrEye(XrPose.IDENTITY.copy(x = -0.032f), -0.785f, 0.785f, 0.785f, -0.785f),
            XrEye(XrPose.IDENTITY.copy(x = 0.032f), -0.785f, 0.785f, 0.785f, -0.785f))
    }
}

/**
 * What Selkie and droidc's OpenXR runtime in the container (`xrshim`) say to each other: one stream
 * of messages, each a little-endian `u32` length, a `u16` kind and its fields. The same layout as
 * droidc's `crates/xrshim/src/proto.rs`, version 1.
 */
object XrWire {
    const val VERSION = 1
    /** The app draws nothing; it only wants to know where the head is. */
    const val HEADLESS = 1
    const val OPENGL = 2
    const val VULKAN = 4
    private const val SHOWABLE = HEADLESS or OPENGL or VULKAN
    /** Whether droidc can hand over the pictures of an app that said [flags]. */
    fun showable(flags: Int) = flags and SHOWABLE != 0
    /** One eye is never larger than this on a side. */
    const val MAX_EYE = 4096
    private const val MAX_BODY = 2 * MAX_EYE * MAX_EYE * 4 + 64

    /** Where Selkie wants an app's session to be. */
    enum class Target(val wire: Int) { Hidden(1), Visible(2), Focused(3), Exit(4) }

    sealed interface FromGuest {
        data class Hello(val version: Int, val app: String, val engine: String, val flags: Int, val extensions: List<String>) : FromGuest
        data class Session(val profiles: List<String>) : FromGuest
        data object Wait : FromGuest
        /** Both eyes side by side (left first), [width] by [height] each, top row first, RGBA. Empty: nothing drawn. */
        class Submit(val width: Int, val height: Int, val time: Long, val pixels: ByteArray) : FromGuest
        data object Ended : FromGuest
        data object Bye : FromGuest
    }

    /** The next message's body, or null when the stream ended or sent a length nobody should. */
    fun read(input: InputStream): ByteArray? {
        fun exactly(n: Int): ByteArray? {
            val buf = ByteArray(n)
            var have = 0
            while (have < n) {
                val r = input.read(buf, have, n - have)
                if (r <= 0) return null
                have += r
            }
            return buf
        }
        val n = ByteBuffer.wrap(exactly(4) ?: return null).order(ByteOrder.LITTLE_ENDIAN).int
        if (n < 2 || n > MAX_BODY) return null
        return exactly(n)
    }

    fun decode(body: ByteArray): FromGuest? {
        val b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        fun str(): String { val a = ByteArray(b.short.toInt() and 0xffff); b.get(a); return String(a, Charsets.UTF_8) }
        fun strs(): List<String> = List(b.short.toInt() and 0xffff) { str() }
        return try {
            val msg = when (b.short.toInt() and 0xffff) {
                1 -> FromGuest.Hello(b.int, str(), str(), b.int, strs())
                2 -> FromGuest.Session(strs())
                3 -> FromGuest.Wait
                4 -> {
                    val w = b.int; val h = b.int; val time = b.long
                    if (w !in 0..MAX_EYE || h !in 0..MAX_EYE || b.remaining() != w * 2 * h * 4) return null
                    FromGuest.Submit(w, h, time, ByteArray(b.remaining()).also { b.get(it) })
                }
                5 -> FromGuest.Ended
                6 -> FromGuest.Bye
                else -> return null
            }
            msg.takeIf { !b.hasRemaining() }
        } catch (_: java.nio.BufferUnderflowException) { null }
    }

    private class Out(kind: Int) {
        val bytes = ByteArrayOutputStream()
        fun put(n: Int, fill: ByteBuffer.() -> Unit) = apply {
            bytes.write(ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array())
        }
        init { put(2) { putShort(kind.toShort()) } }
        fun str(s: String) = apply {
            val a = s.toByteArray(Charsets.UTF_8).let { if (it.size > 0xffff) it.copyOf(0xffff) else it }
            put(2) { putShort(a.size.toShort()) }
            bytes.write(a)
        }
        fun pose(p: XrPose) = put(28) { for (v in listOf(p.x, p.y, p.z, p.qx, p.qy, p.qz, p.qw)) putFloat(v) }
        fun done(): ByteArray {
            val body = bytes.toByteArray()
            return ByteBuffer.allocate(4 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size).put(body).array()
        }
    }

    /** Whether there is a headset for this app, why not, and the size Selkie would like one eye drawn at. */
    fun system(ok: Boolean, reason: String, width: Int, height: Int): ByteArray =
        Out(0x81).put(1) { put(if (ok) 1 else 0) }.str(reason).put(8) { putInt(width); putInt(height) }.done()

    fun state(target: Target, reason: String = ""): ByteArray =
        Out(0x82).put(1) { put(target.wire.toByte()) }.str(reason).done()

    /** The answer to a wait: when the frame will show, how long a frame lasts, whether to draw, and the view. */
    fun frame(time: Long, period: Long, render: Boolean, view: XrView): ByteArray {
        val o = Out(0x83).put(18) { putLong(time); putLong(period); put(if (render) 1 else 0); put(if (view.tracked) 1 else 0) }
        o.pose(view.head)
        for (e in listOf(view.leftEye, view.rightEye)) o.pose(e.pose).put(16) { putFloat(e.left); putFloat(e.right); putFloat(e.up); putFloat(e.down) }
        return o.done()
    }
}

/** An OpenXR app in a container and the headset: what the person is asked, and what is going on. */
sealed interface XrImmersive {
    data object None : XrImmersive
    /** The app asked for the view and waits for an answer. */
    data class Asking(val app: String, /** It has set up controls for controllers or hands. */ val controllers: Boolean = false) : XrImmersive
    /**
     * The app has a session. [controls]: Selkie's controls are in front of it and it has no input.
     * [hidden]: the person is back at their panels and the app is kept running, undrawn.
     */
    data class Running(val app: String, val since: Long, val passthrough: Boolean,
                       val controls: Boolean = false, val hidden: Boolean = false) : XrImmersive {
        /** What the app should be told. */
        val target: XrWire.Target get() = when {
            hidden -> XrWire.Target.Hidden
            controls -> XrWire.Target.Visible
            else -> XrWire.Target.Focused
        }
        fun minutes(now: Long): Long = ((now - since) / 60_000).coerceAtLeast(0)
    }
    data class Failed(val app: String, val reason: String, val log: List<String>) : XrImmersive
}

/** What an app needs, checked before it is given the view. */
object XrNeeds {
    /** Why [hello]'s app can't start here, or null when it can. */
    fun refusal(hello: XrWire.FromGuest.Hello, headset: Boolean, busy: Boolean): String? = when {
        hello.version != XrWire.VERSION ->
            "This container's droidc speaks a different version of Selkie's headset link (${hello.version}, Selkie has ${XrWire.VERSION})."
        !headset -> "This device isn't a headset."
        busy -> "Another app already has the headset. Stop it first."
        !XrWire.showable(hello.flags) ->
            "It draws with something other than Vulkan or OpenGL, which are all Selkie can show from a container."
        else -> null
    }

    /** A name to call the app by: its own, without anything that isn't text, or a plain one. */
    fun name(hello: XrWire.FromGuest.Hello): String =
        hello.app.filter { !it.isISOControl() }.trim().take(40).ifEmpty { "An OpenXR app" }

    /** The lines "Show log" starts with: what the app said about itself. */
    fun describe(hello: XrWire.FromGuest.Hello): List<String> = listOf(
        "app: ${name(hello)}" + hello.engine.filter { !it.isISOControl() }.trim().take(40).let { if (it.isEmpty()) "" else " (engine: $it)" },
        "link version: ${hello.version}",
        "graphics: " + when {
            hello.flags and XrWire.VULKAN != 0 -> "Vulkan"
            hello.flags and XrWire.OPENGL != 0 -> "OpenGL"
            hello.flags and XrWire.HEADLESS != 0 -> "none (headless)"
            else -> "unsupported"
        },
        "extensions: " + hello.extensions.take(32).joinToString(" ") { e -> e.filter { it.isLetterOrDigit() || it == '_' }.take(64) }.ifEmpty { "none" },
    )
}
