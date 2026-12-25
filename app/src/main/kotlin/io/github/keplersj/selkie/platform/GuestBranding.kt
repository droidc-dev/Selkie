package io.github.keplersj.selkie.platform

import android.app.ActivityManager
import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.keplersj.selkie.R

/** Host-owned attribution for Android surfaces representing a guest. */
internal class GuestBranding(private val container: String) {
    fun label(detail: String? = null): String {
        val safeDetail = detail?.filterNot {
            Character.isISOControl(it) || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' ||
                it == '\u061c' || it == '\u200e' || it == '\u200f' || it == '\u2028' || it == '\u2029'
        }
            ?.takeIf { it.isNotBlank() }
        return listOfNotNull(container, safeDetail).joinToString(" · ")
    }

    fun notification(builder: NotificationCompat.Builder, detail: String? = null): NotificationCompat.Builder =
        builder.setSmallIcon(R.drawable.ic_guest_notification).setSubText(label(detail))

    fun notification(builder: Notification.Builder, detail: String? = null): Notification.Builder =
        builder.setSmallIcon(R.drawable.ic_guest_notification).setSubText(label(detail))

    /** The same with the app's own icon, which only the older constructor takes. */
    @Suppress("DEPRECATION")
    fun taskDescription(name: String, icon: android.graphics.Bitmap): ActivityManager.TaskDescription =
        ActivityManager.TaskDescription(label(name), icon)

    fun taskDescription(name: String): ActivityManager.TaskDescription =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityManager.TaskDescription.Builder()
                .setLabel(label(name))
                .setIcon(R.mipmap.ic_launcher)
                .build()
        } else {
            // The Builder arrived in API 33; before that, only the (now deprecated) constructors can
            // set a task's label and icon.
            @Suppress("DEPRECATION")
            ActivityManager.TaskDescription(label(name), R.mipmap.ic_launcher)
        }

    /** Draw last, so an arbitrary guest image cannot cover the host badge. */
    fun badge(context: Context, canvas: Canvas, centerX: Float, centerY: Float, radius: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        canvas.drawCircle(centerX, centerY, radius, paint)
        paint.color = Color.rgb(0x0B, 0x39, 0x54)
        canvas.drawCircle(centerX, centerY, radius * 0.88f, paint)
        val icon = context.getDrawable(R.drawable.ic_launcher_fg) ?: return
        val extent = radius * 2.2f
        icon.setBounds((centerX - extent).toInt(), (centerY - extent).toInt(),
            (centerX + extent).toInt(), (centerY + extent).toInt())
        icon.draw(canvas)
    }

    fun artwork(context: Context, image: Bitmap): Bitmap {
        val result = image.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val radius = minOf(result.width, result.height) * 0.15f
        badge(context, canvas, result.width - radius, result.height - radius, radius)
        return result
    }
}
