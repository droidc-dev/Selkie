package io.github.keplersj.selkie.link

import android.app.KeyguardManager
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
class LockStateTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val keyguard get() = shadowOf(ctx.getSystemService(KeyguardManager::class.java))
    private val power get() = shadowOf(ctx.getSystemService(PowerManager::class.java))

    @Test fun theLineCarriesLockAndScreen() {
        assertEquals("""{"kind":"lock-state","locked":true,"screen_on":false}""", LockState(true, false).toLine())
    }

    @Test fun theWatcherFollowsTheScreenAndUnlocking() {
        val sent = mutableListOf<String>()
        keyguard.setIsKeyguardLocked(false)
        power.setIsInteractive(true)
        val w = LockStateWatcher(ctx) { sent += it }
        w.start()
        assertEquals(LockState(false, true).toLine(), w.current)

        // The screen goes off and Android locks.
        power.setIsInteractive(false)
        keyguard.setIsKeyguardLocked(true)
        ctx.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        // On again, still at the lock screen; then unlocked.
        power.setIsInteractive(true)
        ctx.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()
        keyguard.setIsKeyguardLocked(false)
        repeat(2) { ctx.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT)) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf(LockState(true, false), LockState(true, true), LockState(false, true)).map { it.toLine() },
            sent,
        )

        w.stop()
        assertNull(w.current)
    }
}
