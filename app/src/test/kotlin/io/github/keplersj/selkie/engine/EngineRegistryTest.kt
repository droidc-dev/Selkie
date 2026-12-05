package io.github.keplersj.selkie.engine

import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class EngineRegistryTest {
    private val type = "application/vnd.oci.image.manifest.v1+json"
    private val manifest = """{"schemaVersion":2,"mediaType":"$type"}"""
    private val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(manifest.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun response(body: String, headers: Map<String, List<String>> = emptyMap(), status: Int = 200) =
        EngineRegistry.Response(status, headers, body.toByteArray())

    private fun manifestResponse(body: String = manifest, hash: String = digest, contentType: String = type) =
        response(body, mapOf("Docker-Content-Digest" to listOf(hash), "Content-Type" to listOf(contentType)))

    private fun registry(handler: (String, Map<String, String>) -> EngineRegistry.Response) =
        EngineRegistry(object : EngineRegistry.Transport {
            override fun get(url: String, headers: Map<String, String>, deadline: Long) = handler(url, headers)
        })

    private fun expectFailure(action: () -> Unit) {
        try {
            action()
            fail("Expected IOException")
        } catch (_: IOException) { }
    }

    @Test fun discoversAcrossPagesUsingAnonymousTokenAndVerifiedDigest() {
        val requests = mutableListOf<String>()
        val result = registry { url, headers ->
            requests += url
            when {
                url.contains("/token?") -> {
                    assertTrue(headers.isEmpty())
                    response("""{"token":"abc.123"}""")
                }
                url.endsWith("?n=100") -> {
                    assertEquals("Bearer " + "abc.123", headers["Authorization"])
                    response("""{"tags":["main","v1.9.9","v99.0.0-rc.1","01.0.0"]}""",
                        mapOf("Link" to listOf("""</v2/droidc-dev/droidc-engine/tags/list?n=100&last=v1.9.9>; rel="next"""")))
                }
                url.contains("/tags/list?") -> response("""{"tags":["v1.10.0","2.0.0","v2.0.0"]}""")
                else -> {
                    assertTrue(url.endsWith("/manifests/2.0.0"))
                    assertTrue(headers.getValue("Accept").contains(type))
                    manifestResponse()
                }
            }
        }.discover()
        assertEquals("2.0.0", result.tag)
        assertEquals(digest, result.digest)
        assertEquals("ghcr.io/droidc-dev/droidc-engine@$digest", result.reference)
        assertEquals(4, requests.size)
    }

    @Test fun comparesArbitrarilyLargeVersionNumbersAndRejectsPrereleases() {
        val selected = mutableListOf<String>()
        val result = registry { url, _ ->
            when {
                url.contains("/token?") -> response("""{"token":"token"}""")
                url.contains("/tags/list") -> response(
                    """{"tags":["v99999999999999999999.0.0","v100000000000000000000.0.0","v999999999999999999999.0.0-rc.1","main"]}"""
                )
                else -> { selected += url; manifestResponse() }
            }
        }.discover()
        assertEquals("v100000000000000000000.0.0", result.tag)
        assertTrue(selected.single().endsWith("/${result.tag}"))
    }

    @Test fun rejectsBadTokensTagsAndResponses() {
        for (body in listOf("""{}""", """{"token":4}""", """{"token":"bad\nheader"}""", "not-json")) {
            expectFailure { registry { _, _ -> response(body) }.discover() }
        }
        for (body in listOf("""{}""", """{"tags":null}""", """{"tags":[1]}""",
            """{"tags":["../bad"]}""", """{"tags":["main","v1.0.0-rc.1"]}""")) {
            expectFailure {
                registry { url, _ -> if (url.contains("/token?")) response("""{"token":"ok"}""") else response(body) }
                    .discover()
            }
        }
        expectFailure { registry { _, _ -> response("", status = 302) }.discover() }
        expectFailure { registry { _, _ -> response("x".repeat(4 * 1024 * 1024 + 1)) }.discover() }
        expectFailure {
            registry { _, _ -> EngineRegistry.Response(200, emptyMap(), byteArrayOf(0xc3.toByte(), 0x28)) }.discover()
        }
    }

    @Test fun rejectsUnsafeMalformedAndCyclicPagination() {
        val links = listOf(
            """<https://evil.example/v2/droidc-dev/droidc-engine/tags/list?last=x&n=100>; rel="next"""",
            """<//ghcr.io@evil.example/v2/droidc-dev/droidc-engine/tags/list?last=x&n=100>; rel="next"""",
            """</v2/other/tags/list?last=x&n=100>; rel="next"""",
            """<?last=x&n=100&n=1>; rel="next"""",
            """<?last=x&n=100>; rel="prev"""",
            """<?last=x&n=100>; rel="next"""",
        )
        for (link in links) {
            var pages = 0
            expectFailure {
                registry { url, _ ->
                    if (url.contains("/token?")) response("""{"token":"ok"}""")
                    else {
                        pages++
                        response("""{"tags":["1.0.0"]}""", mapOf("Link" to listOf(link)))
                    }
                }.discover()
            }
            assertTrue(pages <= 2)
        }
    }

    @Test fun verifiesDigestAndManifestMetadata() {
        fun hash(body: String) = "sha256:" + MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val badSchema = """{"schemaVersion":1}"""
        val badMedia = """{"schemaVersion":2,"mediaType":"text/html"}"""
        val invalid = listOf(
            manifestResponse(hash = "sha256:" + "a".repeat(64)),
            manifestResponse(hash = "sha256:" + "A".repeat(64)),
            manifestResponse(contentType = "text/html"),
            manifestResponse(body = badSchema, hash = hash(badSchema)),
            manifestResponse(body = badMedia, hash = hash(badMedia)),
            response(manifest, mapOf("Content-Type" to listOf(type))),
            response(manifest, mapOf("Content-Type" to listOf(type), "Docker-Content-Digest" to listOf(digest, digest))),
        )
        for (bad in invalid) {
            expectFailure {
                registry { url, _ ->
                    when {
                        url.contains("/token?") -> response("""{"token":"ok"}""")
                        url.contains("/tags/list") -> response("""{"tags":["1.0.0"]}""")
                        else -> bad
                    }
                }.discover()
            }
        }

    }

    @Test fun limitsPaginationAndPropagatesNetworkErrors() {
        var pages = 0
        expectFailure {
            registry { url, _ ->
                if (url.contains("/token?")) response("""{"token":"ok"}""")
                else {
                    pages++
                    response("""{"tags":["1.0.0"]}""", mapOf("Link" to listOf(
                        """</v2/droidc-dev/droidc-engine/tags/list?last=page$pages&n=100>; rel="next""""
                    )))
                }
            }.discover()
        }
        assertEquals(100, pages)
        expectFailure { registry { _, _ -> throw IOException("network unavailable") }.discover() }
    }
}
