package io.github.keplersj.selkie.proot

import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.ShellSpec

/**
 * droidc's direct launcher as Selkie uses it (droidc `docs/design/direct-launcher.md`): a second way to
 * run a container's programs without root, much faster than proot at opening files and starting
 * programs, and with less of Linux played (no System V IPC, no game controllers, and a program that
 * sandboxes itself with seccomp may not start). So it is a per-container setting that is off by default,
 * it runs the container's terminals and root commands only, and a container uses it only after
 * [selfTest] passes there; otherwise everything stays on proot.
 */
object DirectLauncher {
    /** The engine feature (`droidc version`) that says `shell-spec --launcher direct` exists. */
    const val FEATURE = "launcher-direct"

    /** What [selfTest] prints last when the container's programs run under the launcher. */
    const val OK = "selkie-direct-ok"

    /**
     * A command that fails unless the launcher can do here what a shell needs of it: start a dynamically
     * linked program (so the loader and libc bound from droidc's cache work with this device's kernel
     * and its system call filter), have that program start others, and show them the guest's tree.
     */
    val selfTest: List<String> = listOf("/bin/sh", "-c",
        "test -r /etc/os-release && test \"\$(/usr/bin/env sh -c 'cd /usr && pwd')\" = /usr && echo $OK")

    /** How long [selfTest] may take. It is three small programs; proot takes well under a second. */
    const val SELF_TEST_TIMEOUT_MS = 20_000L

    /** Whether [selfTest] passed, from its exit status (null: it did not end in time) and output. */
    fun passed(exit: Int?, output: String): Boolean =
        exit == 0 && output.lineSequence().lastOrNull { it.isNotBlank() }?.trim() == OK

    /**
     * Why [env]'s container cannot use the launcher, in words for its settings; null when it can be
     * tried. [features] are the engine's (null: unknown, an engine too old to say).
     */
    fun unavailable(env: EngineEnv, features: Set<String>?): String? = when {
        env.useRoot -> "Not used in root mode"
        !env.hasDirectLauncher -> "This build of Selkie doesn't include the direct launcher"
        FEATURE !in features.orEmpty() -> "This container's engine is older than the direct launcher"
        else -> null
    }

    /**
     * Runs [test] (a builder's `directSelfTest`) and says whether it passed, with what it printed for
     * the container's log. Blocking, for at most [timeoutMs].
     */
    fun check(test: Invocation, timeoutMs: Long = SELF_TEST_TIMEOUT_MS): Pair<Boolean, String> = try {
        val pb = ProcessBuilder(test.argv).redirectErrorStream(true)
        pb.environment().apply { clear(); putAll(test.env) }
        val p = pb.start()
        p.outputStream.close()
        val out = StringBuffer()
        val reader = Thread { runCatching { p.inputStream.bufferedReader().use { out.append(it.readText()) } } }
            .apply { isDaemon = true; start() }
        val ended = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!ended) p.destroyForcibly()
        reader.join(1000)
        val text = out.toString().trim()
        passed(if (ended) p.exitValue() else null, text) to
            (if (ended) text else "$text\n(no answer in ${timeoutMs / 1000} s)".trim())
    } catch (e: java.io.IOException) {
        false to "could not start: ${e.message}"
    }

    /** Whether [spec] is one `shell-spec --launcher direct` gave, with the hook's place in the guest. */
    fun usable(spec: ShellSpec?): Boolean = spec?.launcher?.let { it.kind == "direct" && !it.hook.isNullOrEmpty() } == true
}
