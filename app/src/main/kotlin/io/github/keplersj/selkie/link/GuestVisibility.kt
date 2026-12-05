package io.github.keplersj.selkie.link

/** Visible desktop and terminal panels, which can belong to different containers. */
internal class GuestVisibility(private val screenOn: () -> Boolean) {
    private val sources = mutableMapOf<Any, String>()

    @Synchronized
    fun show(source: Any, container: String) {
        sources[source] = container
    }

    @Synchronized
    fun hide(source: Any) {
        sources.remove(source)
    }

    @Synchronized
    fun isVisible(container: String): Boolean = screenOn() && container in sources.values
}
