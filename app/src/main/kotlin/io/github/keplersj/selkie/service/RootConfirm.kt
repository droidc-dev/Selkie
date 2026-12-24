package io.github.keplersj.selkie.service

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * Asking for the fingerprint, face or screen lock before a root request is allowed (canvas:
 * Perm-Quiet, "Fingerprint and face"). Off until turned on in Settings, and only where the phone
 * has a screen lock. Refusing a request never asks.
 */
object RootConfirm {
    const val KEY = "root.confirm"

    fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, false)
    fun set(prefs: SharedPreferences, on: Boolean) = prefs.edit().putBoolean(KEY, on).apply()

    /** Whether the phone has a screen lock to ask for. */
    fun available(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Whether [choice] has to be confirmed first. */
    fun needed(choice: RootChoice, enabled: Boolean, secure: Boolean): Boolean =
        choice != RootChoice.Deny && enabled && secure

    fun subtitle(container: String, choice: RootChoice): String = when (choice) {
        RootChoice.WhileRunning -> "Every root command in $container, until it stops"
        else -> "One command in $container"
    }

    /** Shows Android's own prompt; [onOk] runs only after the person proved it is them. */
    fun confirm(activity: Activity, container: String, choice: RootChoice, onOk: () -> Unit) {
        val builder = BiometricPrompt.Builder(activity).setTitle("Allow root").setSubtitle(subtitle(container, choice))
        if (Build.VERSION.SDK_INT >= 30)
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") builder.setDeviceCredentialAllowed(true)
        try {
            builder.build().authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) { onOk() }
            })
        } catch (e: Exception) {
            // No prompt could be shown: the request stays unanswered rather than allowed.
            android.util.Log.w("SelkieRoot", "could not ask for the screen lock", e)
        }
    }
}
