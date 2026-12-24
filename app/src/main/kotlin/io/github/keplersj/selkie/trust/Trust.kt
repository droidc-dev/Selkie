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

    Notifications(TrustLevel.Connected),
    /** Playback controls in the shade, on the lock screen and on a headset. */
    MediaControls(TrustLevel.Connected),
    Clipboard(TrustLevel.Connected),
    /** Links a Linux app opens in Android apps. */
    Links(TrustLevel.Connected),
    /** Android's document picker for a Linux app's open and save dialogs. */
    Files(TrustLevel.Connected),
    /** Volume, vibration and brightness, set by writing the files under `/run/android`. */
    DeviceControls(TrustLevel.Connected),
    /** Linux apps as icons on the home screen. */
    HomeScreen(TrustLevel.Connected),
}

object Trust {
    /**
     * One installed container: whether its image passed its signature check (null when Selkie couldn't
     * read that, which counts as not), and whether it is sealed off from the others. [root] is root mode
     * where droidc runs the container in a user namespace of its own ([Sealing]); root mode started the
     * old way runs programs as real root, which seals nothing, and is not it.
     */
    data class Member(val name: String, val trusted: Boolean?, val root: Boolean = false)

    /** The person's Connect choices: one for the group, one for each root-mode container. */
    data class Choices(val group: Boolean = false, val root: Set<String> = emptySet()) {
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

    /** A choice for a container that is gone doesn't wait for a later one of the same name. */
    fun prune(choices: Choices, members: List<Member>): Choices =
        choices.copy(root = choices.root.filter { name -> members.any { it.name == name && it.root } }.toSet())
}
