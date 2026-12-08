package com.idupi.app.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idupi.app.data.settings.AgentCatalogReadState
import com.idupi.app.domain.model.AppCatalogModel
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.ProviderModels
import com.idupi.app.domain.model.agentPickerCatalog
import com.idupi.app.domain.model.bindingFor
import com.idupi.app.domain.model.filterCatalogModels
import com.idupi.app.domain.model.groupedProviderModels
import com.idupi.app.domain.model.selectedTerminalSupportsPhoneTurns
import com.idupi.app.domain.model.terminalAgentLabelOr
import com.idupi.app.ui.screens.SettingsSection
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

/**
 * Ajustes > Agente: the selected terminal agent owns one catalog binding.
 * One model picker lists its active-key providers' models grouped by provider;
 * the chosen model carries its own provider, so no separate provider step is
 * needed. Changes apply immediately through the shared settings PUT. Old
 * servers use the legacy options, while catalog fetches never touch the
 * independently synchronized theme.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentSettingsSection(
    settings: AppSettings,
    offline: Boolean,
    error: String?,
    catalogReadState: AgentCatalogReadState,
    onModelSelect: (String) -> Unit,
    onEffortSelect: (String) -> Unit,
    onTerminalSelect: (String) -> Unit,
    onCatalogRetry: () -> Unit,
) {
    val options = settings.options
    val selectedAgentId = settings.agent.terminalAgentId
    val binding = settings.agent.bindingFor(selectedAgentId)
    val catalog = settings.agentPickerCatalog(selectedAgentId)
    val groups = groupedProviderModels(catalog)
    val models = groups.flatMap { it.models }
    val selectedModel = catalog.models.firstOrNull { it.id == binding.model }
    val currentModelLabel = selectedModel?.let { it.label.ifBlank { it.id } } ?: binding.model
    val efforts = selectedModel?.efforts.orEmpty()
    val catalogError = !catalogReadState.unsupported &&
        (catalogReadState.errorAgentId == selectedAgentId ||
            catalog.status == "degraded" || catalog.status == "error")
    val loading = models.isEmpty() && !catalogError && !catalogReadState.unsupported &&
        (catalog.status == "loading" || catalogReadState.loading)
    val agentLabel = settings.terminalAgentLabelOr(selectedAgentId)
    var modelSheetOpen by rememberSaveable { mutableStateOf(false) }
    var modelFilter by rememberSaveable { mutableStateOf("") }

    // Recomposition from an SSE frame keeps the sheet and its text. Only an
    // intentional terminal-agent change selects a different model list.
    LaunchedEffect(selectedAgentId) {
        modelSheetOpen = false
        modelFilter = ""
    }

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
                Text("Agente de terminal", style = AppTypography.bodySmall, color = TextSecondary)
                Text(
                    "Se comparte con el PC: el cambio vale en los dos lados.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )

                if (options.terminalAgents.isEmpty()) {
                    Text(
                        "Conecta con el PC para ver las opciones.",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                } else {
                    ChoiceChips(
                        options = options.terminalAgents.map {
                            Choice(it.id, it.label, enabled = it.available)
                        },
                        selected = selectedAgentId,
                        onSelect = onTerminalSelect,
                    )
                }
                Text(
                    "Los proyectos usan este agente salvo que elijas otro al abrirlos.",
                    style = AppTypography.labelSmall,
                    color = TextSecondary,
                )
                if (!settings.selectedTerminalSupportsPhoneTurns()) {
                    Text(
                        "El chat usa Claude; $agentLabel trabaja en su terminal.",
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(SlateBorder),
                )

                Text("Modelo", style = AppTypography.bodySmall, color = TextPrimary)
                when {
                    loading -> CatalogSkeleton()
                    else -> {
                        if (catalogError) {
                            Text(
                                "No pude leer los modelos de $agentLabel, muestro los últimos conocidos",
                                style = AppTypography.labelSmall,
                                color = StatusError,
                            )
                            TextButton(
                                onClick = onCatalogRetry,
                                enabled = !catalogReadState.loading,
                            ) {
                                Text("Reintentar", style = AppTypography.bodySmall, color = PrimaryIndigo)
                            }
                        }

                        if (models.isEmpty()) {
                            Text(
                                text = binding.model.ifBlank { "No hay modelos disponibles" },
                                style = AppTypography.labelSmall,
                                color = TextSecondary,
                            )
                        } else {
                            OutlinedButton(
                                onClick = { modelSheetOpen = true },
                                modifier = Modifier.fillMaxWidth(),
                                shape = AppShapes.button,
                                border = BorderStroke(1.dp, SlateBorder),
                            ) {
                                Text(
                                    text = currentModelLabel.ifBlank { "Elige un modelo" },
                                    style = AppTypography.bodySmall,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text("Cambiar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                            }
                        }

                        if (efforts.isEmpty()) {
                            Text(
                                "Este modelo no usa niveles de esfuerzo",
                                style = AppTypography.labelSmall,
                                color = TextSecondary,
                            )
                        } else {
                            SectionLabel("Esfuerzo")
                            ChoiceChips(
                                options = efforts.map { Choice(it, effortLabel(it)) },
                                selected = binding.effort,
                                onSelect = onEffortSelect,
                            )
                        }
                    }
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

    if (modelSheetOpen && models.isNotEmpty()) {
        ModelPickerSheet(
            groups = groups,
            selectedModelId = binding.model,
            query = modelFilter,
            onQueryChange = { modelFilter = it },
            onSelect = {
                modelSheetOpen = false
                onModelSelect(it)
            },
            onDismiss = { modelSheetOpen = false },
        )
    }
}

@Composable
private fun CatalogSkeleton() {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        repeat(3) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (it == 1) 44.dp else 32.dp)
                    .background(SlateBorder.copy(alpha = 0.65f), AppShapes.small),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerSheet(
    groups: List<ProviderModels>,
    selectedModelId: String,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SlateCard,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text("Elige un modelo", style = AppTypography.bodyLarge, color = TextPrimary)
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Buscar modelo", style = AppTypography.bodySmall) },
                placeholder = { Text("Nombre, id o proveedor", style = AppTypography.bodySmall) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = PrimaryIndigo,
                    unfocusedBorderColor = SlateBorder,
                    focusedContainerColor = SlateBg,
                    unfocusedContainerColor = SlateBg,
                    focusedLabelColor = PrimaryIndigo,
                    unfocusedLabelColor = TextSecondary,
                ),
            )
            val filteredGroups = groups
                .map { group -> group to filterCatalogModels(group.models, query) }
                .filter { (_, models) -> models.isNotEmpty() }
            if (filteredGroups.isEmpty()) {
                Text(
                    "No hay modelos que coincidan con la búsqueda.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            } else {
                val showHeaders = filteredGroups.size > 1
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                ) {
                    filteredGroups.forEach { (group, models) ->
                        if (showHeaders) {
                            item(key = "provider:${group.provider.id}") {
                                ProviderHeader(group.provider.label.ifBlank { group.provider.id })
                            }
                        }
                        items(models, key = { it.id }) { model ->
                            ModelPickerRow(
                                model = model,
                                selected = model.id == selectedModelId,
                                onClick = { onSelect(model.id) },
                            )
                        }
                    }
                }
            }
            Box(modifier = Modifier.height(AppSpacing.md))
        }
    }
}

@Composable
private fun ProviderHeader(label: String) {
    Text(
        text = label,
        style = AppTypography.labelSmall,
        color = TextSecondary,
        modifier = Modifier.padding(top = AppSpacing.xs),
    )
}

@Composable
private fun ModelPickerRow(
    model: AppCatalogModel,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (selected) PrimaryIndigo else SlateBorder,
                shape = AppShapes.small,
            )
            .clickable(onClick = onClick)
            .padding(AppSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                model.label.ifBlank { model.id },
                style = AppTypography.bodySmall.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                ),
                color = if (selected) PrimaryIndigo else TextPrimary,
            )
            Text(model.id, style = AppTypography.labelSmall, color = TextSecondary)
        }
        if (selected) Text("Elegido", style = AppTypography.labelSmall, color = PrimaryIndigo)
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
