package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.link.PortalAsks
import io.github.keplersj.selkie.trust.Trust
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.engine.AppAction
import io.github.keplersj.selkie.engine.SessionChoice
import io.github.keplersj.selkie.engine.SessionEntry
import io.github.keplersj.selkie.engine.SessionPick
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.AppIcon
import io.github.keplersj.selkie.engine.AppList
import io.github.keplersj.selkie.engine.AppOrigin
import io.github.keplersj.selkie.engine.ContainerDeployment
import io.github.keplersj.selkie.engine.HiddenApp
import io.github.keplersj.selkie.platform.PhantomProcessCheck
import io.github.keplersj.selkie.engine.ContainerInfo
import io.github.keplersj.selkie.engine.DeployStats
import io.github.keplersj.selkie.engine.Deployment
import io.github.keplersj.selkie.engine.DroidcError
import io.github.keplersj.selkie.engine.ErrorKind
import io.github.keplersj.selkie.engine.GraphicalSession
import io.github.keplersj.selkie.engine.Signature
import io.github.keplersj.selkie.engine.StatusData
import io.github.keplersj.selkie.service.DesktopState
import io.github.keplersj.selkie.service.OpKind
import io.github.keplersj.selkie.service.Closed
import io.github.keplersj.selkie.service.ClosedCause
import io.github.keplersj.selkie.service.Operation
import io.github.keplersj.selkie.service.ServiceState
import io.github.keplersj.selkie.service.SessionInfo

// Previews for every screen. Each one is also a Roborazzi screenshot test (./gradlew recordRoborazziDebug),
// so keep them deterministic: fixed data, no dynamic color, no I/O.

@Preview(name = "phone", device = "spec:width=411dp,height=891dp", showBackground = true)
@Preview(name = "phone-dark", device = "spec:width=411dp,height=891dp", showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
annotation class PhonePreviews

/** A flip phone's cover screen, at about the size makers give it. */
@Preview(name = "cover", device = "spec:width=360dp,height=374dp", showBackground = true)
annotation class CoverPreview

/** Galaxy Tab S11, landscape. */
@Preview(name = "tablet", device = "spec:width=1280dp,height=800dp,dpi=240", showBackground = true)
annotation class TabletPreview

@Composable
private fun PreviewFrame(content: @Composable () -> Unit) {
    val dark = (androidx.compose.ui.platform.LocalConfiguration.current.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    SelkieTheme(dark = dark, dynamicColor = false) { Surface(Modifier.fillMaxSize()) { content() } }
}

object Fixtures {
    /** Two containers on one image, and a version one of them could go back to. */
    val keptVersions get() = listOf(
        io.github.keplersj.selkie.storage.KeptVersion("default", true, bluefin, 2_147_483_648),
        io.github.keplersj.selkie.storage.KeptVersion("work", true, bluefin, 2_147_483_648),
        io.github.keplersj.selkie.storage.KeptVersion("default", false, bluefin.copy(id = "d1", manifestDigest = "sha256:00"), 2_147_483_648))
    val bluefin = Deployment(
        id = "d2",
        imageRef = Images.BLUEFIN,
        manifestDigest = "sha256:4f9c2a7be1d03c5e8a61f0b2d7c94e3a5b6c7d8e9f0a1b2c3d4e5f60718293a4",
        deployedAt = "2026-11-12T19:04:51Z",
        sessionLabel = "GNOME (headless)",
        signature = Signature(verified = true, mode = "sigstore",
            subject = "https://github.com/projectbluefin/common/.github/workflows/build.yml@refs/heads/main"),
        stats = DeployStats(files = 214_318, bytesOnDisk = 9_412_005_888, hardlinks = 18_204, linkStrategy = "reflink"),
    )
    val bluefinOld = bluefin.copy(id = "d1",
        manifestDigest = "sha256:9a1e77c0d4b2f6a8e3c5d7b9f1a2c4e6d8b0a1c3e5f7a9b1c3d5e7f9a1b3c5d7",
        deployedAt = "2026-10-30T08:11:02Z")
    val centos = Deployment(
        id = "d3", imageRef = Images.CENTOS,
        manifestDigest = "sha256:0c3b5d7f9e1a3c5e7a9b1d3f5e7c9a1b3d5f7e9c1a3b5d7f9e1c3a5b7d9f1e3a",
        deployedAt = "2026-11-17T22:40:13Z", insecure = true, signature = Signature(verified = false),
        stats = DeployStats(files = 61_022, bytesOnDisk = 2_208_374_784, hardlinks = 3_911, linkStrategy = "hardlink"),
    )

    val gnome = GraphicalSession(name = "GNOME", renderer = "screencast",
        exec = listOf("gnome-shell", "--headless"),
        configured = true, source = "label")
    val noSession = GraphicalSession(configured = false)
    /**
     * What an image with several pocket sessions offers (Hooded has Phosh, Harp has Plasma Mobile):
     * phone shells, and desktops for other devices.
     */
    val pocketSessions = listOf(
        SessionEntry("sm.puri.Phosh", "xdg", "Phosh", "Phone shell", listOf("phone"), runnable = true, renderer = "wayland"),
        SessionEntry("plasma-mobile", "xdg", "Plasma Mobile", null, listOf("phone"), runnable = true, renderer = "wayland"),
        SessionEntry("plasma", "xdg", "Plasma Desktop", null, listOf("tablet", "desktop"), runnable = true, renderer = "wayland"),
        SessionEntry("plasma-bigscreen", "xdg", "Plasma Bigscreen", null, listOf("tv"), runnable = true, renderer = "wayland"),
        SessionEntry("gnome-wayland", "xdg", "GNOME", null, runnable = false,
            problem = "made for a display manager: the entry has no X-Droidc-Renderer key"),
    )

    val homeInstalled = ServiceState(
        status = StatusData(current = bluefin, previous = bluefinOld), statusLoaded = true,
        sessions = listOf(SessionInfo("1", "bash", true), SessionInfo("2", "htop", true)),
        graphical = gnome, desktop = DesktopState.Running(2560, 1600), desktopContainer = "default",
    )
    /** A named container selected while the default one runs the desktop. */
    val homeContainers = ServiceState(
        container = "dev",
        containers = listOf(
            ContainerInfo("default", current = ContainerDeployment("d1", bluefin.imageRef)),
            ContainerInfo("dev", current = ContainerDeployment("d3", centos.imageRef)),
            ContainerInfo("scratch"),
        ),
        status = StatusData(current = centos), statusLoaded = true,
        sessions = listOf(SessionInfo("1", "bash", true), SessionInfo("2", "bash", true, container = "dev")),
        graphical = gnome, desktop = DesktopState.Running(2560, 1600), desktopContainer = "default", desktopNames = mapOf("default" to "GNOME"),
    )
    val homeInsecure = ServiceState(status = StatusData(current = centos), statusLoaded = true, graphical = noSession)
    /** Nothing installed anywhere: the first run, or after the last container was removed. */
    val homeEmpty = ServiceState(statusLoaded = true)
    /** Root mode offered, for the Settings tab. */
    val homeSettings = homeInstalled.copy(suFound = true)
    val textEditor = AppEntry(
        id = "org.gnome.TextEditor.desktop", name = "Text Editor", comment = "Edit text files",
        categories = listOf("GNOME", "GTK", "Utility", "TextEditor"), mimeTypes = listOf("text/plain", "text/markdown"),
        exec = "gnome-text-editor %U", argv = listOf("gnome-text-editor"),
        path = "/usr/share/applications/org.gnome.TextEditor.desktop",
        icon = AppIcon("org.gnome.TextEditor"),
        actions = listOf(AppAction("new-window", "New Window", listOf("gnome-text-editor", "--new-window"))),
    )
    val apps = AppList(container = "default", apps = listOf(
        AppEntry(id = "org.gnome.Calculator.desktop", name = "Calculator", comment = "Perform arithmetic, scientific or financial calculations",
            categories = listOf("GNOME", "GTK", "Utility", "Calculator"), origin = AppOrigin.FLATPAK,
            argv = listOf("/usr/bin/flatpak", "run", "org.gnome.Calculator"),
            path = "/var/lib/flatpak/exports/share/applications/org.gnome.Calculator.desktop"),
        AppEntry(id = "org.gnome.Nautilus.desktop", name = "Files", comment = "Access and organize files",
            categories = listOf("GNOME", "GTK", "Utility", "Core", "FileManager"), argv = listOf("nautilus", "--new-window"),
            path = "/usr/share/applications/org.gnome.Nautilus.desktop"),
        AppEntry(id = "htop.desktop", name = "Htop", comment = "Show system processes", terminal = true,
            categories = listOf("System", "Monitor"), argv = listOf("htop"), path = "/usr/share/applications/htop.desktop"),
        AppEntry(id = "org.gnome.Loupe.desktop", name = "Image Viewer", comment = "View images",
            categories = listOf("GNOME", "GTK", "Graphics", "Viewer"), argv = listOf("loupe"),
            path = "/usr/share/applications/org.gnome.Loupe.desktop"),
        AppEntry(id = "org.gnome.Settings.desktop", name = "Settings", categories = listOf("GNOME", "GTK", "Settings"),
            onlyShowIn = listOf("GNOME"), needsDesktop = true, argv = listOf("gnome-control-center"),
            path = "/usr/share/applications/org.gnome.Settings.desktop"),
        AppEntry(id = "org.gnome.SystemMonitor.desktop", name = "System Monitor", comment = "View current processes and monitor system state",
            categories = listOf("GNOME", "GTK", "System", "Monitor"), argv = listOf("gnome-system-monitor"),
            path = "/usr/share/applications/org.gnome.SystemMonitor.desktop"),
        textEditor,
        AppEntry(id = "dev.zed.Zed.desktop", name = "Zed", categories = listOf("Development", "IDE"), origin = AppOrigin.USER,
            argv = listOf("/var/home/kepler/.local/bin/zed"),
            path = "/var/home/kepler/.local/share/applications/dev.zed.Zed.desktop"),
    ), hidden = List(9) { HiddenApp("helper$it.desktop", reason = "no-display") } +
        List(3) { HiddenApp("old$it.desktop", reason = "not-installed") })
    val homeApps = homeInstalled.copy(apps = apps)
    /** A games-and-media container's apps, for the TV row: Steam's Big Picture and Kodi lead. */
    val tvApps = AppList(container = "dev", apps = listOf(
        AppEntry(id = "steam.desktop", name = "Steam", comment = "Application for managing and playing games on Steam",
            categories = listOf("Network", "FileTransfer", "Game"), argv = listOf("steam"),
            path = "/usr/share/applications/steam.desktop",
            actions = listOf(AppAction("Store", "Store", listOf("steam", "steam://store")),
                AppAction("BigPicture", "Big Picture", listOf("steam", "steam://open/bigpicture")))),
        AppEntry(id = "org.xbmc.kodi.desktop", name = "Kodi", comment = "Manage and view your media",
            categories = listOf("AudioVideo", "Video", "Player", "TV"), origin = AppOrigin.FLATPAK,
            argv = listOf("/usr/bin/flatpak", "run", "tv.kodi.Kodi"),
            path = "/var/lib/flatpak/exports/share/applications/tv.kodi.Kodi.desktop"),
    ) + apps.apps)
    val homeError = ServiceState(statusLoaded = true,
        statusError = "droidc exited with code 101: state.json: unexpected end of file")

    val downloading = Operation.Running(OpKind.SWITCH, Images.BLUEFIN, phase = "download",
        current = 2_362_232_012, total = 4_080_218_112, unit = "bytes", message = "layer 23/41 sha256:7e1f…",
        container = "work", creating = true)
    val unpacking = Operation.Running(OpKind.UPGRADE, Images.BLUEFIN, phase = "unpack",
        current = 120_455, unit = "files")
    val ownership = Operation.Running(OpKind.FIX_OWNERSHIP, null, phase = "ownership",
        message = "Applying image ownership", container = "dev")
    val signatureFailed = Operation.Failed(OpKind.SWITCH, "registry.example/team/image:latest", insecure = false,
        error = DroidcError(ErrorKind.SIGNATURE, "no trust policy entry matches this image"),
        stderrTail = "INFO pulling registry.example/team/image:latest\nINFO manifest sha256:0a1b2c…\nERROR verify: no matching signatures",
        container = "work", creating = true)
    val storageFailed = Operation.Failed(OpKind.SWITCH, Images.BLUEFIN, insecure = false,
        error = DroidcError(ErrorKind.STORAGE, "ENOSPC while writing usr/lib64/libLLVM.so.19"), stderrTail = "")
    val networkFailed = Operation.Failed(OpKind.UPGRADE, Images.BLUEFIN, insecure = false,
        error = DroidcError(ErrorKind.NETWORK, "connection reset while reading layer 41 of 68"),
        stderrTail = "INFO download layer 41/68\nERROR connection reset by peer (ghcr.io:443)")
    val done = Operation.Done(OpKind.SWITCH, "Installing finished", container = "work", creating = true)
    val cancelled = Operation.Cancelled(OpKind.SWITCH)
}

private val noop: () -> Unit = {}

// --- Home ---

private const val FREE = 96_636_764_160

@Composable
private fun Home(state: ServiceState, detail: Boolean = false, tab: ContainerTab = ContainerTab.Overview) = PreviewFrame {
    HomeSection(state, detail, tab)
}

/** Home as the app shows it: with the navigation bar or rail, which steps aside for a phone's container screen. */
@Composable
private fun HomeSection(state: ServiceState, detail: Boolean = false, tab: ContainerTab = ContainerTab.Overview) {
    var detailShown by remember { mutableStateOf(false) }
    SectionScaffold(Section.Containers, onSection = {}, onNewContainer = noop, showNavigation = !detailShown) { rail ->
        HomeScreen(state, onOpenTerminal = noop, onOpenDesktop = noop, onConfigureDesktop = noop, onUpgrade = noop,
            onRollback = noop, onSwitch = noop, onRefresh = noop, newInList = !rail, onDetailShown = { detailShown = it },
            initialDetail = detail, initialTab = tab, free = FREE)
    }
}

/** Phone: the list. Tablet: the list beside the selected container. */
@PhonePreviews @TabletPreview
@Composable
fun HomeInstalledPreview() = Home(Fixtures.homeInstalled)

@PhonePreviews @TabletPreview
@Composable
fun HomeContainersPreview() = Home(Fixtures.homeContainers)

/** Android closed a container while Selkie was in the background: what ended, and why it happens. */
@PhonePreviews
@Composable
fun HomeKilledPreview() = PreviewFrame {
    SectionScaffold(Section.Containers, onSection = {}, onNewContainer = noop) { rail ->
        HomeScreen(Fixtures.homeContainers, onOpenTerminal = noop, onOpenDesktop = noop, onConfigureDesktop = noop,
            onUpgrade = noop, onRollback = noop, onSwitch = noop, onRefresh = noop, newInList = !rail, free = FREE,
            listNote = {
                ClosedNotices(listOf(Closed("default", at = 0L, desktop = true, terminals = 2,
                    cause = ClosedCause.ChildProcesses, logTail = "gnome-shell: Exiting\n")),
                    phantomRestricted = true, batteryLimited = true, onDismiss = {}, onStartAgain = {},
                    onFixPhantom = noop, onBattery = noop, time = { "14:02" })
            })
    }
}

/** A foldable open like a book: the list and the container on either side of the canvas's 24dp hinge. */
@Preview(name = "fold-book", device = "spec:width=840dp,height=700dp", showBackground = true)
@Preview(name = "fold-book-dark", device = "spec:width=840dp,height=700dp", showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun HomeBookPreview() = PreviewFrame {
    CompositionLocalProvider(LocalFold provides Fold(vertical = true, start = 408.dp, end = 432.dp, halfOpened = false)) {
        HomeSection(Fixtures.homeContainers)
    }
}

@PhonePreviews
@Composable
fun HomeOverviewPreview() = Home(Fixtures.homeInstalled, detail = true)

@PhonePreviews
@Composable
fun HomeOverviewOtherDesktopPreview() = Home(Fixtures.homeContainers, detail = true)

@PhonePreviews
@Composable
fun HomeUpdatesPreview() = Home(Fixtures.homeInstalled, detail = true, tab = ContainerTab.Updates)

@PhonePreviews
@Composable
fun HomeUpdateAvailablePreview() = Home(Fixtures.homeInstalled.let { s ->
    s.copy(news = mapOf(s.status!!.current!!.imageRef to io.github.keplersj.selkie.service.ImageNews(
        io.github.keplersj.selkie.engine.Published("sha256:" + "b".repeat(64), 2_430_000_000, "2026-11-18T06:00:00Z"),
        checkedAt = 1_795_000_000_000)))
}, detail = true, tab = ContainerTab.Updates)

@PhonePreviews @TabletPreview
@Composable
fun HomeAppsPreview() = Home(Fixtures.homeApps, detail = true, tab = ContainerTab.Apps)

@PhonePreviews
@Composable
fun AppSheetPreview() = PreviewFrame { AppSheetContent("default", Fixtures.textEditor, onOpen = {}, onPin = {}, onInside = {}) }

@Preview(name = "Phone app starting", widthDp = 412, heightDp = 732)
@Composable
fun AppStartingPreview() = PreviewFrame {
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize(), androidx.compose.ui.Alignment.Center) {
        AppStarting("Text Editor", "default", AppStartStep.Services)
    }
}

@Preview(name = "Phone app controls", widthDp = 412, heightDp = 300)
@Composable
fun AppPillPreview() = PreviewFrame { AppPill("Text Editor", "default", {}, {}, {}) }

@PhonePreviews @TabletPreview
@Composable
fun HomeSettingsPreview() = Home(Fixtures.homeSettings, detail = true, tab = ContainerTab.Settings)

@PhonePreviews
@Composable
fun HomeInsecurePreview() = Home(Fixtures.homeInsecure, detail = true)

@PhonePreviews @TabletPreview
@Composable
fun HomeEmptyPreview() = Home(Fixtures.homeEmpty)

@PhonePreviews
@Composable
fun HomeErrorPreview() = Home(Fixtures.homeError)

// --- New container and change image ---

/** The published Pinniped OS images as if droidc couldn't verify them, so Bluefin LTS is preselected. */
private val unsignedVariants = ImageCatalog.tuned.map { it.copy(signed = false) }

@PhonePreviews @TabletPreview
@Composable
fun NewContainerPreview() = PreviewFrame {
    NewContainerScreen(existing = listOf("default"), onCreate = { _, _, _, _ -> }, onClose = noop, free = 96_636_764_160,
        device = deviceClassForWidth(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp))
}

@PhonePreviews @TabletPreview
@Composable
fun NewContainerUnsignedPreview() = PreviewFrame {
    NewContainerScreen(existing = listOf("default"), onCreate = { _, _, _, _ -> }, onClose = noop, free = 96_636_764_160,
        device = deviceClassForWidth(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp),
        variants = unsignedVariants)
}

@PhonePreviews
@Composable
fun NewContainerMobileDataPreview() = PreviewFrame {
    NewContainerScreen(existing = listOf("default"), onCreate = { _, _, _, _ -> }, onClose = noop, free = 96_636_764_160,
        initialName = "work", device = DeviceClass.Phone, metered = true, connected = true,
        sizes = mapOf(PinnipedOs.droidcRef("monk") to 412_000_000L, PinnipedOs.droidcRef("harbor") to 1_900_000_000L))
}

@PhonePreviews
@Composable
fun FirstContainerPreview() = PreviewFrame {
    NewContainerScreen(existing = emptyList(), initialName = "default", onCreate = { _, _, _, _ -> }, onClose = noop,
        free = 48_318_382_080, device = DeviceClass.Phone)
}

@PhonePreviews @TabletPreview
@Composable
fun ChangeImagePreview() = PreviewFrame {
    ChangeImageScreen("default", Images.BLUEFIN, onChange = { _, _, _ -> }, onBack = noop,
        device = deviceClassForWidth(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp))
}

@PhonePreviews
@Composable
fun ChangeImageCustomPreview() = PreviewFrame {
    ChangeImageScreen("dev", "ghcr.io/example/my-bootc:latest", onChange = { _, _, _ -> }, onBack = noop,
        device = DeviceClass.Phone)
}

// --- Desktop session settings (DesktopScreen itself needs a live SessionService) ---

@PhonePreviews
@Composable
fun SessionConfigNonePreview() = PreviewFrame {
    SessionConfigScreen(Fixtures.noSession, onSave = { _, _, _, _, _, _ -> }, onClear = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun SessionConfigOverridePreview() = PreviewFrame {
    SessionConfigScreen(Fixtures.gnome.copy(source = "override",
        services = listOf(listOf("pipewire"), listOf("wireplumber"))),
        onSave = { _, _, _, _, _, _ -> }, onClear = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun SessionsPhonePreview() = PreviewFrame {
    val pick = SessionPick(formFactor = "phone")
    SessionsScreen("pocket", Fixtures.pocketSessions, pick,
        current = SessionChoice.choose(Fixtures.pocketSessions, null, pick), running = null,
        onChoose = {}, onChooseByDevice = {}, onAddOwn = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun SessionsChosenRunningPreview() = PreviewFrame {
    val pick = SessionPick(formFactor = "phone", chosen = "plasma")
    SessionsScreen("pocket", Fixtures.pocketSessions, pick,
        current = SessionChoice.choose(Fixtures.pocketSessions, null, pick), running = "Phosh",
        onChoose = {}, onChooseByDevice = {}, onAddOwn = noop, onBack = noop)
}

// --- Progress ---

@Composable
private fun Progress(op: Operation) = PreviewFrame {
    ProgressScreen(op, noop, {}, {}, noop, free = 10_093_173_145, onChooseImage = {}, onCleanUp = {})
}

@PhonePreviews @TabletPreview
@Composable
fun ProgressDownloadingPreview() = Progress(Fixtures.downloading)

@PhonePreviews
@Composable
fun ProgressUnpackingPreview() = Progress(Fixtures.unpacking)

@PhonePreviews
@Composable
fun ProgressWaitingForWifiPreview() = Progress(Operation.Running(OpKind.SWITCH, Images.BLUEFIN, Operation.WAITING,
    message = "Waiting for Wi-Fi"))

@PhonePreviews
@Composable
fun ProgressOwnershipPreview() = Progress(Fixtures.ownership)

@PhonePreviews
@Composable
fun ProgressSignatureFailedPreview() = Progress(Fixtures.signatureFailed)

@PhonePreviews
@Composable
fun ProgressUpdateSignatureFailedPreview() = Progress(Fixtures.signatureFailed.copy(kind = OpKind.UPGRADE, ref = Images.BLUEFIN,
    error = DroidcError(ErrorKind.SIGNATURE, "identity does not match policy: certificate subject")))

@PhonePreviews
@Composable
fun ProgressStorageFailedPreview() = Progress(Fixtures.storageFailed)

@PhonePreviews
@Composable
fun ProgressNetworkFailedPreview() = Progress(Fixtures.networkFailed)

@PhonePreviews
@Composable
fun ProgressDonePreview() = Progress(Fixtures.done)

@PhonePreviews
@Composable
fun ProgressCancelledPreview() = Progress(Fixtures.cancelled)

// --- Phantom process setup ---

@PhonePreviews
@Composable
fun PhantomRestrictedPreview() = PreviewFrame { PhantomScreen(stillRestricted = true, onRecheck = noop, onContinueAnyway = noop, developer = true, manufacturer = "Google") }

@PhonePreviews
@Composable
fun PhantomUnverifiedPreview() = PreviewFrame {
    PhantomScreen(stillRestricted = true, unverified = true, onRecheck = noop, onContinueAnyway = noop, developer = false, manufacturer = "samsung")
}

// --- About ---

@PhonePreviews
@Composable
fun AboutPreview() = PreviewFrame {
    AboutContent(version = "0.1.0-mvp.1", selkieCommit = "d2bb4a4", droidcRef = "95fa9c3",
        droidc = "droidc 0.4.2 (3e1c9ab)", proot = "proot 5.4.0-selkie.2",
        platform = """{"os":"android","arch":"aarch64","kernel":"6.6.30","page_size":4096}""",
        onOpenSource = noop, onBack = noop)
}

// --- Terminal chrome (the TerminalView itself needs a live session, so a placeholder stands in) ---

private val previewTabs = listOf(
    TerminalTab("default", "bash", home = true),
    TerminalTab("default", "htop", home = true),
    TerminalTab("dev", "bash", home = false),
)

@Composable
private fun Terminal(error: String? = null, rootAsker: String? = null) = TerminalLayout(
    tabs = previewTabs, selected = 0, onSelect = {}, onBack = noop, onNew = noop, onClose = noop, onPaste = noop,
    onShowKeyboard = noop, error = error, ctrlOn = true, altOn = false, onCtrl = noop, onAlt = noop, send = {},
    appCursor = { false }, rootAsker = rootAsker,
) { m ->
    val t = SelkieTheme.terminal
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = t.accent)) { append("kepler@default") }
            append(":"); withStyle(SpanStyle(color = t.dim)) { append("~") }; append("$ brew install ripgrep\n")
            withStyle(SpanStyle(color = t.dim)) { append("/home/linuxbrew/.linuxbrew/Cellar/ripgrep/14.1.1: 14 files, 6.2MB\n") }
            withStyle(SpanStyle(color = t.accent)) { append("kepler@default") }
            append(":"); withStyle(SpanStyle(color = t.dim)) { append("~") }; append("$ ▊")
        },
        color = t.foreground, style = MonoStyle, modifier = m.padding(horizontal = 10.dp, vertical = 12.dp),
    )
}

@PhonePreviews @TabletPreview
@Composable
fun TerminalChromePreview() = PreviewFrame { Terminal() }

@Preview(name = "phone", device = "spec:width=411dp,height=891dp", showBackground = true)
@Composable
fun TerminalErrorPreview() = PreviewFrame { Terminal(error = "proot exited with status 1") }

/** A foldable bent like a laptop: the hinge runs across at the canvas's 338 to 362dp. */
@Preview(name = "fold-tabletop", device = "spec:width=840dp,height=700dp", showBackground = true)
@Preview(name = "fold-tabletop-dark", device = "spec:width=840dp,height=700dp", showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun TerminalTabletopPreview() = PreviewFrame {
    CompositionLocalProvider(LocalFold provides Fold(vertical = false, start = 338.dp, end = 362.dp, halfOpened = true)) {
        Terminal()
    }
}

// --- Shared components (the redesign's building blocks) ---

@OptIn(ExperimentalLayoutApi::class)
@PhonePreviews
@Composable
fun ComponentsPreview() = PreviewFrame {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Containers", style = MaterialTheme.typography.displaySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ContainerMark("default")
            ContainerMark("dev", style = MarkStyle.Tertiary)
            ContainerMark("scratch", style = MarkStyle.Neutral)
            Mark(style = MarkStyle.Tertiary) { androidx.compose.material3.Icon(SelkieIcons.Root, null) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip("Running", tone = ChipTone.Ok)
            StatusChip("GNOME desktop", tone = ChipTone.Secondary)
            StatusChip("Unsigned image", tone = ChipTone.Bad, icon = SelkieIcons.Warn)
            StatusChip("Stopped")
            PlannedChip()
        }
        SectionTitle("Versions on this device")
        Group {
            GroupItem("In use", supporting = "Nov 12 · 4f9c2a7be1d0",
                leading = { androidx.compose.material3.Icon(SelkieIcons.Check, null) })
            GroupItem("Previous", supporting = "Oct 30 · 9a1e77c0d4b2", onClick = {},
                trailing = { androidx.compose.material3.Icon(SelkieIcons.Chevron, null) })
            DetailItem("Image", Images.BLUEFIN, mono = true)
        }
        SelkieCard(tone = CardTone.Tertiary) {
            Text("Update available", style = MaterialTheme.typography.titleMedium)
            MutedText("Bluefin LTS has a newer version. Its signature is checked before anything is downloaded.")
        }
        ProgressTrack(0.58f)
    }
}

// --- Desktop controls (Tablet-Desktop), over a stand-in for the guest's desktop ---

@Composable
private fun DesktopControlsFrame(size: Pair<Int, Int>?) = SelkieTheme(dark = true, dynamicColor = false) {
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF101418))) {
        DesktopControls("default", size, onSuper = noop, onKeyboard = noop, onEsc = noop, onTerminal = noop,
            onBack = noop, onStop = noop, onHide = noop)
    }
}

@TabletPreview
@Composable
fun DesktopControlsTabletPreview() = DesktopControlsFrame(1280 to 800)

@Preview(name = "phone-landscape", device = "spec:width=891dp,height=411dp", showBackground = true)
@Preview(name = "phone-portrait", device = "spec:width=411dp,height=891dp", showBackground = true)
@Composable
fun DesktopControlsPhonePreview() = DesktopControlsFrame(null)

/** The desktop once its controls have gone: only the tab that brings them back. */
@Preview(name = "phone-portrait", device = "spec:width=411dp,height=891dp", showBackground = true)
@Composable
fun DesktopControlsHiddenPreview() = SelkieTheme(dark = true, dynamicColor = false) {
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF101418))) {
        DesktopControlsLayer(remember { DesktopControlsState(showing = false) }, onLeave = noop) {}
    }
}

@PhonePreviews
@Composable
fun StopDesktopDialogPreview() = PreviewFrame { StopDesktopDialog("default", onDismiss = noop, onConfirm = noop) }

@PhonePreviews
@Composable
fun SwitchSessionDialogPreview() = PreviewFrame {
    SwitchSessionDialog("pocket", Fixtures.pocketSessions, "phone", current = "sm.puri.Phosh",
        onDismiss = noop, onSwitch = {})
}

/** A fold opened under Phosh: Plasma Desktop is made for a tablet. */
@PhonePreviews @TabletPreview
@Composable
fun ReshapeDialogPreview() = PreviewFrame {
    ReshapeDialog(Reshape("pocket", "tablet", "Phosh", Fixtures.pocketSessions.first { it.id == "plasma" }),
        onKeep = {}, onSwitch = noop)
}

/** A display plugged in under Phosh, with Plasma Desktop made for one. */
@PhonePreviews
@Composable
fun DisplayDialogPreview() = PreviewFrame {
    DisplayDialog("pocket", "Phosh", Fixtures.pocketSessions.first { it.id == "plasma" }, onLater = noop, onChoose = { _, _ -> })
}

@PhonePreviews @TabletPreview
@Composable
fun ShapeSettingsPreview() = PreviewFrame {
    ShapeSettingsContent(io.github.keplersj.selkie.engine.OnShapeChange.Ask, kept = listOf("work"), onSessions = noop,
        onChoose = {}, onBack = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun TerminalSettingsPreview() = PreviewFrame {
    TerminalSettingsContent(TerminalSettings.DEFAULT_SIZE, TerminalSettings.defaultKeys,
        onSize = {}, onKeys = {}, onBack = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun StoragePreview() = PreviewFrame {
    StorageContent(granted = false, settingsPage = true,
        settings = io.github.keplersj.selkie.storage.StorageSettings(extra = listOf(
            io.github.keplersj.selkie.engine.Bind("/storage/emulated/0/Projects", "/mnt/projects"))),
        volumes = listOf(
            io.github.keplersj.selkie.storage.AndroidVolume("/storage/emulated/0", "Internal shared storage", primary = true, removable = false),
            io.github.keplersj.selkie.storage.AndroidVolume("/storage/1234-ABCD", "SD card", primary = false, removable = true, uuid = "1234-ABCD")),
        onAllow = noop, onChange = {}, onBack = noop)
}

/** What a phone on Wi-Fi and its charger shows under `/run/android`. */
private val androidStateFixture: Map<String, String?> =
    io.github.keplersj.selkie.link.AndroidState.battery(level = 82, scale = 100,
        status = android.os.BatteryManager.BATTERY_STATUS_CHARGING, health = android.os.BatteryManager.BATTERY_HEALTH_GOOD,
        temperatureTenths = 312, plugged = android.os.BatteryManager.BATTERY_PLUGGED_USB, timeToFullMs = 1_860_000) +
    io.github.keplersj.selkie.link.AndroidState.powerSaver(false) +
    io.github.keplersj.selkie.link.AndroidState.haptics +
    io.github.keplersj.selkie.link.AndroidState.thermal(android.os.PowerManager.THERMAL_STATUS_NONE) +
    io.github.keplersj.selkie.link.AndroidState.network(
        io.github.keplersj.selkie.link.NetworkState.of(validated = true, portal = false, notMetered = true, wifi = true),
        signalDbm = -58) +
    io.github.keplersj.selkie.link.AndroidState.display(brightness = 96, rotation = 0, refreshRate = 120f, hdr = true,
        densityDpi = 420, cutout = true) +
    io.github.keplersj.selkie.link.AndroidState.doNotDisturb(android.app.NotificationManager.INTERRUPTION_FILTER_ALL) +
    io.github.keplersj.selkie.link.AndroidState.REFUSED.associateWith { null }

@PhonePreviews @TabletPreview
@Composable
fun AndroidStatePreview() = PreviewFrame {
    AndroidStateContent(container = "default", shared = true, values = androidStateFixture, onBack = noop)
}

@PhonePreviews
@Composable
fun AndroidStateUnsignedPreview() = PreviewFrame {
    AndroidStateContent(container = "default", shared = false, values = androidStateFixture, onBack = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun SpacePreview() = PreviewFrame {
    SpaceContent(
        use = io.github.keplersj.selkie.storage.StorageUse(
            containers = listOf(
                io.github.keplersj.selkie.storage.ContainerUse("default", yourFiles = 6_657_199_308, system = 3_865_470_566, versions = 2),
                io.github.keplersj.selkie.storage.ContainerUse("work", yourFiles = 1_503_238_553, system = 5_046_586_572, versions = 1)),
            downloads = 1_288_490_188, linked = 912_680_550),
        freeBytes = 103_079_215_104, cleaning = false, cleanError = null,
        onCleanUp = noop, onOpenContainer = {}, onBack = noop, kept = Fixtures.keptVersions)
}

@PhonePreviews
@Composable
fun SpaceMeasuringPreview() = PreviewFrame {
    SpaceContent(use = null, freeBytes = 103_079_215_104, cleaning = false, cleanError = null,
        onCleanUp = noop, onOpenContainer = {}, onBack = noop)
}

// --- Images, Activity and Settings ---

@Composable
private fun InSection(section: Section, content: @Composable (rail: Boolean) -> Unit) = PreviewFrame {
    SectionScaffold(section, onSection = {}, onNewContainer = noop, content = content)
}

/** Two containers share Bluefin LTS; the selected one runs CentOS, installed without a signature check. */
private val imagesState = Fixtures.homeContainers.copy(containers = Fixtures.homeContainers.containers +
    ContainerInfo("work", current = ContainerDeployment("d4", Images.BLUEFIN)))

@PhonePreviews @TabletPreview
@Composable
fun ImagesPreview() = InSection(Section.Images) { rail -> ImagesScreen(imagesState, rail, onNewContainer = {}, onCleanUp = {}) }

@PhonePreviews
@Composable
fun ImagesDownloadedPreview() = InSection(Section.Images) { rail ->
    ImagesScreen(imagesState.copy(canPull = true, pulled = listOf(io.github.keplersj.selkie.engine.Pulled(
        "ghcr.io/pinniped-os/monk:latest", "sha256:" + "ab".repeat(32), 412_000_000, "https://github.com/pinniped-os/monk/.github/workflows/build.yml@refs/heads/main"))),
        rail, onNewContainer = {}, onCleanUp = {})
}

@PhonePreviews
@Composable
fun ImagesEmptyPreview() = InSection(Section.Images) { rail -> ImagesScreen(Fixtures.homeEmpty, rail, onNewContainer = {}, onCleanUp = {}) }

private const val HISTORY_AT = 0L
private val activityState = Fixtures.homeInstalled.copy(sessions = listOf(
    SessionInfo("1", "bash", true), SessionInfo("2", "htop", true), SessionInfo("3", "kepler@dev: ~/src", true, container = "dev")))

@Composable
private fun Activity(state: ServiceState) = InSection(Section.Activity) { rail ->
    ActivityScreen(state, rail, onReturnToDesktop = {}, onStopDesktop = noop, onOpenTerminal = {}, onStopAll = noop,
        onDismissDesktopError = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun ActivityPreview() = Activity(activityState)

@PhonePreviews
@Composable
fun ActivityTasksPreview() = Activity(activityState.copy(
    operation = io.github.keplersj.selkie.service.Operation.Running(io.github.keplersj.selkie.service.OpKind.SWITCH, Images.BLUEFIN,
        "download", 2_200_000_000, 3_800_000_000, "bytes", container = "work", creating = true),
    history = listOf(
        io.github.keplersj.selkie.service.HistoryEntry(HISTORY_AT, "Couldn't create lab", "the signature check failed", false),
        io.github.keplersj.selkie.service.HistoryEntry(HISTORY_AT, "Android closed default", "while Selkie was in the background", false),
        io.github.keplersj.selkie.service.HistoryEntry(HISTORY_AT, "Created dev", "", true))))

@PhonePreviews
@Composable
fun ActivityEmptyPreview() = Activity(Fixtures.homeEmpty)

private val sudoRequest = io.github.keplersj.selkie.service.RootRequest(1, "default", "sudo",
    listOf("dnf", "install", "-y", "htop"), "/var/home/kepler", from = "bash", program = "/usr/bin/dnf")

@PhonePreviews
@Composable
fun ActivityRootRequestPreview() = Activity(activityState.copy(rootRequests = listOf(sudoRequest)))

@PhonePreviews @TabletPreview
@Composable
fun RootRequestPreview() = PreviewFrame {
    RootRequestScreen(sudoRequest, image = "Bluefin LTS", waiting = 0, onAnswer = {}, awake = true)
}

@PhonePreviews @TabletPreview
@Composable
fun CameraAskPreview() = PreviewFrame {
    CameraAskScreen("default", image = "Bluefin LTS", onAnswer = {}, awake = true)
}

private fun portalAsk(r: PortalAsks.Request) = PortalAsks.Question(r, "default", "Bluefin LTS")

/** In an image with no desktop's portal: an app wants to know where the device is. */
@PhonePreviews
@Composable
fun PortalAskLocationPreview() = PreviewFrame {
    PortalAskScreen(portalAsk(PortalAsks.Access("1", "org.gnome.Maps", PortalAsks.What.Location)), onReply = {}, awake = true)
}

@PhonePreviews
@Composable
fun PortalAskWallpaperPreview() = PreviewFrame {
    PortalAskScreen(portalAsk(PortalAsks.Access("1", null, PortalAsks.What.Wallpaper)), onReply = {}, awake = true)
}

@PhonePreviews @TabletPreview
@Composable
fun PortalAskOpenWithPreview() = PreviewFrame {
    PortalAskScreen(portalAsk(PortalAsks.ChooseApp("1", "com.slack.Slack",
        listOf(PortalAsks.AppChoice("org.gnome.Papers", "Papers"), PortalAsks.AppChoice("org.libreoffice.LibreOffice.draw", "LibreOffice Draw")),
        last = "org.gnome.Papers", opens = "report.pdf")), onReply = {}, awake = true)
}

@PhonePreviews
@Composable
fun RootRequestUnnamedPreview() = PreviewFrame {
    RootRequestScreen(sudoRequest.copy(via = "pkexec", argv = listOf("/usr/libexec/helper"), from = null,
        program = "/usr/libexec/helper", cwd = "/"), image = null, waiting = 2, onAnswer = {}, awake = true)
}

@PhonePreviews
@Composable
fun ActivityDesktopFailedPreview() = Activity(Fixtures.homeEmpty.copy(
    desktop = DesktopState.Failed("gnome-shell exited with status 1", "")))

@Composable
private fun SettingsSection(phantom: PhantomProcessCheck.State, suFound: Boolean, notifications: Boolean = true) =
    InSection(Section.Settings) { rail ->
        SettingsContent(rail, phantom, notifications, usedBytes = 19_756_849_152, freeBytes = FREE, suFound = suFound, rootConfirm = false,
            debugLogs = false, version = "0.2.0", onPhantomHelp = noop, onNotificationSettings = noop, onAbout = noop,
            tileContainer = "default", integration = "Connected")
    }

@PhonePreviews @TabletPreview
@Composable
fun SettingsPreview() = SettingsSection(PhantomProcessCheck.State.OK, suFound = false)

@PhonePreviews
@Composable
fun SettingsRestrictedPreview() = SettingsSection(PhantomProcessCheck.State.RESTRICTED, suFound = true, notifications = false)

@PhonePreviews
@Composable
fun TerminalRootPreview() = PreviewFrame { Terminal(rootAsker = "sudo") }

@PhonePreviews @TabletPreview
@Composable
fun LogsPreview() = PreviewFrame {
    LogsContent("default", io.github.keplersj.selkie.service.ContainerLogs.Tab.Session,
        text = listOf("compositor: 390x844 at 3.0", "user-services: 14 units started", "portal: file chooser ready",
            "media: session registered", "gnome-shell: logging out", "gnome-session: all clients ended",
            "session exited with status 0").joinToString("\n"),
        onTab = {}, onCopy = noop, onShare = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun LogsEmptyPreview() = PreviewFrame {
    LogsContent("default", io.github.keplersj.selkie.service.ContainerLogs.Tab.Engine, text = "",
        onTab = {}, onCopy = noop, onShare = noop, onBack = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun SessionEndedPreview() = PreviewFrame {
    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black),
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        SessionEndedCard("GNOME", "default", at = 1_763_474_520_000,
            logTail = "gnome-shell: logging out\ngnome-session: all clients ended\nsession exited with status 0",
            terminals = 2, canChoose = true, onStartAgain = noop, onChoose = noop, onShowLog = noop, onBack = noop,
            zone = java.time.ZoneOffset.UTC)
    }
}

@PhonePreviews @TabletPreview
@Composable
fun TransferPreview() = PreviewFrame {
    TransferContent(
        missing = listOf(io.github.keplersj.selkie.transfer.ContainerMemo.Entry("work", Images.CENTOS)),
        use = listOf(io.github.keplersj.selkie.storage.ContainerUse("default", yourFiles = 6_657_199_308, system = 3_865_470_566, versions = 2)),
        onCreateAgain = {}, onForget = {}, onBack = noop,
        backups = listOf(BackupRow("default", "Your files: 6.2 GB", enabled = true),
            BackupRow("work", "Your files: 840 MB", enabled = true),
            BackupRow("dev", "Your files: 1.1 GB · running", enabled = false)))
}

@PhonePreviews @TabletPreview
@Composable
fun ExportPreview() = PreviewFrame {
    ExportContent("default", files = 6_657_199_308, free = 103_079_215_104, running = true, system = false,
        onSystem = {}, onSave = {}, onBack = noop)
}

@PhonePreviews
@Composable
fun ExportCopyingPreview() = PreviewFrame {
    ExportContent("default", files = 6_657_199_308, free = 103_079_215_104, running = false, system = true,
        onSystem = {}, onSave = {}, onBack = noop,
        copying = io.github.keplersj.selkie.transfer.Copying("Backing up default", 2_147_483_648, 6_657_199_308))
}

@PhonePreviews @TabletPreview
@Composable
fun ImageDetailPreview() = PreviewFrame {
    ImageDetailContent(
        ImageEntry(Images.BLUEFIN, "Bluefin LTS", listOf("default", "work"), "Signed by projectbluefin", unsigned = false),
        publisher = io.github.keplersj.selkie.trust.Publishers.Entry("ghcr.io/projectbluefin/bluefin-lts",
            keyless = io.github.keplersj.selkie.trust.Publishers.Keyless("https://token.actions.githubusercontent.com")),
        use = mapOf(
            "default" to io.github.keplersj.selkie.storage.ContainerUse("default", yourFiles = 6_657_199_308, system = 3_865_470_566, versions = 2),
            "work" to io.github.keplersj.selkie.storage.ContainerUse("work", yourFiles = 1_000_000, system = 1_932_735_283, versions = 1)),
        enabled = true, onOpenContainer = {}, onNewContainer = noop, onPublishers = noop, onBack = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun ContainerAccessPreview() = PreviewFrame {
    ContainerAccessContent("default", io.github.keplersj.selkie.trust.TrustLevel.Trusted, lowering = emptyList(),
        chosen = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location),
        granted = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location),
        onIntegrations = noop, onPermissions = noop, onStorage = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun ContainerAccessUnsignedPreview() = PreviewFrame {
    ContainerAccessContent("default", io.github.keplersj.selkie.trust.TrustLevel.Unsigned, lowering = listOf("work"),
        chosen = emptySet(), granted = emptySet(), onIntegrations = noop, onPermissions = noop, onStorage = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun OpenWithSendBackPreview() = PreviewFrame {
    io.github.keplersj.selkie.SendBack("notes.md", "default", problem = null, onSave = noop, onKeep = noop)
}

@PhonePreviews
@Composable
fun OpenWithPreview() = PreviewFrame {
    OpenWithContent(name = "meeting-notes.md", kind = "text/markdown",
        targets = listOf(
            OpenWithTarget("default", AppEntry(id = "org.gnome.TextEditor.desktop", name = "Text Editor", comment = "Edit text files")),
            OpenWithTarget("default", AppEntry(id = "dev.zed.Zed.desktop", name = "Zed", genericName = "Code editor"))),
        busy = false, problem = null, onOpen = {}, onOpenSelkie = noop, onDone = noop,
        line = "meeting-notes.md · 4 KB · from Files", defaults = mapOf("default" to "org.gnome.TextEditor.desktop"),
        running = { it.app.name == "Text Editor" }, always = false)
}

@PhonePreviews
@Composable
fun SharePreview() = PreviewFrame {
    ShareContent(what = "3 photos", targets = listOf(ShareTarget("default", "Pictures"), ShareTarget("work", "Pictures")),
        busy = false, result = null, onSave = {}, onOpenSelkie = noop, onDone = noop,
        line = "3 photos · 11 MB · from Gallery",
        apps = listOf(OpenWithTarget("default", AppEntry(id = "org.gnome.Loupe.desktop", name = "Image Viewer"))))
}

@PhonePreviews
@Composable
fun ShareNonePreview() = PreviewFrame {
    ShareContent(what = "1 file", targets = emptyList(), busy = false, result = null, onSave = {}, onOpenSelkie = noop, onDone = noop)
}

@PhonePreviews @TabletPreview
@Composable
fun PublishersPreview() = PreviewFrame {
    val p = io.github.keplersj.selkie.trust.Publishers
    val entries = listOf(
        io.github.keplersj.selkie.trust.Publishers.Entry("ghcr.io/projectbluefin/bluefin-lts", keyless = io.github.keplersj.selkie.trust.Publishers.Keyless("https://token.actions.githubusercontent.com")),
        io.github.keplersj.selkie.trust.Publishers.Entry("ghcr.io/ublue-os/*", keys = listOf("k")),
        io.github.keplersj.selkie.trust.Publishers.Entry("ghcr.io/pinniped-os/*", keys = listOf("k")),
        io.github.keplersj.selkie.trust.Publishers.Entry("quay.io/pocketblue/*", keys = listOf("k")))
    val users = mapOf(Images.BLUEFIN to listOf("default"), Images.CENTOS to listOf("work"))
    PublishersContent(p.view(entries, users.keys.toList()), users, onIntegrations = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun StateAccessPreview() = PreviewFrame {
    StateAccessContent(
        chosen = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location, io.github.keplersj.selkie.link.AndroidState.Access.PhoneStatus),
        granted = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location), lowered = false,
        onChange = { _, _, _ -> }, onBack = noop)
}

@PhonePreviews
@Composable
fun SpecialAccessPreview() = PreviewFrame {
    SpecialAccessContent(brightness = false, files = true, connected = true, onBrightness = noop, onFiles = noop, onBack = noop)
}

private val trustedPair = listOf(Trust.Member("default", true, signer = "ghcr.io/projectbluefin"),
    Trust.Member("scratch", true, signer = "ghcr.io/pinniped-os"))

@PhonePreviews @TabletPreview
@Composable
fun IntegrationsPreview() = PreviewFrame {
    IntegrationsContent(trustedPair, Trust.Choices(group = true), loaded = true,
        onConnect = { _, _ -> }, onOpenContainer = {}, onBack = noop)
}

/** Canvas: Phone-Integrations-Root. Every container sealed off in root mode, each on its own. */
@PhonePreviews
@Composable
fun IntegrationsRootPreview() = PreviewFrame {
    IntegrationsContent(listOf(Trust.Member("default", true, root = true), Trust.Member("scratch", true, root = true),
        Trust.Member("dev", false, root = true)), Trust.Choices(root = setOf("default")), loaded = true,
        onConnect = { _, _ -> }, onOpenContainer = {}, onBack = noop)
}

/** Canvas: Phone-SpecialAccess, with a sealed-off container given Android's notifications. */
@PhonePreviews
@Composable
fun SpecialAccessRootPreview() = PreviewFrame {
    SpecialAccessContent(brightness = true, files = false, connected = true, onBrightness = noop, onFiles = noop, onBack = noop,
        eligible = listOf("default"), notified = "default", notificationAccess = true)
}

/** Canvas: Phone-Permission-Root, the camera's question. */
@PhonePreviews
@Composable
fun CameraAskSealedPreview() = PreviewFrame { CameraAskScreen("default", "Bluefin LTS", onAnswer = {}, awake = true, sealed = true) }

/** Canvas: Phone-AppPerms-Root. */
@PhonePreviews
@Composable
fun ContainerAccessRootPreview() = PreviewFrame {
    ContainerAccessContent("default", io.github.keplersj.selkie.trust.TrustLevel.Connected, lowering = emptyList(),
        chosen = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location),
        granted = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location),
        onIntegrations = noop, onPermissions = noop, onStorage = noop, onBack = noop, sealed = true,
        onConnect = {}, off = setOf(io.github.keplersj.selkie.trust.Bridge.Clipboard),
        answered = mapOf(io.github.keplersj.selkie.link.AndroidState.Access.Microphone to "24 Nov"))
}

/** Canvas: Phone-Permission-Root. One sealed-off container's own answers. */
@PhonePreviews
@Composable
fun StateAccessRootPreview() = PreviewFrame {
    StateAccessContent(
        chosen = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location),
        granted = setOf(io.github.keplersj.selkie.link.AndroidState.Access.Location), lowered = false,
        onChange = { _, _, _ -> }, onBack = noop, sealed = "default")
}

@PhonePreviews
@Composable
fun IntegrationsUnsignedPreview() = PreviewFrame {
    IntegrationsContent(trustedPair + Trust.Member("dev", false), Trust.Choices(group = true), loaded = true,
        onConnect = { _, _ -> }, onOpenContainer = {}, onBack = noop)
}

@PhonePreviews
@Composable
fun ConnectDialogPreview() = PreviewFrame {
    ConnectDialog(listOf("default", "scratch"), root = false, onConnect = noop, onDismiss = noop)
}

@PhonePreviews
@Composable
fun SignerChangedDialogPreview() = PreviewFrame {
    SignerChangedDialog(Trust.SignerChange("default", "ghcr.io/projectbluefin", "ghcr.io/ublue-os"), onReview = noop, onDismiss = noop)
}

@PhonePreviews
@Composable
fun UnsignedLowersDialogPreview() = PreviewFrame {
    UnsignedDialog("CentOS Stream 10", onConfirm = noop, onDismiss = noop, lowers = listOf("default", "scratch"),
        ref = "quay.io/centos-bootc/centos-bootc:stream10", container = "dev")
}

@PhonePreviews
@Composable
fun TileDialogPreview() = PreviewFrame {
    TileDialog(containers = listOf("default", "work"), chosen = "default", canAdd = true,
        onChoose = {}, onAdd = noop, onDismiss = noop)
}

// --- Settings: Engine ---

private const val ENGINE_DIGEST = "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

@Composable
private fun EngineSettingsFrame(status: io.github.keplersj.selkie.engine.EngineStatus) = PreviewFrame {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        EngineSection(status, formatTime = { "Dec 5, 9:30 AM" })
    }
}

@PhonePreviews
@Composable
fun SettingsEngineWaitingPreview() = EngineSettingsFrame(io.github.keplersj.selkie.engine.EngineStatus(
    updates = io.github.keplersj.selkie.engine.EngineStatus.Updates.On,
    running = io.github.keplersj.selkie.engine.EngineStatus.Running("0.10.0", "438b052" + "0".repeat(33), null),
    pending = io.github.keplersj.selkie.engine.EngineStatus.Pending("0.11.0", "31821a3" + "0".repeat(33), ENGINE_DIGEST,
        setOf(io.github.keplersj.selkie.engine.EngineBlocker.TERMINALS, io.github.keplersj.selkie.engine.EngineBlocker.DESKTOP)),
    lastCheck = io.github.keplersj.selkie.engine.EngineStore.CheckRecord(0L, io.github.keplersj.selkie.engine.EngineStore.CheckKind.STAGED, "0.11.0"),
    bad = emptyList()))

@PhonePreviews
@Composable
fun SettingsEngineBadPreview() = EngineSettingsFrame(io.github.keplersj.selkie.engine.EngineStatus(
    updates = io.github.keplersj.selkie.engine.EngineStatus.Updates.On,
    running = io.github.keplersj.selkie.engine.EngineStatus.Running("0.11.0", "31821a3" + "0".repeat(33), ENGINE_DIGEST),
    pending = null,
    lastCheck = io.github.keplersj.selkie.engine.EngineStore.CheckRecord(0L, io.github.keplersj.selkie.engine.EngineStore.CheckKind.FAILED, "registry unreachable"),
    bad = listOf(io.github.keplersj.selkie.engine.EngineStore.BadEngine("sha256:" + "f".repeat(64), "0.10.1",
        "Engine did not report a supported host-link protocol"))))

@PhonePreviews
@Composable
fun SettingsEnginePlayPreview() = EngineSettingsFrame(io.github.keplersj.selkie.engine.EngineStatus(
    updates = io.github.keplersj.selkie.engine.EngineStatus.Updates.Off(io.github.keplersj.selkie.engine.EngineStatus.Why.PLAY_BUILD),
    running = io.github.keplersj.selkie.engine.EngineStatus.Running("0.10.0", "438b052" + "0".repeat(33), null),
    pending = null, lastCheck = null, bad = emptyList()))

// --- TV (TV-Home, TV-New, TV-Session) ---

/** A 1080p TV: 960x540dp at xhdpi, dark as TV launchers are. */
@Preview(name = "tv", device = "spec:width=960dp,height=540dp,dpi=320", showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_TELEVISION)
annotation class TvPreview

private val tvRemote = TvInputs(gamepad = true)

@Composable
private fun TvHomeFrame(state: ServiceState, inputs: TvInputs = tvRemote, now: Long = 0) = PreviewFrame {
    TvScaffold(Section.Containers, onSection = {}, inputs = inputs) {
        TvHome(state, onSelectContainer = {}, onOpenDesktop = noop, onOpenTerminal = noop, onStopDesktop = noop,
            onChangeImage = noop, onNewContainer = noop, inputs = inputs, clock = { now })
    }
}

@TvPreview
@Composable
fun TvHomePreview() = TvHomeFrame(Fixtures.homeContainers.copy(apps = Fixtures.tvApps, desktopStartedAt = 0),
    TvInputs(gamepad = true, keyboard = true), now = 42 * 60_000L)

/** The selected container has nothing for a TV; another one does. */
@TvPreview
@Composable
fun TvHomeOtherAppsPreview() = TvHomeFrame(Fixtures.homeContainers.copy(apps = Fixtures.tvApps.copy(apps = emptyList()), desktopStartedAt = 0,
    tvAppsOf = mapOf("default" to listOf(io.github.keplersj.selkie.service.TvAppRef("steam.desktop", "Steam Big Picture"),
        io.github.keplersj.selkie.service.TvAppRef("org.xbmc.kodi.desktop", "Kodi")))),
    TvInputs(gamepad = true, keyboard = true), now = 42 * 60_000L)

/** Nothing running: the selected container is featured with its terminal. */
@TvPreview
@Composable
fun TvHomeStoppedPreview() = TvHomeFrame(Fixtures.homeContainers.copy(sessions = emptyList(),
    desktop = DesktopState.Stopped, desktopContainer = null, graphical = Fixtures.noSession))

@TvPreview
@Composable
fun TvHomeEmptyPreview() = TvHomeFrame(Fixtures.homeEmpty, TvInputs())

@TvPreview
@Composable
fun TvImagesPreview() = PreviewFrame {
    TvScaffold(Section.Images, onSection = {}, inputs = tvRemote) {
        ImagesScreen(imagesState, rail = true, onNewContainer = {}, onCleanUp = {})
    }
}

@TvPreview
@Composable
fun TvPointerGatePreview() = PreviewFrame {
    TvPointerGate("GNOME", TvInputs(gamepad = true), onPair = noop, onOpenAnyway = noop)
}

/** An app that wants a pointer (Files), opened from the TV row with only a remote. */
@TvPreview
@Composable
fun TvPointerGateAppPreview() = PreviewFrame {
    TvPointerGate("GNOME", TvInputs(gamepad = true), onPair = noop, onOpenAnyway = noop, app = "Files")
}

@TvPreview
@Composable
fun TvNewContainerPreview() = PreviewFrame {
    TvNewContainerScreen(listOf("default"), onCreate = { _, _, _ -> }, inputs = tvRemote, free = FREE,
        arch = Arch.AARCH64)
}

/** With a keyboard and mouse connected, nothing is said to be missing. */
@TvPreview
@Composable
fun TvNewContainerInputsPreview() = PreviewFrame {
    TvNewContainerScreen(emptyList(), onCreate = { _, _, _ -> }, inputs = TvInputs(keyboard = true, pointer = true),
        free = FREE, arch = Arch.AARCH64)
}

// --- Car (parked-only) ---

@Preview(name = "car", device = "spec:width=1280dp,height=720dp,dpi=240", showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_CAR)
annotation class CarPreview

/** Parked: two columns of large cards, three destinations. */
@CarPreview
@Composable
fun CarHomePreview() = PreviewFrame {
    SectionScaffold(Section.Containers, onSection = {}, onNewContainer = noop, sections = CAR_SECTIONS) {
        CarHome(Fixtures.homeContainers, onDesktop = {}, onTerminal = {}, onStop = {}, onNewContainer = noop)
    }
}

/** Driving: nothing to press, only what keeps running. */
@CarPreview
@Composable
fun CarDrivingPreview() = PreviewFrame { CarDrivingScreen(Fixtures.homeContainers) }

@CarPreview
@Composable
fun CarDrivingRootRequestPreview() = PreviewFrame {
    CarDrivingScreen(Fixtures.homeContainers.copy(rootRequests = listOf(sudoRequest)))
}

@CarPreview
@Composable
fun CarNewContainerPreview() = PreviewFrame {
    NewContainerScreen(existing = listOf("default"), onCreate = { _, _, _, _ -> }, onClose = {}, free = FREE,
        device = DeviceClass.Car)
}

@CoverPreview
@Composable
fun CoverListPreview() = PreviewFrame {
    CoverList(listOf(ContainerSummary("default", Images.BLUEFIN, terminals = 2, desktop = true),
        ContainerSummary("dev", Images.BLUEFIN, terminals = 1, desktop = false)), onTerminal = {})
}

@CoverPreview
@Composable
fun CoverHiddenPreview() = PreviewFrame { CoverHidden("GNOME", onShow = noop, onBack = noop) }

@CoverPreview
@Composable
fun CoverRootPreview() = PreviewFrame { CoverRoot("default", onDeny = noop) }

/** A headset's panel, about the size the controls and questions take. */
@Preview(name = "xr", device = "spec:width=520dp,height=460dp", showBackground = true)
annotation class XrPanelPreview

@Composable
private fun XrPanelFrame(content: @Composable () -> Unit) = PreviewFrame {
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) { content() }
}

@Preview(name = "xr", widthDp = 520, heightDp = 560, showBackground = true)
@Composable
fun XrAskPreview() = XrPanelFrame { XrAskPanel("SteamVR", "games", onNotNow = noop, controllers = true, onStart = {}) }

@XrPanelPreview
@Composable
fun XrControlsPreview() = XrPanelFrame { XrControlsPanel("SteamVR", "games", minutes = 12, onBack = noop, onStop = noop, onCarryOn = noop) }

@XrPanelPreview
@Composable
fun XrCantStartPreview() = XrPanelFrame {
    XrCantStartPanel("SteamVR", "It draws with something other than Vulkan or OpenGL, which are all Selkie can show from a container.",
        log = emptyList(), onBack = noop)
}

@XrPanelPreview
@Composable
fun XrRunningRowPreview() = PreviewFrame { Column { XrRunningRow("hello_xr", minutes = 75, onReturn = noop, onStop = noop) } }

// --- This phone as a trackpad and keyboard ---

@PhonePreviews
@Composable
fun TrackpadPairPreview() = PreviewFrame {
    TrackpadContent(io.github.keplersj.selkie.platform.PhoneHid.State.Waiting(listOf(
        io.github.keplersj.selkie.platform.PhoneHid.Host("Living room TV", "00:11:22:33:44:55"))),
        onAllow = noop, onFindable = noop, onConnect = {}, onDisconnect = noop, onBack = noop)
}

@PhonePreviews
@Composable
fun TrackpadPreview() = PreviewFrame {
    TrackpadContent(io.github.keplersj.selkie.platform.PhoneHid.State.Connected("Living room TV"),
        onAllow = noop, onFindable = noop, onConnect = {}, onDisconnect = noop, onBack = noop)
}
