package io.github.keplersj.selkie.link

import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PowerSaveTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val power get() = shadowOf(ctx.getSystemService(PowerManager::class.java))

    @Test fun theLineCarriesTheSaver() {
        assertEquals("""{"kind":"power-save","on":true}""", PowerSave.line(true))
        assertEquals("""{"kind":"power-save","on":false}""", PowerSave.line(false))
    }

    @Test fun theWatcherSendsOnlyChanges() {
        val sent = mutableListOf<String>()
        power.setIsPowerSaveMode(false)
        val w = PowerSaveWatcher(ctx) { sent += it }
        w.start()
        assertEquals(PowerSave.line(false), w.current)

        power.setIsPowerSaveMode(true)
        repeat(2) { ctx.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(PowerSave.line(true)), sent)
        assertEquals(PowerSave.line(true), w.current)

        w.stop()
        assertNull(w.current)
    }
}
