package io.github.keplersj.selkie.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ShortcutUpgradeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) AppShortcuts.migrateBranding(context)
    }
}
