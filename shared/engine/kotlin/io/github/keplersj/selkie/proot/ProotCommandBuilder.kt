package io.github.keplersj.selkie.proot

import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShellSpec
import java.io.File

/** A fully-resolved process to launch: argv + a *complete* (clean) environment. */
data class Invocation(val argv: List<String>, val env: Map<String, String>) {
    val envArray: Array<String> get() = env.map { "${it.key}=${it.value}" }.toTypedArray()
}

/**
 * How a root-mode container's commands are run ([ProotCommandBuilder.command]): [su], the file the
 * keeper's `enter` records its process id in, and whether droidc can seal the container on this device
 * ([io.github.keplersj.selkie.trust.Sealing]).
 */
data class RootLauncher(val su: String, val keeperPid: File, val seal: Boolean)

/** Set Linux's default mask without changing the Android app's process-wide umask. */
internal fun guestCommand(argv: List<String>): List<String> =
    listOf("/system/bin/sh", "-c", "umask 022; exec \"\$@\"", "sh") + argv

/**
 * Builds the proot command line for entering the current deployment. Pure: no I/O, so the exact
 * argv is unit-tested. [GuestFiles] creates the host files/dirs that the binds refer to.
 *
 * A private /dev with selected host nodes, /proc, /sys, libdroidc-guest.so -> /usr/bin/droidc, writable /tmp, /run, /dev/shm,
 * generated resolv.conf, and fake /proc files for entries Android hides. Binds from
 * `droidc shell-spec` come after, so guest paths under /run (e.g. /run/droidc/root) land inside
 * the writable /run dir.
 */
class ProotCommandBuilder(
    private val env: EngineEnv,
    private val spec: ShellSpec,
    /** guest path (e.g. "/proc/stat") -> host file with generated content. */
    private val fakeProc: Map<String, File> = emptyMap(),
    private val resolvConf: File = File(env.guestGenerated, "resolv.conf"),
    /** guest path -> generated host file bound over the image's: /etc/passwd, /etc/group, /proc/filesystems. */
    private val overlays: Map<String, File> = emptyMap(),
    /** Device settings for the guest (`TZ`, `LANG`, from [GuestFiles.guestEnv]); the image's own values win. */
    private val guestEnv: Map<String, String> = emptyMap(),
    /** Android's shared storage, where the container's settings put it ([io.github.keplersj.selkie.storage.SharedStorage]). */
    private val storage: List<Bind> = emptyList(),
    private val hostUsbDir: File = File("/dev/bus/usb"),
    /** Whether the container may reach the device's GPU, which its image has to be trusted for. */
    gpu: Boolean = true,
    /** Root mode: every command goes through `su` and `droidc enter` instead of proot. */
    private val root: RootLauncher? = null,
    /**
     * The spec for droidc's direct launcher (`shell-spec --launcher direct`), once the container passed
     * [DirectLauncher.selfTest]: terminals and root commands then run under it, the rest under proot.
     */
    direct: ShellSpec? = null,
) {
    private val gpuAllowed = gpu
    private val gpu = gpu && env.hasVenus
    private val direct: ShellSpec? = direct?.takeIf { root == null && DirectLauncher.usable(it) }

    /** This builder with [direct] as its direct launcher's spec (null: none, everything under proot). */
    fun withDirect(direct: ShellSpec?): ProotCommandBuilder =
        ProotCommandBuilder(env, spec, fakeProc, resolvConf, overlays, guestEnv, storage, hostUsbDir, gpuAllowed, root, direct)

    /** Whether this container's terminals and root commands run under the direct launcher. */
    val usesDirect: Boolean get() = direct != null

    fun prootArgs(rootMode: Boolean = false): List<String> = launcherArgs(rootMode, null)

    /**
     * The direct launcher's command line, which is proot's: the same options and the same binds, with
     * the binds of [spec] (droidc's patched loader and libc among them) and the hook it preloads.
     * `--kill-on-exit` and `--sysvipc` mean nothing to it and are accepted.
     */
    fun directArgs(spec: ShellSpec, rootMode: Boolean = false): List<String> = launcherArgs(rootMode, spec)

    private fun launcherArgs(rootMode: Boolean, direct: ShellSpec?): List<String> = buildList {
        val spec = direct ?: spec
        add(if (direct != null) env.launchBin.path else env.prootBin.path)
        add("--kill-on-exit")
        add("--link2symlink")
        // Where the files behind new hard links go: for proot, PROOT_L2S_DIR in its environment.
        if (direct != null) { add("--l2s-dir"); add(env.prootL2s.path) }
        // Android's kernel has no System V IPC (semget, shmget, msgget give ENOSYS); proot plays it for the
        // processes of one proot. Steam's client stops on an assertion without it.
        add("--sysvipc")
        if (rootMode) add("-0") else { add("-i"); add("${env.uid}:${env.gid}") }
        add("-r"); add(spec.rootfs)
        add("-w"); add(spec.cwd)
        fun bind(host: String, guest: String) { add("-b"); add("$host:$guest") }
        bind(env.guestDev.path, "/dev")
        for (node in GuestFiles.deviceNodes + "pts") bind("/dev/$node", "/dev/$node")
        bind("/proc", "/proc")
        bind("/sys", "/sys")
        bind(env.droidcGuestBin.path, "/usr/bin/droidc")
        bind(env.cgshimLib.path, CGSHIM_GUEST_PATH)
        bind(env.ifshimLib.path, IFSHIM_GUEST_PATH)
        bind(env.usbshimLib.path, USBSHIM_GUEST_PATH)
        if (env.xrshimLib.isFile) bind(env.xrshimLib.path, XRSHIM_GUEST_PATH)
        if (env.bufshimLib.isFile) bind(env.bufshimLib.path, BUFSHIM_GUEST_PATH)
        if (env.procshimLib.isFile) bind(env.procshimLib.path, PROCSHIM_GUEST_PATH)
        if (env.portalBundle.isFile) bind(env.portalBundle.path, PORTAL_GUEST_PATH)
        bind(env.guestCgroup.path, "/sys/fs/cgroup")
        bind(env.guestTmp.path, "/tmp")
        bind(env.guestRun.path, "/run")
        bind(env.guestShm.path, "/dev/shm")
        // link2symlink records absolute targets here; they must also resolve through the guest root.
        bind(env.prootL2s.path, env.prootL2s.path)
        bind(resolvConf.path, "/etc/resolv.conf")
        // The USB devices Android granted (UsbBridge). Preserve direct USB for fake-root commands.
        if (rootMode) {
            // Some Android devices have no usbfs tree; don't pass PRoot a missing bind source.
            if (hostUsbDir.isDirectory) bind(hostUsbDir.path, "/dev/bus/usb")
        } else {
            bind(env.usbDevDir.path, "/dev/bus/usb")
            bind(env.usbSysDir.path, "/sys/bus/usb/devices")
        }
        // The game controllers Android has (GamepadBridge); proot plays the devices, see PROOT_EVDEV.
        bind(env.gamepadDir.path, "/dev/input")
        // No PCI devices rather than a directory that can't be listed, which libpci takes for a fatal error.
        bind(env.pciSysDir.path, "/sys/bus/pci/devices")
        // The GPU, for sessions that ask for it (VenusServer); only in builds that have the render server.
        if (gpu) bind(env.gpuDir.path, EngineEnv.VENUS_GUEST_DIR)
        for ((guest, host) in (fakeProc + overlays).toSortedMap()) {
            bind(host.path, if (guest in listOf("/etc/ld.so.preload", "/etc/hosts", "/etc/hostname")) "$guest!" else guest)
        }
        for (b in spec.binds) bind(b.host, b.guest)
        for (b in storage) bind(b.host, b.guest)
        // sudo/su/pkexec: the guest droidc again, which asks the container's spawn-server for root.
        for (shim in spec.shims) bind(env.droidcGuestBin.path, shim)
        direct?.launcher?.hook?.let { hook ->
            bind(env.guesthookLib.path, hook)
            add("--hook"); add(hook)
        }
    }

    /** Environment for the proot process; proot passes it through to the guest command. */
    fun environment(): Map<String, String> = LinkedHashMap<String, String>().apply {
        putAll(spec.env.filterKeys { !it.startsWith("LD_") })
        for ((k, v) in guestEnv) if (!k.startsWith("LD_")) putIfAbsent(k, v)
        // Guest journal and unit output to `adb logcat`. Opt-in upstream (logs can hold paths and user
        // names, and logcat lands in bug reports), so only debuggable builds turn it on.
        if (env.debug) put("DROIDC_LOGCAT", "auto")
        if (spec.shims.isNotEmpty()) put("DROIDC_SPAWNER", env.spawnerSocket)
        put("DROIDC_USB_SOCKET", env.usbSocket)
        // The runtime refuses a listener of any other user: the socket's name alone could be taken.
        if (env.xrshimLib.isFile) { put("DROIDC_XR_SOCKET", env.xrSocket); put("DROIDC_XR_UID", env.uid.toString()) }
        // The guest's adb talks to its server on a socket in /run, never TCP 5037 on the localhost every app
        // shares (as `droidc adb` does). Unless the image sets its own.
        putIfAbsent("ADB_SERVER_SOCKET", ADB_SERVER_SOCKET)
        putAll(env.prootLoaderEnv)
        put("PROOT_TMP_DIR", env.prootTmp.path)
        put("PROOT_L2S_DIR", env.prootL2s.path)
        put("PROOT_HOSTNAME", env.hostname)
        put("PROOT_EVDEV", env.gamepadDir.path)
        put("PROOT_FAIL_LOG", env.prootFailLog.path)
        // Never VN_DEBUG or a driver choice here: Venus over vtest cannot present to a Wayland compositor by
        // itself, so making it everyone's Vulkan would break what works on software. A session opts in.
        if (gpu) put("SELKIE_VENUS_SOCKET", EngineEnv.VENUS_GUEST_SOCKET)
    }

    /** Whether the guest's sudo/su/pkexec need [spawnServer] (droidc lists shims only under proot). */
    val hasShims: Boolean get() = spec.shims.isNotEmpty()

    /**
     * Run a guest command with [extra] added to its environment. [rootMode] is proot's fake root.
     * With a [RootLauncher] the command runs through `su` instead: [keeper] makes the container, and
     * every other command joins the one the keeper made. [pidFile] gets the root process's id, for
     * stopping it: ending `su` doesn't reach it.
     */
    fun command(
        guestCmd: List<String>,
        rootMode: Boolean = false,
        extra: Map<String, String> = emptyMap(),
        keeper: Boolean = false,
        pidFile: File? = null,
        /** Under the direct launcher, where this container uses it ([usesDirect]); proot otherwise. */
        direct: Boolean = false,
    ): Invocation {
        root?.let { return rootCommand(it, guestCmd, extra, keeper, pidFile) }
        val ld = (guestEnv + spec.env).filterKeys { it.startsWith("LD_") }
        val cmd = if (ld.isEmpty()) guestCmd else
            listOf("/usr/bin/env") + ld.map { (key, value) -> "$key=$value" } + guestCmd
        val under = this.direct?.takeIf { direct }
            ?: return Invocation(guestCommand(prootArgs(rootMode) + cmd), environment() + extra)
        return Invocation(guestCommand(directArgs(under, rootMode) + cmd), directEnvironment() + extra)
    }

    /** [environment] without what only proot reads. The guest's programs get the rest, as under proot. */
    private fun directEnvironment(): Map<String, String> = environment().filterKeys { !it.startsWith("PROOT_") }

    /**
     * [DirectLauncher.selfTest] under the launcher with [spec], which is this container's
     * `shell-spec --launcher direct`. Run it before giving that spec to a builder as `direct`.
     */
    fun directSelfTest(spec: ShellSpec): Invocation =
        Invocation(guestCommand(directArgs(spec) + DirectLauncher.selfTest), directEnvironment())

    /**
     * `su -c` running `droidc enter` (droidc design doc, "`enter`"). The keeper's `enter` makes the
     * container: its namespaces, Selkie's `/run` and `/tmp` under the deployment's own binds, the guest
     * droidc, and sealed off where [RootLauncher.seal] says the engine can. The rest are
     * `enter --join` on the keeper's pid file, which droidc waits for. droidc sets the deployment's
     * environment itself; what Selkie adds goes as `--env`, where the deployment's own values win.
     */
    private fun rootCommand(r: RootLauncher, guestCmd: List<String>, extra: Map<String, String>, keeper: Boolean, pidFile: File?): Invocation {
        val guest = LinkedHashMap<String, String>()
        for ((k, v) in guestEnv) if (!k.startsWith("LD_") && k !in spec.env) guest[k] = v
        if (env.debug) guest["DROIDC_LOGCAT"] = "auto"
        if ("ADB_SERVER_SOCKET" !in spec.env) guest["ADB_SERVER_SOCKET"] = ADB_SERVER_SOCKET
        // The guest is root, whose own runtime directory would be /run/user/0; Selkie's compositor and
        // every other command of the container meet in the one Selkie made.
        guest["XDG_RUNTIME_DIR"] = "/run/user/${env.uid}"
        guest.putAll(extra)
        val args = buildList {
            addAll(io.github.keplersj.selkie.engine.DroidcArgs.global(env, json = false))
            add("enter")
            if (keeper) {
                fun bind(host: String, guest: String) { add("--bind"); add("$host:$guest") }
                bind(env.droidcGuestBin.path, "/usr/bin/droidc")
                bind(resolvConf.path, "/etc/resolv.conf")
                for ((g, host) in overlays.toSortedMap()) bind(host.path, g)
                bind(env.guestRun.path, "/run")
                bind(env.guestTmp.path, "/tmp")
                add("--hostname"); add("selkie")
                if (r.seal) add("--seal")
            } else {
                add("--join"); add(r.keeperPid.path)
            }
            for ((k, v) in guest) { add("--env"); add("$k=$v") }
            add("--")
            addAll(guestCmd)
        }
        val droidcEnv = linkedMapOf("HOME" to env.filesDir.path, "TMPDIR" to env.cacheDir.path, "PATH" to "/system/bin")
            .apply { putAll(env.droidcLaunchEnv) }
        val pid = if (keeper) r.keeperPid else pidFile
        val preamble = listOfNotNull(pid?.let { io.github.keplersj.selkie.engine.RootShell.pidToFile(it) }, "umask 022").joinToString("; ")
        return Invocation(
            io.github.keplersj.selkie.engine.RootShell.su(r.su, args, droidcEnv, preamble),
            io.github.keplersj.selkie.engine.RootShell.suEnv(env.filesDir) + mapOf("TERM" to (spec.env["TERM"] ?: "xterm-256color")),
        )
    }

    /**
     * Interactive login shell under the guest supervisor, which joins the container's session bus (or
     * `systemd --user`) from [userServices].
     */
    fun interactiveShell(pidFile: File? = null): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/bin/bash", "-l"), extra = joinUserServices, pidFile = pidFile,
            direct = true)

    /**
     * The container's shared session bus or `systemd --user` (`droidc user-services`), which Selkie runs in
     * a proot of its own: with `--kill-on-exit`, services started from one terminal's proot would end with
     * that terminal. Every session's `droidc supervise` joins it; the first keeper's `--systemd` decides, so
     * `auto` gives the desktop and terminals the image's user manager where it has one. `--stay`: Selkie
     * stops it when the container's last session ends.
     */
    fun userServices(): Invocation {
        // The user manager starts the desktop's own services (the shell, PipeWire), so it needs the
        // session's settings, not only the session. In root mode this command is the one that makes
        // the container; everything else joins it.
        return command(listOf("/usr/bin/droidc", "user-services", "--systemd", "auto", "--stay"),
            extra = sessionDefaults + systemdDiagnostics, keeper = true)
    }

    /**
     * The guest's sound for Android: `droidc audio-out` under the supervisor (for the session's
     * `XDG_RUNTIME_DIR` and bus), which makes a PipeWire sink the default output and prints what plays
     * there as raw 48 kHz stereo S16LE on stdout. [timeout] is how long it waits for the desktop's PipeWire.
     */
    /**
     * Android's microphone for the guest: `droidc audio-in` under the supervisor, which makes a
     * PipeWire source the default input and plays into it the raw 48 kHz mono S16LE written to its stdin.
     */
    fun audioIn(timeout: Int = AUDIO_OUT_WAIT_SECONDS): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/usr/bin/droidc", "audio-in", "--timeout", timeout.toString()), extra = sessionDefaults + joinUserServices)

    /**
     * Android's camera for the guest: `droidc camera-in` under the supervisor, a PipeWire camera that
     * takes raw I420 frames on stdin and prints whether a program is connected to it.
     */
    fun cameraIn(width: Int, height: Int, fps: Int, timeout: Int = AUDIO_OUT_WAIT_SECONDS): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/usr/bin/droidc", "camera-in", "--width", width.toString(),
            "--height", height.toString(), "--fps", fps.toString(), "--timeout", timeout.toString()), extra = sessionDefaults + joinUserServices)

    /** The Android screen for the ScreenCast portal: `droidc camera-in --screen`, raw I420 on stdin. */
    fun screenIn(width: Int, height: Int, fps: Int, timeout: Int = AUDIO_OUT_WAIT_SECONDS): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/usr/bin/droidc", "camera-in", "--screen", "--width", width.toString(),
            "--height", height.toString(), "--fps", fps.toString(), "--timeout", timeout.toString()), extra = sessionDefaults + joinUserServices)

    fun audioOut(timeout: Int = AUDIO_OUT_WAIT_SECONDS): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/usr/bin/droidc", "audio-out", "--timeout", timeout.toString()), extra = sessionDefaults + joinUserServices)

    /**
     * The desktop's channel to Android: `droidc host-link` under the supervisor (for the session bus and
     * the session's settings), JSON lines both ways. See [io.github.keplersj.selkie.link.GuestLink].
     * [answers] are the portals' questions the host answers, which host-link offers apps only then.
     */
    fun hostLink(answers: String? = null): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/usr/bin/droidc", "host-link"),
            extra = sessionDefaults + joinUserServices + listOfNotNull(answers?.let { "DROIDC_HOST_ANSWERS" to it }))

    /**
     * The guest's media players for Android: `droidc media` under the supervisor (for the session bus),
     * which prints them as JSON lines and takes commands such as `play-pause <player>` on stdin.
     */
    fun media(timeout: Int = AUDIO_OUT_WAIT_SECONDS): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/usr/bin/droidc", "media", "--timeout", timeout.toString()), extra = sessionDefaults + joinUserServices)

    /**
     * The host file behind [guestPath] in this container: through the binds (the longest match wins),
     * else under the rootfs. Null for relative paths, `..`, the kernel's own trees, and anything that
     * resolves outside the rootfs and the bound directories (a symlink to elsewhere, say).
     */
    fun hostPath(guestPath: String): File? {
        if (!guestPath.startsWith("/") || guestPath.split('/').any { it == ".." }) return null
        if (listOf("/dev", "/proc", "/sys").any { guestPath == it || guestPath.startsWith("$it/") }) return null
        val binds = listOf(env.guestTmp.path to "/tmp", env.guestRun.path to "/run") +
            spec.binds.map { it.host to it.guest }
        val hit = binds.filter { (_, g) ->
            val dir = g.trimEnd('/')
            guestPath == dir || guestPath.startsWith("$dir/")
        }.maxByOrNull { it.second.length }
        val (base, rest) = if (hit != null) File(hit.first) to guestPath.removePrefix(hit.second.trimEnd('/'))
            else File(spec.rootfs) to guestPath
        val f = File(base, rest.trimStart('/'))
        val real = runCatching { f.canonicalFile }.getOrNull() ?: return null
        val roots = (listOf(spec.rootfs) + binds.map { it.first }).mapNotNull { runCatching { File(it).canonicalFile }.getOrNull() }
        return real.takeIf { r -> roots.any { root -> r == root || r.path.startsWith(root.path + File.separator) } }
    }

    /**
     * `droidc spawn-server` on the host, behind the guest's sudo/su/pkexec: for each request it starts this
     * container's proot again as fake root (`-0`) with the requested command. Only our own uid is served.
     * With [ask] (`DROIDC_SPAWNER_ASK`) it first asks Selkie on its stdout and waits for the answer on its
     * stdin, a channel the guest can't reach (see [io.github.keplersj.selkie.service.RootAskHost]).
     */
    fun spawnServer(ask: Boolean = true): Invocation = Invocation(
        guestCommand(env.droidcCommand + listOf("spawn-server", "--socket", env.spawnerSocket, "--uid", env.uid.toString(),
            "--") + (direct?.let { directArgs(it, rootMode = true) } ?: prootArgs(rootMode = true))),
        linkedMapOf("HOME" to env.filesDir.path, "TMPDIR" to env.cacheDir.path, "PATH" to "/system/bin").apply {
            if (direct == null) {
                // The launcher it starts is proot, which needs these as every other proot does.
                put("PROOT_TMP_DIR", env.prootTmp.path)
                put("PROOT_L2S_DIR", env.prootL2s.path); put("PROOT_HOSTNAME", env.hostname)
                put("PROOT_EVDEV", env.gamepadDir.path)
                put("PROOT_FAIL_LOG", env.prootFailLog.path)
                putAll(env.prootLoaderEnv)
            }
            putAll(env.droidcLaunchEnv)
            if (ask) put(SPAWNER_ASK_ENV, "1")
        },
    )

    /** The guest root the spawner's commands run in, for showing which program a root request names. */
    val rootfs: String get() = spec.rootfs

    /**
     * The deployment's graphical session (`droidc supervise --session`), shown by Selkie's compositor on
     * `$XDG_RUNTIME_DIR/wayland-0`. [width]/[height] are the session size in pixels, [scale] the
     * session scale (`{scale}`; a `screencast` session sets its monitor to it, see `DisplayScale`).
     *
     * With [light] (a watch) the session brings its own services and no user manager: nothing else
     * there keeps a container's services, and the memory a user manager takes is the shell's. droidc
     * then starts the buses itself, the system bus and its stand-ins included. [guestEnv] is added
     * to the session's environment.
     */
    fun graphicalSession(
        width: Int, height: Int, scale: Float = 1f, sessionId: String? = null, pidFile: File? = null,
        light: Boolean = false, guestEnv: Map<String, String> = emptyMap(),
    ): Invocation {
        val inv = command(listOf("/usr/bin/droidc", "supervise", "--session", "--systemd", if (light) "off" else "auto") +
            (if (sessionId != null) listOf("--session-id", sessionId) else emptyList()) +
            listOf("--width", width.toString(), "--height", height.toString(), "--scale", scale.toString()),
            extra = systemdDiagnostics + sessionDefaults + (if (light) emptyMap() else joinUserServices) +
                mapOf("WAYLAND_DISPLAY" to EngineEnv.WAYLAND_DISPLAY) + guestEnv, pidFile = pidFile)
        return inv
    }

    /**
     * One app of the deployment on its own ([argv] from its desktop entry), shown full screen by Selkie's
     * compositor like the session, with the session's services but no desktop around it.
     */
    fun app(argv: List<String>, display: String = EngineEnv.WAYLAND_DISPLAY, pidFile: File? = null): Invocation {
        require(argv.isNotEmpty()) { "no command" }
        return command(listOf("/usr/bin/droidc", "supervise", "--systemd", "auto", "--") + argv,
            extra = systemdDiagnostics + sessionDefaults + joinUserServices + waylandOnly +
                mapOf("WAYLAND_DISPLAY" to display), pidFile = pidFile)
    }

    /**
     * [argv] opened in the container's running desktop. Like a program started from a terminal, it
     * gets the desktop's own display from the record `droidc supervise --session` writes, which it
     * waits up to a minute for: a desktop that is still starting has written none.
     */
    fun inDesktop(argv: List<String>, pidFile: File? = null): Invocation {
        require(argv.isNotEmpty()) { "no command" }
        return command(listOf("/bin/sh", "-c", WAIT_FOR_DESKTOP, "selkie") + argv,
            extra = sessionDefaults + joinUserServices, pidFile = pidFile)
    }

    /** Toolkits that would try X11 first (there is no X server) go straight to Wayland. */
    private val waylandOnly: Map<String, String> = mapOf(
        "XDG_SESSION_TYPE" to "wayland",
        "GDK_BACKEND" to "wayland",
        "QT_QPA_PLATFORM" to "wayland",
        "SDL_VIDEODRIVER" to "wayland",
        "MOZ_ENABLE_WAYLAND" to "1",
        "ELECTRON_OZONE_PLATFORM_HINT" to "wayland",
    )

    /** droidc's own diagnostics for the user manager (its messages, units' output), in debug builds. */
    private val systemdDiagnostics: Map<String, String> get() = if (env.debug) mapOf(
        "DROIDC_JOURNAL" to "stderr", "DROIDC_SYSTEMD_STDIO" to "inherit",
        "DROIDC_SYSTEMD_LOG_LEVEL" to "info",
        "CGSHIM_TRACE" to "1",
    ) else emptyMap()

    private val sessionDefaults: Map<String, String> = mapOf(
        // No GPU is passed through yet: guest GL is Mesa's llvmpipe.
        "LIBGL_ALWAYS_SOFTWARE" to "1",
        // PipeWire's access module runs a Flatpak check on each client through /proc/<pid>/root,
        // which Android hides; the check then fails and every client (Mutter's screen-cast stream,
        // the portal) is restricted to nothing ("No node factory discovered"). The manager socket of
        // PipeWire's default configuration skips that check. Flatpak apps get their own environment
        // and keep using the checked socket.
        "PIPEWIRE_REMOTE" to "pipewire-0-manager",
    )

    companion object {
        /** droidc's record of the desktop's display, under the guest's `$XDG_RUNTIME_DIR` (droidc, `session_env.rs`). */
        const val DESKTOP_RECORD = "droidc/session.env"
        internal const val WAIT_FOR_DESKTOP = "i=0; while [ ! -e \"\$XDG_RUNTIME_DIR/$DESKTOP_RECORD\" ] && [ \$i -lt 60 ]; " +
            "do sleep 1; i=\$((i+1)); done; exec /usr/bin/droidc supervise -- \"\$@\""

        /** Where the guest's adb server listens (`droidc adb`'s default too). */
        const val ADB_SERVER_SOCKET = "localfilesystem:/run/droidc-adb.sock"

        /**
         * Seconds a session's `droidc supervise` waits for Selkie's [userServices] keeper before starting
         * one itself (inside its own proot, so it would end with that session).
         */
        const val USER_SERVICES_WAIT_SECONDS = 10
        /** How long `droidc audio-out` waits for the desktop's PipeWire to answer. */
        const val AUDIO_OUT_WAIT_SECONDS = 120
        private val joinUserServices = mapOf("DROIDC_USER_SERVICES_WAIT" to USER_SERVICES_WAIT_SECONDS.toString())

        /** Where `droidc supervise --systemd` looks for the cgroup shim (DROIDC_CGSHIM's default). */
        const val CGSHIM_GUEST_PATH = "/usr/lib/droidc/cgshim.so"
        /** Where `droidc supervise` looks for the network-interface shim (DROIDC_IFSHIM's default). */
        const val IFSHIM_GUEST_PATH = "/usr/lib/droidc/ifshim.so"
        /** Where `droidc supervise` looks for the USB shim (DROIDC_USBSHIM's default). */
        const val USBSHIM_GUEST_PATH = "/usr/lib/droidc/usbshim.so"
        const val XRSHIM_GUEST_PATH = "/usr/lib/droidc/xrshim.so"
        /** Where `droidc supervise` looks for the udmabuf shim (DROIDC_BUFSHIM's default). */
        const val BUFSHIM_GUEST_PATH = "/usr/lib/droidc/bufshim.so"
        /** Where `droidc supervise` looks for the Flatpak identity shim (DROIDC_PROCSHIM's default). */
        const val PROCSHIM_GUEST_PATH = "/usr/lib/droidc/procshim.so"
        /** Where droidc looks for the portal frontend it gives an image without one (DROIDC_PORTAL's default). */
        const val PORTAL_GUEST_PATH = "/usr/lib/droidc/portal.tar.zst"
        /** Makes `droidc spawn-server` ask the host before each root command (droidc's `spawn::ASK_ENV`). */
        const val SPAWNER_ASK_ENV = "DROIDC_SPAWNER_ASK"
    }
}
