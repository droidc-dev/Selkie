package dev.droidc.portal

import android.Manifest
import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PortalsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private val lines = mutableListOf<String>()
    private var mayLocate = false
    private lateinit var portals: Portals

    @Before fun setUp() {
        PortalAsks.reset()
        portals = Portals(app, tmp.newFolder("run"), host = object : Portals.Host {
            override val log: File get() = File(tmp.root, "log")
            override val location get() = mayLocate
            override fun send(line: String) { lines += line }
        })
        portals.start()
    }

    @After fun tearDown() { portals.stop(); ShadowLooper.idleMainLooper() }

    private fun started(): Intent? { ShadowLooper.idleMainLooper(); return shadowOf(app).nextStartedActivity }

    private fun answerLine(what: String) = """{"kind":"access-result","id":"1",$what}"""

    @Test fun what_is_not_a_portals_is_left_to_the_host() {
        assertFalse(portals.onLine("""{"kind":"battery"}"""))
        assertFalse(portals.onLine("not json"))
        assertFalse(portals.onLine("[]"))
        // A portal's, but nothing to open.
        assertTrue(portals.onLine("""{"kind":"open-uri","uri":"file:///etc/passwd"}"""))
        assertNull(started())
    }

    @Test fun what_the_host_has_not_got_is_an_error_at_once() {
        portals.onLine("""{"kind":"access","id":"1","what":"camera"}""")
        portals.onLine("""{"kind":"access","id":"1","what":"location"}""")
        portals.onLine("""{"kind":"access","id":"1","what":"other"}""")
        assertEquals(listOf("no camera here", "no location here", "not something there is a question for")
            .map { answerLine("\"error\":\"$it\"") }, lines)
        portals.onLine("""{"kind":"screen-share","on":true}""")
        assertNull(started())
    }

    @Test fun androids_permission_is_the_answer_for_the_location() {
        mayLocate = true
        portals.onLine("""{"kind":"access","id":"1","what":"location"}""")
        val ask = Robolectric.buildActivity(AskActivity::class.java, started()!!).setup().get()
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", started()?.action)
        ask.onRequestPermissionsResult(0, emptyArray(), intArrayOf(0))
        assertEquals(listOf(answerLine("\"allowed\":true")), lines)
        assertTrue(ask.isFinishing)
        // Android remembers it, and nobody is asked again.
        lines.clear()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        portals.onLine("""{"kind":"access","id":"1","what":"location"}""")
        assertEquals(listOf(answerLine("\"allowed\":true")), lines)
        assertNull(started())
    }

    @Test fun a_no_holds_until_the_app_stops() {
        portals.onLine("""{"kind":"access","id":"1","what":"wallpaper"}""")
        Robolectric.buildActivity(AskActivity::class.java, started()!!).setup()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()
        // The guest only hears that nobody answered, so the portal doesn't keep the no for good.
        assertEquals(listOf(answerLine("\"cancelled\":true")), lines)
        portals.onLine("""{"kind":"access","id":"1","what":"wallpaper"}""")
        assertEquals(2, lines.size)
        assertNull(started())
        portals.stop()
        assertFalse(PortalAsks.isRefused(app.packageName, PortalAsks.What.Wallpaper))
    }

    @Test fun the_app_chosen_goes_back_by_its_id() {
        portals.onLine("""{"kind":"choose-app","id":"1","apps":[{"id":"a","name":"A"},{"id":"b","name":"B"}],"opens":"notes.txt"}""")
        Robolectric.buildActivity(AskActivity::class.java, started()!!).setup()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Open notes.txt with", shadowOf(dialog).title)
        shadowOf(dialog).clickOnItem(1)
        assertEquals(listOf("""{"kind":"choose-app-result","id":"1","app":"b"}"""), lines)
    }
}
