package com.idupi.app.ui.screens.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary

/**
 * Ajustes → "Servidor del PC" (A1): the exact restart/start commands from the
 * repository root, each with a copy button, plus when to use them and where
 * the server logs live. The strings come from [PcServerCommands] so the copy is
 * tested independently of Compose.
 */
@Composable
internal fun PcServerSection() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        Text(
            text = PcServerCommands.folderHint,
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )

        PcServerCommands.commands.forEach { item ->
            PcServerCommandCard(
                item = item,
                onCopy = {
                    clipboard.setText(AnnotatedString(item.command))
                    Toast.makeText(context, "Comando copiado", Toast.LENGTH_SHORT).show()
                },
            )
        }

        SettingsCard {
            Text(
                text = "Cuándo y dónde",
                style = AppTypography.titleSmall,
                color = TextSecondary,
            )
            PcServerCommands.notes.forEach { note ->
                Text(
                    text = "• $note",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
    }
}

/** One command with its copy button and explanation. */
@Composable
private fun PcServerCommandCard(
    item: PcServerCommand,
    onCopy: () -> Unit,
) {
    SettingsCard {
        Text(
            text = item.title,
            style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
            color = TextPrimary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(AppShapes.small)
                    .background(SlateBg)
                    .border(1.dp, SlateBorder, AppShapes.small)
                    .padding(horizontal = AppSpacing.md, vertical = AppSpacing.sm),
            ) {
                Text(
                    text = item.command,
                    style = AppTypography.codeMono,
                    color = TextPrimary,
                )
            }

            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copiar comando: ${item.title}",
                    tint = PrimaryIndigo,
                )
            }
        }

        Text(
            text = item.description,
            style = AppTypography.bodySmall,
            color = TextSecondary,
        )
    }
}
