package com.idupi.app.ui.screens.settings

import com.idupi.app.data.edition.EditionFeatures

/**
 * Screens inside Ajustes (settings redesign T1).
 *
 * The app-level navigation keeps one SETTINGS destination; this small route
 * model decides which settings surface is visible. Every route except [Hub]
 * has a parent, so system back and the top-bar arrow walk the same table.
 */
enum class SettingsRoute {
    Hub,
    PcServer,
    Appearance,
    Agent,
    Alerts,
    FollowedApps,
    SilencedChats,
    AlertAnalyst,
    CaptureStatus,
    PhoneAssistant,
    PhoneShell,
    Calendar,
    Health,
    Finance,
    Accounts,
    XiaomiAccount,
    Actions;

    companion object {
        /**
         * Restores a route saved by name. An unknown name, or a screen this
         * edition does not have, falls back to [Hub].
         */
        fun fromName(
            name: String?,
            offered: (SettingsRoute) -> Boolean = ::offeredByEdition,
        ): SettingsRoute = entries.firstOrNull { it.name == name && offered(it) } ?: Hub
    }
}

private fun offeredByEdition(route: SettingsRoute): Boolean = when (route) {
    SettingsRoute.PhoneAssistant -> EditionFeatures.phoneControl
    SettingsRoute.PhoneShell -> EditionFeatures.phoneShell
    else -> true
}

/**
 * Parent of [route], or null on the hub. Back from the hub is not consumed
 * here: it keeps the app-level behaviour (leave Ajustes).
 */
fun parent(route: SettingsRoute): SettingsRoute? = when (route) {
    SettingsRoute.Hub -> null
    SettingsRoute.PcServer -> SettingsRoute.Hub
    SettingsRoute.Appearance -> SettingsRoute.Hub
    SettingsRoute.Agent -> SettingsRoute.Hub
    SettingsRoute.Alerts -> SettingsRoute.Hub
    SettingsRoute.FollowedApps -> SettingsRoute.Alerts
    SettingsRoute.SilencedChats -> SettingsRoute.Alerts
    SettingsRoute.AlertAnalyst -> SettingsRoute.Alerts
    SettingsRoute.CaptureStatus -> SettingsRoute.Alerts
    SettingsRoute.PhoneAssistant -> SettingsRoute.Hub
    SettingsRoute.PhoneShell -> SettingsRoute.Hub
    SettingsRoute.Calendar -> SettingsRoute.Hub
    SettingsRoute.Health -> SettingsRoute.Hub
    SettingsRoute.Finance -> SettingsRoute.Hub
    SettingsRoute.Accounts -> SettingsRoute.Hub
    SettingsRoute.XiaomiAccount -> SettingsRoute.Accounts
    SettingsRoute.Actions -> SettingsRoute.Hub
}

/** Route the back arrow and system back return to; null on the hub. */
fun back(route: SettingsRoute): SettingsRoute? = parent(route)
