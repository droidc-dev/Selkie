package io.github.keplersj.selkie.wear

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.Text
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import io.github.keplersj.selkie.watch.WatchImage
import io.github.keplersj.selkie.watch.WatchImages

// The canvas's "New container on a watch" and the Watch artboard's local frames: what the watch
// installs and runs by itself: a terminal, and the screen of an image that brings one
// (`WatchDesktop.kt`).

/** The watch's own container, as its screens show it. */
data class WatchLocal(val image: String, val running: Boolean = false, val minutes: Long = 0,
                      /** What the image takes on the watch, in bytes; 0 when it isn't known. */
                      val bytes: Long = 0) {
    val name: String get() = WatchImages.nameOf(image)
    val line: String get() = if (running) "$name · running" else name
    /** Under the image's name. Every image the watch installs is signed (see [WatchImages]). */
    val detail: String get() = listOfNotNull(size(bytes).takeIf { bytes > 0 }, "signed",
        if (running) duration(minutes) else "not running").joinToString(" · ").replaceFirstChar { it.uppercase() }

    companion object {
        /** `412 MB`, `2.1 GB`. */
        fun size(bytes: Long): String = if (bytes >= 1L shl 30) String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1073741824.0)
            else "${bytes shr 20} MB"

        fun duration(minutes: Long): String = when {
            minutes < 1 -> "just started"
            minutes < 60 -> "$minutes min"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }
}

/** Getting an image: what the engine last said, how far along it is, or why it stopped. */
data class WatchCreate(val image: String, val phase: String = "Starting", val fraction: Float? = null, val error: String? = null) {
    companion object {
        /** A phase as the engine names it (`pull`, `unpack`), in words for a small screen. */
        fun phase(engine: String): String = when (engine) {
            "resolve", "verify" -> "Checking the signature"
            "pull", "download", "fetch" -> "Downloading"
            "unpack", "extract" -> "Unpacking"
            // The short steps after the files are out: settings merged, ownership, the switch itself.
            "etc-merge", "ownership", "deploy" -> "Finishing"
            "gc" -> "Cleaning up"
            else -> engine.replaceFirstChar { it.uppercase() }.ifEmpty { "Working" }
        }

        fun fraction(current: Long, total: Long?): Float? =
            total?.takeIf { it > 0 }?.let { (current.toFloat() / it).coerceIn(0f, 1f) }

        /** [fraction], for the phases whose count is worth a percentage: the short ones count one step. */
        fun fraction(engine: String, current: Long, total: Long?): Float? =
            if (phase(engine) in setOf("Finishing", "Cleaning up")) null else fraction(current, total)
    }
}

private val ListPadding = PaddingValues(start = 10.dp, top = 28.dp, end = 10.dp, bottom = 40.dp)

@Composable
private fun Label(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Text(
    text, style = MaterialTheme.typography.labelSmall, color = color, textAlign = TextAlign.Center,
    modifier = Modifier.fillMaxWidth(),
)

/** The list a new container is chosen from: Pinniped OS first, then other images, then any address. */
@Composable
fun WatchNewScreen(
    onPick: (WatchImage) -> Unit,
    onAddress: () -> Unit,
    arm64: Boolean = "arm64-v8a" in android.os.Build.SUPPORTED_64_BIT_ABIS,
    /** The app, and so its engine, runs as a 32-bit program: only 32-bit ARM images start. */
    arm32: Boolean = !android.os.Process.is64Bit(),
) {
    ScalingLazyColumn(Modifier.fillMaxSize(), autoCentering = null, contentPadding = ListPadding) {
        item { Label("Pinniped OS", MaterialTheme.colorScheme.primary) }
        for (image in if (arm32) WatchImages.tuned32 else WatchImages.tuned) item(key = image.name) {
            if (image.ref == null) {
                OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.tertiary),
                    secondaryLabel = { Text(image.note, color = MaterialTheme.colorScheme.tertiary) }, label = { Text(image.name) })
            } else {
                Button(onClick = { onPick(image) }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        secondaryContentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                    secondaryLabel = { Text(image.note) }, label = { Text(image.name) })
            }
        }
        val others = if (arm32) emptyList() else WatchImages.others
        if (others.isNotEmpty()) item { Label("Other images") }
        for (image in others) item(key = image.name) {
            FilledTonalButton(onClick = { onPick(image) }, modifier = Modifier.fillMaxWidth(),
                secondaryLabel = { Text(image.note) }, label = { Text(image.name) })
        }
        val featured = if (arm32) emptyList() else WatchImages.featured.filter { arm64 || !it.arm64Only }
        if (featured.isNotEmpty()) item { Label("Featured distros") }
        for (image in featured) item(key = image.name) {
            FilledTonalButton(onClick = { onPick(image) }, modifier = Modifier.fillMaxWidth(),
                secondaryLabel = { Text(image.note) }, label = { Text(image.name) })
        }
        item {
            OutlinedButton(onClick = onAddress, modifier = Modifier.fillMaxWidth(), label = { Text("Another image") })
        }
    }
}

/**
 * Any other image, by its address. [waiting] is true once Send from phone was chosen; [problem]
 * says what was wrong with the last address heard or typed.
 */
@Composable
fun WatchAddressScreen(waiting: Boolean, problem: String?, hasPhone: Boolean, onSay: () -> Unit, onType: () -> Unit, onFromPhone: () -> Unit) {
    ScalingLazyColumn(Modifier.fillMaxSize(), autoCentering = null, contentPadding = ListPadding) {
        item { Label("Image address") }
        if (waiting) {
            item { Text("On your phone, open New container, enter the address and choose Send to watch.",
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
        } else {
            problem?.let { item { Label(it, MaterialTheme.colorScheme.error) } }
            item { Text("Say it, type it, or", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()) }
            if (hasPhone) item { Button(onClick = onFromPhone, modifier = Modifier.fillMaxWidth(), label = { Text("Send from phone") }) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(onClick = onSay, modifier = Modifier.weight(1f), label = { Text("Say") })
                    FilledTonalButton(onClick = onType, modifier = Modifier.weight(1f), label = { Text("Type") })
                }
            }
            item { Label("Signed images only") }
        }
    }
}

/** An address typed on the watch's own keyboard. */
@Composable
fun WatchTypeScreen(problem: String?, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    ScalingLazyColumn(Modifier.fillMaxSize(), autoCentering = null, contentPadding = ListPadding) {
        item { Label("Image address") }
        problem?.let { item { Label(it, MaterialTheme.colorScheme.error) } }
        item {
            BasicTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onDone(text) }),
                modifier = Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                decorationBox = { field ->
                    if (text.isEmpty()) Text("registry.example/name:tag", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    field()
                },
            )
        }
        item { Button(onClick = { onDone(text) }, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth(), label = { Text("Get it") }) }
    }
}

/** An image on its way, or why it didn't arrive. */
@Composable
fun WatchCreateScreen(create: WatchCreate, onCancel: () -> Unit) {
    ScalingLazyColumn(Modifier.fillMaxSize(), autoCentering = null, contentPadding = ListPadding,
        horizontalAlignment = Alignment.CenterHorizontally) {
        item { Label(if (create.error == null) "Getting" else "Couldn't get") }
        item { Text(WatchImages.nameOf(create.image), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()) }
        if (WatchImages.nameOf(create.image) != create.image && WatchImages.all.none { it.ref == create.image }) {
            item { Text(create.image, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) }
        }
        if (create.error == null) {
            item { Label(create.fraction?.let { "${create.phase} · ${(it * 100).toInt()}%" } ?: create.phase) }
            item { Label("Keep the watch on its charger: this is a large download.") }
            item { OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth(), label = { Text("Cancel") }) }
        } else {
            item { Text(create.error, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()) }
            item { FilledTonalButton(onClick = onCancel, modifier = Modifier.fillMaxWidth(), label = { Text("Back") }) }
        }
    }
}

/**
 * The watch's own container: what it is, and Stop and Open. [problem] is why Open last failed.
 * With [session], the name of the screen the image brings, Open shows that screen ([onScreen]) and
 * the terminal ([onOpen]) is the second button.
 */
@Composable
fun WatchLocalScreen(
    local: WatchLocal, problem: String?, onStop: () -> Unit, onOpen: () -> Unit, initialConfirm: Boolean = false,
    session: String? = null, onScreen: () -> Unit = {},
) {
    var confirm by remember(local.image) { mutableStateOf(initialConfirm) }
    ScalingLazyColumn(Modifier.fillMaxSize(), autoCentering = null, contentPadding = ListPadding,
        horizontalAlignment = Alignment.CenterHorizontally) {
        item { Label("On this watch") }
        item { Text(local.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()) }
        item { Label(local.detail) }
        problem?.let { item { Label(it, MaterialTheme.colorScheme.error) } }
        if (session != null) {
            item { Button(onClick = onScreen, modifier = Modifier.fillMaxWidth(), label = { Text("Open") },
                secondaryLabel = { Text(session) }) }
            item { FilledTonalButton(onClick = onOpen, modifier = Modifier.fillMaxWidth(), label = { Text("Terminal") }) }
        } else {
            item { Button(onClick = onOpen, modifier = Modifier.fillMaxWidth(), label = { Text(if (local.running) "Open" else "Open terminal") }) }
        }
        if (local.running) item {
            ConfirmButton("Stop", "Tap again to stop", armed = confirm, onArm = { confirm = true }) { confirm = false; onStop() }
        }
    }
}

/** What the terminal view asks of its owner: a tap brings the keyboard; nothing else is special on a watch. */
private class WatchTerminalClient(private val context: Context) : TerminalViewClient {
    var view: TerminalView? = null
    override fun onScale(scale: Float) = 1.0f
    override fun onSingleTapUp(e: MotionEvent) {
        view?.let { it.requestFocus(); context.getSystemService(InputMethodManager::class.java).showSoftInput(it, 0) }
    }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun onLongPress(event: MotionEvent) = false
    override fun readControlKey() = false
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
    override fun onEmulatorSet() {}
    override fun logError(tag: String?, message: String?) {}
    override fun logWarn(tag: String?, message: String?) {}
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
    override fun logStackTrace(tag: String?, e: Exception?) {}
}

/** What a terminal session tells its owner; [onScreen] redraws the view showing it, if one is. */
class WatchSessionClient(private val onFinished: () -> Unit) : TerminalSessionClient {
    @Volatile var onScreen: (() -> Unit)? = null
    override fun onTextChanged(s: TerminalSession) { onScreen?.invoke() }
    override fun onTitleChanged(s: TerminalSession) {}
    override fun onSessionFinished(s: TerminalSession) = onFinished()
    override fun onCopyTextToClipboard(s: TerminalSession, text: String?) {}
    override fun onPasteTextFromClipboard(s: TerminalSession?) {}
    override fun onBell(s: TerminalSession) {}
    override fun onColorsChanged(s: TerminalSession) { onScreen?.invoke() }
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = null
    override fun logError(tag: String?, message: String?) {}
    override fun logWarn(tag: String?, message: String?) {}
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
    override fun logStackTrace(tag: String?, e: Exception?) {}
}

/**
 * The container's terminal over the whole screen, with nothing of Selkie on it. The text is kept
 * off the round screen's corners; swiping from the left edge leaves, as in any watch app.
 */
@Composable
fun WatchTerminalScreen(session: TerminalSession, client: WatchSessionClient) {
    Box(Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 26.dp, vertical = 26.dp)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                val viewClient = WatchTerminalClient(c)
                TerminalView(c, null).also { v ->
                    viewClient.view = v
                    v.setTerminalViewClient(viewClient)
                    v.setTextSize((9 * c.resources.displayMetrics.scaledDensity).toInt())
                    v.isFocusable = true; v.isFocusableInTouchMode = true
                    client.onScreen = { v.post { v.onScreenUpdated() } }
                }
            },
            update = { v -> if (v.currentSession !== session) { v.attachSession(session); v.requestFocus() }; v.onScreenUpdated() },
            onRelease = { client.onScreen = null },
        )
    }
}
