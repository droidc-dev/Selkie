package io.github.keplersj.selkie.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestVisibilityTest {
    @Test fun visibleSourcesAreScopedAndRemovedIndependently() {
        var screenOn = true
        val visibility = GuestVisibility { screenOn }
        val desktop = Any()
        val terminal = Any()
        assertFalse(visibility.isVisible("bluefin"))

        visibility.show(desktop, "bluefin")
        visibility.show(terminal, "aurora")
        assertTrue(visibility.isVisible("bluefin"))
        assertTrue(visibility.isVisible("aurora"))
        assertFalse(visibility.isVisible("other"))
        screenOn = false
        assertFalse(visibility.isVisible("bluefin"))
        assertFalse(visibility.isVisible("aurora"))
        screenOn = true
        visibility.hide(desktop)
        assertFalse(visibility.isVisible("bluefin"))
        assertTrue(visibility.isVisible("aurora"))
        visibility.show(terminal, "bluefin")
        assertFalse(visibility.isVisible("aurora"))
        assertTrue(visibility.isVisible("bluefin"))
        visibility.hide(terminal)
        assertFalse(visibility.isVisible("bluefin"))
    }

    @Test fun hidingOnePanelDoesNotHideAnotherForTheSameContainer() {
        val visibility = GuestVisibility { true }
        val first = Any()
        val second = Any()
        visibility.show(first, "bluefin")
        visibility.show(second, "bluefin")
        visibility.hide(first)
        assertTrue(visibility.isVisible("bluefin"))
        visibility.hide(second)
        assertFalse(visibility.isVisible("bluefin"))
    }
}
