package io.github.keplersj.selkie.camera

/** A person's answer to "may Linux use the camera?". */
enum class CameraChoice { WhileRunning, Once, Deny }

/**
 * Decides when the real camera is on. The guest says when a program is connected to its camera
 * (`droidc camera-in` prints `wanted 1` / `wanted 0`); the person says whether that is allowed. The
 * camera is on only while both hold. "Only this time" lasts until the program lets go of the camera;
 * the other two answers last until the desktop stops, when a new gate is made.
 */
class CameraGate {
    enum class Action { Nothing, Ask, Send, Stop }

    var wanted = false
        private set
    var choice: CameraChoice? = null
        private set
    /** Whether a question is on screen, so a second program doesn't raise a second one. */
    var asking = false
        private set
    /** How many questions there were, and which one's page did come up. */
    var questions = 0
        private set
    private var shown = 0
    /** The portal's questions, each from an app that hasn't opened the camera yet. */
    private val askedAhead = mutableListOf<(Boolean) -> Unit>()

    fun onWanted(now: Boolean): Action {
        if (now == wanted) return Action.Nothing
        wanted = now
        if (!now) {
            if (choice == CameraChoice.Once) choice = null
            return Action.Stop
        }
        return when (choice) {
            null -> if (asking) Action.Nothing else ask()
            CameraChoice.Deny -> Action.Nothing
            else -> Action.Send
        }
    }

    /**
     * An app asks through the Camera portal, before it opens the camera: the same question, with the same
     * answers. [answer] gets the person's, now or when they give it.
     */
    fun onAsked(answer: (Boolean) -> Unit): Action {
        choice?.let { answer(it != CameraChoice.Deny); return Action.Nothing }
        askedAhead += answer
        return if (asking) Action.Nothing else ask()
    }

    fun answer(c: CameraChoice): Action {
        asking = false
        val ahead = askedAhead.toList()
        askedAhead.clear()
        // "Only this time" for a program that already left is used up, and one for an app that asked ahead
        // holds until it has had the camera ([expireUnused]).
        choice = if (c == CameraChoice.Once && !wanted && ahead.isEmpty()) null else c
        ahead.forEach { it(c != CameraChoice.Deny) }
        return if (wanted && c != CameraChoice.Deny) Action.Send else Action.Nothing
    }

    private fun ask(): Action { asking = true; questions++; return Action.Ask }

    /** The page with the question is up. */
    fun onShown() { shown = questions }

    /** Android didn't let the page with [question] start: as if nobody answered. */
    fun abandonUnshown(question: Int) {
        if (asking && question == questions && shown != question) { answer(CameraChoice.Deny); forget() }
    }

    /** The app that was allowed this time never opened the camera: the next one is asked about again. */
    fun expireUnused() { if (choice == CameraChoice.Once && !wanted) choice = null }

    /** Drops the answer, so the next program to open the camera raises the question again. */
    fun forget() { choice = null }

    companion object {
        /** A line of `droidc camera-in`'s stdout, or null for anything else. */
        fun parse(line: String): Boolean? = when (line.trim()) {
            "wanted 1" -> true
            "wanted 0" -> false
            else -> null
        }
    }
}

/** [choice] for this run of the desktop, whether the camera is on now, and when it last was. */
data class CameraStanding(val choice: CameraChoice? = null, val on: Boolean = false, val lastUsed: Long? = null) {
    /** `Allowed while the desktop runs · last used 14 Jun`. [date] formats a time for the person. */
    fun text(date: (Long) -> String): String = listOf(when (choice) {
        CameraChoice.WhileRunning -> "Allowed while the desktop runs"
        CameraChoice.Once -> "Allowed once"
        CameraChoice.Deny -> "Not allowed until the desktop is closed"
        null -> "Asks when a program opens it"
    }, if (on) "on now" else lastUsed?.let { "last used ${date(it)}" } ?: "never used").joinToString(" · ")
}

/** Android's `YUV_420_888` planes packed as the planar I420 `droidc camera-in` reads. */
object I420 {
    fun bytes(width: Int, height: Int): Int = width * height + 2 * ((width + 1) / 2) * ((height + 1) / 2)

    /** One plane as Android hands it out: rows [rowStride] apart, samples [pixelStride] apart. */
    class Plane(val data: java.nio.ByteBuffer, val rowStride: Int, val pixelStride: Int)

    /** Packs the three planes into [out] (at least [bytes] long). False if a plane is too short. */
    fun pack(y: Plane, u: Plane, v: Plane, width: Int, height: Int, out: ByteArray): Boolean {
        if (out.size < bytes(width, height)) return false
        var at = 0
        for ((plane, w, h) in listOf(Triple(y, width, height), Triple(u, (width + 1) / 2, (height + 1) / 2),
            Triple(v, (width + 1) / 2, (height + 1) / 2))) {
            val d = plane.data
            val need = (h - 1) * plane.rowStride + (w - 1) * plane.pixelStride + 1
            if (plane.rowStride <= 0 || plane.pixelStride <= 0 || d.limit() < need) return false
            for (row in 0 until h) {
                val start = row * plane.rowStride
                if (plane.pixelStride == 1) {
                    d.position(start); d.get(out, at, w); at += w
                } else {
                    for (col in 0 until w) out[at++] = d.get(start + col * plane.pixelStride)
                }
            }
        }
        return true
    }
}
