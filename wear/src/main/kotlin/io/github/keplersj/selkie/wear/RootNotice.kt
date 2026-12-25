package io.github.keplersj.selkie.wear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.keplersj.selkie.watch.WatchRootRequest

/**
 * A root request that is waiting on the phone, as a notification while the watch app is closed. The
 * phone's own is an ongoing one, which Android doesn't pass to a watch. Opening it shows the request,
 * where it can be refused; allowing one stays on the phone.
 */
object RootNotice {
    private const val CHANNEL = "root"
    private const val ID = 20
    /** The app's own screen shows requests itself. */
    @Volatile var appOpen = false
    /** The requests already told of, so a change of something else doesn't tell of them again. */
    private var told = emptySet<Pair<String, Long>>()

    /** What to do about [requests]: tell of one, take the notice away, or null to leave things be. */
    internal fun decide(requests: List<WatchRootRequest>, told: Set<Pair<String, Long>>, appOpen: Boolean): Action? {
        val fresh = requests.firstOrNull { (it.container to it.id) !in told }
        return when {
            requests.isEmpty() || appOpen -> Action.Clear
            fresh != null -> Action.Tell(fresh, requests.size - 1)
            else -> null
        }
    }

    internal sealed interface Action {
        data object Clear : Action
        data class Tell(val request: WatchRootRequest, val more: Int) : Action
    }

    /** The app came up: its own screen has taken over from the notice. */
    fun opened(context: Context) {
        appOpen = true
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    @Synchronized
    fun update(context: Context, phone: PhoneState?) {
        val requests = phone?.rootRequests.orEmpty()
        val manager = context.getSystemService(NotificationManager::class.java)
        when (val a = decide(requests, told, appOpen)) {
            Action.Clear -> manager.cancel(ID)
            is Action.Tell -> if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
                android.os.Build.VERSION.SDK_INT < 33) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Root requests", NotificationManager.IMPORTANCE_HIGH))
                manager.notify(ID, notification(context, a, phone?.device ?: "your phone"))
            }
            null -> {}
        }
        told = requests.map { it.container to it.id }.toSet()
    }

    internal fun notification(context: Context, a: Action.Tell, device: String): Notification {
        val open = PendingIntent.getActivity(context, 1, Intent(context, WatchActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = a.request.command + (if (a.more > 0) " (and ${a.more} more)" else "") + "\nAllow it on $device, or open this to refuse."
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("${a.request.container} asks to run as root")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build()
    }
}
