package com.idupi.app.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.ui.screens.SettingsSection
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

/**
 * Ajustes > Agente (desk-phone parity P3). Reads the server body and writes
 * through the sync layer, so the choice also applies to the desk. Options come
 * from the same body: an agent whose turn runner does not exist yet stays
 * visible but disabled, and an unavailable terminal agent cannot be selected.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentSettingsSection(
    settings: AppSettings,
    offline: Boolean,
    error: String?,
    onAgentSelect: (String) -> Unit,
    onProviderSelect: (String) -> Unit,
    onModelSelect: (String) -> Unit,
    onEffortSelect: (String) -> Unit,
    onTerminalSelect: (String) -> Unit,
) {
    val options = settings.options
    val turnAgents = options.agents
    val providers = options.providers[settings.agent.agent].orEmpty()
    val models = options.models[settings.agent.agent].orEmpty()

    SettingsSection {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = SlateCard),
            border = BorderStroke(1.dp, SlateBorder),
            shape = AppShapes.card,
        ) {
            Column(
                modifier = Modifier.padding(AppSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
            ) {
                Text("Agente de los turnos", style = AppTypography.bodySmall, color = TextSecondary)
                Text(
                    "Se comparte con el PC: el cambio vale en los dos lados.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )

                if (turnAgents.isEmpty()) {
                    Text(
                        "Conecta con el PC para ver las opciones.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                } else {
                    ChoiceChips(
                        options = turnAgents.map {
                            Choice(
                                id = it.id,
                                label = it.label,
                                enabled = it.turnSupported,
                            )
                        },
                        selected = settings.agent.agent,
                        onSelect = onAgentSelect,
                    )
                }

                SectionLabel("Proveedor")
                ChoiceChips(
                    options = providers.map { Choice(it, it) },
                    selected = settings.agent.provider,
                    onSelect = onProviderSelect,
                )

                SectionLabel("Modelo")
                ChoiceChips(
                    options = models.map { Choice(it, it) },
                    selected = settings.agent.model,
                    onSelect = onModelSelect,
                )

                SectionLabel("Esfuerzo")
                ChoiceChips(
                    options = options.efforts.map { Choice(it, effortLabel(it)) },
                    selected = settings.agent.effort,
                    onSelect = onEffortSelect,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(SlateBorder),
                )

                SectionLabel("Terminal de los proyectos")
                ChoiceChips(
                    options = options.terminalAgents.map {
                        Choice(it.id, it.label, enabled = it.available)
                    },
                    selected = settings.agent.terminalAgentId,
                    onSelect = onTerminalSelect,
                )
                Text(
                    "Los proyectos usan este agente salvo que elijas otro al abrirlos.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
                if (turnAgents.any { !it.turnSupported }) {
                    Text(
                        "Los agentes desactivados solo se pueden usar como terminal.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
                if (offline) {
                    Text(
                        "Sin conexión: guardo el cambio y lo envío cuando vuelva el PC.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
                if (error != null) {
                    Text(error, style = AppTypography.labelSmall, color = StatusError)
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = AppTypography.bodySmall, color = TextSecondary)
}

private data class Choice(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceChips(
    options: List<Choice>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    if (options.isEmpty()) {
        Text("Sin opciones", style = AppTypography.labelSmall, color = TextSecondary)
        return
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
    ) {
        options.forEach { option ->
            val isSelected = option.id == selected
            FilterChip(
                selected = isSelected,
                enabled = option.enabled,
                onClick = { if (option.enabled) onSelect(option.id) },
                shape = AppShapes.chip,
                label = {
                    Text(
                        text = option.label,
                        style = AppTypography.labelSmall,
                        color = if (option.enabled) TextPrimary else TextSecondary,
                        maxLines = 1,
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = PrimaryIndigo.copy(alpha = 0.18f),
                    selectedLabelColor = PrimaryIndigo,
                    labelColor = TextSecondary,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = option.enabled,
                    selected = isSelected,
                    borderColor = SlateBorder,
                    selectedBorderColor = PrimaryIndigo.copy(alpha = 0.55f),
                ),
            )
        }
    }
}

/** Neutral Spanish labels for the effort values the server sends. */
internal fun effortLabel(effort: String): String = when (effort) {
    "low" -> "Bajo"
    "medium" -> "Medio"
    "high" -> "Alto"
    "max" -> "Máximo"
    else -> effort
}
