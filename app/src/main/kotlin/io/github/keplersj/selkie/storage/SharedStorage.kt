package io.github.keplersj.selkie.storage

import android.content.SharedPreferences
import io.github.keplersj.selkie.engine.Bind
import io.github.keplersj.selkie.engine.SelkieJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject

/** A volume Android has mounted for apps: internal shared storage, an SD card or a USB drive. */
data class AndroidVolume(
    /** Where Selkie reads it, as `/storage/emulated/0` or `/storage/1234-ABCD`. */
    val path: String,
    /** Android's own name for it, as "Internal shared storage" or "SanDisk SD card". */
    val label: String,
    val primary: Boolean,
    val removable: Boolean,
    /** Its filesystem UUID (`1234-ABCD`); null for internal storage. */
    val uuid: String? = null,
)

/**
 * How a container sees Android's shared storage, set per container in Selkie (#112). The default is
 * Termux's `termux-setup-storage` set, laid out the way a Linux desktop does it: every volume at
 * `/run/media/<user>/<name>`, as udisks mounts drives, and Android's Download, Documents, Pictures, Music
 * and Movies folders as the XDG user dirs, so GNOME Files, file choosers and `xdg-user-dir` find them.
 */
@Serializable
data class StorageSettings(
    /** Bind every volume Android has mounted under `/run/media/<user>/`. */
    val volumes: Boolean = true,
    /** XDG user dir (`DOWNLOAD`) -> folder on internal storage (`Download`). */
    @SerialName("user_dirs") val userDirs: Map<String, String> = DEFAULT_USER_DIRS,
    /** The user's own binds: a folder on Android's storage -> where the guest sees it. */
    val extra: List<Bind> = emptyList(),
)

/** What a container is launched with: proot binds, and the `storage` line for `droidc host-link`. */
data class StorageLayout(val binds: List<Bind>, val line: String) {
    companion object {
        /** No access: nothing bound, and the line that takes droidc's user dirs and bookmarks away again. */
        val NONE = StorageLayout(emptyList(), SharedStorage.line(emptyList(), emptyMap()))
    }
}

/** Android's folders that Termux's `termux-setup-storage` links, as the XDG user dirs they are. */
val DEFAULT_USER_DIRS: Map<String, String> = linkedMapOf(
    "DOWNLOAD" to "Download",
    "DOCUMENTS" to "Documents",
    "PICTURES" to "Pictures",
    "MUSIC" to "Music",
    "VIDEOS" to "Movies",
)

/** The XDG user dirs droidc sets from the line, in `user-dirs.dirs` order. */
val XDG_USER_DIRS = listOf("DESKTOP", "DOWNLOAD", "TEMPLATES", "PUBLICSHARE", "DOCUMENTS", "MUSIC", "PICTURES", "VIDEOS")

object SharedStorage {
    /** Guest paths a bind must not cover, because the guest or Selkie's own binds need them. */
    private val RESERVED = listOf("/", "/bin", "/boot", "/dev", "/etc", "/lib", "/lib64", "/proc", "/run", "/sbin",
        "/sys", "/tmp", "/usr", "/var", "/run/user", "/run/droidc", "/run/media")
    private val UNDER_RESERVED = listOf("/dev/", "/proc/", "/sys/", "/usr/", "/etc/", "/run/user/", "/run/droidc/")

    /** The volume's folder under `/run/media/<user>/`: `Internal`, or its UUID as udisks names a drive without a label. */
    fun mountName(v: AndroidVolume, index: Int): String = when {
        v.primary -> "Internal"
        v.uuid != null && Regex("[A-Za-z0-9-]+").matches(v.uuid) -> v.uuid
        else -> "external-$index"
    }

    /** A path with no empty, `.` or `..` part, no `:` (proot's bind separator) and no control characters. */
    fun isCleanPath(p: String): Boolean =
        p.startsWith("/") && p.none { it == ':' || it.code < 0x20 || it.code == 0x7f } &&
            (p == "/" || p.removePrefix("/").removeSuffix("/").split('/').none { it.isEmpty() || it == "." || it == ".." })

    /** A folder under a volume, as `Download` or `DCIM/Camera`. */
    fun isCleanFolder(f: String): Boolean = f.isNotEmpty() && !f.startsWith("/") && isCleanPath("/$f")

    /** Why [b] can't be used, or null when it can: its Android side must be on one of [volumes]. */
    fun problem(b: Bind, volumes: List<AndroidVolume>): String? {
        val guest = b.guest.trimEnd('/').ifEmpty { "/" }
        return when {
            !isCleanPath(b.host) -> "The Android folder must be a full path, like /storage/emulated/0/Projects"
            volumes.none { b.host == it.path || b.host.startsWith(it.path.trimEnd('/') + "/") } ->
                "The Android folder must be on internal storage or a mounted card"
            !isCleanPath(guest) -> "The Linux path must be a full path, like /mnt/projects"
            guest in RESERVED || UNDER_RESERVED.any { guest.startsWith(it) } -> "$guest is the Linux system's own"
            guest.startsWith("/run/media/") && '/' !in guest.removePrefix("/run/media/") ->
                "$guest holds the drives; use a folder in it, or one like /mnt/projects"
            else -> null
        }
    }

    /**
     * The binds and line for [settings] with the volumes Android has mounted now. [user] is the guest's
     * user name, for `/run/media/<user>`. Without [granted] access nothing is bound, since every read
     * would fail.
     */
    fun layout(settings: StorageSettings, volumes: List<AndroidVolume>, user: String, granted: Boolean): StorageLayout {
        if (!granted) return StorageLayout.NONE
        val media = "/run/media/${user.takeIf { Regex("[A-Za-z0-9_.-]+").matches(it) && it != "." && it != ".." } ?: "selkie"}"
        val binds = mutableListOf<Bind>()
        val shown = mutableListOf<LineVolume>()
        val dirs = linkedMapOf<String, String>()
        if (settings.volumes) {
            val used = mutableSetOf<String>()
            volumes.filter { isCleanPath(it.path) }.sortedByDescending { it.primary }.forEachIndexed { i, v ->
                var name = mountName(v, i)
                while (!used.add(name)) name += "_"
                val guest = "$media/$name"
                binds += Bind(v.path, guest)
                shown += LineVolume(v.label.ifBlank { name }, guest, v.primary, v.removable)
                if (v.primary) for ((key, folder) in settings.userDirs)
                    if (key in XDG_USER_DIRS && isCleanFolder(folder)) dirs[key] = "$guest/$folder"
            }
        }
        for (b in settings.extra) {
            if (problem(b, volumes) != null) continue
            val guest = b.guest.trimEnd('/')
            // One bind inside or over another would hide one of them, so the first one made keeps its place.
            if (binds.any { overlaps(it.guest, guest) }) continue
            binds += Bind(b.host, guest)
            shown += LineVolume(guest.substringAfterLast('/'), guest, primary = false, removable = false)
        }
        return StorageLayout(binds, line(shown, dirs))
    }

    /** Whether one of two guest paths is the other or lies inside it. */
    private fun overlaps(a: String, b: String): Boolean = a == b || a.startsWith("$b/") || b.startsWith("$a/")

    data class LineVolume(val label: String, val path: String, val primary: Boolean, val removable: Boolean)

    /** droidc host-link's `storage` line (docs/android-integration.md). */
    fun line(volumes: List<LineVolume>, userDirs: Map<String, String>): String = buildJsonObject {
        put("kind", "storage")
        putJsonArray("volumes") {
            for (v in volumes) addJsonObject {
                put("label", v.label); put("path", v.path); put("primary", v.primary); put("removable", v.removable)
            }
        }
        putJsonObject("user_dirs") { for ((k, p) in userDirs) put(k, p) }
    }.toString()

    // ---- stored per container ----

    private fun key(container: String) = "storage:$container"

    fun read(prefs: SharedPreferences, container: String): StorageSettings =
        prefs.getString(key(container), null)?.let { runCatching { SelkieJson.decodeFromString(StorageSettings.serializer(), it) }.getOrNull() }
            ?: StorageSettings()

    fun write(prefs: SharedPreferences, container: String, s: StorageSettings) {
        val e = prefs.edit()
        if (s == StorageSettings()) e.remove(key(container)) else e.putString(key(container), SelkieJson.encodeToString(StorageSettings.serializer(), s))
        e.apply()
    }

    fun forget(prefs: SharedPreferences, container: String) {
        prefs.edit().remove(key(container)).apply()
    }

    /** The name `/etc/passwd` gives [uid], for `/run/media/<user>`. */
    fun userName(passwd: String, uid: Int): String? = passwd.lineSequence()
        .map { it.split(':') }.firstOrNull { it.size > 2 && it[2] == uid.toString() }?.get(0)?.takeIf { it.isNotEmpty() }
}
