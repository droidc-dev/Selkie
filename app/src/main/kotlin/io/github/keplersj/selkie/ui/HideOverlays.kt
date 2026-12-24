package io.github.keplersj.selkie.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * While this is on screen, other apps' floating windows are hidden (Android 12 and later), so nothing
 * can be drawn over a question about root or the camera to disguise what is being allowed.
 */
@Composable
fun HideOverlays() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        if (Build.VERSION.SDK_INT >= 31) runCatching { window?.setHideOverlayWindows(true) }
        onDispose { if (Build.VERSION.SDK_INT >= 31) runCatching { window?.setHideOverlayWindows(false) } }
    }
}
