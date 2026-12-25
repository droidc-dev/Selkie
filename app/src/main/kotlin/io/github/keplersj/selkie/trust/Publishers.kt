package io.github.keplersj.selkie.trust

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Who the engine accepts image signatures from: droidc's `policy.json` in its root (droidc-verify
 * `policy.rs`), read as it is on disk. Selkie only shows it. An image no entry covers is unsigned as
 * far as Selkie is concerned, whoever made it.
 */
object Publishers {
    @Serializable
    data class Keyless(val issuer: String = "", val subject: String? = null,
                       @SerialName("subject_regex") val subjectRegex: String? = null)

    @Serializable
    data class Entry(val match: String = "", val keyless: Keyless? = null, val keys: List<String> = emptyList())

    @Serializable
    private data class Policy(val images: List<Entry> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }

    /** The entries of a `policy.json`, or none if it can't be read: nothing is then shown as trusted. */
    fun parse(text: String?): List<Entry> =
        runCatching { json.decodeFromString<Policy>(text.orEmpty()).images }.getOrDefault(emptyList())
            .filter { it.match.isNotBlank() && (it.keyless != null || it.keys.isNotEmpty()) }

    fun read(droidcRoot: File): List<Entry> = parse(runCatching { File(droidcRoot, "policy.json").readText() }.getOrNull())

    /** An image address without its tag or digest: `ghcr.io/org/name:tag` is `ghcr.io/org/name`. */
    fun repository(ref: String): String {
        val noDigest = ref.substringBefore('@')
        val slash = noDigest.lastIndexOf('/')
        val colon = noDigest.lastIndexOf(':')
        return if (colon > slash) noDigest.substring(0, colon) else noDigest
    }

    /** How much of [repository] the entry names, as droidc counts it, or null if it doesn't cover it. */
    private fun specificity(e: Entry, repository: String): Int? {
        val prefix = e.match.removeSuffix("/*")
        return if (prefix != e.match) "$prefix/".let { p -> p.length.takeIf { repository.startsWith(p) } }
        else e.match.length.takeIf { repository == e.match }
    }

    /** The entry droidc checks [ref] against: the most specific that covers it, the first on a tie. */
    fun covering(entries: List<Entry>, ref: String): Entry? {
        val repo = repository(ref)
        var best: Entry? = null
        var bestSpec = -1
        for (e in entries) {
            val s = specificity(e, repo) ?: continue
            if (s > bestSpec) { best = e; bestSpec = s }
        }
        return best
    }

    /** Who signed, from the entry a signature was accepted under: `ghcr.io/org` for any image of theirs. */
    fun publisher(match: String): String = match.removeSuffix("/*").split('/').take(2).joinToString("/")

    /** A [publisher] in words, as [name] says an entry's. */
    fun publisherName(publisher: String): String = name(Entry(match = publisher))

    /** The publisher whose signature [ref] would be accepted under, or null when none is listed. */
    fun publisherOf(entries: List<Entry>, ref: String): String? = covering(entries, ref)?.let { publisher(it.match) }

    /** The publisher's name: the organisation in the address, with the ones Selkie's catalog names spelled out. */
    fun name(e: Entry): String = when (val org = organisation(e.match)) {
        "pinniped-os" -> "Pinniped OS"
        "ublue-os" -> "Universal Blue"
        "pocketblue" -> "Pocketblue"
        else -> org
    }

    private fun organisation(match: String): String =
        match.removeSuffix("/*").split('/').getOrNull(1)?.takeIf { it.isNotEmpty() } ?: match

    /** `Every image under ghcr.io/pinniped-os` or `ghcr.io/projectbluefin/bluefin-lts only`. */
    fun scope(e: Entry): String =
        if (e.match.endsWith("/*")) "Every image under ${e.match.removeSuffix("/*")}" else "${e.match} only"

    /** How a signature is checked, in words. */
    fun check(e: Entry): String = when {
        e.keyless != null && e.keys.isNotEmpty() -> "Its own key, or its build on GitHub"
        e.keyless != null -> if (e.keyless.issuer.contains("githubusercontent.com")) "Signed by its build on GitHub" else "Signed by its build service"
        e.keys.size == 1 -> "Signed with its own key"
        else -> "Signed with one of its ${e.keys.size} keys"
    }

    /** One line of the screen: a publisher and the installed images it covers. */
    data class Row(val entry: Entry, val images: List<String>)

    /** What the screen shows for [installed] image addresses: the list, then the images nothing on it covers. */
    data class View(val listed: List<Row>, val unlisted: List<String>)

    fun view(entries: List<Entry>, installed: List<String>): View {
        val refs = installed.distinct()
        val by = refs.groupBy { covering(entries, it) }
        return View(
            // The ones in use first, then the list's own order.
            listed = entries.map { Row(it, by[it].orEmpty()) }.sortedByDescending { it.images.isNotEmpty() },
            unlisted = by[null].orEmpty(),
        )
    }
}
