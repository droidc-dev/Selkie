package io.github.keplersj.selkie.platform

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

/**
 * The headset for OpenXR apps in containers. droidc's runtime in the container (`xrshim`) connects
 * here for each app; Selkie answers whether there is a headset for it, asks the person before the
 * app is given the view, tells the app when it is shown, where the head is for each frame, and
 * takes the frames it draws.
 *
 * One app at a time. Only programs of Selkie's own user are served: a container's programs are.
 * The screens read [state] and call back; what draws the frames and knows the head's pose attaches
 * itself with [view] and [sink] while it is on screen.
 */
class XrHost(private val socketName: String, private val headset: () -> Boolean) {
    private val _state = MutableStateFlow<XrImmersive>(XrImmersive.None)
    val state: StateFlow<XrImmersive> = _state

    /** The headset's view for the next frame; null while nothing on screen follows the head. */
    @Volatile var view: (() -> XrView?)? = null
    /** Takes a frame: one eye's width and height, and both eyes side by side as RGBA. */
    @Volatile var sink: ((Int, Int, ByteArray) -> Unit)? = null

    @Volatile private var server: LocalServerSocket? = null
    @Volatile private var app: LocalSocket? = null
    private val log = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Writes to the app, off whichever thread asked: the main thread never waits on a container. */
    private val out = Executors.newSingleThreadExecutor { r -> Thread(r, "xr-host-out").apply { isDaemon = true } }

    fun start(): Boolean {
        val s = try { LocalServerSocket(socketName) } catch (e: Exception) {
            Log.w(TAG, "can't listen on $socketName: ${e.message}"); return false
        }
        server = s
        kotlin.concurrent.thread(isDaemon = true, name = "xr-host") {
            while (server === s) {
                val c = try { s.accept() } catch (_: Exception) { break }
                kotlin.concurrent.thread(isDaemon = true, name = "xr-app") { serve(c) }
            }
        }
        current = this
        return true
    }

    private fun note(line: String) { if (log.size < MAX_LOG) log += line }

    private fun send(c: LocalSocket, bytes: ByteArray) {
        out.execute { runCatching { c.outputStream.write(bytes); c.outputStream.flush() }.onFailure { runCatching { c.close() } } }
    }

    private fun serve(c: LocalSocket) {
        var mine = false
        try {
            if (c.peerCredentials.uid != Process.myUid()) return
            val input = c.inputStream.buffered(1 shl 16)
            val hello = XrWire.read(input)?.let(XrWire::decode) as? XrWire.FromGuest.Hello ?: return
            val name = XrNeeds.name(hello)
            val refusal = synchronized(this) {
                XrNeeds.refusal(hello, headset(), busy = app != null).also { if (it == null) { app = c; mine = true } }
            }
            if (refusal != null) {
                send(c, XrWire.system(false, refusal, 0, 0))
                // Someone else's refusal doesn't replace what the person is looking at.
                if (_state.value is XrImmersive.None) _state.value = XrImmersive.Failed(name, refusal, XrNeeds.describe(hello) + "refused: $refusal")
                return
            }
            log.clear()
            XrNeeds.describe(hello).forEach(::note)
            send(c, XrWire.system(true, "", EYE, EYE))
            var last = 0L
            while (true) {
                when (val m = XrWire.read(input)?.let(XrWire::decode) ?: break) {
                    is XrWire.FromGuest.Session -> {
                        note("asked for the view" + if (m.profiles.isEmpty()) "" else "; controllers it knows: ${m.profiles.size}")
                        _state.value = XrImmersive.Asking(name, controllers = m.profiles.isNotEmpty())
                    }
                    XrWire.FromGuest.Wait -> {
                        // The app draws as fast as it is answered: answer once a frame.
                        val wait = PERIOD - (System.nanoTime() - last)
                        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                        last = System.nanoTime()
                        val running = _state.value as? XrImmersive.Running
                        val seen = view?.invoke()
                        send(c, XrWire.frame(last + PERIOD, PERIOD, render = running != null && !running.hidden && seen != null, seen ?: XrView.STILL))
                    }
                    is XrWire.FromGuest.Submit -> if (m.width > 0 && m.height > 0) sink?.invoke(m.width, m.height, m.pixels)
                    XrWire.FromGuest.Ended -> { note("the app ended its session"); if (_state.value !is XrImmersive.Failed) _state.value = XrImmersive.None }
                    XrWire.FromGuest.Bye -> break
                    is XrWire.FromGuest.Hello -> break
                }
            }
        } catch (_: Exception) {
        } finally {
            if (mine) {
                synchronized(this) { if (app === c) app = null }
                if (_state.value !is XrImmersive.Failed) _state.value = XrImmersive.None
            }
            runCatching { c.close() }
        }
    }

    private fun tell(target: XrWire.Target, reason: String = "") { app?.let { send(it, XrWire.state(target, reason)) } }

    private fun move(change: (XrImmersive.Running) -> XrImmersive.Running) {
        val now = _state.value as? XrImmersive.Running ?: return
        val next = change(now)
        _state.value = next
        if (next.target != now.target) tell(next.target)
    }

    /** The person's answer to "Start it?". */
    fun answer(start: Boolean, passthrough: Boolean) {
        val asking = _state.value as? XrImmersive.Asking ?: return
        if (start) {
            note("started")
            _state.value = XrImmersive.Running(asking.app, System.currentTimeMillis(), passthrough)
            tell(XrWire.Target.Focused)
        } else {
            _state.value = XrImmersive.None
            tell(XrWire.Target.Exit, "Not now")
        }
    }

    /** The app asked, and can't be given the view after all. */
    fun fail(reason: String) {
        val app = when (val s = _state.value) {
            is XrImmersive.Asking -> s.app
            is XrImmersive.Running -> s.app
            else -> return
        }
        note("refused: $reason")
        _state.value = XrImmersive.Failed(app, reason, log.toList())
        tell(XrWire.Target.Exit, reason)
    }

    /** Selkie's controls in front of the app (it keeps drawing, without input), or out of its way again. */
    fun controls(shown: Boolean) = move { it.copy(controls = shown) }

    /** Back to the panels with the app kept running, or back into it. */
    fun hide(hidden: Boolean) = move { it.copy(hidden = hidden, controls = false) }

    /** Shows or hides the room around the app while it runs. */
    fun passthrough(shown: Boolean) = move { it.copy(passthrough = shown) }

    fun stop() {
        if (_state.value !is XrImmersive.Running) return
        note("stopped from Selkie")
        _state.value = XrImmersive.None
        tell(XrWire.Target.Exit, "Stopped from Selkie")
    }

    /** "Back to panels" on the can't-start panel. */
    fun dismiss() { if (_state.value is XrImmersive.Failed) _state.value = XrImmersive.None }

    fun close() {
        if (current === this) current = null
        val s = server
        server = null
        runCatching { s?.close() }
        app?.let { tell(XrWire.Target.Exit, "Selkie stopped"); out.execute { runCatching { it.close() } } }
        out.shutdown()
        _state.value = XrImmersive.None
    }

    companion object {
        private const val TAG = "XrHost"
        private const val MAX_LOG = 64
        /** One eye's side, in pixels. A container draws without the graphics chip: small is what keeps up. */
        const val EYE = 1024
        /** 72 frames a second. */
        const val PERIOD = 13_888_889L
        /** The host of the running service, for the screens. */
        @Volatile var current: XrHost? = null
            private set
    }
}
