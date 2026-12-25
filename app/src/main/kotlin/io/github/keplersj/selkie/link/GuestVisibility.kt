package io.github.keplersj.selkie.link

/** Visible desktop and terminal panels, which can belong to different containers. */
internal class GuestVisibility(private val onChange: () -> Unit = {}, private val screenOn: () -> Boolean) {
    private val sources = mutableMapOf<Any, String>()

    fun show(source: Any, container: String) {
        synchronized(this) { sources[source] = container }
        onChange()
    }

    fun hide(source: Any) {
        synchronized(this) { sources.remove(source) }
        onChange()
    }

    /** A desktop of [container] has a screen showing it, whether or not the phone's screen is on. */
    @Synchronized
    fun isShown(container: String): Boolean = container in sources.values

    @Synchronized
    fun isVisible(container: String): Boolean = screenOn() && container in sources.values
}
