package io.github.keplersj.selkie.service

import io.github.keplersj.selkie.engine.AppEntry

/**
 * A Linux app open beside the one the main compositor shows (canvas: Tablet-AppWindow): its own
 * compositor on its own Wayland socket, its own process and its own Android window. It shares the
 * container's services with the first app, and the first app's sound.
 */
data class BesideApp(val key: String, val container: String, val app: AppEntry, val state: DesktopState)

object BesideApps {
    /** How many apps may be open beside the first. Each is a compositor and a proot; phones run out of both. */
    const val MAX = 3

    fun key(container: String, appId: String): String = "$container/$appId"

    /**
     * Why [app] can't open beside what is showing, or null if it can. Only beside another app of the
     * same container: the whole desktop draws its own windows, and another container would need its
     * own services chosen as the selected one.
     */
    fun problem(state: ServiceState, app: AppEntry): String? {
        val running = state.desktop is DesktopState.Running || state.desktop is DesktopState.Starting
        val first = state.desktopApp
        return when {
            !running -> "Nothing is open to put ${app.name} beside."
            first == null -> "Close the desktop in ${state.desktopContainer} first. Its apps open inside it."
            state.desktopContainer != state.container ->
                "Close ${first.name} in ${state.desktopContainer} first. Apps open side by side only within one container."
            state.rootMode && !state.rootSession -> "Apps don't open in root mode yet. Turn root mode off for this container to use them."
            state.besideApps.count { it.state !is DesktopState.Stopped && it.state !is DesktopState.Failed } >= MAX ->
                "Close an app first. Selkie shows up to ${MAX + 1} at a time."
            else -> null
        }
    }

    /** The first free `wayland-N` after the main compositor's `wayland-0`. */
    fun socketName(taken: Collection<String>): String =
        generateSequence(1) { it + 1 }.map { "wayland-$it" }.first { it !in taken }
}
