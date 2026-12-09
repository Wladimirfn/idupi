package com.idupi.app.ui.navigation

import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.rememberScrollState

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally

import androidx.lifecycle.viewmodel.compose.viewModel
import com.idupi.app.R
import com.idupi.app.ui.icons.IdupiIcons
import com.idupi.app.ui.screens.*
import com.idupi.app.ui.screens.vehicle.VehicleScreen
import com.idupi.app.ui.theme.*
import com.idupi.app.viewmodel.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class Screen(val title: String) {
    WELCOME("Bienvenido"),
    CONNECTION("Conexión"),
    DASHBOARD("Dashboard"),
    HOME("Hogar"),
    VEHICLE("Vehículo"),
    ALERTS("Alertas"),
    AGENDA("Agenda"),
    HEALTH("Salud"),
    FINANCE("Finanzas"),
    PROJECTS("Proyectos"),
    TERMINALS("Terminales"),
    CONSOLE("Procesos"),
    PTY_TERMINAL("Terminal interactiva"),
    FOLLOW_TERMINAL("Seguir terminal"),
    DELIVERIES("Entregas"),
    UPDATES("Actualizaciones"),
    REMOTE("Escritorio Remoto"),
    SETTINGS("Ajustes"),
    COMMANDS("Comandos IDUPI")
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
fun AppNavigation() {
    val mainViewModel: MainViewModel = viewModel()
    val themeSettings by mainViewModel.themeSettings.collectAsState()
    val appColors = remember(themeSettings) { ThemePalettes.resolve(themeSettings) }

    var currentScreen by remember { mutableStateOf(Screen.TERMINALS) }
    var previousScreen by remember { mutableStateOf<Screen?>(null) }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val connectionViewModel: ConnectionViewModel = viewModel()
    val alertsViewModel: AlertsViewModel = viewModel()
    val inboxSettingsViewModel: InboxSettingsViewModel = viewModel()
    val phoneAgentSettingsViewModel: PhoneAgentSettingsViewModel = viewModel()
    val phoneShellViewModel: PhoneShellViewModel = viewModel()
    val calendarSettingsViewModel: CalendarSettingsViewModel = viewModel()
    val healthSettingsViewModel: HealthSettingsViewModel = viewModel()
    val xiaomiAccountViewModel: XiaomiAccountViewModel = viewModel()
    val healthSaludViewModel: HealthSaludViewModel = viewModel()
    val financeViewModel: FinanceViewModel = viewModel()
    val financeSettingsViewModel: FinanceSettingsViewModel = viewModel()
    val calendarViewModel: CalendarViewModel = viewModel()
    val projectsViewModel: ProjectsViewModel = viewModel()
    val terminalsViewModel: TerminalsViewModel = viewModel()
    val consoleViewModel: ConsoleViewModel = viewModel()
    val ptyTerminalViewModel: PtyTerminalViewModel = viewModel()
    val terminalFollowViewModel: TerminalFollowViewModel = viewModel()
    val remoteViewModel: RemoteScreenViewModel = viewModel()
    val deliveriesViewModel: DeliveriesViewModel = viewModel()
    val updatesViewModel: UpdatesViewModel = viewModel()
    val dashboardViewModel: DashboardViewModel = viewModel()
    val phoneDashboardViewModel: PhoneDashboardViewModel = viewModel()
    val homeViewModel: HomeViewModel = viewModel()
    val vehicleViewModel: VehicleViewModel = viewModel()

    // Drawer badge = open high-importance inbox items (phone-inbox T5). The
    // ViewModel publishes this while Alertas polls, so the badge is live.
    val unreadHighAlerts by alertsViewModel.unreadCount.collectAsState()
    val serverStatus by mainViewModel.status.collectAsState()

    // Updates inbox (updates-inbox T5, S7/S8): pull only, never push. The
    // app-scoped watcher polls every 15 min so the drawer entry can appear with
    // its count before the owner opens the screen; the screen itself polls
    // every 60 s while visible.
    val updatesCount by updatesViewModel.count.collectAsState()
    DisposableEffect(updatesViewModel) {
        updatesViewModel.startWatching()
        onDispose { updatesViewModel.stopWatching() }
    }

    // Interactive terminal target chosen from the Terminals screen. The
    // Terminals screen creates the PTY first and passes its id; null would
    // mean "create a new one" for callers that navigate directly.
    var ptyTerminalTargetId by remember { mutableStateOf<String?>(null) }

    // Round 2: the chat-style follow view's target. Opening the full xterm from
    // the follow view sets [ptyTerminalTargetId] above.
    var followTerminalTargetId by remember { mutableStateOf<String?>(null) }

    // G2: a project opened from the bubble carries its PTY id; set the target
    // before the screen effect below routes to PTY_TERMINAL.
    val requestedPtyId by AppNavigationIntents.pendingPtyId.collectAsState()
    LaunchedEffect(requestedPtyId) {
        val id = requestedPtyId ?: return@LaunchedEffect
        AppNavigationIntents.clearPtyId()
        ptyTerminalTargetId = id
    }

    // Notification taps arrive before/after Compose starts; MainActivity parks
    // the requested screen here and this effect routes to it once.
    val requestedScreen by AppNavigationIntents.pending.collectAsState()
    LaunchedEffect(requestedScreen) {
        val target = requestedScreen ?: return@LaunchedEffect
        AppNavigationIntents.clear()
        previousScreen = currentScreen
        currentScreen = target
    }

    // Central error surface: every ViewModel's errorMessage is observed here and
    // shown via a single shared snackbar, instead of wiring it in each screen.
    val snackbarHostState = remember { SnackbarHostState() }
    ObserveViewModelError(mainViewModel.errorMessage, snackbarHostState, mainViewModel::clearError)
    ObserveViewModelError(
        connectionViewModel.errorMessage,
        snackbarHostState,
        connectionViewModel::clearError,
        visible = currentScreen == Screen.CONNECTION,
    )
    ObserveViewModelError(
        alertsViewModel.errorMessage,
        snackbarHostState,
        alertsViewModel::clearError,
        visible = currentScreen == Screen.ALERTS,
    )
    ObserveViewModelError(
        projectsViewModel.errorMessage,
        snackbarHostState,
        projectsViewModel::clearError,
        visible = currentScreen == Screen.PROJECTS,
    )
    ObserveViewModelError(
        terminalsViewModel.errorMessage,
        snackbarHostState,
        terminalsViewModel::clearError,
        visible = currentScreen == Screen.TERMINALS,
    )
    ObserveViewModelError(
        consoleViewModel.errorMessage,
        snackbarHostState,
        consoleViewModel::clearError,
        visible = currentScreen == Screen.CONSOLE,
    )
    ObserveViewModelError(
        deliveriesViewModel.errorMessage,
        snackbarHostState,
        deliveriesViewModel::clearError,
        visible = currentScreen == Screen.DELIVERIES,
    )

    // Manejo de BackButton del sistema
    androidx.activity.compose.BackHandler(enabled = drawerState.isOpen || currentScreen != Screen.TERMINALS) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else if (currentScreen == Screen.CONNECTION) {
            currentScreen = previousScreen ?: Screen.WELCOME
        } else if (currentScreen == Screen.PTY_TERMINAL) {
            // Back leaves the PTY running on the PC; return to its launcher.
            currentScreen = Screen.TERMINALS
        } else if (currentScreen == Screen.FOLLOW_TERMINAL) {
            // Back leaves the terminal running on the PC; return to the list.
            currentScreen = Screen.TERMINALS
        } else if (currentScreen == Screen.COMMANDS) {
            // The command reference is reached from Ajustes, so Back returns there.
            currentScreen = Screen.SETTINGS
        } else if (currentScreen != Screen.TERMINALS && currentScreen != Screen.WELCOME) {
            currentScreen = Screen.TERMINALS
        }
    }

    val navigateTo = { newScreen: Screen ->
        previousScreen = currentScreen
        currentScreen = newScreen
        scope.launch { drawerState.close() }
    }

    IDUPITheme(colors = appColors) {
        Box(modifier = Modifier.fillMaxSize()) {
        androidx.compose.animation.AnimatedContent(
            targetState = currentScreen,
            transitionSpec = {
                (fadeIn() + slideInHorizontally { width -> width / 4 }) togetherWith
                        (fadeOut() + slideOutHorizontally { width -> -width / 4 })
            },
            label = "screen_transition"
        ) { targetScreen ->
            when (targetScreen) {
                Screen.WELCOME -> WelcomeScreen(
                    onEnterDemo = {
                        mainViewModel.refreshStatus()
                        navigateTo(Screen.TERMINALS)
                    },
                    onConfigureConnection = {
                        navigateTo(Screen.CONNECTION)
                    }
                )
                Screen.CONNECTION -> ConnectionScreen(
                    viewModel = connectionViewModel,
                    onBack = { currentScreen = previousScreen ?: Screen.WELCOME },
                    onContinue = {
                        mainViewModel.refreshStatus()
                        navigateTo(Screen.TERMINALS)
                    }
                )
                else -> {
                    ModalNavigationDrawer(
                        drawerState = drawerState,
                        // Swipe-to-open hijacked ordinary horizontal drags
                        // (terminal pan, chip rows, lists). Every screen has a
                        // menu button, so the drawer opens only from it; once
                        // open, swiping still closes it.
                        gesturesEnabled = drawerState.isOpen,
                        drawerContent = {
                            ModalDrawerSheet(
                                drawerContainerColor = SlateCard,
                                drawerContentColor = TextPrimary,
                                modifier = Modifier.width(304.dp)
                            ) {
                                Spacer(modifier = Modifier.height(10.dp))

                                val pcOnline = serverStatus?.connected == true
                                val statusColor = if (pcOnline) StatusConnected else TextSecondary
                                val statusLabel = when {
                                    pcOnline -> serverStatus?.pcName?.takeIf { it.isNotBlank() }?.let { "$it · En línea" } ?: "Servidor PC conectado"
                                    else -> "Modo local · Sin enlace PC"
                                }
                                val brandShape = RoundedCornerShape(14.dp)

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(brandShape)
                                            .background(
                                                Brush.linearGradient(
                                                    colors = listOf(PrimaryIndigo, AccentPurple)
                                                )
                                            )
                                            .border(1.dp, Color.White.copy(alpha = 0.22f), brandShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.idupi_mark),
                                            contentDescription = "IDUPI",
                                            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimary),
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "IDUPI",
                                            color = TextPrimary,
                                            style = AppTypography.displayLarge.copy(fontSize = 24.sp)
                                        )
                                        Row(
                                            modifier = Modifier
                                                .clip(AppShapes.pill)
                                                .background(statusColor.copy(alpha = 0.14f))
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(statusColor)
                                            )
                                            Text(
                                                text = statusLabel,
                                                color = statusColor,
                                                style = AppTypography.labelSmall
                                            )
                                        }
                                    }
                                }

                                HorizontalDivider(color = SlateBorder, modifier = Modifier.padding(horizontal = 20.dp))
                                Spacer(modifier = Modifier.height(8.dp))

                                // Grouped drawer destinations using IDUPI's bespoke soul-icons family.
                                // Actualizaciones only exists while something is new or broken
                                // (S8: "nothing shows when everything is current").
                                val workspaceItems = buildList {
                                    add(Screen.TERMINALS to IdupiIcons.Terminal)
                                    if (updatesCount > 0) {
                                        add(Screen.UPDATES to Icons.Default.SystemUpdate)
                                    }
                                    add(Screen.DELIVERIES to IdupiIcons.Deliveries)
                                    add(Screen.CONSOLE to IdupiIcons.Processes)
                                    add(Screen.DASHBOARD to IdupiIcons.Dashboard)
                                    add(Screen.PROJECTS to IdupiIcons.Projects)
                                    add(Screen.REMOTE to IdupiIcons.Remote)
                                }
                                val navSections: List<Pair<String, List<Pair<Screen, ImageVector>>>> = listOf(
                                    "Espacio de trabajo" to workspaceItems,
                                    "Vida y entorno" to listOf(
                                        Screen.ALERTS to IdupiIcons.Alerts,
                                        Screen.VEHICLE to IdupiIcons.Vehicle,
                                        Screen.HOME to IdupiIcons.Home,
                                        Screen.AGENDA to IdupiIcons.Agenda,
                                        Screen.HEALTH to IdupiIcons.Health,
                                        Screen.FINANCE to IdupiIcons.Finance,
                                    ),
                                    "Sistema" to listOf(
                                        Screen.SETTINGS to IdupiIcons.Settings,
                                    ),
                                )

                                // The destination list scrolls: with Hogar added, Ajustes
                                // fell below the screen on a 6.8" phone at the owner's
                                // font size and the drawer could not reach it.
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    navSections.forEachIndexed { sectionIndex, (sectionTitle, items) ->
                                        if (sectionIndex > 0) {
                                            Spacer(modifier = Modifier.height(8.dp))
                                        }
                                        Text(
                                            text = sectionTitle.uppercase(),
                                            color = TextSecondary.copy(alpha = 0.72f),
                                            style = AppTypography.labelSmall.copy(letterSpacing = 0.8.sp),
                                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp)
                                        )
                                        items.forEach { (screen, icon) ->
                                            val isSelected = targetScreen == screen
                                            val iconTint = if (isSelected) PrimaryIndigo else TextSecondary
                                            val iconBg = if (isSelected) AccentSoft else Color.Transparent

                                            NavigationDrawerItem(
                                                icon = {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(32.dp)
                                                            .clip(RoundedCornerShape(9.dp))
                                                            .background(iconBg),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            imageVector = icon,
                                                            contentDescription = screen.title,
                                                            tint = iconTint,
                                                            modifier = Modifier.size(20.dp)
                                                        )
                                                        if (screen == Screen.ALERTS && unreadHighAlerts > 0) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(8.dp)
                                                                    .clip(CircleShape)
                                                                    .background(StatusError)
                                                                    .align(Alignment.TopEnd)
                                                            )
                                                        }
                                                    }
                                                },
                                                label = {
                                                    Text(
                                                        text = if (screen == Screen.UPDATES) {
                                                            "${screen.title} ($updatesCount)"
                                                        } else {
                                                            screen.title
                                                        },
                                                        style = AppTypography.bodyLarge.copy(
                                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                                        )
                                                    )
                                                },
                                                selected = isSelected,
                                                onClick = { navigateTo(screen) },
                                                shape = AppShapes.button,
                                                colors = NavigationDrawerItemDefaults.colors(
                                                    unselectedContainerColor = Color.Transparent,
                                                    selectedContainerColor = AccentSoft,
                                                    selectedIconColor = PrimaryIndigo,
                                                    selectedTextColor = PrimaryIndigo,
                                                    unselectedIconColor = TextSecondary,
                                                    unselectedTextColor = TextPrimary
                                                ),
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }

                                HorizontalDivider(color = SlateBorder.copy(alpha = 0.6f), modifier = Modifier.padding(horizontal = 20.dp))
                                Text(
                                    text = "IDUPI v${com.idupi.app.BuildConfig.VERSION_NAME} · Local-First",
                                    color = TextSecondary.copy(alpha = 0.65f),
                                    style = AppTypography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                                )
                            }
                        }
                    ) {
                        when (targetScreen) {
                            Screen.DASHBOARD -> DashboardScreen(
                                mainViewModel = mainViewModel,
                                viewModel = dashboardViewModel,
                                phoneViewModel = phoneDashboardViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.HOME -> HomeScreen(
                                viewModel = homeViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.VEHICLE -> VehicleScreen(
                                viewModel = vehicleViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.TERMINALS -> TerminalsScreen(
                                viewModel = terminalsViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } },
                                onOpenTerminal = { id ->
                                    followTerminalTargetId = id
                                    navigateTo(Screen.FOLLOW_TERMINAL)
                                }
                            )
                            Screen.ALERTS -> AlertsScreen(
                                viewModel = alertsViewModel,
                                calendarViewModel = calendarViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.AGENDA -> AgendaScreen(
                                viewModel = calendarViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.HEALTH -> HealthSaludScreen(
                                viewModel = healthSaludViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.FINANCE -> FinanceScreen(
                                viewModel = financeViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.PROJECTS -> ProjectsScreen(
                                viewModel = projectsViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } },
                                onOpenTerminal = { id ->
                                    ptyTerminalTargetId = id
                                    navigateTo(Screen.PTY_TERMINAL)
                                }
                            )
                            Screen.CONSOLE -> ConsoleScreen(
                                viewModel = consoleViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.PTY_TERMINAL -> PtyTerminalScreen(
                                viewModel = ptyTerminalViewModel,
                                ptyId = ptyTerminalTargetId,
                                onBack = { currentScreen = Screen.TERMINALS }
                            )
                            Screen.FOLLOW_TERMINAL -> {
                                val followId = followTerminalTargetId
                                if (followId != null) {
                                    val ptys by terminalsViewModel.ptys.collectAsState()
                                    TerminalFollowScreen(
                                        viewModel = terminalFollowViewModel,
                                        ptyId = followId,
                                        pty = ptys.firstOrNull { it.id == followId },
                                        onBack = { currentScreen = Screen.TERMINALS },
                                        onOpenFullTerminal = { id ->
                                            ptyTerminalTargetId = id
                                            navigateTo(Screen.PTY_TERMINAL)
                                        },
                                    )
                                }
                            }
                            Screen.DELIVERIES -> DeliveriesScreen(
                                viewModel = deliveriesViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.UPDATES -> UpdatesScreen(
                                viewModel = updatesViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.REMOTE -> RemoteScreen(
                                viewModel = remoteViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
                            )
                            Screen.SETTINGS -> SettingsScreen(
                                mainViewModel = mainViewModel,
                                inboxViewModel = inboxSettingsViewModel,
                                phoneAgentViewModel = phoneAgentSettingsViewModel,
                                phoneShellViewModel = phoneShellViewModel,
                                calendarViewModel = calendarSettingsViewModel,
                                healthViewModel = healthSettingsViewModel,
                                financeViewModel = financeSettingsViewModel,
                                xiaomiViewModel = xiaomiAccountViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } },
                                onNavigateToConnection = { navigateTo(Screen.CONNECTION) },
                                onNavigateToWelcome = { navigateTo(Screen.WELCOME) },
                                onNavigateToCommands = { navigateTo(Screen.COMMANDS) },
                                onNavigateToHome = { navigateTo(Screen.HOME) }
                            )
                            Screen.COMMANDS -> CommandsScreen(
                                onBack = { currentScreen = Screen.SETTINGS }
                            )
                            else -> {}
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(AppSpacing.lg)
        ) { data ->
            Snackbar(
                modifier = Modifier.clip(AppShapes.card),
                containerColor = SlateCard,
                contentColor = TextPrimary,
                shape = AppShapes.card
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sm)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(StatusError)
                    )
                    Text(text = data.visuals.message, color = TextPrimary)
                }
            }
        }
        }
    }
}

/**
 * Observes a ViewModel's error stream and shows it only while its own screen
 * is visible (polish round T7). Navigating away cancels the snackbar and
 * clears the error, so a 401 raised by Proyectos no longer follows the owner
 * into Hogar or Ajustes.
 */
@Composable
private fun ObserveViewModelError(
    errorMessage: StateFlow<String?>,
    snackbarHostState: SnackbarHostState,
    onShown: () -> Unit,
    visible: Boolean = true,
) {
    val error by errorMessage.collectAsState()
    LaunchedEffect(error, visible) {
        val message = error ?: return@LaunchedEffect
        if (!visible) {
            onShown()
            return@LaunchedEffect
        }
        try {
            snackbarHostState.showSnackbar(message = message)
        } finally {
            onShown()
        }
    }
}
