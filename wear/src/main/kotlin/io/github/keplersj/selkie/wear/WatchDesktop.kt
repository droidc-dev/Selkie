package io.github.keplersj.selkie.wear

import android.util.Log
import android.annotation.SuppressLint
import android.content.Context
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import io.github.keplersj.selkie.display.NativeCompositor
import java.io.File

// A container's own screen on the watch: the image's graphical session (a watch shell such as
// Baikal's), drawn by Selkie's compositor over the whole display. One output the size of the screen
// at scale 1, touch, and the crown as a scroll wheel. No keyboard, clipboard, sound or camera: a
// watch has too little memory to carry the phone's bridges beside a shell.

/**
 * The watch's one graphical session, kept while the app's process lives like [WatchTerminal]: its
 * compositor, and the session's process once it has started.
 */
object WatchDesktop {
    @Volatile var compositor: NativeCompositor? = null
        private set
    @Volatile private var process: Process? = null
    /** When it started, in milliseconds since boot. */
    @Volatile var since: Long = 0
        private set

    val running: Boolean get() = process?.isAlive == true

    /** Whether this build carries the compositor: without it a container on the watch is a terminal. */
    fun available(nativeLibDir: File): Boolean = File(nativeLibDir, "libselkie_compositor.so").isFile

    /** Starts the compositor on [socket] and then the session; [onExit] runs once when the session ends. */
    @Synchronized fun start(socket: File, width: Int, height: Int, argv: List<String>, env: Map<String, String>, log: File, onExit: () -> Unit) {
        stop()
        socket.parentFile?.mkdirs()
        val c = NativeCompositor.start(socket, width, height)
        compositor = c
        try {
            val pb = ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(log)
            pb.environment().apply { clear(); putAll(env) }
            val p = pb.start()
            process = p
            since = android.os.SystemClock.elapsedRealtime()
            Thread({
                p.waitFor()
                if (process === p) { stop(); onExit() }
            }, "watch-desktop-wait").apply { isDaemon = true }.start()
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    /** Ends the session and everything in it, then the compositor. */
    @Synchronized fun stop() {
        val p = process
        process = null
        p?.destroy()
        compositor?.stop()
        compositor = null
    }
}

/** What a touch on the session's screen becomes. */
sealed interface WatchTouchEvent {
    data class Down(val id: Int, val x: Float, val y: Float) : WatchTouchEvent
    data class Move(val id: Int, val x: Float, val y: Float) : WatchTouchEvent
    data class Up(val id: Int) : WatchTouchEvent
    data object Cancel : WatchTouchEvent
    /** The swipe from the left edge that leaves a watch app: back to Selkie, the session goes on. */
    data object Leave : WatchTouchEvent
}

/**
 * Sorts touches between the session and Selkie. A shell uses swipes for its own pages, so only one
 * that starts within [edge] pixels of the left edge and travels right past [leave] leaves; until
 * such a touch has shown which it is, the shell hears nothing of it. One that turns out to be a
 * tap, or to go another way, is passed on from where it started.
 */
class WatchTouch(private val edge: Float, private val slop: Float, private val leave: Float) {
    private var held: Triple<Int, Float, Float>? = null
    private var leaving = false

    fun down(id: Int, x: Float, y: Float, first: Boolean): List<WatchTouchEvent> {
        if (first) { held = null; leaving = false }
        if (first && x < edge) {
            held = Triple(id, x, y)
            return emptyList()
        }
        // A second finger: whatever the first was, both are the shell's now.
        return release() + WatchTouchEvent.Down(id, x, y)
    }

    fun move(id: Int, x: Float, y: Float): List<WatchTouchEvent> {
        val h = held
        if (h == null || h.first != id) return if (leaving) emptyList() else listOf(WatchTouchEvent.Move(id, x, y))
        val (dx, dy) = (x - h.second) to (y - h.third)
        if (leaving || (kotlin.math.abs(dx) < slop && kotlin.math.abs(dy) < slop)) return emptyList()
        if (dx > kotlin.math.abs(dy)) { leaving = true; return emptyList() }
        return release() + WatchTouchEvent.Move(id, x, y)
    }

    fun up(id: Int, x: Float): List<WatchTouchEvent> {
        val h = held
        if (h == null || h.first != id) return if (leaving) emptyList() else listOf(WatchTouchEvent.Up(id))
        held = null
        if (leaving) {
            leaving = false
            return if (x - h.second >= leave) listOf(WatchTouchEvent.Leave) else emptyList()
        }
        return listOf(WatchTouchEvent.Down(id, h.second, h.third), WatchTouchEvent.Up(id))
    }

    fun cancel(): List<WatchTouchEvent> {
        val quiet = held != null || leaving
        held = null; leaving = false
        return if (quiet) emptyList() else listOf(WatchTouchEvent.Cancel)
    }

    private fun release(): List<WatchTouchEvent> {
        val h = held ?: return emptyList()
        held = null; leaving = false
        return listOf(WatchTouchEvent.Down(h.first, h.second, h.third))
    }

    companion object {
        /** wl_pointer.axis units for the crown's [scroll] (Android: positive is away from the user). */
        fun crown(scroll: Float): Float = -scroll * CROWN_UNITS
        /** About a wheel notch per detent, as the phone's compositor view sends a mouse wheel. */
        const val CROWN_UNITS = 10f
    }
}

/** The surface a session is drawn on, and the watch's input for it. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
private class WatchDesktopView(context: Context, private val compositor: NativeCompositor, private val onLeave: () -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback {
    private val density = resources.displayMetrics.density
    private var touch = WatchTouch(EDGE_DP * density, SLOP_DP * density, 0f)
    private var pointed = false

    init {
        holder.addCallback(this)
        // Above the window, not seen through a hole in it: on a Pixel Watch 2 the hole stayed black
        // until the watch slept and woke, though frames were arriving. Nothing of Selkie is drawn
        // over a session, so nothing is lost by it.
        setZOrderOnTop(true)
        isFocusable = true; isFocusableInTouchMode = true
        contentDescription = "The container's screen"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    /** The crown's turns go to the view with focus, which a view asked before it is attached doesn't get. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { requestFocus() }
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) requestFocus()
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        touch = WatchTouch(EDGE_DP * density, SLOP_DP * density, width / 3f)
        compositor.setSurface(holder.surface, width, height)
        Log.i(TAG, "surface ${width}x$height, focus=${hasFocus()}")
        // What the compositor has drawn a little later, for telling a session that draws nothing
        // from a surface that shows nothing.
        postDelayed({ Log.i(TAG, "after 3 s: ${compositor.stats()}") }, 3000)
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) = compositor.setSurface(null, 0, 0)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        val events = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> touch.down(e.getPointerId(i), e.getX(i), e.getY(i), first = true)
            MotionEvent.ACTION_POINTER_DOWN -> touch.down(e.getPointerId(i), e.getX(i), e.getY(i), first = false)
            MotionEvent.ACTION_MOVE -> (0 until e.pointerCount).flatMap { touch.move(e.getPointerId(it), e.getX(it), e.getY(it)) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> touch.up(e.getPointerId(i), e.getX(i))
            MotionEvent.ACTION_CANCEL -> touch.cancel()
            else -> emptyList()
        }
        for (event in events) when (event) {
            is WatchTouchEvent.Down -> compositor.input(NativeCompositor.TOUCH_DOWN, event.id, x = event.x, y = event.y)
            is WatchTouchEvent.Move -> compositor.input(NativeCompositor.TOUCH_MOTION, event.id, x = event.x, y = event.y)
            is WatchTouchEvent.Up -> compositor.input(NativeCompositor.TOUCH_UP, event.id)
            WatchTouchEvent.Cancel -> compositor.input(NativeCompositor.TOUCH_CANCEL)
            WatchTouchEvent.Leave -> onLeave()
        }
        return true
    }

    /** The crown (or a bezel): a scroll wheel over the middle of the screen. */
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL || !e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) return super.onGenericMotionEvent(e)
        if (!pointed) {
            Log.i(TAG, "crown: ${e.getAxisValue(MotionEvent.AXIS_SCROLL)}")
            pointed = true
            compositor.input(NativeCompositor.POINTER_MOTION, x = width / 2f, y = height / 2f)
        }
        compositor.input(NativeCompositor.POINTER_AXIS, y = WatchTouch.crown(e.getAxisValue(MotionEvent.AXIS_SCROLL)))
        return true
    }

    private companion object {
        const val TAG = "SelkieWatch"
        const val EDGE_DP = 20f
        const val SLOP_DP = 8f
    }
}

/**
 * The container's screen over the whole display, with nothing of Selkie on it. A swipe from the
 * left edge goes back to Selkie; the session keeps running until it is stopped there.
 */
@Composable
fun WatchDesktopScreen(compositor: NativeCompositor, onLeave: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(modifier = Modifier.fillMaxSize(),
            factory = { c ->
                // The watch turns its screen off after seconds without a touch, and drops the app for
                // the watch face; a guest's screen is for looking at, so it stays on while this shows.
                WatchDesktopView(c, compositor, onLeave).also { it.keepScreenOn = true; it.requestFocus() }
            })
    }
}
