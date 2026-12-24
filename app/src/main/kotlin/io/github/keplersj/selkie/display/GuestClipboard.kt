package io.github.keplersj.selkie.display

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Android's clipboard on the compositor's side (#150). Text a guest app copies becomes Android's
 * clip ([writer]). [CompositorView] offers the clip's text to guest apps when it gains focus or the
 * clip changes while it has focus, because since Android 10 only the focused app can read the
 * clipboard.
 */
object GuestClipboard {
    /** The label of clips Selkie sets, so the view doesn't read them back. */
    const val LABEL = "Selkie"

    /** The image types carried, with the file each is kept as (the compositor's `IMAGE_MIMES`). */
    val IMAGES = mapOf("image/png" to "clip.png", "image/jpeg" to "clip.jpg")

    /** Largest image carried either way (the compositor's `MAX_IMAGE`). */
    const val MAX_IMAGE = 16 shl 20

    /** The folder under the cache that the one copied image is kept in, shared through Selkie's file provider. */
    const val DIR = "clipboard"

    /**
     * Sets what a guest app copies as Android's clip, on the main thread, while [allowed] says the
     * container may use the clipboard.
     */
    /** The view showing each compositor, which is where a drag out of Linux has to start from. */
    private val views = java.util.WeakHashMap<NativeCompositor, java.lang.ref.WeakReference<android.view.View>>()

    fun shows(view: android.view.View, compositor: NativeCompositor?) = synchronized(views) {
        views.entries.removeAll { it.value.get() === view }
        if (compositor != null) views[compositor] = java.lang.ref.WeakReference(view)
    }

    /** The folder under the cache that the one dragged image is kept in. */
    const val DRAG_DIR = "drag"

    /**
     * Starts Android's own drag from [view] carrying what a Linux app began dragging, so it can be
     * dropped on another app (or back on this one). Needs the finger still down, as Android requires.
     */
    internal fun startDrag(view: android.view.View, mime: String, bytes: ByteArray) {
        val context = view.context
        val (clip, flags) = if (mime == TEXT) {
            ClipData.newPlainText(LABEL, String(bytes)) to android.view.View.DRAG_FLAG_GLOBAL
        } else {
            val file = saveImage(context.cacheDir, mime, bytes, DRAG_DIR) ?: return
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".backups", file)
            ClipData(LABEL, arrayOf(mime), ClipData.Item(uri)) to
                (android.view.View.DRAG_FLAG_GLOBAL or android.view.View.DRAG_FLAG_GLOBAL_URI_READ)
        }
        val size = (56 * view.resources.displayMetrics.density).toInt()
        val shadow = object : android.view.View.DragShadowBuilder() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x99808080.toInt() }
            override fun onProvideShadowMetrics(outSize: android.graphics.Point, touch: android.graphics.Point) {
                outSize.set(size, size); touch.set(size / 2, size / 2)
            }
            override fun onDrawShadow(canvas: android.graphics.Canvas) {
                canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size / 5f, size / 5f, paint)
            }
        }
        runCatching { view.startDragAndDrop(clip, shadow, null, flags) }
    }

    fun writer(context: Context, compositor: NativeCompositor? = null, allowed: () -> Boolean = { true }): NativeCompositor.ClipboardListener {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        return object : NativeCompositor.ClipboardListener {
            override fun copied(text: String) { if (allowed()) main.post { write(app, text) } }
            override fun dragged(mime: String, bytes: ByteArray) {
                if (!allowed() || (mime != TEXT && mime !in IMAGES)) return
                val view = synchronized(views) { views[compositor]?.get() } ?: return
                view.post { startDrag(view, mime, bytes) }
            }
            override fun copiedImage(mime: String, bytes: ByteArray) {
                if (!allowed()) return
                // Written on the compositor's reader thread; only the clip itself is set on the main one.
                val file = runCatching { saveImage(app.cacheDir, mime, bytes) }.getOrNull() ?: return
                main.post { runCatching { writeImage(app, mime, file) } }
            }
        }
    }

    /** Keeps [bytes] as the one copied image under [cache], or null for a type or size not carried. */
    fun saveImage(cache: java.io.File, mime: String, bytes: ByteArray, folder: String = DIR): java.io.File? {
        val name = IMAGES[mime] ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE) return null
        val dir = java.io.File(cache, folder)
        dir.mkdirs()
        dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        return java.io.File(dir, name).also { it.writeBytes(bytes) }
    }

    private fun writeImage(context: Context, mime: String, file: java.io.File) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".backups", file)
        // The app that pastes is given read access to this one file by Android's clipboard.
        cm.setPrimaryClip(ClipData(LABEL, arrayOf(mime), ClipData.Item(uri)))
    }

    const val TEXT = "text/plain"

    /** What a drop described by [desc] is passed on as: [TEXT], an image type, or null for anything else. */
    fun dropType(desc: ClipDescription?): String? = when {
        desc == null -> null
        desc.hasMimeType("text/plain") || desc.hasMimeType("text/html") -> TEXT
        else -> imageType(desc)
    }

    /** The image type [desc] carries that Selkie passes on, or null. */
    fun imageType(desc: ClipDescription?): String? = IMAGES.keys.firstOrNull { desc?.hasMimeType(it) == true }

    /** The clip's image as [mime], or null when it has none, is too large or can't be read. Not for the main thread. */
    fun readImage(context: Context, mime: String): ByteArray? {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = try { cm.primaryClip } catch (_: SecurityException) { null } ?: return null
        val uri = (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).uri } ?: return null
        return runCatching {
            context.contentResolver.openTypedAssetFileDescriptor(uri, mime, null)?.createInputStream()?.use { limited(it, MAX_IMAGE) }
        }.getOrNull()
    }

    /** All of [input], or null once it passes [max] bytes or is empty. */
    internal fun limited(input: java.io.InputStream, max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    fun write(context: Context, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText(LABEL, text))
    }

    /** The clip's text, or null when it has none or can't be read. */
    fun read(context: Context): String? {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = try { cm.primaryClip } catch (_: SecurityException) { null } ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Decides when the view reads the clip. Android shows "Selkie pasted from your clipboard" on
     * every read, so a clip is read once per compositor (by its description's timestamp), and
     * Selkie's own clips are not read at all.
     */
    class Offers {
        private var target: Any? = null
        private var stamp: Long? = null

        /**
         * Whether to read the clip described by [desc] (null: no clip) and offer it to [target].
         * A clip with no description is offered as no text without reading it.
         */
        fun wants(target: Any, desc: ClipDescription?): Boolean {
            val s = desc?.timestamp ?: 0L
            if (target === this.target && s == stamp) return false
            this.target = target
            stamp = s
            return desc?.label?.toString() != LABEL
        }
    }
}
