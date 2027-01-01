package io.github.keplersj.selkie.ui

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppIconTest {
    @get:Rule val dir = TemporaryFolder()

    /** A 48 px icon, red but for its blue lower right quarter, drawn at 144 px. */
    private fun assertFills(name: String, size: String) {
        val file = dir.newFile("$name.svg")
        file.writeText(
            """<svg xmlns="http://www.w3.org/2000/svg" $size><rect width="48" height="48" fill="#ff0000"/>""" +
                """<rect x="24" y="24" width="24" height="24" fill="#0000ff"/></svg>""",
        )
        val icon = loadAppIcon(file.path, "svg", 144)!!
        assertEquals(name, Color.RED, icon.getPixel(66, 66))
        assertEquals(name, Color.BLUE, icon.getPixel(78, 78))
        assertEquals(name, Color.BLUE, icon.getPixel(140, 140))
    }

    @Test fun anSvgFillsItsSizeWithOrWithoutAViewBox() {
        assertFills("no viewBox", """width="48" height="48"""")
        assertFills("viewBox", """width="48" height="48" viewBox="0 0 48 48"""")
        assertFills("viewBox alone", """viewBox="0 0 48 48"""")
    }
}
