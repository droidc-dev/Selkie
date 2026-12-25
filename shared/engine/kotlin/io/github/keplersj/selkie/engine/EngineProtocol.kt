package io.github.keplersj.selkie.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

val SUPPORTED_HOST_LINK_PROTOCOLS: IntRange = 1..1

/**
 * [features] is what droidc's `version` lists as added without a protocol change; an engine from
 * before the list has none.
 */
data class EngineVersion(
    val version: String,
    val gitRev: String?,
    val hostLinkProtocol: Int?,
    val features: Set<String> = emptySet(),
)

fun parseEngineVersion(json: String): EngineVersion? {
    val obj =
        runCatching { SelkieJson.parseToJsonElement(json) }.getOrNull() as? JsonObject
            ?: return null
    return parseEngineVersion(obj)
}

internal fun parseEngineVersion(obj: JsonObject): EngineVersion? {
    val version = (obj["version"] as? JsonPrimitive)?.takeIf { it.isString }
    val gitRev = (obj["git_rev"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val protocol =
        (obj["host_link_protocol"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    val features = (obj["features"] as? kotlinx.serialization.json.JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.toSet()
    return version?.let { EngineVersion(it.content, gitRev, protocol, features) }
}

fun isSupported(protocol: Int?): Boolean =
    protocol != null && protocol in SUPPORTED_HOST_LINK_PROTOCOLS
