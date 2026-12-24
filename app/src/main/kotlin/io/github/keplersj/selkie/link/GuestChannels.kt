package io.github.keplersj.selkie.link

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import io.github.keplersj.selkie.engine.AppEntry

internal class GuestChannels(private val manager: NotificationManager) {
    private val apps = mutableMapOf<String, List<AppEntry>>()

    @Synchronized
    fun setApps(container: String, entries: List<AppEntry>, hiddenIds: List<String> = emptyList()) {
        apps[container] = entries
        val installed = (entries.map { it.id } + hiddenIds).map { it.removeSuffix(".desktop") }.toSet()
        val group = "guest/$container"
        try {
            manager.notificationChannels.filter { it.group == group }.forEach { channel ->
                val relative = channel.id.removePrefix("$group/")
                val id = relative.removeSuffix("/urgent")
                if (channel.id.startsWith("$group/") && usableId(id) && id !in installed) {
                    manager.deleteNotificationChannel(channel.id)
                }
            }
        } catch (_: RuntimeException) {
            // Channel management can be unavailable; app metadata is still useful for later posts.
        }
    }

    @Synchronized
    fun terminalChannel(container: String): String {
        if (container.isBlank()) return GuestNotification.channelFor("normal")
        val group = "guest/$container"
        val id = "$group/~terminal"
        return try {
            manager.createNotificationChannelGroup(NotificationChannelGroup(group, "Linux apps · $container"))
            create(id, "Terminal", NotificationManager.IMPORTANCE_DEFAULT, group)
            id
        } catch (_: RuntimeException) {
            GuestNotification.channelFor("normal")
        }
    }

    /** The installed app a notification names, by its ID, or by its name when only one app has it. */
    @Synchronized
    fun entry(container: String, appId: String?, appName: String?): AppEntry? {
        val entries = apps[container].orEmpty()
        val id = appId?.removeSuffix(".desktop")?.takeIf(::usableId)
        return if (id != null) entries.firstOrNull { it.id.removeSuffix(".desktop") == id }
        else entries.filter { it.name == appName && usableId(it.id.removeSuffix(".desktop")) }.singleOrNull()
    }

    @Synchronized
    fun channel(container: String, appId: String?, appName: String?, priority: String, job: Boolean = false): String {
        if (container.isBlank()) return GuestNotification.channelFor(priority)
        val group = "guest/$container"
        val id = appId?.removeSuffix(".desktop")?.takeIf(::usableId)
        val entry = entry(container, appId, appName)
        val resolvedId = id ?: entry?.id?.removeSuffix(".desktop")
        val base = when {
            job -> "$group/~jobs"
            resolvedId != null -> "$group/$resolvedId"
            else -> "$group/~other"
        }
        val name = entry?.name?.takeIf { it.isNotBlank() }
            ?: appName?.takeIf { resolvedId != null && it.isNotBlank() }
            ?: resolvedId ?: "Other Linux apps"
        try {
            manager.createNotificationChannelGroup(NotificationChannelGroup(group, "Linux apps · $container"))
            if (job) {
                create(base, "Running tasks · $container", NotificationManager.IMPORTANCE_LOW, group)
                return base
            }
            create(base, name, NotificationManager.IMPORTANCE_DEFAULT, group)
            create("$base/urgent", "$name · Urgent", NotificationManager.IMPORTANCE_HIGH, group)
            return if (priority == "high" || priority == "urgent") "$base/urgent" else base
        } catch (_: RuntimeException) {
            return GuestNotification.channelFor(priority)
        }
    }

    private fun create(id: String, name: String, importance: Int, group: String) {
        if (manager.getNotificationChannel(id) == null) {
            manager.createNotificationChannel(NotificationChannel(id, name, importance).apply { this.group = group })
        }
    }

    @Synchronized
    fun removeContainer(container: String) {
        apps.remove(container)
        manager.deleteNotificationChannelGroup("guest/$container")
    }

    private fun usableId(id: String): Boolean =
        id.isNotEmpty() && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" }
}
