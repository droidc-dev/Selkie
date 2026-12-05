package io.github.keplersj.selkie.engine

import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Keeps the engine current in builds that may download one (`BuildConfig.ENGINE_UPDATES`; never in a
 * Play build). [check] finds the newest stable release, pulls it by index digest with the bundled
 * engine, which verifies its signature, and leaves it `pending`. [activate] makes the pending engine
 * the active one only when no session runs, after it answers `version` through linker64 with a host-link
 * protocol Selkie supports. A downloaded engine that fails is marked bad by its index digest and the
 * bundled engine takes over ([engineFailed]).
 *
 * Signature checks stay in droidc: nothing here authenticates bytes. The registry lookup only chooses a
 * digest, and the compatibility values come from the annotations `artifact pull` returns, which are the
 * verified platform manifest's.
 *
 * Every function does file and process I/O: call them off the main thread.
 */
class EngineUpdater(
    private val enabled: Boolean,
    private val store: EngineStore,
    /** [EngineRegistry.discover]: the newest stable release tag and its digest. Blocking. */
    private val discover: () -> EngineRegistry.Release,
    /** [EngineArtifact.stage]: pulls a digest-pinned reference, runs the check, returns the digest. */
    private val stage: suspend (reference: String, accept: (JsonObject) -> Unit) -> String,
    /** `--json version` of the engine in a directory, started through linker64; null if it failed. */
    private val probe: suspend (File) -> EngineVersion?,
    /** `--json version` of the bundled engine. */
    private val bundled: suspend () -> EngineVersion?,
) {
    sealed interface Check {
        data object Disabled : Check
        data object UpToDate : Check
        data class Staged(val digest: String, val version: String) : Check
        data class Rejected(val reason: String) : Check
        data class Failed(val reason: String) : Check
    }

    sealed interface Activation {
        data object Disabled : Activation
        data object NothingPending : Activation
        data object Busy : Activation
        data class Activated(val digest: String) : Activation
        data class Failed(val digest: String, val reason: String) : Activation
    }

    private val lock = Mutex()

    suspend fun check(): Check {
        if (!enabled) return Check.Disabled
        return lock.withLock { checkLocked() }
    }

    private suspend fun checkLocked(): Check {
        val release = try { discover() } catch (e: IOException) { return Check.Failed(e.message ?: "discovery failed") }
        val digest = release.digest
        if (!release.index) return Check.Rejected("${release.tag} is not an image index")
        if (EngineArtifact.digestOf(release.reference) != digest) return Check.Rejected("unexpected engine reference")
        if (store.isBad(digest)) return Check.Rejected("$digest is marked bad")
        if (digest == store.current() || digest == store.pending()) return Check.UpToDate
        val floor = newestKnown()
        // The tag is unsigned, so this only saves a pull; the signed version is checked again below.
        val tagVersion = SemVer.parse(release.tag.removePrefix("v"))
        if (floor != null && tagVersion != null && tagVersion <= floor) return Check.UpToDate
        if (store.dirFor(digest).exists()) {
            val known = store.versionOf(digest)
            if (known != null && store.engineDir(digest) != null && SemVer.parse(known)?.let { floor == null || it > floor } == true) {
                store.setPending(digest)
                return Check.Staged(digest, known)
            }
            store.remove(digest)
        }
        val base = bundled()
        var version: String? = null
        val staged = try {
            stage(release.reference) { annotations ->
                version = acceptVersion(annotations, floor, base)
            }
        } catch (e: IOException) {
            return Check.Rejected(e.message ?: "engine rejected")
        } catch (e: IllegalArgumentException) {
            return Check.Rejected(e.message ?: "engine rejected")
        }
        val v = version ?: return Check.Rejected("engine has no version")
        if (staged != digest) {
            store.remove(staged)
            return Check.Rejected("staged $staged, expected $digest")
        }
        store.recordVersion(digest, v)
        store.setPending(digest)
        return Check.Staged(digest, v)
    }

    /**
     * Checks the signed version and revision: newer than every downloaded engine Selkie already has, and
     * not the bundled engine again. Throws [IOException] to reject.
     */
    private fun acceptVersion(annotations: JsonObject, floor: SemVer?, base: EngineVersion?): String {
        val text = string(annotations, EngineArtifact.VERSION) ?: throw IOException("Engine has no version")
        val version = SemVer.parse(text) ?: throw IOException("Engine version is not SemVer: $text")
        if (floor != null && version <= floor) throw IOException("Engine $text is not newer than $floor")
        // The bundled engine's version is `0.1.0 (rev)`; once it carries the release number it counts too.
        val bundledVersion = base?.version?.substringBefore(' ')?.let(SemVer::parse)
        if (bundledVersion != null && version <= bundledVersion) throw IOException("Engine $text is not newer than the bundled one")
        val revision = string(annotations, EngineArtifact.REVISION)
        val bundledRev = base?.gitRev?.takeIf { REV.matches(it) }
        if (revision != null && bundledRev != null && revision.startsWith(bundledRev)) {
            throw IOException("Engine $text is the bundled engine")
        }
        return text
    }

    /** The newest version among the active and pending downloaded engines, the floor for a new one. */
    private fun newestKnown(): SemVer? = listOfNotNull(store.current(), store.pending())
        .mapNotNull { store.versionOf(it)?.let(SemVer::parse) }
        .maxOrNull()

    /**
     * Makes the pending engine the active one if [isIdle] says no session, desktop or operation runs.
     * The engine must start through linker64 and report a supported host-link protocol first;
     * otherwise its digest is marked bad.
     */
    suspend fun activate(isIdle: suspend () -> Boolean): Activation {
        if (!enabled) return Activation.Disabled
        return lock.withLock {
            val pending = store.pending()
            if (pending == null) {
                if (isIdle()) tidy()
                return@withLock Activation.NothingPending
            }
            if (!isIdle()) return@withLock Activation.Busy
            val dir = store.engineDir(pending)
                ?: return@withLock fail(pending, "engine files are missing")
            val version = probe(dir)
            if (version == null || !isSupported(version.hostLinkProtocol)) {
                return@withLock fail(pending, "engine did not report a supported host-link protocol")
            }
            if (!isIdle()) return@withLock Activation.Busy
            store.setCurrent(pending)
            store.setPending(null)
            tidy()
            Activation.Activated(pending)
        }
    }

    private fun fail(digest: String, reason: String): Activation {
        store.markBad(digest)
        tidy()
        return Activation.Failed(digest, reason)
    }

    /** Drops engines no longer current or pending, and what interrupted pulls left. Only while idle. */
    private fun tidy() {
        runCatching {
            store.removeLeftovers()
            store.prune(setOfNotNull(store.pending()))
        }
    }

    /**
     * A downloaded engine in [engineDir] did not come up (no `ready` from its host-link, or an
     * unsupported protocol): never use it again. The bundled engine runs from the next start.
     */
    fun engineFailed(engineDir: File) {
        if (!enabled) return
        val digest = store.digestOfDir(engineDir) ?: return
        store.markBad(digest)
    }

    companion object {
        private val REV = Regex("[0-9a-f]{7,40}")

        /**
         * The engine to run: the active downloaded one if updates are [enabled] and it is still a
         * complete, not-bad engine directory; null for the bundled engine.
         */
        fun activeEngineDir(enabled: Boolean, store: EngineStore): File? {
            if (!enabled) return null
            return runCatching {
                val digest = store.current() ?: return null
                if (store.isBad(digest)) null else store.engineDir(digest)
            }.getOrNull()
        }

        private fun string(annotations: JsonObject, name: String): String? =
            (annotations[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
