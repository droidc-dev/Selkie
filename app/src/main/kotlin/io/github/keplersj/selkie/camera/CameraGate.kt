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

    fun onWanted(now: Boolean): Action {
        if (now == wanted) return Action.Nothing
        wanted = now
        if (!now) {
            if (choice == CameraChoice.Once) choice = null
            return Action.Stop
        }
        return when (choice) {
            null -> if (asking) Action.Nothing else { asking = true; Action.Ask }
            CameraChoice.Deny -> Action.Nothing
            else -> Action.Send
        }
    }

    fun answer(c: CameraChoice): Action {
        asking = false
        // "Only this time" for a program that already left is used up.
        choice = if (c == CameraChoice.Once && !wanted) null else c
        return if (wanted && c != CameraChoice.Deny) Action.Send else Action.Nothing
    }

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
