package io.github.keplersj.selkie.platform

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import io.github.keplersj.selkie.MainActivity
import io.github.keplersj.selkie.R
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.service.RunRecord
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.service.decodeRunRecords
import java.io.File

/**
 * The home screen widgets' rules. They show state only: a container's own name and whether it runs.
 * Nothing a container draws or names beyond that appears on the home screen. Start and Stop open
 * Selkie, which starts the container or asks before stopping it, exactly as the Quick Settings tile does.
 */
object ContainerWidget {
    data class Row(val name: String, val state: String, val running: Boolean) {
        val action: String get() = if (running) "Stop" else "Start"
    }

    /** `Running · desktop and 2 terminals`, or `Stopped`. */
    fun state(r: RunRecord?): String = if (r == null) "Stopped" else "Running" + listOfNotNull(
        when {
            !r.desktop -> null
            r.appName != null -> "an app"
            else -> "desktop"
        },
        when (r.terminals) {
            0 -> null
            1 -> "1 terminal"
            else -> "${r.terminals} terminals"
        },
    ).joinToString(" and ").let { if (it.isEmpty()) "" else " · $it" }

    /** A row per installed container, in droidc's order, `default` first. */
    fun rows(containers: List<String>, running: List<RunRecord>): List<Row> = containers.map { name ->
        val r = running.firstOrNull { it.container == name }
        Row(name, state(r), r != null)
    }

    /** How many rows a widget [heightDp] tall shows: the title takes about 36dp, a row 60dp. */
    fun visibleRows(heightDp: Int): Int = ((heightDp - 36) / 60).coerceIn(1, 6)

    /** `2 more` under the rows that fit, or null when all do. */
    fun more(total: Int, shown: Int): String? = (total - shown).takeIf { it > 0 }?.let { "$it more" }

    /** The containers droidc has on disk, by its layout: no engine start for a look at the home screen. */
    fun installed(droidcRoot: File): List<String> {
        val named = File(droidcRoot, "containers").list().orEmpty()
            .filter { EngineEnv.isValidContainerName(it) && it != EngineEnv.DEFAULT_CONTAINER && ContainerTile.exists(droidcRoot, it) }
            .sorted()
        return (if (ContainerTile.exists(droidcRoot, EngineEnv.DEFAULT_CONTAINER)) listOf(EngineEnv.DEFAULT_CONTAINER) else emptyList()) + named
    }

    // ---------------- drawing ----------------

    private fun rowsNow(context: Context): List<Row> {
        val prefs = context.getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE)
        val installed = runCatching { installed(File(context.filesDir.canonicalFile, "droidc")) }.getOrDefault(emptyList())
        return rows(installed, decodeRunRecords(prefs.getString(SessionService.KEY_RUNNING, null)))
    }

    private fun open(context: Context, action: String, container: String?, request: Int): PendingIntent =
        PendingIntent.getActivity(context, request,
            Intent(context, MainActivity::class.java).setAction(action)
                .apply { if (container != null) putExtra(MainActivity.EXTRA_CONTAINER, container) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun toggle(context: Context, row: Row, slot: Int): PendingIntent =
        open(context, if (row.running) MainActivity.ACTION_TILE_STOP else MainActivity.ACTION_TILE_START, row.name, 100 + slot)

    internal fun list(context: Context, heightDp: Int): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_list)
        val all = rowsNow(context)
        views.removeAllViews(R.id.widget_rows)
        views.setOnClickPendingIntent(R.id.widget_title, open(context, Intent.ACTION_MAIN, null, 1))
        if (all.isEmpty()) {
            // No containers yet: the one thing there is to do.
            val row = RemoteViews(context.packageName, R.layout.widget_row)
            row.setTextViewText(R.id.widget_name, "New container")
            row.setTextViewText(R.id.widget_state, "Open Selkie to add one")
            row.setViewVisibility(R.id.widget_action, View.GONE)
            row.setOnClickPendingIntent(R.id.widget_row, open(context, Intent.ACTION_MAIN, null, 1))
            views.addView(R.id.widget_rows, row)
            views.setViewVisibility(R.id.widget_more, View.GONE)
            return views
        }
        val shown = all.take(visibleRows(heightDp))
        shown.forEachIndexed { i, r ->
            val row = RemoteViews(context.packageName, R.layout.widget_row)
            row.setTextViewText(R.id.widget_name, r.name)
            row.setTextViewText(R.id.widget_state, r.state)
            row.setTextViewText(R.id.widget_action_label, r.action)
            row.setContentDescription(R.id.widget_action, "${r.action} ${r.name}")
            row.setOnClickPendingIntent(R.id.widget_action, toggle(context, r, i))
            row.setOnClickPendingIntent(R.id.widget_row, open(context, MainActivity.ACTION_OPEN_CONTAINER, r.name, 200 + i))
            views.addView(R.id.widget_rows, row)
        }
        val more = more(all.size, shown.size)
        views.setViewVisibility(R.id.widget_more, if (more == null) View.GONE else View.VISIBLE)
        if (more != null) views.setTextViewText(R.id.widget_more, more)
        return views
    }

    internal fun single(context: Context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_single)
        val prefs = context.getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE)
        val name = ContainerTile.container(prefs.getString(ContainerTile.KEY_CONTAINER, null),
            prefs.getString(SessionService.KEY_CONTAINER, null))
        val row = rowsNow(context).firstOrNull { it.name == name }
        if (row == null) {
            views.setTextViewText(R.id.widget_name, "New container")
            views.setTextViewText(R.id.widget_state, "Open Selkie to add one")
            views.setOnClickPendingIntent(android.R.id.background, open(context, Intent.ACTION_MAIN, null, 1))
        } else {
            views.setTextViewText(R.id.widget_name, row.name)
            views.setTextViewText(R.id.widget_state, row.state)
            views.setContentDescription(android.R.id.background, "${row.name}, ${row.state}. ${row.action}")
            views.setOnClickPendingIntent(android.R.id.background, toggle(context, row, 50))
        }
        return views
    }

    /** Redraws every placed widget, after what runs or which containers exist changed. */
    fun refresh(context: Context) {
        runCatching {
            val manager = AppWidgetManager.getInstance(context) ?: return
            for (id in manager.getAppWidgetIds(ComponentName(context, ContainerListWidget::class.java)))
                manager.updateAppWidget(id, list(context, heightOf(manager.getAppWidgetOptions(id))))
            val singles = manager.getAppWidgetIds(ComponentName(context, ContainerSingleWidget::class.java))
            if (singles.isNotEmpty()) manager.updateAppWidget(singles, single(context))
        }
    }

    internal fun heightOf(options: Bundle?): Int =
        options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)?.takeIf { it > 0 } ?: 110
}

/** The list: every container, as many as fit. */
class ContainerListWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, ContainerWidget.list(context, ContainerWidget.heightOf(manager.getAppWidgetOptions(id))))
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) {
        manager.updateAppWidget(id, ContainerWidget.list(context, ContainerWidget.heightOf(options)))
    }
}

/** One container: the one the Quick Settings tile is for. */
class ContainerSingleWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, ContainerWidget.single(context))
    }
}
