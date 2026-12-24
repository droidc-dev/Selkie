package io.github.keplersj.selkie.files

import io.github.keplersj.selkie.engine.AppEntry
import java.io.File

/**
 * Opening one of Android's files with a Linux app (canvas: Phone-OpenWith): the file is copied into
 * the container's Downloads and the app is started with the copy. The copy does not go back: what the
 * app saves stays in the container.
 */
object OpenWith {
    /** The folder of the home the copy goes in. */
    const val FOLDER = "Downloads"

    /** Whether [app] says it opens [mime], by its desktop entry's MimeType list. */
    fun opens(app: AppEntry, mime: String?): Boolean =
        app.available && !app.needsDesktop && mime != null && app.mimeTypes.any { it.equals(mime, ignoreCase = true) }

    /** The apps of a container that open [mime], by name. */
    fun apps(all: List<AppEntry>, mime: String?): List<AppEntry> = all.filter { opens(it, mime) }.sortedBy { it.name.lowercase() }

    /**
     * The home folder as programs in the container see it, when [top] is one person's folder directly
     * under the container's `/home` ([homeDir] on disk). Null otherwise: Selkie then can't name the path.
     */
    fun guestHome(homeDir: File, top: File): String? =
        top.takeIf { it.parentFile == homeDir && HomeFiles.isShown(it.name) }?.let { "/home/${it.name}" }

    /** Where the copy [saved] is for the app: `/home/kepler/Downloads/notes.md`. */
    fun guestPath(guestHome: String, saved: File): String = "$guestHome/$FOLDER/${saved.name}"

    /** `text/markdown`, as a few words for the screen. */
    fun kind(mime: String?): String = when {
        mime == null || mime == "application/octet-stream" -> "this kind of file"
        else -> mime
    }
}
