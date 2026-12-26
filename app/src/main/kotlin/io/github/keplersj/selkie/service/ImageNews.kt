package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.engine.Published

/** What a registry said last about the image an address names; see [io.github.keplersj.selkie.engine.ImageRegistry]. */
data class ImageNews(val published: Published, val checkedAt: Long) {
    /** Whether a container whose version is [id] (a digest, or droidc's short form of one) has another one than this. */
    /**
     * With [deployedAt] (RFC 3339), an answer from before that version was installed says nothing: the
     * container may have been updated past it, from a terminal or by another check's Update.
     */
    fun differsFrom(id: String?, deployedAt: String? = null): Boolean {
        val have = id?.removePrefix("sha256:")?.takeIf { it.length >= 12 } ?: return false
        val installed = deployedAt?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        if (installed != null && installed > checkedAt) return false
        return !published.manifest.removePrefix("sha256:").startsWith(have)
    }

    companion object {
        const val KEY = "image_news"
        const val KEY_INSTALLED = "image_news_installed"
        const val KEY_TOLD = "image_news_told"
        const val KEY_BACKGROUND = "image_news_background"
        const val INTERVAL_MS = 24L * 60 * 60 * 1000

        fun encode(news: Map<String, ImageNews>): String = news.entries.joinToString("\n") { (ref, n) ->
            listOf(ref, n.published.manifest, n.published.bytes, n.published.created.orEmpty(), n.checkedAt).joinToString("\t")
        }

        fun decode(s: String?): Map<String, ImageNews> = s.orEmpty().lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 5) return@mapNotNull null
            f[0] to ImageNews(Published(f[1], f[2].toLongOrNull() ?: return@mapNotNull null, f[3].ifEmpty { null }),
                f[4].toLongOrNull() ?: return@mapNotNull null)
        }.toMap()

        /** [news] without the answer for [ref], once that image was updated. */
        fun without(news: Map<String, ImageNews>, ref: String?): Map<String, ImageNews> = news - setOfNotNull(ref)

        /**
         * The images whose answer went stale because a container moved to a version the answer doesn't name,
         * as an update from a terminal does: the containers were [before], are [now]. An image another
         * container still has in the version it had keeps its answer, which is still true for that one.
         */
        fun outdated(before: List<Triple<String, String, String>>, now: List<Triple<String, String, String>>,
                     news: Map<String, ImageNews>): Set<String> {
            val was = before.associate { it.first to it.third }
            fun moved(c: Triple<String, String, String>) = was[c.first].let { it != null && it != c.third }
            return now.filter { c -> moved(c) && news[c.second]?.differsFrom(c.third) == true }.map { it.second }
                .filter { ref -> now.none { it.second == ref && !moved(it) && news[ref]?.differsFrom(it.third) == true } }.toSet()
        }

        /** Containers, their image and version, for a check made while Selkie isn't running. */
        fun encodeInstalled(l: List<Triple<String, String, String>>): String = l.joinToString("\n") { "${it.first}\t${it.second}\t${it.third}" }
        fun decodeInstalled(s: String?): List<Triple<String, String, String>> =
            s.orEmpty().lines().mapNotNull { it.split('\t').takeIf { f -> f.size == 3 }?.let { f -> Triple(f[0], f[1], f[2]) } }

        /** The containers with a newer version, by name, leaving out the versions already [told] about. */
        fun fresh(installed: List<Triple<String, String, String>>, news: Map<String, ImageNews>, told: Set<String> = emptySet()): List<String> =
            installed.filter { (_, ref, id) -> news[ref]?.let { it.differsFrom(id) && it.published.manifest !in told } == true }.map { it.first }

        fun notice(names: List<String>): String = when (names.size) {
            1 -> "A newer version of ${names[0]}'s image was published"
            else -> "Newer versions for ${names.dropLast(1).joinToString()} and ${names.last()} were published"
        }
    }
}
