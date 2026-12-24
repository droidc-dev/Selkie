package io.github.keplersj.selkie.engine

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageRegistryTest {
    private val config = """{"created":"2026-11-24T08:00:00Z","architecture":"arm64"}""".toByteArray()
    private val image = """{"schemaVersion":2,"config":{"digest":"${ImageRegistry.sha256(config)}","size":100},
        "layers":[{"size":1000},{"size":2000}]}""".toByteArray()
    private val index = """{"manifests":[{"digest":"sha256:${"0".repeat(64)}","platform":{"architecture":"amd64","os":"linux"}},
        {"digest":"${ImageRegistry.sha256(image)}","platform":{"architecture":"arm64","os":"linux"}}]}""".toByteArray()
    private val asked = ArrayList<Pair<String, Map<String, String>>>()

    private fun registry(manifest: ByteArray = image, challenge: String =
        """Bearer realm="https://auth.example/token",service="reg.example",scope="repository:other/thing:pull,push"""") =
        ImageRegistry { url, headers ->
            asked += url to headers
            fun ok(b: ByteArray) = ImageRegistry.Response(200, emptyMap(), b)
            when {
                url.startsWith("https://auth.example/token") -> ok("""{"token":"abc.def"}""".toByteArray())
                headers["Authorization"] != "Bearer abc.def" -> ImageRegistry.Response(401, mapOf("www-authenticate" to challenge), ByteArray(0))
                url.endsWith("/manifests/stable") -> ok(index)
                "/manifests/sha256:" in url -> ok(manifest)
                "/blobs/" in url -> ok(config)
                else -> ImageRegistry.Response(404, emptyMap(), ByteArray(0))
            }
        }

    @Test fun this_devices_image_is_sized_and_dated() {
        val p = registry().lookUp("reg.example/team/os:stable", "arm64", created = true)
        assertEquals(Published(ImageRegistry.sha256(image), 3100, "2026-11-24T08:00:00Z"), p)
        // Only ever asks to read this image, whatever the challenge says.
        val token = asked.single { it.first.startsWith("https://auth.example") }
        assertTrue(token.first, token.first.endsWith("scope=repository%3Ateam%2Fos%3Apull"))
        assertFalse("Authorization" in token.second)
    }

    @Test fun a_size_alone_doesnt_read_the_date() {
        assertNull(registry().lookUp("reg.example/team/os:stable", "arm64").created)
        assertTrue(asked.none { "/blobs/" in it.first })
    }

    @Test fun answers_that_arent_what_was_asked_for_are_refused() {
        assertThrows(IOException::class.java) { registry(manifest = """{"layers":[]}""".toByteArray()).lookUp("reg.example/team/os:stable", "arm64") }
        assertThrows(IOException::class.java) { registry().lookUp("reg.example/team/os:stable", "riscv64") }
        assertThrows(IOException::class.java) { registry().lookUp("reg.example/team/os:gone", "arm64") }
        assertThrows(IOException::class.java) {
            registry(challenge = """Bearer realm="http://auth.example/token"""").lookUp("reg.example/team/os:stable", "arm64")
        }
    }

    @Test fun addresses() {
        assertEquals(ImageRegistry.Address("ghcr.io", "a/b", "c"), ImageRegistry.parse("ghcr.io/a/b:c"))
        assertEquals(ImageRegistry.Address("localhost:5000", "b", "latest"), ImageRegistry.parse("localhost:5000/b"))
        for (bad in listOf("", "bluefin", "library/fedora:45", "ghcr.io/a/b@sha256:${"0".repeat(64)}", "ghcr.io/../b:c", "ghcr.io/a b:c", "u@ghcr.io/a:b", "ghcr.io/A:b"))
            assertNull(bad, ImageRegistry.parse(bad))
    }
}
