package io.github.keplersj.selkie

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import io.github.keplersj.selkie.link.GuestVerify

/**
 * Android's fingerprint, face or screen lock prompt for a Linux program's request (GuestVerify), with
 * no window of its own. Anything but a success is a no: cancelling, an error, leaving, or a phone
 * with no screen lock.
 */
class VerifyActivity : Activity() {
    private var id: String? = null
    private val cancel = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(GuestVerify.EXTRA_ID)
        val container = intent.getStringExtra(GuestVerify.EXTRA_CONTAINER)
        this.id = id
        if (id == null || container == null || savedInstanceState != null ||
            getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) {
            done(false); return
        }
        val builder = BiometricPrompt.Builder(this).setTitle(GuestVerify.TITLE).setSubtitle(intent.getStringExtra(GuestVerify.EXTRA_REASON) ?: GuestVerify.subtitle(container))
        if (Build.VERSION.SDK_INT >= 30)
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") builder.setDeviceCredentialAllowed(true)
        try {
            builder.build().authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = done(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = done(false)
            })
        } catch (e: Exception) {
            android.util.Log.w("SelkieVerify", "could not ask for the screen lock", e)
            done(false)
        }
    }

    private fun done(ok: Boolean) {
        id?.let { GuestVerify.finish(it, ok) }
        id = null
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        runCatching { cancel.cancel() }
        // Gone without an answer (swiped away, or Android closed it): a no.
        id?.let { GuestVerify.finish(it, false) }
        super.onDestroy()
    }
}
