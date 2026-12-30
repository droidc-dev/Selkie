package io.github.keplersj.selkie.watch

/**
 * An image the watch's own New container list offers. [ref] is null for one that can't be had yet.
 * Everything here is signed with a key the engine trusts by default: the watch has no screen to
 * weigh an unsigned image on, so it installs none.
 */
data class WatchImage(val name: String, val note: String, val ref: String?, val arm64Only: Boolean = false)

/**
 * What a watch can install by itself (the canvas's "New container on a watch"). The phone's picker
 * has the same images under the same addresses; a test there holds the two together.
 */
object WatchImages {
    /** Pinniped OS, the watch's own variant first. */
    val tuned: List<WatchImage> = listOf(
        WatchImage("Baikal", "Fits · AsteroidOS's shell", "ghcr.io/pinniped-os/baikal:debian-droidc"),
        WatchImage("Monk", "Terminal only", "ghcr.io/pinniped-os/monk:fedora-droidc"),
    )

    /**
     * Pinniped OS for a watch whose programs are 32-bit ARM, as most Wear OS watches' are: Fedora has no
     * 32-bit ARM, so Monk is its Debian build, the one image published for `linux/arm/v7`. The phone's
     * picker doesn't list it (a phone's engine is 64-bit). Baikal has no 32-bit build published yet
     * (Pinniped-OS/factory#409). Nothing else in this file runs there.
     */
    val tuned32: List<WatchImage> = listOf(
        WatchImage("Baikal", "Fits · coming later", null),
        WatchImage("Monk", "Debian, terminal only", "ghcr.io/pinniped-os/monk:forky"),
    )

    val others: List<WatchImage> = listOf(
        WatchImage("Bluefin LTS", "Its terminal only", "ghcr.io/projectbluefin/bluefin-lts:stable"),
    )

    /** The featured distro whose signature the engine can check. A watch has only its terminal, so one stands for all of them. */
    val featured: List<WatchImage> = listOf(
        WatchImage("Pocketblue Phosh", "Fedora, terminal only", "quay.io/pocketblue/xiaomi-nabu-phosh:45", arm64Only = true),
    )

    /** Every image in the list. */
    val all: List<WatchImage> get() = (tuned + tuned32 + others + featured).distinct()

    /** The name to show for [ref]: the list's, or the last part of the address. */
    fun nameOf(ref: String): String =
        all.firstOrNull { it.ref == ref }?.name
            ?: ref.substringBefore('@').substringAfterLast('/').substringBefore(':').ifEmpty { ref }

    private val ADDRESS = Regex("[a-z0-9]+(?:[._-][a-z0-9]+)*(?::[0-9]+)?(?:/[a-z0-9]+(?:[._-]+[a-z0-9]+)*)+(?::[A-Za-z0-9_][A-Za-z0-9._-]{0,127})?(?:@sha256:[0-9a-f]{64})?")

    /**
     * An image address as someone said, typed or sent it, or null when it isn't one. Speech puts
     * spaces in and capitals on, so those go; nothing else is guessed at.
     */
    fun address(text: String?): String? {
        val t = text.orEmpty().filterNot { it.isWhitespace() }.removePrefix("docker://")
        val name = t.substringBefore('@').let { if (it.substringAfterLast('/').contains(':')) it.substringBeforeLast(':') else it }
        val cleaned = name.lowercase() + t.removePrefix(name)
        return cleaned.takeIf { it.length <= 255 && ADDRESS.matches(it) }
    }
}
