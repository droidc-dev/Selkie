package io.github.keplersj.selkie.platform

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.keplersj.selkie.AppActivity
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.HiddenApp
import io.github.keplersj.selkie.ui.loadAppIcon

/**
 * Linux apps as Android launcher shortcuts (canvas: Phone-Launcher). A shortcut opens [AppActivity]
 * for one app of one container; each app gets its own task in Recents. Apps opened from Selkie also
 * become dynamic shortcuts, shown on a long press of Selkie's icon.
 */
object AppShortcuts {
    const val ACTION = "io.github.keplersj.selkie.action.OPEN_APP"
    const val EXTRA_CONTAINER = "container"
    const val EXTRA_APP = "app"
    const val EXTRA_NAME = "name"

    /** What a shortcut opens. */
    data class Target(val container: String, val app: String, val name: String)

    fun id(container: String, app: String) = "app:$container/$app"

    /** One document per app, so `documentLaunchMode="intoExisting"` gives each app its own task. */
    private fun uri(container: String, app: String): Uri =
        Uri.Builder().scheme("selkie-app").authority(container).appendPath(app).build()

    fun intent(context: Context, container: String, app: AppEntry): Intent =
        Intent(ACTION, uri(container, app.id), context, AppActivity::class.java)
            .putExtra(EXTRA_CONTAINER, container)
            .putExtra(EXTRA_APP, app.id)
            .putExtra(EXTRA_NAME, app.name)

    /** Whether two ids are one app's: notifications leave out the `.desktop` that entries end in. */
    fun sameApp(a: String, b: String): Boolean = a.removeSuffix(".desktop") == b.removeSuffix(".desktop")

    /** The app a shortcut's intent names, or null for any other intent. */
    fun target(intent: Intent?): Target? {
        if (intent?.action != ACTION) return null
        val container = intent.getStringExtra(EXTRA_CONTAINER) ?: return null
        val app = intent.getStringExtra(EXTRA_APP) ?: return null
        return Target(container, app, intent.getStringExtra(EXTRA_NAME) ?: app.removeSuffix(".desktop"))
    }

    /**
     * The entry a shortcut's app id names: an app, or one of an app's own actions as `app.desktop#action`
     * (the form the app sheet runs and pins).
     */
    fun resolve(apps: List<AppEntry>, id: String): AppEntry? {
        apps.firstOrNull { it.id == id }?.let { return it }
        val base = apps.firstOrNull { it.id == id.substringBeforeLast('#') } ?: return null
        val action = base.actions.firstOrNull { it.id == id.substringAfterLast('#') } ?: return null
        return base.copy(id = id, name = "${base.name}: ${action.name}", argv = action.argv, actions = emptyList())
    }

    /** Whether the launcher takes pinned shortcuts. */
    fun canPin(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }.getOrDefault(false)

    /** Asks the launcher to pin [app]; the system shows its own "Add to Home screen" dialog. */
    fun pin(context: Context, container: String, app: AppEntry): Boolean =
        app.available && runCatching { ShortcutManagerCompat.requestPinShortcut(context, info(context, container, app), null) }
            .getOrDefault(false)

    /** Adds [app] to the shortcuts on a long press of Selkie's icon, most recent first. */
    fun opened(context: Context, container: String, app: AppEntry) {
        if (!app.available) return
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, info(context, container, app)) }
    }

    /** Marks the shortcuts Android's share sheet offers as places to share to (res/xml/shortcuts.xml). */
    const val SHARE_CATEGORY = "io.github.keplersj.selkie.category.SHARE"
    private const val KEY_SHARED = "shared_to"

    /** [app] was shared to: from now on Android's share sheet offers it by name. */
    fun shared(context: Context, container: String, app: AppEntry) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY_SHARED, prefs.getStringSet(KEY_SHARED, emptySet()).orEmpty() + id(container, app.id)).apply()
        opened(context, container, app)
    }

    /** The container and app a share sheet shortcut's id names. */
    fun fromId(id: String?): Pair<String, String>? {
        val rest = id?.takeIf { it.startsWith("app:") }?.removePrefix("app:") ?: return null
        return (rest.substringBefore('/') to rest.substringAfter('/', "")).takeIf { it.first.isNotEmpty() && it.second.isNotEmpty() }
    }

    private const val PLACES = "place:"

    /** "Terminal in" and "Desktop in" [container], on a long press of Selkie's icon. */
    fun places(context: Context, container: String?, desktop: Boolean) {
        runCatching {
            val old = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith(PLACES) }
            if (container == null) { if (old.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, old); return }
            fun place(kind: String, label: String, action: String, rank: Int) = ShortcutInfoCompat.Builder(context, PLACES + kind)
                .setShortLabel("$label in $container").setLongLabel("$label in $container").setRank(rank)
                .setIcon(IconCompat.createWithResource(context, io.github.keplersj.selkie.R.drawable.ic_tile_shortcut))
                .setIntent(Intent(action, null, context, io.github.keplersj.selkie.MainActivity::class.java)
                    .putExtra(EXTRA_CONTAINER, container).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                .build()
            val want = listOfNotNull(place("terminal", "Terminal", io.github.keplersj.selkie.MainActivity.ACTION_TERMINAL, 0),
                if (desktop) place("desktop", "Desktop", io.github.keplersj.selkie.MainActivity.ACTION_DESKTOP, 1) else null)
            (old - want.map { it.id }.toSet()).takeIf { it.isNotEmpty() }?.let { ShortcutManagerCompat.removeDynamicShortcuts(context, it) }
            for (s in want) ShortcutManagerCompat.pushDynamicShortcut(context, s)
        }
    }

    /** Replaces shortcuts published by older versions, including pinned shortcuts of other containers. */
    @Synchronized
    fun migrateBranding(context: Context) {
        val prefs = context.getSharedPreferences("shortcut_branding", Context.MODE_PRIVATE)
        if (prefs.getBoolean("migrated", false)) return
        runCatching {
            val flags = ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_PINNED
            val shortcuts = ShortcutManagerCompat.getShortcuts(context, flags).mapNotNull { old ->
                val target = target(old.intent) ?: return@mapNotNull null
                if (old.id != id(target.container, target.app)) return@mapNotNull null
                info(context, target.container, AppEntry(id = target.app, name = target.name))
            }
            if (shortcuts.isEmpty() || ShortcutManagerCompat.updateShortcuts(context, shortcuts))
                prefs.edit().putBoolean("migrated", true).apply()
        }
    }

    @Synchronized
    fun removeUnavailable(context: Context, container: String, apps: List<AppEntry>) {
        val ids = apps.filterNot { it.available }.map { id(container, it.id) }
        if (ids.isNotEmpty()) runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, ids) }
    }

    /** Takes [container]'s apps off the long press of Selkie's icon: it isn't connected to Android any more. */
    fun removeContainer(context: Context, container: String) {
        runCatching {
            val ids = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith("app:$container/") }
            if (ids.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, ids)
        }
    }

    private const val PREFS = "shortcut_branding"
    private const val KEY_IN_STEP = "in_step"

    /** Whether an app's icon is greyed out when the app or its container goes. On unless turned off. */
    fun inStep(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_IN_STEP, true)
    fun setInStep(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_IN_STEP, on).apply()

    /** The app ids of [container] that have an icon on the home screen. */
    fun pinned(context: Context, container: String): Set<String> = runCatching {
        ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            .filter { it.isEnabled && it.id.startsWith("app:$container/") }
            .mapTo(HashSet()) { it.id.removePrefix("app:$container/") }
    }.getOrDefault(emptySet())

    /**
     * Greys out [container]'s home screen icons whose app isn't in [apps] any more, all of them when
     * [apps] is null because the container is gone, and turns back on the ones that came back.
     */
    fun keepInStep(context: Context, container: String, apps: List<AppEntry>?, hidden: List<HiddenApp> = emptyList()) {
        if (!inStep(context)) return
        val kept = hidden.filter { it.reason != "not-installed" }.mapTo(HashSet()) { it.id }
        val prefix = "app:$container/"
        runCatching {
            val pins = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .filter { it.id.startsWith(prefix) }
            val (here, gone) = pins.partition { p ->
                val app = p.id.removePrefix(prefix)
                apps != null && (resolve(apps, app) != null || app.substringBeforeLast('#') in kept || app in kept)
            }
            if (gone.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, gone.map { it.id },
                if (apps == null) "$container isn't on this device any more" else "This app isn't in $container any more")
            here.filterNot { it.isEnabled }.takeIf { it.isNotEmpty() }?.let { ShortcutManagerCompat.enableShortcuts(context, it) }
        }
    }

    /** Greys out a pinned shortcut whose app or container is gone (launchers can't remove pins). */
    fun disable(context: Context, target: Target, reason: String) {
        val id = id(target.container, target.app)
        runCatching {
            ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(id))
            ShortcutManagerCompat.disableShortcuts(context, listOf(id), reason)
        }
    }

    internal fun info(context: Context, container: String, app: AppEntry): ShortcutInfoCompat {
        val branding = GuestBranding(container)
        return ShortcutInfoCompat.Builder(context, id(container, app.id))
            .setShortLabel(branding.label(app.name))
            .setLongLabel(branding.label(app.name))
            .setIcon(icon(context, app, branding))
            .setIntent(intent(context, container, app))
            .apply {
                val shared = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_SHARED, emptySet()).orEmpty()
                if (id(container, app.id) in shared) setCategories(setOf(SHARE_CATEGORY)).setLongLived(true)
            }
            .build()
    }

    internal fun badgeBounds(size: Int): RectF {
        val center = size * 0.62f
        val radius = size * 0.12f
        return RectF(center - radius, center - radius, center + radius, center + radius)
    }

    /**
     * An adaptive icon: the app's icon from the container's theme in the middle of a light square
     * (the launcher masks it to its own shape), or the app's initial when the theme has none.
     */
    private fun icon(context: Context, app: AppEntry, branding: GuestBranding): IconCompat =
        IconCompat.createWithAdaptiveBitmap(bitmap(context, app, branding))

    /** The app in Recents: the middle of its adaptive icon, which Recents doesn't mask by itself. */
    fun recentsIcon(context: Context, container: String, app: AppEntry): Bitmap {
        val whole = bitmap(context, app, GuestBranding(container))
        val shown = whole.width * 2 / 3
        val out = Bitmap.createBitmap(shown, shown, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.clipPath(android.graphics.Path().apply {
            addCircle(shown / 2f, shown / 2f, shown / 2f, android.graphics.Path.Direction.CW) })
        val at = -(whole.width - shown) / 2f
        canvas.drawBitmap(whole, at, at, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun bitmap(context: Context, app: AppEntry, branding: GuestBranding): Bitmap {
        val density = context.resources.displayMetrics.density
        val size = (108 * density).toInt()
        val inner = (56 * density).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(0xF2, 0xF4, 0xF7))
        val path = app.icon?.hostPath
        val drawn = path?.let { loadAppIcon(it, app.icon?.format, inner) }
        if (drawn != null) {
            val at = (size - inner) / 2f
            canvas.drawBitmap(drawn, at, at, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(0x3A, 0x44, 0x52)
                textSize = 40 * density
                textAlign = Paint.Align.CENTER
                typeface = Typeface.DEFAULT_BOLD
            }
            val y = size / 2f - (paint.descent() + paint.ascent()) / 2
            canvas.drawText(app.name.take(1).uppercase(), size / 2f, y, paint)
        }
        val badge = badgeBounds(size)
        branding.badge(context, canvas, badge.centerX(), badge.centerY(), badge.width() / 2)
        return bmp
    }
}
