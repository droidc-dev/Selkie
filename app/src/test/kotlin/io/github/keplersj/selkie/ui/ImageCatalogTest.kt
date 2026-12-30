package io.github.keplersj.selkie.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCatalogTest {
    private fun names(d: DeviceClass, v: List<TunedVariant> = ImageCatalog.tuned) = ImageCatalog.orderedFor(d, v).map { it.name }

    @Test fun phoneOrderPutsTheFittingVariantFirstThenAnyDevice() {
        assertEquals(
            listOf("Hooded", "Harp", "Ribbon", "Weddell", "Monk", "Harbor", "Ringed", "Elephant", "Leopard", "Baikal"),
            names(DeviceClass.Phone),
        )
    }

    @Test fun tabletAndXrOrder() {
        assertEquals(
            listOf("Harbor", "Harp", "Ringed", "Ribbon", "Weddell", "Monk", "Hooded", "Elephant", "Leopard", "Baikal"),
            names(DeviceClass.Tablet),
        )
        assertEquals(
            listOf("Harbor", "Monk", "Hooded", "Harp", "Ringed", "Ribbon", "Elephant", "Leopard", "Baikal", "Weddell"),
            names(DeviceClass.Xr),
        )
        assertEquals(
            listOf("Harbor", "Hooded", "Harp", "Ribbon", "Weddell", "Monk", "Ringed", "Elephant", "Leopard", "Baikal"),
            names(DeviceClass.Foldable),
        )
    }

    @Test fun theFittingSignedImageIsPreselected() {
        assertEquals(ImageSelection.Tuned("Hooded"), ImageCatalog.defaultSelection(DeviceClass.Phone))
        assertEquals(ImageSelection.Tuned("Harbor"), ImageCatalog.defaultSelection(DeviceClass.Tablet))
        assertEquals(ImageSelection.Tuned("Elephant"), ImageCatalog.defaultSelection(DeviceClass.Tv))
    }

    @Test fun withNoSignedTunedImageTheSignedBluefinIsPreselected() {
        val nothing = ImageCatalog.tuned.map { it.copy(ref = null) }
        val unsigned = ImageCatalog.tuned.map { it.copy(signed = false) }
        for (d in DeviceClass.entries) {
            assertEquals(ImageSelection.Known("bluefin"), ImageCatalog.defaultSelection(d, nothing))
            // An unsigned image can be chosen but is never preselected.
            assertEquals(ImageSelection.Known("bluefin"), ImageCatalog.defaultSelection(d, unsigned))
        }
    }

    @Test fun pinnipedOsDroidcImagesArePublished() {
        val refs = ImageCatalog.tuned.filter { it.ref != null }.associate { it.name to it.ref }
        assertEquals(mapOf(
            "Harbor" to "ghcr.io/pinniped-os/harbor:fedora-droidc",
            "Monk" to "ghcr.io/pinniped-os/monk:fedora-droidc",
            "Hooded" to "ghcr.io/pinniped-os/hooded:fedora-droidc",
            "Harp" to "ghcr.io/pinniped-os/harp:fedora-droidc",
            "Ribbon" to "ghcr.io/pinniped-os/ribbon:fedora-droidc",
            "Ringed" to "ghcr.io/pinniped-os/ringed:fedora-droidc",
            "Elephant" to "ghcr.io/pinniped-os/elephant:fedora-droidc",
            "Leopard" to "ghcr.io/pinniped-os/leopard:fedora-droidc",
            "Baikal" to "ghcr.io/pinniped-os/baikal:debian-droidc",
            "Weddell" to "ghcr.io/pinniped-os/weddell:debian-droidc",
        ), refs)
        assertTrue(ImageCatalog.tuned.filter { it.ref != null }.all { it.ready })
    }

    @Test fun anImageWhoseSessionDoesNotStartIsNotPreselected() {
        val broken = ImageCatalog.tuned.map { if (it.name == "Hooded") it.copy(starts = false) else it }
        assertEquals(ImageSelection.Tuned("Harp"), ImageCatalog.defaultSelection(DeviceClass.Phone, broken))
    }

    @Test fun anUnpublishedVariantResolvesToNothing() {
        val unpublished = ImageCatalog.tuned.map { if (it.name == "Leopard") it.copy(ref = null) else it }
        assertNull(ImageCatalog.resolve(ImageSelection.Tuned("Leopard"), "", unpublished))
        assertEquals("ghcr.io/pinniped-os/hooded:fedora-droidc",
            ImageCatalog.resolve(ImageSelection.Tuned("Hooded"), "")?.ref)
    }

    @Test fun selectionForCurrentImage() {
        assertEquals(ImageSelection.Known("centos"), ImageCatalog.selectionFor(Images.CENTOS, DeviceClass.Phone))
        assertEquals(ImageSelection.Custom, ImageCatalog.selectionFor("ghcr.io/example/x:1", DeviceClass.Phone))
        for (name in listOf("Harbor", "Monk", "Hooded", "Harp", "Ribbon", "Ringed", "Elephant", "Leopard")) {
            val image = name.lowercase()
            for (tag in listOf("fedora-droidc", "45-droidc")) {
                val ref = "ghcr.io/pinniped-os/$image:$tag"
                val choice = ImageCatalog.selectionFor(ref, DeviceClass.Phone)
                assertEquals(ImageSelection.Tuned(name, ref), choice)
                assertEquals(ref, ImageCatalog.resolve(choice, "")?.ref)
                assertEquals(name, imageTitle(ref))
                assertEquals(name, imageTitle(ref, ImageCatalog.tuned))
            }
        }
        for (ref in listOf("ghcr.io/pinniped-os/weddell:45-droidc", "ghcr.io/pinniped-os/monk:46-droidc",
            "ghcr.io/example/monk:45-droidc", "ghcr.io/pinniped-os/monk:45")) {
            assertEquals(ImageSelection.Custom, ImageCatalog.selectionFor(ref, DeviceClass.Phone))
        }
        assertEquals(ImageSelection.Custom, ImageCatalog.selectionFor(
            "ghcr.io/pinniped-os/monk:45-droidc", DeviceClass.Phone, emptyList()))
    }

    @Test fun aTunedImageAlsoOffersThePlainOne() {
        val monk = ImageCatalog.tuned.first { it.name == "Monk" }
        assertEquals("fedora", monk.plainTag)
        val ref = "ghcr.io/pinniped-os/monk:fedora"
        assertEquals(ImageCatalog.Resolved("Monk", ref, true), ImageCatalog.resolve(ImageSelection.Tuned("Monk", ref), ""))
        assertNull(monk.copy(ref = null).plainTag)
        assertNull(monk.copy(signed = false).plainTag)
        assertNull(monk.copy(ref = "ghcr.io/example/monk:fedora-droidc").plainTag)
        assertTrue(monk.tagNote("fedora").startsWith("The plain image."))
        assertTrue(monk.tagNote("20261213-droidc").startsWith("Stays on one build"))
        assertTrue(monk.tagNote("fedora-droidc").startsWith("Recommended"))
    }

    @Test fun anUnavailableExplicitRefNeverResolvesToTheCurrentRecommendation() {
        val formerlyOffered = ImageSelection.Tuned("Harbor", "ghcr.io/pinniped-os/harbor:47-droidc")
        assertNull(ImageCatalog.resolve(formerlyOffered, ""))

        val republished = ImageCatalog.tuned.first { it.name == "Harbor" }.copy(
            ref = "ghcr.io/pinniped-os/renamed:fedora-droidc",
            alternateTags = listOf("47-droidc"),
        )
        assertNull(ImageCatalog.resolve(formerlyOffered, "", listOf(republished)))

        val recommended = ImageSelection.Tuned("Harbor", republished.ref)
        assertEquals(republished.ref, ImageCatalog.resolve(recommended, "", listOf(republished))?.ref)
    }

    @Test fun centosIsMarkedUnsigned() {
        val r = ImageCatalog.resolve(ImageSelection.Known("centos"), "")!!
        assertFalse(r.signed)
        assertTrue(ImageCatalog.resolve(ImageSelection.Known("bluefin"), "")!!.signed)
    }

    @Test fun customAddresses() {
        assertEquals("image:latest", ImageCatalog.resolve(ImageSelection.Custom, "  registry.example/team/image:latest ")?.title)
        assertNull(ImageCatalog.resolve(ImageSelection.Custom, "not an image"))
        assertNull(ImageCatalog.resolve(ImageSelection.Custom, "latest"))
    }

    @Test fun columnsPerDevice() {
        assertEquals(1, ImageCatalog.columns(DeviceClass.Phone))
        assertEquals(2, ImageCatalog.columns(DeviceClass.Foldable))
        assertEquals(2, ImageCatalog.columns(DeviceClass.Tablet))
        assertEquals(3, ImageCatalog.columns(DeviceClass.Desktop))
        assertEquals(2, ImageCatalog.columns(DeviceClass.Xr))
    }

    @Test fun emptyStateLeadsWithBluefinUntilATunedImageShips() {
        assertEquals("Start with Bluefin LTS, a signed GNOME desktop, or use any other image.",
            ImageCatalog.emptyStateLead(ImageCatalog.tuned.map { it.copy(ref = null) }))
        assertEquals("Start with an image made for Selkie, or use any other.",
            ImageCatalog.emptyStateLead(ImageCatalog.tuned.map { if (it.name == "Monk") it.copy(ref = "ghcr.io/x/monk:1") else it }))
    }

    @Test fun pinnipedDroidcRefsFollowTheFactoryTagScheme() {
        assertEquals("ghcr.io/pinniped-os/monk:fedora-droidc", PinnipedOs.droidcRef("monk"))
        assertEquals("ghcr.io/pinniped-os/harbor:fedora-droidc", PinnipedOs.droidcRef("harbor"))
        assertEquals("ghcr.io/pinniped-os/hooded:fedora-droidc", PinnipedOs.droidcRef("hooded"))
    }

    @Test fun publishedPinnipedOsImagesAreSigned() {
        assertEquals(ImageCatalog.tuned.filter { it.ref != null }, ImageCatalog.tuned.filter { it.signed })
        for (name in listOf("Harbor", "Monk", "Hooded", "Harp", "Ribbon", "Ringed", "Elephant")) {
            assertTrue(ImageCatalog.resolve(ImageSelection.Tuned(name), "")!!.signed)
        }
    }

    @Test fun archFromAbis() {
        assertEquals(Arch.AARCH64, Arch.of(listOf("arm64-v8a", "armeabi-v7a", "armeabi")))
        assertEquals(Arch.X86_64, Arch.of(listOf("x86_64", "x86", "arm64-v8a")))
        assertNull(Arch.of(listOf("armeabi-v7a")))
    }

    @Test fun featuredDistrosFollowTheDevicesArchitecture() {
        val arm = ImageCatalog.featuredFor(DeviceClass.Tablet, Arch.AARCH64).map { it.id }
        assertTrue("pocketblue-gnome" in arm)
        assertTrue("tunaos-bonito-gnome" in arm)
        assertFalse("tunaos-albacore-gnome" in arm)
        val x86 = ImageCatalog.featuredFor(DeviceClass.Tablet, Arch.X86_64).map { it.id }
        assertEquals(listOf("tunaos-bonito-gnome", "tunaos-albacore-gnome"), x86)
        assertEquals(ImageCatalog.featured.size, ImageCatalog.featuredFor(DeviceClass.Tablet, null).size)
    }

    @Test fun featuredDistrosThatFitTheDeviceComeFirst() {
        val phone = ImageCatalog.featuredFor(DeviceClass.Phone, Arch.AARCH64).map { it.id }
        assertEquals(
            listOf("pocketblue-gnome-mobile", "pocketblue-phosh", "pocketblue-plasma-mobile"),
            phone.take(3),
        )
        val tablet = ImageCatalog.featuredFor(DeviceClass.Tablet, Arch.AARCH64).map { it.id }
        assertEquals("pocketblue-gnome", tablet.first())
    }

    @Test fun pocketblueIsSignedAndTunaOsIsNot() {
        for (k in ImageCatalog.featured) {
            assertEquals(k.id, k.ref.startsWith("quay.io/pocketblue/"), k.signed)
            assertEquals(k.id, k.signed, "Signed" in k.chips)
            assertEquals(k.id, !k.signed, "Unsigned" in k.chips)
        }
        assertEquals("quay.io/pocketblue/xiaomi-nabu-phosh:45",
            ImageCatalog.resolve(ImageSelection.Known("pocketblue-phosh"), "")?.ref)
        assertFalse(ImageCatalog.resolve(ImageSelection.Known("tunaos-bonito-gnome"), "")!!.signed)
    }

    @Test fun featuredDistrosAreListedButNeverPreselected() {
        assertEquals(ImageSelection.Known("tunaos-albacore-kde"),
            ImageCatalog.selectionFor("ghcr.io/tuna-os/albacore:kde", DeviceClass.Tablet))
        assertTrue(Images.isKnown("quay.io/pocketblue/xiaomi-nabu-gnome-desktop:45"))
        assertFalse(Images.isKnown("quay.io/pocketblue/xiaomi-nabu-gnome-desktop:44"))
        for (d in DeviceClass.entries) {
            val sel = ImageCatalog.defaultSelection(d)
            assertTrue(ImageCatalog.featured.none { ImageSelection.Known(it.id) == sel })
        }
    }

    @Test fun theClosedMoreImagesLineIsShortAndStartsWithWhatCanBeChosen() {
        assertEquals("Featured distros · other bootc images · any address · 6 not ready yet", ImageCatalog.moreLine(true, 6))
        assertEquals("Other bootc images · any address", ImageCatalog.moreLine(false, 0))
    }
}
