package io.github.keplersj.selkie.ui

import io.github.keplersj.selkie.watch.WatchImages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch's own short list names images the phone's picker has, under the same addresses and all signed. */
class WatchImagesTest {
    @Test fun `every image the watch offers is one the phone lists as signed`() {
        val phone = ImageCatalog.tuned.filter { it.signed }.mapNotNull { v -> v.ref?.let { v.name to it } } +
            ImageCatalog.listed.filter { it.signed }.map { it.title to it.ref }
        for (image in WatchImages.tuned + WatchImages.others + WatchImages.featured) {
            val ref = image.ref ?: continue
            assertTrue("${image.name} isn't a signed image of the phone's picker", (image.name to ref) in phone)
        }
    }

    @Test fun `an image for one architecture says so on the watch too`() {
        for (image in WatchImages.featured)
            assertEquals(image.name, setOf(Arch.AARCH64) == ImageCatalog.featured.first { it.ref == image.ref }.arches, image.arm64Only)
    }

    @Test fun `a 32-bit watch is offered Pinniped OS only, which the engine trusts by default`() {
        assertEquals(listOf("ghcr.io/pinniped-os/baikal:debian-droidc", "ghcr.io/pinniped-os/monk:forky"), WatchImages.tuned32.map { it.ref })
        assertEquals(WatchImages.tuned.map { it.name }, WatchImages.tuned32.map { it.name })
        assertEquals("Monk", WatchImages.nameOf("ghcr.io/pinniped-os/monk:forky"))
    }

    @Test fun `Baikal is the same image on a 32-bit watch`() {
        assertEquals("ghcr.io/pinniped-os/baikal:debian-droidc", WatchImages.tuned.first { it.name == "Baikal" }.ref)
        assertEquals(WatchImages.tuned.first { it.name == "Baikal" }, WatchImages.tuned32.first { it.name == "Baikal" })
    }
}
