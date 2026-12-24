package io.github.keplersj.selkie.engine

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What a registry says an image's address names now, for one CPU architecture. */
data class Published(
    /** The manifest the engine would install, `sha256:…`. */
    val manifest: String,
    /** The compressed size of everything it is made of. */
    val bytes: Long,
    /** When it was built, as the image says (RFC 3339), or null. */
    val created: String? = null,
)

/**
 * Asks a registry what an address names now: a size to show and a digest to compare. It downloads no layers,
 * installs nothing and vouches for nothing. The engine resolves the address again, and checks the signature,
 * when an image is really installed. Run off the main thread.
 */
class ImageRegistry internal constructor(private val get: (url: String, headers: Map<String, String>) -> Response) {
    constructor() : this(::httpGet)

    /** Header names are lower case. */
    class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    data class Address(val host: String, val path: String, val tag: String)

    /** [created] also reads the image's own description, for its date: one more request. */
    @Throws(IOException::class)
    fun lookUp(ref: String, arch: String, created: Boolean = false): Published {
        val at = parse(ref) ?: throw IOException("Not an address with a registry and a tag")
        val base = "https://${at.host}/v2/${at.path}"
        var auth = emptyMap<String, String>()
        fun fetch(url: String, accept: String?): Response {
            val headers = if (accept == null) emptyMap() else mapOf("Accept" to accept)
            var r = get(url, auth + headers)
            if (r.status == 401 && auth.isEmpty()) {
                auth = mapOf("Authorization" to "Bearer " + token(r.headers["www-authenticate"], at))
                r = get(url, auth + headers)
            }
            if (r.status != 200) throw IOException("The registry answered ${r.status}")
            if (r.body.size > MAX_BODY) throw IOException("The registry's answer is too large")
            return r
        }
        var bytes = fetch("$base/manifests/${at.tag}", MANIFESTS).body
        var body = json(bytes)
        (body["manifests"] as? JsonArray)?.let { list ->
            val digest = list.filterIsInstance<JsonObject>().firstOrNull {
                val p = it["platform"] as? JsonObject
                p?.text("architecture") == arch && (p.text("os") ?: "linux") == "linux"
            }?.text("digest")?.takeIf(DIGEST::matches) ?: throw IOException("No image for this kind of device")
            bytes = fetch("$base/manifests/$digest", MANIFESTS).body
            if (sha256(bytes) != digest) throw IOException("The registry sent another manifest")
            body = json(bytes)
        }
        val layers = body["layers"] as? JsonArray ?: throw IOException("Not an image")
        val config = body["config"] as? JsonObject
        val size = layers.filterIsInstance<JsonObject>().sumOf { it.size() } + (config?.size() ?: 0)
        val date = (body["annotations"] as? JsonObject)?.text(CREATED)
            ?: if (created) runCatching {
                val digest = config!!.text("digest")!!.also { require(DIGEST.matches(it)) }
                val blob = fetch("$base/blobs/$digest", null).body
                require(sha256(blob) == digest)
                json(blob).text("created")
            }.getOrNull() else null
        return Published(sha256(bytes), size, date?.take(40))
    }

    private fun token(challenge: String?, at: Address): String {
        if (challenge == null || !challenge.startsWith("Bearer ", ignoreCase = true)) throw IOException("The registry wants a sign-in")
        val fields = FIELD.findAll(challenge).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
        val realm = fields["realm"]?.let { runCatching { URI(it) }.getOrNull() }
            ?.takeIf { it.scheme == "https" && it.host != null && it.userInfo == null && it.fragment == null }
            ?: throw IOException("The registry's sign-in address isn't usable")
        // Always this image, read only, whatever scope the challenge names.
        val query = listOfNotNull(fields["service"]?.let { "service=" + enc(it) }, "scope=" + enc("repository:${at.path}:pull"))
        val r = get(realm.toString() + (if (realm.rawQuery == null) "?" else "&") + query.joinToString("&"), emptyMap())
        if (r.status != 200) throw IOException("The registry refused to be read (${r.status})")
        val o = json(r.body)
        return (o.text("token") ?: o.text("access_token"))?.takeIf { it.length <= 16_384 && TOKEN.matches(it) }
            ?: throw IOException("The registry sent no token")
    }

    companion object {
        private const val MAX_BODY = 4 * 1024 * 1024
        private const val TIMEOUT_MS = 10_000
        private const val CREATED = "org.opencontainers.image.created"
        private const val MANIFESTS = "application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, " +
            "application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.docker.distribution.manifest.v2+json"
        private val DIGEST = Regex("sha256:[0-9a-f]{64}")
        private val HOST = Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?(?::[0-9]{1,5})?")
        private val PATH = Regex("[a-z0-9]+(?:[._-]+[a-z0-9]+)*(?:/[a-z0-9]+(?:[._-]+[a-z0-9]+)*)*")
        private val TAG = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
        private val FIELD = Regex("([A-Za-z]+)=\"([^\"]*)\"")
        private val TOKEN = Regex("[A-Za-z0-9._~+/=-]+")

        /** The registry, name and tag of [ref]; null for one pinned to a digest, which can't change. */
        fun parse(ref: String): Address? {
            if ('@' in ref || ref.length > 512) return null
            val host = ref.substringBefore('/', "")
            if (!HOST.matches(host) || ('.' !in host && ':' !in host)) return null
            val rest = ref.substringAfter('/')
            val path = rest.substringBefore(':')
            val tag = rest.substringAfter(':', "latest")
            return Address(host, path, tag).takeIf { PATH.matches(path) && TAG.matches(tag) }
        }

        /** An `Arch` name as registries write it. */
        fun platform(arch: String?): String? = when (arch) { "aarch64" -> "arm64"; "x86_64" -> "amd64"; else -> null }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun json(b: ByteArray): JsonObject = try {
            Json.parseToJsonElement(b.toString(Charsets.UTF_8)) as? JsonObject ?: throw IOException("Not a registry's answer")
        } catch (e: IllegalArgumentException) { throw IOException("Not a registry's answer", e) }
        private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.size(): Long = (this["size"] as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it >= 0 } ?: 0
        internal fun sha256(b: ByteArray) = "sha256:" + MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xff) }

        private fun httpGet(url: String, headers: Map<String, String>): Response {
            var at = URI(url)
            var send = headers
            repeat(4) {
                if (at.scheme != "https") throw IOException("The registry sent Selkie to an unprotected address")
                val c = at.toURL().openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = TIMEOUT_MS; c.readTimeout = TIMEOUT_MS
                    send.forEach(c::setRequestProperty)
                    val status = c.responseCode
                    if (status in setOf(301, 302, 303, 307, 308)) {
                        val next = at.resolve(c.getHeaderField("Location") ?: throw IOException("A redirect to nowhere"))
                        // The registry's token is for the registry, not for the store it keeps its files in.
                        if (next.host != at.host) send = send - "Authorization"
                        at = next
                        return@repeat
                    }
                    val out = ByteArrayOutputStream()
                    if (status == 200) c.inputStream.use { input ->
                        val buffer = ByteArray(16_384)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (out.size() + n > MAX_BODY) throw IOException("The registry's answer is too large")
                            out.write(buffer, 0, n)
                        }
                    }
                    val h = c.headerFields.filterKeys { it != null }.entries.associate { it.key.lowercase() to it.value.first() }
                    return Response(status, h, out.toByteArray())
                } finally { c.disconnect() }
            }
            throw IOException("Too many redirects")
        }
    }
}
