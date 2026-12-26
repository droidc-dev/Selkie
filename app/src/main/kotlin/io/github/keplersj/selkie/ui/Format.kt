package io.github.keplersj.selkie.ui

import android.os.StatFs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/** Free bytes in app storage, read once per composition. */
@Composable
fun freeBytes(): Long {
    val ctx = LocalContext.current
    return remember { runCatching { StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L) }
}

/**
 * Whether [need] bytes may not fit in [free]. False when either is unknown (zero or less), so a
 * device whose free space couldn't be read gets no warning rather than a wrong one.
 */
internal fun mayNotFit(need: Long?, free: Long): Boolean = need != null && need > 0 && free in 1 until need

/**
 * What installing an image of [downloadBytes] can take on disk: the download, which the engine keeps, and
 * the image unpacked. On a tablet a 1.5 GB download unpacked to between 4.4 and 4.9 GB, about three
 * times, so four times in all.
 */
internal fun installNeeds(downloadBytes: Long?): Long? = downloadBytes?.takeIf { it > 0 }?.let { it * 4 }

/**
 * What a new version of an image can take on disk: as much as the one in use, which stays so the
 * person can go back. Without that figure, what installing its download takes.
 */
internal fun updateNeeds(installedBytes: Long?, downloadBytes: Long?): Long? =
    installedBytes?.takeIf { it > 0 } ?: installNeeds(downloadBytes)

fun formatBytes(b: Long): String {
    if (b < 1024) return "$b B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = b.toDouble(); var i = -1
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return String.format(Locale.US, "%.1f %s", v, units[i])
}

object Images {
    const val BLUEFIN = "ghcr.io/projectbluefin/bluefin-lts:stable"
    const val CENTOS = "quay.io/centos-bootc/centos-bootc:stream10"
    fun isBluefin(ref: String?) = ref?.startsWith("ghcr.io/projectbluefin/bluefin-lts") == true
    /** Whether Selkie lists [ref] by name, so the picker has already said whether it's signed. */
    fun isKnown(ref: String?) = ref != null && ImageCatalog.listed.any { it.ref == ref }
}
