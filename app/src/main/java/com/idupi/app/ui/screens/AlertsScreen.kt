package com.idupi.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import com.idupi.app.R
import com.idupi.app.data.inbox.InboxConversationGroup
import com.idupi.app.data.inbox.InboxConversationGroups
import com.idupi.app.data.inbox.InboxNotificationType
import com.idupi.app.data.inbox.InboxRulePolicy
import com.idupi.app.data.inbox.inboxConversationKey
import com.idupi.app.data.calendar.CalendarEventBuilder
import com.idupi.app.data.phone.approval.AppLabels
import com.idupi.app.data.phone.approval.ApprovalCardText
import com.idupi.app.domain.model.InboxDigest
import com.idupi.app.domain.model.InboxDigestStatus
import com.idupi.app.domain.model.InboxEvent
import com.idupi.app.domain.model.InboxEventConflict
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxInteraction
import com.idupi.app.domain.model.InboxInteractionStatus
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import com.idupi.app.domain.model.PhoneApproval
import com.idupi.app.domain.model.Project
import com.idupi.app.ui.components.AddEventSheet
import com.idupi.app.ui.theme.AppShapes
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateBg
import com.idupi.app.ui.theme.SlateBorder
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.StatusConnected
import com.idupi.app.ui.theme.StatusError
import com.idupi.app.ui.theme.StatusWorking
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import com.idupi.app.viewmodel.AlertsViewModel
import com.idupi.app.viewmodel.CalendarViewModel
import com.idupi.app.viewmodel.InboxFilter
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * B3/B5: the per-alert rule actions. The card only renders labels and wires
 * clicks; the screen builds this from the persisted rules.
 */
private data class AlertRuleMenuState(
    val type: String,
    val appSilenced: Boolean,
    val conversationSilenced: Boolean,
    val typeSilenced: Boolean,
    val appVip: Boolean,
    val conversationVip: Boolean,
    val typeVip: Boolean,
    val onSilenceApp: () -> Unit,
    val onSilenceConversation: () -> Unit,
    val onSilenceType: () -> Unit,
    val onVipApp: () -> Unit,
    val onVipConversation: () -> Unit,
    val onVipType: () -> Unit,
)

/** B3/B5: builds the menu state for one alert or conversation card. */
private fun ruleMenuFor(
    viewModel: AlertsViewModel,
    item: InboxItem,
    conversationKey: String,
    rules: com.idupi.app.data.inbox.InboxRuleSet,
): AlertRuleMenuState {
    val type = InboxRulePolicy.typeOf(
        item.app,
        item.packageName,
        item.conversation,
        item.isGroup,
        item.promotion,
    )
    return AlertRuleMenuState(
        type = type,
        appSilenced = viewModel.isAppSilenced(item.app, item.packageName),
        conversationSilenced = conversationKey in rules.silencedConversations,
        typeSilenced = viewModel.isTypeSilenced(type),
        appVip = viewModel.isAppVip(item.app, item.packageName),
        conversationVip = viewModel.isConversationVip(conversationKey),
        typeVip = viewModel.isTypeVip(type),
        onSilenceApp = { viewModel.setAppSilenced(item.app, !viewModel.isAppSilenced(item.app, item.packageName)) },
        onSilenceConversation = {
            viewModel.setConversationSilenced(
                conversationKey,
                conversationKey !in rules.silencedConversations,
            )
        },
        onSilenceType = { viewModel.setTypeSilenced(type, !viewModel.isTypeSilenced(type)) },
        onVipApp = { viewModel.setAppVip(item.app, !viewModel.isAppVip(item.app, item.packageName)) },
        onVipConversation = {
            viewModel.setConversationVip(conversationKey, !viewModel.isConversationVip(conversationKey))
        },
        onVipType = { viewModel.setTypeVip(type, !viewModel.isTypeVip(type)) },
    )
}

/**
 * Alertas = the phone inbox (phone-inbox T5 + inbox-management T4).
 *
 * The old supervisor-alert list read `/api/v1/alerts`, which is a stub that
 * always returns `[]`. The list groups open items per conversation: one item
 * renders as the usual card, two or more render as one conversation card with
 * the PC digest, the questions pending for the owner and a suggested reply.
 * Each card menu can silence the chat inside IDUPI ("silence but read"): the
 * phone keeps capturing it, removes its notification from the shade and stops
 * reminding, while the conversation still shows up here. Promotions never
 * render as individual cards: one "Promociones" card at the end of Pendientes
 * holds every open offer with a single on-demand digest (alerts-flow A2).
 * Polling is tied to this screen's composition so leaving Alertas stops the
 * 10 s requests.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsScreen(
    viewModel: AlertsViewModel,
    calendarViewModel: CalendarViewModel,
    onMenuClick: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val items by viewModel.items.collectAsState()
    val filter by viewModel.filter.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isClearing by viewModel.isClearing.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val digests by viewModel.digests.collectAsState()
    val requestingDigests by viewModel.requestingDigests.collectAsState()
    val silencedConversations by viewModel.silencedConversations.collectAsState()
    val rules by viewModel.rules.collectAsState()
    val projects by viewModel.projects.collectAsState()
    val addEvent by calendarViewModel.addEvent.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }

    // Pending phone approvals (phone-approvals T4): read from the process-wide
    // store, so a decision made in the notification or in Ajustes leaves this
    // section at the same time.
    val pendingApprovals by viewModel.pendingApprovals.collectAsState()
    val decidingApprovals by viewModel.decidingApprovals.collectAsState()
    val approvalMessage by viewModel.approvalMessage.collectAsState()
    var showApprovals by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(approvalMessage) {
        val message = approvalMessage ?: return@LaunchedEffect
        viewModel.clearApprovalMessage()
        snackbarHostState.showSnackbar(message)
    }
    LaunchedEffect(errorMessage) {
        val message = errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearError()
    }

    val visibleItems = remember(items, filter) { AlertsViewModel.filterItems(items, filter) }
    val groups = remember(visibleItems, rules) {
        InboxConversationGroups.group(visibleItems) { item -> AlertsViewModel.isHidden(item, rules) }
    }
    val nowMillis = remember(items) { System.currentTimeMillis() }
    val approvalNowMillis = remember(pendingApprovals) { System.currentTimeMillis() }

    DisposableEffect(viewModel) {
        viewModel.startPolling()
        onDispose { viewModel.stopPolling() }
    }

    var editingItem by remember { mutableStateOf<InboxItem?>(null) }
    var editingGroup by remember { mutableStateOf<InboxConversationGroup?>(null) }
    var editText by remember { mutableStateOf("") }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    // Interactuar (alerts-flow A3): one sheet at a time, always for one item.
    var interactingItem by remember { mutableStateOf<InboxItem?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alertas", style = AppTypography.appBarTitle, color = TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "Menú", tint = TextPrimary)
                    }
                },
                actions = {
                    if (pendingApprovals.isNotEmpty()) {
                        TextButton(onClick = { showApprovals = true }) {
                            Text("Solicitudes (${pendingApprovals.size})", color = TextPrimary)
                        }
                    }
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Actualizar", tint = TextPrimary)
                    }
                    IconButton(
                        onClick = { showClearAllConfirm = true },
                        enabled = items.isNotEmpty() && !isClearing,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_inbox_clear),
                            contentDescription = "Borrar todos los avisos",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateCard)
            )
        },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                androidx.compose.material3.Snackbar(
                    containerColor = SlateCard,
                    contentColor = TextPrimary,
                    shape = AppShapes.card
                ) {
                    Text(data.visuals.message, color = TextPrimary)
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
            Spacer(modifier = Modifier.height(AppSpacing.xs))
            FilterRow(selected = filter, onSelect = viewModel::setFilter)

            when {
                isLoading && items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = PrimaryIndigo)
                    }
                }
                groups.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = emptyMessage(filter),
                            color = TextSecondary,
                            style = AppTypography.bodySmall
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
                        contentPadding = PaddingValues(bottom = AppSpacing.xl)
                    ) {
                        items(groups, key = { it.conversationKey }) { group ->
                            if (group.conversationKey == InboxConversationGroups.SUMMARIES_KEY) {
                                SummariesCard(
                                    group = group,
                                    nowMillis = nowMillis,
                                    onOpen = { item -> viewModel.openAlert(item) },
                                )
                            } else if (group.conversationKey == InboxConversationGroups.PROMOTIONS_KEY) {
                                PromotionsCard(
                                    group = group,
                                    digest = digests[InboxConversationGroups.PROMOTIONS_KEY],
                                    isRequesting = InboxConversationGroups.PROMOTIONS_KEY in
                                        requestingDigests,
                                    nowMillis = nowMillis,
                                    onRequestDigest = { viewModel.requestPromotionsDigest() },
                                    onMarkAllHandled = { viewModel.markPromotionsHandled(group) }
                                )
                            } else if (group.count == 1 && !group.isGroup) {
                                val item = group.newestItem
                                InboxItemCard(
                                    item = item,
                                    nowMillis = nowMillis,
                                    canReply = viewModel.canReply(item),
                                    ruleMenu = ruleMenuFor(viewModel, item, group.conversationKey, rules),
                                    zone = zone,
                                    onOpen = { viewModel.openAlert(item) },
                                    onSendSuggestion = { viewModel.sendSuggestion(item) },
                                    onEdit = {
                                        editingItem = item
                                        editText = item.suggestedReply
                                    },
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(item.suggestedReply))
                                        Toast.makeText(
                                            context,
                                            "Sugerencia copiada",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    onHandled = { viewModel.markHandled(item) },
                                    onDelete = { viewModel.deleteNotice(item) },
                                    onRetry = { viewModel.retryAnalysis(item) },
                                    onAddToCalendar = {
                                        item.event?.let { event ->
                                            calendarViewModel.openAddEvent(
                                                CalendarEventBuilder.prefillFor(event)
                                            )
                                        }
                                    },
                                    onInteract = {
                                        interactingItem = item
                                        viewModel.refreshProjects()
                                    },
                                    onRetryInteraction = { viewModel.retryInteraction(item) },
                                    onCopyInteraction = { answer ->
                                        clipboard.setText(AnnotatedString(answer))
                                        Toast.makeText(
                                            context,
                                            "Respuesta copiada",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            } else {
                                val digest = digests[group.conversationKey]
                                ConversationCard(
                                    group = group,
                                    digest = digest,
                                    isRequesting = group.conversationKey in requestingDigests,
                                    canReply = viewModel.canReply(group),
                                    ruleMenu = ruleMenuFor(
                                        viewModel,
                                        group.newestItem,
                                        group.conversationKey,
                                        rules,
                                    ),
                                    nowMillis = nowMillis,
                                    zone = zone,
                                    onOpen = { viewModel.openAlert(group.newestItem) },
                                    onRequestDigest = { viewModel.requestDigest(group) },
                                    onSendSuggestion = { viewModel.sendGroupSuggestion(group) },
                                    onEdit = {
                                        editingGroup = group
                                        editText = group.suggestedReply(digest)
                                    },
                                    onCopy = {
                                        clipboard.setText(
                                            AnnotatedString(group.suggestedReply(digest))
                                        )
                                        Toast.makeText(
                                            context,
                                            "Sugerencia copiada",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    onMarkAllHandled = { viewModel.markGroupHandled(group) },
                                    onAddToCalendar = { item ->
                                        item.event?.let { event ->
                                            calendarViewModel.openAddEvent(
                                                CalendarEventBuilder.prefillFor(event)
                                            )
                                        }
                                    },
                                    onInteract = {
                                        interactingItem = group.newestItem
                                        viewModel.refreshProjects()
                                    },
                                    onRetryInteraction = {
                                        viewModel.retryInteraction(group.newestItem)
                                    },
                                    onCopyInteraction = { answer ->
                                        clipboard.setText(AnnotatedString(answer))
                                        Toast.makeText(
                                            context,
                                            "Respuesta copiada",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            containerColor = SlateCard,
            title = { Text("Borrar todos los avisos", color = TextPrimary) },
            text = {
                Text(
                    "Se borrarán en el teléfono y en el PC. No se puede deshacer.",
                    color = TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearAllConfirm = false
                        viewModel.clearAllNotices()
                    }
                ) {
                    Text("Borrar todos", color = StatusError)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("Cancelar", color = TextSecondary)
                }
            },
        )
    }

    editingItem?.let { item ->
        EditReplyDialog(
            text = editText,
            onTextChange = { editText = it },
            onConfirm = {
                viewModel.sendEdited(item, editText)
                editingItem = null
            },
            onDismiss = { editingItem = null }
        )
    }

    editingGroup?.let { group ->
        EditReplyDialog(
            text = editText,
            onTextChange = { editText = it },
            onConfirm = {
                viewModel.sendGroupEdited(group, editText)
                editingGroup = null
            },
            onDismiss = { editingGroup = null }
        )
    }

    AddEventSheet(
        state = addEvent,
        onDraftChange = calendarViewModel::updateDraft,
        onSave = {
            calendarViewModel.saveEvent { saved ->
                scope.launch {
                    snackbarHostState.showSnackbar("Evento guardado en ${saved.calendarName}")
                }
            }
        },
        onDismiss = calendarViewModel::closeAddEvent,
        zone = zone
    )

    interactingItem?.let { item ->
        val conversationKey = inboxConversationKey(item.app, item.conversation)
        val silenced = conversationKey in silencedConversations
        AgentInteractionSheet(
            projects = projects,
            silenced = silenced,
            onToggleSilence = {
                viewModel.setConversationSilenced(conversationKey, !silenced)
            },
            onOpen = { viewModel.openAlert(item) },
            onSend = { instruction, projectId ->
                viewModel.interact(item.id, instruction, projectId)
                interactingItem = null
            },
            onDismiss = { interactingItem = null }
        )
    }
    if (showApprovals) {
        ModalBottomSheet(
            onDismissRequest = { showApprovals = false },
            containerColor = SlateBg,
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(AppSpacing.screenPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
            ) {
                item { PendingApprovalsHeader(count = pendingApprovals.size) }
                items(pendingApprovals, key = { it.id }) { approval ->
                    PendingApprovalCard(
                        approval = approval,
                        isDeciding = approval.id in decidingApprovals,
                        nowMillis = approvalNowMillis,
                        onApprove = { viewModel.approveApproval(approval) },
                        onReject = { viewModel.rejectApproval(approval) },
                    )
                }
            }
        }
    }
}

/**
 * Interactuar sheet (alerts-flow A3): one owner instruction plus an optional
 * linked project. The agent works read-only in that project and the answer
 * lands on the card, so nothing leaves the phone from here except the request.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentInteractionSheet(
    projects: List<Project>,
    silenced: Boolean,
    onToggleSilence: () -> Unit,
    onOpen: () -> Unit,
    onSend: (instruction: String, projectId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var instruction by rememberSaveable { mutableStateOf("") }
    var selectedProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var dropdownExpanded by remember { mutableStateOf(false) }
    val selectedProject = projects.firstOrNull { it.id == selectedProjectId }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SlateCard,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text(
                text = "Interactuar",
                style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary,
            )
            Text(
                text = "El agente revisa la alerta y te responde aquí. Solo lee: no escribe archivos ni ejecuta comandos.",
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            TextButton(
                onClick = onOpen,
                contentPadding = PaddingValues(horizontal = AppSpacing.xs)
            ) {
                Text(
                    "Abrir el mensaje original",
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
            }

            OutlinedTextField(
                value = instruction,
                onValueChange = { instruction = it },
                label = { Text("¿Qué quieres que haga el agente?", style = AppTypography.bodySmall) },
                placeholder = {
                    Text(
                        "Ej.: revisa si esto afecta mis proyectos",
                        style = AppTypography.bodySmall,
                        color = TextSecondary,
                    )
                },
                minLines = 3,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = PrimaryIndigo,
                    unfocusedBorderColor = SlateBorder,
                    focusedContainerColor = SlateBg,
                    unfocusedContainerColor = SlateBg,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { dropdownExpanded = true },
                    border = BorderStroke(1.dp, SlateBorder),
                    shape = AppShapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Proyecto (opcional): ${selectedProject?.name ?: "Ninguno"}",
                        style = AppTypography.bodySmall,
                        color = TextPrimary,
                    )
                }
                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Ninguno", style = AppTypography.bodySmall, color = TextPrimary) },
                        onClick = {
                            dropdownExpanded = false
                            selectedProjectId = null
                        }
                    )
                    projects.forEach { project ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = project.name,
                                    style = AppTypography.bodySmall,
                                    color = TextPrimary,
                                )
                            },
                            onClick = {
                                dropdownExpanded = false
                                selectedProjectId = project.id
                            }
                        )
                    }
                }
            }

            Button(
                onClick = { onSend(instruction, selectedProjectId) },
                enabled = instruction.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                ),
                shape = AppShapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Enviar al agente", fontWeight = FontWeight.Bold)
            }

            // Polish round T1: the same "silence but read" action the card menu
            // offers, right where the owner is already looking at the chat.
            TextButton(
                onClick = onToggleSilence,
                contentPadding = PaddingValues(horizontal = AppSpacing.xs)
            ) {
                Text(
                    text = if (silenced) "Quitar silencio de la conversación" else "Silenciar esta conversación",
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
            }
            Text(
                text = if (silenced) {
                    "IDUPI ya no te avisa de este chat, pero lo sigue leyendo."
                } else {
                    "IDUPI seguirá leyendo el chat, pero dejará de avisarte."
                },
                style = AppTypography.labelSmall,
                color = TextSecondary
            )
        }
    }
}

/**
 * The agent's answer block on a card (alerts-flow A3): progress while running,
 * the answer with "Copiar" when done, a short error with "Reintentar" when the
 * job failed.
 */
@Composable
private fun AgentInteractionSection(
    interaction: InboxInteraction,
    onRetry: () -> Unit,
    onCopy: () -> Unit,
) {
    when (interaction.status) {
        InboxInteractionStatus.RUNNING -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                CircularProgressIndicator(
                    color = PrimaryIndigo,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "El agente está revisando…",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        InboxInteractionStatus.DONE -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AppShapes.small)
                    .background(SlateBg)
                    .border(1.dp, SlateBorder, AppShapes.small)
                    .padding(AppSpacing.md),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs),
            ) {
                Text(
                    text = interactionHeader(interaction),
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo,
                )
                SelectionContainer {
                    Text(
                        text = interaction.answer.ifBlank { "El agente no devolvió una respuesta." },
                        style = AppTypography.bodySmall,
                        color = TextPrimary,
                    )
                }
                if (interaction.answer.isNotBlank()) {
                    TextButton(
                        onClick = onCopy,
                        contentPadding = PaddingValues(horizontal = AppSpacing.xs),
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("Copiar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                    }
                }
            }
        }
        InboxInteractionStatus.FAILED -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
            ) {
                Text(
                    text = interaction.error?.takeIf { it.isNotBlank() }
                        ?: "No se pudo completar la interacción",
                    style = AppTypography.bodySmall,
                    color = StatusError,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRetry) {
                    Text("Reintentar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            }
        }
    }
}

@Composable
private fun EditReplyDialog(
    text: String,
    onTextChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Editar respuesta", color = TextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                minLines = 3,
                placeholder = { Text("Escribe tu respuesta", color = TextSecondary) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = PrimaryIndigo,
                    unfocusedBorderColor = SlateBorder,
                    focusedContainerColor = SlateBg,
                    unfocusedContainerColor = SlateBg
                ),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White
                )
            ) {
                Text("Enviar", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = TextSecondary)
            }
        },
        containerColor = SlateCard
    )
}

@Composable
private fun FilterRow(
    selected: InboxFilter,
    onSelect: (InboxFilter) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        InboxFilter.entries.forEach { filter ->
            val isSelected = filter == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) PrimaryIndigo else SlateCard)
                    .border(
                        1.dp,
                        if (isSelected) PrimaryIndigo else SlateBorder,
                        RoundedCornerShape(8.dp)
                    )
                    .clickable { onSelect(filter) }
                    .padding(vertical = AppSpacing.sm),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = filter.label,
                    color = if (isSelected) Color.White else TextSecondary,
                    style = AppTypography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Per-source rule menu (B3/B5): the owner can silence the app, the
 * conversation or the notification type, or mark any of them as important.
 * The old per-message silence action is gone.
 */
@Composable
private fun ConversationMenu(ruleMenu: AlertRuleMenuState) {
    var expanded by remember { mutableStateOf(false) }
    val typeLabel = InboxNotificationType.label(ruleMenu.type)
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "Opciones del chat",
                tint = TextSecondary
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            RuleMenuItem(
                text = if (ruleMenu.appSilenced) {
                    "Quitar silencio de la app"
                } else {
                    "Silenciar esta app"
                },
            ) {
                expanded = false
                ruleMenu.onSilenceApp()
            }
            RuleMenuItem(
                text = if (ruleMenu.conversationSilenced) {
                    "Quitar silencio de la conversación"
                } else {
                    "Silenciar esta conversación o grupo"
                },
            ) {
                expanded = false
                ruleMenu.onSilenceConversation()
            }
            RuleMenuItem(
                text = if (ruleMenu.typeSilenced) {
                    "Quitar silencio de $typeLabel"
                } else {
                    "Silenciar el tipo $typeLabel"
                },
            ) {
                expanded = false
                ruleMenu.onSilenceType()
            }
            RuleMenuItem(
                text = if (ruleMenu.appVip) {
                    "Quitar la app de Importantes"
                } else {
                    "Marcar la app como importante"
                },
            ) {
                expanded = false
                ruleMenu.onVipApp()
            }
            RuleMenuItem(
                text = if (ruleMenu.conversationVip) {
                    "Quitar la conversación de Importantes"
                } else {
                    "Marcar la conversación como importante"
                },
            ) {
                expanded = false
                ruleMenu.onVipConversation()
            }
            RuleMenuItem(
                text = if (ruleMenu.typeVip) {
                    "Quitar $typeLabel de Importantes"
                } else {
                    "Marcar $typeLabel como importante"
                },
            ) {
                expanded = false
                ruleMenu.onVipType()
            }
        }
    }
}

@Composable
private fun RuleMenuItem(text: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Text(text = text, style = AppTypography.bodySmall, color = TextPrimary)
        },
        onClick = onClick,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InboxItemCard(
    item: InboxItem,
    nowMillis: Long,
    canReply: Boolean,
    ruleMenu: AlertRuleMenuState,
    zone: ZoneId,
    onOpen: () -> Unit,
    onSendSuggestion: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onHandled: () -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
    onAddToCalendar: () -> Unit,
    onInteract: () -> Unit,
    onRetryInteraction: () -> Unit,
    onCopyInteraction: (String) -> Unit,
) {
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val isOpen = item.state == InboxItemState.OPEN
    val isHigh = item.importance == InboxImportance.HIGH

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        border = BorderStroke(
            width = if (isOpen && isHigh) 1.5.dp else 1.dp,
            color = if (isOpen && isHigh) StatusError else SlateBorder
        )
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                ) {
                    Text(
                        text = alertAppLabel(item.appLabel, item.app),
                        style = AppTypography.labelSmall,
                        color = PrimaryIndigo
                    )
                    if (item.category.isNotBlank()) {
                        Text(
                            text = "· ${item.category}",
                            style = AppTypography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = relativeTimeLabel(item, nowMillis),
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                    ConversationMenu(ruleMenu)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                Text(
                    text = item.sender.ifBlank { "Sin remitente" },
                    style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                ImportanceChip(item.importance)
            }

            when {
                isInboxItemAnalyzing(item) -> {
                    Text("Analizando…", style = AppTypography.bodySmall, color = TextSecondary)
                }
                isInboxItemFailed(item) -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        Text(
                            text = item.error?.takeIf { it.isNotBlank() }
                                ?: "No se pudo analizar el mensaje",
                            style = AppTypography.bodySmall,
                            color = StatusError,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRetry) {
                            Text("Reintentar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                        }
                    }
                }
                item.summary.isNotBlank() -> {
                    Text(item.summary, style = AppTypography.bodySmall, color = TextPrimary)
                }
            }

            if (item.text.isNotBlank()) {
                Text(
                    text = item.text,
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.text.length > EXPAND_THRESHOLD) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.align(Alignment.End),
                        contentPadding = PaddingValues(horizontal = AppSpacing.xs)
                    ) {
                        Text(
                            text = if (expanded) "Ver menos" else "Ver más",
                            style = AppTypography.labelSmall,
                            color = PrimaryIndigo
                        )
                    }
                }
            }

            if (item.suggestedReply.isNotBlank()) {
                SuggestedReplyBox(item.suggestedReply)
            }

            item.event?.let { event ->
                AlertEventSection(
                    event = event,
                    conflicts = item.eventConflicts,
                    zone = zone,
                    onAdd = onAddToCalendar
                )
            }

            item.interaction?.let { interaction ->
                AgentInteractionSection(
                    interaction = interaction,
                    onRetry = onRetryInteraction,
                    onCopy = { onCopyInteraction(interaction.answer) }
                )
            }

            if (isOpen) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                ) {
                    CompactOutlinedButton(
                        label = "Abrir",
                        onClick = onOpen,
                        contentColor = PrimaryIndigo
                    )
                    if (canReply) {
                        if (item.suggestedReply.isNotBlank()) {
                            Button(
                                onClick = onSendSuggestion,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryIndigo,
                                    contentColor = Color.White
                                ),
                                shape = AppShapes.small,
                                contentPadding = PaddingValues(
                                    horizontal = AppSpacing.md,
                                    vertical = AppSpacing.xs
                                )
                            ) {
                                Text("Enviar sugerencia", style = AppTypography.labelSmall)
                            }
                        }
                        CompactOutlinedButton(
                            label = "Editar y enviar",
                            onClick = onEdit,
                            contentColor = PrimaryIndigo
                        )
                    }
                    if (item.suggestedReply.isNotBlank()) {
                        CompactOutlinedButton(
                            label = "Copiar",
                            onClick = onCopy,
                            contentColor = TextPrimary
                        )
                    }
                    CompactOutlinedButton(
                        label = "Atendida",
                        onClick = onHandled,
                        contentColor = StatusConnected
                    )
                    CompactOutlinedButton(
                        label = "Borrar",
                        onClick = onDelete,
                        contentColor = StatusError
                    )
                    CompactOutlinedButton(
                        label = "Interactuar",
                        onClick = onInteract,
                        contentColor = PrimaryIndigo
                    )
                }
                if (!canReply) {
                    Text(
                        text = "Responde desde la app original",
                        style = AppTypography.labelSmall,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

/**
 * One chat with two or more unseen messages (inbox-management T4): a single
 * card with the conversation digest, the pending questions, the suggested
 * reply, the expandable message list and the bulk close action.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationCard(
    group: InboxConversationGroup,
    digest: InboxDigest?,
    isRequesting: Boolean,
    canReply: Boolean,
    ruleMenu: AlertRuleMenuState,
    nowMillis: Long,
    zone: ZoneId,
    onOpen: () -> Unit,
    onRequestDigest: () -> Unit,
    onSendSuggestion: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onMarkAllHandled: () -> Unit,
    onAddToCalendar: (InboxItem) -> Unit,
    onInteract: () -> Unit,
    onRetryInteraction: () -> Unit,
    onCopyInteraction: (String) -> Unit,
) {
    var expanded by rememberSaveable(group.conversationKey) { mutableStateOf(false) }
    val analyzing = isRequesting || digest?.status == InboxDigestStatus.ANALYZING
    val failed = digest?.status == InboxDigestStatus.FAILED
    val summary = group.summary(digest)
    val pending = digest?.pendingForOwner.orEmpty()
    val suggestedReply = group.suggestedReply(digest)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        border = BorderStroke(1.dp, SlateBorder)
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = alertAppLabel(group.appLabel, group.app),
                        style = AppTypography.labelSmall,
                        color = PrimaryIndigo
                    )
                    Text(
                        text = group.conversation.ifBlank { "Sin conversación" },
                        style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = relativeTimeLabel(group.newestAtMillis, nowMillis),
                        style = AppTypography.bodySmall,
                        color = TextSecondary
                    )
                    ConversationMenu(ruleMenu)
                }
            }

            Text(
                text = "${group.count} ${if (group.count == 1) "mensaje" else "mensajes"} sin ver",
                style = AppTypography.labelSmall,
                color = StatusWorking
            )

            when {
                analyzing -> {
                    Text("Resumiendo…", style = AppTypography.bodySmall, color = TextSecondary)
                }
                failed -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        Text(
                            text = digest?.error?.takeIf { it.isNotBlank() }
                                ?: "No se pudo resumir la conversación",
                            style = AppTypography.bodySmall,
                            color = StatusError,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRequestDigest) {
                            Text(
                                "Reintentar",
                                style = AppTypography.labelSmall,
                                color = PrimaryIndigo
                            )
                        }
                    }
                }
                summary.isNotBlank() -> {
                    Text(summary, style = AppTypography.bodySmall, color = TextPrimary)
                }
            }

            if (pending.isNotEmpty()) {
                Text(
                    text = "Pendiente para ti",
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
                pending.forEach { entry ->
                    Text(
                        text = "• $entry",
                        style = AppTypography.bodySmall,
                        color = TextPrimary
                    )
                }
            }

            if (summary.isBlank() && !analyzing && !failed && !group.isGroup) {
                TextButton(onClick = onRequestDigest) {
                    Text("Resumir", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            }

            val eventItems = group.items.filter { it.event != null }
            if (eventItems.isNotEmpty()) {
                Text(
                    text = "Eventos detectados",
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
                eventItems.forEach { item ->
                    item.event?.let { event ->
                        AlertEventSection(
                            event = event,
                            conflicts = item.eventConflicts,
                            zone = zone,
                            onAdd = { onAddToCalendar(item) }
                        )
                    }
                }
            }

            if (suggestedReply.isNotBlank()) {
                SuggestedReplyBox(suggestedReply)
            }

            group.newestItem.interaction?.let { interaction ->
                AgentInteractionSection(
                    interaction = interaction,
                    onRetry = onRetryInteraction,
                    onCopy = { onCopyInteraction(interaction.answer) }
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
            ) {
                CompactOutlinedButton(
                    label = "Abrir",
                    onClick = onOpen,
                    contentColor = PrimaryIndigo
                )
                if (group.isGroup) {
                    CompactOutlinedButton(
                        label = "Resumir ahora",
                        onClick = onRequestDigest,
                        contentColor = PrimaryIndigo
                    )
                }
                if (canReply && suggestedReply.isNotBlank()) {
                    Button(
                        onClick = onSendSuggestion,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = Color.White
                        ),
                        shape = AppShapes.small,
                        contentPadding = PaddingValues(
                            horizontal = AppSpacing.md,
                            vertical = AppSpacing.xs
                        )
                    ) {
                        Text("Enviar sugerencia", style = AppTypography.labelSmall)
                    }
                }
                if (canReply) {
                    CompactOutlinedButton(
                        label = "Editar y enviar",
                        onClick = onEdit,
                        contentColor = PrimaryIndigo
                    )
                }
                if (suggestedReply.isNotBlank()) {
                    CompactOutlinedButton(
                        label = "Copiar",
                        onClick = onCopy,
                        contentColor = TextPrimary
                    )
                }
                CompactOutlinedButton(
                    label = "Marcar todo atendido",
                    onClick = onMarkAllHandled,
                    contentColor = StatusConnected
                )
                CompactOutlinedButton(
                    label = "Interactuar",
                    onClick = onInteract,
                    contentColor = PrimaryIndigo
                )
            }
            if (!canReply) {
                Text(
                    text = "Responde desde la app original",
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
            }

            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = AppSpacing.xs)
            ) {
                Text(
                    text = if (expanded) "Ocultar mensajes" else "Ver mensajes",
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
            }

            if (expanded) {
                group.items.forEach { item ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = item.sender.ifBlank { "Sin remitente" },
                                style = AppTypography.labelSmall,
                                color = TextPrimary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = relativeTimeLabel(item, nowMillis),
                                style = AppTypography.labelSmall,
                                color = TextSecondary
                            )
                        }
                        Text(
                            text = item.text,
                            style = AppTypography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}

/**
 * One card for every notification hidden by a silence rule (B2/B3): app,
 * conversation or type. The pending list stays clean; the owner can still go
 * into the chat or read the latest line here.
 */
@Composable
private fun SummariesCard(
    group: InboxConversationGroup,
    nowMillis: Long,
    onOpen: (InboxItem) -> Unit,
) {
    var expanded by rememberSaveable(InboxConversationGroups.SUMMARIES_KEY) {
        mutableStateOf(false)
    }
    val conversations = group.items
        .groupBy { InboxConversationNormalizerKeys.key(it) }
        .values
        .map { items -> items.maxByOrNull(InboxConversationGroups::newestMillis) ?: items.first() }
        .sortedByDescending(InboxConversationGroups::newestMillis)
    val visible = if (expanded) conversations else conversations.take(3)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        border = BorderStroke(1.dp, SlateBorder),
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Text(
                text = "Resúmenes",
                style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary,
            )
            Text(
                text = if (group.count == 1) {
                    "1 aviso silenciado. No suena; queda aquí para que lo revises."
                } else {
                    "${group.count} avisos silenciados. No suenan; quedan aquí para que los revises."
                },
                style = AppTypography.bodySmall,
                color = TextSecondary,
            )
            visible.forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(item) }
                        .padding(vertical = AppSpacing.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${alertAppLabel(item.appLabel, item.app)} · ${
                                item.sender.ifBlank { item.conversation }
                            }",
                            style = AppTypography.labelSmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.stackSummary.ifBlank { item.text },
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = relativeTimeLabel(item, nowMillis),
                        style = AppTypography.labelSmall,
                        color = TextSecondary,
                    )
                }
            }
            if (conversations.size > 3) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = AppSpacing.xs),
                ) {
                    Text(
                        text = if (expanded) "Ver menos" else "Ver todos",
                        style = AppTypography.labelSmall,
                        color = PrimaryIndigo,
                    )
                }
            }
        }
    }
}

/** Local helper so this screen does not import the normalizer directly. */
private object InboxConversationNormalizerKeys {
    fun key(item: InboxItem): String = inboxConversationKey(item.app, item.conversation)
}

/**
 * One card for every open promotion (alerts-flow A2): count line, source app
 * chips, one on-demand digest with its bullet summary, the expandable list and
 * the bulk close. It has no reply buttons: promotions are read, never answered.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PromotionsCard(
    group: InboxConversationGroup,
    digest: InboxDigest?,
    isRequesting: Boolean,
    nowMillis: Long,
    onRequestDigest: () -> Unit,
    onMarkAllHandled: () -> Unit,
) {
    var expanded by rememberSaveable(InboxConversationGroups.PROMOTIONS_KEY) {
        mutableStateOf(false)
    }
    val analyzing = isRequesting || digest?.status == InboxDigestStatus.ANALYZING
    val failed = digest?.status == InboxDigestStatus.FAILED
    val summary = digest?.summary?.trim().orEmpty()
    val flags = digest?.pendingForOwner.orEmpty()
    // One chip per source app, named the way the owner knows it.
    val appLabels = group.items
        .distinctBy { it.app }
        .map { alertAppLabel(it.appLabel, it.app) }
    val stale = digest == null || digest.itemCount < group.count

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        border = BorderStroke(1.dp, SlateBorder)
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Column {
                Text(
                    text = "Promociones",
                    style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Text(
                    text = promotionsCountLabel(group.count, appLabels.size),
                    style = AppTypography.labelSmall,
                    color = StatusWorking
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)
            ) {
                appLabels.forEach { label ->
                    Box(
                        modifier = Modifier
                            .clip(AppShapes.pill)
                            .background(SlateBg)
                            .border(1.dp, SlateBorder, AppShapes.pill)
                            .padding(horizontal = AppSpacing.sm, vertical = AppSpacing.xxs)
                    ) {
                        Text(
                            text = label,
                            style = AppTypography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            when {
                analyzing -> {
                    Text("Resumiendo…", style = AppTypography.bodySmall, color = TextSecondary)
                }
                failed -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                    ) {
                        Text(
                            text = digest?.error?.takeIf { it.isNotBlank() }
                                ?: "No se pudo resumir las promociones",
                            style = AppTypography.bodySmall,
                            color = StatusError,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRequestDigest) {
                            Text(
                                "Reintentar",
                                style = AppTypography.labelSmall,
                                color = PrimaryIndigo
                            )
                        }
                    }
                }
                summary.isNotBlank() -> {
                    Text(summary, style = AppTypography.bodySmall, color = TextPrimary)
                }
            }

            if (flags.isNotEmpty()) {
                Text(
                    text = "Revisa:",
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
                flags.forEach { entry ->
                    Text(
                        text = "• $entry",
                        style = AppTypography.bodySmall,
                        color = TextPrimary
                    )
                }
            }

            if (!analyzing && !failed && (summary.isBlank() || stale)) {
                TextButton(onClick = onRequestDigest) {
                    Text("Resumir", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
            ) {
                CompactOutlinedButton(
                    label = if (expanded) "Ocultar" else "Ver todas",
                    onClick = { expanded = !expanded },
                    contentColor = PrimaryIndigo
                )
                CompactOutlinedButton(
                    label = "Marcar todo revisado",
                    onClick = onMarkAllHandled,
                    contentColor = StatusConnected
                )
            }

            if (expanded) {
                group.items.forEach { item ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = alertAppLabel(item.appLabel, item.app),
                                style = AppTypography.labelSmall,
                                color = PrimaryIndigo,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = relativeTimeLabel(item, nowMillis),
                                style = AppTypography.labelSmall,
                                color = TextSecondary
                            )
                        }
                        Text(
                            text = item.summary.ifBlank { item.text },
                            style = AppTypography.bodySmall,
                            color = TextSecondary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Alert event chip (phone-calendar T3): the extracted event, its conflict
 * warning and the only path to a write. Nothing is saved from here: the tap
 * opens the confirm sheet prefilled.
 */
@Composable
private fun AlertEventSection(
    event: InboxEvent,
    conflicts: List<InboxEventConflict>,
    zone: ZoneId,
    onAdd: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
    ) {
        Box(
            modifier = Modifier
                .clip(AppShapes.pill)
                .background(PrimaryIndigo.copy(alpha = 0.12f))
                .padding(horizontal = AppSpacing.md, vertical = AppSpacing.xxs)
        ) {
            Text(
                text = inboxEventChipLabel(event, zone),
                style = AppTypography.labelSmall,
                color = PrimaryIndigo
            )
        }
        inboxConflictLine(conflicts, zone)?.let { line ->
            Text(line, style = AppTypography.labelSmall, color = StatusWorking)
        }
        CompactOutlinedButton(
            label = "Agregar al calendario",
            onClick = onAdd,
            contentColor = PrimaryIndigo
        )
    }
}

@Composable
private fun SuggestedReplyBox(suggestedReply: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShapes.small)
            .background(SlateBg)
            .border(1.dp, SlateBorder, AppShapes.small)
            .padding(AppSpacing.md),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
    ) {
        Text("Respuesta sugerida", style = AppTypography.labelSmall, color = TextSecondary)
        Text(suggestedReply, style = AppTypography.bodySmall, color = TextPrimary)
    }
}

@Composable
private fun CompactOutlinedButton(
    label: String,
    onClick: () -> Unit,
    contentColor: Color
) {
    OutlinedButton(
        onClick = onClick,
        shape = AppShapes.small,
        border = BorderStroke(1.dp, SlateBorder),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = contentColor),
        contentPadding = PaddingValues(horizontal = AppSpacing.md, vertical = AppSpacing.xs)
    ) {
        Text(label, style = AppTypography.labelSmall)
    }
}

@Composable
private fun ImportanceChip(importance: String?) {
    val label = importanceLabel(importance) ?: return
    val color = when (importance) {
        InboxImportance.HIGH -> StatusError
        InboxImportance.MEDIUM -> StatusWorking
        else -> StatusConnected
    }
    Box(
        modifier = Modifier
            .clip(AppShapes.pill)
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = AppSpacing.sm, vertical = AppSpacing.xxs)
    ) {
        Text(label, style = AppTypography.labelSmall, color = color)
    }
}

private fun emptyMessage(filter: InboxFilter): String = when (filter) {
    InboxFilter.PENDING -> "No hay alertas pendientes"
    InboxFilter.IMPORTANT -> "No hay alertas importantes"
}

/**
 * Section header for the pending approvals (phone-approvals T4). It sits above
 * every alert card so the owner sees what is waiting for a decision first.
 */
@Composable
private fun PendingApprovalsHeader(count: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = ApprovalCardText.SECTION_TITLE,
                style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary
            )
            Box(
                modifier = Modifier
                    .clip(AppShapes.pill)
                    .background(StatusError.copy(alpha = 0.15f))
                    .padding(horizontal = AppSpacing.sm, vertical = AppSpacing.xxs)
            ) {
                Text(
                    text = if (count == 1) "1 espera" else "$count esperan",
                    style = AppTypography.labelSmall,
                    color = StatusError
                )
            }
        }
        Text(
            text = ApprovalCardText.SECTION_SUBTITLE,
            style = AppTypography.bodySmall,
            color = TextSecondary
        )
    }
}

/**
 * One pending approval with everything the owner needs to decide
 * (phone-approvals T4): what the phone would do, in which app, why, who asked,
 * how long is left, an expandable exact-command detail and Aprobar / Rechazar.
 * The row leaves the list as soon as the shared store drops the id, so a
 * decision taken anywhere removes it from here too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingApprovalCard(
    approval: PhoneApproval,
    isDeciding: Boolean,
    nowMillis: Long,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    var expanded by rememberSaveable(approval.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val appLabels = remember(context) { AppLabels.resolver(context) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SlateCard),
        shape = AppShapes.card,
        border = BorderStroke(1.5.dp, StatusError)
    ) {
        Column(
            modifier = Modifier
                .padding(AppSpacing.cardPadding)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Espera tu aprobación",
                    style = AppTypography.labelSmall,
                    color = StatusError
                )
                ApprovalCardText.timeLeftLine(approval.expiresAt, nowMillis)?.let { timeLeft ->
                    Text(
                        text = timeLeft,
                        style = AppTypography.labelSmall,
                        color = if (timeLeft == "vencida") StatusError else StatusWorking
                    )
                }
            }

            Text(
                text = ApprovalCardText.actionLine(approval, appLabels),
                style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary
            )

            ApprovalCardText.appLine(approval)?.let { appLine ->
                Text(appLine, style = AppTypography.bodySmall, color = PrimaryIndigo)
            }

            Text(
                text = ApprovalCardText.reasonLabel(approval),
                style = AppTypography.bodySmall,
                color = TextSecondary
            )
            ApprovalCardText.requestedByLine(approval)?.let { requestedBy ->
                Text(requestedBy, style = AppTypography.bodySmall, color = TextSecondary)
            }

            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = AppSpacing.xs)
            ) {
                Text(
                    text = if (expanded) ApprovalCardText.LABEL_HIDE_DETAIL
                    else ApprovalCardText.LABEL_SHOW_DETAIL,
                    style = AppTypography.labelSmall,
                    color = PrimaryIndigo
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.small)
                        .background(SlateBg)
                        .border(1.dp, SlateBorder, AppShapes.small)
                        .padding(AppSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)
                ) {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.xxs)) {
                            ApprovalCardText.detailLines(approval).forEach { line ->
                                Text(
                                    text = line,
                                    style = AppTypography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
            ) {
                Button(
                    onClick = onApprove,
                    enabled = !isDeciding,
                    shape = AppShapes.small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryIndigo,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(
                        horizontal = AppSpacing.md,
                        vertical = AppSpacing.xs
                    )
                ) {
                    Text(ApprovalCardText.LABEL_APPROVE, style = AppTypography.labelSmall)
                }
                OutlinedButton(
                    onClick = onReject,
                    enabled = !isDeciding,
                    shape = AppShapes.small,
                    border = BorderStroke(1.dp, SlateBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = StatusError),
                    contentPadding = PaddingValues(
                        horizontal = AppSpacing.md,
                        vertical = AppSpacing.xs
                    )
                ) {
                    Text(ApprovalCardText.LABEL_REJECT, style = AppTypography.labelSmall)
                }
                if (isDeciding) {
                    CircularProgressIndicator(
                        color = PrimaryIndigo,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/** Beyond this many characters the original text gets "Ver más". */
private const val EXPAND_THRESHOLD = 160
