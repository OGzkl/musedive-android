// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import gg.neighbor.musedive.core.command.LauncherApp
import gg.neighbor.musedive.core.command.SystemPage

/** Read-only seam for a future AppSearch provider. Discovery never authorizes execution. */
internal fun interface AppFunctionDiscovery {
    data class Function(val packageName: String, val functionId: String)
    suspend fun discover(app: LauncherApp): List<Function>
}

/** Launcher apps (visible through the manifest's `<queries>`, without QUERY_ALL_PACKAGES) and the Home app. */
class AppLauncher(private val context: Context) {
    fun apps(): List<LauncherApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { LauncherApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName to it.label }
    }

    /** Started from the accessibility service, which may open activities from the background. */
    fun launch(app: LauncherApp): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** Tier-0 zero-read direct jump to an allow-listed Settings sub-page. */
    fun openSystemPage(page: SystemPage): Boolean {
        val action = when (page) {
            SystemPage.WIFI -> Settings.ACTION_WIFI_SETTINGS
            SystemPage.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
            SystemPage.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
            SystemPage.STORAGE -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            SystemPage.SOUND -> Settings.ACTION_SOUND_SETTINGS
            SystemPage.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            SystemPage.DATE -> Settings.ACTION_DATE_SETTINGS
            SystemPage.APPS -> Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS
            SystemPage.ACCESSIBILITY -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            SystemPage.BATTERY -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            SystemPage.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
            } else {
                Settings.ACTION_SETTINGS
            }
        }
        val intent = Intent(action)
            .setPackage(page.pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager)?.packageName != page.pkg) return false
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun homePackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pm = context.packageManager
        val default = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        // With no default chosen the resolver itself answers; then every Home app counts.
        val all = pm.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }.toSet()
        return if (default == null || default == "android") all else setOf(default)
    }
}