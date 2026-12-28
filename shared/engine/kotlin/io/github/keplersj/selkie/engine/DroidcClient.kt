package io.github.keplersj.selkie.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

private val SHELL_SPEC = listOf("shell-spec")

/** Keeps the last [capacity] lines for error display. */
class RingBuffer(private val capacity: Int = 60) {
    private val lines = ArrayDeque<String>()
    @Synchronized fun add(line: String) {
        if (lines.size == capacity) lines.removeFirst()
        lines.addLast(line)
    }
    @Synchronized fun snapshot(): List<String> = lines.toList()
    @Synchronized fun text(): String = lines.joinToString("\n")
}

/** Builds droidc argv. Separate from the process plumbing so it is trivially unit-testable. */
object DroidcArgs {
    /**
     * Whether [args] checks an image's signature. Before these the client removes `policy.json`, and droidc
     * writes its built-in list again: Selkie has no way to add a publisher, and outside root mode a
     * container can reach the file, so a list changed from inside one must not be the one used.
     */
    fun verifies(args: List<String>): Boolean = args.firstOrNull() in setOf("pull", "switch", "upgrade")

    /** Download and check an image without changing any container. */
    fun pull(ref: String): List<String> = listOf("pull", ref)
    /** `gc` that also forgets the images [pull] downloaded. */
    val gcPulled: List<String> = listOf("gc", "--pulled")
    /** What an engine that can say ahead of a clean-up what it frees lists among its features. */
    const val GC_PLAN = "gc-plan"
    /** Says what `gc` would remove, removing nothing. Only for an engine with [GC_PLAN]. */
    fun gcPlan(pulled: Boolean = false, dropPrevious: Boolean = false): List<String> =
        listOfNotNull("gc", "--dry-run", "--pulled".takeIf { pulled }, "--drop-previous".takeIf { dropPrevious })
    /** `gc` that also removes the version the container could go back to. Only for an engine with [GC_PLAN]. */
    val gcDropPrevious: List<String> = listOf("gc", "--drop-previous")
    fun global(env: EngineEnv, json: Boolean): List<String> = buildList {
        addAll(env.droidcCommand)
        add("--root"); add(env.droidcRoot.path)
        // Only named containers pass the flag, so the default container still works with a droidc
        // from before containers.
        if (!env.isDefaultContainer) { add("--container"); add(env.container) }
        if (json) add("--json")
        if (env.dns.isNotEmpty()) { add("--dns"); add(env.dns.joinToString(",")) }
    }

    fun sessionSet(renderer: String, exec: String, services: String?, name: String?, formFactors: List<String> = emptyList()): List<String> = buildList {
        add("session"); add("set")
        add("--renderer"); add(renderer)
        add("--exec"); add(exec)
        if (!services.isNullOrBlank()) { add("--services"); add(services) }
        if (!name.isNullOrBlank()) { add("--name"); add(name) }
        if (formFactors.isNotEmpty()) { add("--form-factors"); add(formFactors.joinToString(",")) }
    }

    val containerList: List<String> = listOf("container", "list")
    fun containerRm(name: String): List<String> = listOf("container", "rm", name)

    /**
     * Root mode lets droidc make real hard links (`auto`; link2symlink only where link(2) fails)
     * and apply the image's owners/setuid to the new deployment (`--apply-ownership`).
     */
    fun switch(ref: String, insecure: Boolean, links: String = "link2symlink", root: Boolean = false): List<String> = buildList {
        add("switch"); add(ref)
        if (insecure) add("--insecure-allow-unsigned")
        add("--links"); add(if (root) "auto" else links)
        if (root) add("--apply-ownership")
    }

    fun fixOwnership(undo: Boolean): List<String> =
        if (undo) listOf("fix-ownership", "--undo") else listOf("fix-ownership")
}

/**
 * Runs droidc as a subprocess. stdout is NDJSON (parsed into [DroidcEvent]); stderr goes to
 * [EngineEnv.droidcLog] and its tail is exposed via [stderrTail] for error cards.
 */
class DroidcClient internal constructor(
    private val env: EngineEnv,
    private val findUpdatedEmojiFont: () -> File?,
) {
    constructor(env: EngineEnv) : this(env, ::updatedAndroidEmojiFont)

    /** Whether mutating commands run as root (root mode with an su binary). */
    val useRoot: Boolean get() = env.useRoot

    private val tail = RingBuffer()

    /** Last stderr/log lines of the most recent run. */
    fun stderrTail(): String = tail.text()

    /** droidc's own environment (also what root mode passes through `env -i`). */
    private fun droidcEnv(args: List<String>, asRoot: Boolean): Map<String, String> = linkedMapOf(
        "HOME" to env.filesDir.path, "TMPDIR" to env.cacheDir.path, "PATH" to "/system/bin",
    ).apply {
        putAll(env.droidcLaunchEnv)
        if (!asRoot && !env.useRoot && args == SHELL_SPEC) {
            findUpdatedEmojiFont()?.let { put("DROIDC_ANDROID_FONT", it.path) }
        }
    }

    /**
     * Streams events for `droidc --json <args>`; [asRoot] runs it through `su` (root mode).
     * Cancelling the collector kills the process, and as root also the root pid (with Magisk the
     * root process is not our child).
     */
    fun events(args: List<String>, asRoot: Boolean = false): Flow<DroidcEvent> = callbackFlow {
        // Created by the app, so the root droidc hands what it makes back to the app uid.
        env.droidcRoot.mkdirs()
        env.cacheDir.mkdirs()
        if (DroidcArgs.verifies(args)) File(env.droidcRoot, "policy.json").delete()
        tail.snapshot() // keep previous run until new lines arrive
        val su = env.su
        if (asRoot && su == null) {
            trySend(DroidcEvent.Result(false, null, DroidcError(ErrorKind.INTERNAL, "root mode: no su binary")))
            close(); return@callbackFlow
        }
        val argv = DroidcArgs.global(env, json = true) + args
        val commandEnv = droidcEnv(args, asRoot)
        val pb = if (asRoot && su != null) ProcessBuilder(RootShell.su(su, argv, commandEnv, RootShell.PID_ON_STDOUT))
            .also { it.environment().apply { clear(); putAll(RootShell.suEnv(env.filesDir)) } }
        else ProcessBuilder(argv).also { it.environment().apply { clear(); putAll(commandEnv) } }
        pb.redirectError(ProcessBuilder.Redirect.appendTo(env.droidcLog))
        val proc = try { pb.start() } catch (e: Exception) {
            trySend(DroidcEvent.Result(false, null, DroidcError(ErrorKind.INTERNAL,
                "cannot start ${env.droidcBin}: ${e.message}")))
            close(); return@callbackFlow
        }
        val sawResult = AtomicReference(false)
        val rootPid = AtomicReference<Int?>(null)
        val reader = Thread {
            try {
                proc.inputStream.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        if (asRoot && rootPid.get() == null) RootShell.parsePid(line)?.let { rootPid.set(it); continue }
                        val ev = NdjsonParser.parseLine(line) ?: continue
                        when (ev) {
                            is DroidcEvent.Log -> tail.add("[${ev.level}] ${ev.message}")
                            is DroidcEvent.Result -> sawResult.set(true)
                            else -> {}
                        }
                        trySend(ev)
                    }
                }
                val code = proc.waitFor()
                tail.add("exit status $code")
                if (!sawResult.get()) {
                    trySend(DroidcEvent.Result(false, null, DroidcError(ErrorKind.INTERNAL,
                        "droidc exited with status $code without a result" + readLogTail())))
                }
            } catch (_: Exception) {
            } finally { close() }
        }
        reader.isDaemon = true
        reader.start()
        awaitClose {
            val pid = rootPid.get()
            if (su != null && pid != null && !sawResult.get()) {
                // Cancelled while running as root: droidc is crash-safe and recovers next time.
                Thread { runCatching { ProcessBuilder(RootShell.kill(su, pid)).start().waitFor() } }.start()
            }
            proc.destroyForcibly()
        }
    }.flowOn(Dispatchers.IO)

    private fun readLogTail(): String = try {
        val lines = env.droidcLog.readLines().takeLast(15)
        lines.forEach { tail.add(it) }
        if (lines.isEmpty()) "" else "\n" + lines.joinToString("\n")
    } catch (_: Exception) { "" }

    /** Runs to completion, forwarding events to [onEvent]. */
    suspend fun run(args: List<String>, asRoot: Boolean = false, onEvent: suspend (DroidcEvent) -> Unit = {}): DroidcOutcome {
        var result: DroidcEvent.Result? = null
        events(args, asRoot).collect { ev ->
            onEvent(ev)
            if (ev is DroidcEvent.Result) result = ev
        }
        val r = result ?: DroidcEvent.Result(false, null, DroidcError(ErrorKind.INTERNAL, "no result"))
        return if (r.ok) DroidcOutcome.Success(r.data)
        else DroidcOutcome.Failure(r.error ?: DroidcError(), readLogTailSafe())
    }

    private fun readLogTailSafe(): String = tail.text().ifBlank { readLogTail() }

    suspend fun status(): DroidcOutcome = run(listOf("status"))
    suspend fun shellSpec(): DroidcOutcome = run(SHELL_SPEC)
    /** The spec for the direct launcher: its binds add patched copies of the loader and libc. */
    suspend fun directShellSpec(): DroidcOutcome = run(SHELL_SPEC + listOf("--launcher", "direct"))
    suspend fun platform(): DroidcOutcome = run(listOf("platform"))
    /** The current deployment's applications, from its desktop entries (`droidc apps`). */
    suspend fun apps(): DroidcOutcome = run(listOf("apps"))
    /** Every container under the root (`droidc container list`); the env's own container doesn't matter. */
    suspend fun listContainers(): DroidcOutcome = run(DroidcArgs.containerList)
    /** Removes deployments and blobs no container references. */
    suspend fun gc(asRoot: Boolean = env.useRoot): DroidcOutcome = run(listOf("gc"), asRoot)
    /** As [gc], and also forgets the images downloaded ahead of use. Only for an engine that [canPull]. */
    suspend fun gcPulled(): DroidcOutcome = run(DroidcArgs.gcPulled, false)

    /** Whether this engine has `pull`: older ones answer its `--help` with a usage error. */
    suspend fun canPull(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            env.prootTmp.mkdirs()
            val pb = ProcessBuilder(env.droidcCommand + listOf("pull", "--help")).redirectErrorStream(true)
            pb.environment().apply { clear(); putAll(env.droidcLaunchEnv); put("PATH", "/system/bin") }
            val p = pb.start()
            p.inputStream.readBytes()
            p.waitFor() == 0
        }.getOrDefault(false)
    }
    /** Deletes a named container's deployments, /var, /home and session, then GCs unused images. */
    suspend fun removeContainer(name: String, asRoot: Boolean = false): DroidcOutcome = run(DroidcArgs.containerRm(name), asRoot)

    /** Writes the session override (`droidc session set`); `exec`/`services` are JSON as in the labels. */
    suspend fun setSession(renderer: String, exec: String, services: String?, name: String?, formFactors: List<String> = emptyList()): DroidcOutcome =
        run(DroidcArgs.sessionSet(renderer, exec, services, name, formFactors))
    suspend fun clearSession(): DroidcOutcome = run(listOf("session", "clear"))

    val containerList: List<String> = listOf("container", "list")
    fun containerRm(name: String): List<String> = listOf("container", "rm", name)

    // Read-only commands (status, shell-spec) never need root: droidc hands records back to the app.
    fun switch(ref: String, insecure: Boolean): Flow<DroidcEvent> =
        events(DroidcArgs.switch(ref, insecure, root = env.useRoot), asRoot = env.useRoot)
    /** Never as root: nothing is unpacked, and the blobs belong to the app. */
    fun pull(ref: String): Flow<DroidcEvent> = events(DroidcArgs.pull(ref), asRoot = false)
    fun upgrade(): Flow<DroidcEvent> = events(listOf("upgrade"), asRoot = env.useRoot)
    fun rollback(): Flow<DroidcEvent> = events(listOf("rollback"), asRoot = env.useRoot)
    /** Always as root: apply the image's ownership, or ([undo]) give everything back to the app. */
    fun fixOwnership(undo: Boolean): Flow<DroidcEvent> = events(DroidcArgs.fixOwnership(undo), asRoot = true)

    /**
     * Whether droidc can seal this container here (`seal-check`, as root): false when it says no, when
     * it fails, and from an engine that has no such command.
     */
    suspend fun canSeal(): Boolean =
        io.github.keplersj.selkie.trust.Sealing.answer((run(listOf("seal-check"), asRoot = true) as? DroidcOutcome.Success)?.data)

    /** `droidc --version` (human text, no --json). */
    suspend fun version(): String = withContext(Dispatchers.IO) {
        runPlain(env.droidcCommand + "--version", env.droidcLaunchEnv)
    }

    suspend fun versionInfo(): EngineVersion? = withContext(Dispatchers.IO) {
        val result = runCatching {
            NdjsonParser.parseLine(runPlain(env.droidcCommand + listOf("--json", "version"), env.droidcLaunchEnv))
        }.getOrNull() as? DroidcEvent.Result
        val data = result?.takeIf { it.ok }?.data as? kotlinx.serialization.json.JsonObject
        data?.let(::parseEngineVersion)
    }

    /** `libproot.so --version`, first lines. */
    suspend fun prootVersion(): String = withContext(Dispatchers.IO) {
        runPlain(listOf(env.prootBin.path, "--version"), 
            env.prootLoaderEnv + ("PROOT_TMP_DIR" to env.prootTmp.path))
    }

    private fun runPlain(cmd: List<String>, extraEnv: Map<String, String> = emptyMap()): String = try {
        env.prootTmp.mkdirs()
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment().apply { clear(); putAll(extraEnv); put("PATH", "/system/bin") }
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        out.lineSequence().firstOrNull { it.isNotBlank() } ?: "(no output)"
    } catch (e: Exception) { "unavailable (${e.message})" }
}
