package io.github.keplersj.selkie.ui

/** The kind of device or window Selkie is showing on, which decides what the picker recommends. */
enum class DeviceClass { Phone, Foldable, Tablet, Desktop, Xr, Tv, Car, Watch }

/**
 * Pinniped OS, the distro droidc-tuned images come from. Its factory (github.com/Pinniped-OS/factory) tags
 * images `<image>:<release>[-<platform>]` and provides floating base aliases. The `-droidc` overlay is tuned for
 * droidc and Selkie, with aarch64 and x86_64 (the emulator) in one index.
 */
object PinnipedOs {
    const val REGISTRY = "ghcr.io/pinniped-os"
    const val BASE = "fedora"
    const val PLATFORM = "droidc"

    /** The base of Weddell alone, since only Debian packages Lomiri. */
    const val DEBIAN = "debian"

    /** The floating droidc overlay of [image], such as `ghcr.io/pinniped-os/monk:fedora-droidc`. */
    fun droidcRef(image: String, base: String = BASE): String = "$REGISTRY/$image:$base-$PLATFORM"
}

/**
 * A droidc-tuned Pinniped OS image. [ref] is null until Selkie can pull it; until then the picker shows it as
 * "Coming later" and it can't be chosen. [signed] is false until droidc's default policy trusts the image's
 * signer, so the picker marks it Unsigned and asks before installing it unchecked.
 */
data class TunedVariant(
    val name: String,
    val summary: String,
    /** Who it's for, as the chip shows it. */
    val forText: String,
    val fits: Set<DeviceClass>,
    val ref: String?,
    val anyDevice: Boolean = false,
    val signed: Boolean = false,
    /** No graphical session: it is used from a terminal. */
    val terminalOnly: Boolean = false,
    /** False while its session is known not to start in Selkie, on any device. It is listed, and can't be chosen. */
    val starts: Boolean = true,
    /** Additional tags from the same verified catalog entry. */
    val alternateTags: List<String> = emptyList(),
) {
    /** Published, and known to start: what the picker lets someone choose. */
    val ready: Boolean get() = ref != null && starts

    /** The recommended tag first, then the other verified choices. */
    val tagChoices: List<String>
        get() = ref?.let { listOf(it.substringAfterLast(':')) + alternateTags }.orEmpty()

    /** The same image without the droidc overlay: signed with the same key, and not made for Selkie. */
    val plainTag: String?
        get() = PinnipedOs.BASE.takeIf {
            signed && ref?.startsWith("${PinnipedOs.REGISTRY}/") == true && ref.endsWith(":${PinnipedOs.BASE}-${PinnipedOs.PLATFORM}")
        }

    /** What the picker says about [tag]. */
    fun tagNote(tag: String): String = when {
        tag == ref?.substringAfterLast(':') -> "Recommended. Built for Selkie."
        tag == plainTag -> "The plain image. Signed, but not tuned; some things won't start."
        Regex("(^|\\D)\\d{8}(\\D|$)").containsMatchIn(tag) -> "Stays on one build, without updates."
        else -> "Another version built for Selkie."
    }

    fun refForTag(tag: String?): String? {
        val recommended = ref ?: return null
        if (tag == null) return recommended
        val repo = recommended.substringBeforeLast(':')
        val historical = tag == "45-${PinnipedOs.PLATFORM}" && alternateTags.isEmpty() &&
            recommended.startsWith("${PinnipedOs.REGISTRY}/") &&
            recommended.endsWith(":${PinnipedOs.BASE}-${PinnipedOs.PLATFORM}")
        return if (tag in tagChoices || tag == plainTag || historical) "$repo:$tag" else null
    }

    /** An explicit address must still be offered unchanged before the picker can submit it. */
    fun availableRef(selectedRef: String?): String? = when {
        selectedRef == null || selectedRef == ref -> ref
        refForTag(selectedRef.substringAfterLast(':')) == selectedRef -> selectedRef
        else -> null
    }
}

/** The CPU architectures droidc runs on, by their OCI-ish names in droidc's `platform` output. */
object Arch {
    const val AARCH64 = "aarch64"
    const val X86_64 = "x86_64"
    val ALL = setOf(AARCH64, X86_64)

    /** The architecture of the first ABI droidc can run on, from `Build.SUPPORTED_ABIS`; null if none. */
    fun of(abis: List<String>): String? = abis.firstNotNullOfOrNull {
        when (it) {
            "arm64-v8a" -> AARCH64
            "x86_64" -> X86_64
            else -> null
        }
    }
}

/**
 * Another bootc image Selkie knows by name. [signed] is false where droidc can't verify its signature. [arches] are
 * the architectures it was seen to boot on, and [fits] the devices it suits, as [TunedVariant.fits].
 */
data class KnownImage(
    val id: String,
    val title: String,
    val ref: String,
    val chips: List<String>,
    val signed: Boolean,
    val arches: Set<String> = Arch.ALL,
    val fits: Set<DeviceClass> = emptySet(),
    /** The device its publisher builds it for, where that is one device; droidc runs only its userspace. */
    val madeFor: String? = null,
) {
    /** As its chips say. */
    val terminalOnly: Boolean get() = "Terminal only" in chips
}

/** Pocketblue, Fedora Atomic for phones and tablets: `quay.io/pocketblue/<device>-<desktop>:<Fedora release>`. */
object Pocketblue {
    const val REGISTRY = "quay.io/pocketblue"
    const val RELEASE = "45"
}

/** TunaOS: `ghcr.io/tuna-os/<flavor>:<desktop>`, Albacore on AlmaLinux and Bonito on Fedora. */
object TunaOs {
    const val REGISTRY = "ghcr.io/tuna-os"
}

/** What the picker has chosen. */
sealed interface ImageSelection {
    data class Tuned(val name: String, val ref: String? = null) : ImageSelection
    data class Known(val id: String) : ImageSelection
    data object Custom : ImageSelection
}

object ImageCatalog {
    // Pinniped OS's droidc overlays, all published and signed with its cosign key, which the droidc pinned in
    // droidc.digest trusts by default (droidc-dev/droidc#148). Hooded's Phosh needs droidc 0.22.1
    // (droidc-dev/droidc#349) and proot's patch 0021 (#359) to stay up. Leopard (Pinniped-OS/factory#410) and
    // Baikal (Pinniped-OS/factory#408) have passed the factory's droidc gate but haven't run on a device. Weddell
    // is the Lomiri image (Pinniped-OS/factory#179). There is none of its own for headsets, which Harbor serves.
    val tuned: List<TunedVariant> = listOf(
        TunedVariant("Harbor", "Pinniped OS with GNOME", "Tablet, desktop window, XR panels, parked car",
            setOf(DeviceClass.Foldable, DeviceClass.Tablet, DeviceClass.Desktop, DeviceClass.Xr, DeviceClass.Car),
            ref = PinnipedOs.droidcRef("harbor"), signed = true),
        TunedVariant("Monk", "Pinniped OS, terminal only", "Any device", emptySet(),
            ref = PinnipedOs.droidcRef("monk"), signed = true, anyDevice = true, terminalOnly = true),
        TunedVariant("Hooded", "Pinniped OS with Phosh", "Phone", setOf(DeviceClass.Phone, DeviceClass.Foldable),
            ref = PinnipedOs.droidcRef("hooded"), signed = true),
        TunedVariant("Harp", "Pinniped OS with Plasma Mobile", "Phone, tablet", setOf(DeviceClass.Phone, DeviceClass.Foldable, DeviceClass.Tablet),
            ref = PinnipedOs.droidcRef("harp"), signed = true),
        TunedVariant("Ringed", "Pinniped OS with KDE Plasma", "Tablet, desktop window", setOf(DeviceClass.Tablet, DeviceClass.Desktop),
            ref = PinnipedOs.droidcRef("ringed"), signed = true),
        TunedVariant("Ribbon", "Pinniped OS with GNOME Mobile", "Phone, tablet", setOf(DeviceClass.Phone, DeviceClass.Foldable, DeviceClass.Tablet),
            ref = PinnipedOs.droidcRef("ribbon"), signed = true),
        TunedVariant("Elephant", "Pinniped OS with Plasma Bigscreen", "TV", setOf(DeviceClass.Tv),
            ref = PinnipedOs.droidcRef("elephant"), signed = true),
        TunedVariant("Leopard", "Steam game mode", "TV, handheld", setOf(DeviceClass.Tv),
            ref = PinnipedOs.droidcRef("leopard"), signed = true),
        TunedVariant("Baikal", "A watch-sized system", "Watch", setOf(DeviceClass.Watch),
            ref = PinnipedOs.droidcRef("baikal", PinnipedOs.DEBIAN), signed = true),
        TunedVariant("Weddell", "Pinniped OS with Lomiri, from Ubuntu Touch", "Phone, tablet, desktop window",
            setOf(DeviceClass.Phone, DeviceClass.Foldable, DeviceClass.Tablet, DeviceClass.Desktop),
            ref = PinnipedOs.droidcRef("weddell", PinnipedOs.DEBIAN), signed = true),
    )

    val known: List<KnownImage> = listOf(
        KnownImage("bluefin", "Bluefin LTS", Images.BLUEFIN, listOf("GNOME desktop", "Signed", "Not tuned"), signed = true),
        KnownImage("centos", "CentOS Stream 10", Images.CENTOS, listOf("Terminal only", "Unsigned", "Not tuned"), signed = false),
    )

    // Distros Selkie features, each checked under droidc on the architectures listed (droidc's measure-images
    // workflow). Pocketblue (quay.io/pocketblue) publishes Fedora Atomic images for phones and tablets, arm64
    // only, signed with a key droidc trusts by default; droidc runs only their userspace, so the Xiaomi Pad 5
    // build serves any arm64 device. TunaOS (ghcr.io/tuna-os) publishes AlmaLinux (Albacore) and Fedora (Bonito)
    // desktops, signed with cosign v3 bundles that droidc can't check yet (droidc-dev/droidc#186): Unsigned.
    val featured: List<KnownImage> = listOf(
        pocketblue("gnome", "GNOME", "gnome-desktop", "GNOME desktop", large),
        pocketblue("gnome-mobile", "GNOME Mobile", "gnome-mobile", "GNOME Mobile", handheld),
        pocketblue("phosh", "Phosh", "phosh", "Phosh", handheld),
        pocketblue("plasma-mobile", "Plasma Mobile", "plasma-mobile", "Plasma Mobile", handheld),
        tunaOs("bonito", "gnome", "Bonito GNOME", "GNOME desktop", Arch.ALL),
        tunaOs("albacore", "gnome", "Albacore GNOME", "GNOME desktop", setOf(Arch.X86_64)),
        tunaOs("albacore", "kde", "Albacore KDE", "Plasma desktop", setOf(Arch.AARCH64)),
    )

    private val large get() = setOf(DeviceClass.Foldable, DeviceClass.Tablet, DeviceClass.Desktop)
    private val handheld get() = setOf(DeviceClass.Phone, DeviceClass.Foldable)

    private fun pocketblue(id: String, name: String, desktop: String, chip: String, fits: Set<DeviceClass>) =
        KnownImage(
            "pocketblue-$id", "Pocketblue $name", "${Pocketblue.REGISTRY}/xiaomi-nabu-$desktop:${Pocketblue.RELEASE}",
            listOf(chip, "Signed", "Not tuned"), signed = true, arches = setOf(Arch.AARCH64), fits = fits,
            madeFor = "Xiaomi Pad 5",
        )

    private fun tunaOs(flavor: String, desktop: String, name: String, chip: String, arches: Set<String>) = KnownImage(
        "tunaos-$flavor-$desktop", "TunaOS $name", "${TunaOs.REGISTRY}/$flavor:$desktop",
        listOf(chip, "Unsigned", "Not tuned"), signed = false, arches = arches, fits = large,
    )

    /** Every image Selkie lists by name. */
    val listed: List<KnownImage> get() = known + featured

    /**
     * The featured distros for this device: the ones that run on [arch] (all of them when it's unknown), those
     * that fit [device] first.
     */
    fun featuredFor(device: DeviceClass, arch: String?, images: List<KnownImage> = featured): List<KnownImage> {
        val runs = images.filter { arch == null || arch in it.arches }
        return runs.filter { device in it.fits } + runs.filter { device !in it.fits }
    }

    /**
     * The picker's order: variants that fit this device, then ones for any device, then the other ready ones,
     * then the ones still to come.
     */
    fun orderedFor(device: DeviceClass, variants: List<TunedVariant> = tuned): List<TunedVariant> {
        val fit = variants.filter { device in it.fits }
        val rest = variants - fit.toSet()
        val any = rest.filter { it.anyDevice }
        val otherReady = rest.filter { it.ready && !it.anyDevice }
        val notReady = rest.filter { !it.ready && !it.anyDevice }
        return fit + any + otherReady + notReady
    }

    /**
     * The first ready, signed variant in [orderedFor] order (Harbor on a tablet, Monk on a phone), else
     * Bluefin LTS. An unsigned variant can be chosen but is never preselected, since the preselection note
     * promises a signature check.
     */
    fun defaultSelection(device: DeviceClass, variants: List<TunedVariant> = tuned): ImageSelection =
        orderedFor(device, variants).firstOrNull { it.ready && it.signed }?.let { ImageSelection.Tuned(it.name) }
            ?: ImageSelection.Known(known.first { it.signed }.id)

    /** The picker's groups: what Selkie recommends here, what else can be chosen, and what can't be yet. */
    data class Groups(val recommended: TunedVariant?, val also: List<TunedVariant>, val notReady: List<TunedVariant>)

    fun groups(device: DeviceClass, variants: List<TunedVariant> = tuned): Groups {
        val ordered = orderedFor(device, variants)
        val rec = ordered.firstOrNull { it.ready && it.signed }
        return Groups(rec, ordered.filter { it.ready && it != rec }, ordered.filter { !it.ready })
    }

    /** Why the recommended image is the one offered first, with the fitting one that isn't ready named. */
    fun recommendation(device: DeviceClass, variants: List<TunedVariant> = tuned): String {
        val check = "Every image's signature is checked before anything is downloaded."
        val rec = groups(device, variants).recommended
        val first = orderedFor(device, variants).firstOrNull { device in it.fits }
        if (rec == null) return "Bluefin LTS is offered first: it is signed and has a GNOME desktop. The images built " +
            "for Selkie aren't ${if (variants.any { it.ready }) "signed" else "published"} yet. " + check
        if (device in rec.fits || first == null) return "${rec.name} " +
            (if (device in rec.fits) "is built for this kind of device and starts on it. " else "works on any device. ") + check
        return "${first.name}, the image built for this kind of device, " +
            (if (first.ref == null) "isn't published yet" else "doesn't start in Selkie yet") +
            ", so ${rec.name} is offered first. " + check
    }

    /** What the picker's closed "More images" holds: what can be chosen first, short enough for a narrow screen. */
    fun moreLine(featured: Boolean, notReady: Int): String = listOfNotNull(
        if (featured) "Featured distros" else null, "other bootc images", "any address",
        if (notReady > 0) "$notReady not ready yet" else null,
    ).joinToString(" · ").replaceFirstChar(Char::uppercase)

    /** `Hooded, Harp, Ribbon and 4 more`. */
    fun shortNames(names: List<String>): String = when {
        names.size <= 1 -> names.joinToString()
        names.size <= 4 -> names.dropLast(1).joinToString() + " and " + names.last()
        else -> names.take(3).joinToString() + " and ${names.size - 3} more"
    }

    /** Finds the catalog entry for the current alias or a previously offered release tag. */
    fun tunedForRef(ref: String, variants: List<TunedVariant> = tuned): TunedVariant? =
        variants.firstOrNull { it.availableRef(ref) != null }

    /** The selection that matches an image already in use, or a custom address. */
    fun selectionFor(ref: String?, device: DeviceClass, variants: List<TunedVariant> = tuned): ImageSelection {
        if (ref.isNullOrBlank()) return defaultSelection(device, variants)
        tunedForRef(ref, variants)?.let { return ImageSelection.Tuned(it.name, ref) }
        listed.firstOrNull { it.ref == ref }?.let { return ImageSelection.Known(it.id) }
        return ImageSelection.Custom
    }

    /**
     * The empty state's suggestion. It names an image made for Selkie only once one is published; until then it
     * leads with the signed image the picker preselects.
     */
    fun emptyStateLead(variants: List<TunedVariant> = tuned): String =
        if (variants.any { it.ready }) "Start with an image made for Selkie, or use any other."
        else "Start with ${known.first { it.signed }.title}, a signed GNOME desktop, or use any other image."

    fun columns(device: DeviceClass): Int = when (device) {
        DeviceClass.Phone, DeviceClass.Watch, DeviceClass.Car -> 1
        DeviceClass.Foldable, DeviceClass.Tablet, DeviceClass.Xr -> 2
        DeviceClass.Desktop, DeviceClass.Tv -> 3
    }

    /** What a selection installs. */
    data class Resolved(val title: String, val ref: String, val signed: Boolean)

    fun resolve(selection: ImageSelection, customRef: String, variants: List<TunedVariant> = tuned): Resolved? = when (selection) {
        is ImageSelection.Tuned -> variants.firstOrNull { it.name == selection.name }?.let { variant ->
            variant.availableRef(selection.ref)?.let { Resolved(variant.name, it, variant.signed) }
        }
        is ImageSelection.Known -> listed.firstOrNull { it.id == selection.id }
            ?.let { Resolved(it.title, it.ref, it.signed) }
        ImageSelection.Custom -> customRef.trim().takeIf { isPlausibleRef(it) }
            ?.let { Resolved(it.substringAfterLast('/').ifEmpty { it }, it, signed = true) }
    }

    /** A loose check: something like registry/name[:tag] or @digest, with no spaces. droidc does the real one. */
    fun isPlausibleRef(ref: String): Boolean =
        ref.isNotEmpty() && ref.none { it.isWhitespace() } && '/' in ref && !ref.startsWith("/") && !ref.endsWith("/")
}
