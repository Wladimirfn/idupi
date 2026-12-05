package com.idupi.app.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.idupi.app.data.health.HealthDigestCopy
import com.idupi.app.data.health.HealthMetricCard
import com.idupi.app.data.health.HealthSalud
import com.idupi.app.data.health.HealthTrend
import com.idupi.app.data.health.HealthTrendStyle
import com.idupi.app.data.health.meals.HealthMealDaySummary
import com.idupi.app.data.health.meals.HealthMealEntry
import com.idupi.app.data.health.meals.HealthMealPhotoStore
import com.idupi.app.data.health.meals.HealthMeals
import com.idupi.app.data.health.nudge.HealthNudgeDecision
import com.idupi.app.data.health.nudge.HealthNudgeKind
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.HealthMealsState
import com.idupi.app.viewmodel.HealthMealsViewModel
import com.idupi.app.viewmodel.HealthSaludViewModel
import com.idupi.app.viewmodel.XiaomiScaleViewModel
import java.io.File
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Salud (phone-health T3, task D1/D2): today's metrics with their source,
 * simple Canvas trends, the "Hoy" card with the current nudge and the meals
 * line, the food log and the agent digest. "Actualizar ahora" asks the PC to
 * read Huawei Health on a hidden display and then re-reads the phone-side
 * Health Connect/wellbeing report.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthSaludScreen(
    viewModel: HealthSaludViewModel,
    onMenuClick: () -> Unit,
    scaleViewModel: XiaomiScaleViewModel = viewModel(),
    mealsViewModel: HealthMealsViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val mealsState by mealsViewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val photoStore = remember(context) { HealthMealPhotoStore(context) }

    var showWeightDialog by remember { mutableStateOf(false) }
    var pendingPhotoPath by remember { mutableStateOf<String?>(null) }
    var cameraFile by remember { mutableStateOf<File?>(null) }

    val takePicture = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { saved ->
        val file = cameraFile
        cameraFile = null
        if (saved && file != null) {
            pendingPhotoPath = photoStore.importFromFile(file)
        } else {
            file?.delete()
        }
    }
    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) pendingPhotoPath = photoStore.importFromUri(uri)
    }

    LaunchedEffect(state.errorMessage, state.digestMessage, state.weightMessage) {
        val message = state.errorMessage
            ?: state.digestMessage
            ?: state.weightMessage
            ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearError()
        viewModel.clearDigestMessage()
        viewModel.clearWeightMessage()
    }
    LaunchedEffect(mealsState.message) {
        val message = mealsState.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        mealsViewModel.clearMessage()
    }

    if (showWeightDialog) {
        WeightDialog(
            isSaving = state.isSavingWeight,
            onDismiss = { showWeightDialog = false },
            onConfirm = { kg ->
                showWeightDialog = false
                viewModel.registerWeight(kg)
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Salud", style = AppTypography.appBarTitle, color = TextPrimary) },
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
                androidx.compose.material3.Snackbar(
                    containerColor = SlateCard,
                    contentColor = TextPrimary,
                    shape = AppShapes.card,
                ) {
                    Text(data.visuals.message, color = TextPrimary)
                }
            }
        },
        containerColor = SlateBg,
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = AppSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
        ) {
            Spacer(modifier = Modifier.height(AppSpacing.xs))
            HealthHeader(
                dateLabel = state.view.dateLabel,
                isRefreshing = state.isRefreshing,
                onRefresh = viewModel::refreshNow,
            )

            if (state.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = PrimaryIndigo)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
                    contentPadding = PaddingValues(bottom = AppSpacing.xl),
                ) {
                    item {
                        TodayCard(
                            nudge = state.nudge,
                            meals = mealsState.daySummary,
                            isSavingWeight = state.isSavingWeight,
                            onRegisterWeight = { showWeightDialog = true },
                            onRefresh = viewModel::refreshNow,
                        )
                    }
                    item { XiaomiScaleCard(scaleViewModel) }
                    if (!state.view.hasData) {
                        item { EmptyHealthState() }
                    } else {
                        item {
                            Text(
                                text = "Métricas",
                                style = AppTypography.titleSmall,
                                color = TextSecondary,
                            )
                        }
                        items(state.view.cards.size) { index ->
                            MetricCard(state.view.cards[index])
                        }
                        if (state.view.trends.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Últimos 7 días",
                                    style = AppTypography.titleSmall,
                                    color = TextSecondary,
                                )
                            }
                            items(state.view.trends.size) { index ->
                                TrendCard(state.view.trends[index])
                            }
                        }
                    }
                    item {
                        MealsSection(
                            state = mealsState,
                            pendingPhotoPath = pendingPhotoPath,
                            onPickPhoto = { pickImage.launch("image/*") },
                            onCapturePhoto = {
                                val file = photoStore.newCameraFile()
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file,
                                )
                                cameraFile = file
                                runCatching { takePicture.launch(uri) }
                                    .onFailure {
                                        cameraFile = null
                                        file.delete()
                                    }
                            },
                            onClearPhoto = {
                                pendingPhotoPath?.let { photoStore.delete(it) }
                                pendingPhotoPath = null
                            },
                            onAdd = { text ->
                                mealsViewModel.addMeal(text, pendingPhotoPath)
                                pendingPhotoPath = null
                            },
                            onEstimate = mealsViewModel::estimate,
                            onRemove = mealsViewModel::removeEntry,
                        )
                    }
                    item {
                        DigestCard(
                            state = state,
                            onGenerate = viewModel::generateDigest,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TodayCard(
    nudge: HealthNudgeDecision?,
    meals: HealthMealDaySummary,
    isSavingWeight: Boolean,
    onRegisterWeight: () -> Unit,
    onRefresh: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text(
                text = "Hoy",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )

            if (nudge == null) {
                Text(
                    text = "Sin pendientes por ahora. Cuando falte un dato, " +
                        "te lo recuerdo aquí.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            } else {
                Text(
                    text = nudge.body,
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
                when (nudge.kind) {
                    HealthNudgeKind.MISSING_WEIGHT -> Button(
                        onClick = onRegisterWeight,
                        enabled = !isSavingWeight,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(
                            text = if (isSavingWeight) "Guardando…" else "Registrar peso",
                            style = AppTypography.bodySmall,
                        )
                    }

                    else -> if (nudge.actionLabel != null) {
                        Button(
                            onClick = onRefresh,
                            shape = AppShapes.button,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PrimaryIndigo,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(nudge.actionLabel, style = AppTypography.bodySmall)
                        }
                    }
                }
            }

            Divider(color = SlateBorder)
            Text(
                text = meals.line()?.let { "Comidas hoy: $it" }
                    ?: "Aún no registras comidas hoy.",
                style = AppTypography.bodySmall,
                color = if (meals.line() != null) TextPrimary else TextSecondary,
            )
        }
    }
}

@Composable
private fun WeightDialog(
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val weight = text.replace(',', '.').toDoubleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Registrar peso", color = TextPrimary) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { value ->
                    text = value.filter { it.isDigit() || it == '.' || it == ',' }
                },
                label = { Text("Peso en kg") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                enabled = weight != null && weight > 0.0 && !isSaving,
                onClick = { weight?.let(onConfirm) },
            ) {
                Text(if (isSaving) "Guardando…" else "Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
        containerColor = SlateCard,
    )
}

@Composable
private fun MealsSection(
    state: HealthMealsState,
    pendingPhotoPath: String?,
    onPickPhoto: () -> Unit,
    onCapturePhoto: () -> Unit,
    onClearPhoto: () -> Unit,
    onAdd: (String) -> Unit,
    onEstimate: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text(
                text = "Comidas",
                style = AppTypography.titleMedium,
                color = TextPrimary,
            )
            Text(
                text = "Anota lo que comiste y la PC estima las calorías. " +
                    "La foto se queda en el teléfono.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )

            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_MEAL_TEXT) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("¿Qué comiste?") },
                placeholder = { Text("2 completos y una bebida") },
                maxLines = 3,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                TextButton(onClick = onCapturePhoto) { Text("Cámara") }
                TextButton(onClick = onPickPhoto) { Text("Galería") }
                if (pendingPhotoPath != null) {
                    TextButton(onClick = onClearPhoto) { Text("Quitar foto") }
                }
            }

            pendingPhotoPath?.let { path ->
                MealThumb(path = path, size = 96.dp)
            }

            Button(
                onClick = {
                    val clean = text.trim()
                    if (clean.isNotEmpty()) {
                        onAdd(clean)
                        text = ""
                    }
                },
                enabled = text.isNotBlank(),
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
            ) {
                Text("Agregar comida", style = AppTypography.bodySmall)
            }

            if (state.entries.isEmpty()) {
                Text(
                    text = if (state.isLoading) "Cargando…" else "Sin comidas registradas hoy.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            } else {
                state.entries.forEach { entry ->
                    Divider(color = SlateBorder)
                    MealRow(
                        entry = entry,
                        estimating = entry.id in state.estimatingIds,
                        onEstimate = { onEstimate(entry.id) },
                        onRemove = { onRemove(entry.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MealRow(
    entry: HealthMealEntry,
    estimating: Boolean,
    onEstimate: () -> Unit,
    onRemove: () -> Unit,
) {
    val type = entry.type()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        entry.photoPath?.let { path ->
            MealThumb(path = path, size = 56.dp)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${type.label} · ${HealthMeals.dateLabel(entry.atMillis)}",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            Text(
                text = entry.text,
                style = AppTypography.bodyLarge,
                color = TextPrimary,
            )
            val estimate = entry.estimate
            if (estimate != null) {
                val line = estimate.summaryLabel()
                if (line.isNotBlank()) {
                    Text(
                        text = line,
                        style = AppTypography.bodySmall,
                        color = StatusConnected,
                    )
                }
                if (estimate.suggestion.isNotBlank()) {
                    Text(
                        text = estimate.suggestion,
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
            } else if (estimating) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = PrimaryIndigo,
                    )
                    Spacer(modifier = Modifier.width(AppSpacing.xs))
                    Text(
                        text = "Estimando…",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                }
            } else {
                TextButton(onClick = onEstimate) { Text("Estimar luego") }
            }
        }
        IconButton(onClick = onRemove) {
            Icon(
                Icons.Default.Close,
                contentDescription = "Quitar comida",
                tint = TextSecondary,
            )
        }
    }
}

@Composable
private fun MealThumb(path: String, size: Dp) {
    val bitmap = remember(path) {
        runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun HealthHeader(
    dateLabel: String,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = dateLabel.ifBlank { "Hoy" },
                style = AppTypography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
            if (isRefreshing) {
                Text(
                    text = HealthSaludViewModel.MESSAGE_READING,
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        if (isRefreshing) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = PrimaryIndigo)
        }
        Button(
            onClick = onRefresh,
            enabled = !isRefreshing,
            shape = AppShapes.button,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryIndigo,
                contentColor = Color.White,
            ),
        ) {
            Text("Actualizar ahora", style = AppTypography.bodySmall)
        }
    }
}

@Composable
private fun EmptyHealthState() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(SlateBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Favorite, contentDescription = null, tint = TextSecondary)
                }
                Spacer(modifier = Modifier.width(AppSpacing.lg))
                Text(
                    text = HealthDigestCopy.EMPTY_TITLE,
                    style = AppTypography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
            }
            Text(
                text = HealthDigestCopy.EMPTY_BODY,
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
        }
    }
}

@Composable
private fun MetricCard(card: HealthMetricCard) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        ) {
            Text(
                text = card.title,
                style = AppTypography.titleSmall,
                color = TextSecondary,
            )
            Text(
                text = card.value,
                style = AppTypography.metricHeadline,
                color = TextPrimary,
            )
            card.detail?.let { detail ->
                Text(text = detail, style = AppTypography.bodySmall, color = TextSecondary)
            }
            card.progress?.let { progress ->
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = StatusConnected,
                    trackColor = SlateBorder,
                )
            }
            card.sourceLabel?.let { source ->
                Text(
                    text = source,
                    style = AppTypography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@Composable
private fun TrendCard(trend: HealthTrend) {
    val lastValue = trend.points.lastOrNull { it != null }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = trend.title,
                    style = AppTypography.titleSmall,
                    color = TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (lastValue != null) {
                    Text(
                        text = HealthSalud.formatTrendValue(lastValue, trend.unit),
                        style = AppTypography.bodyLarge,
                        color = PrimaryIndigo,
                    )
                }
            }
            TrendChart(trend = trend, color = PrimaryIndigo)
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = trend.labels.firstOrNull()?.takeLast(5).orEmpty(),
                    style = AppTypography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.7f),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = trend.labels.lastOrNull()?.takeLast(5).orEmpty(),
                    style = AppTypography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.7f),
                )
            }
        }
    }
}

/** Hand-drawn seven-day chart; no chart library (phone-health T3). */
@Composable
private fun TrendChart(trend: HealthTrend, color: Color) {
    val values = trend.points.filterNotNull()
    val max = (values.maxOrNull() ?: 1f).coerceAtLeast(1f)
    val min = values.minOrNull() ?: 0f

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp),
    ) {
        val count = trend.points.size.coerceAtLeast(1)
        val slot = size.width / count
        when (trend.style) {
            HealthTrendStyle.BARS -> {
                trend.points.forEachIndexed { index, point ->
                    if (point == null) return@forEachIndexed
                    val ratio = (point / max).coerceIn(0f, 1f)
                    drawRect(
                        color = color.copy(alpha = 0.75f),
                        topLeft = Offset(index * slot + slot * 0.2f, size.height - ratio * size.height),
                        size = Size(slot * 0.6f, ratio * size.height),
                    )
                }
            }
            HealthTrendStyle.SPARKLINE -> {
                val span = (max - min).takeIf { it > 0.0001f } ?: 1f
                var previous: Offset? = null
                trend.points.forEachIndexed { index, point ->
                    if (point == null) {
                        previous = null
                        return@forEachIndexed
                    }
                    val x = index * slot + slot / 2f
                    val y = size.height -
                        ((point - min) / span).coerceIn(0f, 1f) * size.height
                    val current = Offset(x, y)
                    previous?.let { start ->
                        drawLine(
                            color = color,
                            start = start,
                            end = current,
                            strokeWidth = 2.dp.toPx(),
                        )
                    }
                    drawCircle(color = color, radius = 2.5.dp.toPx(), center = current)
                    previous = current
                }
            }
        }
    }
}

@Composable
private fun DigestCard(
    state: com.idupi.app.viewmodel.HealthSaludState,
    onGenerate: () -> Unit,
) {
    val digest = state.digest
    val busy = state.isDigestBusy || digest.isAnalyzing
    val stateText = HealthDigestCopy.stateText(digest)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Resumen del día",
                    style = AppTypography.titleMedium,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = PrimaryIndigo,
                    )
                }
            }

            if (stateText != null) {
                Text(
                    text = stateText,
                    style = AppTypography.bodySmall,
                    color = if (digest.isFailed) StatusError else TextSecondary,
                )
            }

            if (digest.hasContent) {
                Text(
                    text = digest.summary,
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                )
            }

            DigestList("Destacados", digest.highlights)
            DigestList("Recomendaciones", digest.recommendations)
            DigestList("Agenda", digest.agendaNotes)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                if (digest.available && !busy) {
                    Button(
                        onClick = onGenerate,
                        enabled = !state.isDigestBusy,
                        shape = AppShapes.button,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(
                            text = if (digest.isFailed) {
                                "Reintentar"
                            } else {
                                HealthDigestCopy.actionLabel(digest)
                            },
                            style = AppTypography.bodySmall,
                        )
                    }
                }
            }

            Divider(color = SlateBorder)
            Text(
                text = HealthDigestCopy.FOOTER,
                style = AppTypography.labelSmall,
                color = TextSecondary,
            )
        }
    }
}

@Composable
private fun DigestList(title: String, entries: List<String>) {
    if (entries.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
        Text(text = title, style = AppTypography.titleSmall, color = TextSecondary)
        entries.forEach { entry ->
            Text(text = "• $entry", style = AppTypography.bodySmall, color = TextPrimary)
        }
    }
}

private const val MAX_MEAL_TEXT = 500
