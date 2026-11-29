package io.github.keplersj.selkie.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings

/**
 * Android's "All files access" for Selkie (MANAGE_EXTERNAL_STORAGE, Android 11 and later), which a
 * container needs to read and write shared storage the way Termux does. Android 10 has the older storage
 * permissions instead, with legacy storage on.
 */
object StorageAccess {
    /** The permissions Android 10 asks for at run time; Android 11 and later use the settings page instead. */
    val LEGACY_PERMISSIONS = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    /** Whether the settings page grants it (Android 11+), rather than a run-time prompt (Android 10). */
    val usesSettingsPage: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun granted(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else LEGACY_PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Android's page for Selkie's All files access, or the list of apps where this device has no page for one app. */
    fun settingsIntents(ctx: Context): List<Intent> = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) emptyList() else listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
    )

    /** Opens [settingsIntents]' first page this device has; false when it has none. */
    fun openSettings(ctx: Context): Boolean = settingsIntents(ctx).any { i ->
        runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    /** The volumes Android has mounted now. Android 10 gives apps the path of internal storage only. */
    fun volumes(ctx: Context): List<AndroidVolume> {
        val sm = ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        return sm.storageVolumes.mapNotNull { v ->
            if (v.state != Environment.MEDIA_MOUNTED) return@mapNotNull null
            val dir = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> v.directory
                v.isPrimary -> @Suppress("DEPRECATION") Environment.getExternalStorageDirectory()
                else -> null
            } ?: return@mapNotNull null
            AndroidVolume(dir.path, v.getDescription(ctx).orEmpty(), v.isPrimary, v.isRemovable, v.uuid)
        }
    }
}
