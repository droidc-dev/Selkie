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
 * A downloaded engine must be newer than the [bundled] one, whose release version CI read from droidc's
 * signed release index. Without that version nothing is downloaded (fail closed). Downloaded engines are
 * kept only by the build of the app that accepted them: after an app update they are dropped and checked
 * again ([reconcile]).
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
    private val bundled: BundledEngine,
    /** Wall clock in epoch milliseconds, for the time a check is recorded at. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * The engine in the APK (`BuildConfig.BUNDLED_ENGINE_*`). [version] is the release version of droidc's
     * signed release index for the pinned [revision], empty if droidc never released it. [stamp] names this
     * build of the app.
     */
    data class BundledEngine(val version: String, val revision: String, val stamp: String) {
        val semVer: SemVer? get() = SemVer.parse(version)
    }

    sealed interface Check {
        data object Disabled : Check
        data object UpToDate : Check
        /** The bundled engine has no release version, so no download can be shown to be newer. */
        data object NoBundledVersion : Check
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
        return lock.withLock {
            reconcileLocked()
            val base = bundled.semVer ?: return@withLock Check.NoBundledVersion
            // A cancelled check (an operation stopping the pull) throws before this and records nothing.
            checkLocked(base).also(::record)
        }
    }

    /** Keeps how the check ended for Settings. A failure to write it never fails the check. */
    private fun record(check: Check) {
        val (kind, detail) = when (check) {
            Check.Disabled, Check.NoBundledVersion -> return
            Check.UpToDate -> EngineStore.CheckKind.UP_TO_DATE to ""
            is Check.Staged -> EngineStore.CheckKind.STAGED to check.version
            is Check.Rejected -> EngineStore.CheckKind.REJECTED to check.reason
            is Check.Failed -> EngineStore.CheckKind.FAILED to check.reason
        }
        runCatching { store.recordCheck(clock(), kind, detail) }
    }

    /**
     * If the app is not the build that accepted the downloaded engines (an app update, or a new bundled
     * engine), forgets the active and pending engine and their versions, so the bundled engine runs and
     * any download is pulled and checked again against this build. Bad digests stay bad. Returns whether
     * anything was forgotten, so the caller can check again at once.
     */
    suspend fun reconcile(): Boolean {
        if (!enabled) return false
        return lock.withLock { reconcileLocked() }
    }

    private fun reconcileLocked(): Boolean {
        if (store.appStamp() == bundled.stamp) return false
        store.setPending(null)
        store.setCurrent(null)
        store.clearVersions()
        store.clearCheck()
        store.setAppStamp(bundled.stamp)
        return true
    }

    private suspend fun checkLocked(base: SemVer): Check {
        val release = try { discover() } catch (e: IOException) { return Check.Failed(e.message ?: "discovery failed") }
        val digest = release.digest
        if (!release.index) return Check.Rejected("${release.tag} is not an image index")
        if (EngineArtifact.digestOf(release.reference) != digest) return Check.Rejected("unexpected engine reference")
        if (store.isBad(digest)) return Check.Rejected("$digest is marked bad")
        if (digest == store.current() || digest == store.pending()) return Check.UpToDate
        // Newer than the bundled engine and than every engine already downloaded.
        val floor = listOfNotNull(newestKnown(), base).max()
        // The tag is unsigned, so this only saves a pull; the signed version is checked again below.
        val tagVersion = SemVer.parse(release.tag.removePrefix("v"))
        if (tagVersion != null && tagVersion <= floor) return Check.UpToDate
        if (store.dirFor(digest).exists()) {
            val known = store.versionOf(digest)
            if (known != null && store.engineDir(digest) != null && SemVer.parse(known)?.let { it > floor } == true) {
                store.setPending(digest)
                return Check.Staged(digest, known)
            }
            store.remove(digest)
        }
        var version: String? = null
        var revision: String? = null
        val staged = try {
            stage(release.reference) { annotations ->
                version = acceptVersion(annotations, floor)
                revision = string(annotations, EngineArtifact.REVISION)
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
        revision?.takeIf { it.matches(REVISION_FORM) }?.let { store.recordRevision(digest, it) }
        store.setPending(digest)
        return Check.Staged(digest, v)
    }

    /**
     * Checks the signed version and revision: strictly newer than [floor] (the bundled engine's release
     * and every downloaded engine Selkie already has), and not the bundled revision again. Throws
     * [IOException] to reject.
     */
    private fun acceptVersion(annotations: JsonObject, floor: SemVer): String {
        val text = string(annotations, EngineArtifact.VERSION) ?: throw IOException("Engine has no version")
        val version = SemVer.parse(text) ?: throw IOException("Engine version is not SemVer: $text")
        if (version <= floor) throw IOException("Engine $text is not newer than $floor")
        val revision = string(annotations, EngineArtifact.REVISION)
        if (revision != null && revision == bundled.revision) throw IOException("Engine $text is the bundled engine")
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
            reconcileLocked()
            val pending = store.pending()
            if (pending == null) {
                if (isIdle()) tidy()
                return@withLock Activation.NothingPending
            }
            if (!isIdle()) return@withLock Activation.Busy
            val dir = store.engineDir(pending)
                ?: return@withLock fail(pending, "Engine files are missing")
            val version = probe(dir)
            if (version == null || !isSupported(version.hostLinkProtocol)) {
                return@withLock fail(pending, "Engine did not report a supported host-link protocol")
            }
            if (!isIdle()) return@withLock Activation.Busy
            store.setCurrent(pending)
            store.setPending(null)
            tidy()
            Activation.Activated(pending)
        }
    }

    private fun fail(digest: String, reason: String): Activation {
        store.markBad(digest, reason)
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
    fun engineFailed(engineDir: File, reason: String = "Engine did not come up when a session started") {
        if (!enabled) return
        val digest = store.digestOfDir(engineDir) ?: return
        store.markBad(digest, reason)
    }

    companion object {
        private val REVISION_FORM = Regex("[0-9A-Za-z]{7,64}")

        /**
         * The engine to run: the active downloaded one if updates are [enabled], this build of the app
         * accepted it, its recorded version is newer than the [bundled] engine's, and it is still a
         * complete, not-bad engine directory; null for the bundled engine. Only reads.
         */
        fun activeEngineDir(enabled: Boolean, store: EngineStore, bundled: BundledEngine): File? {
            if (!enabled) return null
            return runCatching {
                if (store.appStamp() != bundled.stamp) return null
                val base = bundled.semVer ?: return null
                val digest = store.current() ?: return null
                if (store.isBad(digest)) return null
                val version = store.versionOf(digest)?.let(SemVer::parse) ?: return null
                if (version <= base) null else store.engineDir(digest)
            }.getOrNull()
        }

        private fun string(annotations: JsonObject, name: String): String? =
            (annotations[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
