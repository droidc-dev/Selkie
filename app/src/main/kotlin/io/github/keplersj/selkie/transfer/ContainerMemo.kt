package io.github.keplersj.selkie.transfer

import io.github.keplersj.selkie.engine.EngineEnv

/**
 * What Android's backup carries to a new phone: the list of containers, each with the image it was
 * made from and the sessions chosen for it. Not what is inside them: Android's backup holds 25 MB per app, and a container is
 * gigabytes. On the new phone the list offers each container to be created again.
 *
 * Kept in its own preferences file ([FILE]), the only thing the backup rules include. Nothing about
 * trust travels with it: the new phone checks each image's signature and asks again.
 */
object ContainerMemo {
    const val FILE = "transfer"
    const val KEY = "containers"

    data class Entry(val name: String, val imageRef: String, val choices: ContainerChoices? = null)

    private const val SEP = '\t'

    fun encode(list: List<Entry>): String = list.joinToString("\n") { it.name + SEP + it.imageRef + (it.choices?.let { c -> SEP + c.encode() } ?: "") }

    /** Entries whose name or image no container could have are dropped: this file comes from a backup. */
    fun decode(s: String?): List<Entry> = s.orEmpty().lines().mapNotNull { line ->
        val f = line.split(SEP)
        if (f.size !in 2..3) return@mapNotNull null
        val choices = f.getOrNull(2)?.let { ContainerChoices.decode(it) ?: return@mapNotNull null }
        Entry(f[0], f[1], choices).takeIf { EngineEnv.isValidContainerName(it.name) && isImageRef(it.imageRef) }
    }.distinctBy { it.name }

    /** A registry reference's characters only, so a restored value can't be anything else. */
    fun isImageRef(ref: String): Boolean =
        ref.length in 1..512 && ref.all { it.isLetterOrDigit() && it.code < 128 || it in "._-/:@" }

    /**
     * [memo] with what is [installed] now: each installed container is remembered with its image, and
     * the rest stay, since a container that isn't here may be one the backup brought.
     */
    fun remember(memo: List<Entry>, installed: List<Entry>): List<Entry> {
        val now = installed.filter { EngineEnv.isValidContainerName(it.name) && isImageRef(it.imageRef) }
        return now + memo.filter { m -> now.none { it.name == m.name } }
    }

    /** [memo] without [name]: the person removed that container, or doesn't want it back. */
    fun forget(memo: List<Entry>, name: String): List<Entry> = memo.filter { it.name != name }

    /** The remembered containers that aren't on this phone. */
    fun missing(memo: List<Entry>, installed: List<String>): List<Entry> = memo.filter { it.name !in installed }
}
