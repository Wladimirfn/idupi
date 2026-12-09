package com.idupi.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.domain.model.UpdateItem
import com.idupi.app.domain.model.UpdateJob
import com.idupi.app.domain.model.UpdateJobItem
import com.idupi.app.domain.model.UpdateNotes
import com.idupi.app.domain.model.UpdateSummary
import com.idupi.app.ui.theme.*
import com.idupi.app.viewmodel.UpdatesViewModel

/**
 * Actualizaciones (updates-inbox T5, S7/S8/S9).
 *
 * Pull-only inbox fed by the PC: the phone polls the cached feed while the
 * screen is visible, shows what is new (or broken), and "Aplicar" starts a
 * server-side job whose verdicts and confirmations appear here. The phone
 * never runs an installer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatesScreen(
    viewModel: UpdatesViewModel,
    onMenuClick: () -> Unit,
) {
    val items by viewModel.items.collectAsState()
    val feed by viewModel.feed.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val hasLoaded by viewModel.hasLoaded.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val autoUpdate by viewModel.autoUpdate.collectAsState()
    val savingSettings by viewModel.savingSettings.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val notesLoading by viewModel.notesLoading.collectAsState()
    val summaries by viewModel.summaries.collectAsState()
    val summariesLoading by viewModel.summariesLoading.collectAsState()
    val job by viewModel.job.collectAsState()
    val isApplying by viewModel.isApplying.collectAsState()
    val message by viewModel.message.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedNotes by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Polling is tied to the screen, like Alertas: opening it loads now, and
    // leaving it stops the 60 s loop. The app-level watcher keeps the drawer
    // count alive outside this screen.
    DisposableEffect(viewModel) {
        viewModel.startPolling()
        onDispose { viewModel.stopPolling() }
    }

    // Drop selections that stopped being applicable (applied, feed changed).
    LaunchedEffect(items) {
        val applicable = items.filter { it.canApply }.map { it.id }.toSet()
        selected = selected.intersect(applicable)
    }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        viewModel.clearMessage()
        snackbarHostState.showSnackbar(text)
    }
    LaunchedEffect(errorMessage) {
        val text = errorMessage ?: return@LaunchedEffect
        viewModel.clearError()
        snackbarHostState.showSnackbar(text)
    }

    val applySelected: () -> Unit = {
        val ids = selected.toList()
        selected = emptySet()
        viewModel.apply(ids)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Actualizaciones", style = AppTypography.appBarTitle, color = TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "Menú", tint = TextPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }, enabled = !isRefreshing) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Buscar actualizaciones",
                            tint = TextPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateCard)
            )
        },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                Snackbar(
                    containerColor = SlateCard,
                    contentColor = TextPrimary,
                    shape = AppShapes.card
                ) {
                    Text(data.visuals.message, color = TextPrimary)
                }
            }
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                Surface(color = SlateCard, tonalElevation = 0.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppSpacing.screenPadding, vertical = AppSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        Text(
                            text = if (selected.size == 1) "1 seleccionada" else "${selected.size} seleccionadas",
                            color = TextPrimary,
                            style = AppTypography.bodySmall
                        )
                        Button(
                            onClick = applySelected,
                            enabled = !isApplying,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp),
                            shape = AppShapes.button,
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                            contentPadding = ButtonDefaults.ContentPadding
                        ) {
                            Text("Aplicar seleccionadas", maxLines = 1)
                        }
                    }
                }
            }
        },
        containerColor = SlateBg
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = AppSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md)
        ) {
            OutlinedButton(
                onClick = { viewModel.refresh() },
                enabled = !isRefreshing,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp),
                shape = AppShapes.button,
                border = BorderStroke(1.dp, SlateBorder),
                contentPadding = ButtonDefaults.ContentPadding
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = PrimaryIndigo
                    )
                } else {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = null,
                        tint = PrimaryIndigo,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(AppSpacing.sm))
                Text("Buscar actualizaciones", color = TextPrimary, maxLines = 1)
            }

            AutoUpdateRow(
                checked = autoUpdate == true,
                enabled = autoUpdate != null && !savingSettings,
                saving = savingSettings,
                onCheckedChange = viewModel::setAutoUpdate,
            )

            feed.error?.let { feedError ->
                val detail = feedError.message ?: feedError.code
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = "El PC no pudo actualizar la lista: $detail",
                        color = StatusError,
                        style = AppTypography.bodySmall
                    )
                }
            }

            when {
                isLoading && items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryIndigo)
                    }
                }
                items.isEmpty() -> {
                    EmptyUpdates(tracked = feed.tracked, hasLoaded = hasLoaded)
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
                        contentPadding = PaddingValues(bottom = AppSpacing.xxl)
                    ) {
                        job?.let { currentJob ->
                            item(key = "job-${currentJob.id}") {
                                JobCard(
                                    job = currentJob,
                                    isApplying = isApplying,
                                    onConfirm = { ids -> viewModel.confirm(currentJob.id, ids) },
                                    onConfirmAll = viewModel::confirmAllAwaiting,
                                )
                            }
                        }
                        items(items, key = { it.id }) { item ->
                            UpdateCard(
                                item = item,
                                expanded = item.id in expandedNotes,
                                notes = notes[item.id],
                                notesLoading = item.id in notesLoading,
                                summary = summaries[item.id],
                                summaryLoading = item.id in summariesLoading,
                                selected = item.id in selected,
                                enabled = !isApplying,
                                onToggleNotes = {
                                    expandedNotes = if (item.id in expandedNotes) {
                                        expandedNotes - item.id
                                    } else {
                                        viewModel.loadNotes(item.id)
                                        expandedNotes + item.id
                                    }
                                },
                                onSummarize = { viewModel.requestSummary(item.id) },
                                onApply = { viewModel.apply(listOf(item.id)) },
                                onSelect = { checked ->
                                    selected = if (checked) selected + item.id else selected - item.id
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoUpdateRow(
    checked: Boolean,
    enabled: Boolean,
    saving: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShapes.card)
            .background(SlateCard),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Actualizar automáticamente (solo compatibles)",
                color = TextPrimary,
                style = AppTypography.bodySmall.copy(fontWeight = FontWeight.Medium)
            )
            Text(
                text = "El PC aplica solo los cambios cuyo veredicto es compatible.",
                color = TextSecondary,
                style = AppTypography.labelSmall
            )
        }
        if (saving) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = PrimaryIndigo
            )
        } else {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = PrimaryIndigo,
                    uncheckedThumbColor = TextSecondary,
                    uncheckedTrackColor = SlateBorder,
                )
            )
        }
    }
}

@Composable
private fun EmptyUpdates(tracked: Int, hasLoaded: Boolean) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (!hasLoaded) {
                // An unreachable PC must never render as "everything current".
                Text(
                    text = "No se pudo conectar con el PC.",
                    color = TextSecondary,
                    style = AppTypography.bodySmall
                )
                Spacer(modifier = Modifier.height(AppSpacing.xs))
                Text(
                    text = "Revisa la conexión y vuelve a intentar.",
                    color = TextSecondary.copy(alpha = 0.7f),
                    style = AppTypography.labelSmall
                )
                return@Column
            }
            Text(
                text = "Todo al día. No hay actualizaciones pendientes.",
                color = TextSecondary,
                style = AppTypography.bodySmall
            )
            if (tracked > 0) {
                Spacer(modifier = Modifier.height(AppSpacing.xs))
                Text(
                    text = if (tracked == 1) "Se sigue 1 elemento." else "Se siguen $tracked elementos.",
                    color = TextSecondary.copy(alpha = 0.7f),
                    style = AppTypography.labelSmall
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun UpdateCard(
    item: UpdateItem,
    expanded: Boolean,
    notes: UpdateNotes?,
    notesLoading: Boolean,
    summary: UpdateSummary?,
    summaryLoading: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onToggleNotes: () -> Unit,
    onSummarize: () -> Unit,
    onApply: () -> Unit,
    onSelect: (Boolean) -> Unit,
) {
    val textIndent = if (item.canApply) AppSpacing.xxl + AppSpacing.md else 0.dp

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.card,
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        border = BorderStroke(1.dp, SlateBorder)
    ) {
        Column(
            modifier = Modifier.padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.md)
            ) {
                if (item.canApply) {
                    CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = onSelect,
                            enabled = enabled,
                            modifier = Modifier.size(AppSpacing.xxl),
                            colors = CheckboxDefaults.colors(
                                checkedColor = PrimaryIndigo,
                                uncheckedColor = TextSecondary,
                            )
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayName(),
                        color = TextPrimary,
                        style = AppTypography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val kindLine = item.kindLine()
                    if (kindLine.isNotBlank()) {
                        Text(
                            text = kindLine,
                            color = TextSecondary,
                            style = AppTypography.labelSmall
                        )
                    }
                    if (item.installed != null || item.latest != null) {
                        Text(
                            text = "${item.installed ?: "—"} → ${item.latest ?: "—"}",
                            color = TextPrimary,
                            style = AppTypography.bodySmall
                        )
                    }
                }
                if (item.isBroken) {
                    StatusPill("Roto", StatusError, StatusError.copy(alpha = 0.14f))
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = textIndent),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                if (item.usedBy.isNotEmpty()) {
                    Text(
                        text = "En uso por: ${item.usedBy.joinToString(", ")}",
                        color = TextSecondary,
                        style = AppTypography.labelSmall
                    )
                }

                if (item.isBroken && item.notes.isNotEmpty()) {
                    Text(
                        text = "Motivo: ${item.notes.joinToString(" · ")}",
                        color = StatusError,
                        style = AppTypography.bodySmall
                    )
                }

                SummaryBlock(summary = summary, loading = summaryLoading)

                if (expanded) {
                    ReleaseList(notes = notes, loading = notesLoading)
                }

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    FlowRow(
                        modifier = Modifier
                            .requiredWidth(maxWidth + AppSpacing.md)
                            .offset(x = -AppSpacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                        ) {
                            TextButton(
                                onClick = onToggleNotes,
                                enabled = !notesLoading,
                                modifier = Modifier.height(40.dp),
                                contentPadding = PaddingValues(
                                    horizontal = AppSpacing.md,
                                    vertical = AppSpacing.sm
                                )
                            ) {
                                Text(
                                    if (expanded) "Ocultar novedades" else "Ver novedades",
                                    maxLines = 1
                                )
                            }
                            TextButton(
                                onClick = onSummarize,
                                enabled = !summaryLoading,
                                modifier = Modifier.height(40.dp),
                                contentPadding = PaddingValues(
                                    horizontal = AppSpacing.md,
                                    vertical = AppSpacing.sm
                                )
                            ) {
                                Text(
                                    if (summaryLoading) "Resumiendo…" else "Resumir",
                                    maxLines = 1
                                )
                            }
                        }

                        if (item.canApply || item.updateAvailable) {
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                if (item.canApply) {
                                    Button(
                                        onClick = onApply,
                                        enabled = enabled,
                                        modifier = Modifier.height(40.dp),
                                        shape = AppShapes.button,
                                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                                        contentPadding = PaddingValues(
                                            horizontal = AppSpacing.xl,
                                            vertical = AppSpacing.sm
                                        )
                                    ) {
                                        Text("Aplicar", maxLines = 1)
                                    }
                                } else {
                                    Text(
                                        text = "Manual",
                                        color = TextSecondary,
                                        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                if (item.updateAvailable && !item.canApply && item.notes.isNotEmpty()) {
                    Text(
                        text = "Nota manual: ${item.notes.joinToString(" · ")}",
                        color = TextSecondary,
                        style = AppTypography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryBlock(summary: UpdateSummary?, loading: Boolean) {
    val current = summary ?: return
    when {
        loading || current.isPending -> Text(
            text = "Resumiendo la actualización…",
            color = TextSecondary,
            style = AppTypography.labelSmall
        )
        current.isReady && current.text.isNotBlank() -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AppShapes.chip)
                    .background(SlateBg)
                    .padding(AppSpacing.sm)
            ) {
                Text(
                    text = "Resumen",
                    color = TextSecondary,
                    style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold)
                )
                Spacer(modifier = Modifier.height(AppSpacing.xxs))
                Text(
                    text = current.text,
                    color = TextPrimary,
                    style = AppTypography.bodySmall
                )
            }
        }
        current.isFailed -> Text(
            text = "No se pudo resumir" + (current.error?.let { ": $it" } ?: "."),
            color = StatusError,
            style = AppTypography.labelSmall
        )
    }
}

@Composable
private fun ReleaseList(notes: UpdateNotes?, loading: Boolean) {
    when {
        notes == null && loading -> Text(
            text = "Cargando novedades…",
            color = TextSecondary,
            style = AppTypography.labelSmall
        )
        notes == null -> Text(
            text = "No se pudieron cargar las novedades.",
            color = TextSecondary,
            style = AppTypography.labelSmall
        )
        notes.releases.isEmpty() -> Text(
            text = "Sin novedades publicadas.",
            color = TextSecondary,
            style = AppTypography.labelSmall
        )
        else -> Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
            notes.releases.forEach { release ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.chip)
                        .background(SlateBg)
                        .padding(AppSpacing.sm)
                ) {
                    Text(
                        text = if (release.version.isBlank()) "Novedades" else "Versión ${release.version}",
                        color = TextPrimary,
                        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(modifier = Modifier.height(AppSpacing.xxs))
                    Text(
                        text = release.body,
                        color = TextSecondary,
                        style = AppTypography.bodySmall,
                        maxLines = 14,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun JobCard(
    job: UpdateJob,
    isApplying: Boolean,
    onConfirm: (List<String>) -> Unit,
    onConfirmAll: () -> Unit,
) {
    val awaiting = job.awaitingConfirmationIds()
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.card,
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Text(
                    text = if (job.isFinished) "Resultado de la actualización" else "Actualización en curso",
                    color = TextPrimary,
                    style = AppTypography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    jobStatusLabel(job.status),
                    if (job.isFinished) StatusConnected else PrimaryIndigo,
                    if (job.isFinished) StatusConnected.copy(alpha = 0.14f) else AccentSoft,
                )
            }

            job.items.forEach { item ->
                JobItemRow(item = item, enabled = !isApplying, onConfirm = onConfirm)
            }

            if (awaiting.size > 1) {
                Button(
                    onClick = onConfirmAll,
                    enabled = !isApplying,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp),
                    shape = AppShapes.button,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                    contentPadding = ButtonDefaults.ContentPadding
                ) {
                    Text("Confirmar ${awaiting.size} elementos", maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun JobItemRow(
    item: UpdateJobItem,
    enabled: Boolean,
    onConfirm: (List<String>) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShapes.chip)
            .background(SlateBg)
            .padding(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Text(
                text = item.name.ifBlank { item.id },
                color = TextPrimary,
                style = AppTypography.bodySmall.copy(fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f)
            )
            item.verdict?.let { verdict ->
                StatusPill(verdictLabel(verdict), verdictColor(verdict), verdictColor(verdict).copy(alpha = 0.14f))
            }
        }

        if (item.from != null || item.to != null) {
            Text(
                text = "${item.from ?: "—"} → ${item.to ?: "—"}",
                color = TextSecondary,
                style = AppTypography.labelSmall
            )
        }

        Text(
            text = itemStatusLabel(item.status),
            color = TextSecondary,
            style = AppTypography.labelSmall
        )

        item.note?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                color = if (item.status == UpdateJobItem.STATUS_FAILED) StatusError else TextSecondary,
                style = AppTypography.labelSmall
            )
        }
        item.code?.takeIf { it.isNotBlank() }?.let { code ->
            Text(text = code, color = StatusError, style = AppTypography.labelSmall)
        }
        item.outputTail?.takeIf { it.isNotBlank() }?.let { tail ->
            Text(
                text = tail,
                color = TextSecondary.copy(alpha = 0.8f),
                style = AppTypography.codeMono.copy(fontSize = 10.sp),
                maxLines = 8,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (item.status == UpdateJobItem.STATUS_AWAITING_CONFIRMATION) {
            Button(
                onClick = { onConfirm(listOf(item.id)) },
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp),
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                contentPadding = ButtonDefaults.ContentPadding
            ) {
                Text("Confirmar", maxLines = 1)
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, color: Color, background: Color) {
    Text(
        text = text,
        color = color,
        style = AppTypography.labelSmall.copy(fontWeight = FontWeight.Bold),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

// --- Copy (neutral Spanish, tú) ------------------------------------------

private fun UpdateItem.displayName(): String = name.ifBlank { id }

private fun UpdateItem.kindLine(): String = when {
    kind.isBlank() && source.isBlank() -> ""
    kind.isBlank() -> source
    source.isBlank() || source == kind -> kind
    else -> "$kind · $source"
}

private fun jobStatusLabel(status: String): String = when (status) {
    UpdateJob.STATUS_RUNNING -> "En curso"
    UpdateJob.STATUS_AWAITING_CONFIRMATION -> "Esperando confirmación"
    UpdateJob.STATUS_DONE -> "Terminada"
    else -> status.ifBlank { "En curso" }
}

private fun itemStatusLabel(status: String): String = when (status) {
    UpdateJobItem.STATUS_QUEUED -> "En cola"
    UpdateJobItem.STATUS_PREVIEWING -> "Verificando compatibilidad"
    UpdateJobItem.STATUS_APPLYING -> "Aplicando"
    UpdateJobItem.STATUS_APPLIED -> "Aplicada"
    UpdateJobItem.STATUS_FAILED -> "Falló"
    UpdateJobItem.STATUS_MANUAL -> "Manual"
    UpdateJobItem.STATUS_AWAITING_CONFIRMATION -> "Esperando tu confirmación"
    UpdateJobItem.STATUS_SKIPPED -> "Omitida"
    else -> status
}

private fun verdictLabel(verdict: String): String = when (verdict) {
    "compatible" -> "Compatible"
    "review" -> "Revisar"
    "unchecked" -> "Sin verificar"
    else -> verdict
}

@Composable
private fun verdictColor(verdict: String): Color = when (verdict) {
    "compatible" -> StatusConnected
    "review" -> StatusError
    else -> TextSecondary
}
