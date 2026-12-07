package io.github.keplersj.selkie.engine

/** What keeps an engine from being replaced: something is still using it. */
enum class EngineBlocker { TERMINALS, DESKTOP, SERVICES, OPERATION }

/**
 * What Settings shows about the engine, read from [EngineStore] and the build, never recomputed from the
 * UI. The rules stay where they are: [EngineUpdater.activeEngineDir] says which engine runs, the store
 * says what is pending, bad or last checked.
 */
data class EngineStatus(
    val updates: Updates,
    val running: Running,
    val pending: Pending?,
    val lastCheck: EngineStore.CheckRecord?,
    val bad: List<EngineStore.BadEngine>,
) {
    sealed interface Updates {
        /** This build checks for, downloads and activates newer engines. */
        data object On : Updates

        /** This build always runs the bundled engine, for [why]. */
        data class Off(val why: Why) : Updates
    }

    enum class Why {
        /** `BuildConfig.ENGINE_UPDATES` is off: a Play build may not download code. */
        PLAY_BUILD,

        /** The bundled engine has no release version, so nothing downloaded can be shown to be newer. */
        NO_BUNDLED_VERSION,
    }

    /** The engine new commands start. [digest] is the index digest of a downloaded one, null for the bundled engine. */
    data class Running(val version: String?, val revision: String?, val digest: String?) {
        val bundled: Boolean get() = digest == null
    }

    /** A staged engine waiting for nothing to use the engine ([blockers]). */
    data class Pending(val version: String?, val revision: String?, val digest: String, val blockers: Set<EngineBlocker>)

    companion object {
        /** Only reads files: call it off the main thread. [blockers] come from the service, which knows what runs. */
        fun read(
            enabled: Boolean,
            store: EngineStore,
            bundled: EngineUpdater.BundledEngine,
            blockers: Set<EngineBlocker>,
        ): EngineStatus {
            val bundledRunning = Running(bundled.version.ifEmpty { null }, bundled.revision.ifEmpty { null }, null)
            val off = when {
                !enabled -> Updates.Off(Why.PLAY_BUILD)
                bundled.semVer == null -> Updates.Off(Why.NO_BUNDLED_VERSION)
                else -> null
            }
            if (off != null) return EngineStatus(off, bundledRunning, null, null, emptyList())

            val dir = EngineUpdater.activeEngineDir(enabled, store, bundled)
            val digest = dir?.let { store.digestOfDir(it) }
            val running = if (digest == null) bundledRunning
            else Running(safe { store.versionOf(digest) }, safe { store.revisionOf(digest) }, digest)
            // After an app update the downloaded engines are about to be forgotten ([EngineUpdater.reconcile]),
            // so what the old build staged and checked is not shown as this build's.
            val ours = safe { store.appStamp() } == bundled.stamp
            val pending = if (!ours) null else safe { store.pending() }?.let {
                Pending(safe { store.versionOf(it) }, safe { store.revisionOf(it) }, it, blockers)
            }
            return EngineStatus(
                Updates.On, running, pending,
                lastCheck = if (ours) safe { store.lastCheck() } else null,
                bad = safe { store.badEngines() } ?: emptyList(),
            )
        }

        private inline fun <T> safe(read: () -> T): T? = try { read() } catch (_: java.io.IOException) { null }
    }
}
