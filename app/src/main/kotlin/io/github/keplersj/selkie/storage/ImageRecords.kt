package io.github.keplersj.selkie.storage

import io.github.keplersj.selkie.engine.Deployment
import io.github.keplersj.selkie.engine.SelkieJson
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One version of an image that a container keeps: the one it runs, or the one it can go back to. */
data class KeptVersion(val container: String, val current: Boolean, val deployment: Deployment, /** Downloaded size, 0 if unknown. */ val bytes: Long)

/**
 * What droidc wrote down about every container's versions (`deployment.json`) and the size of their downloads
 * (the manifests under `blobs`). `droidc status` tells this for one container at a time; the Images screens
 * need all of them. Reads files only; anything it can't read is left out. Call off the main thread.
 */
object ImageRecords {
    fun read(root: File): List<KeptVersion> {
        val named = File(root, "containers").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.map { it.name to it }
        return (listOf(StorageUsage.DEFAULT_CONTAINER to root) + named.filter { it.first != StorageUsage.DEFAULT_CONTAINER })
            .flatMap { (name, dir) ->
                listOf("current" to true, "previous" to false).mapNotNull { (link, current) ->
                    runCatching {
                        val id = Files.readSymbolicLink(File(dir, link).toPath()).fileName.toString()
                        val d = SelkieJson.decodeFromString<Deployment>(File(dir, "deployments/$id/deployment.json").readText())
                        KeptVersion(name, current, d, downloaded(root, d.manifestDigest))
                    }.getOrNull()
                }
            }
    }

    private fun downloaded(root: File, manifest: String): Long = runCatching {
        val m = SelkieJson.parseToJsonElement(File(root, "blobs/" + manifest.substringAfter(':')).readText()) as JsonObject
        ((m["layers"] as JsonArray) + listOfNotNull(m["config"])).sumOf { ((it as JsonObject)["size"] as JsonPrimitive).content.toLong() }
    }.getOrDefault(0)
}
