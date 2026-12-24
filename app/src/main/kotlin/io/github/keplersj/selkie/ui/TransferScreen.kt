package io.github.keplersj.selkie.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.keplersj.selkie.engine.rootModeEnabled
import io.github.keplersj.selkie.transfer.saveBackup
import io.github.keplersj.selkie.transfer.ContainerBackup
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.engineEnvFrom
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.storage.ContainerUse
import io.github.keplersj.selkie.storage.StorageUsage
import io.github.keplersj.selkie.transfer.ContainerMemo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** `default 9.8 GB, work 6.1 GB. Android's backup holds 25 MB per app.` */
internal fun notCarriedText(use: List<ContainerUse>?): String = when {
    use == null -> "Measuring… Android's backup holds 25 MB per app."
    use.isEmpty() -> "Android's backup holds 25 MB per app, and a container is gigabytes."
    else -> use.joinToString(", ") { "${it.name} ${formatBytes(it.total)}" } + ". Android's backup holds 25 MB per app."
}

/** One container on the backup list: whether a backup can be made now, and why not. */
data class BackupRow(val name: String, val note: String, val enabled: Boolean)

/** Why a container can't be backed up or restored into right now, or null when it can. */
internal fun backupBlocked(running: Boolean): String? =
    if (running) "Running. Stop it first, so the files don't change while they are copied." else null

/** `Saved work's files`, with what was left out. */
internal fun backupResult(container: String, saved: ContainerBackup.Saved): String =
    (if (saved.files < 0) "Saved $container's files, as root" else "Saved ${saved.files} files from $container") + if (saved.skipped > 0) ". ${saved.skipped} couldn't be read and were left out." else ""

/** The choice to also restore `/var`, and what it risks: more when the container's image isn't the backup's. */
internal fun systemRestoreWarning(backupImage: String, installedImage: String?): String =
    "Also restore system changes (/var). " + if (installedImage == backupImage) "They replace what this container has there."
    else "This backup is from ${imageTitle(backupImage)}, not this container's image, so the container may stop working."

/** Selkie can't tell when this is about to happen, so the card always shows where there is something to lose. */
internal const val REPLACED_NOTE = "Moving to a differently signed build of Selkie means uninstalling this one, and " +
    "Android then deletes every container. Uninstalling Selkie does the same. Back them up first."

internal fun backupAllTitle(rows: List<BackupRow>): String = "Back up all ${rows.count { it.enabled }}"

/** Where they go, and which containers are left out and why they would be. */
internal fun backupAllNote(rows: List<BackupRow>): String {
    val out = rows.filter { !it.enabled }.map { it.name }
    return "One file each, in a folder you choose" + when (out.size) {
        0 -> ""
        1 -> ". Not ${out[0]}: it is running."
        else -> ". Not ${out.dropLast(1).joinToString(", ")} or ${out.last()}: they are running."
    }
}

/** What "Back up all" did: [done] by container, [failed] the ones that couldn't be written. */
internal fun backupAllResult(done: Map<String, ContainerBackup.Saved>, failed: List<String>): String {
    val files = done.values.sumOf { maxOf(0, it.files) }
    val counted = done.values.all { it.files >= 0 }
    val skipped = done.values.sumOf { it.skipped }
    return listOfNotNull(
        if (done.isEmpty()) null else "Saved ${done.size} ${if (done.size == 1) "backup" else "backups"}" +
            if (counted) ", $files files in all" else "",
        if (skipped > 0) "$skipped couldn't be read and were left out" else null,
        if (failed.isEmpty()) null else "Couldn't save ${failed.joinToString(", ")}",
    ).joinToString(". ").ifEmpty { "Nothing to back up" }
}

/** What Selkie asks when a backup file is shared to it. */
internal data class BackupAsk(val title: String, val body: String, val canRestore: Boolean)

internal fun backupArrived(container: String, image: String, here: Boolean, blocked: String?): BackupAsk = when {
    !here -> BackupAsk("$container isn't on this device",
        "This is a Selkie backup of $container, made from $image. Create $container in Selkie first, then share the " +
            "backup again. Restore from a backup file, in Selkie, does both at once. You can also keep it as a file in a container.", false)
    blocked != null -> BackupAsk("Can't restore into $container now", blocked, false)
    else -> BackupAsk("Restore $container's files?",
        "This is a Selkie backup of $container. Its files replace files with the same name in $container's home folder; " +
            "files that are only in the container stay. System changes in the backup are left out here: restore from " +
            "Selkie's Moving to a new phone screen to choose them.", true)
}

internal fun restoreResult(container: String, r: ContainerBackup.Restored): String =
    listOfNotNull(if (r.files < 0) "Restored the backup into $container, as root" else "Restored ${r.files} files into $container",
        if (r.refused > 0) "${r.refused} entries were refused" else null,
        if (r.leftOut > 0) "The backup's system changes were left out" else null).joinToString(". ") +
        if (r.refused > 0 || r.leftOut > 0) "." else ""

/**
 * What Android's backup takes to a new phone, what it leaves, and the containers it brought the names
 * of. [missing] are those not on this phone; [use] is what the installed ones take, or null while measured.
 */
@Composable
fun TransferContent(
    missing: List<ContainerMemo.Entry>,
    use: List<ContainerUse>?,
    onCreateAgain: (ContainerMemo.Entry) -> Unit,
    onForget: (ContainerMemo.Entry) -> Unit,
    onBack: () -> Unit,
    backups: List<BackupRow> = emptyList(),
    /** The backup or restore that is going on, or null. */
    copying: io.github.keplersj.selkie.transfer.Copying? = null,
    result: String? = null,
    onCancel: () -> Unit = {},
    onBackup: (String) -> Unit = {},
    onRestore: () -> Unit = {},
    /** Saves a backup of every container that can be backed up now, into a folder the person picks. */
    onBackupAll: () -> Unit = {},
    /** Whether backups made now also take the container's `/var`. */
    system: Boolean = false,
    onSystem: (Boolean) -> Unit = {},
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Moving to a new phone", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("Android's backup is small, so it carries the list of your containers but not what is in them.",
                Modifier.padding(horizontal = 4.dp))

            if (missing.isNotEmpty()) {
                SectionTitle("Not on this phone yet", Modifier.padding(top = 8.dp))
                Group {
                    for (m in missing) {
                        GroupItem(m.name, supporting = imageTitle(m.imageRef),
                            leading = { ContainerMark(m.name, size = 40.dp) },
                            trailing = { androidx.compose.material3.IconButton(onClick = { onForget(m) }) {
                                Icon(SelkieIcons.Close, contentDescription = "Forget ${m.name}") } })
                        GroupItem("Restore from a backup file", leading = { Icon(SelkieIcons.Rollback, contentDescription = null) },
                            onClick = onRestore.takeIf { copying == null })
                        GroupItem("Create ${m.name} again", leading = { Icon(SelkieIcons.Plus, contentDescription = null) },
                            onClick = { onCreateAgain(m) })
                    }
                }
                MutedText("Restore reads a backup file. Create again downloads the same image, checks its signature, and starts with an " +
                    "empty home folder.",
                    Modifier.padding(horizontal = 4.dp))
            }

            SectionTitle("Keep a container's files yourself", Modifier.padding(top = 8.dp))
            CopyStatus(copying, result, onCancel)
            Group {
                for (b in backups) GroupItem(b.name, supporting = b.note,
                    leading = { ContainerMark(b.name, size = 40.dp) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = { onBackup(b.name) }, onClickLabel = "Move or back up ${b.name}")
                if (backups.count { it.enabled } > 1) GroupItem(backupAllTitle(backups),
                    supporting = backupAllNote(backups),
                    leading = { Icon(SelkieIcons.Download, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (copying == null) onBackupAll else null)
                GroupItem("Restore from a backup file",
                    supporting = "Puts a backup's files into its container, making it first if it isn't here",
                    leading = { Icon(SelkieIcons.Rollback, contentDescription = null) },
                    trailing = { Icon(SelkieIcons.Chevron, contentDescription = null) },
                    onClick = if (copying == null) onRestore else null)
            }
            if (backups.isNotEmpty()) SelkieCard(Modifier.fillMaxWidth(), tone = CardTone.Low) {
                Text("Before Selkie is replaced", style = MaterialTheme.typography.titleMedium)
                MutedText(REPLACED_NOTE)
            }
            Group {
                GroupItem("Include system changes",
                    supporting = "Also saves /var: what was installed or changed outside the home folder. Bigger, and " +
                        "only safe to restore into the same image.",
                    trailing = { androidx.compose.material3.Switch(checked = system, onCheckedChange = onSystem, enabled = copying == null) })
            }
            MutedText("A backup is one file you keep outside Selkie: the container's home folder, and its name and image. " +
                "Not the image, which is downloaded and checked again" +
                (if (system) "." else ", and not changes to the system outside the home folder."),
                Modifier.padding(horizontal = 4.dp))

            SectionTitle("Comes with Android's backup", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("The list of containers", supporting = "Names, images, and the session chosen for each kind of device",
                    leading = { Icon(SelkieIcons.Check, contentDescription = null) })
            }

            SectionTitle("Does not come", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("What is inside each container", supporting = notCarriedText(use),
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) })
                GroupItem("Selkie's settings and what you allowed",
                    supporting = "Android integration, root mode, shared folders and Android's permissions are asked again on the new phone",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) })
            }
        }
    }
}

/** A backup written into Selkie's cache to be handed to Android's share sheet. */
internal object BackupShare {
    const val DIR = "backup-share"

    /** The share folder, emptied: one backup is kept there at a time. */
    fun freshDir(cache: java.io.File): java.io.File {
        val dir = java.io.File(cache, DIR)
        dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        dir.mkdirs()
        return dir
    }

    fun intent(ctx: android.content.Context, file: java.io.File): android.content.Intent {
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".backups", file)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/x-tar")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(file.name, uri)
        return android.content.Intent.createChooser(send, "Send ${file.name}")
    }
}

/** `1.2 GB of about 6.2 GB` */
internal fun copyingText(c: io.github.keplersj.selkie.transfer.Copying): String =
    formatBytes(c.done) + (c.total?.let { " of about ${formatBytes(it)}" } ?: " so far")

/** What a backup will take, against what is free here. [files] is the home folder and /var together. */
internal fun needsText(files: Long?, system: Boolean, free: Long): String = when {
    files == null -> "Its size isn't known until it is made. ${formatBytes(free)} free on this device"
    system -> "Needs about ${formatBytes(files)}. ${formatBytes(free)} free on this device"
    else -> "Needs up to ${formatBytes(files)}. ${formatBytes(free)} free on this device"
}

/** Who had signed the image a backup was made from, in the restore question. */
internal fun signedThen(note: ContainerBackup.Note): String? =
    signer(note.signer)?.let { "Its image was signed by $it when the backup was made. Selkie checks it again when it downloads." }

/** Above New container while a backup waits for the container to exist. */
@Composable
fun RestoreNextNote(r: io.github.keplersj.selkie.transfer.PendingRestore, onForget: () -> Unit) {
    SelkieCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), tone = CardTone.Low) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("The backup of ${r.note.container} goes into this container once its image is installed.", Modifier.weight(1f))
            TextButton(onClick = onForget) { Text("Leave it out") }
        }
    }
}

/** A backup or restore that is going on, or what the last one came to. */
@Composable
private fun CopyStatus(copying: io.github.keplersj.selkie.transfer.Copying?, result: String?, onCancel: () -> Unit) {
    if (copying != null) SelkieCard(Modifier.fillMaxWidth()) {
        Text(copying.text, style = MaterialTheme.typography.titleMedium)
        MutedText(copyingText(copying))
        val m = Modifier.fillMaxWidth().padding(top = 12.dp)
        val p = copying.percent
        if (p != null) androidx.compose.material3.LinearProgressIndicator(progress = { p / 100f }, modifier = m)
        else androidx.compose.material3.LinearProgressIndicator(modifier = m)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onClick = onCancel) { Text("Cancel") } }
    } else if (result != null) SelkieCard(Modifier.fillMaxWidth()) { Text(result) }
}

/** Where a backup goes. */
enum class BackupTo { Folder, Device }

/** One container's backup: what goes in it, where to, and what it needs (canvas: Phone-Export). */
@Composable
fun ExportContent(
    name: String,
    /** The size of its home folder and /var; null while measured or in root mode. */
    files: Long?,
    free: Long,
    running: Boolean,
    system: Boolean,
    onSystem: (Boolean) -> Unit,
    onSave: (BackupTo) -> Unit,
    onBack: () -> Unit,
    copying: io.github.keplersj.selkie.transfer.Copying? = null,
    result: String? = null,
    onCancel: () -> Unit = {},
) {
    var to by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(BackupTo.Folder) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Move or back up $name", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Done") }
            }
            MutedText("A backup is one file you keep outside Selkie. Use it to move $name to another device, or to keep it " +
                "when Selkie itself has to be reinstalled.", Modifier.padding(horizontal = 4.dp))
            CopyStatus(copying, result, onCancel)

            SectionTitle("What goes in the file", Modifier.padding(top = 8.dp))
            Group {
                GroupItem("Your files", supporting = "The home folder, with your apps' settings",
                    leading = { Icon(SelkieIcons.Check, contentDescription = null) })
                GroupItem("System changes",
                    supporting = "Also /var: what was installed or changed outside the home folder. Only safe to restore into the same image",
                    leading = { Icon(SelkieIcons.Storage, contentDescription = null) },
                    trailing = { androidx.compose.material3.Switch(checked = system, onCheckedChange = onSystem, enabled = copying == null,
                        modifier = Modifier.semantics { contentDescription = "Include system changes" }) })
                GroupItem("The image's name and who signed it",
                    supporting = "Not the image itself. It is downloaded again and checked on restore",
                    leading = { Icon(SelkieIcons.Shield, contentDescription = null) })
                GroupItem("The session chosen for each kind of device",
                    supporting = "Android access and root answers aren't included. The new device asks again",
                    leading = { Icon(SelkieIcons.Desktop, contentDescription = null) })
            }

            SectionTitle("Save to", Modifier.padding(top = 8.dp))
            Group {
                @Composable
                fun Choice(value: BackupTo, title: String, body: String) = GroupItem(title, supporting = body,
                    modifier = Modifier.semantics { selected = to == value; role = androidx.compose.ui.semantics.Role.RadioButton },
                    leading = { androidx.compose.material3.RadioButton(selected = to == value, onClick = null) },
                    onClick = { to = value })
                Choice(BackupTo.Folder, "A folder you choose", "Android's file picker: internal storage, an SD card, a USB drive or a cloud folder")
                Choice(BackupTo.Device, "Another device", "Android's share sheet, such as Quick Share. Choosing Selkie there offers to restore it")
            }
            val full = to == BackupTo.Device && files != null && files > free
            MutedText(needsText(files, system, free) + if (to == BackupTo.Device)
                ". Selkie makes the file in its own space first, and removes it the next time you send one." else ".",
                Modifier.padding(horizontal = 4.dp))
            if (full) Text("There isn't enough room here to make the file first. Save it to a folder elsewhere.",
                Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.error)
            if (running) MutedText("$name is stopped while the backup is made, so its files don't change under it. Selkie asks first.",
                Modifier.padding(horizontal = 4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                androidx.compose.material3.Button(onClick = { onSave(to) }, enabled = copying == null && !full) { Text("Save a backup") }
            }
        }
    }
}

/** [only] shows one container's backup, and Done leaves; without it the list, from which each one's opens. */
@Composable
fun TransferScreen(service: SessionService, onCreateAgain: (ContainerMemo.Entry) -> Unit, onBack: () -> Unit, only: String? = null) {
    val ctx = LocalContext.current
    val state by service.state.collectAsState()
    val root = remember { engineEnvFrom(ctx, dns = emptyList()).droidcRoot }
    var one by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(only) }
    /** What this screen has to say that isn't about a copy, such as a file that isn't a backup. */
    var said by remember { mutableStateOf<String?>(null) }
    var saving by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    /** Asked to stop the container before its backup goes there. */
    var stopFor by remember { mutableStateOf<BackupTo?>(null) }
    var stopping by remember { mutableStateOf<BackupTo?>(null) }
    var system by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    /** Asked for at restore, for a backup that holds the system's changes. Off each time. */
    var restoreSystem by remember { mutableStateOf(false) }
    /** A backup that was chosen and read, waiting for the person's answer. */
    var chosen by remember { mutableStateOf<Pair<Uri, ContainerBackup.Note>?>(null) }
    val scope = rememberCoroutineScope()
    val copying = state.copying
    val use by produceState<List<ContainerUse>?>(null, copying == null) {
        value = withContext(Dispatchers.IO) { StorageUsage.measure(root, null).containers }
    }
    val free by produceState(0L, copying == null) {
        value = withContext(Dispatchers.IO) { runCatching { android.os.StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L) }
    }
    val installed = summaries(state)
    fun running(name: String) = installed.firstOrNull { it.name == name }?.running == true || state.desktopContainer == name
    fun blocked(name: String): String? = backupBlocked(running(name))
    fun noteOf(name: String) = ContainerBackup.Note(container = name,
        image = installed.firstOrNull { it.name == name }?.imageRef.orEmpty(), created = java.time.Instant.now().toString(),
        signer = state.trustMembers.firstOrNull { it.name == name && it.trusted == true }?.signer,
        choices = io.github.keplersj.selkie.transfer.ContainerChoices.read(
            ctx.getSharedPreferences(SessionService.PREFS, android.content.Context.MODE_PRIVATE), name))
    fun sizeOf(name: String) = use?.firstOrNull { it.name == name }?.yourFiles?.takeIf { !rootModeEnabled(ctx, name) }
    /** Runs [write] on the file at [uri], and removes a file that wasn't finished: it would look like a backup. */
    suspend fun intoDocument(uri: Uri, write: suspend (java.io.OutputStream) -> ContainerBackup.Saved): ContainerBackup.Saved =
        try { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { raw -> raw.buffered().let { out -> write(out).also { out.flush() } } } }
        catch (e: Throwable) {
            runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
            throw e
        }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-tar")) { uri ->
        val name = saving
        saving = null
        if (uri == null || name == null) return@rememberLauncherForActivityResult
        val note = noteOf(name)
        val also = system
        service.copy("Backing up $name", sizeOf(name)) { count ->
            backupResult(name, intoDocument(uri) { out ->
                saveBackup(service, root, name, note, io.github.keplersj.selkie.transfer.CountingOutput(out, count), also) })
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        val names = installed.map { it.name }.filter { blocked(it) == null }
        val notes = names.associateWith(::noteOf)
        val also = system
        service.copy("Backing up ${names.size} containers", names.map(::sizeOf).takeIf { null !in it }?.sumOf { it!! }) { count ->
            val done = LinkedHashMap<String, ContainerBackup.Saved>()
            val failed = ArrayList<String>()
            val dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
            var before = 0L
            for (name in names) {
                var here = 0L
                try {
                    val file = android.provider.DocumentsContract.createDocument(ctx.contentResolver, dir, "application/x-tar",
                        ContainerBackup.fileName(name))!!
                    done[name] = intoDocument(file) { out ->
                        saveBackup(service, root, name, notes.getValue(name),
                            io.github.keplersj.selkie.transfer.CountingOutput(out) { here = it; count(before + it) }, also)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { failed.add(name) }
                before += here
            }
            backupAllResult(done, failed)
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val note = withContext(Dispatchers.IO) {
                // Kept past this screen: the container it belongs to may have to be made first.
                runCatching { ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                runCatching { ctx.contentResolver.openInputStream(uri)?.buffered()?.use(ContainerBackup::readNote) }.getOrNull()
            }
            restoreSystem = false
            if (note == null) said = "That file isn't a Selkie backup." else chosen = uri to note
        }
    }
    fun send(name: String) {
        val note = noteOf(name)
        val also = system
        service.copy("Backing up $name", sizeOf(name)) { count ->
            val f = java.io.File(BackupShare.freshDir(ctx.cacheDir), ContainerBackup.fileName(name))
            try {
                f.outputStream().buffered().use { out ->
                    saveBackup(service, root, name, note, io.github.keplersj.selkie.transfer.CountingOutput(out, count), also) }
            } catch (e: Throwable) { BackupShare.freshDir(ctx.cacheDir); throw e }
            withContext(Dispatchers.Main) {
                runCatching { ctx.startActivity(BackupShare.intent(ctx, f)) }.fold(
                    onSuccess = { "$name's backup is ready to send. On the other device, choose Selkie to restore it, or save the " +
                        "file and use Restore from a backup file." },
                    onFailure = { "No app on this device can send the backup." })
            }
        }
    }
    fun go(name: String, to: BackupTo) {
        service.dismissCopied()
        when (to) {
            BackupTo.Folder -> { saving = name; save.launch(ContainerBackup.fileName(name)) }
            BackupTo.Device -> send(name)
        }
    }

    val shown = one?.takeIf { n -> installed.any { it.name == n } }
    if (shown != null) {
        val back = { if (only != null) onBack() else { one = null; service.dismissCopied() } }
        androidx.activity.compose.BackHandler(onBack = back)
        ExportContent(shown, sizeOf(shown), free, running(shown), system, { system = it },
            onSave = { to -> if (running(shown)) stopFor = to else go(shown, to) },
            onBack = back, copying = copying, result = state.copied, onCancel = { service.cancelCopy() })
        stopFor?.let { to ->
            AlertDialog(onDismissRequest = { stopFor = null },
                title = { Text("Stop $shown to back it up?") },
                text = { Text("Its terminals and desktop close, and anything not saved in them is lost. Its files could change " +
                    "while they are copied otherwise.") },
                confirmButton = { TextButton(onClick = { stopFor = null; stopping = to; service.stopContainer(shown) }) { Text("Stop and back up") } },
                dismissButton = { TextButton(onClick = { stopFor = null }) { Text("Cancel") } })
        }
        val stopped = !running(shown)
        androidx.compose.runtime.LaunchedEffect(stopping, stopped) {
            val to = stopping
            if (to != null && stopped) { stopping = null; go(shown, to) }
        }
    } else TransferContent(state.missingContainers, use, onCreateAgain = onCreateAgain,
        onForget = { service.forgetRemembered(it.name) }, onBack = onBack,
        backups = installed.map { c ->
            BackupRow(c.name, listOfNotNull(sizeOf(c.name)?.let { "Your files: ${formatBytes(it)}" } ?: if (use == null) "Measuring…" else null,
                if (running(c.name)) "running" else null).joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { "Backed up as root" },
                enabled = blocked(c.name) == null)
        },
        copying = copying, result = said ?: state.copied, onCancel = { service.cancelCopy() },
        onBackup = { name -> said = null; service.dismissCopied(); one = name },
        onRestore = { said = null; service.dismissCopied(); open.launch(arrayOf("*/*")) },
        onBackupAll = { said = null; service.dismissCopied(); folder.launch(null) },
        system = system, onSystem = { system = it })

    chosen?.let { (uri, note) ->
        val here = installed.any { it.name == note.container }
        val why = if (here) blocked(note.container) else null
        AlertDialog(
            onDismissRequest = { chosen = null },
            title = { Text(if (here) "Restore ${note.container}'s files?" else "Make ${note.container} again?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(when {
                    !here -> "${note.container} isn't on this device. Selkie makes it from ${imageTitle(note.image)}, downloading the " +
                        "image and checking its signature like any new container, and then puts the backup's files in."
                    why != null -> why
                    else -> "Files in the backup replace files with the same name in ${note.container}'s home folder. " +
                        "Files that are only in the container stay."
                })
                if (!here) signedThen(note)?.let { MutedText(it) }
                if (why == null && note.system) Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = restoreSystem, onCheckedChange = { restoreSystem = it })
                    Text(if (here) systemRestoreWarning(note.image, installed.firstOrNull { it.name == note.container }?.imageRef)
                        else "Also restore system changes (/var). Only safe while you keep the same image.")
                }
            } },
            confirmButton = {
                val pending = io.github.keplersj.selkie.transfer.PendingRestore(uri, note, restoreSystem)
                when {
                    !here -> TextButton(onClick = {
                        chosen = null
                        service.restoreNext(pending)
                        onCreateAgain(ContainerMemo.Entry(note.container, note.image))
                    }) { Text("Continue") }
                    why != null -> TextButton(onClick = { chosen = null }) { Text("OK") }
                    else -> TextButton(onClick = { chosen = null; service.restore(pending) }) { Text("Restore") }
                }
            },
            dismissButton = { if (!here || why == null) TextButton(onClick = { chosen = null }) { Text("Cancel") } },
        )
    }
}
