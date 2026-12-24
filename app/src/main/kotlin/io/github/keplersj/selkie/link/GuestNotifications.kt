package io.github.keplersj.selkie.link

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Html
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import io.github.keplersj.selkie.MainActivity
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.platform.GuestBranding
import io.github.keplersj.selkie.service.SessionService
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One button on a guest notification. [reply] buttons take typed text. */
data class GuestAction(val id: String, val label: String, val reply: Boolean = false)

/**
 * A notification from an app in the guest, as `droidc host-link` reports it in a `notify` line. The [key]
 * stays the same across updates of one notification.
 */
data class GuestNotification(
    val key: String,
    val title: String,
    val body: String = "",
    val appId: String? = null,
    val appName: String? = null,
    /** `low`, `normal`, `high` or `urgent`. */
    val priority: String = "normal",
    val category: String? = null,
    val actions: List<GuestAction> = emptyList(),
    val lockScreen: String? = null,
    val transient: Boolean = false,
    val bodyMarkup: Boolean = false,
    val job: Boolean = false,
    val progress: Int? = null,
) {
    /** What the notification shade shows as the sender: the app's own name, else the last part of its ID. */
    val source: String? get() = appName ?: appId?.substringAfterLast('.')

    companion object {
        private fun JsonObject.str(k: String): String? =
            (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** Null when the line has no key. */
        fun parse(o: JsonObject): GuestNotification? {
            val key = o.str("key")?.takeIf { it.isNotEmpty() } ?: return null
            val actions = (o["actions"] as? JsonArray).orEmpty().mapNotNull { a ->
                val b = a as? JsonObject ?: return@mapNotNull null
                GuestAction(
                    id = b.str("id") ?: return@mapNotNull null,
                    label = b.str("label") ?: return@mapNotNull null,
                    reply = (b["reply"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
            return GuestNotification(
                key = key,
                title = o.str("title").orEmpty(),
                body = o.str("body").orEmpty(),
                appId = o.str("app_id"),
                appName = o.str("app_name"),
                priority = o.str("priority") ?: "normal",
                category = o.str("category"),
                actions = actions,
                lockScreen = o.str("lock_screen"),
                transient = (o["transient"] as? JsonPrimitive)?.booleanOrNull == true,
                bodyMarkup = (o["body_markup"] as? JsonPrimitive)?.booleanOrNull == true,
                job = o["job"] is JsonObject || o["progress"] is JsonObject,
                progress = ((o["progress"] as? JsonObject)?.get("value") as? JsonPrimitive)
                    ?.intOrNull?.takeIf { it in 0..100 },
            )
        }

        fun visibility(lockScreen: String?, transient: Boolean): Int = when {
            transient || lockScreen == "hide" -> NotificationCompat.VISIBILITY_SECRET
            lockScreen == "show" -> NotificationCompat.VISIBILITY_PUBLIC
            else -> NotificationCompat.VISIBILITY_PRIVATE
        }

        /**
         * The Android-side key of a notification from [container]'s link: each container has its own
         * host-link, and two guests can use the same key. Length-prefixed, so any container name works.
         */
        fun scopedKey(container: String, key: String): String = "${container.length}:$container:$key"

        /** The container and the guest's own key back from [scopedKey]; null for anything else. */
        fun splitScopedKey(scoped: String): Pair<String, String>? {
            val colon = scoped.indexOf(':').takeIf { it > 0 } ?: return null
            val n = scoped.substring(0, colon).toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val start = colon + 1
            if (scoped.length < start + n + 1 || scoped[start + n] != ':') return null
            return scoped.substring(start, start + n) to scoped.substring(start + n + 1)
        }

        /** The host's tap on a button ([action]) or on the notification itself (null), with typed [text]. */
        fun actionLine(key: String, action: String?, text: String?): String = buildJsonObject {
            put("kind", "notification-action")
            put("key", key)
            action?.let { put("action", it) }
            text?.let { put("text", it) }
        }.toString()

        /** The user dismissed it on Android. */
        fun closedLine(key: String): String = buildJsonObject {
            put("kind", "notification-closed")
            put("key", key)
        }.toString()

        /** Android's category for a freedesktop one (`im.received`, `email.arrived`, …). */
        fun androidCategory(category: String?): String? = when (category?.substringBefore('.')) {
            "im" -> NotificationCompat.CATEGORY_MESSAGE
            "email" -> NotificationCompat.CATEGORY_EMAIL
            "alarm" -> NotificationCompat.CATEGORY_ALARM
            "call" -> NotificationCompat.CATEGORY_CALL
            "transfer" -> NotificationCompat.CATEGORY_PROGRESS
            "device", "network", "battery" -> NotificationCompat.CATEGORY_SYSTEM
            else -> null
        }

        /**
         * Whether a notification may take the screen as Android's own alarms and calls do: an alarm
         * or an incoming call, and only when the app marked it urgent.
         */
        fun fullScreen(category: String?, priority: String): Boolean =
            priority == "urgent" && (category?.substringBefore('.') == "alarm" || category == "call.incoming" || category == "x-gnome.call.incoming")

        /** Which of the three desktop channels a priority goes to. */
        fun channelFor(priority: String): String = when (priority) {
            "low" -> CHANNEL_LOW
            "high", "urgent" -> CHANNEL_URGENT
            else -> CHANNEL
        }

        const val CHANNEL = "guest"
        const val CHANNEL_URGENT = "guest_urgent"
        const val CHANNEL_LOW = "guest_low"
    }
}

/**
 * Shows the guest's notifications in Android's shade, from which Wear OS bridges them to a paired watch
 * (replies included). Taps, button presses and dismissals come back to [SessionService] as intents
 * ([ACTION_TAP], [ACTION_BUTTON], [ACTION_DISMISSED]) and go to the guest as host-link lines.
 */
class GuestNotifier(private val context: Context, private val isVisible: (String) -> Boolean = { false }) {
    private var channelsMade = false
    private val channels = GuestChannels(context.getSystemService(NotificationManager::class.java))
    private val handler = Handler(Looper.getMainLooper())
    private val drain: Runnable = Runnable { synchronized(this) { limiter.drain() } }
    private val limiter: GuestNotificationLimiter = GuestNotificationLimiter(
        now = SystemClock::elapsedRealtime,
        schedule = { delay ->
            handler.removeCallbacks(drain)
            if (delay != null) handler.postDelayed(drain, delay)
        },
        post = ::post,
        cancel = ::cancelAndroid,
        isPromoted = { key ->
            Build.VERSION.SDK_INT >= 36 &&
                context.getSystemService(NotificationManager::class.java).activeNotifications.any {
                    it.id == NOTIFICATION_ID && it.tag == key &&
                        it.notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0
                }
        },
    )

    init {
        // A previous process may have left notifications whose guest links no longer exist.
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { it.id == NOTIFICATION_ID || it.id == SUMMARY_ID }
            .forEach { nm.cancel(it.tag, it.id) }
    }

    private fun ensureChannels() {
        if (channelsMade) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannelGroup(NotificationChannelGroup(GROUP, "Desktop apps"))
        listOf(
            Triple(GuestNotification.CHANNEL, "Desktop notifications", NotificationManager.IMPORTANCE_DEFAULT),
            Triple(GuestNotification.CHANNEL_URGENT, "Urgent desktop notifications", NotificationManager.IMPORTANCE_HIGH),
            Triple(GuestNotification.CHANNEL_LOW, "Quiet desktop notifications", NotificationManager.IMPORTANCE_LOW),
        ).forEach { (id, name, importance) ->
            if (nm.getNotificationChannel(id) == null)
                nm.createNotificationChannel(NotificationChannel(id, name, importance).apply { group = GROUP })
        }
        channelsMade = true
    }

    private fun allowed(): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    private fun isSilent(n: GuestNotification): Boolean =
        n.priority == "low" || GuestNotification.splitScopedKey(n.key)?.first?.let(isVisible) == true

    private fun canFullScreen(): Boolean = android.os.Build.VERSION.SDK_INT < 34 ||
        context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true

    private fun serviceIntent(action: String, key: String, button: String? = null) =
        Intent(context, SessionService::class.java).setAction(action)
            .putExtra(EXTRA_KEY, key).apply { button?.let { putExtra(EXTRA_BUTTON, it) } }

    private fun requestCode(vararg parts: String) = parts.joinToString("\u0000").hashCode()

    @Synchronized
    fun show(n: GuestNotification) {
        if (!allowed()) return
        if (GuestNotification.splitScopedKey(n.key)?.first.isNullOrBlank()) return
        limiter.show(n)
    }

    private fun post(item: GuestNotificationLimiter.Item): Boolean {
        if (!allowed()) return false
        ensureChannels()
        if (item is GuestNotificationLimiter.Item.Summary) {
            val identity = item.app.identity
            val channel = channels.channel(item.app.container, identity.removePrefix("id:").takeIf { identity.startsWith("id:") },
                identity.removePrefix("name:").takeIf { identity.startsWith("name:") }, "normal", item.app.job)
            val branding = GuestBranding(item.app.container)
            val public = branding.notification(NotificationCompat.Builder(context, channel))
                .setContentTitle("Desktop app")
                .setContentText("New notifications")
            val b = branding.notification(NotificationCompat.Builder(context, channel))
                .setContentTitle("${item.count} more from ${item.app.name}")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public.build())
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setDeleteIntent(PendingIntent.getService(
                    context, requestCode("summary", summaryTag(item.id)),
                    serviceIntent(ACTION_SUMMARY_DISMISSED, summaryTag(item.id)).setData(
                        Uri.Builder().scheme("selkie").authority("notification-summary")
                            .appendPath(summaryTag(item.id)).build(),
                    ),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ))
            return try {
                NotificationManagerCompat.from(context).notify(summaryTag(item.id), SUMMARY_ID, b.build())
                true
            } catch (_: SecurityException) {
                android.util.Log.w(TAG, "desktop notification not shown")
                false
            }
        }
        val n = (item as GuestNotificationLimiter.Item.Guest).notification
        val tap = PendingIntent.getActivity(context, requestCode("tap", n.key),
            Intent(context, MainActivity::class.java).setAction(ACTION_TAP).putExtra(EXTRA_KEY, n.key).putExtra(EXTRA_APP, n.appId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val dismissed = PendingIntent.getService(context, requestCode("dismissed", n.key),
            serviceIntent(ACTION_DISMISSED, n.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val container = GuestNotification.splitScopedKey(n.key)?.first ?: return false
        val branding = GuestBranding(container)
        val channel = channels.channel(container, n.appId, n.appName, n.priority, n.job)
        val public = branding.notification(NotificationCompat.Builder(context, channel))
            .setContentTitle(n.source ?: "Desktop app")
            .setContentText(if (n.job) "Running" else "New notification")
            .setContentIntent(tap)
        if (n.job) public.setProgress(100, n.progress ?: 0, n.progress == null)
        val icon = channels.entry(container, n.appId, n.appName)?.icon
        val b = branding.notification(NotificationCompat.Builder(context, channel), n.source)
            .setContentTitle(n.title)
            .setContentIntent(tap)
            .setDeleteIntent(dismissed)
            .setVisibility(GuestNotification.visibility(n.lockScreen, n.transient))
            .setPublicVersion(public.build())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .extend(NotificationCompat.WearableExtender().setDismissalId(n.key))
        // The app's own icon beside its words; the small one stays Selkie's.
        icon?.hostPath?.let { io.github.keplersj.selkie.ui.loadAppIcon(it, icon.format, 192) }?.let { b.setLargeIcon(it) }
        if (n.job) b.setProgress(100, n.progress ?: 0, n.progress == null)
        if (n.priority == "low" || GuestNotification.splitScopedKey(n.key)?.first?.let(isVisible) == true) b.setSilent(true)
        if (n.body.isNotEmpty()) {
            val body = if (n.bodyMarkup) Html.fromHtml(n.body, Html.FROM_HTML_MODE_COMPACT).toString() else n.body
            b.setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
        }
        GuestNotification.androidCategory(n.category)?.let { b.setCategory(it) }
        // Lights the screen for an urgent alarm or incoming call, where Android lets Selkie (Special access).
        if (GuestNotification.fullScreen(n.category, n.priority) && !isSilent(n) && canFullScreen()) b.setFullScreenIntent(tap, true)
        b.setPriority(when (n.priority) {
            "low" -> NotificationCompat.PRIORITY_LOW
            "high", "urgent" -> NotificationCompat.PRIORITY_HIGH
            else -> NotificationCompat.PRIORITY_DEFAULT
        })
        for (a in n.actions.take(3)) {
            val code = requestCode("button", n.key, a.id)
            if (a.reply) {
                // RemoteInput fills the intent in, so this one must be mutable.
                val pi = PendingIntent.getService(context, code, serviceIntent(ACTION_BUTTON, n.key, a.id),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val input = RemoteInput.Builder(REPLY_TEXT).setLabel(a.label).build()
                b.addAction(NotificationCompat.Action.Builder(0, a.label, pi)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(true)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setShowsUserInterface(false)
                    .build())
            } else {
                val pi = PendingIntent.getService(context, code, serviceIntent(ACTION_BUTTON, n.key, a.id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                b.addAction(NotificationCompat.Action.Builder(0, a.label, pi).setShowsUserInterface(false).build())
            }
        }
        try {
            NotificationManagerCompat.from(context).notify(n.key, NOTIFICATION_ID, b.build())
            return true
        } catch (_: SecurityException) {
            android.util.Log.w(TAG, "desktop notification not shown")
            return false
        }
    }

    /** Takes one down without telling the guest (it asked, or the user already acted on it). */
    @Synchronized
    fun cancel(key: String) {
        limiter.remove(key)
    }

    /** A container's link went away or restarted: none of its notifications can be acted on any more. */
    @Synchronized
    fun cancelContainer(container: String) {
        limiter.removeContainer(container)
    }

    fun setApps(container: String, apps: List<AppEntry>, hiddenIds: List<String> = emptyList()) =
        channels.setApps(container, apps, hiddenIds)

    fun terminalChannel(container: String): String = channels.terminalChannel(container)

    @Synchronized
    fun removeContainer(container: String) {
        limiter.removeContainer(container)
        channels.removeContainer(container)
    }

    @Synchronized
    fun dismissSummary(container: String, identity: String) {
        limiter.dismissSummary(container, identity)
    }

    private fun cancelAndroid(id: GuestNotificationLimiter.Id) {
        val nm = NotificationManagerCompat.from(context)
        when (id) {
            is GuestNotificationLimiter.Id.Guest -> nm.cancel(id.key, NOTIFICATION_ID)
            is GuestNotificationLimiter.Id.Summary -> nm.cancel(summaryTag(id), SUMMARY_ID)
        }
    }

    companion object {
        const val ACTION_TAP = "io.github.keplersj.selkie.GUEST_NOTIFICATION_TAP"
        const val ACTION_BUTTON = "io.github.keplersj.selkie.GUEST_NOTIFICATION_BUTTON"
        const val ACTION_DISMISSED = "io.github.keplersj.selkie.GUEST_NOTIFICATION_DISMISSED"
        const val ACTION_SUMMARY_DISMISSED = "io.github.keplersj.selkie.GUEST_NOTIFICATION_SUMMARY_DISMISSED"
        const val EXTRA_KEY = "guest_notification_key"
        const val EXTRA_APP = "guest_notification_app"
        const val EXTRA_BUTTON = "guest_notification_button"
        const val REPLY_TEXT = "guest_notification_reply"
        private const val GROUP = "guest"
        /** Notifications are told apart by their tag (the key); the ID only keeps them off the service's. */
        private const val NOTIFICATION_ID = 0x5e1c
        private const val SUMMARY_ID = 0x5e1d
        private const val TAG = "SelkieNotify"

        private fun summaryTag(id: GuestNotificationLimiter.Id.Summary) =
            GuestNotification.scopedKey(id.container, id.identity)

        /** Typed reply text in a button's intent, if any. */
        fun replyText(intent: Intent): String? =
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_TEXT)?.toString()
    }
}
