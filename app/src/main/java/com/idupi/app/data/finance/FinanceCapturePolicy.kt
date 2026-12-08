package com.idupi.app.data.finance

import com.idupi.app.domain.model.FinanceSettings

/**
 * Whether one captured notification may enter the ledger (finance ledger S2).
 *
 * The master switch is OFF by default because a ledger reveals salaries and
 * where the owner shops. A per-app switch lets the owner keep, say, the bank
 * but silence a wallet.
 */
object FinanceCapturePolicy {

    fun shouldCapture(settings: FinanceSettings, packageName: String): Boolean {
        if (!settings.enabled) return false
        val app = FinanceAppRegistry.appFor(packageName) ?: return false
        return app.id !in settings.disabledApps
    }
}
