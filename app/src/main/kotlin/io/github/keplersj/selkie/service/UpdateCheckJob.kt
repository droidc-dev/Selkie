package io.github.keplersj.selkie.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.keplersj.selkie.MainActivity
import io.github.keplersj.selkie.R
import io.github.keplersj.selkie.engine.ImageRegistry
import io.github.keplersj.selkie.ui.Arch
import kotlin.concurrent.thread

/**
 * Once a day, on a network that costs nothing, asks the registries of the installed images whether they have a
 * newer version, and says so in a notification. It downloads and installs nothing.
 */
class UpdateCheckJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        val prefs = getSharedPreferences(SessionService.PREFS, MODE_PRIVATE)
        thread(name = "update-check") {
            val news = check(prefs) { stopped }
            if (!stopped) {
                tell(this, prefs, news)
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { stopped = true; return true }

    companion object {
        private const val ID = 41
        private const val CHANNEL = "updates"

        fun enabled(prefs: SharedPreferences) = prefs.getBoolean(ImageNews.KEY_BACKGROUND, true)

        /** Keeps the daily check scheduled while it is on and there is a container to check. */
        fun schedule(ctx: Context, prefs: SharedPreferences) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (!enabled(prefs) || ImageNews.decodeInstalled(prefs.getString(ImageNews.KEY_INSTALLED, null)).isEmpty()) { js.cancel(ID); return }
            if (js.getPendingJob(ID) != null) return
            js.schedule(JobInfo.Builder(ID, ComponentName(ctx, UpdateCheckJob::class.java))
                .setPeriodic(ImageNews.INTERVAL_MS).setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setRequiresBatteryNotLow(true).build())
        }

        /** Asks about each installed image once and saves the answers. An image that couldn't be asked about keeps its old one. */
        fun check(prefs: SharedPreferences, registry: ImageRegistry = ImageRegistry(), stopped: () -> Boolean = { false }): Map<String, ImageNews> {
            val installed = ImageNews.decodeInstalled(prefs.getString(ImageNews.KEY_INSTALLED, null))
            val arch = ImageRegistry.platform(Arch.of(Build.SUPPORTED_ABIS.toList())) ?: return emptyMap()
            val refs = installed.map { it.second }.distinct()
            val news = ImageNews.decode(prefs.getString(ImageNews.KEY, null)).filterKeys { it in refs }.toMutableMap()
            for (ref in refs) {
                if (stopped()) return news
                runCatching { registry.lookUp(ref, arch, created = true) }
                    .onSuccess { news[ref] = ImageNews(it, System.currentTimeMillis()) }
                    .onFailure { android.util.Log.i("Selkie", "update check: ${it.message}") }
            }
            prefs.edit().putString(ImageNews.KEY, ImageNews.encode(news)).apply()
            return news
        }

        /**
         * Brings a notification that is still shown in step with what is installed now: fewer names after
         * an update, and gone once nothing is left to update.
         */
        fun retell(ctx: Context, prefs: SharedPreferences, news: Map<String, ImageNews>) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val shown = runCatching { nm.activeNotifications.firstOrNull { it.id == NotificationIds.IMAGE_UPDATES } }.getOrNull() ?: return
            val names = ImageNews.fresh(ImageNews.decodeInstalled(prefs.getString(ImageNews.KEY_INSTALLED, null)), news)
            if (names.isEmpty()) { nm.cancel(NotificationIds.IMAGE_UPDATES); return }
            val text = ImageNews.notice(names)
            if (shown.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString() == text) return
            nm.notify(NotificationIds.IMAGE_UPDATES, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("Update available").setContentText(text).setContentIntent(shown.notification.contentIntent)
                .setOnlyAlertOnce(true).setAutoCancel(true).build())
        }

        /** One notification for what wasn't told about before. */
        fun tell(ctx: Context, prefs: SharedPreferences, news: Map<String, ImageNews>) {
            val installed = ImageNews.decodeInstalled(prefs.getString(ImageNews.KEY_INSTALLED, null))
            val told = prefs.getStringSet(ImageNews.KEY_TOLD, null).orEmpty()
            val names = ImageNews.fresh(installed, news, told)
            if (names.isEmpty()) return
            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Image updates", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(NotificationIds.IMAGE_UPDATES, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("Update available").setContentText(ImageNews.notice(names)).setContentIntent(open).setAutoCancel(true).build())
            prefs.edit().putStringSet(ImageNews.KEY_TOLD, news.values.map { it.published.manifest }.toSet()).apply()
        }
    }
}
