package io.github.keplersj.selkie.engine

import io.github.keplersj.selkie.ui.downloadable
import io.github.keplersj.selkie.ui.downloadedText
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulledTest {
    private val digest = "sha256:" + "ab".repeat(32)
    private fun note(ref: String = "ghcr.io/pinniped-os/monk:latest", subject: String? = "https://github.com/pinniped-os/monk/x") =
        """{"image_ref":"$ref","manifest_digest":"$digest","config_digest":"sha256:cc","platform":"linux/arm64",
           "bytes":412000000,"pulled_at":"2026-12-24T00:00:00Z",
           "signature":{"verified":true,"mode":"keyless"${subject?.let { ""","subject":"$it"""" } ?: ""}}}"""

    @Test fun a_note_gives_the_address_the_size_and_who_signed() {
        val p = Pulled.parse(note())!!
        assertEquals("ghcr.io/pinniped-os/monk:latest", p.ref)
        assertEquals(digest, p.digest)
        assertEquals(412_000_000L, p.bytes)
        assertEquals("https://github.com/pinniped-os/monk/x", p.signer)
        assertNull(Pulled.parse(note(subject = null))!!.signer)
    }

    @Test fun what_is_not_a_note_is_left_out() {
        assertNull(Pulled.parse("not json"))
        assertNull(Pulled.parse("[]"))
        assertNull(Pulled.parse("""{"image_ref":"","manifest_digest":"$digest"}"""))
        assertNull(Pulled.parse("""{"image_ref":"a/b","manifest_digest":"abc"}"""))
        assertEquals(0L, Pulled.parse("""{"image_ref":"a/b","manifest_digest":"$digest","bytes":-4}""")!!.bytes)
    }

    @Test fun the_folder_is_read_by_address_and_only_json_notes_count() {
        val root = Files.createTempDirectory("pulled").toFile()
        assertEquals(emptyList<Pulled>(), Pulled.read(root))
        val dir = File(root, "pulled").apply { mkdirs() }
        File(dir, "b.json").writeText(note("ghcr.io/z/z:1"))
        File(dir, "a.json").writeText(note("ghcr.io/a/a:1"))
        File(dir, "junk.json").writeText("nope")
        File(dir, "c.json.tmp").writeText(note("ghcr.io/c/c:1"))
        assertEquals(listOf("ghcr.io/a/a:1", "ghcr.io/z/z:1"), Pulled.read(root).map { it.ref })
    }

    @Test fun an_image_a_container_uses_is_no_longer_waiting() {
        val all = listOf(Pulled.parse(note("ghcr.io/a/a:1"))!!, Pulled.parse(note("ghcr.io/z/z:1"))!!)
        assertEquals(listOf("ghcr.io/z/z:1"), Pulled.waiting(all, listOf("ghcr.io/a/a:1")).map { it.ref })
    }

    @Test fun the_commands_are_the_engines() {
        assertEquals(listOf("pull", "ghcr.io/a/a:1"), DroidcArgs.pull("ghcr.io/a/a:1"))
        assertEquals(listOf("gc", "--pulled"), DroidcArgs.gcPulled)
    }

    @Test fun only_something_shaped_like_an_image_address_can_be_downloaded() {
        assertTrue(downloadable("ghcr.io/pinniped-os/monk:latest"))
        assertTrue(downloadable("owner/image"))
        for (bad in listOf("", "monk", "ghcr.io/", "/monk", "https://ghcr.io/a/b", "a/b:", "a b/c")) assertFalse(bad, downloadable(bad))
    }

    @Test fun a_downloaded_image_says_its_size_and_that_it_was_checked() {
        assertTrue(downloadedText(Pulled.parse(note())!!).endsWith(" downloaded · Signed by pinniped-os"))
        assertTrue(downloadedText(Pulled("a/b", digest, 0, null)).startsWith("Signature checked"))
    }

    @Test fun theSignatureListIsResetBeforeAnythingThatChecksOne() {
        for (args in listOf(DroidcArgs.pull("r"), DroidcArgs.switch("r", insecure = false), listOf("upgrade"))) {
            assertTrue(args.toString(), DroidcArgs.verifies(args))
        }
        for (args in listOf(listOf("status"), DroidcArgs.gcPulled, listOf("rollback"), emptyList())) {
            assertFalse(args.toString(), DroidcArgs.verifies(args))
        }
    }
}
