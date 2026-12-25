package io.github.keplersj.selkie.display

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.hardware.input.InputManager
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import io.github.keplersj.selkie.gamepad.GamepadBridge

/**
 * Shows the compositor's output and sends it touch, mouse and keyboard input (view pixels; the
 * compositor maps them onto the shown client), and Android's clipboard text (see [GuestClipboard]).
 * While a guest text field has text input enabled, the Android keyboard composes into it (see
 * [GuestTextInput]); otherwise keyboard input goes as key events. Guest keyboards follow the layout
 * of the physical keyboard in use ([HardwareLayout]), and the US one for soft keyboard keys.
 */
@SuppressLint("ViewConstructor")
class CompositorView(context: Context, private val compositor: () -> NativeCompositor?) :
    SurfaceView(context), SurfaceHolder.Callback {

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private var size: Pair<Int, Int>? = null

    private val clips = context.getSystemService(ClipboardManager::class.java)
    private val offers = GuestClipboard.Offers()

    /** Whether Android's clip may be offered to the container on screen; its level decides (see `Trust`). */
    var clipboardAllowed: () -> Boolean = { false }
    /** Whether the container's players are in Android's media controls, so its media keys are too. */
    var mediaShared: () -> Boolean = { false }
    private val clipChanged = ClipboardManager.OnPrimaryClipChangedListener {
        if (hasWindowFocus()) offerClipboard()
    }

    private val imm = context.getSystemService(InputMethodManager::class.java)
    private val textSession = GuestTextInput.Session { u -> compositor()?.textInput(u) }
    private var listening: NativeCompositor? = null
    private val textListener = NativeCompositor.TextInputListener { active, text, cursor, anchor, hint, purpose, rect,
            enables ->
        val s = if (!active) null else GuestTextInput.State(text, cursor, anchor, hint, purpose,
            rect?.takeIf { it.size == 4 }?.let { Rect(it[0], it[1], it[0] + it[2], it[1] + it[3]) }, enables)
        post { textInputChanged(s) }
    }

    private val inputs = context.getSystemService(InputManager::class.java)
    /** The layout sent to [layoutFor] (null: US), and each keyboard's layout as last read. */
    private var layoutSent: HardwareLayout? = null
    private var layoutFor: NativeCompositor? = null
    private val layouts = HashMap<Int, HardwareLayout?>()
    private val deviceChanges = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) {}
        override fun onInputDeviceRemoved(id: Int) { layouts.remove(id) }
        // Also when the user picks another layout for it in Android's settings.
        override fun onInputDeviceChanged(id: Int) { layouts.remove(id) }
    }

    /** Has the guest keyboards follow [device]'s layout (US for none or a soft keyboard). */
    private fun followLayout(device: InputDevice?) {
        val c = compositor() ?: return
        val want = if (!HardwareLayout.isPhysical(device)) null
            else layouts.getOrPut(device!!.id) { HardwareLayout.of(device) }
        if (c === layoutFor && want == layoutSent) return
        c.setKeymap(want)
        layoutFor = c
        layoutSent = want
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        clips?.addPrimaryClipChangedListener(clipChanged)
        inputs?.registerInputDeviceListener(deviceChanges, null)
        listenTextInput()
    }

    override fun onDetachedFromWindow() {
        GuestClipboard.shows(this, null)
        clips?.removePrimaryClipChangedListener(clipChanged)
        inputs?.unregisterInputDeviceListener(deviceChanges)
        layouts.clear()
        listening?.setTextInputListener(null)
        listening = null
        textSession.reset()
        super.onDetachedFromWindow()
    }

    /** Listens to the current compositor's guest text fields. */
    private fun listenTextInput() {
        val c = compositor()
        if (c === listening) return
        listening?.setTextInputListener(null)
        textSession.reset()
        c?.setTextInputListener(textListener)
        listening = c
    }

    /**
     * The focused guest field changed (null: none wants input). Shows the keyboard for a new field and
     * each time the guest enables it again (GTK does when a focused field is tapped, so the keyboard
     * comes back after the user hid it), unless the field is [GuestTextInput.State.blind] (the session
     * bridge's, which stays enabled the whole session): that one waits for the keyboard button.
     */
    internal fun textInputChanged(s: GuestTextInput.State?) {
        val prev = textSession.state
        if (s == null) {
            if (prev != null) {
                textSession.reset()
                imm?.restartInput(this)
                imm?.hideSoftInputFromWindow(windowToken, 0)
            }
            return
        }
        // A new enable starts a new editing session.
        val enabled = prev == null || prev.enables != s.enables
        if (prev != null && enabled) textSession.restart(s) else textSession.state = s
        if (enabled || GuestTextInput.inputType(prev!!) != GuestTextInput.inputType(s)) {
            imm?.restartInput(this)
            if (enabled && !s.blind) {
                requestFocus()
                imm?.showSoftInput(this, 0)
            }
        } else {
            textSession.selection()?.let { imm?.updateSelection(this, it[0], it[1], it[2], it[3]) }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) offerClipboard() else GamepadBridge.current?.releaseAll()
    }

    /**
     * Something dragged from another Android app (split screen, a desktop window): text or an image
     * dropped here goes to the Linux app under the finger. Under the same rule as the clipboard, and
     * only for an app shown on its own; a whole desktop ignores drags from outside it.
     */
    override fun onDragEvent(event: android.view.DragEvent): Boolean {
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED ->
                return compositor() != null && clipboardAllowed() && GuestClipboard.dropType(event.clipDescription) != null
            android.view.DragEvent.ACTION_DROP -> {
                val c = compositor() ?: return false
                if (!clipboardAllowed()) return false
                val type = GuestClipboard.dropType(event.clipDescription) ?: return false
                val clip = event.clipData ?: return false
                val (x, y) = event.x to event.y
                if (type == GuestClipboard.TEXT) {
                    val text = (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).text }?.toString()
                    val bytes = text?.toByteArray()?.takeIf { it.isNotEmpty() && it.size <= GuestClipboard.MAX_IMAGE } ?: return false
                    c.drop(x, y, type, bytes)
                    return true
                }
                val uri = (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).uri } ?: return false
                // Android lets the receiving activity read a dragged file only through this, until it is released.
                val grant = (context as? android.app.Activity)?.requestDragAndDropPermissions(event)
                val app = context.applicationContext
                Thread({
                    val bytes = runCatching {
                        app.contentResolver.openTypedAssetFileDescriptor(uri, type, null)?.createInputStream()
                            ?.use { GuestClipboard.limited(it, GuestClipboard.MAX_IMAGE) }
                    }.getOrNull()
                    grant?.release()
                    if (bytes != null) post { if (compositor() === c) c.drop(x, y, type, bytes) }
                }, "selkie-drop").start()
                return true
            }
        }
        return true
    }

    /** Offers Android's clip to guest apps, if it is new to this compositor. */
    fun offerClipboard() {
        val c = compositor() ?: return
        if (!clipboardAllowed()) return
        val desc = clips?.primaryClipDescription
        if (!offers.wants(c, desc)) return
        val image = GuestClipboard.imageType(desc)?.takeIf { desc?.hasMimeType("text/*") != true }
        if (image == null) { c.setClipboard(GuestClipboard.read(context)); return }
        // An image and no text: read off the main thread, and only offered if it is still the clip.
        val app = context.applicationContext
        Thread({
            val bytes = GuestClipboard.readImage(app, image) ?: return@Thread
            post { if (compositor() === c && clips?.primaryClipDescription?.timestamp == desc?.timestamp) c.setClipboardImage(image, bytes) }
        }, "selkie-clip-image").start()
    }

    override fun surfaceCreated(h: SurfaceHolder) {}
    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
        size = width to height
        updatePanel()
        compositor()?.setSurface(h.surface, width, height)
    }

    private fun updatePanel() {
        val metrics = resources.displayMetrics
        compositor()?.setPanel(DisplayScale.forDensity(metrics.density), metrics.xdpi, metrics.ydpi)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        updatePanel()
    }

    /** Hands the current surface to the compositor; for a compositor started after the surface existed. */
    fun attach() {
        GuestClipboard.shows(this, compositor())
        listenTextInput()
        if (hasWindowFocus()) offerClipboard()
        val (w, h) = size ?: return
        updatePanel()
        if (holder.surface?.isValid == true) compositor()?.setSurface(holder.surface, w, h)
    }
    override fun surfaceDestroyed(h: SurfaceHolder) {
        size = null
        compositor()?.setSurface(null, 0, 0)
    }

    private fun send(kind: Int, code: Int = 0, pressed: Boolean = false, x: Float = 0f, y: Float = 0f) =
        compositor()?.input(kind, code, pressed, x, y)

    private var buttons = 0

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(e)
        requestFocus()
        if (isStylus(e)) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> stylus(Stylus.DOWN, e)
                MotionEvent.ACTION_MOVE -> stylus(Stylus.MOVE, e)
                MotionEvent.ACTION_UP -> stylus(Stylus.UP, e)
                MotionEvent.ACTION_CANCEL -> stylus(Stylus.OUT, e)
            }
            return true
        }
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                send(NativeCompositor.TOUCH_DOWN, e.getPointerId(i), x = e.getX(i), y = e.getY(i))
            MotionEvent.ACTION_MOVE -> for (p in 0 until e.pointerCount)
                send(NativeCompositor.TOUCH_MOTION, e.getPointerId(p), x = e.getX(p), y = e.getY(p))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                send(NativeCompositor.TOUCH_UP, e.getPointerId(i))
            MotionEvent.ACTION_CANCEL -> send(NativeCompositor.TOUCH_CANCEL)
        }
        return true
    }

    /** A pen or its eraser end, alone on the screen; a finger beside it stays a touch. */
    private fun isStylus(e: MotionEvent): Boolean = e.pointerCount == 1 &&
        e.getToolType(0).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }

    private fun stylus(phase: Int, e: MotionEvent) {
        val (tx, ty) = Stylus.tilt(e.getAxisValue(MotionEvent.AXIS_TILT), e.orientation)
        compositor()?.stylus(phase, e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER, e.x, e.y, e.pressure, tx, ty)
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        if (!isStylus(e)) return super.onHoverEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> stylus(Stylus.HOVER, e)
            // Android also says "exit" as the pen touches down; the Down that follows brings it back.
            MotionEvent.ACTION_HOVER_EXIT -> stylus(Stylus.OUT, e)
        }
        return true
    }

    private fun mouse(e: MotionEvent): Boolean {
        send(NativeCompositor.POINTER_MOTION, x = e.x, y = e.y)
        val now = e.buttonState
        for ((android, evdev) in listOf(MotionEvent.BUTTON_PRIMARY to KeyMap.BTN_LEFT,
                MotionEvent.BUTTON_SECONDARY to KeyMap.BTN_RIGHT, MotionEvent.BUTTON_TERTIARY to KeyMap.BTN_MIDDLE)) {
            val was = buttons and android != 0
            val is_ = now and android != 0
            if (was != is_) send(NativeCompositor.POINTER_BUTTON, evdev, is_)
        }
        buttons = now
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        // Sticks, triggers and d-pads go to the guest as a controller, not through the compositor.
        if (gamepadMotion?.invoke(e) == true || GamepadBridge.current?.motion(e) == true) return true
        if (!e.isFromSource(InputDevice.SOURCE_CLASS_POINTER) || isStylus(e)) return super.onGenericMotionEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> send(NativeCompositor.POINTER_MOTION, x = e.x, y = e.y)
            // wl_pointer.axis: about 10 units per wheel notch, positive is down/right.
            MotionEvent.ACTION_SCROLL -> send(NativeCompositor.POINTER_AXIS,
                x = e.getAxisValue(MotionEvent.AXIS_HSCROLL) * 10f, y = -e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 10f)
            else -> return super.onGenericMotionEvent(e)
        }
        return true
    }

    /** Game controllers of a root-mode container, asked before [GamepadBridge] (see `SessionService.gamepadKey`). */
    var gamepadKey: ((KeyEvent) -> Boolean)? = null
    var gamepadMotion: ((MotionEvent) -> Boolean)? = null

    private fun key(e: KeyEvent, pressed: Boolean): Boolean {
        if (gamepadKey?.invoke(e) == true || GamepadBridge.current?.key(e) == true) return true
        if (e.keyCode == KeyEvent.KEYCODE_BACK || KeyMap.androidHandles(e.keyCode, mediaShared())) return false
        val code = KeyMap.evdev(e.keyCode, e.scanCode) ?: return false
        followLayout(e.device)
        send(NativeCompositor.KEY, code, pressed)
        return true
    }

    override fun onKeyDown(keyCode: Int, e: KeyEvent) = key(e, true) || super.onKeyDown(keyCode, e)
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = key(e, false) || super.onKeyUp(keyCode, e)

    /** Types [text] as key presses (soft keyboard commits). */
    fun type(text: CharSequence) {
        followLayout(null)
        for (c in text) {
            val (code, shift) = KeyMap.forChar(c) ?: continue
            if (shift) send(NativeCompositor.KEY, KeyMap.KEY_LEFTSHIFT, true)
            send(NativeCompositor.KEY, code, true)
            send(NativeCompositor.KEY, code, false)
            if (shift) send(NativeCompositor.KEY, KeyMap.KEY_LEFTSHIFT, false)
        }
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        textSession.state?.let { s ->
            GuestTextInput.editorInfo(s, out)
            return GuestTextInput.Connection(this, textSession)
        }
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        out.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean { type(text); return true }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                followLayout(null)
                repeat(before) { send(NativeCompositor.KEY, 14, true); send(NativeCompositor.KEY, 14, false) }
                repeat(after) { send(NativeCompositor.KEY, 111, true); send(NativeCompositor.KEY, 111, false) }
                return true
            }
        }
    }
}
