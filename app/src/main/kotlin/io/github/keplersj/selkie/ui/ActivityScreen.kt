package io.github.keplersj.selkie.ui

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.RootRequest
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.service.SessionInfo

/** What the Activity screen lists: the desktop, if one starts or runs, and the open terminals. */
internal data class ActivityItems(
    /** The container whose desktop is starting or running, or null. */
    val desktop: String?,
    val desktopStarting: Boolean,
    /** The desktop's session name, where Selkie knows it (only for the selected container's). */
    val desktopName: String?,
    val terminals: List<SessionInfo>,
    /** The app shown on its own in place of the desktop, if that is what runs. */
    val app: String? = null,
    /** Guest commands waiting for root, which need the person before anything else here. */
    val rootRequests: List<RootRequest> = emptyList(),
) {
    val empty: Boolean get() = desktop == null && terminals.isEmpty() && rootRequests.isEmpty()
}

internal fun activityItems(state: ServiceState): ActivityItems {
    val live = state.desktop is DesktopState.Running || state.desktop is DesktopState.Starting
    val desktop = state.desktopContainer?.takeIf { live }
    return ActivityItems(
        desktop = desktop,
        desktopStarting = state.desktop is DesktopState.Starting,
        desktopName = state.graphical?.name?.takeIf { desktop != null && desktop == state.container },
        terminals = state.sessions.filter { it.running },
        app = state.desktopApp?.name?.takeIf { desktop != null },
        rootRequests = state.rootRequests,
    )
}

/** One container with something open: what, and so what Stop closes. */
internal data class ActiveContainer(val name: String, val desktop: Boolean, val app: String?, val terminals: Int) {
    val text: String get() = listOfNotNull(app ?: if (desktop) "Desktop" else null,
        if (terminals == 0) null else if (terminals == 1) "1 terminal" else "$terminals terminals").joinToString(", ")
}

internal fun activeContainers(items: ActivityItems): List<ActiveContainer> =
    (listOfNotNull(items.desktop) + items.terminals.map { it.container }).distinct().map { c ->
        ActiveContainer(c, items.desktop == c, items.app.takeIf { items.desktop == c }, items.terminals.count { it.container == c })
    }

/** `14:02`, or with the day where it isn't today. */
@Composable
private fun clock(at: Long): String = android.text.format.DateUtils.formatSameDayTime(
    at, System.currentTimeMillis(), java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).toString()

/** What Stop all closes, container by container, and what it leaves alone. */
internal fun stopAllText(active: List<ActiveContainer>, task: Boolean): String =
    active.joinToString("\n") { "${it.name}: ${it.text.replaceFirstChar { c -> if (it.app == null) c.lowercaseChar() else c }}" } +
        "\n\nAnything unsaved in them is lost. Containers and their files stay." +
        if (task) " The task that is running goes on." else ""

/** Activity: everything Selkie keeps alive, with a way back to each and a way to stop it. */
@Composable
fun ActivityScreen(
    state: ServiceState,
    rail: Boolean,
    /** Whether something in the desktop asks for the screen to stay on. */
    awake: io.github.keplersj.selkie.service.KeptAwake? = null,
    /** When the phone next rings for a Linux timer. */
    nextTimer: Long? = null,
    /** Opens the running desktop of this container. */
    onReturnToDesktop: (container: String) -> Unit,
    onStopDesktop: () -> Unit,
    /** Opens the terminal screen on this session's container. */
    onOpenTerminal: (SessionInfo) -> Unit,
    onStopAll: () -> Unit,
    onDismissDesktopError: () -> Unit,
    /** Shows a waiting root request again. */
    onOpenRootRequest: (RootRequest) -> Unit = {},
    onStopContainer: (String) -> Unit = {},
    onCloseTerminal: (SessionInfo) -> Unit = {},
    /** Opens the running operation's own screen. */
    onOpenTask: () -> Unit = {},
    onClearHistory: () -> Unit = {},
    /** Stops the running operation. */
    onCancelTask: () -> Unit = {},
    /** Opens the container a past task was about, or its log where the task failed. */
    onOpenHistory: (io.github.keplersj.selkie.service.HistoryEntry) -> Unit = {},
    /** How the running session looked a moment ago. */
    preview: androidx.compose.ui.graphics.ImageBitmap? = null,
    now: Long = android.os.SystemClock.elapsedRealtime(),
) {
    val items = activityItems(state)
    var stopping by remember { mutableStateOf<String?>(null) }
    var stoppingContainer by remember { mutableStateOf<ActiveContainer?>(null) }
    var closing by remember { mutableStateOf<SessionInfo?>(null) }
    var stoppingAll by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    val failed = state.desktop as? DesktopState.Failed
    val here: (String) -> Boolean = { c -> state.containers.any { it.name == c } }
    (state.operation as? Operation.Running)?.let {
        if (cancelling) CancelTaskDialog(it, onDismiss = { cancelling = false }, onConfirm = { cancelling = false; onCancelTask() })
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).topInsetInside().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader("Activity", "What is running now. It uses battery even when idle, and Android may close it while Selkie is in the background.", rail, action = {
                if (!items.empty) TextButton(onClick = { stoppingAll = true }) { Text("Stop all…") }
            })

            failed?.let {
                SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Error) {
                    Text("The desktop stopped", style = MaterialTheme.typography.titleMedium)
                    Text(it.message, Modifier.padding(top = 4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismissDesktopError) { Text("Dismiss") }
                    }
                }
            }

            if (items.empty && failed == null) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Outlined) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Mark(style = MarkStyle.Neutral) { Icon(SelkieIcons.Activity, contentDescription = null) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Nothing is running", style = MaterialTheme.typography.titleMedium)
                        MutedText("Terminals and desktops you open show here, so you can get back to them.")
                    }
                }
            }

            if (items.rootRequests.isNotEmpty()) {
                SectionTitle("Needs you")
                Group {
                    for (r in items.rootRequests) GroupItem(r.commandLine,
                        supporting = "${r.container} · waiting for a root prompt",
                        leading = { Icon(SelkieIcons.Root, contentDescription = null) },
                        trailing = { StatusChip("Needs you", tone = ChipTone.Bad) },
                        onClick = { onOpenRootRequest(r) },
                        onClickLabel = "Check it")
                }
            }

            items.desktop?.let { container ->
                SelkieCard(Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Mark { Icon(SelkieIcons.Desktop, contentDescription = null) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(items.app ?: listOfNotNull("Desktop", items.desktopName).joinToString(" · "),
                                style = MaterialTheme.typography.titleMedium)
                            MutedText("$container · ${if (items.desktopStarting) "starting" else tvRunningFor(state.desktopStartedAt, now)}")
                            if (awake != null) MutedText("${awake.container} has kept the screen on since ${clock(awake.since)}, as a video does.")
                        }
                    }
                    if (preview != null && !items.desktopStarting) androidx.compose.foundation.Image(preview,
                        contentDescription = "How it looked a moment ago",
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(max = 220.dp).clip(MaterialTheme.shapes.large)
                            .clickable(onClickLabel = "Return to it") { onReturnToDesktop(container) },
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = Alignment.TopCenter)
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        OutlinedButton(onClick = { stopping = container },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Icon(SelkieIcons.Stop, contentDescription = null, Modifier.size(18.dp))
                            Text("Stop…", Modifier.padding(start = 8.dp))
                        }
                        Button(onClick = { onReturnToDesktop(container) }, enabled = !items.desktopStarting) {
                            Text("Return")
                        }
                    }
                }
                MutedText("One desktop runs at a time. Stop this one to open another container's.",
                    Modifier.padding(horizontal = 4.dp))
            }

            val active = activeContainers(items)
            if (active.isNotEmpty()) {
                SectionTitle("Containers", Modifier.padding(top = 12.dp))
                Group {
                    for (c in active) GroupItem(c.name, supporting = c.text,
                        leading = { ContainerMark(c.name, size = 40.dp) },
                        trailing = { TextButton(onClick = { stoppingContainer = c },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.semantics { contentDescription = "Stop ${c.name}" }) { Text("Stop…") } })
                }
                if (nextTimer != null) Group {
                    GroupItem("Linux alarm at ${clock(nextTimer)}", supporting = "Android wakes the phone for it while its container runs",
                        leading = { Icon(SelkieIcons.Activity, contentDescription = null) })
                }
                MutedText("A container's background services stop with the last thing open in it.", Modifier.padding(horizontal = 4.dp))
            }

            if (items.terminals.isNotEmpty()) {
                SectionTitle("Terminals", Modifier.padding(top = 12.dp))
                Group {
                    for (t in items.terminals) GroupItem(t.title,
                        supporting = t.container,
                        leading = { Icon(SelkieIcons.Terminal, contentDescription = null) },
                        trailing = { IconButton(onClick = { closing = t }) { Icon(SelkieIcons.Close, contentDescription = "Close ${t.title}") } },
                        onClick = { onOpenTerminal(t) })
                }
            }

            val task = state.operation as? Operation.Running
            if (task != null || state.history.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Tasks", Modifier.weight(1f))
                    if (state.history.isNotEmpty()) TextButton(onClick = onClearHistory) { Text("Clear history") }
                }
                Group {
                    task?.let {
                        val total = it.total?.takeIf { t -> t > 0 }
                        GroupItem(runningTitle(it.kind, it.container, it.creating), supporting = taskText(it),
                            leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                            trailing = { TextButton(onClick = { cancelling = true }) { Text("Cancel…") } }, onClick = onOpenTask,
                            onClickLabel = "Show its progress")
                        val bar = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        when {
                            it.phase == Operation.WAITING -> {}
                            total != null -> androidx.compose.material3.LinearProgressIndicator(
                                progress = { (it.current.toFloat() / total).coerceIn(0f, 1f) }, modifier = bar)
                            else -> androidx.compose.material3.LinearProgressIndicator(bar)
                        }
                    }
                    for (h in state.history) GroupItem(h.title,
                        supporting = listOf(whenText(h.at), h.detail).filter { it.isNotEmpty() }.joinToString(" · "),
                        leading = { Icon(if (h.ok) SelkieIcons.Check else SelkieIcons.Warn, contentDescription = if (h.ok) null else "Didn't finish",
                            tint = if (h.ok) LocalContentColor.current else MaterialTheme.colorScheme.error) },
                        onClick = if (h.container != null && here(h.container)) ({ onOpenHistory(h) }) else null,
                        onClickLabel = if (h.ok) "Open the container" else "Show its log")
                }
            }
        }
    }

    stopping?.let { container ->
        StopDesktopDialog(container, app = items.app, onDismiss = { stopping = null }, onConfirm = { stopping = null; onStopDesktop() })
    }
    stoppingContainer?.let { c ->
        AlertDialog(
            onDismissRequest = { stoppingContainer = null },
            icon = { Icon(SelkieIcons.Stop, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Stop ${c.name}?") },
            text = { Text("Closes ${c.text.replaceFirstChar { it.lowercase() }} and its background services. Anything unsaved is lost. The container and its files stay.") },
            confirmButton = { TextButton(onClick = { stoppingContainer = null; onStopContainer(c.name) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { stoppingContainer = null }) { Text("Cancel") } },
        )
    }
    closing?.let { t ->
        AlertDialog(
            onDismissRequest = { closing = null },
            title = { Text("Close this terminal?") },
            text = { Text("${t.title} in ${t.container} stops, with whatever is running in it.") },
            confirmButton = { TextButton(onClick = { closing = null; onCloseTerminal(t) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Close") } },
            dismissButton = { TextButton(onClick = { closing = null }) { Text("Cancel") } },
        )
    }
    if (stoppingAll) {
        AlertDialog(
            onDismissRequest = { stoppingAll = false },
            icon = { Icon(SelkieIcons.Stop, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Stop everything?") },
            text = { Text(stopAllText(activeContainers(items), state.operation is Operation.Running)) },
            confirmButton = {
                TextButton(onClick = { stoppingAll = false; onStopAll() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Stop all") }
            },
            dismissButton = { TextButton(onClick = { stoppingAll = false }) { Text("Cancel") } },
        )
    }
}

/** `Downloading · 2.2 of 3.8 GB`, for the task's line. */
internal fun taskText(op: Operation.Running): String = when {
    op.phase == Operation.WAITING -> "Waiting for Wi-Fi"
    op.phase == "download" && (op.total ?: 0L) > 0 -> "Downloading · ${formatBytes(op.current)} of ${formatBytes(op.total ?: 0L)}"
    op.phase == "download" -> "Downloading"
    op.phase == "unpack" -> "Unpacking"
    else -> "Under way"
}
