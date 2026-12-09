package com.idupi.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.idupi.app.ui.icons.IdupiIcons
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.BuildConfig
import com.idupi.app.IduPiApp
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.connection.ConnectionStorage
import com.idupi.app.data.inbox.isInboxListenerEnabled
import com.idupi.app.data.phone.shell.phoneShellStatusLabel
import com.idupi.app.domain.model.MIN_READABLE_CONTRAST_RATIO
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.domain.model.contrastRatioArgb
import com.idupi.app.domain.model.isLowContrast
import com.idupi.app.domain.model.relativeLuminance
import com.idupi.app.ui.screens.settings.ACTIONS_CATEGORY_SUMMARY
import com.idupi.app.ui.screens.settings.AccountProviderKind
import com.idupi.app.ui.screens.settings.AccountsSection
import com.idupi.app.ui.screens.settings.AgentSettingsSection
import com.idupi.app.ui.screens.settings.COLORS_EXPANDED_ON_ENTRY
import com.idupi.app.ui.screens.settings.HELP_CATEGORY_SUMMARY
import com.idupi.app.ui.screens.settings.PC_SERVER_CATEGORY_SUMMARY
import com.idupi.app.ui.screens.settings.PcServerSection
import com.idupi.app.ui.screens.settings.SettingsCategoryRow
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.ui.screens.settings.SettingsRoute
import com.idupi.app.ui.screens.settings.SettingsSubScreen
import com.idupi.app.ui.screens.settings.accountsHubRows
import com.idupi.app.ui.screens.settings.agentSettingsSummary
import com.idupi.app.ui.screens.settings.accountsHubSummary
import com.idupi.app.ui.screens.settings.alertsSummary
import com.idupi.app.ui.screens.settings.appearanceSummary
import com.idupi.app.ui.screens.settings.back
import com.idupi.app.ui.screens.settings.calendarSummary
import com.idupi.app.ui.screens.settings.connectionSummary
import com.idupi.app.ui.screens.settings.healthSummary
import com.idupi.app.ui.screens.settings.nextColorsExpanded
import com.idupi.app.ui.screens.settings.phoneAssistantSummary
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
import com.idupi.app.ui.theme.ThemePalettes
import com.idupi.app.viewmodel.InboxSettingsViewModel
import com.idupi.app.viewmodel.MainViewModel
import com.idupi.app.viewmodel.CalendarSettingsViewModel
import com.idupi.app.viewmodel.FinanceSettingsViewModel
import com.idupi.app.viewmodel.HealthSettingsViewModel
import com.idupi.app.viewmodel.PhoneAgentSettingsViewModel
import com.idupi.app.viewmodel.PhoneShellViewModel
import com.idupi.app.viewmodel.XiaomiAccountViewModel
import java.util.Locale

/**
 * Ajustes (settings redesign T1): a short hub of categories that open their own
 * sub-screens inside the same SETTINGS destination. The app-level drawer and
 * BackHandler keep working; only an open sub-route consumes system back.
 */
@Composable
fun SettingsScreen(
    mainViewModel: MainViewModel,
    inboxViewModel: InboxSettingsViewModel,
    phoneAgentViewModel: PhoneAgentSettingsViewModel,
    phoneShellViewModel: PhoneShellViewModel,
    calendarViewModel: CalendarSettingsViewModel,
    healthViewModel: HealthSettingsViewModel,
    financeViewModel: FinanceSettingsViewModel,
    xiaomiViewModel: XiaomiAccountViewModel,
    onMenuClick: () -> Unit,
    onNavigateToConnection: () -> Unit,
    onNavigateToWelcome: () -> Unit,
    onNavigateToCommands: () -> Unit,
    onNavigateToHome: () -> Unit
) {
    val themeSettings by mainViewModel.themeSettings.collectAsState()
    val appSettings by mainViewModel.appSettings.collectAsState()
    val appSettingsOffline by mainViewModel.appSettingsOffline.collectAsState()
    val appSettingsError by mainViewModel.appSettingsError.collectAsState()
    val agentCatalogReadState by mainViewModel.agentCatalogReadState.collectAsState()
    val xiaomiState by xiaomiViewModel.state.collectAsState()

    val context = LocalContext.current
    val connectionStorage = remember { ConnectionStorage(context) }
    var savedProfile by remember { mutableStateOf(connectionStorage.getProfile()) }

    LaunchedEffect(Unit) {
        savedProfile = connectionStorage.getProfile()
    }

    // The route name is what rememberSaveable persists; fromName() tolerates a
    // stale or unknown value after a future route is renamed.
    var routeName by rememberSaveable { mutableStateOf(SettingsRoute.Hub.name) }
    val route = SettingsRoute.fromName(routeName)
    var pendingXiaomiSignIn by remember { mutableStateOf(false) }
    val goBack: () -> Unit = {
        back(route)?.let { routeName = it.name }
    }
    val openRoute: (SettingsRoute) -> Unit = { routeName = it.name }

    // Only sub-routes intercept system back. On the hub this handler is
    // disabled, so the app-level BackHandler keeps its current behaviour.
    BackHandler(enabled = route != SettingsRoute.Hub) { goBack() }

    when (route) {
        SettingsRoute.Hub -> SettingsHub(
            themeSettings = themeSettings,
            appSettings = appSettings,
            savedProfileName = savedProfile?.name,
            savedProfileHost = savedProfile?.let { "${it.host}:${it.port}" },
            inboxViewModel = inboxViewModel,
            phoneAgentViewModel = phoneAgentViewModel,
            phoneShellViewModel = phoneShellViewModel,
            calendarViewModel = calendarViewModel,
            healthViewModel = healthViewModel,
            financeViewModel = financeViewModel,
            xiaomiViewModel = xiaomiViewModel,
            onMenuClick = onMenuClick,
            onNavigateToConnection = onNavigateToConnection,
            onNavigateToCommands = onNavigateToCommands,
            onOpenRoute = openRoute,
        )
        SettingsRoute.PcServer -> SettingsSubScreen("Servidor del PC", onBack = goBack) {
            PcServerSection()
        }
        SettingsRoute.Appearance -> SettingsSubScreen("Apariencia", onBack = goBack) {
            AppearanceSection(
                settings = themeSettings,
                onModeSelect = { mainViewModel.setThemeMode(it) },
                onPresetSelect = { mainViewModel.setThemePreset(it) },
                onCustomColorsChange = { mainViewModel.setCustomThemeColors(it) }
            )
        }
        SettingsRoute.Agent -> SettingsSubScreen("Agente", onBack = goBack) {
            AgentSettingsSection(
                settings = appSettings,
                offline = appSettingsOffline,
                error = appSettingsError,
                catalogReadState = agentCatalogReadState,
                onModelSelect = mainViewModel::setAgentModel,
                onEffortSelect = mainViewModel::setAgentEffort,
                onTerminalSelect = mainViewModel::setTerminalAgent,
                onCatalogRetry = mainViewModel::retryAgentCatalog,
            )
        }
        SettingsRoute.Alerts -> SettingsSubScreen(
            title = "Alertas",
            onBack = goBack,
        ) {
            InboxAlertsSection(inboxViewModel, onOpenRoute = openRoute)
        }
        SettingsRoute.FollowedApps -> FollowedAppsScreen(inboxViewModel, onBack = goBack)
        SettingsRoute.SilencedChats -> SilencedChatsScreen(inboxViewModel, onBack = goBack)
        SettingsRoute.AlertAnalyst -> AlertAnalystScreen(inboxViewModel, onBack = goBack)
        SettingsRoute.CaptureStatus -> CaptureStatusScreen(inboxViewModel, onBack = goBack)
        SettingsRoute.PhoneAssistant -> SettingsSubScreen(
            title = "Asistente del teléfono",
            onBack = goBack,
        ) {
            PhoneAgentSection(phoneAgentViewModel, onNavigateToHome)
        }
        SettingsRoute.PhoneShell -> SettingsSubScreen(
            title = "Acceso avanzado del teléfono",
            onBack = goBack,
        ) {
            PhoneShellSection(phoneShellViewModel)
        }
        SettingsRoute.Calendar -> SettingsSubScreen("Calendario", onBack = goBack) {
            CalendarSection(calendarViewModel)
        }
        SettingsRoute.Health -> SettingsSubScreen("Salud", onBack = goBack) {
            HealthSection(healthViewModel)
        }
        SettingsRoute.Finance -> SettingsSubScreen("Finanzas", onBack = goBack) {
            FinanceSettingsSection(financeViewModel)
        }
        SettingsRoute.Accounts -> SettingsSubScreen("Cuentas", onBack = goBack) {
            // Agent-started PC links (T9) are discovered when Cuentas opens, so
            // the owner sees the state and the "Abrir inicio de sesión" button.
            LaunchedEffect(Unit) { xiaomiViewModel.refreshActiveLink() }
            AccountsSection(
                rows = accountsHubRows(
                    importedDevices = xiaomiState.importedDevices.size,
                    storedKeys = xiaomiState.storedKeys.byMac.size +
                        if (xiaomiState.storedKeys.defaultKey != null) 1 else 0,
                    lastImportAtMillis = xiaomiState.lastImportAtMillis,
                ),
                onOpenProvider = { openRoute(SettingsRoute.XiaomiAccount) },
                onConnect = { provider ->
                    if (provider == AccountProviderKind.XIAOMI) {
                        pendingXiaomiSignIn = true
                        openRoute(SettingsRoute.XiaomiAccount)
                    }
                },
                onReimport = { provider ->
                    if (provider == AccountProviderKind.XIAOMI) {
                        pendingXiaomiSignIn = true
                        openRoute(SettingsRoute.XiaomiAccount)
                    }
                },
                onRemove = { provider ->
                    if (provider == AccountProviderKind.XIAOMI) {
                        xiaomiViewModel.removeAllXiaomi()
                    }
                },
            )
        }
        SettingsRoute.XiaomiAccount -> SettingsSubScreen("Xiaomi", onBack = goBack) {
            XiaomiAccountSection(
                viewModel = xiaomiViewModel,
                autoStartSignIn = pendingXiaomiSignIn,
                onAutoStartConsumed = { pendingXiaomiSignIn = false },
            )
        }
        SettingsRoute.Actions -> SettingsSubScreen("Acciones y seguridad", onBack = goBack) {
            ActionsSection(
                onDiagnostics = {
                    Toast.makeText(context, "Conectado a: ${savedProfile?.host ?: "Ninguno"}", Toast.LENGTH_SHORT).show()
                },
                onClearCredentials = {
                    connectionStorage.clear()
                    // Persisted credentials are gone, but the in-memory client
                    // and the delivery poller would keep using the old host and
                    // token until the process restarted.
                    IduPiClientProvider.clear()
                    (context.applicationContext as? IduPiApp)?.stopDeliveryWatcher()
                    onNavigateToWelcome()
                }
            )
        }
    }
}

/**
 * Hub list: every category shows the state the owner would find inside it, so
 * most adjustments need no extra tap to diagnose.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHub(
    themeSettings: ThemeSettings,
    appSettings: AppSettings,
    savedProfileName: String?,
    savedProfileHost: String?,
    inboxViewModel: InboxSettingsViewModel,
    phoneAgentViewModel: PhoneAgentSettingsViewModel,
    phoneShellViewModel: PhoneShellViewModel,
    calendarViewModel: CalendarSettingsViewModel,
    healthViewModel: HealthSettingsViewModel,
    financeViewModel: FinanceSettingsViewModel,
    xiaomiViewModel: XiaomiAccountViewModel,
    onMenuClick: () -> Unit,
    onNavigateToConnection: () -> Unit,
    onNavigateToCommands: () -> Unit,
    onOpenRoute: (SettingsRoute) -> Unit,
) {
    val inboxSettings by inboxViewModel.inboxSettings.collectAsState()
    val phoneControlEnabled by phoneAgentViewModel.phoneControlEnabled.collectAsState()
    val pendingApprovals by phoneAgentViewModel.approvals.collectAsState()
    val phoneShellState by phoneShellViewModel.state.collectAsState()
    val calendarShareEnabled by calendarViewModel.shareEnabled.collectAsState()
    val calendarPermission by calendarViewModel.permission.collectAsState()
    val healthState by healthViewModel.state.collectAsState()
    val financeSettings by financeViewModel.financeSettings.collectAsState()
    val xiaomiState by xiaomiViewModel.state.collectAsState()
    val notificationAccess = rememberNotificationAccess()

    // The summary is read from the process-wide holder; this only refreshes it
    // when Ajustes opens (no connection is started by the read).
    LaunchedEffect(Unit) { if (EditionFeatures.phoneShell) phoneShellViewModel.refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ajustes", style = AppTypography.appBarTitle, color = TextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, "Menu", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateBg)
            )
        },
        containerColor = SlateBg
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(AppSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
        ) {
            SettingsCategoryRow(
                icon = IdupiIcons.Connection,
                title = "Conexión",
                summary = connectionSummary(savedProfileName, savedProfileHost),
                onClick = onNavigateToConnection,
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Terminal,
                title = "Servidor del PC",
                summary = PC_SERVER_CATEGORY_SUMMARY,
                onClick = { onOpenRoute(SettingsRoute.PcServer) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Appearance,
                title = "Apariencia",
                summary = appearanceSummary(themeSettings),
                onClick = { onOpenRoute(SettingsRoute.Appearance) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.PhoneAssistant,
                title = "Agente",
                summary = agentSettingsSummary(appSettings),
                onClick = { onOpenRoute(SettingsRoute.Agent) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Alerts,
                title = "Alertas",
                summary = alertsSummary(inboxSettings, notificationAccess),
                onClick = { onOpenRoute(SettingsRoute.Alerts) },
            )

            if (EditionFeatures.phoneControl) SettingsCategoryRow(
                icon = IdupiIcons.PhoneAssistant,
                title = "Asistente del teléfono",
                summary = phoneAssistantSummary(phoneControlEnabled, pendingApprovals.pending.size),
                onClick = { onOpenRoute(SettingsRoute.PhoneAssistant) },
            )

            if (EditionFeatures.phoneShell) SettingsCategoryRow(
                icon = IdupiIcons.PhoneShell,
                title = "Acceso avanzado del teléfono",
                summary = phoneShellStatusLabel(phoneShellState.stage),
                onClick = { onOpenRoute(SettingsRoute.PhoneShell) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Agenda,
                title = "Calendario",
                summary = calendarSummary(calendarShareEnabled, calendarPermission),
                onClick = { onOpenRoute(SettingsRoute.Calendar) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Health,
                title = "Salud",
                summary = healthSummary(healthState),
                onClick = { onOpenRoute(SettingsRoute.Health) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Finance,
                title = "Finanzas",
                summary = financeSummary(financeSettings.enabled),
                onClick = { onOpenRoute(SettingsRoute.Finance) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Accounts,
                title = "Cuentas",
                summary = accountsHubSummary(
                    accountsHubRows(
                        importedDevices = xiaomiState.importedDevices.size,
                        storedKeys = xiaomiState.storedKeys.byMac.size +
                            if (xiaomiState.storedKeys.defaultKey != null) 1 else 0,
                        lastImportAtMillis = xiaomiState.lastImportAtMillis,
                    ),
                ),
                onClick = { onOpenRoute(SettingsRoute.Accounts) },
            )

            SettingsCategoryRow(
                icon = IdupiIcons.Terminal,
                title = "Ayuda y comandos",
                summary = HELP_CATEGORY_SUMMARY,
                onClick = onNavigateToCommands,
            )

            AboutSection()

            SettingsCategoryRow(
                icon = IdupiIcons.Shield,
                title = "Acciones y seguridad",
                summary = ACTIONS_CATEGORY_SUMMARY,
                onClick = { onOpenRoute(SettingsRoute.Actions) },
            )

            Spacer(modifier = Modifier.height(AppSpacing.xxxl))
        }
    }
}

/**
 * Notification-listener access, re-read when the owner returns from the system
 * settings, exactly like the Alertas section does.
 */
@Composable
private fun rememberNotificationAccess(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(isInboxListenerEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = isInboxListenerEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return enabled
}

/**
 * Section body. The title is optional: on a sub-screen the top bar already
 * names the category, so the card block does not repeat it.
 */
@Composable
internal fun SettingsSection(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        if (title != null) {
            Text(title, style = AppTypography.titleSmall, color = TextSecondary)
        }
        content()
    }
}

/**
 * "Apariencia": dark/light/custom mode, the three accent presets and — in
 * custom mode — the colour editor behind a collapsible "Editar colores" row
 * (settings redesign T3). Every choice is persisted immediately (DataStore) and
 * applied app-wide by IDUPITheme; only the expansion is screen state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceSection(
    settings: ThemeSettings,
    onModeSelect: (ThemeMode) -> Unit,
    onPresetSelect: (ThemePreset) -> Unit,
    onCustomColorsChange: (ThemeColors) -> Unit
) {
    // Collapsed on entry even in Personalizado; survives rotation through
    // rememberSaveable, is forgotten when Apariencia closes, and is never
    // written to DataStore.
    var colorsExpanded by rememberSaveable { mutableStateOf(COLORS_EXPANDED_ON_ENTRY) }

    SettingsSection {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = SlateCard),
            shape = AppShapes.card
        ) {
            Column(
                modifier = Modifier.padding(AppSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.md)
            ) {
                Text("Modo", style = AppTypography.bodySmall, color = TextSecondary)
                ModeSelector(
                    selected = settings.mode,
                    onSelect = { newMode ->
                        colorsExpanded = nextColorsExpanded(
                            previousMode = settings.mode,
                            newMode = newMode,
                            expanded = colorsExpanded
                        )
                        onModeSelect(newMode)
                    }
                )

                when (settings.mode) {
                    ThemeMode.DARK, ThemeMode.LIGHT -> {
                        Text("Acento", style = AppTypography.bodySmall, color = TextSecondary)
                        PresetRow(selected = settings.preset, onSelect = onPresetSelect)
                    }
                    ThemeMode.CUSTOM -> {
                        ColorsEditorToggle(
                            colors = settings.custom,
                            expanded = colorsExpanded,
                            onToggle = { colorsExpanded = !colorsExpanded }
                        )
                        AnimatedVisibility(
                            visible = colorsExpanded,
                            enter = expandVertically(),
                            exit = shrinkVertically()
                        ) {
                            CustomColorsEditor(
                                colors = settings.custom,
                                onChange = onCustomColorsChange
                            )
                        }
                    }
                }

                Text(
                    text = appearanceSectionSummary(settings),
                    style = AppTypography.labelSmall,
                    color = TextSecondary
                )
            }
        }
    }
}

/**
 * "Editar colores" row (settings redesign T3): the four current custom colours
 * as a small preview and a chevron that rotates when the editor opens.
 */
@Composable
private fun ColorsEditorToggle(
    colors: ThemeColors,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        label = "colorsChevron"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Editar colores",
            style = AppTypography.bodyLarge,
            color = TextPrimary,
            modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
            listOf(
                colors.accentArgb,
                colors.backgroundArgb,
                colors.cardArgb,
                colors.textArgb
            ).forEach { argb ->
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(1.dp, SlateBorder, CircleShape)
                )
            }
        }
        Spacer(modifier = Modifier.width(AppSpacing.sm))
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = if (expanded) "Contraer colores" else "Expandir colores",
            tint = TextSecondary,
            modifier = Modifier.rotate(chevronRotation)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSelector(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit
) {
    val modes = listOf(
        ThemeMode.DARK to "Oscuro",
        ThemeMode.LIGHT to "Claro",
        ThemeMode.CUSTOM to "Personalizado"
    )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, (mode, label) ->
            SegmentedButton(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = PrimaryIndigo,
                    activeContentColor = MaterialTheme.colorScheme.onPrimary,
                    activeBorderColor = PrimaryIndigo,
                    inactiveContainerColor = SlateBg,
                    inactiveContentColor = TextSecondary,
                    inactiveBorderColor = SlateBorder
                ),
                icon = {},
                label = {
                    Text(
                        text = label,
                        style = AppTypography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PresetRow(
    selected: ThemePreset,
    onSelect: (ThemePreset) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
    ) {
        ThemePalettes.presets.forEach { option ->
            val isSelected = option.preset == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option.preset) },
                shape = AppShapes.chip,
                label = {
                    Text(
                        text = option.label,
                        style = AppTypography.labelSmall,
                        maxLines = 1
                    )
                },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(option.accent, option.secondary)
                                )
                            )
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = option.accent.copy(alpha = 0.16f),
                    selectedLabelColor = option.accent,
                    selectedLeadingIconColor = option.accent,
                    labelColor = TextSecondary
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = SlateBorder,
                    selectedBorderColor = option.accent.copy(alpha = 0.55f)
                )
            )
        }
    }
}

@Composable
private fun CustomColorsEditor(
    colors: ThemeColors,
    onChange: (ThemeColors) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.md)) {
        ColorField(
            label = "Acento",
            selectedArgb = colors.accentArgb,
            onSelect = { onChange(colors.copy(accentArgb = it)) }
        )
        ColorField(
            label = "Fondo",
            selectedArgb = colors.backgroundArgb,
            onSelect = { onChange(colors.copy(backgroundArgb = it)) }
        )
        ColorField(
            label = "Tarjeta",
            selectedArgb = colors.cardArgb,
            onSelect = { onChange(colors.copy(cardArgb = it)) }
        )
        ColorField(
            label = "Texto",
            selectedArgb = colors.textArgb,
            onSelect = { onChange(colors.copy(textArgb = it)) }
        )

        if (isLowContrast(colors.textArgb, colors.backgroundArgb)) {
            val ratio = contrastRatioArgb(colors.textArgb, colors.backgroundArgb)
            Text(
                text = "Contraste bajo: ${String.format(Locale.US, "%.1f", ratio)}:1 entre texto y fondo " +
                    "(mínimo ${MIN_READABLE_CONTRAST_RATIO.toInt()}:1). El texto puede quedar difícil de leer.",
                style = AppTypography.bodySmall,
                color = StatusError
            )
        }

        CustomThemePreview(colors)
    }
}

@Composable
private fun ColorField(
    label: String,
    selectedArgb: Int,
    onSelect: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)) {
        Text(label, style = AppTypography.bodySmall, color = TextPrimary)
        ThemePalettes.customSwatchArgb.chunked(6).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
            ) {
                row.forEach { argb ->
                    val isSelected = argb == selectedArgb
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) TextPrimary else SlateBorder,
                                shape = CircleShape
                            )
                            .clickable { onSelect(argb) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomThemePreview(colors: ThemeColors) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShapes.card)
            .background(Color(colors.backgroundArgb))
            .border(1.dp, Color(colors.cardArgb), AppShapes.card)
            .padding(AppSpacing.md),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sm)
    ) {
        Text("Vista previa", style = AppTypography.titleSmall, color = Color(colors.accentArgb))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AppShapes.small)
                .background(Color(colors.cardArgb))
                .padding(AppSpacing.md),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
        ) {
            Text(
                text = "Así se verá el texto de la app",
                style = AppTypography.bodyLarge,
                color = Color(colors.textArgb)
            )
            Text(
                text = "Texto secundario de ejemplo",
                style = AppTypography.bodySmall,
                color = Color(colors.textArgb).copy(alpha = 0.7f)
            )
        }
        Box(
            modifier = Modifier
                .clip(AppShapes.pill)
                .background(Color(colors.accentArgb))
                .padding(horizontal = AppSpacing.lg, vertical = AppSpacing.xs)
        ) {
            Text(
                text = "Acento",
                style = AppTypography.labelSmall,
                color = inkOn(colors.accentArgb)
            )
        }
    }
}

@Composable
private fun AboutSection() {
    SettingsSection("ACERCA DE") {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = SlateCard),
            shape = AppShapes.card
        ) {
            Column(modifier = Modifier.padding(AppSpacing.cardPadding)) {
                Text("IDUPI", style = AppTypography.titleMedium, color = TextPrimary)
                Text(
                    text = "Cliente Android · versión ${BuildConfig.VERSION_NAME}",
                    style = AppTypography.bodySmall,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun ActionsSection(
    onDiagnostics: () -> Unit,
    onClearCredentials: () -> Unit
) {
    SettingsSection {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = SlateCard),
            shape = AppShapes.card
        ) {
            Column(modifier = Modifier.padding(AppSpacing.cardPadding)) {
                Text(
                    text = "Ejecutar Autodiagnóstico",
                    style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    color = PrimaryIndigo,
                    modifier = Modifier.fillMaxWidth().clickable { onDiagnostics() }.padding(vertical = AppSpacing.sm)
                )
                Divider(color = SlateBorder)
                Text(
                    text = "Borrar Credenciales y Salir",
                    style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    color = StatusError,
                    modifier = Modifier.fillMaxWidth().clickable { onClearCredentials() }.padding(vertical = AppSpacing.sm)
                )
            }
        }
    }
}

private fun appearanceSectionSummary(settings: ThemeSettings): String = when (settings.mode) {
    ThemeMode.DARK -> "Oscuro · acento ${ThemePalettes.labelFor(settings.preset)}"
    ThemeMode.LIGHT -> "Claro · acento ${ThemePalettes.labelFor(settings.preset)}"
    ThemeMode.CUSTOM -> "Colores personalizados"
}

/** Black or white ink for a filled accent chip/button, by luminance. */
private fun inkOn(argb: Int): Color =
    if (relativeLuminance(argb) > 0.5) Color(0xFF0F172A) else Color.White
