package com.idupi.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.idupi.app.ui.theme.*

@Composable
fun StatusCard(
    connected: Boolean,
    pcName: String,
    project: String,
    agent: String,
    busy: Boolean,
    queueSize: Int
) {
    val statusColor = when {
        !connected -> StatusError
        busy -> StatusWorking
        else -> StatusConnected
    }

    val statusText = when {
        !connected -> "Desconectado"
        busy -> "Trabajando…"
        else -> "Conectado · Libre"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShapes.card)
            .background(SlateCard)
            .border(1.dp, SlateBorder, AppShapes.card)
            .padding(AppSpacing.cardPadding)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = pcName,
                    color = TextPrimary,
                    style = AppTypography.appBarTitle
                )

                // Tinted Status Pill
                Row(
                    modifier = Modifier
                        .clip(AppShapes.pill)
                        .background(statusColor.copy(alpha = 0.14f))
                        .border(1.dp, statusColor.copy(alpha = 0.30f), AppShapes.pill)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = statusText,
                        color = statusColor,
                        style = AppTypography.labelSmall
                    )
                }
            }

            // Divider
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(SlateBorder)
            )

            // Info rows
            InfoRow(label = "Proyecto activo", value = project)
            InfoRow(label = "Agente activo", value = agent)
            InfoRow(
                label = "Tareas en cola",
                value = if (queueSize > 0) "$queueSize pendientes" else "Ninguna"
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = TextSecondary, style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Normal))
        Text(
            text = value,
            color = TextPrimary,
            style = AppTypography.bodyLarge
        )
    }
}
