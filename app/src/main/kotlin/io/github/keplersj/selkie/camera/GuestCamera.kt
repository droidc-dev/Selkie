package io.github.keplersj.selkie.camera

import io.github.keplersj.selkie.platform.endNow
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import io.github.keplersj.selkie.audio.RestartPolicy
import io.github.keplersj.selkie.proot.Invocation
import java.io.File
import java.io.OutputStream

/**
 * Android's camera for the guest: runs `droidc camera-in` in the container, which is a camera to Linux
 * programs and says when one connects to it ([onWanted]). The real camera is opened only by [send],
 * which the service calls once the person allowed it, and frames go to the command as raw I420. Until
 * then, and after [send] is turned off, the guest's camera shows black.
 *
 * Android gives a service that is not a camera service nothing once the app leaves the screen. If
 * `camera-in` keeps dying right away (an image without GStreamer's PipeWire plugin, or a droidc without
 * the command), it gives up and the desktop carries on without a camera.
 */
class GuestCamera(private val context: Context, private val inv: Invocation, private val log: File,
                  private val onWanted: (Boolean) -> Unit) {
    @Volatile private var stopped = false
    @Volatile private var process: Process? = null
    @Volatile private var out: OutputStream? = null
    private var thread: Thread? = null
    private val camThread = HandlerThread("selkie-guest-camera").apply { start() }
    private val handler = Handler(camThread.looper)
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    private var lastFrame = 0L
    private val frame = ByteArray(I420.bytes(WIDTH, HEIGHT))

    fun start() {
        thread = Thread({ loop() }, "selkie-guest-camera-feed").apply { isDaemon = true; start() }
    }

    fun stop() {
        stopped = true
        send(false)
        process?.let { p ->
            runCatching { p.outputStream.close() }
            Thread { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.endNow() }.start()
        }
        thread?.interrupt()
        thread = null
        handler.post { camThread.quitSafely() }
    }

    /** Turns the real camera on or off. Call only with Android's camera permission granted. */
    fun send(on: Boolean) { handler.post { if (on && !stopped) open() else close() } }

    private fun loop() {
        val policy = RestartPolicy()
        while (!stopped) {
            val began = SystemClock.elapsedRealtime()
            val code = runOnce()
            out = null
            onWanted(false)
            if (stopped) break
            val ran = SystemClock.elapsedRealtime() - began
            android.util.Log.i(TAG, "camera-in exited with $code after ${ran}ms")
            val wait = policy.next(ran) ?: run {
                android.util.Log.w(TAG, "camera-in keeps failing; the desktop has no camera (see ${log.name})")
                return
            }
            try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
        }
    }

    private fun runOnce(): Int {
        val p = try {
            ProcessBuilder(inv.argv).redirectError(ProcessBuilder.Redirect.appendTo(log))
                .apply { environment().apply { clear(); putAll(inv.env) } }
                .start()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "camera-in failed to start", e); return -1
        }
        process = p
        out = p.outputStream
        if (stopped) runCatching { p.outputStream.close() }
        try {
            p.inputStream.bufferedReader().forEachLine { line -> CameraGate.parse(line)?.let(onWanted) }
        } catch (e: Exception) {
            if (!stopped) android.util.Log.w(TAG, "camera-in stream ended", e)
        }
        return try { p.waitFor() } catch (_: InterruptedException) { -1 }
    }

    @SuppressLint("MissingPermission") // The service calls send(true) only after CAMERA was granted; a revoke fails here and is logged.
    private fun open() {
        if (device != null) return
        try {
            val manager = context.getSystemService(CameraManager::class.java)
            val id = pick(manager) ?: run { android.util.Log.w(TAG, "no camera offers ${WIDTH}x$HEIGHT"); return }
            val r = ImageReader.newInstance(WIDTH, HEIGHT, ImageFormat.YUV_420_888, 2)
            r.setOnImageAvailableListener({ onImage(it) }, handler)
            reader = r
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    device = d
                    try {
                        val request = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(r.surface) }.build()
                        d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                            listOf(OutputConfiguration(r.surface)), { handler.post(it) },
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    runCatching { s.setRepeatingRequest(request, null, handler) }
                                        .onFailure { android.util.Log.w(TAG, "camera did not start", it) }
                                }
                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    android.util.Log.w(TAG, "camera session failed"); close()
                                }
                            }))
                    } catch (e: Exception) { android.util.Log.w(TAG, "camera session failed", e); close() }
                }
                override fun onDisconnected(d: CameraDevice) { close() }
                override fun onError(d: CameraDevice, error: Int) { android.util.Log.w(TAG, "camera error $error"); close() }
            }, handler)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "camera did not open", e); close()
        }
    }

    private fun close() {
        runCatching { device?.close() }
        device = null
        runCatching { reader?.close() }
        reader = null
    }

    /** The front camera, as a laptop's would be, else any; only one that offers the size we send. */
    private fun pick(manager: CameraManager): String? {
        val usable = manager.cameraIdList.filter { id ->
            val map = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            map?.getOutputSizes(ImageFormat.YUV_420_888)?.any { it.width == WIDTH && it.height == HEIGHT } == true
        }
        return usable.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        } ?: usable.firstOrNull()
    }

    private fun onImage(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrame < 1000 / FPS) return
            val p = image.planes
            if (p.size < 3 || image.width != WIDTH || image.height != HEIGHT) return
            val ok = I420.pack(I420.Plane(p[0].buffer, p[0].rowStride, p[0].pixelStride),
                I420.Plane(p[1].buffer, p[1].rowStride, p[1].pixelStride),
                I420.Plane(p[2].buffer, p[2].rowStride, p[2].pixelStride), WIDTH, HEIGHT, frame)
            if (!ok) return
            lastFrame = now
            out?.let { o -> runCatching { o.write(frame); o.flush() } }
        } finally {
            image.close()
        }
    }

    companion object {
        private const val TAG = "SelkieCamera"
        /** What `droidc camera-in` reads by default. */
        const val WIDTH = 640
        const val HEIGHT = 480
        const val FPS = 15
    }
}
