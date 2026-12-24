package io.github.keplersj.selkie.service

import android.Manifest
import android.annotation.TargetApi
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import io.github.keplersj.selkie.MainActivity

@TargetApi(36)
internal class OperationNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val promotion = OperationPromotion()
    private var id: String? = null

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Container operations",
            NotificationManager.IMPORTANCE_LOW))
    }

    fun start(id: String) {
        this.id = id
        promotion.start(id)
    }

    fun dismiss(id: String?) = promotion.dismiss(id)

    fun clearInterrupted() {
        if (manager.activeNotifications.any {
                it.id == NotificationIds.OPERATION && it.tag == null &&
                    it.notification.flags and Notification.FLAG_ONGOING_EVENT != 0
            }) {
            manager.cancel(NotificationIds.OPERATION)
        }
    }

    fun update(op: Operation) {
        val id = id ?: return
        try {
            when (op) {
                is Operation.Running -> if (allowed()) manager.notify(NotificationIds.OPERATION,
                    running(op, id, promotion.canPromote(id, manager.canPostPromotedNotifications())))
                is Operation.Done, is Operation.Failed -> if (allowed()) manager.notify(NotificationIds.OPERATION,
                    finished(op))
                is Operation.Cancelled -> manager.cancel(NotificationIds.OPERATION)
                Operation.Idle -> Unit
            }
        } catch (_: SecurityException) {
            android.util.Log.w("Selkie", "Operation notification not shown")
        } finally {
            if (op is Operation.Done || op is Operation.Failed || op is Operation.Cancelled) {
                promotion.finish(id)
                this.id = null
            }
        }
    }

    fun cancelRunning() {
        if (id != null) {
            manager.cancel(NotificationIds.OPERATION)
            id?.let(promotion::finish)
            id = null
        }
    }

    private fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    private fun open(): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    internal fun running(op: Operation.Running, id: String, promote: Boolean): Notification {
        val position = OperationProgress.position(op.phase, op.current, op.total)
        val style = Notification.ProgressStyle()
            .setProgressSegments(segments(if (op.phase == Operation.WAITING) PAUSED else null))
            .setProgressPoints(OperationProgress.boundaries.map { Notification.ProgressStyle.Point(it) })
            .setProgressIndeterminate(position == null)
        if (position != null) style.setProgress(position)
        val dismiss = PendingIntent.getService(context, 0,
            Intent(context, SessionService::class.java).setAction(ACTION_DISMISSED)
                .setData(Uri.parse("selkie-operation://dismiss/$id")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("${op.kind.label} ${op.container}")
            .setContentText(op.message ?: op.phase)
            .setContentIntent(open())
            .setDeleteIntent(dismiss)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(style)
        if (position != null) builder.setShortCriticalText("${OperationProgress.percent(position)}%")
        if (promote) {
            builder.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            // Android 16.0 requires colorization; 16.1 uses the promotion request extra instead.
            if (Build.VERSION.SDK_INT_FULL < 3600001) builder.setColorized(true)
        }
        return builder.build()
    }

    internal fun finished(op: Operation): Notification {
        val (title, text) = when (op) {
            is Operation.Done -> "${op.kind.label} done" to op.summary
            is Operation.Failed -> "${op.kind.label} failed" to op.error.message
            else -> throw IllegalArgumentException("Operation has not finished")
        }
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(io.github.keplersj.selkie.R.drawable.ic_tile)
            .setContentTitle(title).setContentText(text).setContentIntent(open())
            .setAutoCancel(true).setTimeoutAfter(10 * 60 * 1000L)
            // The bar stays, full and in the colour of how it ended.
            .setStyle(Notification.ProgressStyle().apply {
                setProgressSegments(segments(if (op is Operation.Done) DONE else FAILED))
                setProgress(OperationProgress.segments.sum())
            })
            .build()
    }

    private fun segments(color: Int?) = OperationProgress.segments.map { length ->
        Notification.ProgressStyle.Segment(length).apply { if (color != null) setColor(color) }
    }

    companion object {
        const val ACTION_DISMISSED = "io.github.keplersj.selkie.OPERATION_DISMISSED"
        private const val CHANNEL = "operations"
        // Android adjusts these to the notification's own background.
        private const val DONE = 0xFF2E7D32.toInt()
        private const val PAUSED = 0xFFB26A00.toInt()
        private const val FAILED = 0xFFBA1A1A.toInt()
    }
}
