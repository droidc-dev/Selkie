package io.github.keplersj.selkie.proot

import io.github.keplersj.selkie.engine.DroidcArgs
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.RootShell
import io.github.keplersj.selkie.engine.ShellSpec
import java.io.File

/**
 * Root mode's counterpart of [ProotCommandBuilder]: `su -c` running `libdroidc.so enter`, which
 * unshares namespaces, mounts a private /proc, /sys, /dev, /run and /tmp, binds the deployment's
 * binds and chroots (droidc design doc, "`enter`"). Pure, so the argv is unit-tested. Sealed, the
 * guest's root is root only inside a user namespace of the container's own.
 *
 * Selkie adds only what droidc cannot know: the guest droidc binary, the generated resolv.conf, and
 * the SELinux hiding files. The guest runs as root, so no passwd/group overlay for the app uid, and
 * /proc is the real one, so no fake /proc files.
 */
class EnterCommandBuilder(
    private val env: EngineEnv,
    private val spec: ShellSpec,
    private val resolvConf: File = File(env.guestGenerated, "resolv.conf"),
    /** guest path -> generated host file or dir (from [GuestFiles.prepareSelinuxHiding]). */
    private val overlays: Map<String, File> = emptyMap(),
    /** Run the container sealed off (`--seal`); only when [io.github.keplersj.selkie.trust.Sealing] says it can be. */
    private val seal: Boolean = false,
) {
    fun enterArgs(guestCmd: List<String>): List<String> = buildList {
        addAll(DroidcArgs.global(env, json = false))
        add("enter")
        fun bind(host: String, guest: String) { add("--bind"); add("$host:$guest") }
        bind(env.droidcGuestBin.path, "/usr/bin/droidc")
        bind(resolvConf.path, "/etc/resolv.conf")
        for ((guest, host) in overlays.toSortedMap()) bind(host.path, guest)
        add("--hostname"); add("selkie")
        if (seal) add("--seal")
        add("--")
        addAll(guestCmd)
    }

    /** As root through su; the root shell writes its pid to [pidFile] so Selkie can stop it. */
    fun command(guestCmd: List<String>, pidFile: File): Invocation {
        val su = env.su ?: error("root mode needs su")
        val droidcEnv = linkedMapOf("HOME" to env.filesDir.path, "TMPDIR" to env.cacheDir.path, "PATH" to "/system/bin")
            .apply { putAll(env.droidcLaunchEnv) }
        return Invocation(
            RootShell.su(su, enterArgs(guestCmd), droidcEnv, RootShell.pidToFile(pidFile) + "; umask 022"),
            RootShell.suEnv(env.filesDir) + mapOf("TERM" to (spec.env["TERM"] ?: "xterm-256color")),
        )
    }

    /** Interactive login shell under the guest supervisor. */
    fun interactiveShell(pidFile: File): Invocation =
        command(listOf("/usr/bin/droidc", "supervise", "--", "/bin/bash", "-l"), pidFile)
}
