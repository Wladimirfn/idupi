package com.idupi.app.data.vehicle

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log

/**
 * Controls the optional IDUCar Home / Car-Dock `<activity-alias>`.
 *
 * Disabled by default in the manifest so normal phones (like the owner's S24
 * Ultra) are never prompted with a Home launcher chooser. On an AI Box,
 * Android head unit, or car tablet, enabling this alias registers IDUCar as a
 * selectable Home launcher without touching factory car apps.
 */
object IduCarLauncherManager {

    private const val TAG = "IduCarLauncher"
    const val LAUNCHER_ALIAS_CLASS = "com.idupi.app.ui.iducar.IduCarLauncherAlias"

    private fun aliasComponent(context: Context): ComponentName =
        ComponentName(context.packageName, LAUNCHER_ALIAS_CLASS)

    /** Returns true when the optional Home/Car-Dock launcher alias is currently enabled. */
    fun isLauncherEnabled(context: Context): Boolean = runCatching {
        val state = context.packageManager.getComponentEnabledSetting(aliasComponent(context))
        state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    /** Enables or disables the Home/Car-Dock launcher alias safely without killing the app. */
    fun setLauncherEnabled(context: Context, enabled: Boolean): Boolean = runCatching {
        val nextState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        context.packageManager.setComponentEnabledSetting(
            aliasComponent(context),
            nextState,
            PackageManager.DONT_KILL_APP,
        )
        Log.i(TAG, "IDUCar launcher alias enabled=$enabled")
        true
    }.onFailure { error ->
        Log.w(TAG, "failed to toggle launcher alias: ${error.javaClass.simpleName}")
    }.getOrDefault(false)

    /** Opens Android's Default Home App picker so the owner can choose IDUCar or return to OEM. */
    fun openHomeLauncherSettings(context: Context): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_HOME_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching { context.startActivity(intent); true }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }

    /** Opens standard Android / head-unit Settings directly from inside IDUCar Launcher. */
    fun openAndroidSettings(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
}
