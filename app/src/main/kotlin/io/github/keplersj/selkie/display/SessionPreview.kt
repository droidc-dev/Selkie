package io.github.keplersj.selkie.display

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import kotlinx.coroutines.flow.MutableStateFlow

/** The desktop as it last looked on screen, small and in memory only, for TV Home's way back into it. */
object SessionPreview {
    val last = MutableStateFlow<Bitmap?>(null)

    fun take(view: SurfaceView) {
        if (view.width <= 0 || view.height <= 0 || view.holder.surface?.isValid != true) return
        val to = Bitmap.createBitmap(480, (480L * view.height / view.width).toInt().coerceIn(1, 960), Bitmap.Config.ARGB_8888)
        runCatching { PixelCopy.request(view, to, { r -> if (r == PixelCopy.SUCCESS) last.value = to }, Handler(Looper.getMainLooper())) }
    }

    fun clear() { last.value = null }
}
