package io.github.keplersj.selkie.trust

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublishersTest {
    // The shape droidc writes (droidc-verify policy.rs `to_json`).
    private val policy = """
        {"version":1,"default":"reject","images":[
          {"match":"ghcr.io/projectbluefin/bluefin-lts","keyless":{"issuer":"https://token.actions.githubusercontent.com","subject_regex":"^https://github\\.com/projectbluefin/"}},
          {"match":"ghcr.io/ublue-os/*","keys":["-----BEGIN PUBLIC KEY-----\nA\n-----END PUBLIC KEY-----\n"]},
          {"match":"ghcr.io/pinniped-os/*","keys":["-----BEGIN PUBLIC KEY-----\nB\n-----END PUBLIC KEY-----\n"]},
          {"match":"quay.io/pocketblue/*","keys":["k"]},
          {"match":"ghcr.io/empty/*"}
        ],"some_new_field":true}
    """.trimIndent()
    private val entries = Publishers.parse(policy)

    @Test fun reads_droidcs_policy_and_drops_what_trusts_nothing() {
        assertEquals(listOf("ghcr.io/projectbluefin/bluefin-lts", "ghcr.io/ublue-os/*", "ghcr.io/pinniped-os/*", "quay.io/pocketblue/*"),
            entries.map { it.match })
        assertEquals(emptyList<Publishers.Entry>(), Publishers.parse(null))
        assertEquals(emptyList<Publishers.Entry>(), Publishers.parse("not json"))
        assertEquals(emptyList<Publishers.Entry>(), Publishers.parse("{}"))
    }

    @Test fun an_address_loses_its_tag_and_digest() {
        assertEquals("ghcr.io/a/b", Publishers.repository("ghcr.io/a/b:stable"))
        assertEquals("ghcr.io/a/b", Publishers.repository("ghcr.io/a/b@sha256:abc"))
        assertEquals("ghcr.io/a/b", Publishers.repository("ghcr.io/a/b:1@sha256:abc"))
        assertEquals("localhost:5000/a/b", Publishers.repository("localhost:5000/a/b"))
        assertEquals("localhost:5000/a/b", Publishers.repository("localhost:5000/a/b:tag"))
    }

    @Test fun covering_matches_as_droidc_does() {
        assertEquals("ghcr.io/pinniped-os/*", Publishers.covering(entries, "ghcr.io/pinniped-os/droidc/harbor:latest")?.match)
        assertEquals("ghcr.io/projectbluefin/bluefin-lts", Publishers.covering(entries, "ghcr.io/projectbluefin/bluefin-lts:stable")?.match)
        // An exact entry covers that image only, and a prefix needs the slash.
        assertNull(Publishers.covering(entries, "ghcr.io/projectbluefin/bluefin:stable"))
        assertNull(Publishers.covering(entries, "ghcr.io/pinniped-os-evil/monk"))
        assertNull(Publishers.covering(entries, "ghcr.io/pinniped-os"))
        assertNull(Publishers.covering(entries, "quay.io/centos-bootc/centos-bootc:stream10"))
        // The more specific entry wins.
        val both = entries + Publishers.Entry("ghcr.io/pinniped-os/droidc/*", keys = listOf("other"))
        assertEquals("ghcr.io/pinniped-os/droidc/*", Publishers.covering(both, "ghcr.io/pinniped-os/droidc/harbor")?.match)
    }

    @Test fun words_for_a_publisher() {
        assertEquals(listOf("projectbluefin", "Universal Blue", "Pinniped OS", "Pocketblue"), entries.map(Publishers::name))
        assertEquals("ghcr.io/projectbluefin/bluefin-lts only", Publishers.scope(entries[0]))
        assertEquals("Every image under ghcr.io/pinniped-os", Publishers.scope(entries[2]))
        assertEquals("Signed by its build on GitHub", Publishers.check(entries[0]))
        assertEquals("Signed with its own key", Publishers.check(entries[1]))
    }

    @Test fun the_view_puts_publishers_in_use_first_and_names_what_is_unsigned() {
        val v = Publishers.view(entries, listOf("ghcr.io/pinniped-os/droidc/harbor:latest", "quay.io/centos-bootc/centos-bootc:stream10",
            "ghcr.io/pinniped-os/droidc/monk:latest", "ghcr.io/pinniped-os/droidc/harbor:latest"))
        assertEquals("ghcr.io/pinniped-os/*", v.listed[0].entry.match)
        assertEquals(2, v.listed[0].images.size)
        assertEquals(listOf("ghcr.io/projectbluefin/bluefin-lts", "ghcr.io/ublue-os/*", "quay.io/pocketblue/*"), v.listed.drop(1).map { it.entry.match })
        assertEquals(listOf("quay.io/centos-bootc/centos-bootc:stream10"), v.unlisted)
        // With no list at all, everything installed is unlisted.
        assertEquals(1, Publishers.view(emptyList(), listOf("ghcr.io/a/b")).unlisted.size)
    }

    @Test fun an_images_detail_says_who_signed_it_and_what_it_keeps() {
        val t = io.github.keplersj.selkie.ui.ImageDetailText
        assertEquals("From Pinniped OS, on Selkie's list", t.signer(entries[2], unsigned = false))
        assertEquals("Unsigned", t.signer(null, unsigned = false))
        // On the list, but this copy was installed unchecked: still unsigned.
        assertEquals("Unsigned", t.signer(entries[2], unsigned = true))
        assertEquals(true, t.signerDetail(entries[2], unsigned = true).contains("without its signature being checked"))
        assertEquals("It stays while default uses it", t.cantRemove(listOf("default")))
        assertEquals("It stays while a, b and c use it", t.cantRemove(listOf("a", "b", "c")))
        assertEquals("Measuring…", t.kept(null))
        assertEquals(true, t.kept(io.github.keplersj.selkie.storage.ContainerUse("d", 0, 1L shl 30, 1)).startsWith("1 version kept · "))
        assertEquals(true, t.kept(io.github.keplersj.selkie.storage.ContainerUse("d", 0, 1L shl 30, 2)).startsWith("2 versions kept · "))
    }

    @Test fun a_failed_check_at_update_keeps_the_container_and_says_so() {
        val (title, body) = io.github.keplersj.selkie.ui.signatureFailure(io.github.keplersj.selkie.service.OpKind.UPGRADE, "work")
        assertEquals("This update isn't signed by the image's publisher", title)
        assertEquals(true, body.startsWith("work stays on the version it has"))
        assertEquals("This image's signature didn't check out",
            io.github.keplersj.selkie.ui.signatureFailure(io.github.keplersj.selkie.service.OpKind.SWITCH, "work").first)
    }
}
