package io.github.keplersj.selkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Selkie's top-level destinations, in the navigation bar's and rail's order. Ctrl+1 to Ctrl+4 open them. */
enum class Section(val label: String, val icon: ImageVector) {
    Containers("Containers", SelkieIcons.Containers),
    Images("Images", SelkieIcons.Images),
    Activity("Activity", SelkieIcons.Activity),
    Settings("Settings", SelkieIcons.Settings),
}

/** From this width the sections move from the bottom bar to a rail at the side (M3's medium window class). */
val RAIL_WIDTH: Dp = 600.dp

/** The rail sits at the side from [RAIL_WIDTH] up, except open like a book, where the bar keeps the hinge clear. */
internal fun useRail(width: Dp, book: Boolean): Boolean = width >= RAIL_WIDTH && !book

/**
 * A section with its navigation: a bar under [content] on a phone, or a rail beside it from [RAIL_WIDTH] up.
 * The rail carries [onNewContainer] as its button, so the containers list doesn't repeat it. [showNavigation]
 * is false while a phone shows one container on its own screen, which has its own back arrow.
 */
@Composable
fun SectionScaffold(
    section: Section,
    onSection: (Section) -> Unit,
    onNewContainer: () -> Unit,
    modifier: Modifier = Modifier,
    showNavigation: Boolean = true,
    /** At the rail's foot: the headset's Home Space and Full Space switch. */
    railFooter: (@Composable () -> Unit)? = null,
    /** On a headset in Full Space: navigation floats beside the panel ([XrNavigationOrbiter]), not inside it. */
    orbiter: Boolean = false,
    /** What the navigation offers; the car has three. */
    sections: List<Section> = Section.entries,
    /**
     * Told while the section goes edge to edge: its list scrolls under the status bar ([topInsetInside]) and the
     * navigation bar reaches the bottom, so the caller must leave the top and bottom insets to it. With a rail,
     * or a container open, the caller keeps everything inside the system bars as before.
     */
    onEdge: (Boolean) -> Unit = {},
    content: @Composable (rail: Boolean) -> Unit,
) {
    val book = LocalFold.current?.book == true
    BoxWithConstraints(modifier.fillMaxSize()) {
        val rail = useRail(maxWidth, book)
        val edge = showNavigation && !rail && !orbiter && !book
        DisposableEffect(edge) { onEdge(edge); onDispose { onEdge(false) } }
        // [content] keeps one place in the tree whether the bar or rail shows or not. Moving it between
        // branches would start it over, and Home would lose the container it had just opened.
        Row(Modifier.fillMaxSize()) {
            if (showNavigation && orbiter) XrNavigationOrbiter(section, onSection, onNewContainer, railFooter)
            else if (showNavigation && rail) SectionRail(section, onSection, onNewContainer, railFooter, sections)
            Column(Modifier.weight(1f).fillMaxHeight().then(if (edge) Modifier.imePadding() else Modifier)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    content(rail)
                    // Keeps the clock readable over whatever scrolls under it.
                    if (edge) Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)))
                }
                if (showNavigation && !rail && !orbiter) {
                    // Open like a book, the bar keeps to the list's half: nothing is placed across the hinge.
                    val hinge = LocalFold.current?.takeIf { it.book }?.start
                    if (hinge != null && hinge > 0.dp) Box(Modifier.width(hinge)) { SectionBar(section, onSection, sections) }
                    else SectionBar(section, onSection, sections)
                }
            }
        }
    }
}

/** Room for the status bar inside a scrolling list, which then goes under it; nothing where the insets are already kept. */
@Composable
internal fun Modifier.topInsetInside(): Modifier = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))

@Composable
fun SectionBar(section: Section, onSection: (Section) -> Unit, sections: List<Section> = Section.entries) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        for (s in sections) NavigationBarItem(
            selected = s == section,
            onClick = { onSection(s) },
            icon = { Icon(s.icon, contentDescription = null) },
            label = { Text(s.label) },
        )
    }
}

@Composable
fun SectionRail(section: Section, onSection: (Section) -> Unit, onNewContainer: () -> Unit,
                footer: (@Composable () -> Unit)? = null, sections: List<Section> = Section.entries) {
    NavigationRail(
        Modifier.fillMaxHeight().padding(vertical = 12.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        header = {
            FloatingActionButton(onClick = onNewContainer, Modifier.padding(bottom = 24.dp),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp)) {
                Icon(SelkieIcons.Plus, contentDescription = "New container")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (s in sections) NavigationRailItem(
                selected = s == section,
                onClick = { onSection(s) },
                icon = { Icon(s.icon, contentDescription = null) },
                label = { Text(s.label) },
            )
        }
        if (footer != null) {
            Spacer(Modifier.weight(1f))
            footer()
        }
    }
}

/** A section's title and one line under it, as on Images and Activity. */
@Composable
fun SectionHeader(title: String, subtitle: String?, rail: Boolean, modifier: Modifier = Modifier,
                  action: (@Composable () -> Unit)? = null) {
    Row(modifier.padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.semantics { heading() },
                style = if (rail) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall)
            subtitle?.let { MutedText(it) }
        }
        action?.invoke()
    }
}
