package dev.droidc.portal

import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.droidc.portal.PortalAsks.Reply
import dev.droidc.portal.PortalAsks.What
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** How long Android gets to show one of the screens here before the Linux app is told nobody answered. */
const val START_TIMEOUT_MS = 15_000L

/**
 * Answers the portals of one Linux app for an APK that carries it. The host runs `droidc host-link
 * --answers` [PortalAsks.ANSWERS] in the container, hands each line it prints to [onLine], and writes what
 * [Host.send] is given back to it, one line each.
 *
 * Every question is Android's own or [AskActivity]'s. A host that keeps its own rules, as Selkie does for images it
 * doesn't trust, uses the parts ([FilePicker], [GuestPrint], [CameraGate] and the rest) and asks in its own way.
 */
class Portals(
    private val context: Context,
    /** The container's `/run` on this side. */
    private val run: File,
    /** PRoot's link2symlink directory, when the container has one. */
    private val l2s: File? = null,
    private val host: Host,
) {
    interface Host {
        /** Where the commands below say what went wrong. */
        val log: File
        /** Whether the host gives the container Android's location, once the person allows it. */
        val location: Boolean get() = false

        /** Writes one line to host-link. From any thread. */
        fun send(line: String)

        /** `droidc camera-in` at this size, or null for no camera. */
        fun cameraIn(width: Int, height: Int, fps: Int): Command? = null

        /** `droidc camera-in --screen` at this size, or null for no screen sharing. */
        fun screenIn(width: Int, height: Int): Command? = null

        /**
         * The screen is about to be shared, or ([on] false) no longer is. Android captures only for an app with a
         * foreground service of the media projection type: false when there is none to be had.
         */
        fun sharingScreen(on: Boolean): Boolean = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val files = Executors.newSingleThreadExecutor { Thread(it, "portal-files").apply { isDaemon = true } }
    private val gate = CameraGate()
    @Volatile private var camera: GuestCamera? = null
    /** Only used on the main thread, like [sharing]. */
    private var screen: GuestScreen? = null
    private var sharing = false

    /** Gives the container its camera. Nothing is seen or asked before an app opens it. */
    fun start() {
        val command = host.cameraIn(GuestCamera.WIDTH, GuestCamera.HEIGHT, GuestCamera.FPS) ?: return
        GuestCamera(context, command, host.log) { wanted ->
            synchronized(gate) { turn(gate.onWanted(wanted)) }
        }.also { camera = it; it.start() }
    }

    /** The app is gone: nothing is captured any more, and it is asked about again next time. */
    fun stop() {
        camera?.stop()
        camera = null
        main.post { stopScreen() }
        PortalAsks.forget(context.packageName)
        files.shutdown()
    }

    /** One line of host-link's. False when it is none of the portals'. */
    fun onLine(line: String): Boolean {
        val body = runCatching { Json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: return false
        when (runCatching { body["kind"]?.jsonPrimitive?.contentOrNull }.getOrNull()) {
            "file-chooser" -> FilePicker.parse(body)?.let { FilePicker.ask(context, run, it, l2s, host::send) }
            "file-saved" -> inBackground { FilePicker.saved(context.contentResolver, body) }
            "print" -> GuestPrint.parse(body)?.let { r ->
                inBackground { if (!GuestPrint.show(context, run, r, r.title)) Log.w(TAG, "could not print") }
            }
            "set-wallpaper" -> GuestWallpaper.parse(body)?.let { r -> inBackground { GuestWallpaper.apply(context, run, r) } }
            "open-uri" -> OpenUri.uriFrom(body)?.let { main.post { OpenUri.open(context, it) } }
            "access" -> PortalAsks.parseAccess(body)?.let(::access)
            "choose-app" -> PortalAsks.parseChooseApp(body)?.let { r ->
                ask(r) { reply -> host.send(r.answerLine((reply as? Reply.App)?.id)) }
            }
            "screen-share" -> when (ScreenShare.parse(body)) {
                true -> main.post { askScreen() }
                false -> main.post { stopScreen() }
                null -> {}
            }
            else -> return false
        }
        return true
    }

    /** Copies can be large. One at a time, in the order they came; dropped once the app is gone. */
    private fun inBackground(work: () -> Unit) {
        try { files.execute(work) } catch (_: RejectedExecutionException) { Log.i(TAG, "stopped already") }
    }

    private fun access(r: PortalAsks.Access) {
        when (r.what) {
            What.Camera ->
                if (camera == null) host.send(r.errorLine("no camera here"))
                else synchronized(gate) { turn(gate.onAsked { host.send(r.answerLine(it)) }) }
            What.Location ->
                if (!host.location) host.send(r.errorLine("no location here"))
                else permitted(r, What.Location)
            What.Wallpaper -> permitted(r, What.Wallpaper)
            null -> host.send(r.errorLine("not something there is a question for"))
        }
    }

    private fun permitted(r: PortalAsks.Access, what: What) = when {
        AskActivity.granted(context, what) -> host.send(r.answerLine(true))
        PortalAsks.isRefused(context.packageName, what) -> host.send(r.answerLine(false))
        else -> ask(r) { host.send(r.answerLine(it == Reply.Allow)) }
    }

    private fun ask(r: PortalAsks.Request, answer: (Reply) -> Unit) {
        if (!AskActivity.ask(context, r, answer)) host.send(r.errorLine("something else is being asked"))
    }

    /** Called with [gate] held. */
    private fun turn(action: CameraGate.Action) {
        when (action) {
            CameraGate.Action.Send -> camera?.send(true)
            CameraGate.Action.Stop -> camera?.send(false)
            CameraGate.Action.Ask -> {
                if (AskActivity.granted(context, What.Camera)) return turn(gate.answer(CameraChoice.WhileRunning))
                val asked = AskActivity.ask(context, PortalAsks.Access("camera", null, What.Camera)) { reply ->
                    synchronized(gate) {
                        turn(gate.answer(if (reply == Reply.Allow) CameraChoice.WhileRunning else CameraChoice.Deny))
                        // Nobody answered: the next app to open the camera asks again.
                        if (reply == Reply.Dismissed) gate.forget()
                    }
                }
                if (!asked) { gate.answer(CameraChoice.Deny); gate.forget() }
            }
            CameraGate.Action.Nothing -> {}
        }
    }

    private fun askScreen() {
        if (sharing || screen != null) return
        val metrics = context.resources.displayMetrics
        val (width, height) = ScreenShare.size(metrics.widthPixels, metrics.heightPixels)
        val command = host.screenIn(width, height) ?: return
        sharing = true
        ScreenShareActivity.ask(context) { grant ->
            // Stopped while the question was up.
            if (!sharing) return@ask
            val projection = grant?.takeIf { host.sharingScreen(true) }?.let {
                runCatching {
                    context.getSystemService(MediaProjectionManager::class.java).getMediaProjection(it.resultCode, it.data)
                }.getOrNull()
            }
            val s = projection?.let {
                GuestScreen(command, host.log, it, width, height, metrics.densityDpi) { main.post { stopScreen() } }
            }
            screen = s
            if (s?.start() != true) stopScreen()
        }
    }

    private fun stopScreen() {
        if (!sharing) return
        sharing = false
        screen?.stop()
        screen = null
        host.sharingScreen(false)
    }

    private companion object { const val TAG = "Portals" }
}
