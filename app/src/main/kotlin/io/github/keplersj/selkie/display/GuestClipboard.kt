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

    /** Sets each text a guest app copies as Android's clip, on the main thread. */
    fun writer(context: Context): NativeCompositor.ClipboardListener {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        return NativeCompositor.ClipboardListener { text -> main.post { write(app, text) } }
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
