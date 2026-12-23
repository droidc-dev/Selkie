package io.github.keplersj.selkie

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * What Android's app info opens for "Manage space" in place of "Clear storage", which would delete
 * every container at once. It has no screen of its own: it opens Selkie on its Storage screen.
 */
class ManageSpaceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_STORAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
