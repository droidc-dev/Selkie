package io.github.keplersj.selkie.platform

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.keplersj.selkie.link.AndroidNotifications

/**
 * Reads Android's notifications for the one container given them ([AndroidNotifications]). Android
 * runs this once the person allows Selkie on its "Notification access" page; nothing is kept unless
 * [wanted], and what is kept is only what is on the phone's own list now.
 */
class NotificationRelay : NotificationListenerService() {
    override fun onListenerConnected() { live = this; refresh() }
    override fun onListenerDisconnected() { if (live === this) live = null; publish(emptyList()) }
    override fun onNotificationPosted(sbn: StatusBarNotification?) = refresh()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = refresh()

    private fun refresh() {
        if (!wanted) return publish(emptyList())
        val all = runCatching { activeNotifications }.getOrNull().orEmpty()
        publish(all.filter { shown(it.packageName, packageName, it.isOngoing, it.notification.flags) }.map { sbn ->
            val extras = sbn.notification.extras
            AndroidNotifications.Note(
                app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }
                    .getOrDefault(sbn.packageName),
                title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                time = sbn.postTime)
        })
    }

    companion object {
        @Volatile private var live: NotificationRelay? = null
        /** What Android lists now, for the container given them; empty while nobody is. */
        @Volatile var notes: List<AndroidNotifications.Note> = emptyList()
            private set
        /** Called on any thread when [notes] changes. */
        @Volatile var onChange: (() -> Unit)? = null

        /** Whether any container is given them. Off, nothing is read from Android's list. */
        @Volatile var wanted: Boolean = false
            set(v) { if (field != v) { field = v; live?.refresh() ?: publish(emptyList()) } }

        private fun publish(next: List<AndroidNotifications.Note>) {
            if (next == notes) return
            notes = next
            onChange?.invoke()
        }

        /**
         * Whether a notification is one to pass on: not Selkie's own (a Linux app's notification would
         * come straight back), not a running service's, and not the summary line of a group.
         */
        fun shown(pkg: String, own: String, ongoing: Boolean, flags: Int): Boolean =
            pkg != own && !ongoing && flags and Notification.FLAG_GROUP_SUMMARY == 0

        /** Whether the person allowed Selkie on Android's "Notification access" page. */
        fun granted(context: Context): Boolean = runCatching {
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(context, NotificationRelay::class.java))
        }.getOrDefault(false)
    }
}
