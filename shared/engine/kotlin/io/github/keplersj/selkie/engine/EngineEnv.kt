package io.github.keplersj.selkie.engine

import java.io.File

/**
 * Everything about where things live. Pure data so it can be built in JVM tests and in
 * instrumented tests alike (see [fromContext] in AndroidEngineEnv.kt).
 */
data class EngineEnv(
    val nativeLibDir: File,
    val filesDir: File,
    val cacheDir: File,
    val uid: Int,
    val gid: Int,
    val dns: List<String> = emptyList(),
    /** droidc container this env acts on (`droidc --container`). See [forContainer]. */
    val container: String = DEFAULT_CONTAINER,
    /** Root mode for this container: mutating droidc commands and terminals run through [su] (see [RootShell]). */
    val rootMode: Boolean = false,
    /** Path of `su`, when one was found. */
    val su: String? = null,
    /**
     * This container's terminals and root commands use droidc's direct launcher in place of proot
     * ([io.github.keplersj.selkie.proot.DirectLauncher]). A setting: it is used only where it also passes
     * its check, and never in root mode.
     */
    val directLauncher: Boolean = false,
    /** The device's time zone id (`America/Denver`), passed to the guest as `TZ` and `/etc/localtime`. */
    val timeZone: String = "UTC",
    /** The device's locale as `ll` or `ll_CC` (`en_US`), the base of the guest's `LANG`. Empty: unknown. */
    val locale: String = "",
    /**
     * What the device is, for the guest's hostnamed stand-in (`hostnamectl`, GNOME's About page):
     * systemd's chassis (`tablet`, `handset`, `watch`, `desktop`) and Android's maker and model.
     * Empty: unknown.
     */
    val device: DeviceInfo = DeviceInfo(),
    /** Verified downloaded engine directory, or null to use the bundled engine. */
    val engineDir: File? = null,
    /** A debuggable build: the guest's journal and unit output also go to `adb logcat`. */
    val debug: Boolean = false,
) {
    init { require(isValidContainerName(container)) { "invalid container name: $container" } }

    val isDefaultContainer: Boolean get() = container == DEFAULT_CONTAINER

    /** Root mode is usable only with an su binary. */
    val useRoot: Boolean get() = rootMode && su != null

    /**
     * The same app, acting on another container. Root mode is per container, so it starts off here;
     * on Android, `engineEnvFrom(context, name)` reads that container's own setting.
     */
    fun forContainer(name: String): EngineEnv = copy(container = name, rootMode = false, directLauncher = false)

    val isDownloadedEngine: Boolean
        get() = engineDir != null

    private val engineLibDir: File
        get() = engineDir ?: nativeLibDir

    /** Android (bionic) build of droidc: run by Selkie. Static musl builds hit Android's seccomp allowlist (SIGSYS). */
    val droidcBin: File get() = File(engineLibDir, "libdroidc.so")
    /** Static musl build of droidc: bound into the guest as /usr/bin/droidc (proot handles that side). */
    val droidcGuestBin: File get() = File(engineLibDir, "libdroidc-guest.so")
    /** glibc LD_PRELOAD shim that lets the guest's `systemd --user` run without a cgroup filesystem. */
    val cgshimLib: File get() = File(engineLibDir, "libcgshim.so")
    /**
     * glibc LD_PRELOAD shim that lists network interfaces (getifaddrs, if_nameindex) where Android
     * denies netlink to apps. `droidc supervise` preloads it for everything it starts.
     */
    val ifshimLib: File get() = File(engineLibDir, "libifshim.so")
    /**
     * glibc LD_PRELOAD shim that turns an open of a placeholder `/dev/bus/usb/BBB/DDD` into the usbfs fd
     * Android gave Selkie for that device ([io.github.keplersj.selkie.usb.UsbBridge]). Preloaded by supervise.
     */
    val usbshimLib: File get() = File(engineLibDir, "libusbshim.so")
    /**
     * droidc's OpenXR runtime for the container's apps: it hands their sessions to Selkie
     * (`platform/XrHost`). Not in engines from before it: check [File.isFile].
     */
    val xrshimLib: File get() = File(engineLibDir, "libxrshim.so")
    /**
     * glibc LD_PRELOAD shim that stands in for `/dev/udmabuf`, so a nested compositor (gamescope) starts on
     * software Vulkan and hands its frames to Selkie's compositor as files it can map. Preloaded by
     * supervise. Engines older than droidc's `crates/bufshim` do not have it, so it is used only when present.
     */
    val bufshimLib: File get() = File(engineLibDir, "libbufshim.so")
    /**
     * glibc LD_PRELOAD shim that tells the guest's portals which Flatpak a process belongs to (droidc #344),
     * which `/proc` cannot say under proot. Preloaded by supervise. Engines older than droidc's
     * `crates/procshim` do not have it, so it is used only when present.
     */
    val procshimLib: File get() = File(engineLibDir, "libprocshim.so")
    /**
     * Upstream's portal frontend for images that have none (droidc #411): a packed archive, whose name only makes
     * Android unpack it beside the others. droidc uses it where the image has no frontend of its own. Engines
     * older than droidc's `bundles/portal` do not have it, and there is none for 32-bit ARM.
     */
    val portalBundle: File get() = File(engineLibDir, "libportal.so")

    /** Android cannot exec files from app storage directly. */
    val droidcCommand: List<String>
        get() = if (isDownloadedEngine) listOf(LINKER64, droidcBin.path) else listOf(droidcBin.path)

    /** Under the linker, droidc needs its real path and launcher to re-exec itself. */
    val droidcLaunchEnv: Map<String, String>
        get() =
            if (isDownloadedEngine) {
                mapOf("DROIDC_SELF" to droidcBin.path, "DROIDC_LAUNCHER" to LINKER64)
            } else {
                emptyMap()
            }

    /** Placeholder nodes for the USB devices Android granted, bound at the guest's `/dev/bus/usb` (every container). */
    val usbDevDir: File get() = File(filesDir, "usb/dev")
    /** Their sysfs entries, bound at the guest's `/sys/bus/usb/devices`. */
    val usbSysDir: File get() = File(filesDir, "usb/sys")
    /**
     * The game controllers Android has, as `eventN` files Selkie's proot plays input devices from (`PROOT_EVDEV`,
     * [io.github.keplersj.selkie.gamepad.GamepadBridge]); bound at the guest's `/dev/input` (every container).
     */
    val gamepadDir: File get() = File(filesDir, "gamepad")

    /**
     * An empty directory bound over the guest's `/sys/bus/pci/devices`. Android lets an app see that the directory
     * is there but not list it, and libpci (in Chromium's GPU process, so in Steam's web helper) then falls back to
     * /proc/bus/pci and exits the process when that fails too. A phone has no PCI devices an app can use anyway.
     */
    val pciSysDir: File get() = File(filesDir, "pci-sys")
    /**
     * virglrenderer's vtest server, which gives guest Vulkan (Mesa's Venus driver) the device's own GPU
     * ([io.github.keplersj.selkie.gpu.VenusServer], third_party/virglrenderer). Ships with the app, not the
     * engine; a build without it has no GPU and says so nowhere in the guest.
     */
    val venusTestServer: File get() = File(nativeLibDir, "libvirgl_test_server.so")
    /** The process the vtest server starts for each guest Vulkan client; it is the one that calls the GPU driver. */
    val venusRenderServer: File get() = File(nativeLibDir, "libvirgl_render_server.so")
    val hasVenus: Boolean get() = venusTestServer.isFile && venusRenderServer.isFile
    /** Holds [venusSocket] and [venusLog]; bound at the guest's [VENUS_GUEST_DIR] (every container). */
    val gpuDir: File get() = File(filesDir, "gpu")
    /** Where the vtest server listens. A file, as the guest's Mesa takes a path (`VTEST_SOCKET_NAME`). */
    val venusSocket: File get() = File(gpuDir, VENUS_SOCKET_NAME)
    /**
     * Output of the vtest server and its render processes. Next to the socket, so the guest can read why
     * its Vulkan failed (`/run/selkie-gpu/venus.log`): what it says is about the guest's own calls.
     */
    val venusLog: File get() = File(gpuDir, "venus.log")

    /**
     * Where Selkie's proot lists the system calls that fail (`PROOT_FAIL_LOG`, patch 0014), once this file is
     * there. It is in [gpuDir] so that a guest can turn the log on where the render server exists:
     * `touch /run/selkie-gpu/proot-fail.log`, then start the container again. A debugging aid; nothing creates
     * the file, and it grows until it is removed. A file `proot-fail.log.all` beside it adds the everyday
     * misses (`ENOENT`, ...) that are otherwise left out (patch 0018); a file `proot-fail.log.every` makes
     * proot stop at every system call so that the log has the failing ones it does not translate too (patch
     * 0020), which is slow.
     */
    val prootFailLog: File get() = File(gpuDir, "proot-fail.log")
    val prootBin: File get() = File(nativeLibDir, "libproot.so")
    /**
     * droidc's direct launcher (`droidc-launch`): it maps each guest program itself and answers its path
     * and identity system calls in the same process, where proot stops the program for each. Always the
     * one in the app: a static program cannot be started through the linker, as a downloaded engine's
     * droidc is. Not in engines from before it: check [hasDirectLauncher].
     */
    val launchBin: File get() = File(nativeLibDir, "libdroidc-launch.so")
    /** The launcher's glibc hook, which answers the commonest calls without a trap. Beside [launchBin], as the two talk to each other. */
    val guesthookLib: File get() = File(nativeLibDir, "libguesthook.so")
    val hasDirectLauncher: Boolean get() = launchBin.isFile && guesthookLib.isFile
    val prootLoader: File get() = File(nativeLibDir, "libproot-loader.so")
    /** proot's loader for 32-bit x86 programs (Steam's client, Wine); built for x86_64 only. */
    val prootLoader32: File get() = File(nativeLibDir, "libproot-loader32.so")
    /** The loaders as every proot needs them in its environment. */
    val prootLoaderEnv: Map<String, String> get() = buildMap {
        put("PROOT_LOADER", prootLoader.path)
        if (prootLoader32.isFile) put("PROOT_LOADER_32", prootLoader32.path)
    }

    /** droidc `--root`. */
    val droidcRoot: File get() = File(filesDir, "droidc")
    val enginesDir: File get() = File(filesDir, "engines")
    val prootTmp: File get() = File(cacheDir, "proot-tmp")
    /**
     * `PROOT_L2S_DIR`: where link2symlink keeps the files behind the hard links it fakes, instead of next
     * to each link. There, `rm -rf` lists them and can't remove them, so Flatpak's child repo outlived a
     * system install and every install after it failed. On the rootfs's filesystem, as link2symlink moves
     * the file there; shared by every container, as each chain records absolute paths.
     */
    val prootL2s: File get() = File(filesDir, "proot-l2s")
    val droidcLog: File get() = File(cacheDir, logName("droidc"))

    /**
     * Host side of each container's writable guest dirs. The default container keeps the paths it had
     * before containers existed; a named one gets `c/<name>`. Kept short on purpose: guest sockets such
     * as `/run/user/<uid>/pipewire-0-manager` are host paths under here, and a Unix socket path must
     * fit in 108 bytes (hence also [MAX_CONTAINER_NAME]).
     */
    val guestBase: File get() =
        if (isDefaultContainer) File(filesDir, "guest") else File(filesDir, "c/$container")

    // Writable guest dirs bound over /tmp, /run, /dev/shm.
    val guestTmp: File get() = File(guestBase, "tmp")
    val guestRun: File get() = File(guestBase, "run")
    val guestShm: File get() = File(guestBase, "shm")
    val guestDev: File get() = File(guestBase, "dev")
    /**
     * Bound over the guest's /sys/fs/cgroup. Android's own cgroup2 mount there is read-only to an app,
     * so `systemd --user` fails with "Failed to create /init.scope control group"; a plain directory
     * lets droidc build the fake tree its cgroup shim expects.
     */
    val guestCgroup: File get() = File(guestBase, "cgroup")
    val guestGenerated: File get() = File(guestBase, "generated")
    /** Pid files the root shells of this container's root-mode terminals write (see [RootShell.pidToFile]). */
    val rootSessions: File get() =
        File(cacheDir, if (isDefaultContainer) "root-sessions" else "root-sessions-$container")

    /** The guest's `XDG_RUNTIME_DIR` (`/run/user/<uid>`), where droidc supervise puts its sockets. */
    val guestRuntimeDir: File get() = File(guestRun, "user/$uid")
    /** Selkie's Wayland compositor listens here; guest clients see `$XDG_RUNTIME_DIR/wayland-0`. */
    val waylandSocket: File get() = File(guestRuntimeDir, WAYLAND_DISPLAY)
    /** Output of the proot process running the graphical session. */
    val desktopLog: File get() = File(cacheDir, logName("desktop"))
    /** Output of the container's `droidc user-services` keeper (its session bus or `systemd --user`). */
    val userServicesLog: File get() = File(cacheDir, logName("user-services"))
    /** Status and errors of `droidc audio-out`, which carries the desktop's sound to Android. */
    val audioLog: File get() = File(cacheDir, logName("audio-out"))
    /** Status and errors of `droidc camera-in`. */
    val cameraLog: File get() = File(cacheDir, logName("camera-in"))
    /** Status and errors of `droidc host-link`, the desktop's channel to Android (appearance and the like). */
    val hostLinkLog: File get() = File(cacheDir, logName("host-link"))
    /** When this container's terminals were opened and how they ended. Never what was typed or printed. */
    val terminalsLog: File get() = File(cacheDir, logName("terminals"))
    /** Status and errors of `droidc media`, which shows the desktop's media players on Android. */
    val mediaLog: File get() = File(cacheDir, logName("media"))
    /**
     * Output of the container's `droidc spawn-server`, behind the guest's sudo/su/pkexec and bwrap. It is the
     * guest's `/run/selkie/spawner.log`, so it can be read from the container's own terminal when they hang.
     */
    val spawnerLog: File get() = File(guestRun, "selkie/spawner.log")
    /** The listening socket(s) of the container's last spawner, for [io.github.keplersj.selkie.service.StaleSpawners]. */
    val spawnerListener: File get() =
        File(cacheDir, if (isDefaultContainer) "spawner.listener" else "spawner-$container.listener")

    /**
     * The abstract socket of the container's spawn-server (the guest's `DROIDC_SPAWNER`). Abstract names
     * are shared by every app on the device, so it carries the app's uid as well as the container.
     */
    val spawnerSocket: String get() = "selkie-$uid-spawner-$container"

    /** The abstract socket usbshim asks for USB devices on (the guest's `DROIDC_USB_SOCKET`); one per app. */
    val usbSocket: String get() = "selkie-$uid-usb"

    /** The abstract socket xrshim reaches the headset on (the guest's `DROIDC_XR_SOCKET`); one per app. */
    val xrSocket: String get() = "selkie-$uid-xr"

    /** The abstract socket that serves the controller in `/dev/input/event<slot>`; one per app, as for USB. */
    fun gamepadSocket(slot: Int): String = "selkie-$uid-pad-$slot"

    /**
     * The guest's `/etc/hostname`. A named container is called by its name; the default one, which has
     * no name the user chose, is `selkie`.
     */
    val hostname: String get() = if (isDefaultContainer) "selkie" else container

    private fun logName(base: String) = if (isDefaultContainer) "$base.log" else "$base-$container.log"

    companion object {
        private const val LINKER64 = "/system/bin/linker64"

        const val WAYLAND_DISPLAY = "wayland-0"
        const val VENUS_SOCKET_NAME = "vtest.sock"
        /** Where the guest sees [gpuDir]. */
        const val VENUS_GUEST_DIR = "/run/selkie-gpu"
        /** The guest's `SELKIE_VENUS_SOCKET`: what a session gives Mesa as `VTEST_SOCKET_NAME` to render on the GPU. */
        const val VENUS_GUEST_SOCKET = "$VENUS_GUEST_DIR/$VENUS_SOCKET_NAME"
        /** droidc's own default container: the top of the root. */
        const val DEFAULT_CONTAINER = "default"
        /**
         * Selkie's limit; droidc allows 63. Keeps the longest guest socket path, from the `c/<name>`
         * guest dir, inside the 108-byte Unix socket limit (see [guestBase]).
         */
        const val MAX_CONTAINER_NAME = 20

        /** droidc's rule (1-63 of a-z, 0-9, `-`, `_`, `.`, starting with a letter or digit), within [MAX_CONTAINER_NAME]. */
        fun isValidContainerName(name: String): Boolean =
            name.length in 1..MAX_CONTAINER_NAME &&
                (name[0].isAsciiLowerLetter() || name[0].isAsciiDigit()) &&
                name.all { it.isAsciiLowerLetter() || it.isAsciiDigit() || it in "-_." }

        private fun Char.isAsciiLowerLetter() = this in 'a'..'z'
        private fun Char.isAsciiDigit() = this in '0'..'9'
    }
}

/**
 * `containers.droidc.session.services` JSON that starts PipeWire, WirePlumber and the PulseAudio server
 * for a graphical session. droidc masks the image's own units for all three (it reads the `exec` in the
 * wrapper below), so `pipewire-pulse` is started here for apps that play sound through PulseAudio.
 *
 * PipeWire's access module runs a Flatpak check on each client through `/proc/<pid>/root`, which
 * Android hides: the check fails and every client (Mutter's screen-cast stream, WirePlumber, the portal)
 * is restricted to nothing. `PIPEWIRE_REMOTE=pipewire-0-manager` was not enough in the emulator, because
 * not every client uses it. PipeWire therefore starts from a copy of its own configuration whose
 * `access.socket` makes the default socket `unrestricted` too.
 *
 * The same check also fails, now and then, for a client that has only just started, and PipeWire then
 * marks it `pipewire.sec.flatpak` with no app ID. WirePlumber limits such a client to read and execute,
 * and when that client is WirePlumber's own connection it can no longer link anything, so no stream
 * reaches a sink. WirePlumber therefore also reads [WIREPLUMBER_ACCESS], from a directory this session
 * puts first on `XDG_CONFIG_DIRS`, which gives full access back to a client marked Flatpak without an
 * app ID. A real Flatpak app has one, so it keeps going through the portal.
 *
 * WirePlumber and `pipewire-pulse` start once that PipeWire answers, since all three start at once.
 */
object PipeWireServices {
    private const val SCRIPT =
        "for f in /etc/pipewire/pipewire.conf /usr/share/pipewire/pipewire.conf; do " +
        "[ -r \"\$f\" ] || continue; c=\"\${XDG_RUNTIME_DIR:-/tmp}/pipewire-selkie.conf\"; " +
        "sed 's/^\\([[:space:]]*\\)#access\\.socket = .*/\\1access.socket = { pipewire-0 = \"unrestricted\", pipewire-0-manager = \"unrestricted\" }/' " +
        "\"\$f\" > \"\$c\" " +
        "&& grep -q '^[[:space:]]*access.socket' \"\$c\" && exec pipewire -c \"\$c\"; done; exec pipewire"

    /** WirePlumber `access.rules` for clients whose Flatpak check failed (see the class comment). */
    internal const val WIREPLUMBER_ACCESS =
        "access.rules = [ { matches = [ { pipewire.sec.flatpak = \"true\", pipewire.access.portal.app_id = null } ] " +
            "actions = { update-props = { default_permissions = \"all\", access = \"unrestricted\" } } } ]"

    /** Writes [WIREPLUMBER_ACCESS] where WirePlumber looks and puts that directory first. */
    private const val WIREPLUMBER_CONFIG =
        "x=\"\${XDG_RUNTIME_DIR:-/tmp}/selkie-xdg\"; mkdir -p \"\$x/wireplumber/wireplumber.conf.d\" && " +
            "printf '%s\\n' '$WIREPLUMBER_ACCESS' > \"\$x/wireplumber/wireplumber.conf.d/50-selkie-access.conf\"; " +
            "export XDG_CONFIG_DIRS=\"\$x:\${XDG_CONFIG_DIRS:-/etc/xdg}\"; "

    /**
     * Waits up to about 20 s for PipeWire to answer, then runs the program anyway. The limit is by the
     * clock, because a PipeWire that accepts but doesn't answer holds each `pw-cli` for its full 2 s.
     */
    internal fun afterPipeWire(program: String) =
        "end=\$((\$(date +%s)+20)); until timeout 2 pw-cli info 0 >/dev/null 2>&1 || [ \$(date +%s) -ge \$end ]; " +
            "do sleep 0.2; done; exec $program"

    private fun shell(script: String) =
        """["sh","-c","${script.replace("\\", "\\\\").replace("\"", "\\\"")}"]"""

    /** The services value for `containers.droidc.session.services` (JSON argv list). */
    val JSON: String =
        "[${shell(SCRIPT)},${shell(WIREPLUMBER_CONFIG + afterPipeWire("wireplumber"))},${shell(afterPipeWire("pipewire-pulse"))}]"
}

/** See [EngineEnv.device]. */
data class DeviceInfo(val chassis: String = "", val vendor: String = "", val model: String = "") {
    companion object {
        /**
         * systemd's chassis for an Android UI mode (`Configuration.UI_MODE_TYPE_*`) and smallest width:
         * Android's own tablet line is 600dp. TVs, cars and headsets have no systemd chassis.
         */
        fun chassisOf(uiModeType: Int, smallestWidthDp: Int): String = when (uiModeType) {
            UI_MODE_TYPE_NORMAL, UI_MODE_TYPE_UNDEFINED ->
                if (smallestWidthDp >= TABLET_MIN_WIDTH_DP) "tablet" else "handset"
            UI_MODE_TYPE_DESK -> "desktop"
            UI_MODE_TYPE_WATCH -> "watch"
            else -> ""
        }

        /** `samsung` reads as `Samsung`, the way GNOME shows a DMI vendor. */
        fun vendorOf(manufacturer: String): String =
            clean(manufacturer).replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

        /** One printable line, since it ends up in an environment variable and a D-Bus string. */
        fun clean(v: String): String = v.filter { it >= ' ' && it != '\u007f' }.trim().take(MAX_LENGTH)

        // Configuration's values, here so the JVM unit tests need no framework.
        private const val UI_MODE_TYPE_UNDEFINED = 0
        private const val UI_MODE_TYPE_NORMAL = 1
        private const val UI_MODE_TYPE_DESK = 2
        private const val UI_MODE_TYPE_WATCH = 6
        private const val TABLET_MIN_WIDTH_DP = 600
        private const val MAX_LENGTH = 64
    }
}
