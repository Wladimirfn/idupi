package com.idupi.app.ui.screens

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.idupi.app.data.finance.FinanceApp
import com.idupi.app.data.finance.FinanceAppRegistry
import com.idupi.app.data.inbox.AndroidInstalledApps
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.FinanceSettingsViewModel

/**
 * Ajustes > Finanzas (finance ledger S6).
 *
 * The master switch is OFF by default: a ledger reveals salary and where the
 * owner shops. The app list shows the finance apps installed on this phone, and
 * each one can be switched off without turning the whole feature off.
 */
@Composable
fun FinanceSettingsSection(viewModel: FinanceSettingsViewModel) {
    val settings by viewModel.financeSettings.collectAsState()
    val context = LocalContext.current
    var installed by remember { mutableStateOf(FinanceAppRegistry.apps.filter { it.isInstalled(context) }) }

    // The launcher inventory sees vendor variants the exact package list does
    // not name (e.g. a bank's edition-specific id): resolve each installed
    // package through the registry prefixes so its toggle appears too.
    LaunchedEffect(Unit) {
        val fromLauncher = runCatching { AndroidInstalledApps.load().all }
            .getOrDefault(emptyList())
            .mapNotNull { app -> FinanceAppRegistry.appFor(app.packageName) }
        installed = (installed + fromLauncher).distinctBy { it.id }.sortedBy { it.label }
    }

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = SlateCard),
            shape = AppShapes.card,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AppSpacing.cardPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Text(
                        text = "Finanzas desde notificaciones",
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Lee los avisos de bancos y billeteras para armar tu registro " +
                            "mensual. Todo queda en tu teléfono.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = viewModel::setEnabled,
                    colors = SwitchDefaults.colors(checkedThumbColor = PrimaryIndigo),
                )
            }
        }

        Text(
            text = "Apps de finanzas",
            style = AppTypography.titleSmall,
            color = TextSecondary,
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = SlateCard),
            shape = AppShapes.card,
        ) {
            if (installed.isEmpty()) {
                Text(
                    text = "No se detectaron apps de finanzas instaladas.",
                    modifier = Modifier.padding(AppSpacing.cardPadding),
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            } else {
                installed.forEachIndexed { index, app ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = SlateBorder.copy(alpha = 0.6f),
                            modifier = Modifier.padding(horizontal = AppSpacing.cardPadding),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppSpacing.cardPadding, vertical = AppSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.md),
                    ) {
                        Text(
                            text = app.label,
                            modifier = Modifier.weight(1f),
                            style = AppTypography.bodyLarge,
                            color = TextPrimary,
                        )
                        Switch(
                            checked = app.id !in settings.disabledApps,
                            onCheckedChange = { enabled -> viewModel.setAppEnabled(app.id, enabled) },
                            colors = SwitchDefaults.colors(checkedThumbColor = PrimaryIndigo),
                        )
                    }
                }
            }
        }

        Text(
            text = "Los montos, comercios y tarjetas nunca se envían a la PC ni se escriben " +
                "en los registros.",
            style = AppTypography.labelSmall,
            color = TextSecondary,
        )
    }
}

/**
 * Installed-and-visible check. Every registry package is declared under
 * `<queries>` in the manifest, so Android 11+ does not hide it.
 */
private fun FinanceApp.isInstalled(context: Context): Boolean =
    packageNames.any { packageName ->
        try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

/** Collapsed summary for the Ajustes hub row. */
internal fun financeSummary(enabled: Boolean): String =
    if (enabled) "Activado" else "Desactivado"
