package io.github.keplersj.selkie.ui

import android.app.usage.StorageStatsManager
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ComponentName
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import io.github.keplersj.selkie.R
import io.github.keplersj.selkie.platform.ContainerTile
import io.github.keplersj.selkie.platform.ContainerTileService
import io.github.keplersj.selkie.service.SessionService
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.keplersj.selkie.BuildConfig
import android.text.format.DateUtils
import io.github.keplersj.selkie.engine.EngineBlocker
import io.github.keplersj.selkie.engine.EngineStatus
import io.github.keplersj.selkie.engine.engineStatusFrom
import io.github.keplersj.selkie.platform.PhantomProcessCheck
import io.github.keplersj.selkie.storage.StorageAccess
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The phantom process row's two lines, from what [PhantomProcessCheck] found. */
internal fun phantomText(state: PhantomProcessCheck.State): Pair<String, String> = when (state) {
    PhantomProcessCheck.State.OK -> "Child process restrictions are off" to
        "Android won't kill container processes. Checked each time Selkie opens."
    PhantomProcessCheck.State.RESTRICTED -> "Child process restrictions are on" to
        "Android may kill container processes when too many run. Turn the restriction off in developer options."
    PhantomProcessCheck.State.UNVERIFIED -> "Child process restrictions unknown" to
        "Selkie couldn't read the setting on this device. Check it in developer options."
    PhantomProcessCheck.State.NOT_APPLICABLE -> "No child process setting" to
        "This Android version has no restriction to turn off."
}

/**
 * Settings: this device's state as it bears on Selkie, and what Selkie does about the desktop and logs.
 * Only what Selkie actually reads or does is listed; the design's planned rows wait for their features.
 */
@Composable
fun SettingsContent(
    rail: Boolean,
    phantom: PhantomProcessCheck.State,
    notificationsOn: Boolean,
    /** Bytes Selkie's app and data take, or null while it is read. */
    usedBytes: Long?,
    freeBytes: Long,
    suFound: Boolean,
    debugLogs: Boolean,
    version: String,
    onPhantomHelp: () -> Unit,
    onNotificationSettings: () -> Unit,
    onAbout: () -> Unit,
    onShape: () -> Unit = {},
    onTerminal: () -> Unit = {},
    /** The terminal's text size and how many extra keys it shows, in words. */
    terminalText: String = "14 sp · 12 extra keys",
    /** Opens where Selkie's storage goes. */
    onStorage: () -> Unit = {},
    /** Opens what Android's backup carries to a new phone; [toBringBack] containers wait to be created again. */
    onTransfer: () -> Unit = {},
    toBringBack: Int = 0,
    /** How far Linux apps are let into Android now, in a word or two; null hides the row. */
    integration: String? = null,
    onIntegrations: () -> Unit = {},
    /** The Quick Settings tile's container, or null where there is none to choose. */
    tileContainer: String? = null,
    onTile: () -> Unit = {},
    /** Opens what each container may use of this device (camera, microphone, location and the rest). */
    onPermissions: () -> Unit = {},
    /** Asks the launcher to add Selkie's widget; null where it can't be asked. */
    onWidget: (() -> Unit)? = null,
    /** Opens Android's own language setting for Selkie; null before Android 13, which has none. */
    onLanguage: (() -> Unit)? = null,
    onPublishers: () -> Unit = {},
    /** Makes this device a Bluetooth trackpad and keyboard; null where it can't be one. */
    onTrackpad: (() -> Unit)? = null,
    /** Whether Selkie has All files access, for containers' shared storage (#112). */
    filesAccess: Boolean = true,
    onFilesAccess: () -> Unit = {},
    liveUpdatesOff: Boolean = false,
    onLiveUpdatesSettings: () -> Unit = {},
    /** The engine's state, or null while it is read. */
    engine: EngineStatus? = null,
    engineTime: (Long) -> String = { it.toString() },
    /** Whether a root request must be confirmed with the screen lock; null where the phone has none. */
    rootConfirm: Boolean? = null,
    onRootConfirm: (Boolean) -> Unit = {},
    pauseDesktop: Boolean = false,
    onPauseDesktop: (Boolean) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).topInsetInside().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader("Settings", null, rail)

            SectionTitle("This device", Modifier.padding(top = 8.dp))
            Group {
                val (head, body) = phantomText(phantom)
                val ok = phantom == PhantomProcessCheck.State.OK || phantom == PhantomProcessCheck.State.NOT_APPLICABLE
                GroupItem(head, supporting = body,
                    leading = { Icon(if (ok) SelkieIcons.Check else SelkieIcons.Warn, contentDescription = null,
                        tint = if (ok) cs.primary else cs.error) },
                    trailing = {
                        if (phantom != PhantomProcessCheck.State.NOT_APPLICABLE)
                            TextButton(onClick = onPhantomHelp) { Text("How to") }
                    })
                GroupItem(if (notificationsOn) "Notifications allowed" else "Notifications off",
                    supporting = if (notificationsOn) "Shows progress and what is running"
                        else "Selkie can't show progress or what is running",
                    leading = { Icon(SelkieIcons.Bell, contentDescription = null) },
                    trailing = { TextButton(onClick = onNotificationSettings) { Text(if (notificationsOn) "Change" else "Turn on") } })
                if (liveUpdatesOff) {
                    GroupItem("Live Updates off", supporting = "Allow live progress for container operations",
                        leading = { Icon(SelkieIcons.Bell, contentDescription = null) },
                        trailing = { TextButton(onClick = onLiveUpdatesSettings) { Text("Turn on") } })
                }
                GroupItem(if (filesAccess) "Files access allowed" else "Files access off",
                    supporting = if (filesAccess) "Containers can open your shared storage"
                        else "Containers can't open your Download, Pictures and other folders",
                    leading = { Icon(if (filesAccess) SelkieIcons.Check else SelkieIcons.Warn, contentDescription = null,
                        tint = if (filesAccess) cs.primary else cs.error) },
                    trailing = { TextButton(onClick = onFilesAccess) { Text(if (filesAccess) "Change" else "Allow") } })
                GroupItem(usedBytes?.let { "${formatBytes(it)} used by Selkie" } ?: "Storage",
                    supporting = "${formatBytes(freeBytes)} free on this device",
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onStorage, onClickLabel = "See what uses it")
                GroupItem("Moving to a new phone",
                    supporting = when (toBringBack) {
                        0 -> "What Android's backup carries, and what it leaves"
                        1 -> "1 container to create again on this phone"
                        else -> "$toBringBack containers to create again on this phone"
                    },
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onTransfer)
                GroupItem(if (suFound) "Root available" else "Not rooted",
                    supporting = if (suFound) "Turn root mode on for a container in its Settings tab"
                        else "Root mode needs Magisk, KernelSU or APatch",
                    leading = { Icon(SelkieIcons.Root, contentDescription = null) })
                GroupItem("Pause the desktop when you leave",
                    supporting = "Experimental. The desktop is frozen while Selkie is off the screen, so Android has " +
                        "less reason to close it. Terminals keep running; music from a Linux app stops.",
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) },
                    trailing = { androidx.compose.material3.Switch(checked = pauseDesktop, onCheckedChange = onPauseDesktop) })
                if (rootConfirm != null) GroupItem("Confirm root with your screen lock",
                    supporting = "Fingerprint, face or PIN before a container's command runs as root",
                    leading = { Icon(SelkieIcons.Root, contentDescription = null) },
                    trailing = { androidx.compose.material3.Switch(checked = rootConfirm, onCheckedChange = onRootConfirm) })
            }

            SectionTitle("Android", Modifier.padding(top = 8.dp))
            Group {
                if (integration != null) GroupItem("Android integration",
                    supporting = "$integration · what Linux apps may do on Android",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onIntegrations)
                if (integration != null) GroupItem("What each container may use",
                    supporting = "Camera, microphone, location and the rest of this device",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onPermissions)
                GroupItem("Time zone, language and hostname",
                    supporting = "Containers follow this device. Nothing to set.",
                    leading = { Icon(SelkieIcons.Device, contentDescription = null) })
                if (tileContainer != null) GroupItem("Quick Settings tile",
                    supporting = "Starts or stops $tileContainer from Android's Quick Settings. Stopping asks first.",
                    leading = { Icon(SelkieIcons.Containers, contentDescription = null) },
                    trailing = { TextButton(onClick = onTile) { Text("Change") } })
                GroupItem("Home screen widget",
                    supporting = if (onWidget != null) "Container status, with start and stop"
                        else "Container status, with start and stop. Add it from your home screen's widget list.",
                    leading = { Icon(SelkieIcons.Containers, contentDescription = null) },
                    trailing = onWidget?.let { add -> { TextButton(onClick = add) { Text("Add") } } })
                if (onLanguage != null) GroupItem("Selkie's language",
                    supporting = "Set in Android's settings. Containers keep following the device.",
                    leading = { Icon(SelkieIcons.Info, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Open, contentDescription = null) },
                    onClick = onLanguage)
            }

            SectionTitle("Terminal", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Text size and extra keys", supporting = terminalText,
                    leading = { Icon(SelkieIcons.Keyboard, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onTerminal)
            }

            SectionTitle("Desktop", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("When the device changes shape", supporting = "Resize, or offer the session made for it",
                    leading = { Icon(SelkieIcons.Desktop, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onShape)
                GroupItem("Keyboard layout", supporting = "Apps follow your physical keyboard's layout. GNOME uses its own.",
                    leading = { Icon(SelkieIcons.Keyboard, contentDescription = null) })
                GroupItem("User services", supporting = "Uses the image's own systemd user services when it has them",
                    leading = { Icon(SelkieIcons.Desktop, contentDescription = null) })
            }

            if (engine != null) EngineSection(engine, engineTime)

            SectionTitle("Advanced", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Move or back up containers", supporting = "One file per container, kept outside Selkie",
                    leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onTransfer)
                GroupItem("Trusted publishers", supporting = "Who Selkie accepts signatures from",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onPublishers)
                if (onTrackpad != null) GroupItem("Use as a trackpad and keyboard",
                    supporting = "For Selkie on a TV, or any computer, over Bluetooth",
                    leading = { Icon(SelkieIcons.Keyboard, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) }, onClick = onTrackpad)
                GroupItem("Container logs in logcat",
                    supporting = if (debugLogs) "On in this debug build. Logs can include paths and user names."
                        else "Only debug builds send them",
                    leading = { Icon(SelkieIcons.Logs, contentDescription = null) })
                GroupItem("About Selkie", supporting = "$version · droidc, licences and this device",
                    leading = { Icon(SelkieIcons.Info, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = onAbout)
            }
        }
    }
}

/** `14 sp · 12 extra keys` */
internal fun terminalLine(size: Int, keys: Int): String = "$size sp · " + when (keys) {
    0 -> "no extra keys"
    1 -> "1 extra key"
    else -> "$keys extra keys"
}

/** [SettingsContent] for this device. */
@Composable
fun SettingsScreen(rail: Boolean, phantom: PhantomProcessCheck.State, suFound: Boolean,
                   onPhantomHelp: () -> Unit, onAbout: () -> Unit, onShape: () -> Unit = {},
                   onTerminal: () -> Unit = {},
                   onStorage: () -> Unit = {},
                   integration: String? = null,
                   onIntegrations: () -> Unit = {},
                   onTransfer: () -> Unit = {},
                   toBringBack: Int = 0,
                   onPermissions: () -> Unit = {},
                   onPublishers: () -> Unit = {},
                   onTrackpad: (() -> Unit)? = null,
                   /** The containers the Quick Settings tile can be for. */
                   containers: List<String> = emptyList(),
                   /** What uses the engine now ([io.github.keplersj.selkie.service.SessionService.engineBlockers]). */
                   engineBlockers: Set<EngineBlocker> = emptySet()) {
    val ctx = LocalContext.current
    var notificationsOn by remember { mutableStateOf(NotificationManagerCompat.from(ctx).areNotificationsEnabled()) }
    var liveUpdatesOff by remember {
        mutableStateOf(Build.VERSION.SDK_INT >= 36 &&
            !ctx.getSystemService(NotificationManager::class.java).canPostPromotedNotifications())
    }
    var filesAccess by remember { mutableStateOf(StorageAccess.granted(ctx)) }
    /** Counts resumes, so the engine's state is read again when the user comes back. */
    var resumed by remember { mutableIntStateOf(0) }
    val askFiles = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        filesAccess = StorageAccess.granted(ctx)
    }
    LifecycleResumeEffect(Unit) {
        notificationsOn = NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        liveUpdatesOff = Build.VERSION.SDK_INT >= 36 &&
            !ctx.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
        filesAccess = StorageAccess.granted(ctx)
        resumed++
        onPauseOrDispose {}
    }
    val engine by produceState<EngineStatus?>(null, engineBlockers, resumed) {
        value = withContext(Dispatchers.IO) { runCatching { engineStatusFrom(ctx, engineBlockers) }.getOrNull() }
    }
    val used by produceState<Long?>(null) { value = withContext(Dispatchers.IO) { usedBySelkie(ctx) } }
    val free by produceState(0L) {
        value = withContext(Dispatchers.IO) { runCatching { StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L) }
    }
    val prefs = remember { ctx.getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE) }
    var tileContainer by remember(containers) {
        mutableStateOf(ContainerTile.container(prefs.getString(ContainerTile.KEY_CONTAINER, null)?.takeIf { it in containers },
            containers.firstOrNull()))
    }
    var choosingTile by remember { mutableStateOf(false) }
    if (choosingTile) TileDialog(containers, tileContainer,
        canAdd = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        onChoose = { name ->
            tileContainer = name
            prefs.edit().putString(ContainerTile.KEY_CONTAINER, name).apply()
            ContainerTileService.refresh(ctx)
        },
        onAdd = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching {
                ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(ctx, ContainerTileService::class.java), ContainerTile.label(tileContainer),
                    android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor) { }
            }
            choosingTile = false
        },
        onDismiss = { choosingTile = false })
    val canConfirm = remember { io.github.keplersj.selkie.service.RootConfirm.available(ctx) }
    var rootConfirm by remember { mutableStateOf(io.github.keplersj.selkie.service.RootConfirm.enabled(prefs)) }
    var pauseDesktop by remember { mutableStateOf(io.github.keplersj.selkie.service.DesktopPause.enabled(prefs)) }
    SettingsContent(rail, phantom, notificationsOn, used, free, suFound, BuildConfig.DEBUG, BuildConfig.VERSION_NAME,
        rootConfirm = rootConfirm.takeIf { canConfirm },
        onRootConfirm = { io.github.keplersj.selkie.service.RootConfirm.set(prefs, it); rootConfirm = it },
        pauseDesktop = pauseDesktop,
        onPauseDesktop = { io.github.keplersj.selkie.service.DesktopPause.set(prefs, it); pauseDesktop = it },
        tileContainer = tileContainer.takeIf { containers.isNotEmpty() }, onTile = { choosingTile = true },
        integration = integration, onIntegrations = onIntegrations, onTransfer = onTransfer, toBringBack = toBringBack,
        onPermissions = onPermissions, onPublishers = onPublishers, onTrackpad = onTrackpad,
        onWidget = remember {
            val widgets = android.appwidget.AppWidgetManager.getInstance(ctx)
            if (!widgets.isRequestPinAppWidgetSupported) null else ({
                runCatching { widgets.requestPinAppWidget(ComponentName(ctx, io.github.keplersj.selkie.platform.ContainerListWidget::class.java), null, null) }
                Unit
            })
        },
        onLanguage = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) null else ({
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, android.net.Uri.fromParts("package", ctx.packageName, null)))
            }
            Unit
        }),
        onPhantomHelp = onPhantomHelp,
        onNotificationSettings = {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            }
        },
        onAbout = onAbout, onShape = onShape, onTerminal = onTerminal,
        terminalText = terminalLine(TerminalSettings.size(prefs), TerminalSettings.selectedKeys(prefs).size), onStorage = onStorage, filesAccess = filesAccess,
        liveUpdatesOff = liveUpdatesOff,
        engine = engine,
        engineTime = { DateUtils.formatDateTime(ctx, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH) },
        onLiveUpdatesSettings = {
            if (Build.VERSION.SDK_INT >= 36) runCatching {
                ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            }
        },
        onFilesAccess = { if (!StorageAccess.openSettings(ctx)) askFiles.launch(StorageAccess.LEGACY_PERMISSIONS) })
}

/**
 * Which container the Quick Settings tile is for. One tile, one container: Android allows an app's
 * tile one label, and the label is the container's name.
 */
@Composable
fun TileDialog(
    containers: List<String>,
    chosen: String,
    /** Whether this Android can be asked to add the tile (13 and later). */
    canAdd: Boolean,
    onChoose: (String) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quick Settings tile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("The tile shows one container and whether it is running. Tap it to start the container, " +
                    "or to stop it after Selkie asks. Touch and hold opens the container.",
                    style = MaterialTheme.typography.bodyMedium)
                for (name in containers) Row(
                    Modifier.fillMaxWidth().selectable(selected = name == chosen, role = Role.RadioButton, onClick = { onChoose(name) })
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = name == chosen, onClick = null)
                    Text(name, style = MaterialTheme.typography.bodyLarge)
                }
                if (!canAdd) Text("To add it, edit Quick Settings and drag the Selkie tile in.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            if (canAdd) TextButton(onClick = onAdd) { Text("Add to Quick Settings") }
            else TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = { if (canAdd) TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** App, data and cache bytes, as Android's storage settings count them; null if Android won't say. */
private fun usedBySelkie(ctx: Context): Long? = runCatching {
    val stats = ctx.getSystemService(StorageStatsManager::class.java)
        .queryStatsForUid(StorageManager.UUID_DEFAULT, Process.myUid())
    stats.appBytes + stats.dataBytes // dataBytes already counts the cache
}.getOrNull()
