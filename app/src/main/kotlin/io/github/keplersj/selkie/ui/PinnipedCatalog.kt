package io.github.keplersj.selkie.ui

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The factory's rolling signed catalog. Fetch from a background thread. */
internal object PinnipedCatalog {
    private const val RELEASE = "https://github.com/Pinniped-OS/factory/releases/download/catalog/"
    private const val MAX_CATALOG = 256 * 1024
    private const val MAX_SIGNATURE = 512
    private const val REQUEST_TIMEOUT_MS = 4_000
    private val json = Json { ignoreUnknownKeys = true }
    private val repository = Regex("[a-z0-9]+(?:[._-][a-z0-9]+)*")
    private val tag = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
    private val digest = Regex("sha256:[0-9a-f]{64}")

    // Factory keys/cosign.pub, also pinned by droidc-verify. Do not use the catalog's key URL.
    // https://github.com/Pinniped-OS/factory/blob/main/keys/cosign.pub
    private const val FACTORY_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEgakJoQjQPHpGXSWVurJViRyhvph1" +
        "8JU7aFwm6+SCmA2Jd7Pz0rkdKF75KB7gVtyDnwKoysQ5+7hYGCsc1pi10w=="
    private val factoryKey by lazy {
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(FACTORY_KEY)))
    }

    @Serializable
    private data class Snapshot(val schema: Int, val registry: String, val images: List<Entry>)

    @Serializable
    private data class Entry(
        val repo: String,
        val ref: String,
        val tag: String,
        val base: String,
        val aliases: List<String>,
        val digest: String?,
        @SerialName("pretty_name") val name: String,
        val description: String,
        val platform: String?,
        @SerialName("form_factors") val formFactors: List<String>,
        @SerialName("any_device") val anyDevice: Boolean,
        val arches: List<String>,
        val signed: Boolean,
        val session: String? = null,
    )

    /** Null on a failed download or verification, so callers keep the built-in list. */
    fun fetch(arch: String?, download: (String, Int) -> ByteArray = ::downloadAsset): List<TunedVariant>? =
        runCatching {
            verify(download("catalog.json", MAX_CATALOG), download("catalog.json.sig", MAX_SIGNATURE), arch)
        }.getOrNull()

    /** Check the signature over the bytes from the release before decoding any JSON. */
    internal fun verify(
        bytes: ByteArray,
        signature: ByteArray,
        arch: String?,
        key: PublicKey = factoryKey,
    ): List<TunedVariant> {
        require(bytes.size in 1..MAX_CATALOG && signature.size in 1..MAX_SIGNATURE)
        val signatureBytes = Base64.getDecoder().decode(signature.toString(Charsets.US_ASCII).trim())
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(key)
        verifier.update(bytes)
        require(verifier.verify(signatureBytes)) { "Invalid Pinniped OS catalog signature" }

        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        val snapshot = json.decodeFromString<Snapshot>(text)
        require(snapshot.schema == 1 && snapshot.registry == PinnipedOs.REGISTRY && snapshot.images.size <= 256)

        val tuned = snapshot.images.filter { it.platform == PinnipedOs.PLATFORM && it.signed }
        val known = ImageCatalog.tuned.associateBy { it.name }
        val variants = tuned
            .filter { arch == null || arch in it.arches }
            .groupBy { it.repo }
            .values.map { entries -> toVariant(entries, known) }
        require(variants.map { it.name }.distinct().size == variants.size) { "Duplicate Pinniped OS variant names" }

        // Keep the built-in hints for future variants, but do not offer an image the live catalog
        // omits or does not publish for this ABI.
        val present = variants.map { it.name }.toSet()
        return variants + ImageCatalog.tuned.filter { it.name !in present }.map { it.copy(ref = null) }
    }

    private fun toVariant(entries: List<Entry>, known: Map<String, TunedVariant>): TunedVariant {
        for (entry in entries) {
            require(entry.repo.length <= 128 && repository.matches(entry.repo) && tag.matches(entry.tag))
            require(entry.ref == "${PinnipedOs.REGISTRY}/${entry.repo}:${entry.tag}")
            require(entry.digest?.let(digest::matches) == true)
            require(entry.aliases.size <= 32 && entry.aliases.all(tag::matches))
            require(entry.name.isNotBlank() && entry.name.length <= 64 && entry.name.none(Char::isISOControl))
            require(entry.description.isNotBlank() && entry.description.length <= 512 &&
                entry.description.none(Char::isISOControl))
            require(entry.session in setOf("none", "wayland", "screencast"))
        }

        val recommended = entries.firstOrNull { it.base == PinnipedOs.BASE } ?: entries.first()
        val baseAlias = "${recommended.base}-${PinnipedOs.PLATFORM}"
        val tags = buildList {
            if (baseAlias in recommended.aliases) add(baseAlias)
            addAll(recommended.aliases)
            add(recommended.tag)
            for (entry in entries) {
                addAll(entry.aliases)
                add(entry.tag)
            }
        }.distinct()
        val knownVariant = known[recommended.name]
        val devices = DeviceClass.entries.filter { it.name.lowercase() in recommended.formFactors }.toSet()
        val forText = knownVariant?.forText?.takeIf { knownVariant.fits == devices && knownVariant.anyDevice == recommended.anyDevice }
            ?: if (recommended.anyDevice) "Any device" else devices.joinToString { it.name }.ifBlank { "Other devices" }
        return TunedVariant(
            name = recommended.name,
            summary = recommended.description,
            forText = forText,
            fits = devices,
            ref = "${PinnipedOs.REGISTRY}/${recommended.repo}:${tags.first()}",
            anyDevice = recommended.anyDevice,
            signed = true,
            terminalOnly = recommended.session == "none",
            // The factory's catalog says what is published, not what runs here; that is Selkie's own list.
            starts = knownVariant?.starts ?: true,
            alternateTags = tags.drop(1),
        )
    }

    private fun downloadAsset(asset: String, limit: Int): ByteArray {
        val deadline = System.nanoTime() + REQUEST_TIMEOUT_MS * 2_000_000L
        var url = URI(RELEASE + asset)
        repeat(2) {
            val connection = url.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = REQUEST_TIMEOUT_MS
                connection.readTimeout = REQUEST_TIMEOUT_MS
                when (connection.responseCode) {
                    200 -> {
                        if (connection.contentLengthLong > limit) throw IOException("Catalog asset is too large")
                        return connection.inputStream.use { input ->
                            val bytes = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                if (System.nanoTime() >= deadline) throw IOException("Catalog request timed out")
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (bytes.size() + read > limit) throw IOException("Catalog asset is too large")
                                bytes.write(buffer, 0, read)
                            }
                            bytes.toByteArray()
                        }
                    }
                    302, 303, 307, 308 -> {
                        val redirect = connection.getHeaderField("Location") ?: throw IOException("Missing catalog redirect")
                        val uri = URI(redirect)
                        if (uri.scheme != "https" || uri.rawAuthority != "release-assets.githubusercontent.com" ||
                            !uri.rawPath.orEmpty().startsWith("/github-production-release-asset/") ||
                            uri.rawFragment != null) {
                            throw IOException("Unexpected catalog redirect")
                        }
                        url = uri
                    }
                    else -> throw IOException("Catalog download failed: HTTP ${connection.responseCode}")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many catalog redirects")
    }
}
