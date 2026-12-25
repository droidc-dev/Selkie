package io.github.keplersj.selkie.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.spatial.Orbiter
import androidx.xr.compose.spatial.OrbiterPosition
import androidx.xr.compose.spatial.Subspace
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width as widthIn2d
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.SpatialRow
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.resizable
import androidx.xr.compose.subspace.layout.width
import androidx.xr.scenecore.scene
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.Surface as AndroidSurface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.RenderViewpoint
import androidx.xr.arcore.TrackingState
import androidx.xr.compose.spatial.ExperimentalFollowingSubspaceApi
import androidx.xr.compose.subspace.animation.follow.FollowMode
import androidx.xr.compose.subspace.animation.follow.FollowTarget
import androidx.xr.compose.subspace.SpatialExternalSurface
import androidx.xr.compose.subspace.StereoMode
import androidx.xr.compose.subspace.draw.spatialSmoothFeatheringEffect
import androidx.xr.compose.subspace.layout.offset
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.SpatialEnvironment
import io.github.keplersj.selkie.platform.XrEye
import io.github.keplersj.selkie.platform.XrHost
import io.github.keplersj.selkie.platform.XrImmersive
import io.github.keplersj.selkie.platform.XrPose
import io.github.keplersj.selkie.platform.XrView

// The canvas's XR artboard. In Home Space Selkie is its tablet layout, unchanged, in one window. In Full Space
// Selkie is a row of panels: the containers, the desktop and a terminal, each moved and resized on its own,
// and the desktop follows its panel's size; navigation floats beside the main panel on an orbiter. An OpenXR app in a
// container can take the whole view (XrImmersiveGate, below; the panels it shows are in XrImmersiveScreens.kt).

/** A headset Selkie can ask for Full Space on. False on every other device and in previews. */
@Composable
fun xrAvailable(): Boolean = !LocalInspectionMode.current && LocalSession.current != null

/** Selkie is in Full Space, where its screens are spatial panels. */
@Composable
fun xrFullSpace(): Boolean = !LocalInspectionMode.current && LocalSpatialCapabilities.current.isSpatialUiEnabled

/** Moves Selkie into Full Space (true) or back to one window in Home Space (false). */
@Composable
fun rememberXrSpace(): (Boolean) -> Unit {
    val session = if (LocalInspectionMode.current) null else LocalSession.current
    return { full ->
        session?.let { if (full) it.scene.requestFullSpace() else it.scene.requestHomeSpace() }
    }
}

/** Panel sizes from the artboard: a containers panel beside a 16:10 desktop and a terminal under it. */
internal data class XrPanelSize(val width: Dp, val height: Dp)

internal val XR_MAIN_PANEL = XrPanelSize(720.dp, 680.dp)
internal val XR_TERMINAL_PANEL = XrPanelSize(720.dp, 440.dp)

/**
 * The desktop panel opens at the size the desktop already runs at, fitted to 1280dp wide and 800dp tall,
 * else at 1280 by 800. Resizing the panel afterwards resizes the session.
 */
internal fun xrDesktopPanel(running: Pair<Int, Int>?): XrPanelSize {
    val (w, h) = running?.takeIf { it.first > 0 && it.second > 0 } ?: return XrPanelSize(1280.dp, 800.dp)
    val scale = minOf(1280f / w, 800f / h)
    return XrPanelSize((w * scale).dp, (h * scale).dp)
}

/** Selkie in Full Space: [main] in its own panel, with the desktop and a terminal beside it while they're open. */
@Composable
fun XrPanels(
    desktopSize: Pair<Int, Int>?,
    main: @Composable () -> Unit,
    desktop: (@Composable () -> Unit)?,
    terminal: (@Composable () -> Unit)?,
    /** New container, beside the panel it was opened from. */
    creating: (@Composable () -> Unit)? = null,
) {
    Subspace {
        SpatialRow {
            SpatialPanel(SubspaceModifier.width(XR_MAIN_PANEL.width).height(XR_MAIN_PANEL.height).movable().resizable()) {
                main()
            }
            if (creating != null) SpatialPanel(SubspaceModifier.width(XR_MAIN_PANEL.width).height(XR_MAIN_PANEL.height)
                .movable().resizable()) { Surface { creating() } }
            if (desktop != null) {
                val size = xrDesktopPanel(desktopSize)
                SpatialPanel(SubspaceModifier.width(size.width).height(size.height).movable().resizable()) { desktop() }
            }
            if (terminal != null) {
                SpatialPanel(SubspaceModifier.width(XR_TERMINAL_PANEL.width).height(XR_TERMINAL_PANEL.height)
                    .movable().resizable()) { terminal() }
            }
        }
    }
}

/**
 * Navigation in Full Space: beside the main panel, floating at its start edge, so the panel is all
 * content. Only where there is a panel to float beside ([xrFullSpace]).
 */
@Composable
fun XrNavigationOrbiter(section: Section, onSection: (Section) -> Unit, onNewContainer: () -> Unit,
                        footer: (@Composable () -> Unit)? = null) {
    Orbiter(position = OrbiterPosition.CenterStart()) {
        Surface(shape = RoundedCornerShape(32.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.widthIn2d(88.dp).padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FloatingActionButton(onClick = onNewContainer, containerColor = MaterialTheme.colorScheme.primaryContainer,
                    elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp)) {
                    Icon(SelkieIcons.Plus, contentDescription = "New container")
                }
                for (s in Section.entries) NavigationRailItem(
                    selected = s == section,
                    onClick = { onSection(s) },
                    icon = { Icon(s.icon, contentDescription = null) },
                    label = { Text(s.label) },
                )
                footer?.invoke()
            }
        }
    }
}

/** The desktop's controls under its panel, where they cover nothing and so never need to hide. */
@Composable
internal fun XrDesktopOrbiter(content: @Composable () -> Unit) {
    Orbiter(position = OrbiterPosition.BottomCenter()) { content() }
}

/** The rail's way between Home Space and Full Space, on a headset only. */
@Composable
fun XrSpaceRailItem(full: Boolean, onChange: (Boolean) -> Unit) {
    NavigationRailItem(
        selected = false,
        onClick = { onChange(!full) },
        icon = { Icon(if (full) SelkieIcons.Device else SelkieIcons.Open, contentDescription = null) },
        label = { Text(if (full) "Home Space" else "Full Space") },
    )
}

/** Android's permission for an app to know where the head is. Selkie asks for it when an app is started. */
private const val HEAD_TRACKING = "android.permission.HEAD_TRACKING"

/** Where the head and each eye are, from the headset, for an app in a container. */
private class XrTracking(private val session: Session) {
    /** Turns head tracking on for Selkie's session. False when the headset won't. */
    fun start(): Boolean = runCatching {
        session.configure(Config.Builder(session.config).setDeviceTracking(DeviceTrackingMode.SPATIAL).build()) is SessionConfigureSuccess
    }.getOrDefault(false)

    private fun pose(p: Pose) = XrPose(p.translation.x, p.translation.y, p.translation.z, p.rotation.x, p.rotation.y, p.rotation.z, p.rotation.w)

    private fun eye(of: RenderViewpoint?): XrEye? {
        val s = of?.state?.value ?: return null
        val f = s.fieldOfView
        // Left and down are negative on the wire, whichever way the headset reports them.
        return XrEye(pose(s.pose), -kotlin.math.abs(f.angleLeft), kotlin.math.abs(f.angleRight), kotlin.math.abs(f.angleUp), -kotlin.math.abs(f.angleDown))
    }

    fun view(): XrView? = runCatching {
        val head = ArDevice.getInstance(session).state.value
        val left = eye(RenderViewpoint.left(session)) ?: return null
        val right = eye(RenderViewpoint.right(session)) ?: return null
        XrView(head.trackingState == TrackingState.TRACKING, pose(head.devicePose), left, right)
    }.getOrNull()
}

/** Puts an app's frames on the surface the headset shows to both eyes. */
private class XrFrames {
    @Volatile var surface: AndroidSurface? = null
    private var bitmap: Bitmap? = null

    /** On the host's thread for this app: one frame at a time. */
    fun draw(width: Int, height: Int, pixels: ByteArray) {
        val s = surface?.takeIf { it.isValid } ?: return
        val b = bitmap?.takeIf { it.width == width * 2 && it.height == height }
            ?: androidx.core.graphics.createBitmap(width * 2, height).also { it.setHasAlpha(false); bitmap = it }
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(pixels))
        runCatching {
            val c = s.lockHardwareCanvas()
            try { c.drawBitmap(b, null, Rect(0, 0, c.width, c.height), null) } finally { s.unlockCanvasAndPost(c) }
        }
    }
}

/**
 * A running app, in place of the panels: its frames on a picture that stays in front of the head and
 * covers what the eyes see, and Selkie's controls in front of that after the menu (back) button.
 */
@OptIn(ExperimentalFollowingSubspaceApi::class)
@Composable
private fun XrImmersiveView(host: XrHost, session: Session, running: XrImmersive.Running, container: String) {
    val tracking = remember(session) { XrTracking(session) }
    val frames = remember { XrFrames() }
    var size by remember { mutableStateOf(xrViewSize(XrView.STILL.leftEye)) }
    DisposableEffect(host, session, running.passthrough) {
        host.sink = frames::draw
        host.view = { tracking.view()?.also { v -> xrViewSize(v.leftEye).let { if (it != size) size = it } } }
        val environment = session.scene.spatialEnvironment
        runCatching { environment.preferredPassthroughOpacity = if (running.passthrough) 1f else 0f }
        onDispose {
            host.view = null
            host.sink = null
            runCatching { environment.preferredPassthroughOpacity = SpatialEnvironment.NO_PASSTHROUGH_OPACITY_PREFERENCE }
        }
    }
    BackHandler(enabled = !running.controls) { host.controls(true) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running.controls) { now = System.currentTimeMillis() }
    Subspace(FollowTarget.view(FollowMode.tight())) {
        SpatialExternalSurface(
            stereoMode = StereoMode.SideBySide,
            modifier = SubspaceModifier.width(size.width).height(size.height),
            // With the room on, the picture fades out toward its edges, where the room shows.
            featheringEffect = if (running.passthrough) spatialSmoothFeatheringEffect(20, 20) else spatialSmoothFeatheringEffect(0, 0),
        ) {
            onSurfaceCreated { frames.surface = it }
            onSurfaceDestroyed { frames.surface = null }
        }
        if (running.controls) SpatialPanel(SubspaceModifier.width(480.dp).height(420.dp).offset(z = 120.dp)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                XrControlsPanel(running.app, container, running.minutes(now),
                    onBack = { host.hide(true) }, onStop = { host.stop() }, onCarryOn = { host.controls(false) },
                    passthrough = running.passthrough, onPassthrough = host::passthrough)
            }
        }
    }
}

/**
 * OpenXR apps and the view, around Selkie's own screens ([panels]): asks before an app is given the
 * view, shows the app in place of the panels while it has it, and says why when it can't start.
 * [prompts]: something of Selkie's waits for an answer, which an app in the view would cover.
 */
@Composable
fun XrImmersiveGate(container: String, full: Boolean, setSpace: (Boolean) -> Unit, prompts: Boolean, panels: @Composable () -> Unit) {
    val host = XrHost.current
    val session = if (LocalInspectionMode.current) null else LocalSession.current
    if (host == null || session == null) { panels(); return }
    val state by host.state.collectAsState()
    var passthrough by remember { mutableStateOf(false) }
    val tracking = remember(session) { XrTracking(session) }
    val start = {
        if (tracking.start()) { if (!full) setSpace(true); host.answer(true, passthrough) }
        else host.fail("The headset didn't turn on head tracking for Selkie.")
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else host.fail("Selkie isn't allowed to follow your head. Allow head tracking for Selkie in Android's settings, then start the app again.")
    }
    val running = state as? XrImmersive.Running
    // An app in the view would cover a question of Selkie's: back to the panels, where it is asked.
    val shown = running != null && !running.hidden
    LaunchedEffect(shown, prompts) { if (shown && prompts) host.hide(true) }
    // It can't be shown outside Full Space. Getting there takes a moment; leaving it puts the app out of view.
    LaunchedEffect(shown, full) { if (shown && !full) { kotlinx.coroutines.delay(3_000); host.hide(true) } }
    if (running != null && !running.hidden && full) XrImmersiveView(host, session, running, container) else panels()
    when (val s = state) {
        is XrImmersive.Asking -> Dialog(onDismissRequest = { host.answer(false, false) }) {
            XrAskPanel(s.app, container, controllers = s.controllers, onNotNow = { host.answer(false, false) },
                onStart = { passthrough = it; permission.launch(HEAD_TRACKING) })
        }
        is XrImmersive.Failed -> Dialog(onDismissRequest = { host.dismiss() }) {
            XrCantStartPanel(s.app, s.reason, s.log, onBack = { host.dismiss() })
        }
        else -> {}
    }
}

/** On top of the main screen while an app is kept running out of view. Nothing otherwise. */
@Composable
fun XrRunningBanner(full: Boolean, setSpace: (Boolean) -> Unit) {
    val host = XrHost.current ?: return
    val state by host.state.collectAsState()
    val running = (state as? XrImmersive.Running)?.takeIf { it.hidden } ?: return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(30_000) } }
    XrRunningRow(running.app, running.minutes(now), onReturn = { if (!full) setSpace(true); host.hide(false) }, onStop = { host.stop() })
}
