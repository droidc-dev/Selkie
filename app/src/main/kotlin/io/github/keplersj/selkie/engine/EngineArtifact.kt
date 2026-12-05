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
 */
class EngineArtifact internal constructor(
    private val env: EngineEnv,
    private val store: EngineStore,
    private val publish: (Path, Path) -> Unit,
) {
    constructor(env: EngineEnv, store: EngineStore = EngineStore(env.enginesDir)) :
        this(env, store, { staging, target -> Files.move(staging, target, ATOMIC_MOVE); Unit })

    suspend fun stage(
        reference: String,
        pull: suspend (List<String>) -> DroidcOutcome = { DroidcClient(env.copy(engineDir = null)).run(it) },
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

    private fun deleteTree(file: File) {
        if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) {
            file.setWritable(true)
            file.listFiles()?.forEach(::deleteTree)
        }
        Files.deleteIfExists(file.toPath())
    }

    companion object {
        private const val PROTOCOL = "io.github.droidc.host-link.protocol"
        private val lock = Mutex()
        private val PROTOCOL_VALUE = Regex("[0-9]+")
        private val REFERENCE = Regex(
            "[a-z0-9]+(?:[._-]+[a-z0-9]+)*(?::[0-9]+)?(?:/[a-z0-9]+(?:[._-]+[a-z0-9]+)*)*@(?<digest>sha256:[0-9a-f]{64})"
        )
        private val REQUIRED_FILES = listOf("libdroidc.so", "libdroidc-guest.so", "libcgshim.so", "libifshim.so", "libusbshim.so")

        fun digestOf(reference: String): String? = REFERENCE.matchEntire(reference)?.groups?.get("digest")?.value
    }
}
