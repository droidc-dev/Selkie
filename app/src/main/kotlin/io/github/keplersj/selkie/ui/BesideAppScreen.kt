package io.github.keplersj.selkie.ui

import android.view.SurfaceHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.keplersj.selkie.display.CompositorView
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.service.BesideApps
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.trust.Bridge

/**
 * A Linux app in a window of its own beside another (canvas: Tablet-AppWindow). The app draws
 * everything; Android draws the window. Closing the app closes the window ([onClosed]).
 */
@Composable
fun BesideAppScreen(service: SessionService, container: String, app: AppEntry, onClosed: () -> Unit,
                    onLogs: (String) -> Unit = {}, onInside: () -> Unit = {}) {
    val state by service.state.collectAsState()
    val key = BesideApps.key(container, app.id)
    val mine = state.besideApps.firstOrNull { it.key == key }?.state
    var viewRef by remember { mutableStateOf<CompositorView?>(null) }
    var size by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var started by remember { mutableStateOf(false) }
    var surfaces by remember { mutableStateOf(0) }

    LaunchedEffect(size) {
        val s = size ?: return@LaunchedEffect
        if (!started) { started = true; service.openBeside(app, s.first, s.second) }
    }
    // The view's surface usually exists before the compositor: hand it over once the app runs.
    LaunchedEffect(mine, viewRef, surfaces) { if (mine is DesktopState.Running || mine is DesktopState.Starting) viewRef?.attach() }
    LaunchedEffect(started, mine) { if (started && (mine == null || mine is DesktopState.Stopped)) onClosed() }

    val keyFocus = remember { FocusRequester() }
    LaunchedEffect(mine is DesktopState.Running) { runCatching { keyFocus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged {
        if (it.width > 0 && it.height > 0 && size == null) size = it.width to it.height
    }.focusRequester(keyFocus).focusable().onPreviewKeyEvent { viewRef?.dispatchKeyEvent(it.nativeKeyEvent) ?: false }) {
        AndroidView(
            factory = { c ->
                CompositorView(c) { service.besideCompositor(key) }.also { v ->
                    v.clipboardAllowed = { service.allows(container, Bridge.Clipboard) }
                    v.holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) { surfaces++ }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                        override fun surfaceDestroyed(holder: SurfaceHolder) {}
                    })
                    viewRef = v
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        when (mine) {
            null, is DesktopState.Starting -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Opening ${app.name}…", color = Color.White, modifier = Modifier.padding(top = 12.dp))
            }
            is DesktopState.Failed -> Card(Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 640.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${app.name} stopped", style = MaterialTheme.typography.titleMedium)
                    Text(mine.message)
                    if (mine.logTail.isNotBlank()) Text(mine.logTail,
                        Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    // Only while the desktop could start: the app this one was opened beside may be showing still.
                    val canInside = state.graphical?.configured == true && state.container == container &&
                        state.desktop !is DesktopState.Running && state.desktop !is DesktopState.Starting
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { size?.let { service.openBeside(app, it.first, it.second) } }) { Text("Try again") }
                        if (canInside) TextButton(onClick = {
                            if (service.openInside(app) == null) { onInside(); service.closeBeside(key) }
                        }) { Text("Open it inside the desktop") }
                        TextButton(onClick = { onLogs(container) }) { Text("Show log") }
                        TextButton(onClick = { service.closeBeside(key) }) { Text("Close") }
                    }
                }
            }
            else -> {}
        }
    }
}
