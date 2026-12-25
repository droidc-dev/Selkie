package io.github.keplersj.selkie.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.keplersj.selkie.R

/** Pinniped OS's badges, one per variant, by its name in lower case. */
internal val SEALS: Map<String, Int> = mapOf(
    "monk" to R.drawable.seal_monk, "harbor" to R.drawable.seal_harbor, "ribbon" to R.drawable.seal_ribbon,
    "ringed" to R.drawable.seal_ringed, "hooded" to R.drawable.seal_hooded, "harp" to R.drawable.seal_harp,
    "elephant" to R.drawable.seal_elephant, "leopard" to R.drawable.seal_leopard, "weddell" to R.drawable.seal_weddell,
    "caspian" to R.drawable.seal_caspian, "baikal" to R.drawable.seal_baikal, "bearded" to R.drawable.seal_bearded,
)

/** A container's mark: its image's seal where that is a Pinniped OS variant, else the first letter of its name. */
@Composable
fun ImageMark(name: String, imageRef: String?, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val seal = SEALS[imageTitle(imageRef).lowercase()]
    if (seal != null) Image(painterResource(seal), contentDescription = null, modifier.size(size))
    else ContainerMark(name, modifier, size = size)
}

/** The badge of an image: its seal where it is a Pinniped OS variant, else the first letter of its name. */
@Composable
fun ImageBadge(title: String, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val seal = SEALS[title.lowercase()]
    // Only a picture beside the name it stands for, so TalkBack doesn't read it.
    if (seal != null) Image(painterResource(seal), contentDescription = null, modifier.size(size))
    else ContainerMark(title, modifier, style = MarkStyle.Neutral, size = size)
}
