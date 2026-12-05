package io.github.keplersj.selkie.engine

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Discovers, but does not authenticate or install, an engine. Run [discover] off the main thread.
 * The returned digest-pinned reference must still be pulled with signature verification and an
 * appropriate publisher trust policy; a registry digest alone is not evidence of authenticity.
 */
class EngineRegistry internal constructor(private val transport: Transport) {
    constructor() : this(HttpTransport())

    /** [index]: the tag names an image index (one manifest per ABI), so [digest] is the index digest. */
    data class Release(val tag: String, val digest: String, val index: Boolean = false) {
        val reference: String get() = "$REPOSITORY@$digest"
    }

    @Throws(IOException::class)
    fun discover(): Release {
        val deadline = System.nanoTime() + TIME_BUDGET_NANOS
        val tokenResponse = request(TOKEN_URL, emptyMap(), deadline)
        val token = stringField(jsonObject(tokenResponse.body), "token")
        if (token.length !in 1..8192 || !TOKEN.matches(token)) throw IOException("Invalid registry token")
        val auth = mapOf("Authorization" to ("Bearer " + token))
        var url = TAGS_URL
        val visited = mutableSetOf<String>()
        var best: Pair<String, List<String>>? = null
        do {
            if (visited.size >= MAX_PAGES || !visited.add(url)) throw IOException("Registry pagination limit or cycle")
            val response = request(url, auth, deadline)
            val tags = jsonObject(response.body)["tags"] as? JsonArray
                ?: throw IOException("Invalid registry tag list")
            for (value in tags) {
                val tag = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IOException("Invalid registry tag")
                if (tag.length > 128 || !TAG.matches(tag)) throw IOException("Invalid registry tag")
                val match = STABLE.matchEntire(tag) ?: continue
                val version = match.groupValues.drop(1)
                val previous = best
                if (previous == null || compareVersions(version, previous.second) > 0 ||
                    (compareVersions(version, previous.second) == 0 && tag < previous.first)) {
                    best = tag to version
                }
            }
            url = nextPage(response.headers) ?: break
        } while (true)
        val tag = best?.first ?: throw IOException("No stable engine release")
        val headers = auth + ("Accept" to MANIFEST_TYPES.joinToString(", "))
        val manifest = request("$MANIFEST_URL/$tag", headers, deadline)
        val digest = singleHeader(manifest.headers, "Docker-Content-Digest")
            ?: throw IOException("Missing manifest digest")
        if (!DIGEST.matches(digest)) throw IOException("Invalid manifest digest")
        val actual = MessageDigest.getInstance("SHA-256").digest(manifest.body)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (digest != "sha256:$actual") throw IOException("Manifest digest mismatch")
        val mediaType = singleHeader(manifest.headers, "Content-Type")?.substringBefore(';')?.trim()
        if (mediaType !in MANIFEST_TYPES) throw IOException("Unsupported manifest media type")
        val body = jsonObject(manifest.body)
        if (body["schemaVersion"] != JsonPrimitive(2)) throw IOException("Invalid manifest schema")
        body["mediaType"]?.let {
            if (it != JsonPrimitive(mediaType)) throw IOException("Manifest media type mismatch")
        }
        return Release(tag, digest, index = mediaType in INDEX_TYPES)
    }

    private fun request(url: String, headers: Map<String, String>, deadline: Long): Response {
        if (System.nanoTime() >= deadline) throw IOException("Registry discovery timed out")
        val response = transport.get(url, headers, deadline)
        if (System.nanoTime() >= deadline) throw IOException("Registry discovery timed out")
        if (response.status != 200) throw IOException("Registry request failed: HTTP ${response.status}")
        if (response.body.size > MAX_BODY) throw IOException("Registry response too large")
        return response
    }

    private fun nextPage(headers: Map<String, List<String>>): String? {
        val link = singleHeader(headers, "Link") ?: return null
        if (link.length > 2048) throw IOException("Invalid registry pagination")
        val match = LINK.matchEntire(link) ?: throw IOException("Invalid registry pagination")
        val uri = try { URI(TAGS_URL).resolve(match.groupValues[1]) } catch (_: IllegalArgumentException) {
            throw IOException("Invalid registry pagination")
        }
        if (uri.scheme != "https" || uri.rawAuthority != "ghcr.io" ||
            uri.rawPath != TAGS_PATH || uri.rawFragment != null) throw IOException("Unsafe registry pagination")
        val parts = uri.rawQuery?.split('&') ?: throw IOException("Invalid registry pagination")
        if (parts.size != 2) throw IOException("Invalid registry pagination")
        val params = parts.map { it.split('=', limit = 2) }
        if (params.any { it.size != 2 } || params.map { it[0] }.toSet() != setOf("n", "last")) {
            throw IOException("Invalid registry pagination")
        }
        val n = params.first { it[0] == "n" }[1]
        val last = params.first { it[0] == "last" }[1]
        if (!n.matches(Regex("[0-9]{1,4}")) || n.toInt() !in 1..1000 ||
            last.length !in 1..384 || !CURSOR.matches(last)) throw IOException("Invalid registry pagination")
        return "https://ghcr.io$TAGS_PATH?last=$last&n=$n"
    }

    internal interface Transport {
        @Throws(IOException::class)
        fun get(url: String, headers: Map<String, String>, deadline: Long): Response
    }

    internal data class Response(val status: Int, val headers: Map<String, List<String>>, val body: ByteArray)

    private class HttpTransport : Transport {
        override fun get(url: String, headers: Map<String, String>, deadline: Long): Response {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.requestMethod = "GET"
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                val status = connection.responseCode
                val responseHeaders = connection.headerFields.filterKeys { it != null }
                if (status != 200) return Response(status, responseHeaders, ByteArray(0))
                if (connection.contentLengthLong > MAX_BODY) throw IOException("Registry response too large")
                val output = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        if (System.nanoTime() >= deadline) throw IOException("Registry discovery timed out")
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (output.size() + read > MAX_BODY) throw IOException("Registry response too large")
                        output.write(buffer, 0, read)
                    }
                }
                return Response(status, responseHeaders, output.toByteArray())
            } finally {
                connection.disconnect()
            }
        }
    }

    companion object {
        private const val REPOSITORY = "ghcr.io/droidc-dev/droidc-engine"
        private const val TAGS_PATH = "/v2/droidc-dev/droidc-engine/tags/list"
        private const val TAGS_URL = "https://ghcr.io$TAGS_PATH?n=100"
        private const val MANIFEST_URL = "https://ghcr.io/v2/droidc-dev/droidc-engine/manifests"
        private const val TOKEN_URL = "https://ghcr.io/token?service=ghcr.io&scope=repository:droidc-dev/droidc-engine:pull"
        private const val MAX_BODY = 4 * 1024 * 1024
        private const val MAX_PAGES = 100
        private const val TIME_BUDGET_NANOS = 30_000_000_000L
        private val TAG = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
        private val STABLE = Regex("v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)")
        private val TOKEN = Regex("[A-Za-z0-9._~+/-]+=*")
        private val DIGEST = Regex("sha256:[0-9a-f]{64}")
        private val CURSOR = Regex("(?:[A-Za-z0-9._~-]|%[0-9a-fA-F]{2})+")
        private val LINK = Regex("\\s*<([^<>]+)>\\s*;\\s*rel=\"next\"\\s*")
        private val INDEX_TYPES = setOf(
            "application/vnd.oci.image.index.v1+json",
            "application/vnd.docker.distribution.manifest.list.v2+json",
        )
        private val MANIFEST_TYPES = listOf(
            "application/vnd.oci.image.manifest.v1+json",
            "application/vnd.oci.image.index.v1+json",
            "application/vnd.docker.distribution.manifest.v2+json",
            "application/vnd.docker.distribution.manifest.list.v2+json",
        )

        private fun compareVersions(a: List<String>, b: List<String>): Int {
            for (i in 0..2) {
                val comparison = a[i].length.compareTo(b[i].length).takeIf { it != 0 } ?: a[i].compareTo(b[i])
                if (comparison != 0) return comparison
            }
            return 0
        }

        private fun jsonObject(bytes: ByteArray): JsonObject = try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            Json.parseToJsonElement(text) as? JsonObject ?: throw IOException("Expected JSON object")
        } catch (e: IllegalArgumentException) {
            throw IOException("Invalid registry JSON", e)
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IOException("Invalid registry UTF-8", e)
        }

        private fun stringField(obj: JsonObject, name: String): String =
            (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw IOException("Invalid registry $name")

        private fun singleHeader(headers: Map<String, List<String>>, name: String): String? {
            val values = headers.filterKeys { it.equals(name, ignoreCase = true) }.values.flatten()
            if (values.size > 1) throw IOException("Multiple $name headers")
            return values.singleOrNull()
        }
    }
}
