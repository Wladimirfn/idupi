package com.idupi.app.ui.navigation

import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally

import androidx.lifecycle.viewmodel.compose.viewModel
import com.idupi.app.ui.screens.*
import com.idupi.app.ui.theme.*
import com.idupi.app.viewmodel.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class Screen(val title: String) {
    WELCOME("Bienvenido"),
    CONNECTION("Conexión"),
    DASHBOARD("Dashboard"),
    HOME("Hogar"),
    ALERTS("Alertas"),
    AGENDA("Agenda"),
    HEALTH("Salud"),
    PROJECTS("Proyectos"),
    TERMINALS("Terminales"),
    CONSOLE("Procesos"),
    PTY_TERMINAL("Terminal interactiva"),
    DELIVERIES("Entregas"),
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
    val calendarViewModel: CalendarViewModel = viewModel()
    val projectsViewModel: ProjectsViewModel = viewModel()
    val terminalsViewModel: TerminalsViewModel = viewModel()
    val consoleViewModel: ConsoleViewModel = viewModel()
    val ptyTerminalViewModel: PtyTerminalViewModel = viewModel()
    val remoteViewModel: RemoteScreenViewModel = viewModel()
    val deliveriesViewModel: DeliveriesViewModel = viewModel()
    val dashboardViewModel: DashboardViewModel = viewModel()
    val phoneDashboardViewModel: PhoneDashboardViewModel = viewModel()
    val homeViewModel: HomeViewModel = viewModel()

    // Drawer badge = open high-importance inbox items (phone-inbox T5). The
    // ViewModel publishes this while Alertas polls, so the badge is live.
    val unreadHighAlerts by alertsViewModel.unreadCount.collectAsState()

    // Interactive terminal target chosen from the Terminals screen. The
    // Terminals screen creates the PTY first and passes its id; null would
    // mean "create a new one" for callers that navigate directly.
    var ptyTerminalTargetId by remember { mutableStateOf<String?>(null) }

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
                                modifier = Modifier.width(300.dp)
                            ) {
                                Spacer(modifier = Modifier.height(8.dp))
                                
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "IDUPI",
                                        color = PrimaryIndigo,
                                        style = AppTypography.displayLarge
                                    )
                                    Text(
                                        text = "Cliente Conectado",
                                        color = TextPrimary,
                                        style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(StatusConnected)
                                        )
                                        Text(
                                            text = "Servidor PC conectado",
                                            color = StatusConnected,
                                            style = AppTypography.labelSmall
                                        )
                                    }
                                }

                                HorizontalDivider(color = SlateBorder, modifier = Modifier.padding(horizontal = 20.dp))
                                Spacer(modifier = Modifier.height(10.dp))

                                // Drawer destination order for the reshaped app:
                                // live terminals first, then the surfaces that
                                // replaced chat.
                                val navItems = listOf(
                                    Screen.TERMINALS to Icons.Default.Terminal,
                                    Screen.DELIVERIES to Icons.Default.FileDownload,
                                    Screen.CONSOLE to Icons.Default.List,
                                    Screen.DASHBOARD to Icons.Default.Dashboard,
                                    Screen.HOME to Icons.Default.Home,
                                    Screen.PROJECTS to Icons.Default.Folder,
                                    Screen.ALERTS to Icons.Default.Notifications,
                                    Screen.AGENDA to Icons.Default.CalendarMonth,
                                    Screen.HEALTH to Icons.Default.Favorite,
                                    Screen.REMOTE to Icons.AutoMirrored.Filled.ScreenShare,
                                    Screen.SETTINGS to Icons.Default.Settings
                                )

                                // The destination list scrolls: with Hogar added, Ajustes
                                // fell below the screen on a 6.8" phone at the owner's
                                // font size and the drawer could not reach it.
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                navItems.forEach { (screen, icon) ->
                                    val isSelected = targetScreen == screen
                                    val itemTextClr = if (isSelected) PrimaryIndigo else TextPrimary
                                    
                                    NavigationDrawerItem(
                                        icon = {
                                            Box {
                                                Icon(imageVector = icon, contentDescription = screen.title, tint = itemTextClr)
                                                if (screen == Screen.ALERTS && unreadHighAlerts > 0) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(8.dp)
                                                            .clip(RoundedCornerShape(4.dp))
                                                            .background(StatusError)
                                                            .align(Alignment.TopEnd)
                                                    )
                                                }
                                            }
                                        },
                                        label = { Text(screen.title, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium) },
                                        selected = isSelected,
                                        onClick = { navigateTo(screen) },
                                        colors = NavigationDrawerItemDefaults.colors(
                                            unselectedContainerColor = Color.Transparent,
                                            selectedContainerColor = PrimaryIndigo.copy(alpha = 0.15f),
                                            selectedIconColor = PrimaryIndigo,
                                            selectedTextColor = PrimaryIndigo,
                                            unselectedIconColor = TextSecondary,
                                            unselectedTextColor = TextPrimary
                                        ),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                                    )
                                }
                                }

                                Text(
                                    text = "IDUPI v${com.idupi.app.BuildConfig.VERSION_NAME}",
                                    color = TextSecondary.copy(alpha = 0.5f),
                                    style = AppTypography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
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
                            Screen.TERMINALS -> TerminalsScreen(
                                viewModel = terminalsViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } },
                                onOpenTerminal = { id ->
                                    ptyTerminalTargetId = id
                                    navigateTo(Screen.PTY_TERMINAL)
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
                            Screen.PROJECTS -> ProjectsScreen(
                                viewModel = projectsViewModel,
                                onMenuClick = { scope.launch { drawerState.open() } }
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
                            Screen.DELIVERIES -> DeliveriesScreen(
                                viewModel = deliveriesViewModel,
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
