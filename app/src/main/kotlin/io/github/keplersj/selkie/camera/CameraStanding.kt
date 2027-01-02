package io.github.keplersj.selkie.camera

import dev.droidc.portal.CameraChoice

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
