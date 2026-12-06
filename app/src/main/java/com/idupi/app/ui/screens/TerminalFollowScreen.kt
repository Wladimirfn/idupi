package com.idupi.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.domain.model.ptyDisplay
import com.idupi.app.domain.model.PtyInfo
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
import com.idupi.app.viewmodel.TerminalFollowViewModel

/**
 * Chat-style "follow" of one PC terminal (round 2): the server's plain,
 * ANSI-stripped text stream rendered as monospace lines, with a composer that
 * sends `text + "\r"` to the terminal. The top-bar action opens the full xterm
 * view for the same id, so raw interactive use is still one tap away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalFollowScreen(
    viewModel: TerminalFollowViewModel,
    ptyId: String,
    pty: PtyInfo?,
    onBack: () -> Unit,
    onOpenFullTerminal: (String) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val listState = rememberLazyListState()
    var draft by remember { mutableStateOf("") }
    val title = pty?.let { ptyDisplay(it).title } ?: "Terminal"

    DisposableEffect(ptyId) {
        viewModel.prepare(ptyId)
        onDispose { viewModel.detach() }
    }

    // New lines pin the view to the bottom, like a chat.
    LaunchedEffect(state.lines.size) {
        if (state.lines.isNotEmpty()) {
            listState.animateScrollToItem(state.lines.lastIndex)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column(modifier = Modifier.padding(end = 8.dp)) {
                        Text(
                            text = title,
                            style = AppTypography.appBarTitle,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                state.exited -> "Terminada"
                                state.connected -> "En vivo"
                                else -> "Sin conexión"
                            },
                            style = AppTypography.labelSmall,
                            color = TextSecondary,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Volver",
                            tint = TextPrimary,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { onOpenFullTerminal(ptyId) }) {
                        Icon(
                            imageVector = Icons.Default.OpenInFull,
                            contentDescription = "Abrir terminal completa",
                            tint = TextPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateCard),
            )
        },
        containerColor = SlateBg,
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding(),
        ) {
            if (state.exited) {
                ExitBanner(exitCode = state.exitCode, error = state.error)
            } else if (state.error != null) {
                InlineError(state.error!!)
            }

            if (state.lines.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (state.connected) {
                        CircularProgressIndicator(color = PrimaryIndigo, modifier = Modifier.size(28.dp))
                    } else {
                        Text(
                            "Aún no hay salida de esta terminal.",
                            color = TextSecondary,
                            style = AppTypography.bodySmall,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().background(SlateBg),
                    contentPadding = PaddingValues(AppSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    items(state.lines.size) { index ->
                        Text(
                            text = state.lines[index],
                            style = AppTypography.codeMono.copy(fontSize = 12.sp),
                            color = TextPrimary,
                        )
                    }
                }
            }

            Composer(
                draft = draft,
                onDraftChange = { draft = it },
                enabled = !state.exited,
                onSend = {
                    if (draft.isNotBlank()) {
                        viewModel.send(draft)
                        draft = ""
                    }
                },
            )
        }
    }
}

@Composable
private fun Composer(
    draft: String,
    onDraftChange: (String) -> Unit,
    enabled: Boolean,
    onSend: () -> Unit,
) {
    Surface(color = SlateCard, border = BorderStroke(1.dp, SlateBorder)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = AppSpacing.sm, vertical = AppSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        ) {
            TextField(
                value = draft,
                onValueChange = onDraftChange,
                enabled = enabled,
                singleLine = true,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        if (enabled) "Escribe y envía a la terminal" else "La terminal ya terminó",
                        color = TextSecondary,
                        style = AppTypography.bodySmall,
                    )
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = SlateBg,
                    unfocusedContainerColor = SlateBg,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    disabledTextColor = TextSecondary,
                    cursorColor = PrimaryIndigo,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
            )
            Button(
                onClick = onSend,
                enabled = enabled && draft.isNotBlank(),
                shape = AppShapes.button,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = AppSpacing.sm, vertical = AppSpacing.xs),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Enviar",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ExitBanner(exitCode: Int?, error: String?) {
    val codeLine = if (exitCode != null) "código $exitCode" else "sin código"
    Surface(
        color = StatusConnected.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, StatusConnected.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = AppSpacing.md, vertical = AppSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(StatusConnected),
            )
            Text(
                text = "La terminal terminó ($codeLine).",
                style = AppTypography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = TextPrimary,
            )
        }
    }
    if (error != null) InlineError(error)
}

@Composable
private fun InlineError(message: String) {
    Surface(
        color = StatusError.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, StatusError.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(horizontal = AppSpacing.md, vertical = AppSpacing.xs),
            style = AppTypography.labelSmall,
            color = StatusError,
        )
    }
}
