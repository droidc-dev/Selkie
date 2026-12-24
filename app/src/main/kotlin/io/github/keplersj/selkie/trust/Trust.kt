package io.github.keplersj.selkie.trust

/**
 * How far Selkie lets a container into Android.
 *
 * Without root mode every container runs as the same Android app under proot, and they can reach each
 * other's files and processes. So those containers are one group with one level, set by the least
 * trusted image: an image nobody vouched for lowers every one of them. A container that is sealed off
 * from the others (root mode, where droidc can seal it; see [Sealing]) stands alone, with its own level.
 *
 * "Trusted" means the image's signature was checked against droidc's policy when it was installed. It
 * is not a check of what is inside.
 */
enum class TrustLevel {
    /** Terminal and desktop only. Time zone and language aside, nothing of Android's is shared. */
    Unsigned,
    /** The one-way bridges that never ask: Android's look, battery, network, sensors and sound. */
    Trusted,
    /** The person also chose "Connect Selkie to Android": the bridges that act on Android. */
    Connected,
}

/** Each thing Selkie does between a container and Android, and the level it takes. */
enum class Bridge(val needs: TrustLevel) {
    /** Dark theme, accent colour, text size. */
    Look(TrustLevel.Trusted),
    /** Battery and power saver, for the guest's UPower. */
    Power(TrustLevel.Trusted),
    Network(TrustLevel.Trusted),
    /** Whether the device is locked, and Do Not Disturb. */
    DeviceState(TrustLevel.Trusted),
    Sensors(TrustLevel.Trusted),
    /** The files under `/run/android`. */
    StateFiles(TrustLevel.Trusted),
    /** Sound out of the desktop. */
    Sound(TrustLevel.Trusted),
    /** The camera, as a Linux camera. Selkie asks each time a program opens it. */
    Camera(TrustLevel.Trusted),
    /** Keeping the screen on while a Linux app asks for it. */
    KeepAwake(TrustLevel.Trusted),
    /** Android's shared storage inside the container. Android asks for the access itself. */
    SharedFolders(TrustLevel.Trusted),
    /** USB devices and wireless debugging. Android asks for each device itself. */
    Devices(TrustLevel.Trusted),
    /** The device's own graphics chip. What an image sends it goes to the phone's GPU driver. */
    Gpu(TrustLevel.Trusted),

    Notifications(TrustLevel.Connected),
    /** Playback controls in the shade, on the lock screen and on a headset. */
    MediaControls(TrustLevel.Connected),
    Clipboard(TrustLevel.Connected),
    /** Links a Linux app opens in Android apps. */
    Links(TrustLevel.Connected),
    /** Android's document picker for a Linux app's open and save dialogs. */
    Files(TrustLevel.Connected),
    /** Android's print screen for a Linux app's Print. */
    Printing(TrustLevel.Connected),
    /** Passwords Linux apps save, kept encrypted by Selkie, and Android's fingerprint prompt. */
    Passwords(TrustLevel.Connected),
    /** The screen, shared with a Linux app. Android asks every time. */
    ScreenShare(TrustLevel.Connected),
    /** Volume, vibration and brightness, set by writing the files under `/run/android`. */
    DeviceControls(TrustLevel.Connected),
    /** Linux apps as icons on the home screen. */
    HomeScreen(TrustLevel.Connected);

    /** Whether the person can turn this one off on its own. The ones that ask every time have no switch. */
    val switchable: Boolean get() = needs == TrustLevel.Connected && this != ScreenShare
}

object Trust {
    /**
     * One installed container: whether its image passed its signature check (null when Selkie couldn't
     * read that, which counts as not), and whether it is sealed off from the others. [root] is root mode
     * where droidc runs the container in a user namespace of its own ([Sealing]); root mode started the
     * old way runs programs as real root, which seals nothing, and is not it. [signer] is the publisher
     * whose signature was accepted ([Publishers.publisher]); null when there was none or it isn't known.
     */
    data class Member(val name: String, val trusted: Boolean?, val root: Boolean = false, val signer: String? = null)

    /**
     * The person's Connect choices: one for the group, one for each root-mode container. [off] and
     * [rootOff] are the parts of it they turned off again, for the group and for each of those.
     */
    data class Choices(val group: Boolean = false, val root: Set<String> = emptySet(),
                       val off: Set<Bridge> = emptySet(), val rootOff: Map<String, Set<Bridge>> = emptyMap()) {
        fun offFor(member: Member): Set<Bridge> = if (member.root) rootOff[member.name].orEmpty() else off
        fun withBridge(member: Member, bridge: Bridge, on: Boolean): Choices {
            if (!bridge.switchable) return this
            val next = if (on) offFor(member) - bridge else offFor(member) + bridge
            return if (member.root) copy(rootOff = rootOff + (member.name to next)) else copy(off = next)
        }

        fun of(member: Member): Boolean = if (member.root) member.name in root else group
        fun with(member: Member, on: Boolean): Choices =
            if (member.root) copy(root = if (on) root + member.name else root - member.name) else copy(group = on)
    }

    /** The containers that share one level: everything outside root mode. */
    fun group(members: List<Member>): List<Member> = members.filter { !it.root }

    /** The containers whose image keeps the group at [TrustLevel.Unsigned]. */
    fun lowering(members: List<Member>): List<Member> = group(members).filter { it.trusted != true }

    /** The group's level. With no container in it yet, there is nothing to lower it. */
    fun groupLevel(members: List<Member>, choices: Choices): TrustLevel = when {
        lowering(members).isNotEmpty() -> TrustLevel.Unsigned
        choices.group -> TrustLevel.Connected
        else -> TrustLevel.Trusted
    }

    /** [container]'s level. A container Selkie knows nothing of gets nothing. */
    fun level(container: String, members: List<Member>, choices: Choices): TrustLevel {
        val m = members.firstOrNull { it.name == container } ?: return TrustLevel.Unsigned
        if (!m.root) return groupLevel(members, choices)
        return when {
            m.trusted != true -> TrustLevel.Unsigned
            m.name in choices.root -> TrustLevel.Connected
            else -> TrustLevel.Trusted
        }
    }

    fun allows(level: TrustLevel, bridge: Bridge): Boolean = level >= bridge.needs

    /** Whether [bridge] is open for [container]: its level reaches it, and the person didn't turn it off. */
    fun allows(container: String, bridge: Bridge, members: List<Member>, choices: Choices): Boolean {
        val m = members.firstOrNull { it.name == container } ?: return false
        return allows(level(container, members, choices), bridge) && bridge !in choices.offFor(m)
    }

    // ---------------- a publisher that changes ----------------

    /** [container]'s image was signed by [was] and is now signed by [now], or by nobody when that is null. */
    data class SignerChange(val container: String, val was: String, val now: String?, val sealed: Boolean = false)

    /** What [reconcile] found: the choices that still stand, the signers to remember, and what changed. */
    data class Reconciled(val choices: Choices, val signers: Map<String, String>, val changes: List<SignerChange>)

    private const val NOBODY = ""

    /**
     * Holds what was chosen against who signed each image last time ([known], by container). Connecting
     * was an answer about those publishers, so it doesn't outlive them: another publisher, or an image
     * nobody signed, turns it off for everyone it covered, and it stays off until the person connects
     * again. An image that couldn't be read says nothing either way.
     */
    fun reconcile(members: List<Member>, choices: Choices, known: Map<String, String>): Reconciled {
        var next = choices
        val signers = HashMap<String, String>()
        val changes = ArrayList<SignerChange>()
        for (m in members) {
            val was = known[m.name]
            val now = when (m.trusted) {
                null -> { was?.let { signers[m.name] = it }; continue }
                false -> NOBODY
                // Signed, by a publisher this engine didn't name: nothing to compare with later.
                true -> m.signer ?: was?.takeIf { it != NOBODY } ?: continue
            }
            signers[m.name] = now
            if (!was.isNullOrEmpty() && was != now) changes += SignerChange(m.name, was, now.ifEmpty { null }, m.root)
            if (now == NOBODY || (!was.isNullOrEmpty() && was != now)) next = next.with(m, false)
        }
        return Reconciled(next, signers, changes)
    }

    /**
     * What adding an image with trust [trusted] to the group would do to it: null when nothing changes,
     * else the containers that lose what they have now.
     */
    fun lowers(members: List<Member>, choices: Choices, trusted: Boolean, root: Boolean = false): List<String>? {
        if (trusted || root) return null
        if (groupLevel(members, choices) == TrustLevel.Unsigned) return null
        return group(members).map { it.name }
    }

    // ---------------- where the choices are kept ----------------

    /** Preference keys. They live in Selkie's own preferences, which no container has a path to. */
    const val KEY_GROUP = "trust.connect"
    const val KEY_ROOT = "trust.connect.root"
    const val KEY_OFF = "trust.off"
    const val KEY_SIGNERS = "trust.signers"
    const val KEY_CHANGES = "trust.changes"

    /** The parts turned off: a bridge's name for the group's, `container/bridge` for a sealed-off one's. */
    fun encodeOff(c: Choices): Set<String> = c.off.map { it.name }.toSet() +
        c.rootOff.flatMap { (name, set) -> set.map { "$name/${it.name}" } }

    fun decodeOff(set: Set<String>): Pair<Set<Bridge>, Map<String, Set<Bridge>>> {
        fun bridge(s: String) = Bridge.entries.firstOrNull { it.name == s && it.switchable }
        val (own, group) = set.partition { '/' in it }
        return group.mapNotNull(::bridge).toSet() to own.mapNotNull { e ->
            bridge(e.substringAfter('/'))?.let { e.substringBefore('/') to it }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
    }

    fun encodeSigners(m: Map<String, String>): Set<String> = m.map { "${it.key}\n${it.value}" }.toSet()
    fun decodeSigners(set: Set<String>): Map<String, String> =
        set.filter { '\n' in it }.associate { it.substringBefore('\n') to it.substringAfter('\n') }

    fun encodeChanges(l: List<SignerChange>): Set<String> =
        l.map { "${it.container}\n${it.was}\n${it.now.orEmpty()}\n${it.sealed}" }.toSet()
    fun decodeChanges(set: Set<String>): List<SignerChange> = set.map { it.split('\n') }.filter { it.size == 4 }
        .map { SignerChange(it[0], it[1], it[2].ifEmpty { null }, it[3].toBoolean()) }.sortedBy { it.container }

    /** A choice for a container that is gone doesn't wait for a later one of the same name. */
    fun prune(choices: Choices, members: List<Member>): Choices =
        choices.copy(root = choices.root.filter { name -> members.any { it.name == name && it.root } }.toSet(),
            rootOff = choices.rootOff.filterKeys { name -> members.any { it.name == name && it.root } })
}
