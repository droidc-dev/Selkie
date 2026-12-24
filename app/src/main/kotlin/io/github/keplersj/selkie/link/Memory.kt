package io.github.keplersj.selkie.link

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How short of memory the device is, in droidc's words (`memory.rs`), least first. */
enum class MemoryLevel(val wire: String) { Low("low"), Medium("medium"), Critical("critical") }

/**
 * The device running short of memory, as `droidc host-link` takes it in a `memory` line: GLib's memory
 * monitor hears it through droidc's low-memory-monitor stand-in, and Linux apps drop their caches before
 * Android closes the whole container.
 */
object MemoryPressure {
    /** Said again this often while memory stays short, since a warning is an event and not a state. */
    const val REPEAT_MS = 60_000L

    fun line(level: MemoryLevel): String = buildJsonObject {
        put("kind", "memory")
        put("level", level.wire)
    }.toString()

    /** Measured against [threshold], the free memory below which Android starts closing background apps. */
    fun level(available: Long, threshold: Long, low: Boolean): MemoryLevel? = when {
        threshold <= 0 -> if (low) MemoryLevel.Critical else null
        low || available < threshold -> MemoryLevel.Critical
        available < threshold * 3 / 2 -> MemoryLevel.Medium
        available < threshold * 2 -> MemoryLevel.Low
        else -> null
    }

    /** Whether to say [now]: it is worse than [said], or as bad and said [ago] milliseconds ago. */
    fun due(now: MemoryLevel?, said: MemoryLevel?, ago: Long): Boolean =
        now != null && (said == null || now > said || ago >= REPEAT_MS)
}

/**
 * Looks at the device's free memory while a container runs. Android 14 and later no longer tells a running
 * app that memory is short, so this asks, which is one cheap call.
 */
class MemoryWatcher(private val context: Context, private val onChange: (String) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var said: MemoryLevel? = null
    private var at = 0L
    private val look = object : Runnable {
        override fun run() {
            check(android.os.SystemClock.elapsedRealtime())
            handler.postDelayed(this, EVERY_MS)
        }
    }

    internal fun check(now: Long) {
        val m = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(m) ?: return
        val level = MemoryPressure.level(m.availMem, m.threshold, m.lowMemory)
        if (MemoryPressure.due(level, said, now - at)) { at = now; onChange(MemoryPressure.line(level!!)) }
        said = level
    }

    fun start() { handler.postDelayed(look, EVERY_MS) }
    fun stop() { handler.removeCallbacks(look); said = null }

    private companion object { const val EVERY_MS = 10_000L }
}
