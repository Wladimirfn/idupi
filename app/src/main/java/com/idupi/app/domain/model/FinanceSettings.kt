package com.idupi.app.domain.model

/**
 * Owner choices for the finance ledger (finance ledger S6).
 *
 * [enabled] is OFF by default: reading bank notifications reveals salary and
 * spending, so the owner opts in under Ajustes > Finanzas. [disabledApps] holds
 * [com.idupi.app.data.finance.FinanceApp.id] values the owner switched off
 * individually; a missing value means "all allowlisted apps while the master
 * switch is on".
 */
data class FinanceSettings(
    val enabled: Boolean = false,
    val disabledApps: Set<String> = emptySet(),
)
