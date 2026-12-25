package io.github.keplersj.selkie.link

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * "Set as wallpaper" in a Linux app (canvas: Perm-Quiet, Wallpaper). droidc's Wallpaper portal copies
 * the image to `wallpaper/image` under the container's picks directory and sends a `set-wallpaper`
 * line; Selkie reads that one file without following links, checks it is an image, and sets it. Only
 * for a container connected to Android (the caller checks).
 */
object GuestWallpaper {
    private const val TAG = "SelkieWallpaper"
    /** droidc `wallpaper.rs`: the folder, the one name it writes, and the most it hands over. */
    const val DIR = "wallpaper"
    const val FILE = "image"
    const val MAX_BYTES = 32 shl 20

    data class Request(val name: String, val which: Int)

    /** The line's request, or null when it names anything but droidc's one file. */
    fun parse(body: JsonObject): Request? {
        val name = runCatching { body["name"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return null
        if (name != FILE) return null
        return Request(name, which(runCatching { body["on"]?.jsonPrimitive?.contentOrNull }.getOrNull()))
    }

    /** `WallpaperManager`'s flags for the portal's `set-on`; anything unknown is the home screen. */
    fun which(on: String?): Int = when (on) {
        "lockscreen" -> WallpaperManager.FLAG_LOCK
        "both" -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
        else -> WallpaperManager.FLAG_SYSTEM
    }

    /** Sets the image the guest staged under [run] (the container's `/run`). Not for the main thread. */
    fun apply(context: Context, run: File, r: Request): Boolean = try {
        val bytes = FilePicker.readStaged(run, DIR, r.name, MAX_BYTES) ?: error("no image to set")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "not an image Android can show" }
        val wm = WallpaperManager.getInstance(context)
        check(wm.isWallpaperSupported && wm.isSetWallpaperAllowed) { "this device doesn't let apps set the wallpaper" }
        bytes.inputStream().use { wm.setStream(it, null, true, r.which) }
        Log.i(TAG, "set the wallpaper from a Linux app")
        true
    } catch (e: Exception) {
        Log.w(TAG, "could not set the wallpaper: ${e.message}")
        false
    }
}
