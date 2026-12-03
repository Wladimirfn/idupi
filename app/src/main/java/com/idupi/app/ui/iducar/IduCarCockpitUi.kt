package com.idupi.app.ui.iducar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.CarWebApp
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.IduCarBubbleEdge
import com.idupi.app.data.vehicle.IduCarBubbleGeometry
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.IduCarNativeNavTarget
import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource
import com.idupi.app.data.vehicle.IduCarThemeMode
import com.idupi.app.data.vehicle.IduCarWebAppIconMap
import com.idupi.app.data.vehicle.obd.ObdState
import com.idupi.app.data.vehicle.VideoConsent
import com.idupi.app.data.vehicle.VideoConsentPurpose
import com.idupi.app.data.vehicle.MaintenanceStatus
import com.idupi.app.data.vehicle.VehicleGarageState
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleProfile
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal enum class CockpitTab {
    COCKPIT,
    APPS,
    WEB,
    ALERTS,
    HOME,
}

internal data class CockpitPalette(
    val bg: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val accentSecondary: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
)

internal fun cockpitPalette(nightMode: Boolean): CockpitPalette = if (nightMode) {
    CockpitPalette(
        bg = Color(0xFF060912),
        surface = Color(0xFF101727),
        surfaceElevated = Color(0xFF172238),
        border = Color(0xFF26334D),
        textPrimary = Color(0xFFF8FAFC),
        textSecondary = Color(0xFF94A3B8),
        accent = Color(0xFF6366F1),
        accentSecondary = Color(0xFF38BDF8),
        success = Color(0xFF10B981),
        warning = Color(0xFFF59E0B),
        danger = Color(0xFFEF4444),
    )
} else {
    CockpitPalette(
        bg = Color(0xFFEFF3F8),
        surface = Color(0xFFFFFFFF),
        surfaceElevated = Color(0xFFF8FAFC),
        border = Color(0xFFCBD5E1),
        textPrimary = Color(0xFF0F172A),
        textSecondary = Color(0xFF475569),
        accent = Color(0xFF4F46E5),
        accentSecondary = Color(0xFF0284C7),
        success = Color(0xFF059669),
        warning = Color(0xFFD97706),
        danger = Color(0xFFDC2626),
    )
}

/**
 * Visual focus ring for D-pad/rotary navigation. Relies on the focus
 * interactions emitted by `clickable`/Material buttons; drawing the border in
 * the same modifier chain keeps it clipped to the control's shape.
 */
@Composable
internal fun Modifier.carFocusRing(
    interactionSource: MutableInteractionSource,
    shape: Shape,
    color: Color,
    width: Dp = 2.dp,
): Modifier {
    val focused by interactionSource.collectIsFocusedAsState()
    return if (focused) border(width, color, shape) else this
}

@Composable
internal fun IduCarCockpitScreen(
    garage: VehicleGarageState,
    groups: List<CarAlertGroup>,
    remoteReplyableKeys: Set<String>?,
    filteredNoiseCount: Int,
    bridgeStatusLabel: String?,
    bridgeConnected: Boolean,
    projectedCarDisplay: Boolean,
    drivingState: IduCarDrivingState,
    signalBus: IduCarSignalBus,
    gpsSpeedPermissionGranted: Boolean,
    obdState: ObdState?,
    themeMode: IduCarThemeMode,
    nightMode: Boolean,
    videoAccess: VideoAccess,
    activeConsent: VideoConsent?,
    webMediaState: WebMediaState,
    webApps: List<CarWebApp>,
    currentWebApp: CarWebApp?,
    pendingWebUrl: String?,
    launcherEnabled: Boolean,
    installedApps: List<CarQuickApp>,
    voiceState: CockpitVoiceState,
    liveTranscript: String,
    statusBanner: String,
    learningSteeringKey: Boolean,
    activeTab: CockpitTab,
    isRecording: Boolean,
    replyTarget: PendingVoiceReply?,
    homeDevices: List<LanDevice>,
    homeFeedback: String?,
    onSelectTab: (CockpitTab) -> Unit,
    onVoiceOrbClick: () -> Unit,
    onReadSummary: () -> Unit,
    onToggleRecorder: () -> Unit,
    onVehicleStatus: () -> Unit,
    onReadAlert: (CarAlertGroup) -> Unit,
    onVoiceReplyAlert: (CarAlertGroup) -> Unit,
    onDismissAlert: (CarAlertGroup) -> Unit,
    onDismissAllAlerts: () -> Unit,
    onLaunchQuickApp: (CarQuickApp) -> Unit,
    onTogglePinApp: (CarQuickApp) -> Unit,
    onRefreshApps: () -> Unit,
    onOpenMainApp: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onOpenHomeSettings: () -> Unit,
    onToggleLearnKey: () -> Unit,
    onCycleThemeMode: () -> Unit,
    onConsumePendingWebUrl: () -> Unit,
    onSignVideoConsent: (VideoConsentPurpose, String) -> Unit,
    onWebMediaStateChanged: (WebMediaState) -> Unit,
    onWebControllerChanged: (IduCarWebMediaController?) -> Unit,
    onAddCurrentSite: (String) -> Unit,
    onOpenWebApp: (CarWebApp) -> Unit,
    onRemoveCustomWebApp: (String) -> Unit,
    onOpenNativeNavigation: (IduCarNativeNavTarget) -> Unit,
    onEnterImmersive: () -> Unit,
    onExitImmersive: () -> Unit,
    onImmersiveBubblePositionChanged: (IduCarBubbleEdge, Float) -> Unit,
    onWebMediaToggle: () -> Unit,
    onWebMediaSeek: (Long) -> Unit,
    onWebMediaNext: () -> Unit,
    onWebMediaPrevious: () -> Unit,
    onRunLanAction: (LanDevice, LanAction) -> Unit,
    onExit: () -> Unit,
) {
    val palette = remember(nightMode) {
        cockpitPalette(nightMode)
    }
    val vehicle = garage.activeVehicle
    val todayIso = remember { LocalDate.now().toString() }
    val maintenanceStatus = remember(vehicle, garage.records, todayIso) {
        vehicle?.let { VehicleMaintenancePolicy.overallStatus(it, garage.records, todayIso) }
            ?: MaintenanceStatus.OK
    }

    // Give the D-pad/rotary a starting point on the car surface. The phone
    // keeps its previous behaviour (no forced focus).
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(projectedCarDisplay) {
        if (projectedCarDisplay) {
            runCatching { initialFocus.requestFocus() }
        }
    }

    var clockText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(10_000L)
        }
    }

    val immersive = projectedCarDisplay &&
        activeTab == CockpitTab.WEB &&
        garage.iduCarConfig.immersiveWeb
    var immersiveChromeVisible by remember { mutableStateOf(false) }
    var consentSheetVisible by remember { mutableStateOf(false) }
    var recentBanner by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(statusBanner, immersive) {
        if (immersive &&
            statusBanner.isNotBlank() &&
            statusBanner != IduCarCockpitHost.IDLE_STATUS_BANNER
        ) {
            recentBanner = statusBanner
            delay(4_000L)
            recentBanner = null
        }
    }
    val voiceToast = when (voiceState) {
        CockpitVoiceState.LISTENING ->
            if (liveTranscript.isBlank()) "Escuchando…" else "Escuchando: $liveTranscript"
        CockpitVoiceState.THINKING -> "Pensando…"
        CockpitVoiceState.SPEAKING -> "Hablando…"
        CockpitVoiceState.IDLE -> null
    }
    val immersiveToast = voiceToast ?: recentBanner

    Surface(modifier = Modifier.fillMaxSize(), color = palette.bg) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // Supports both 800x480 mdpi (480dp) and 800x480 hdpi (533x320dp) Suzuki head units.
            val compactHeight = maxHeight < 500.dp
            val compactWidth = maxWidth < 680.dp
            val railWidth = if (compactHeight || compactWidth) 68.dp else 80.dp
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .width(if (immersive) 0.dp else railWidth)
                        .fillMaxHeight(),
                ) {
                    if (!immersive) {
                        CockpitLeftRail(
                            palette = palette,
                            activeTab = activeTab,
                            alertsCount = groups.size,
                            quickApps = if (projectedCarDisplay) emptyList() else garage.iduCarConfig.quickApps,
                            currentWebApp = currentWebApp,
                            projectedCarDisplay = projectedCarDisplay,
                            compact = compactHeight || compactWidth,
                            initialFocusRequester = initialFocus,
                            onSelectTab = onSelectTab,
                            onLaunchQuickApp = onLaunchQuickApp,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(
                            horizontal = if (immersive) 0.dp else if (compactWidth) 8.dp else 14.dp,
                            vertical = if (immersive) 0.dp else if (compactHeight) 6.dp else 12.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(
                        if (immersive) 0.dp else if (compactHeight) 6.dp else 12.dp,
                    ),
                ) {
                    val topBarContent: @Composable () -> Unit = {
                        CockpitTopBar(
                            palette = palette,
                            clockText = clockText,
                            vehicle = vehicle,
                            maintenanceStatus = maintenanceStatus,
                            config = garage.iduCarConfig,
                            bridgeStatusLabel = bridgeStatusLabel,
                            bridgeConnected = bridgeConnected,
                            projectedCarDisplay = projectedCarDisplay,
                            drivingState = drivingState,
                            themeMode = themeMode,
                            learningSteeringKey = learningSteeringKey,
                            compact = compactWidth,
                            onToggleLearnKey = onToggleLearnKey,
                            onCycleThemeMode = onCycleThemeMode,
                            onExit = onExit,
                        )
                    }
                    if (projectedCarDisplay) {
                        // Keep the top bar slot in the Column even when hidden so
                        // the WebView below keeps its composition identity while
                        // entering/leaving immersive mode.
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (immersive) 0.dp else 56.dp),
                        ) {
                            if (!immersive) topBarContent()
                        }
                    } else {
                        topBarContent()
                    }

                    if (learningSteeringKey && !immersive) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.warning.copy(alpha = 0.2f))
                                .border(1.5.dp, palette.warning, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "MODO APRENDIZAJE: Presiona el botón de voz del volante (Atrás cancela).",
                                color = palette.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = if (compactWidth) 12.sp else 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        // Projection keeps the WebView composed on every tab so
                        // page audio continues across tab switches. The phone
                        // keeps its on-demand web panel.
                        if (projectedCarDisplay || activeTab == CockpitTab.WEB) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(if (activeTab == CockpitTab.WEB) 1f else 0f),
                            ) {
                                IduCarParkedWebPanel(
                                    modifier = Modifier.fillMaxSize(),
                                    palette = palette,
                                    compact = compactHeight || compactWidth,
                                    projectedCarDisplay = projectedCarDisplay,
                                    videoAccess = videoAccess,
                                    activeConsent = activeConsent,
                                    webMediaState = webMediaState,
                                    pendingWebUrl = pendingWebUrl,
                                    onConsumePendingWebUrl = onConsumePendingWebUrl,
                                    onSignVideoConsent = onSignVideoConsent,
                                    onWebMediaStateChanged = onWebMediaStateChanged,
                                    onWebControllerChanged = onWebControllerChanged,
                                    onAddCurrentSite = onAddCurrentSite,
                                    immersive = immersive,
                                    chromeOverlayVisible = immersiveChromeVisible,
                                    onEnterImmersive = onEnterImmersive,
                                    onConsentSheetVisibilityChanged = { visible ->
                                        consentSheetVisible = visible
                                    },
                                    onMediaToggle = onWebMediaToggle,
                                    onMediaSeek = onWebMediaSeek,
                                    onMediaNext = onWebMediaNext,
                                    onMediaPrevious = onWebMediaPrevious,
                                )
                            }
                        }

                        if (activeTab != CockpitTab.WEB) {
                            when (activeTab) {
                                CockpitTab.COCKPIT -> Row(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 14.dp),
                                ) {
                                    VoiceCoreStage(
                                        modifier = Modifier
                                            .weight(1.05f)
                                            .fillMaxHeight(),
                                        palette = palette,
                                        voiceState = voiceState,
                                        liveTranscript = liveTranscript,
                                        statusBanner = statusBanner,
                                        isRecording = isRecording,
                                        replyTarget = replyTarget,
                                        compact = compactHeight || compactWidth,
                                        projectedCarDisplay = projectedCarDisplay,
                                        onOrbClick = onVoiceOrbClick,
                                        onReadSummary = onReadSummary,
                                        onToggleRecorder = onToggleRecorder,
                                        onVehicleStatus = onVehicleStatus,
                                    )
                                    if (projectedCarDisplay && !immersive) {
                                        // Projected only: the gauge sits above the
                                        // alerts, so the voice orb keeps its size.
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                            verticalArrangement = Arrangement.spacedBy(
                                                if (compactHeight) 6.dp else 10.dp,
                                            ),
                                        ) {
                                            IduCarSpeedometer(
                                                bus = signalBus,
                                                palette = palette,
                                                gpsPermissionGranted = gpsSpeedPermissionGranted,
                                                obdState = obdState,
                                                compact = compactHeight || compactWidth,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            AlertsPanel(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxWidth(),
                                                palette = palette,
                                                groups = groups,
                                                remoteReplyableKeys = remoteReplyableKeys,
                                                filteredNoiseCount = filteredNoiseCount,
                                                compact = compactHeight || compactWidth,
                                                projectedCarDisplay = projectedCarDisplay,
                                                onReadAlert = onReadAlert,
                                                onVoiceReplyAlert = onVoiceReplyAlert,
                                                onDismissAlert = onDismissAlert,
                                                onDismissAll = onDismissAllAlerts,
                                            )
                                        }
                                    } else {
                                        AlertsPanel(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                            palette = palette,
                                            groups = groups,
                                            remoteReplyableKeys = remoteReplyableKeys,
                                            filteredNoiseCount = filteredNoiseCount,
                                            compact = compactHeight || compactWidth,
                                            projectedCarDisplay = projectedCarDisplay,
                                            onReadAlert = onReadAlert,
                                            onVoiceReplyAlert = onVoiceReplyAlert,
                                            onDismissAlert = onDismissAlert,
                                            onDismissAll = onDismissAllAlerts,
                                        )
                                    }
                                }

                                CockpitTab.APPS -> if (projectedCarDisplay) {
                                    IduCarWebAppsPanel(
                                        modifier = Modifier.fillMaxSize(),
                                        palette = palette,
                                        apps = webApps,
                                        compact = compactHeight || compactWidth,
                                        onOpenApp = onOpenWebApp,
                                        onRemoveCustomApp = onRemoveCustomWebApp,
                                        onOpenNativeNavigation = onOpenNativeNavigation,
                                    )
                                } else {
                                    IduCarAppDrawerPanel(
                                        modifier = Modifier.fillMaxSize(),
                                        palette = palette,
                                        installedApps = installedApps,
                                        pinnedPackages = garage.iduCarConfig.quickApps.map { it.packageName }.toSet(),
                                        launcherEnabled = launcherEnabled,
                                        compact = compactHeight || compactWidth,
                                        onLaunchApp = onLaunchQuickApp,
                                        onTogglePinApp = onTogglePinApp,
                                        onRefreshApps = onRefreshApps,
                                        onOpenMainApp = onOpenMainApp,
                                        onOpenAndroidSettings = onOpenAndroidSettings,
                                        onOpenHomeSettings = onOpenHomeSettings,
                                    )
                                }

                                CockpitTab.ALERTS -> AlertsPanel(
                                    modifier = Modifier.fillMaxSize(),
                                    palette = palette,
                                    groups = groups,
                                    remoteReplyableKeys = remoteReplyableKeys,
                                    filteredNoiseCount = filteredNoiseCount,
                                    compact = false,
                                    projectedCarDisplay = projectedCarDisplay,
                                    onReadAlert = onReadAlert,
                                    onVoiceReplyAlert = onVoiceReplyAlert,
                                    onDismissAlert = onDismissAlert,
                                    onDismissAll = onDismissAllAlerts,
                                )

                                CockpitTab.HOME -> CarHomeControlPanel(
                                    modifier = Modifier.fillMaxSize(),
                                    palette = palette,
                                    devices = homeDevices,
                                    feedback = homeFeedback,
                                    projectedCarDisplay = projectedCarDisplay,
                                    onRunAction = onRunLanAction,
                                )

                                CockpitTab.WEB -> Unit
                            }
                        }
                    }
                }
            }

            if (immersive && !consentSheetVisible) {
                val density = LocalDensity.current
                val containerWidthPx = with(density) { maxWidth.toPx() }
                val containerHeightPx = with(density) { maxHeight.toPx() }
                ImmersiveBubble(
                    containerWidthPx = containerWidthPx,
                    containerHeightPx = containerHeightPx,
                    palette = palette,
                    app = currentWebApp,
                    playing = webMediaState.playing,
                    chromeVisible = immersiveChromeVisible,
                    edge = garage.iduCarConfig.immersiveBubbleEdge,
                    yFraction = garage.iduCarConfig.immersiveBubbleYFraction,
                    onPositionChanged = onImmersiveBubblePositionChanged,
                    onExit = onExitImmersive,
                    onToggleMedia = onWebMediaToggle,
                    onToggleChrome = {
                        immersiveChromeVisible = !immersiveChromeVisible
                    },
                )
                if (!immersiveToast.isNullOrBlank()) {
                    ImmersiveToast(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(
                                top = if (immersiveChromeVisible) 64.dp else 8.dp,
                                start = 8.dp,
                            ),
                        palette = palette,
                        text = immersiveToast,
                        compact = compactWidth,
                    )
                }
            }
        }
    }
}

/**
 * Translucent floating bubble (T4i). Collapsed: one 56 dp circle with the
 * current web app icon and a play/pause dot. A tap expands it to the
 * [Salir] [play/pause] [chrome] row; four seconds after the last interaction it
 * collapses again. Dragging snaps it to the nearest side edge on release, and
 * only then is the edge + vertical fraction persisted.
 */
@Composable
private fun ImmersiveBubble(
    containerWidthPx: Float,
    containerHeightPx: Float,
    palette: CockpitPalette,
    app: CarWebApp?,
    playing: Boolean,
    chromeVisible: Boolean,
    edge: IduCarBubbleEdge,
    yFraction: Float,
    onPositionChanged: (IduCarBubbleEdge, Float) -> Unit,
    onExit: () -> Unit,
    onToggleMedia: () -> Unit,
    onToggleChrome: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var interactionAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(expanded, interactionAt) {
        if (expanded) {
            delay(4_000L)
            expanded = false
        }
    }

    var bubbleSize by remember { mutableStateOf(IntSize.Zero) }
    var dragX by remember { mutableStateOf<Float?>(null) }
    var dragY by remember { mutableStateOf<Float?>(null) }
    // The persisted position arrives asynchronously after a drag; once it does,
    // drop the local copy and let the config drive the position again.
    LaunchedEffect(edge, yFraction) {
        dragX = null
        dragY = null
    }

    val density = LocalDensity.current
    val fallbackSizePx = with(density) { 56.dp.toPx() }
    val bubbleWidthPx = bubbleSize.width.takeIf { it > 0 }?.toFloat() ?: fallbackSizePx
    val bubbleHeightPx = bubbleSize.height.takeIf { it > 0 }?.toFloat() ?: fallbackSizePx
    val x = dragX ?: IduCarBubbleGeometry.edgeToX(edge, containerWidthPx, bubbleWidthPx)
    val y = dragY ?: IduCarBubbleGeometry.fractionToY(yFraction, containerHeightPx, bubbleHeightPx)

    val latestX by rememberUpdatedState(x)
    val latestY by rememberUpdatedState(y)
    val latestWidth by rememberUpdatedState(bubbleWidthPx)
    val latestHeight by rememberUpdatedState(bubbleHeightPx)

    val appIcon = rememberWebAppIcon(app, sizePx = 96)
    val bubbleAlpha by animateFloatAsState(
        targetValue = if (expanded) 0.85f else 0.55f,
        animationSpec = tween(durationMillis = 180),
        label = "bubbleAlpha",
    )
    val shape = if (expanded) RoundedCornerShape(30.dp) else CircleShape
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .onSizeChanged { bubbleSize = it }
            .alpha(bubbleAlpha)
            .clip(shape)
            .background(if (expanded) palette.surface else palette.surfaceElevated)
            .border(1.dp, palette.border, shape)
            .pointerInput(containerWidthPx, containerHeightPx) {
                detectDragGestures(
                    onDragStart = {
                        expanded = false
                        interactionAt = System.currentTimeMillis()
                        dragX = latestX
                        dragY = latestY
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        dragX = IduCarBubbleGeometry.clampX(
                            (dragX ?: latestX) + amount.x,
                            containerWidthPx,
                            latestWidth,
                        )
                        dragY = IduCarBubbleGeometry.clampY(
                            (dragY ?: latestY) + amount.y,
                            containerHeightPx,
                            latestHeight,
                        )
                    },
                    onDragEnd = {
                        val finalX = dragX ?: latestX
                        val finalY = dragY ?: latestY
                        val snapped = IduCarBubbleGeometry.snapEdge(
                            finalX + latestWidth / 2f,
                            containerWidthPx,
                        )
                        dragX = IduCarBubbleGeometry.edgeToX(
                            snapped,
                            containerWidthPx,
                            latestWidth,
                        )
                        dragY = finalY
                        onPositionChanged(
                            snapped,
                            IduCarBubbleGeometry.yToFraction(
                                finalY,
                                containerHeightPx,
                                latestHeight,
                            ),
                        )
                    },
                    onDragCancel = {
                        dragX = null
                        dragY = null
                    },
                )
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                if (!expanded) {
                    expanded = true
                    interactionAt = System.currentTimeMillis()
                }
            },
    ) {
        if (!expanded) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (appIcon != null) {
                    Image(
                        bitmap = appIcon,
                        contentDescription = app?.label ?: "Apps web",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp)),
                    )
                } else {
                    Icon(
                        Icons.Default.Public,
                        contentDescription = app?.label ?: "Apps web",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(palette.surfaceElevated)
                        .border(1.dp, palette.border, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (playing) "Reproduciendo" else "En pausa",
                        tint = if (playing) palette.success else palette.textSecondary,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier
                        .height(56.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(palette.danger.copy(alpha = 0.18f))
                        .consumeTap {
                            interactionAt = System.currentTimeMillis()
                            onExit()
                        }
                        .semantics {
                            role = Role.Button
                            onClick(label = "Salir") {
                                onExit()
                                true
                            }
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = palette.danger,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Salir",
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(
                    onClick = {
                        interactionAt = System.currentTimeMillis()
                        onToggleMedia()
                    },
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(palette.accent),
                ) {
                    Icon(
                        if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Reproducir o pausar",
                        tint = Color.White,
                    )
                }
                IconButton(
                    onClick = {
                        interactionAt = System.currentTimeMillis()
                        onToggleChrome()
                    },
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(
                            if (chromeVisible) {
                                palette.accentSecondary.copy(alpha = 0.25f)
                            } else {
                                palette.surfaceElevated
                            },
                        ),
                ) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = "Mostrar u ocultar controles",
                        tint = palette.textPrimary,
                    )
                }
            }
        }
    }
}

/**
 * Consumes the whole tap (down to up) so the release cannot be delivered again
 * to the top bar that appears under the exit control (T4i/d).
 */
private fun Modifier.consumeTap(onTap: () -> Unit): Modifier =
    pointerInput(onTap) {
        detectTapGestures(onTap = { onTap() })
    }

@Composable
private fun ImmersiveToast(
    modifier: Modifier,
    palette: CockpitPalette,
    text: String,
    compact: Boolean,
) {
    Text(
        text = text,
        color = palette.textPrimary,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .widthIn(max = if (compact) 250.dp else 420.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface.copy(alpha = 0.85f))
            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/**
 * Speed during driving, from the signal bus (GPS now, OBD in A2, car sensors
 * when Android Auto reports them). The number is smoothed for ~250 ms; a
 * once-a-second tick only drops the value when no new sample arrives, so the
 * bus does not need to publish anything to age a reading out.
 */
@Composable
private fun IduCarSpeedometer(
    bus: IduCarSignalBus,
    palette: CockpitPalette,
    gpsPermissionGranted: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    obdState: ObdState? = null,
) {
    val snapshot by bus.snapshot.collectAsState()
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMillis = System.currentTimeMillis()
        }
    }
    val reading = snapshot.fresh(IduCarSignal.SPEED_KMH, nowMillis)
    val animatedKmh by animateFloatAsState(
        targetValue = reading?.value ?: 0f,
        animationSpec = tween(durationMillis = 250),
        label = "speedKmh",
    )
    // A2 polls only the signals the cockpit is showing.
    DisposableEffect(bus) {
        bus.want(IduCarSignal.SPEED_KMH)
        onDispose { bus.unwant(IduCarSignal.SPEED_KMH) }
    }

    val sourceTag = when (reading?.source) {
        IduCarSignalSource.GPS -> "GPS" to palette.accentSecondary
        IduCarSignalSource.OBD -> "OBD" to palette.accent
        IduCarSignalSource.CAR -> "AUTO" to palette.success
        null -> null
    }
    val cardShape = RoundedCornerShape(if (compact) 12.dp else 16.dp)
    Row(
        modifier = modifier
            .heightIn(min = if (compact) 46.dp else 56.dp)
            .clip(cardShape)
            .background(palette.surface)
            .border(1.dp, palette.border, cardShape)
            .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        Text(
            text = if (reading == null) "—" else animatedKmh.roundToInt().toString(),
            color = palette.textPrimary,
            fontSize = if (compact) 30.sp else 38.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = "km/h",
                color = palette.textSecondary,
                fontSize = if (compact) 10.sp else 12.sp,
                maxLines = 1,
            )
            if (sourceTag != null) {
                Text(
                    text = sourceTag.first,
                    color = sourceTag.second,
                    fontSize = if (compact) 10.sp else 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        if (reading == null) {
            Text(
                text = if (gpsPermissionGranted) {
                    "Esperando GPS"
                } else {
                    "Activa la velocidad por GPS en el teléfono"
                },
                color = palette.textSecondary,
                fontSize = if (compact) 10.sp else 11.sp,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (obdState != null) {
            val on = obdState is ObdState.On
            val badgeColor = if (on) palette.success else palette.warning
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor.copy(alpha = 0.16f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(badgeColor),
                )
                Text(
                    text = "OBD",
                    color = palette.textPrimary,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Preview(name = "Speedometer 800x400 · GPS", widthDp = 800, heightDp = 400, showBackground = true)
@Composable
private fun IduCarSpeedometerGpsPreview() {
    IduCarSpeedometerPreview(columnWidth = 354, speedKmh = 47f, gpsPermissionGranted = true)
}

@Preview(name = "Speedometer 533x320 · sin GPS", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarSpeedometerNoGpsPreview() {
    IduCarSpeedometerPreview(columnWidth = 220, speedKmh = null, gpsPermissionGranted = false)
}

@Composable
private fun IduCarSpeedometerPreview(
    columnWidth: Int,
    speedKmh: Float?,
    gpsPermissionGranted: Boolean,
) {
    val palette = cockpitPalette(nightMode = false)
    val bus = remember {
        IduCarSignalBus().apply {
            if (speedKmh != null) {
                publish(
                    IduCarSignal.SPEED_KMH,
                    speedKmh,
                    IduCarSignalSource.GPS,
                    System.currentTimeMillis(),
                )
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .padding(10.dp),
        contentAlignment = Alignment.TopStart,
    ) {
        IduCarSpeedometer(
            bus = bus,
            palette = palette,
            gpsPermissionGranted = gpsPermissionGranted,
            compact = true,
            modifier = Modifier.width(columnWidth.dp),
        )
    }
}

@Composable
private fun CockpitLeftRail(
    palette: CockpitPalette,
    activeTab: CockpitTab,
    alertsCount: Int,
    quickApps: List<CarQuickApp>,
    currentWebApp: CarWebApp?,
    projectedCarDisplay: Boolean,
    compact: Boolean,
    initialFocusRequester: FocusRequester?,
    onSelectTab: (CockpitTab) -> Unit,
    onLaunchQuickApp: (CarQuickApp) -> Unit,
) {
    val context = LocalContext.current
    val buttonSize = if (projectedCarDisplay) 56.dp else if (compact) 48.dp else 56.dp
    val webIcon = rememberWebAppIcon(currentWebApp, sizePx = 96)
    Column(
        modifier = Modifier
            .width(if (compact) 68.dp else 80.dp)
            .fillMaxHeight()
            .background(palette.surface)
            .border(width = 1.dp, color = palette.border)
            .padding(vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RailNavButton(Icons.Default.Mic, "Voz", activeTab == CockpitTab.COCKPIT, palette, buttonSize, focusRequester = initialFocusRequester) {
            onSelectTab(CockpitTab.COCKPIT)
        }
        RailNavButton(
            icon = Icons.Default.Public,
            iconBitmap = webIcon,
            label = currentWebApp?.let(IduCarWebAppIconMap::railLabel) ?: "Web",
            selected = activeTab == CockpitTab.WEB,
            palette = palette,
            size = buttonSize,
        ) {
            onSelectTab(CockpitTab.WEB)
        }
        RailNavButton(Icons.Default.Apps, "Apps", activeTab == CockpitTab.APPS, palette, buttonSize) {
            onSelectTab(CockpitTab.APPS)
        }
        RailNavButton(
            icon = Icons.Default.NotificationsActive,
            label = if (alertsCount > 0) "$alertsCount" else "Alertas",
            selected = activeTab == CockpitTab.ALERTS,
            palette = palette,
            size = buttonSize,
            badgeCount = alertsCount,
        ) {
            onSelectTab(CockpitTab.ALERTS)
        }
        RailNavButton(Icons.Default.Home, "Hogar", activeTab == CockpitTab.HOME, palette, buttonSize) {
            onSelectTab(CockpitTab.HOME)
        }

        if (quickApps.isNotEmpty()) {
            HorizontalDivider(color = palette.border, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
            quickApps.forEach { app ->
                val iconBitmap by produceState<ImageBitmap?>(
                    initialValue = IduCarIconCache.get(app.packageName),
                    app.packageName,
                ) {
                    if (value == null) {
                        value = withContext(Dispatchers.IO) {
                            IduCarIconCache.load(context, app.packageName, 96)
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(buttonSize)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surfaceElevated)
                        .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                        .clickable { onLaunchQuickApp(app) },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = iconBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = app.label,
                            modifier = Modifier
                                .size(if (compact) 32.dp else 38.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                    } else {
                        Icon(Icons.Default.Apps, contentDescription = app.label, tint = palette.textPrimary, modifier = Modifier.size(26.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RailNavButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    palette: CockpitPalette,
    size: Dp,
    iconBitmap: ImageBitmap? = null,
    badgeCount: Int = 0,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    val bg = if (selected) palette.accent else palette.surfaceElevated
    val fg = if (selected) Color.White else palette.textSecondary
    val shape = RoundedCornerShape(16.dp)
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(size)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clip(shape)
            .background(bg)
            .then(Modifier.carFocusRing(interaction, shape, palette.accentSecondary))
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = label,
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(6.dp)),
                )
            } else {
                Icon(icon, contentDescription = label, tint = fg, modifier = Modifier.size(24.dp))
            }
            Text(text = label, color = fg, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        if (badgeCount > 0 && !selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(palette.warning),
            )
        }
    }
}

@Composable
private fun CockpitTopBar(
    palette: CockpitPalette,
    clockText: String,
    vehicle: VehicleProfile?,
    maintenanceStatus: MaintenanceStatus,
    config: IduCarConfig,
    bridgeStatusLabel: String?,
    bridgeConnected: Boolean,
    projectedCarDisplay: Boolean,
    drivingState: IduCarDrivingState,
    themeMode: IduCarThemeMode,
    learningSteeringKey: Boolean,
    compact: Boolean,
    onToggleLearnKey: () -> Unit,
    onCycleThemeMode: () -> Unit,
    onExit: () -> Unit,
) {
    val maintColor = when (maintenanceStatus) {
        MaintenanceStatus.OK -> palette.success
        MaintenanceStatus.DUE_SOON -> palette.warning
        MaintenanceStatus.OVERDUE -> palette.danger
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        Text(
            text = clockText,
            color = palette.textPrimary,
            fontSize = if (compact) 20.sp else 26.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(maintColor))
            Text(
                text = buildString {
                    append(vehicle?.displayTitle ?: "IDUCar")
                    if (!compact && vehicle != null && vehicle.odometerKm > 0) {
                        append(" · ${VehicleMaintenancePolicy.formatKm(vehicle.odometerKm)} km")
                    }
                },
                color = palette.textPrimary,
                fontSize = if (compact) 12.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val drivingLabel = when (drivingState) {
            IduCarDrivingState.Parked -> "Estacionado"
            is IduCarDrivingState.Moving -> drivingState.speedKmh?.let { "En movimiento · $it km/h" } ?: "En movimiento"
            IduCarDrivingState.Unknown -> null
        }
        if (projectedCarDisplay && drivingLabel != null) {
            val pillColor = if (drivingState is IduCarDrivingState.Moving) palette.warning else palette.success
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(pillColor.copy(alpha = 0.16f))
                    .border(1.dp, pillColor.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .padding(horizontal = if (compact) 7.dp else 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(pillColor))
                Text(
                    text = drivingLabel,
                    color = palette.textPrimary,
                    fontSize = if (compact) 11.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        } else if (projectedCarDisplay) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.accentSecondary.copy(alpha = 0.18f))
                    .border(1.dp, palette.accentSecondary.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .padding(horizontal = if (compact) 7.dp else 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(palette.accentSecondary))
                Text(
                    text = if (compact) "Auto" else "Android Auto",
                    color = palette.textPrimary,
                    fontSize = if (compact) 11.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        } else if (config.bridgeRole != IduCarBridgeRole.STANDALONE && !bridgeStatusLabel.isNullOrBlank()) {
            val pillColor = if (bridgeConnected) palette.success else palette.warning
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(pillColor.copy(alpha = 0.16f))
                    .border(1.dp, pillColor.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .padding(horizontal = if (compact) 7.dp else 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(pillColor))
                Text(
                    text = bridgeStatusLabel,
                    color = palette.textPrimary,
                    fontSize = if (compact) 11.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        val learnShape = RoundedCornerShape(12.dp)
        val learnInteraction = remember { MutableInteractionSource() }
        OutlinedButton(
            onClick = onToggleLearnKey,
            modifier = Modifier
                .then(if (projectedCarDisplay) Modifier.heightIn(min = 56.dp) else Modifier)
                .then(Modifier.carFocusRing(learnInteraction, learnShape, palette.accentSecondary)),
            shape = learnShape,
            contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 12.dp, vertical = 4.dp),
            interactionSource = learnInteraction,
        ) {
            Icon(
                Icons.Default.KeyboardVoice,
                contentDescription = null,
                tint = if (learningSteeringKey) palette.warning else palette.accent,
                modifier = Modifier.size(16.dp),
            )
            if (!compact) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = config.steeringVoiceKeyLabel?.removePrefix("KEYCODE_") ?: "Volante",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
        }

        val btnSize = if (projectedCarDisplay) 56.dp else if (compact) 38.dp else 44.dp
        val actionShape = RoundedCornerShape(12.dp)
        val themeInteraction = remember { MutableInteractionSource() }
        val themeIcon = when (themeMode) {
            IduCarThemeMode.AUTO -> Icons.Default.BrightnessAuto
            IduCarThemeMode.DAY -> Icons.Default.LightMode
            IduCarThemeMode.NIGHT -> Icons.Default.DarkMode
        }
        IconButton(
            onClick = onCycleThemeMode,
            modifier = Modifier
                .size(btnSize)
                .clip(actionShape)
                .background(palette.surface)
                .then(Modifier.carFocusRing(themeInteraction, actionShape, palette.accentSecondary)),
            interactionSource = themeInteraction,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    themeIcon,
                    contentDescription = "Tema: ${themeMode.label}",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = themeMode.label,
                    color = palette.textSecondary,
                    fontSize = 9.sp,
                    maxLines = 1,
                )
            }
        }

        val exitInteraction = remember { MutableInteractionSource() }
        IconButton(
            onClick = onExit,
            modifier = Modifier
                .size(btnSize)
                .clip(actionShape)
                .background(palette.danger.copy(alpha = 0.16f))
                .then(Modifier.carFocusRing(exitInteraction, actionShape, palette.danger)),
            interactionSource = exitInteraction,
        ) {
            Icon(Icons.Default.Close, contentDescription = "Salir de IDUCar", tint = palette.danger)
        }
    }
}

internal object IduCarIconCache {
    private val cache = LruCache<String, ImageBitmap>(48)

    fun get(packageName: String): ImageBitmap? = synchronized(cache) { cache.get(packageName) }

    fun load(context: Context, packageName: String, sizePx: Int): ImageBitmap? {
        get(packageName)?.let { return it }
        val decoded = runCatching {
            context.packageManager.getApplicationIcon(packageName).toImageBitmap(sizePx)
        }.getOrNull() ?: return null
        synchronized(cache) { cache.put(packageName, decoded) }
        return decoded
    }
}

internal fun Drawable.toImageBitmap(sizePx: Int): ImageBitmap {
    if (this is BitmapDrawable && bitmap != null) return bitmap.asImageBitmap()
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    setBounds(0, 0, canvas.width, canvas.height)
    draw(canvas)
    return bmp.asImageBitmap()
}
