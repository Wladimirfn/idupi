package com.idupi.app.data.finance

/**
 * The banks and wallets whose notifications can feed the ledger (finance
 * ledger T1).
 *
 * Android 11+ hides packages the app does not declare, so every package listed
 * here is also declared under `<queries>` in the manifest; that is what lets
 * Ajustes tell which finance apps are actually installed without
 * QUERY_ALL_PACKAGES.
 *
 * [packagePrefixes] tolerate bank apps that publish country/edition variants
 * under the same vendor namespace. Matching is still an allowlist: an unknown
 * package never produces a transaction.
 */
data class FinanceApp(
    val id: String,
    val label: String,
    val packageNames: List<String>,
    val packagePrefixes: List<String> = emptyList(),
) {
    /** True when [packageName] belongs to this app. */
    fun matches(packageName: String): Boolean =
        packageName in packageNames || packagePrefixes.any { packageName.startsWith(it) }
}

object FinanceAppRegistry {

    val apps: List<FinanceApp> = listOf(
        FinanceApp(
            id = "banco_falabella",
            label = "Banco Falabella",
            packageNames = listOf("cl.bancofalabella.mobile", "cl.bancofalabella.mobile.priv"),
            packagePrefixes = listOf("cl.bancofalabella."),
        ),
        FinanceApp(
            id = "bancoestado",
            label = "BancoEstado",
            packageNames = listOf("cl.bancoestado.android", "cl.bancoestado.app"),
            packagePrefixes = listOf("cl.bancoestado."),
        ),
        FinanceApp(
            id = "banco_chile",
            label = "Banco de Chile",
            packageNames = listOf("cl.bancochile.mi.bancochile", "cl.bancochile.mobile"),
            packagePrefixes = listOf("cl.bancochile."),
        ),
        FinanceApp(
            id = "santander",
            label = "Santander",
            packageNames = listOf("cl.santander.santanderchile", "cl.santander.mobile"),
            packagePrefixes = listOf("cl.santander."),
        ),
        FinanceApp(
            id = "bci",
            label = "BCI",
            packageNames = listOf("cl.bci.bci", "cl.bci.mobile", "com.bci.personas"),
            packagePrefixes = listOf("cl.bci.", "com.bci."),
        ),
        FinanceApp(
            id = "scotiabank",
            label = "Scotiabank",
            packageNames = listOf("cl.scotiabank.mobile", "com.scotiabank.chile"),
            packagePrefixes = listOf("cl.scotiabank.", "com.scotiabank."),
        ),
        FinanceApp(
            id = "mercado_pago",
            label = "Mercado Pago",
            packageNames = listOf("com.mercadopago.wallet"),
            packagePrefixes = listOf("com.mercadopago."),
        ),
        FinanceApp(
            id = "tenpo",
            label = "Tenpo",
            packageNames = listOf("com.tenpo.app", "cl.tenpo.app"),
            packagePrefixes = listOf("com.tenpo.", "cl.tenpo."),
        ),
        FinanceApp(
            id = "mach",
            label = "MACH",
            packageNames = listOf("cl.mach.app", "cl.mach.mach", "com.mach.mach"),
            packagePrefixes = listOf("cl.mach.", "com.mach."),
        ),
    )

    /** The app whose allowlist contains [packageName], or null when unknown. */
    fun appFor(packageName: String): FinanceApp? =
        apps.firstOrNull { it.matches(packageName) }

    /** Stable per-app toggles are keyed by [FinanceApp.id]. */
    fun appById(id: String): FinanceApp? = apps.firstOrNull { it.id == id }

    /** Every package the manifest must declare for installed-app detection. */
    fun declaredPackages(): List<String> = apps.flatMap { it.packageNames }.distinct()
}
