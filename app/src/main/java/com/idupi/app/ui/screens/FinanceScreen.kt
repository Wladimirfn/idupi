package com.idupi.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.idupi.app.data.finance.FinanceCategory
import com.idupi.app.data.finance.FinanceCategoryTotal
import com.idupi.app.data.finance.FinanceFormat
import com.idupi.app.data.finance.FinanceInsight
import com.idupi.app.data.finance.FinanceTransaction
import com.idupi.app.data.finance.FinanceTransactionKind
import com.idupi.app.ui.theme.AccentPurple
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.StatusTerminal
import com.idupi.app.ui.theme.StatusWorking
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.FinanceUiState
import com.idupi.app.viewmodel.FinanceViewModel
import java.time.ZoneId

/**
 * Finanzas (finance ledger T4): one month at a time, income/expenses/balance,
 * expense bars, the top insights, and every movement with edit/delete plus a
 * manual add. All data is the on-phone ledger; nothing is uploaded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinanceScreen(
    viewModel: FinanceViewModel,
    onMenuClick: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val zone = remember { ZoneId.systemDefault() }
    var editing by remember { mutableStateOf<FinanceTransaction?>(null) }
    var adding by remember { mutableStateOf(false) }

    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearError()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Finanzas", style = AppTypography.appBarTitle, color = TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "Menú", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateCard),
            )
        },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                Snackbar(
                    containerColor = SlateCard,
                    contentColor = TextPrimary,
                    shape = AppShapes.card,
                ) {
                    Text(data.visuals.message, color = TextPrimary)
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { adding = true },
                containerColor = PrimaryIndigo,
                contentColor = Color.White,
                shape = AppShapes.pill,
            ) {
                Icon(Icons.Default.Add, contentDescription = "Agregar movimiento")
            }
        },
        containerColor = SlateBg,
    ) { paddingValues ->
        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = PrimaryIndigo)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = AppSpacing.screenPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
            ) {
                item {
                    MonthSelector(
                        label = state.monthLabel,
                        onPrevious = viewModel::previousMonth,
                        onNext = viewModel::nextMonth,
                    )
                }
                if (!state.financeEnabled) {
                    item { FinanceHintCard() }
                }
                item { SummaryCard(state) }
                if (state.categories.isNotEmpty()) {
                    item { CategoryBars(state.categories) }
                }
                if (state.insights.isNotEmpty()) {
                    item { InsightsCard(state.insights) }
                }
                item {
                    Text(
                        text = "Movimientos",
                        style = AppTypography.titleSmall,
                        color = TextSecondary,
                    )
                }
                if (state.transactions.isEmpty()) {
                    item { EmptyLedger() }
                } else {
                    items(state.transactions, key = { it.id }) { transaction ->
                        TransactionRow(
                            transaction = transaction,
                            zone = zone,
                            onClick = { editing = transaction },
                        )
                    }
                }
                item { Spacer(modifier = Modifier.height(AppSpacing.xxxl)) }
            }
        }
    }

    editing?.let { transaction ->
        TransactionEditDialog(
            transaction = transaction,
            onDismiss = { editing = null },
            onSave = { amount, category, applyToMerchant ->
                viewModel.updateAmount(transaction.id, amount)
                viewModel.updateCategory(transaction.id, category, applyToMerchant)
                editing = null
            },
            onDelete = {
                viewModel.delete(transaction.id)
                editing = null
            },
        )
    }

    if (adding) {
        ManualAddDialog(
            onDismiss = { adding = false },
            onSave = { kind, amount, merchant, category ->
                viewModel.addManual(kind, amount, merchant, category)
                adding = false
            },
        )
    }
}

@Composable
private fun MonthSelector(
    label: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious) {
            Icon(Icons.Default.ChevronLeft, contentDescription = "Mes anterior", tint = TextSecondary)
        }
        Text(
            text = label.ifBlank { "Este mes" },
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            style = AppTypography.titleMedium,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        IconButton(onClick = onNext) {
            Icon(Icons.Default.ChevronRight, contentDescription = "Mes siguiente", tint = TextSecondary)
        }
    }
}

@Composable
private fun FinanceHintCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Text(
            text = "Las notificaciones están desactivadas. Actívalas en Ajustes > Finanzas " +
                "para armar el registro automáticamente.",
            modifier = Modifier.padding(AppSpacing.cardPadding),
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }
}

@Composable
private fun SummaryCard(state: FinanceUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            SummaryValue(
                label = "Ingresos",
                value = FinanceFormat.clp(state.summary.incomeClp),
                color = StatusConnected,
                modifier = Modifier.weight(1f),
            )
            SummaryValue(
                label = "Gastos",
                value = FinanceFormat.clp(state.summary.expensesClp),
                color = StatusError,
                modifier = Modifier.weight(1f),
            )
            SummaryValue(
                label = "Saldo",
                value = FinanceFormat.clp(state.summary.balanceClp),
                color = if (state.summary.balanceClp >= 0) PrimaryIndigo else StatusError,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SummaryValue(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
        Text(text = label, style = AppTypography.labelSmall, color = TextSecondary)
        Text(
            text = value,
            style = AppTypography.bodyLarge,
            color = color,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun CategoryBars(totals: List<FinanceCategoryTotal>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier.padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        ) {
            Text(
                text = "Gastos por categoría",
                style = AppTypography.titleSmall,
                color = TextSecondary,
            )
            totals.forEach { total ->
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = total.category.label,
                            modifier = Modifier.weight(1f),
                            style = AppTypography.bodySmall,
                            color = TextPrimary,
                        )
                        Text(
                            text = FinanceFormat.clp(total.amountClp),
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = total.fraction.coerceIn(0f, 1f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(AppShapes.pill),
                        color = categoryColor(total.category),
                        trackColor = SlateBorder.copy(alpha = 0.35f),
                    )
                }
            }
        }
    }
}

@Composable
private fun InsightsCard(insights: List<FinanceInsight>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier.padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text(
                text = "Ideas del mes",
                style = AppTypography.titleSmall,
                color = TextSecondary,
            )
            insights.forEach { insight ->
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 7.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(PrimaryIndigo),
                    )
                    Text(
                        text = insight.text,
                        style = AppTypography.bodySmall,
                        color = TextPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransactionRow(
    transaction: FinanceTransaction,
    zone: ZoneId,
    onClick: () -> Unit,
) {
    val incoming = transaction.kind == FinanceTransactionKind.INCOME ||
        transaction.kind == FinanceTransactionKind.TRANSFER_IN
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = transaction.merchant.ifBlank {
                        transaction.sourceLabel.ifBlank { transaction.category.label }
                    },
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
                val detail = buildString {
                    append(FinanceFormat.dayLabel(transaction.postedAtMillis, zone))
                    append(" · ")
                    append(transaction.category.label)
                    if (transaction.manual) append(" · Manual")
                    if (transaction.cardLast4.isNotBlank()) append(" · **** ${transaction.cardLast4}")
                }
                Text(text = detail, style = AppTypography.labelSmall, color = TextSecondary)
            }
            Text(
                text = FinanceFormat.signedClp(transaction.kind, transaction.amountClp),
                style = AppTypography.bodyLarge,
                color = if (incoming) StatusConnected else StatusError,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun EmptyLedger() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Text(
            text = "Aún no hay movimientos este mes. Activa las notificaciones en Ajustes " +
                "o agrega uno manualmente.",
            modifier = Modifier.padding(AppSpacing.cardPadding),
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }
}

@Composable
private fun TransactionEditDialog(
    transaction: FinanceTransaction,
    onDismiss: () -> Unit,
    onSave: (amount: Long, category: FinanceCategory, applyToMerchant: Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    var amountText by remember(transaction.id) { mutableStateOf(transaction.amountClp.toString()) }
    var category by remember(transaction.id) { mutableStateOf(transaction.category) }
    var applyToMerchant by remember(transaction.id) { mutableStateOf(false) }
    val amount = parseAmount(amountText)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        titleContentColor = TextPrimary,
        textContentColor = TextPrimary,
        title = { Text("Editar movimiento", style = AppTypography.titleMedium) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { input -> amountText = input.filter { it.isDigit() } },
                    label = { Text("Monto (CLP)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
                Text("Categoría", style = AppTypography.labelSmall, color = TextSecondary)
                LazyRowOfCategories(
                    selected = category,
                    onSelect = { picked -> picked?.let { category = it } },
                )
                if (transaction.merchant.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = applyToMerchant,
                            onCheckedChange = { applyToMerchant = it },
                        )
                        Text(
                            text = "Siempre clasificar ${transaction.merchant} como ${category.label}",
                            style = AppTypography.bodySmall,
                            color = TextPrimary,
                        )
                    }
                }
                TextButton(onClick = onDelete) {
                    Text("Eliminar", color = StatusError)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (amount != null) onSave(amount, category, applyToMerchant)
                },
                enabled = amount != null,
            ) {
                Text("Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = TextSecondary)
            }
        },
    )
}

@Composable
private fun ManualAddDialog(
    onDismiss: () -> Unit,
    onSave: (
        kind: FinanceTransactionKind,
        amount: Long,
        merchant: String,
        category: FinanceCategory?,
    ) -> Unit,
) {
    var kind by remember { mutableStateOf(FinanceTransactionKind.EXPENSE) }
    var amountText by remember { mutableStateOf("") }
    var merchant by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<FinanceCategory?>(null) }
    val amount = parseAmount(amountText)
    val choosesCategory = kind == FinanceTransactionKind.EXPENSE ||
        kind == FinanceTransactionKind.CARD_PURCHASE

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        titleContentColor = TextPrimary,
        textContentColor = TextPrimary,
        title = { Text("Nuevo movimiento", style = AppTypography.titleMedium) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                LazyRowOfKinds(selected = kind, onSelect = { kind = it })
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { input -> amountText = input.filter { it.isDigit() } },
                    label = { Text("Monto (CLP)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { merchant = it },
                    label = { Text("Comercio o descripción") },
                    singleLine = true,
                )
                if (choosesCategory) {
                    Text("Categoría", style = AppTypography.labelSmall, color = TextSecondary)
                    LazyRowOfCategories(
                        selected = category,
                        onSelect = { category = it },
                        allowAutomatic = true,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (amount != null) {
                        onSave(
                            kind,
                            amount,
                            merchant,
                            if (choosesCategory) category else null,
                        )
                    }
                },
                enabled = amount != null,
            ) {
                Text("Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = TextSecondary)
            }
        },
    )
}

@Composable
private fun LazyRowOfCategories(
    selected: FinanceCategory?,
    onSelect: (FinanceCategory?) -> Unit,
    allowAutomatic: Boolean = false,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
    ) {
        FinanceCategory.entries.forEach { option ->
            FilterChip(
                selected = selected == option,
                onClick = { onSelect(option) },
                label = { Text(option.label) },
            )
        }
        if (allowAutomatic) {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text("Automática") },
            )
        }
    }
}

@Composable
private fun LazyRowOfKinds(
    selected: FinanceTransactionKind,
    onSelect: (FinanceTransactionKind) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
    ) {
        KIND_OPTIONS.forEach { (kind, label) ->
            FilterChip(
                selected = selected == kind,
                onClick = { onSelect(kind) },
                label = { Text(label) },
            )
        }
    }
}

private fun parseAmount(raw: String): Long? =
    raw.filter { it.isDigit() }.toLongOrNull()?.takeIf { it > 0 }

@Composable
private fun categoryColor(category: FinanceCategory): Color = when (category) {
    FinanceCategory.SUPERMARKET -> AccentPurple
    FinanceCategory.TRANSPORT -> StatusTerminal
    FinanceCategory.FOOD -> StatusWorking
    FinanceCategory.SUBSCRIPTIONS -> StatusConnected
    FinanceCategory.AI_SOFTWARE -> PrimaryIndigo
    FinanceCategory.HEALTH -> StatusError
    FinanceCategory.HOME -> AccentPurple
    FinanceCategory.OTHER -> TextSecondary
}

private val KIND_OPTIONS = listOf(
    FinanceTransactionKind.EXPENSE to "Gasto",
    FinanceTransactionKind.INCOME to "Ingreso",
    FinanceTransactionKind.CARD_PURCHASE to "Compra con tarjeta",
    FinanceTransactionKind.TRANSFER_OUT to "Transferencia enviada",
    FinanceTransactionKind.TRANSFER_IN to "Transferencia recibida",
)
