package io.github.keplersj.selkie.engine

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stages an engine without activating it. The caller must supply a digest-pinned reference:
 * artifact pull returns annotations, not the digest resolved from a tag.
 *
 * The bundled engine's `artifact pull` checks the cosign signature (on the platform manifest or the
 * index named by the digest) against its trust policy, and returns the annotations of the verified
 * platform manifest. Only those annotations are read here: the engine must speak a supported
 * host-link protocol and must not need a newer Selkie than [selkieVersion].
 */
class EngineArtifact internal constructor(
    private val env: EngineEnv,
    private val store: EngineStore,
    private val selkieVersion: String,
    private val publish: (Path, Path) -> Unit,
) {
    constructor(
        env: EngineEnv,
        store: EngineStore = EngineStore(env.enginesDir),
        selkieVersion: String = io.github.keplersj.selkie.BuildConfig.VERSION_NAME,
    ) : this(env, store, selkieVersion, { staging, target -> Files.move(staging, target, ATOMIC_MOVE); Unit })

    internal constructor(env: EngineEnv, store: EngineStore, publish: (Path, Path) -> Unit) :
        this(env, store, io.github.keplersj.selkie.BuildConfig.VERSION_NAME, publish)

    /**
     * Pulls [reference] with the bundled engine, checks it, and publishes it sealed under its digest.
     * [accept] sees the verified annotations after the built-in checks and may reject the engine by
     * throwing an [IOException]; nothing is published then.
     */
    suspend fun stage(
        reference: String,
        accept: (JsonObject) -> Unit = {},
        // Always the bundled engine, and never through su: the files must belong to the app.
        pull: suspend (List<String>) -> DroidcOutcome = {
            DroidcClient(env.copy(engineDir = null, rootMode = false)).run(it)
        },
    ): String = lock.withLock {
        val digest = digestOf(reference) ?: throw IllegalArgumentException("Expected a digest-pinned engine reference")
        if (store.isBad(digest)) throw IOException("Engine is marked bad")
        val target = store.dirFor(digest).toPath()
        if (Files.exists(target, NOFOLLOW_LINKS)) throw IOException("Engine destination already exists")
        Files.createDirectories(env.enginesDir.toPath())
        val staging = File(env.enginesDir, ".pull-${UUID.randomUUID()}").toPath()
        try {
            val outcome = pull(listOf("artifact", "pull", reference, "--dest", staging.toString()))
            val annotations = (outcome as? DroidcOutcome.Success)?.data as? JsonObject
                ?: throw IOException("Engine pull failed or returned no annotations")
            val protocol = (annotations[PROTOCOL] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (protocol == null || !PROTOCOL_VALUE.matches(protocol) || !isSupported(protocol.toIntOrNull())) {
                throw IOException("Unsupported engine host-link protocol")
            }
            checkSelkieVersion(annotations)
            accept(annotations)
            if (!Files.isDirectory(staging, NOFOLLOW_LINKS) ||
                REQUIRED_FILES.any { !Files.isRegularFile(staging.resolve(it), NOFOLLOW_LINKS) }) {
                throw IOException("Engine artifact is missing required files")
            }
            if (!staging.resolve("libdroidc-guest.so").toFile().setExecutable(true, false)) {
                throw IOException("Cannot make guest engine executable")
            }
            store.sealDirectory(staging)
            if (Files.exists(target, NOFOLLOW_LINKS)) throw IOException("Engine destination already exists")
            publish(staging, target)
            digest
        } finally {
            if (Files.exists(staging, NOFOLLOW_LINKS)) deleteTree(staging.toFile())
        }
    }

    private fun checkSelkieVersion(annotations: JsonObject) {
        val min = (annotations[MIN_SELKIE] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.let(SemVer::parse) ?: throw IOException("Engine has no valid minimum Selkie version")
        val ours = SemVer.parse(selkieVersion) ?: throw IOException("Selkie version is not SemVer: $selkieVersion")
        if (ours < min) throw IOException("Engine needs Selkie $min or newer")
    }

    private fun deleteTree(file: File) {
        if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) {
            file.setWritable(true)
            file.listFiles()?.forEach(::deleteTree)
        }
        Files.deleteIfExists(file.toPath())
    }

    companion object {
        private const val PROTOCOL = "io.github.droidc.host-link.protocol"
        private const val MIN_SELKIE = "io.github.droidc.selkie.min-version"
        const val VERSION = "org.opencontainers.image.version"
        const val REVISION = "org.opencontainers.image.revision"
        private val lock = Mutex()
        private val PROTOCOL_VALUE = Regex("[0-9]+")
        private val REFERENCE = Regex(
            "[a-z0-9]+(?:[._-]+[a-z0-9]+)*(?::[0-9]+)?(?:/[a-z0-9]+(?:[._-]+[a-z0-9]+)*)*@(?<digest>sha256:[0-9a-f]{64})"
        )
        internal val REQUIRED_FILES = listOf("libdroidc.so", "libdroidc-guest.so", "libcgshim.so", "libifshim.so", "libusbshim.so")

        fun digestOf(reference: String): String? = REFERENCE.matchEntire(reference)?.groups?.get("digest")?.value
    }
}
