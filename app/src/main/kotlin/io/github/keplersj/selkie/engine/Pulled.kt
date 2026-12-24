package io.github.keplersj.selkie.engine

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * An image downloaded ahead of any container using it (`droidc pull`), as droidc notes it under
 * `<root>/pulled/<manifest digest>.json`. Every one has a checked signature: droidc pulls no other kind.
 */
data class Pulled(val ref: String, val digest: String, val bytes: Long, val signer: String?) {
    companion object {
        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** One note, or null when it isn't one. */
        fun parse(text: String): Pulled? = runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            val ref = o.text("image_ref")?.takeIf { it.isNotBlank() } ?: return null
            val digest = o.text("manifest_digest")?.takeIf { it.startsWith("sha256:") } ?: return null
            val bytes = (o["bytes"] as? JsonPrimitive)?.content?.toLongOrNull()?.coerceAtLeast(0) ?: 0
            Pulled(ref, digest, bytes, (o["signature"] as? JsonObject)?.text("subject")?.takeIf { it.isNotBlank() })
        }.getOrNull()

        /** Every pulled image under [droidcRoot], by address. Notes that don't parse are left out. */
        fun read(droidcRoot: File): List<Pulled> =
            File(droidcRoot, "pulled").listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
                .mapNotNull { f -> runCatching { parse(f.readText()) }.getOrNull() }
                .sortedBy { it.ref }

        /** The pulled images no container uses yet: the ones the Images screen lists as "ready". */
        fun waiting(pulled: List<Pulled>, used: Collection<String>): List<Pulled> = pulled.filter { it.ref !in used }
    }
}
