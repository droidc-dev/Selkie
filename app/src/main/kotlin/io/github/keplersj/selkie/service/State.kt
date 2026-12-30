package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.transfer.ContainerMemo
import io.github.keplersj.selkie.trust.Trust
import io.github.keplersj.selkie.engine.AppEntry
import io.github.keplersj.selkie.engine.AppList
import io.github.keplersj.selkie.engine.ContainerInfo
import io.github.keplersj.selkie.engine.DroidcError
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.engine.GraphicalSession
import io.github.keplersj.selkie.engine.SessionEntry
import io.github.keplersj.selkie.engine.SessionPick
import io.github.keplersj.selkie.engine.StatusData

enum class OpKind(val label: String) {
    SWITCH("Installing"), UPGRADE("Upgrading"), ROLLBACK("Rolling back"),
    FIX_OWNERSHIP("Applying image ownership"), UNDO_OWNERSHIP("Giving files back to Selkie"),
    /** Downloading an image no container uses yet. */
    PULL("Downloading"),
}

sealed interface Operation {
    companion object {
        /** The phase of an operation that hasn't begun: it waits for a network that isn't metered. */
        const val WAITING = "waiting"
    }

    data object Idle : Operation
    data class Running(
        val kind: OpKind,
        val ref: String?,
        val phase: String = "starting",
        val current: Long = 0,
        val total: Long? = null,
        val unit: String? = null,
        val message: String? = null,
        /** Container the operation acts on. */
        val container: String = EngineEnv.DEFAULT_CONTAINER,
        /** Installing without a signature check. */
        val insecure: Boolean = false,
        /** The container had no image before, so this install creates it. */
        val creating: Boolean = false,
    ) : Operation
    data class Failed(
        val kind: OpKind,
        val ref: String?,
        val insecure: Boolean,
        val error: DroidcError,
        val stderrTail: String,
        /** Container the operation acted on, so a retry goes to the same one. */
        val container: String = EngineEnv.DEFAULT_CONTAINER,
        val creating: Boolean = false,
        /** How far a download had come when it stopped, and what it was to come to. */
        val got: Long = 0,
        val total: Long? = null,
    ) : Operation
    data class Done(
        val kind: OpKind,
        val summary: String,
        val container: String = EngineEnv.DEFAULT_CONTAINER,
        val creating: Boolean = false,
    ) : Operation
    data class Cancelled(val kind: OpKind) : Operation
}

data class SessionInfo(
    val id: String,
    val title: String,
    val running: Boolean,
    val container: String = EngineEnv.DEFAULT_CONTAINER,
)

/** The graphical session: Selkie's compositor plus `droidc supervise --session` under proot. */
sealed interface DesktopState {
    data object Stopped : DesktopState
    data object Starting : DesktopState
    data class Running(val width: Int, val height: Int) : DesktopState
    /** [container] and [at] say where and when, once the session itself is gone; an app is in [ServiceState.desktopApp]. */
    data class Failed(val message: String, val logTail: String, val container: String? = null, val at: Long = 0) : DesktopState
    /**
     * The session closed by itself without an error (someone logged out of it, say). Shown in place of
     * the empty screen it would leave, until the person goes on from there.
     */
    data class Ended(val container: String, val session: String?, val at: Long, val logTail: String) : DesktopState
}

/** The container whose program keeps the screen on, and since when. */
data class KeptAwake(val container: String, val since: Long)

data class ServiceState(
    /** Containers a backup brought the names of that aren't on this phone; see [ContainerMemo]. */
    val missingContainers: List<ContainerMemo.Entry> = emptyList(),
    /** The backup or restore that is going on, and what the last one came to. */
    val copying: io.github.keplersj.selkie.transfer.Copying? = null,
    val copied: String? = null,
    /** The backup whose files go into the container made next. */
    val restoreNext: io.github.keplersj.selkie.transfer.PendingRestore? = null,
    /** Whether the engine can download an image ahead of use. False until it was asked. */
    val canPull: Boolean = false,
    /** The images downloaded ahead of use. */
    val pulled: List<io.github.keplersj.selkie.engine.Pulled> = emptyList(),
    /** Every installed container's image trust, and the person's Connect choices; see [Trust]. */
    val trustMembers: List<Trust.Member> = emptyList(),
    val trustChoices: Trust.Choices = Trust.Choices(),
    /** Images whose publisher changed, which turned the connection to Android off; until read. */
    val signerChanges: List<Trust.SignerChange> = emptyList(),
    /** False until the images' checks were read once. */
    val trustLoaded: Boolean = false,
    /** The container Home shows and new operations, terminals and the desktop act on. */
    val container: String = EngineEnv.DEFAULT_CONTAINER,
    /**
     * Containers under the droidc root, `default` always first. The default one is listed even before
     * anything is installed in it.
     */
    val containers: List<ContainerInfo> = listOf(ContainerInfo(EngineEnv.DEFAULT_CONTAINER)),
    val operation: Operation = Operation.Idle,
    val status: StatusData? = null,
    /** null = not loaded yet. */
    val statusError: String? = null,
    val statusLoaded: Boolean = false,
    val sessions: List<SessionInfo> = emptyList(),
    /** The current deployment's graphical session (from `shell-spec`); null until known. */
    val graphical: GraphicalSession? = null,
    /** Every session the current deployment offers (from `shell-spec`); empty with older droidc. */
    val graphicalSessions: List<SessionEntry> = emptyList(),
    /** How the selected container picks its session on this device. */
    val sessionPick: SessionPick = SessionPick(),
    /** Name of the session the desktop runs, while it runs. */
    val desktopSession: String? = null,
    /** Id of the session the desktop runs, while it runs; null with older droidc, which lists none. */
    val desktopSessionId: String? = null,
    val desktop: DesktopState = DesktopState.Stopped,
    /** `SystemClock.elapsedRealtime()` when the running desktop started; only meaningful while it runs. */
    val desktopStartedAt: Long? = null,
    /** Container the desktop belongs to while it is starting or running. One desktop at a time. */
    val desktopContainer: String? = null,
    /** The app the compositor shows on its own, instead of the desktop; null for the desktop. */
    val desktopApp: AppEntry? = null,
    /** Apps open beside [desktopApp], each in a window of its own; see [BesideApps]. */
    val besideApps: List<BesideApp> = emptyList(),
    /** The selected container's apps (`droidc apps`); null until read. */
    val apps: AppList? = null,
    /** Why the apps couldn't be read, such as a droidc without `apps`. */
    val appsError: String? = null,
    /** Root mode is on for the selected container (droidc's mutating commands and terminals run through su). */
    val rootMode: Boolean = false,
    /** Root mode with an engine that runs a whole session in it: the desktop and apps, not only terminals. */
    val rootSession: Boolean = false,
    /** An su binary exists on this device. */
    val suFound: Boolean = false,
    /** Waiting for the root manager's grant prompt. */
    val rootProbing: Boolean = false,
    /** Last root-mode message (grant result, errors). */
    val rootMessage: String? = null,
    /** This build has droidc's direct launcher, so containers can be set to use it. */
    val directOffered: Boolean = false,
    /** The selected container is set to use the direct launcher for its terminals and root commands. */
    val directLauncher: Boolean = false,
    /** What became of that the last time the container started: in use, or why proot ran instead. */
    val directNote: String? = null,
    /** Guest commands waiting for the person to allow them as root, oldest first. */
    val rootRequests: List<RootRequest> = emptyList(),
    /** The desktop each container was last seen to have, by container; one that has none, or was never read, is absent. */
    val desktopNames: Map<String, String> = emptyMap(),
    /** On a TV, the big-screen apps each container was last seen to have, by container. */
    val tvAppsOf: Map<String, List<TvAppRef>> = emptyMap(),
    /** What the registries said last about the installed images, by address. */
    val news: Map<String, ImageNews> = emptyMap(),
    val checkingUpdates: Boolean = false,
    /** Tasks that ended and sessions that closed by themselves, newest first. */
    val history: List<HistoryEntry> = emptyList(),
    /** Containers whose sessions Android closed, until dismissed. */
    val closed: List<Closed> = emptyList(),
)

/** `default` first, then the rest by name; [selected] is kept even before droidc lists it. */
fun mergeContainers(listed: List<ContainerInfo>, selected: String): List<ContainerInfo> {
    val byName = listed.associateBy { it.name }.toMutableMap()
    byName.getOrPut(EngineEnv.DEFAULT_CONTAINER) { ContainerInfo(EngineEnv.DEFAULT_CONTAINER) }
    byName.getOrPut(selected) { ContainerInfo(selected) }
    return byName.values.sortedWith(compareBy({ it.name != EngineEnv.DEFAULT_CONTAINER }, { it.name }))
}
