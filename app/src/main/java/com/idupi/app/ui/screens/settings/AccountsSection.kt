package com.idupi.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.idupi.app.ui.screens.SettingsSection
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

/**
 * Ajustes > Cuentas (T8): one card per account provider. Xiaomi is the only
 * provider today; the rows come from [accountsHubRows] and the actions take the
 * provider kind, so Google or Microsoft is one row and one callback branch when
 * its integration exists.
 */
@Composable
internal fun AccountsSection(
    rows: List<AccountHubRow>,
    onOpenProvider: (AccountProviderKind) -> Unit,
    onConnect: (AccountProviderKind) -> Unit,
    onReimport: (AccountProviderKind) -> Unit,
    onRemove: (AccountProviderKind) -> Unit,
) {
    SettingsSection {
        Text(
            text = "Conecta las cuentas cuyos dispositivos quieres usar en IDUPI. " +
                "Cada cuenta conserva sus llaves cifradas en este teléfono.",
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }

    for (row in rows) {
        SettingsSection {
            SettingsCard(onClick = { onOpenProvider(row.provider) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = row.title,
                        style = AppTypography.bodyLarge,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = row.statusLabel,
                        style = AppTypography.labelSmall,
                        color = if (row.connected) StatusConnected else TextSecondary,
                    )
                }
                Text(
                    text = accountRowDetail(row),
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
                row.lastImportLabel?.let { label ->
                    Text(
                        text = "Última importación: $label",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
                    if (row.connected) {
                        TextButton(onClick = { onReimport(row.provider) }) {
                            Text(
                                text = "Volver a importar",
                                style = AppTypography.labelSmall,
                                color = PrimaryIndigo,
                            )
                        }
                        TextButton(onClick = { onRemove(row.provider) }) {
                            Text(
                                text = "Quitar",
                                style = AppTypography.labelSmall,
                                color = PrimaryIndigo,
                            )
                        }
                    } else {
                        TextButton(onClick = { onConnect(row.provider) }) {
                            Text(
                                text = "Conectar",
                                style = AppTypography.labelSmall,
                                color = PrimaryIndigo,
                            )
                        }
                    }
                }
            }
        }
    }
}
