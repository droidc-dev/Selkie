package io.github.keplersj.selkie.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import io.github.keplersj.selkie.platform.InsideDesktop
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import io.github.keplersj.selkie.platform.AppShortcuts
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.AppList
import io.github.keplersj.selkie.engine.AppOrigin
import io.github.keplersj.selkie.engine.HiddenApp
import io.github.keplersj.selkie.engine.unavailableDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// The container's Apps tab (canvas: Phone-Apps, Phone-AppSheet): its applications, read by `droidc apps`
// from their desktop entries. An app opens on its own, full screen in Selkie's compositor; one whose
// entry names desktops (OnlyShowIn) opens the whole desktop instead.

/** Freedesktop main categories, as the filter chips name them. */
private val CATEGORY_NAMES = linkedMapOf(
    "Utility" to "Utilities",
    "Development" to "Development",
    "Office" to "Office",
    "Graphics" to "Graphics",
    "Network" to "Internet",
    "AudioVideo" to "Media",
    "Game" to "Games",
    "Education" to "Education",
    "Science" to "Science",
    "System" to "System",
    "Settings" to "Settings",
)

/** The friendly name of [app]'s first main category, if it has one. */
fun mainCategory(app: AppEntry): String? = app.categories.firstNotNullOfOrNull { CATEGORY_NAMES[it] }

/** Filter chips after "All": the main categories the apps use, most used first, at most [max]. */
fun categoryFilters(apps: List<AppEntry>, max: Int = 4): List<String> =
    apps.mapNotNull(::mainCategory).groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(max).map { it.key }

/** How the Apps tab groups a container's apps: the image's first, then Flatpaks, then the user's own. */
enum class AppGroup(val title: String?) { Image(null), Flatpak("Flatpaks"), User("Installed by you") }

fun appGroup(app: AppEntry): AppGroup = when (app.origin) {
    AppOrigin.IMAGE -> AppGroup.Image
    AppOrigin.FLATPAK, AppOrigin.USER_FLATPAK -> AppGroup.Flatpak
    AppOrigin.USER -> AppGroup.User
}

/** What Open does for [app]: run it on its own, open the desktop it needs, or nothing (a terminal program). */
enum class AppOpen { Alone, Desktop, None }

fun appOpen(app: AppEntry): AppOpen = when {
    !app.available || app.terminal || app.argv.isEmpty() -> AppOpen.None
    app.needsDesktop -> AppOpen.Desktop
    else -> AppOpen.Alone
}

/** The line under an app's name. */
fun appSupporting(app: AppEntry): String = when {
    app.terminal -> "Runs in a terminal"
    app.needsDesktop -> "Needs the full desktop"
    app.origin == AppOrigin.USER -> "From " + app.path.replace(Regex("^/(var/)?home/[^/]+/"), "~/").substringBeforeLast('/')
    else -> app.comment ?: app.genericName ?: mainCategory(app) ?: app.id.removeSuffix(".desktop")
}

/** Whether [app], or one of its actions, has a home screen icon among [pinned]. */
fun isPinned(app: AppEntry, pinned: Set<String>): Boolean = pinned.any { it == app.id || it.startsWith(app.id + "#") }

/** Whether every word of [query] is in what [app] says of itself. */
fun matchesApp(app: AppEntry, query: String): Boolean {
    val text = listOfNotNull(app.name, app.genericName, app.comment, app.id).joinToString(" ").lowercase()
    return query.trim().lowercase().split(Regex("\\s+")).all { it in text }
}

/** The note under the list about entries left out; null when none are. */
fun hiddenNote(hidden: List<HiddenApp>): String? {
    if (hidden.isEmpty()) return null
    val reasons = hidden.map { it.reason }.toSet()
    val why = buildList {
        if ("no-display" in reasons || "hidden" in reasons) add("marked not for display")
        if ("not-installed" in reasons) add("program not installed")
        if ("invalid" in reasons) add("not an app Selkie can open")
    }
    val n = hidden.size
    val head = if (n == 1) "1 entry is hidden" else "$n entries are hidden"
    return if (why.isEmpty()) "$head." else "$head: " + when (why.size) {
        1 -> why[0]
        2 -> "${why[0]}, or ${why[1]}"
        else -> "${why[0]}, ${why[1]}, or ${why[2]}"
    } + "."
}

@Composable
internal fun AppsTab(
    container: String,
    apps: AppList?,
    error: String?,
    installed: Boolean,
    /** Opens an app (or its action); returns why it can't, or null. */
    onOpen: (AppEntry) -> String?,
    /** Opens an app inside the container's desktop; returns why it can't, or null. */
    onOpenInside: (AppEntry) -> String?,
    initialSheet: String? = null,
    /** The app ids with a home screen icon; previews give their own. */
    initialPinned: Set<String> = emptySet(),
    /** The image has a desktop session, so an app can open inside it. */
    hasDesktop: Boolean = false,
) {
    val ctx = LocalContext.current
    var pinned by remember(container) { mutableStateOf(initialPinned) }
    var inStep by remember { mutableStateOf(AppShortcuts.inStep(ctx)) }
    // Android's own dialog adds the icon, so what is pinned is read again on the way back from it.
    LifecycleResumeEffect(container, apps) {
        AppShortcuts.pinned(ctx, container).takeIf { it.isNotEmpty() || initialPinned.isEmpty() }?.let { pinned = it }
        onPauseOrDispose {}
    }
    var query by rememberSaveable { mutableStateOf("") }
    var onHome by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var showUnavailable by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf(initialSheet) }
    var message by remember { mutableStateOf<String?>(null) }
    val open: (AppEntry) -> Unit = { app ->
        message = when (appOpen(app)) {
            AppOpen.Desktop -> onOpenInside(app)
            else -> if (hasDesktop && InsideDesktop.chosen(ctx, container, app.id)) onOpenInside(app) else onOpen(app)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when {
            !installed -> MutedText("Install an image in this container to see its apps.")
            error != null -> SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                Text("Selkie couldn't read this container's apps", style = MaterialTheme.typography.titleMedium)
                MutedText(error)
            }
            apps == null -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
            else -> {
                MutedText("Read from the container's app entries. An app opens on its own, full screen; " +
                    "one made for a desktop opens inside it.")
                val available = apps.apps.filter { it.available }
                val unavailable = apps.apps.filterNot { it.available }
                val chips = categoryFilters(available)
                if (available.size >= SEARCH_FROM) OutlinedTextField(query, { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                    leadingIcon = { Icon(SelkieIcons.Search, contentDescription = null) },
                    trailingIcon = if (query.isEmpty()) null else ({
                        IconButton(onClick = { query = "" }) { Icon(SelkieIcons.Close, contentDescription = "Clear the search") }
                    }),
                    label = { Text("Search apps") })
                val anyHome = available.any { isPinned(it, pinned) }
                if (chips.isNotEmpty() || filter != null || anyHome) Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = filter == null && !onHome, onClick = { filter = null; onHome = false }, label = { Text("All") })
                    if (anyHome) FilterChip(selected = onHome, onClick = { onHome = !onHome }, label = { Text("On home screen") })
                    for (c in chips) FilterChip(selected = filter == c, onClick = { filter = if (filter == c) null else c },
                        label = { Text(c) })
                }
                message?.let { m ->
                    SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Tertiary) { Text(m) }
                }
                val shown = available.filter { (filter == null || mainCategory(it) == filter) &&
                    (!onHome || !anyHome || isPinned(it, pinned)) && matchesApp(it, query) }
                if (apps.apps.isEmpty()) MutedText("This container has no apps with desktop entries.")
                else if (available.isEmpty()) MutedText("This container has no apps that can start.")
                else if (shown.isEmpty()) MutedText(if (query.isNotBlank()) "No app matches \"$query\"." else "No apps in $filter.")
                for (g in AppGroup.entries) {
                    val inGroup = shown.filter { appGroup(it) == g }
                    if (inGroup.isEmpty()) continue
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        g.title?.let { SectionTitle(it) }
                        Group {
                            for (app in inGroup) AppRow(app, isPinned(app, pinned), onOpen = { open(app) }, onDetails = { sheet = app.id })
                        }
                    }
                }
                if (unavailable.isNotEmpty()) {
                    OutlinedButton(onClick = { showUnavailable = !showUnavailable }) {
                        Text(if (showUnavailable) "Hide apps that cannot start" else "Show apps that cannot start (${unavailable.size})")
                    }
                    if (showUnavailable) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Cannot start")
                        Group {
                            for (app in unavailable) GroupItem(
                                headline = app.name,
                                supporting = app.unavailableDescription(),
                                leading = { AppIconView(app) },
                            )
                        }
                    }
                }
                Group {
                    GroupItem("Keep home screen icons in step",
                        supporting = "Turn off an app's icon when the app is uninstalled or the container is removed. " +
                            "Android lets Selkie disable an icon, not delete it.",
                        checked = inStep, onCheckedChange = { AppShortcuts.setInStep(ctx, it); inStep = it })
                }
                hiddenNote(apps.hidden)?.let { MutedText(it) }
            }
        }
    }
    val sheetApp = apps?.apps?.firstOrNull { it.id == sheet && it.available }
    if (sheetApp != null) AppSheet(container, sheetApp, hasDesktop, onDismiss = { sheet = null },
        onOpen = { a -> sheet = null; open(a) })
}

@Composable
private fun AppRow(app: AppEntry, pinned: Boolean, onOpen: () -> Unit, onDetails: () -> Unit) {
    GroupItem(
        headline = app.name,
        supporting = appSupporting(app) + if (pinned) " · on home screen" else "",
        leading = { AppIconView(app) },
        trailing = {
            when (appOpen(app)) {
                AppOpen.Alone -> FilledTonalButton(onClick = onOpen) { Text("Open") }
                AppOpen.Desktop -> OutlinedButton(onClick = onOpen) { Text("Desktop") }
                AppOpen.None -> {}
            }
        },
        onClick = onDetails,
        onClickLabel = "Show options for ${app.name}",
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppSheet(container: String, app: AppEntry, hasDesktop: Boolean, onDismiss: () -> Unit, onOpen: (AppEntry) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val canPin = androidx.compose.runtime.remember { io.github.keplersj.selkie.platform.AppShortcuts.canPin(ctx) }
    var inside by androidx.compose.runtime.remember(app.id) { mutableStateOf(InsideDesktop.chosen(ctx, container, app.id)) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        AppSheetContent(container, app, onOpen, inside = inside,
            onInside = if (hasDesktop) ({ InsideDesktop.set(ctx, container, app.id, it); inside = it }) else null,
            onPin = if (canPin) ({ entry -> io.github.keplersj.selkie.platform.AppShortcuts.pin(ctx, container, entry) }) else null)
    }
}

@Composable
internal fun AppSheetContent(container: String, app: AppEntry, onOpen: (AppEntry) -> Unit,
                             /** Asks the launcher for a home screen icon; null where the launcher takes none. */
                             onPin: ((AppEntry) -> Unit)? = null,
                             /** Whether the app opens inside the desktop, and the choice; null where there is no desktop. */
                             inside: Boolean = false,
                             onInside: ((Boolean) -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            AppIconView(app, size = 56.dp)
            Column(Modifier.weight(1f)) {
                Text(app.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                MutedText("In $container · ${app.id.removeSuffix(".desktop")}")
            }
        }
        when (appOpen(app)) {
            AppOpen.Alone -> Button(onClick = { onOpen(app) }, Modifier.fillMaxWidth()) { Text("Open") }
            AppOpen.Desktop -> Button(onClick = { onOpen(app) }, Modifier.fillMaxWidth()) { Text("Open in the desktop") }
            AppOpen.None -> {}
        }
        if (onPin != null && app.available && appOpen(app) != AppOpen.None)
            OutlinedButton(onClick = { onPin(app) }, Modifier.fillMaxWidth()) { Text("Add to home screen") }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Opens as")
            Group {
                when (appOpen(app)) {
                    AppOpen.Alone -> {
                        val dot: (Boolean) -> (@Composable () -> Unit)? = { on ->
                            if (onInside == null) null else ({ RadioButton(selected = inside == on, onClick = null) })
                        }
                        GroupItem("Its own window", supporting = "Straight into the app, with its own entry in Recents. " +
                            "Back shows Selkie's controls.", leading = dot(false),
                            onClick = onInside?.let { set -> { set(false) } })
                        if (onInside != null) GroupItem("Inside the desktop",
                            supporting = "Selkie starts the desktop if it isn't running, and opens the app in it", leading = dot(true),
                            onClick = { onInside(true) })
                    }
                    AppOpen.Desktop -> GroupItem("Inside the desktop", supporting = "Its entry is for " +
                        app.onlyShowIn.joinToString(", ") + ", so Selkie starts the desktop and opens it there.")
                    AppOpen.None -> GroupItem("A terminal program", supporting = "Run it from a terminal in $container.")
                }
            }
        }
        val actions = app.actions.takeIf { appOpen(app) == AppOpen.Alone }.orEmpty()
        if (actions.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Actions from the app")
            Group {
                for (a in actions) {
                    val entry = app.copy(id = app.id + "#" + a.id, name = "${app.name}: ${a.name}", argv = a.argv, actions = emptyList())
                    GroupItem(a.name, trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (onPin != null) TextButton(onClick = { onPin(entry) }) { Text("Add icon") }
                            OutlinedButton(onClick = { onOpen(entry) }) { Text("Run") }
                        }
                    })
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Details")
            Group {
                if (app.exec.isNotBlank()) DetailItem("Command", app.exec, mono = true)
                DetailItem("Entry", app.path, mono = true)
                if (app.mimeTypes.isNotEmpty()) GroupItem("Android can send it files",
                    supporting = "Offered under Open with › Selkie, then you pick this app. Sharing with Android is set for " +
                        "the whole container, not per app.")
                if (app.mimeTypes.isNotEmpty()) DetailItem("Opens", app.mimeTypes.take(4).joinToString(", ") +
                    if (app.mimeTypes.size > 4) " and ${app.mimeTypes.size - 4} more" else "")
            }
        }
    }
}

// ---------------------------------------------------------------- icons

private val iconCache = LruCache<String, Bitmap>(64)

/** Draws [path] (PNG or SVG) at [px] pixels square; null if it can't be read. */
internal fun loadAppIcon(path: String, format: String?, px: Int): Bitmap? {
    val key = "$px:$path"
    iconCache.get(key)?.let { return it }
    val bmp = runCatching {
        when (format) {
            "png" -> BitmapFactory.decodeFile(path)?.let { Bitmap.createScaledBitmap(it, px, px, true) }
            "svg" -> File(path).inputStream().use { input ->
                val svg = com.caverock.androidsvg.SVG.getFromInputStream(input)
                // Without a viewBox nothing scales, and a 48 px icon is drawn in the corner. Breeze has many of those.
                if (svg.documentViewBox == null && svg.documentWidth > 0 && svg.documentHeight > 0) {
                    svg.setDocumentViewBox(0f, 0f, svg.documentWidth, svg.documentHeight)
                }
                svg.setDocumentWidth(px.toFloat())
                svg.setDocumentHeight(px.toFloat())
                Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { svg.renderToCanvas(Canvas(it)) }
            }
            else -> null
        }
    }.getOrNull()
    if (bmp != null) iconCache.put(key, bmp)
    return bmp
}

/** The app's own icon from the container's icon theme, or its initial in a mark. */
@Composable
fun AppIconView(app: AppEntry, size: Dp = 40.dp) {
    val icon = app.icon
    val px = with(LocalDensity.current) { size.roundToPx() }
    val image by produceState<ImageBitmap?>(null, icon?.hostPath, px) {
        val ic = icon ?: return@produceState
        val path = ic.hostPath ?: return@produceState
        value = withContext(Dispatchers.IO) { loadAppIcon(path, ic.format, px) }?.asImageBitmap()
    }
    val img = image
    if (img != null) Image(img, contentDescription = null, Modifier.size(size))
    else Mark(size = size, style = MarkStyle.Neutral) { Text(app.name.take(1).uppercase()) }
}
