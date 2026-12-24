package io.github.keplersj.selkie.display

/**
 * JNI binding for `libselkie_compositor.so` (`native/selkie-compositor`): Selkie's in-app Wayland
 * compositor. Guest clients connect to its socket; the shown toplevel is drawn into the Surface given
 * to [setSurface].
 */
class NativeCompositor private constructor(@Volatile private var handle: Long) {
    val running: Boolean get() = handle != 0L

    /** The Surface to draw into (null: none, clients pause) and the view size in pixels. */
    fun setSurface(surface: android.view.Surface?, width: Int, height: Int) {
        if (handle != 0L) nativeSetSurface(handle, surface, width, height)
    }

    /** Refreshes a phone session's panel density; other compositor modes ignore it. */
    fun setPanel(scale: Float, xdpi: Float, ydpi: Float) {
        if (handle != 0L) nativeSetPanel(handle, scale, xdpi, ydpi)
    }

    fun input(kind: Int, code: Int = 0, pressed: Boolean = false, x: Float = 0f, y: Float = 0f) {
        if (handle != 0L) nativeInput(handle, kind, code, pressed, x, y)
    }

    /** Text a guest app copies goes to [listener], on a compositor thread; null stops it. */
    fun setClipboardListener(listener: ClipboardListener?) {
        if (handle != 0L) nativeSetClipboardListener(handle, listener)
    }

    /** Offers Android's clipboard [text] to guest apps as the selection (null: it has no text). */
    fun setClipboard(text: String?) {
        if (handle != 0L) nativeSetClipboard(handle, text)
    }

    /** Offers an image on Android's clipboard to guest apps; [mime] is `image/png` or `image/jpeg`. */
    fun setClipboardImage(mime: String, bytes: ByteArray) {
        if (handle != 0L) nativeSetClipboardImage(handle, mime, bytes)
    }

    /** A stylus event at view pixel ([x], [y]): [phase] is one of [Stylus]'s, [pressure] 0 to 1, tilts in degrees. */
    fun stylus(phase: Int, eraser: Boolean, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float) {
        if (handle != 0L) nativeStylus(handle, phase, eraser, x, y, pressure, tiltX, tiltY)
    }

    /** Drops text (`text/plain`, UTF-8) or an image on the guest app at view pixel ([x], [y]). */
    fun drop(x: Float, y: Float, mime: String, bytes: ByteArray) {
        if (handle != 0L) nativeDrop(handle, x, y, mime, bytes)
    }

    /** Called with what a guest app copies (from the compositor's threads, over JNI). */
    fun interface ClipboardListener {
        fun copied(text: String)
        /** An image, when the guest's selection has no text; [mime] is `image/png` or `image/jpeg`. */
        fun copiedImage(mime: String, bytes: ByteArray) {}
        /** A drag the guest started, read whole: [mime] is `text/plain` or an image type. */
        fun dragged(mime: String, bytes: ByteArray) {}
    }

    /** The focused guest text field's state goes to [listener], on the compositor thread; null stops it. */
    fun setTextInputListener(listener: TextInputListener?) {
        if (handle != 0L) nativeSetTextInputListener(handle, listener)
    }

    /** Guest keyboards follow [layout] (null: the bundled US layout). */
    fun setKeymap(layout: HardwareLayout?) {
        if (handle != 0L) nativeSetKeymap(handle, layout?.name, layout?.keys?.toIntArray())
    }

    /** Sends the keyboard's [update] to the focused guest text field. */
    fun textInput(update: GuestTextInput.Update) {
        if (handle != 0L) nativeTextInput(handle, update.deleteBefore, update.deleteAfter, update.commit, update.preedit)
    }

    /**
     * Called with the focused guest text field's state (over JNI, on the compositor thread): [active]
     * false when no guest field wants input. [text] is null when the guest sent none; [cursor] and
     * [anchor] are UTF-16 offsets into it; [rect] is the cursor in view pixels (x, y, width, height).
     * [enables] counts the guest's requests to enable the field: a new count asks for the keyboard.
     */
    fun interface TextInputListener {
        fun changed(
            active: Boolean, text: String?, cursor: Int, anchor: Int, hint: Int, purpose: Int, rect: IntArray?,
            enables: Int,
        )
    }

    /** JSON: clients, toplevels, commits, presented, output, frame {width, height, hash, sampled_colors}. */
    fun stats(): String = if (handle != 0L) nativeStats(handle) else "null"

    @Synchronized fun stop() {
        val h = handle
        handle = 0L
        if (h != 0L) nativeStop(h)
    }

    companion object {
        const val TOUCH_DOWN = 0
        const val TOUCH_MOTION = 1
        const val TOUCH_UP = 2
        const val TOUCH_CANCEL = 3
        const val POINTER_MOTION = 4
        const val POINTER_BUTTON = 5
        const val POINTER_AXIS = 6
        const val KEY = 7

        init { System.loadLibrary("selkie_compositor") }

        /** Listens on [socket] (a stale socket is replaced). Throws IOException if it can't. */
        fun start(socket: java.io.File, width: Int, height: Int): NativeCompositor {
            val h = nativeStart(socket.path, width, height)
            if (h == 0L) throw java.io.IOException("compositor did not start on $socket")
            return NativeCompositor(h)
        }

        /** A nested phone shell, fullscreen at the display's size and density. */
        fun startPhone(socket: java.io.File, width: Int, height: Int, scale: Float, xdpi: Float, ydpi: Float): NativeCompositor {
            val h = nativeStartPhone(socket.path, width, height, scale, xdpi, ydpi)
            if (h == 0L) throw java.io.IOException("compositor did not start on $socket")
            return NativeCompositor(h)
        }

        /**
         * Like [start], in app mode: one Linux app shown on its own at [scale] pixels per logical
         * pixel (pass the display density), with its menus and popovers.
         */
        fun startApp(socket: java.io.File, width: Int, height: Int, scale: Float): NativeCompositor {
            val h = nativeStartApp(socket.path, width, height, scale)
            if (h == 0L) throw java.io.IOException("compositor did not start on $socket")
            return NativeCompositor(h)
        }

        @JvmStatic private external fun nativeStart(socket: String, width: Int, height: Int): Long
        @JvmStatic private external fun nativeStartPhone(socket: String, width: Int, height: Int, scale: Float, xdpi: Float, ydpi: Float): Long
        @JvmStatic private external fun nativeStartApp(socket: String, width: Int, height: Int, scale: Float): Long
        @JvmStatic private external fun nativeSetPanel(handle: Long, scale: Float, xdpi: Float, ydpi: Float)
        @JvmStatic private external fun nativeSetSurface(handle: Long, surface: android.view.Surface?, width: Int, height: Int)
        @JvmStatic private external fun nativeInput(handle: Long, kind: Int, code: Int, pressed: Boolean, x: Float, y: Float)
        @JvmStatic private external fun nativeSetClipboardListener(handle: Long, listener: ClipboardListener?)
        @JvmStatic private external fun nativeSetClipboard(handle: Long, text: String?)
        @JvmStatic private external fun nativeSetClipboardImage(handle: Long, mime: String, bytes: ByteArray)
        @JvmStatic private external fun nativeStylus(
            handle: Long, phase: Int, eraser: Boolean, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float,
        )
        @JvmStatic private external fun nativeDrop(handle: Long, x: Float, y: Float, mime: String, bytes: ByteArray)
        @JvmStatic private external fun nativeSetTextInputListener(handle: Long, listener: TextInputListener?)
        @JvmStatic private external fun nativeTextInput(
            handle: Long,
            deleteBefore: Int,
            deleteAfter: Int,
            commit: String?,
            preedit: String?,
        )
        @JvmStatic private external fun nativeSetKeymap(handle: Long, name: String?, keys: IntArray?)
        @JvmStatic private external fun nativeStats(handle: Long): String
        @JvmStatic private external fun nativeStop(handle: Long)
    }
}
