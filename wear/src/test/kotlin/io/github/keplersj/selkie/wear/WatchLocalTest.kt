package io.github.keplersj.selkie.wear

import io.github.keplersj.selkie.watch.WatchImages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchLocalTest {
    @Test fun `an address is taken as said, typed or sent`() {
        assertEquals("ghcr.io/pinniped-os/monk:fedora-droidc", WatchImages.address("ghcr.io/pinniped-os/monk:fedora-droidc"))
        // Speech adds spaces and capitals.
        assertEquals("quay.io/fedora/fedora-bootc:42", WatchImages.address("Quay.io / Fedora / fedora-bootc :42"))
        assertEquals("localhost:5000/a/b", WatchImages.address("docker://localhost:5000/a/b"))
        val digest = "ghcr.io/a/b@sha256:" + "0123456789abcdef".repeat(4)
        assertEquals(digest, WatchImages.address(digest))
        // A tag keeps its capitals: only the name is lowered.
        assertEquals("ghcr.io/a/b:Stable", WatchImages.address("GHCR.io/A/b:Stable"))
    }

    @Test fun `what isn't an address is refused`() {
        for (bad in listOf(null, "", "monk", "what is the weather", "ghcr.io/a/b; rm -rf /", "--insecure-allow-unsigned",
            "-x/y", "ghcr.io/a/b:", "ghcr.io//b", "/a/b", "ghcr.io/a/b@sha256:short", "a/" + "b".repeat(300))) {
            assertNull(bad, WatchImages.address(bad))
        }
    }

    @Test fun `an image is named by the list, or by the end of its address`() {
        assertEquals("Monk", WatchImages.nameOf("ghcr.io/pinniped-os/monk:fedora-droidc"))
        assertEquals("fedora-bootc", WatchImages.nameOf("quay.io/fedora/fedora-bootc:42"))
        assertEquals("b", WatchImages.nameOf("ghcr.io/a/b@sha256:" + "0".repeat(64)))
    }

    @Test fun `only a 32-bit watch still waits for Baikal`() {
        assertEquals(listOf("Baikal"), WatchImages.tuned32.filter { it.ref == null }.map { it.name })
        assertEquals(emptyList<String>(), WatchImages.tuned.filter { it.ref == null }.map { it.name })
        assertEquals("Baikal", WatchImages.tuned.first().name)
    }

    @Test fun `the container's lines`() {
        val monk = WatchLocal("ghcr.io/pinniped-os/monk:fedora-droidc")
        assertEquals("Monk", monk.line)
        assertEquals("Signed · not running", monk.detail)
        assertEquals("Monk · running", monk.copy(running = true).line)
        assertEquals("Signed · just started", monk.copy(running = true).detail)
        assertEquals("Signed · 18 min", monk.copy(running = true, minutes = 18).detail)
        assertEquals("Signed · 2 h 5 min", monk.copy(running = true, minutes = 125).detail)
        assertEquals("412 MB · signed · 18 min", monk.copy(running = true, minutes = 18, bytes = 432_013_312).detail)
        assertEquals("2.1 GB · signed · not running", monk.copy(bytes = 2_254_857_830).detail)
    }

    @Test fun `progress in words`() {
        assertEquals("Downloading", WatchCreate.phase("pull"))
        assertEquals("Unpacking", WatchCreate.phase("unpack"))
        assertEquals("Checking the signature", WatchCreate.phase("verify"))
        assertEquals("Layers", WatchCreate.phase("layers"))
        // The steps after the unpack don't read as a second unpack starting from nothing.
        for (p in listOf("etc-merge", "ownership", "deploy")) assertEquals("Finishing", WatchCreate.phase(p))
        assertEquals("Cleaning up", WatchCreate.phase("gc"))
        assertNull(WatchCreate.fraction("deploy", 0, 1))
        assertNull(WatchCreate.fraction("etc-merge", 1, 1))
        assertEquals(0.25f, WatchCreate.fraction("unpack", 1, 4))
        assertEquals("Working", WatchCreate.phase(""))
        assertNull(WatchCreate.fraction(5, null))
        assertNull(WatchCreate.fraction(5, 0))
        assertEquals(0.5f, WatchCreate.fraction(5, 10))
        assertEquals(1f, WatchCreate.fraction(20, 10))
    }

    @Test fun `back leads one screen up`() {
        assertEquals(LocalScreen.Detail, LocalScreen.Terminal.back)
        assertEquals(LocalScreen.New, LocalScreen.Address.back)
        assertEquals(LocalScreen.Address, LocalScreen.Type.back)
        assertEquals(LocalScreen.None, LocalScreen.New.back)
        assertEquals(LocalScreen.None, LocalScreen.Create.back)
    }
}
