package io.github.keplersj.selkie.ui

import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnipedCatalogTest {
    private val keyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    private fun sign(bytes: ByteArray): ByteArray = Base64.getEncoder().encode(Signature.getInstance("SHA256withECDSA").run {
        initSign(keyPair.private)
        update(bytes)
        sign()
    })

    private fun verify(text: String, arch: String? = Arch.AARCH64): List<TunedVariant> {
        val bytes = text.toByteArray()
        return PinnipedCatalog.verify(bytes, sign(bytes), arch, keyPair.public)
    }

    private fun snapshot(vararg entries: String) =
        """{"schema":1,"registry":"ghcr.io/pinniped-os","images":[${entries.joinToString(",")}]}"""

    private fun entry(
        repo: String,
        name: String,
        devices: String = "",
        arches: String = "\"aarch64\",\"x86_64\"",
        platform: String = "droidc",
        signed: Boolean = true,
    ) = """
        {
          "repo":"$repo","ref":"ghcr.io/pinniped-os/$repo:47-droidc","tag":"47-droidc","base":"fedora",
          "aliases":["20261213-droidc","fedora-droidc","20261213-droidc"],"digest":"sha256:${"c".repeat(64)}",
          "pretty_name":"$name","description":"Pinniped OS $name","platform":"$platform","form_factors":[$devices],
          "any_device":${devices.isEmpty()},"arches":[$arches],"signed":$signed,
          "session":"${if (devices.isEmpty()) "none" else "wayland"}"
        }
    """.trimIndent()

    @Test fun verifiedEntriesAreRankedByFormFactorAndFilteredByAbi() {
        val published = snapshot(
            entry("monk", "Monk"),
            entry("new-phone", "New phone", "\"phone\"", arches = "\"aarch64\""),
            entry("new-tv", "New TV", "\"tv\""),
            entry("ringed", "Ringed", "\"desktop\"", platform = "surface"),
            entry("unsigned", "Unsigned", signed = false),
        )
        val phone = verify(published)
        assertEquals(listOf("New phone", "Monk", "New TV"),
            ImageCatalog.orderedFor(DeviceClass.Phone, phone).filter { it.ready }.map { it.name })
        assertEquals(ImageSelection.Tuned("New phone"), ImageCatalog.defaultSelection(DeviceClass.Phone, phone))
        assertEquals(listOf("Monk", "New TV"), verify(published, Arch.X86_64).filter { it.ready }.map { it.name })
        assertFalse(phone.first { it.name == "Harbor" }.ready)
        assertTrue(phone.first { it.name == "Monk" }.terminalOnly)
        assertEquals("Pinniped OS Monk", phone.first { it.name == "Monk" }.summary)
    }

    @Test fun recommendedAliasAndExplicitTagsResolveWithoutChangingSignaturePolicy() {
        val variants = verify(snapshot(entry("monk", "Monk")))
        val monk = variants.first { it.name == "Monk" }
        assertEquals(listOf("fedora-droidc", "20261213-droidc", "47-droidc"), monk.tagChoices)
        assertEquals("ghcr.io/pinniped-os/monk:fedora-droidc",
            ImageCatalog.resolve(ImageSelection.Tuned("Monk"), "", variants)?.ref)
        for (tag in monk.alternateTags) {
            val ref = "ghcr.io/pinniped-os/monk:$tag"
            val choice = ImageCatalog.selectionFor(ref, DeviceClass.Phone, variants)
            assertEquals(ImageSelection.Tuned("Monk", ref), choice)
            assertEquals(ImageCatalog.Resolved("Monk", ref, true), ImageCatalog.resolve(choice, "", variants))
        }
        assertNull(ImageCatalog.resolve(ImageSelection.Tuned("Monk", "ghcr.io/pinniped-os/monk:latest"), "", variants))
        assertFalse(ImageCatalog.resolve(ImageSelection.Known("centos"), "", variants)!!.signed)
    }

    @Test fun changingEvenInsignificantWhitespaceFailsSignatureVerification() {
        val bytes = snapshot(entry("monk", "Monk")).toByteArray()
        val signature = sign(bytes)
        assertTrue(PinnipedCatalog.verify(bytes, signature, Arch.AARCH64, keyPair.public).any { it.ready })
        assertThrows(IllegalArgumentException::class.java) {
            PinnipedCatalog.verify(bytes + byteArrayOf(10), signature, Arch.AARCH64, keyPair.public)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinnipedCatalog.verify(bytes, signature, Arch.AARCH64)
        }
    }

    @Test fun signedButMalformedCatalogsAreRejected() {
        val valid = snapshot(entry("monk", "Monk"))
        val malformed = listOf(
            "not a catalog",
            valid.replace("\"schema\":1", "\"schema\":2"),
            valid.replace("ghcr.io/pinniped-os/monk", "ghcr.io/other/monk"),
            valid.replace("20261213-droidc", "foo/bar"),
            snapshot(entry("monk", "Duplicate"), entry("harbor", "Duplicate")),
        )
        for (text in malformed) assertThrows(IllegalArgumentException::class.java) { verify(text) }
    }

    @Test fun downloaderFailureLeavesTheBuiltInChoiceAvailable() {
        assertNull(PinnipedCatalog.fetch(Arch.AARCH64) { _, _ -> throw IOException("offline") })
        assertEquals("ghcr.io/pinniped-os/hooded:fedora-droidc",
            ImageCatalog.resolve(ImageCatalog.defaultSelection(DeviceClass.Phone), "")?.ref)
    }
}
