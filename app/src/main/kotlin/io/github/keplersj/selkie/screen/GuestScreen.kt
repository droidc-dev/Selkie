package io.github.keplersj.selkie.screen

import io.github.keplersj.selkie.platform.endNow
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import io.github.keplersj.selkie.proot.Invocation
import java.io.File
import java.io.OutputStream

/**
 * The Android screen for the guest: runs `droidc camera-in --screen` in the container and feeds it
 * what [projection] captures, as raw I420. Android already asked the person before [projection]
 * existed. [onEnded] runs once when the command exits or Android stops the capture; the caller then
 * calls [stop].
 */
class GuestScreen(private val inv: Invocation, private val log: File, private val projection: MediaProjection,
                  private val width: Int, private val height: Int, private val densityDpi: Int,
                  private val onEnded: () -> Unit) {
    @Volatile private var stopped = false
    @Volatile private var process: Process? = null
    @Volatile private var out: OutputStream? = null
    private val thread = HandlerThread("selkie-guest-screen").apply { start() }
    private val handler = Handler(thread.looper)
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var lastFrame = 0L
    private val frame = ByteArray(ScreenShare.i420Bytes(width, height))
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!stopped) onEnded() }
    }

    /** False when the command or the capture could not start; nothing is left running then. */
    fun start(): Boolean {
        val p = try {
            ProcessBuilder(inv.argv).redirectError(ProcessBuilder.Redirect.appendTo(log))
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
                .apply { environment().apply { clear(); putAll(inv.env) } }
                .start()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "camera-in --screen failed to start", e); stop(); return false
        }
        process = p
        out = p.outputStream
        Thread({
            runCatching { p.waitFor() }
            if (!stopped) onEnded()
        }, "selkie-guest-screen-wait").apply { isDaemon = true; start() }
        return try {
            val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            r.setOnImageAvailableListener({ onImage(it) }, handler)
            reader = r
            // Android 14 and later need the callback before the display.
            projection.registerCallback(callback, handler)
            display = projection.createVirtualDisplay("selkie-screen-share", width, height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
            display != null || run { stop(); false }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "screen capture did not start", e); stop(); false
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        runCatching { display?.release() }
        display = null
        runCatching { projection.unregisterCallback(callback) }
        runCatching { projection.stop() }
        out = null
        process?.let { p ->
            runCatching { p.outputStream.close() }
            Thread { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.endNow() }.start()
        }
        handler.post {
            runCatching { reader?.close() }
            reader = null
            thread.quitSafely()
        }
    }

    private fun onImage(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (stopped || now - lastFrame < 1000 / ScreenShare.FPS) return
            val plane = image.planes.firstOrNull() ?: return
            if (image.width != width || image.height != height || plane.pixelStride != 4) return
            if (!ScreenShare.toI420(plane.buffer, plane.rowStride, width, height, frame)) return
            lastFrame = now
            out?.let { o -> runCatching { o.write(frame); o.flush() } }
        } finally {
            image.close()
        }
    }

    private companion object { const val TAG = "SelkieScreen" }
}
