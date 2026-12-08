package com.idupi.app.ui.iducar

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.car.CarAlertThrottle
import com.idupi.app.data.car.CarAssistantCoordinator
import com.idupi.app.data.car.CarAudioPolicy
import com.idupi.app.data.car.CarPcTurnOutcome
import com.idupi.app.data.car.SteeringDoubleTapDetector
import com.idupi.app.data.inbox.InboxLocalNoticeState
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.inbox.ReplyActionRegistry
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanRepository
import com.idupi.app.data.phone.offline.OfflineVoiceRecorder
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.CarWebApp
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.IduCarBubbleEdge
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.IduCarHeardAlertsStore
import com.idupi.app.data.vehicle.IduCarLauncherManager
import com.idupi.app.data.vehicle.IduCarNativeNavTarget
import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource
import com.idupi.app.data.vehicle.IduCarThemeMode
import com.idupi.app.data.vehicle.IduCarVideoConsentLog
import com.idupi.app.data.vehicle.IduCarWebApps
import com.idupi.app.data.vehicle.IduCarWebPolicy
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.obd.ObdRepositoryProvider
import com.idupi.app.data.vehicle.obd.ObdState
import com.idupi.app.data.vehicle.VehicleGarageState
import com.idupi.app.data.vehicle.VehicleLiveSnapshot
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.VehicleSpokenStatusPolicy
import com.idupi.app.data.vehicle.VideoConsent
import com.idupi.app.data.vehicle.VideoConsentPurpose
import com.idupi.app.data.vehicle.bridge.BridgeCallResult
import com.idupi.app.data.vehicle.bridge.IduCarBridgeClient
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import com.idupi.app.data.vehicle.nav.IduCarGeocodedPlace
import com.idupi.app.data.vehicle.nav.IduCarGeocoder
import com.idupi.app.data.vehicle.nav.IduCarNavReplyPolicy
import com.idupi.app.data.vehicle.nav.IduCarNavRouteHandoff
import com.idupi.app.data.vehicle.nav.IduCarNavVoiceCommand
import com.idupi.app.data.vehicle.nav.IduCarNavVoicePolicy
import com.idupi.app.data.vehicle.nav.IduCarPlacesClient
import com.idupi.app.data.vehicle.nav.IduCarPlacesKeyStore
import com.idupi.app.data.vehicle.nav.IduCarPlacesQuotaStore
import com.idupi.app.data.vehicle.nav.IduCarRouteDestination
import com.idupi.app.data.vehicle.nav.IduCarRoutePoint
import com.idupi.app.data.vehicle.nav.IduCarRouteSession
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxSettings
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.cancel

/**
 * Platform-specific seam of the IDUCar cockpit: the things only an Activity
 * can do (permission dialogs, finishing, launching the phone app or settings).
 * The phone hosts it with [IduCarActivity]; Android Auto PROJECTION hosts it
 * with IduCarProjectionActivity.
 */
internal interface IduCarPlatform {
    fun requestMicPermission()
    fun requestLocationPermission()
    fun exit()
    fun openMainApp()
    fun openAndroidSettings()
    fun openHomeSettings()
    fun openNavigation(target: com.idupi.app.data.vehicle.IduCarNativeNavTarget)

    /**
     * Starts Waze navigating to a point. It must use the visible Activity's
     * context: Android blocks a launch from the application context as a
     * background activity start.
     */
    fun navigateTo(latitude: Double, longitude: Double)

    /**
     * R8c: hands a raw destination to the navigation app's own search when
     * the local geocoder found nothing. Also launched from the visible
     * Activity, for the same background-start reason as [navigateTo].
     */
    fun searchDestination(query: String)

    /**
     * R9c: opens the phone-side typed prompt screen on the phone's default
     * display. The car surface has no practical keyboard, so the text is
     * always typed on the phone and comes back through [IduCarTypedPromptBus].
     */
    fun requestTypedPrompt()
}

/**
 * State and behaviour shared by the phone cockpit ([IduCarActivity]) and the
 * Android Auto PROJECTION cockpit (IduCarProjectionActivity).
 *
 * Everything that is not Activity-specific lives here: the cockpit
 * StateFlows, the voice controller, alert/bridge polling, steering-key
 * handling and the assistant/home actions. The UI half is
 * [IduCarCockpitHostContent], which renders [IduCarCockpitScreen].
 */
internal class IduCarCockpitHost(
    private val context: Context,
    private val scope: CoroutineScope,
    val platform: IduCarPlatform,
    private val guardActions: Boolean = false,
) {

    data class RemoteBridgeSnapshot(
        val connected: Boolean = false,
        val groups: List<CarAlertGroup> = emptyList(),
        val replyableKeys: Set<String> = emptySet(),
        val filteredNoiseCount: Int = 0,
        val statusLabel: String = "Sin enlace",
    )

    private val appContext: Context = context.applicationContext ?: context
    private val garageRepo = VehicleGarageProvider.get(context)
    private val lanRepo = LanRepository.get(context)
    private val steeringDoubleTap = SteeringDoubleTapDetector()
    private val autoSpeakThrottle = CarAlertThrottle()
    private val heardAlerts by lazy { IduCarHeardAlertsStore(context) }

    private val _statusBanner = MutableStateFlow(IDLE_STATUS_BANNER)
    val statusBanner: StateFlow<String> = _statusBanner
    private val _learningSteeringKey = MutableStateFlow(false)
    val learningSteeringKey: StateFlow<Boolean> = _learningSteeringKey
    private val _activeTab = MutableStateFlow(CockpitTab.COCKPIT)
    val activeTab: StateFlow<CockpitTab> = _activeTab
    private val _homeDevices = MutableStateFlow<List<LanDevice>>(emptyList())
    val homeDevices: StateFlow<List<LanDevice>> = _homeDevices
    private val _homeActionFeedback = MutableStateFlow<String?>(null)
    val homeActionFeedback: StateFlow<String?> = _homeActionFeedback
    private val _installedApps = MutableStateFlow<List<CarQuickApp>>(emptyList())
    val installedApps: StateFlow<List<CarQuickApp>> = _installedApps
    private val _remoteBridge = MutableStateFlow(RemoteBridgeSnapshot())
    val remoteBridge: StateFlow<RemoteBridgeSnapshot> = _remoteBridge
    private val _launcherEnabled = MutableStateFlow(false)
    val launcherEnabled: StateFlow<Boolean> = _launcherEnabled
    private val _projectedCarDisplay = MutableStateFlow(false)
    val projectedCarDisplay: StateFlow<Boolean> = _projectedCarDisplay
    private val _drivingState = MutableStateFlow<IduCarDrivingState>(IduCarDrivingState.Unknown)
    val drivingState: StateFlow<IduCarDrivingState> = _drivingState
    private val _carNightMode = MutableStateFlow<Boolean?>(null)
    val carNightMode: StateFlow<Boolean?> = _carNightMode
    private val _lastLocation = MutableStateFlow<IduCarSolarLocation?>(null)
    val lastLocation: StateFlow<IduCarSolarLocation?> = _lastLocation
    // R9g: this projection session's trip, accumulated from the same GPS fixes
    // that feed the map and the speed signal.
    private val _driveTrip = MutableStateFlow(IduCarTripPolicy.start(SystemClock.elapsedRealtime()))
    val driveTrip: StateFlow<IduCarTripState> = _driveTrip
    // R10b: the drive session that credits whole kilometres to the active
    // vehicle. The id makes the final settle idempotent (endProjectionSession
    // can race release()).
    private val driveSessionId = "drive-" + UUID.randomUUID().toString().take(8)
    private var drivingSignals = IduCarDrivingSignals()

    // Additive signal layer (A1). DrivingStatePolicy still reads the same
    // `drivingSignals` fields; the bus only feeds the cockpit gauges.
    val signalBus = IduCarSignalBus()
    private val _gpsSpeedPermissionGranted = MutableStateFlow(false)
    val gpsSpeedPermissionGranted: StateFlow<Boolean> = _gpsSpeedPermissionGranted

    /** OBD2 adapter state, shared process-wide by the repository. */
    val obdState: StateFlow<ObdState>
        get() = ObdRepositoryProvider.get(context).state

    private val consentLog by lazy { IduCarVideoConsentLog(context) }
    private val _videoAccess = MutableStateFlow(VideoAccess.SHOW_VIDEO)
    val videoAccess: StateFlow<VideoAccess> = _videoAccess
    private val _activeConsent = MutableStateFlow<VideoConsent?>(null)
    val activeConsent: StateFlow<VideoConsent?> = _activeConsent
    private val _currentTripId = MutableStateFlow<String?>(null)
    val currentTripId: StateFlow<String?> = _currentTripId
    private var tripState = TripLifecycleState()
    private var tripJob: Job? = null
    private var tripParkedCheckJob: Job? = null
    private var typedPromptJob: Job? = null

    private val _webMediaState = MutableStateFlow(WebMediaState())
    val webMediaState: StateFlow<WebMediaState> = _webMediaState
    private var webMediaController: IduCarWebMediaController? = null
    private var mediaKeyState = MediaKeyPressState()
    private var mediaKeyTimeoutJob: Job? = null
    private val _pendingWebUrl = MutableStateFlow<String?>(null)
    val pendingWebUrl: StateFlow<String?> = _pendingWebUrl
    private val _currentWebApp = MutableStateFlow<CarWebApp?>(null)
    val currentWebApp: StateFlow<CarWebApp?> = _currentWebApp
    private var webCurrentUrl: String = ""
    private var immersiveExitAtMillis = 0L

    val garageState: StateFlow<VehicleGarageState> = garageRepo.state

    private var pausedAuthForToken: String? = null
    private var consecutiveAuthFailures: Int = 0

    private lateinit var voice: IduCarVoiceController
    private var activeVoiceJob: Job? = null

    /**
     * R10h: the one long PC agent turn. It runs on [voiceHostScope] so media,
     * navigation, command prompts and tab taps never cancel it; only an
     * explicit cancel phrase, a new assistant question, an orb cancel or the
     * host release does.
     */
    private var activeAgentJob: Job? = null

    /** R10d: played once before an alert is spoken, when the owner switch is on. */
    private var alertChime: IduCarAlertChime? = null

    /** R9d: the async offer setup (suggestion drafting) runs here, off the capture stack. */
    private var replyDialogJob: Job? = null

    /**
     * R9a: destination work (geocode, OSRM, navigateTo) runs on the host's own
     * scope, not on the Activity lifecycle scope. A car surface pause or stop,
     * or Waze coming to the front, must never cancel a route that is already
     * being resolved. The scope is cancelled only when the host itself is
     * released.
     */
    private val voiceHostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeNavJob: Job? = null
    private val placesClient by lazy {
        IduCarPlacesClient(IduCarPlacesKeyStore(context), IduCarPlacesQuotaStore(context))
    }

    /** R9a/R9b: destination candidates offered after a navigation search. */
    private val _placeOptions = MutableStateFlow<List<IduCarPlaceOption>>(emptyList())
    val placeOptions: StateFlow<List<IduCarPlaceOption>> = _placeOptions
    private var placeCandidates: List<IduCarGeocodedPlace> = emptyList()
    private var placeOptionsJob: Job? = null

    private var lastAutoSpokenNoticeId: String? = null
    private var urgentAlertsJob: Job? = null
    private var bridgeLoopJob: Job? = null
    private var started = false
    private var released = false

    val voiceState: StateFlow<CockpitVoiceState>
        get() = voice.voiceState
    val liveTranscript: StateFlow<String>
        get() = voice.liveTranscript
    val pendingReply: StateFlow<PendingVoiceReply?>
        get() = voice.pendingReply

    /**
     * Starts the voice controller, the initial refresh and the two
     * lifecycle-gated polling loops. Idempotent; [release] is safe even when
     * this throws halfway.
     */
    fun start(lifecycle: Lifecycle) {
        if (started) return
        started = true

        voice = IduCarVoiceController(
            context = context,
            scope = scope,
            onStatusBanner = { _statusBanner.value = it },
            onSpokenPrompt = ::dispatchAssistantPrompt,
            onSpokenReply = ::onSpokenReply,
        )
        voice.initTts()

        refreshHomeDevices()
        refreshInstalledApps()
        _launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(context)
        ObdRepositoryProvider.get(context).attachBus(signalBus)
        observeUrgentIncomingAlerts(lifecycle)
        observeRemoteBridgeLoop(lifecycle)
        tripJob = scope.launch {
            drivingState.collect { state -> onDrivingStateChanged(state) }
        }
        // R9c: the phone-side input screen hands its text back here. Collected
        // for the host's whole life: on the phone this Activity is stopped,
        // not destroyed, while the input screen sits on top.
        typedPromptJob = scope.launch {
            IduCarTypedPromptBus.prompts.collect { prompt -> submitTypedPrompt(prompt) }
        }
    }

    /** Cancels pending work and releases TTS. Safe if [start] failed or never ran. */
    fun release() {
        if (released) return
        released = true
        runCatching { ObdRepositoryProvider.get(context).detachBus(signalBus) }
        cancelVoiceWork(IduCarVoiceCancelReason.LIFECYCLE)
        cancelAgentTurn(IduCarVoiceCancelReason.LIFECYCLE)
        // The host is going away; nothing can finish after this point.
        voiceHostScope.cancel()
        clearPlaceOptions()
        urgentAlertsJob?.cancel()
        urgentAlertsJob = null
        bridgeLoopJob?.cancel()
        bridgeLoopJob = null
        tripJob?.cancel()
        tripJob = null
        tripParkedCheckJob?.cancel()
        tripParkedCheckJob = null
        typedPromptJob?.cancel()
        typedPromptJob = null
        replyDialogJob?.cancel()
        replyDialogJob = null
        mediaKeyTimeoutJob?.cancel()
        mediaKeyTimeoutJob = null
        alertChime?.release()
        alertChime = null
        if (started && ::voice.isInitialized) voice.release()
    }

    /** R10d: lazy chime; the switch is read live so the setting applies at once. */
    private fun chime(): IduCarAlertChime = alertChime ?: IduCarAlertChime(appContext) {
        garageRepo.state.value.iduCarConfig.waterDropSoundEnabled
    }.also { alertChime = it }

    fun setStatusBanner(message: String) {
        _statusBanner.value = message
    }

    fun setProjectedCarDisplay(projected: Boolean) {
        _projectedCarDisplay.value = projected
        if (projected && _activeTab.value == CockpitTab.APPS) {
            _activeTab.value = CockpitTab.COCKPIT
        }
    }

    fun beginSteeringKeyLearning() {
        _learningSteeringKey.value = true
        _statusBanner.value = "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
    }

    fun refreshLauncherEnabled() {
        _launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(context)
    }

    // --- Driving state (T4b) -------------------------------------------------

    /** Car parking-brake sensor; null means the car reported no value. */
    fun updateParkingBrake(engaged: Boolean?) {
        drivingSignals = drivingSignals.copy(parkingBrakeEngaged = engaged)
        recomputeDrivingState()
    }

    fun updateGear(gear: IduCarGear) {
        drivingSignals = drivingSignals.copy(gear = gear)
        recomputeDrivingState()
    }

    /** Car speed in km/h (the SDK reports m/s; the sensor source converts). */
    fun updateCarSpeedKmh(speedKmh: Float?) {
        drivingSignals = drivingSignals.copy(carSpeedKmh = speedKmh)
        signalBus.publish(
            IduCarSignal.SPEED_KMH,
            speedKmh,
            IduCarSignalSource.CAR,
            System.currentTimeMillis(),
        )
        recomputeDrivingState()
    }

    /** Phone GPS fallback speed in km/h; only fed while the projection runs. */
    fun updateGpsSpeedKmh(speedKmh: Float?) {
        drivingSignals = drivingSignals.copy(gpsSpeedKmh = speedKmh)
        signalBus.publish(
            IduCarSignal.SPEED_KMH,
            speedKmh,
            IduCarSignalSource.GPS,
            System.currentTimeMillis(),
        )
        recomputeDrivingState()
    }

    /** Phone GPS permission; drives the speedometer hint when no data arrives. */
    fun setGpsSpeedPermissionGranted(granted: Boolean) {
        _gpsSpeedPermissionGranted.value = granted
    }

    /**
     * R6 mini map: routes the fine-location request to the platform. The
     * projected surface cannot show a dialog, so its platform implementation
     * hands the request back to the phone; the phone asks directly.
     */
    fun requestLocationPermission() {
        platform.requestLocationPermission()
    }

    /** Android Auto DRIVING_STATUS bitmask; null means not reported. */
    fun updateDriveRestrictions(restrictions: Int?) {
        drivingSignals = drivingSignals.copy(driveRestrictions = restrictions)
        recomputeDrivingState()
    }

    /** Day/night reported by the car; null keeps the persisted configuration. */
    fun setCarNightMode(night: Boolean?) {
        _carNightMode.value = night
    }

    /** Last known position, used by AUTO for sunrise/sunset and by the own route. */
    fun updateLastLocation(latitude: Double, longitude: Double) {
        _lastLocation.value = IduCarSolarLocation(latitude, longitude)
        _driveTrip.value = IduCarTripPolicy.onFix(
            state = _driveTrip.value,
            point = IduCarMiniMapPoint(latitude, longitude),
            nowElapsedMs = SystemClock.elapsedRealtime(),
        )
        commitDriveCheckpoint()
        IduCarRouteSession.onLocation(latitude, longitude)
    }

    /**
     * R10b: credits the whole kilometres crossed so far to the active vehicle.
     * Only the projected cockpit owns the odometer, so the phone surface can
     * never commit the same drive; the repository decides and writes only when
     * a kilometre is crossed.
     */
    private fun commitDriveCheckpoint() {
        if (!_projectedCarDisplay.value) return
        val vehicleId = garageRepo.state.value.activeVehicle?.id ?: return
        val cumulativeKm = _driveTrip.value.distanceMeters / 1_000.0
        scope.launch {
            garageRepo.checkpointDriveTrip(vehicleId, driveSessionId, cumulativeKm)
        }
    }

    private fun recomputeDrivingState() {
        _drivingState.value = DrivingStatePolicy.reduce(drivingSignals)
        recomputeVideoAccess()
    }

    // --- Video consent / trip lifecycle (T4c P1) ----------------------------

    private fun onDrivingStateChanged(state: IduCarDrivingState) {
        val now = System.currentTimeMillis()
        val newTripId = "trip-" + UUID.randomUUID().toString().take(8)
        val decision = TripLifecyclePolicy.reduce(
            current = tripState,
            drivingState = state,
            nowMillis = now,
            newTripId = newTripId,
        )
        tripState = decision.next
        _currentTripId.value = decision.next.tripId
        // A consent belongs to one trip only.
        if (decision.startedTrip || decision.endedTrip) {
            _activeConsent.value = null
        }
        recomputeVideoAccess()

        // The state flow only emits on changes; schedule the 10-minute parked
        // expiry explicitly while the car stays parked.
        tripParkedCheckJob?.cancel()
        tripParkedCheckJob = null
        val parkedTripId = decision.next.tripId
        val parkedSince = decision.next.parkedSinceMillis
        if (state == IduCarDrivingState.Parked && parkedTripId != null && parkedSince != null) {
            val remaining = TripLifecyclePolicy.PARKED_END_WINDOW_MILLIS - (now - parkedSince)
            tripParkedCheckJob = scope.launch {
                delay(remaining.coerceAtLeast(1L))
                onDrivingStateChanged(IduCarDrivingState.Parked)
            }
        }
    }

    private fun recomputeVideoAccess() {
        _videoAccess.value = VideoAccessPolicy.evaluate(
            drivingState = _drivingState.value,
            carForbidsVideo = DrivingStatePolicy.carForbidsVideo(drivingSignals),
            activeConsent = _activeConsent.value,
            currentTripId = _currentTripId.value,
        )
    }

    /** Owner signs the passenger-video consent for the current trip. */
    fun signVideoConsent(purpose: VideoConsentPurpose, appUrl: String) {
        val now = System.currentTimeMillis()
        val tripId = _currentTripId.value ?: ("trip-" + UUID.randomUUID().toString().take(8)).also {
            tripState = TripLifecycleState(tripId = it)
            _currentTripId.value = it
        }
        val vehicle = garageRepo.state.value.activeVehicle
        val consent = VideoConsent(
            id = "consent-" + UUID.randomUUID().toString().take(8),
            signedAtMillis = now,
            tripId = tripId,
            declaredPurpose = purpose,
            signerLabel = "Conductor",
            vehicleId = vehicle?.id.orEmpty(),
            vehicleLabel = vehicle?.displayTitle.orEmpty(),
            appHost = IduCarWebPolicy.extractNormalizedHost(appUrl).orEmpty(),
        )
        _activeConsent.value = consent
        recomputeVideoAccess()
        _statusBanner.value = "Video habilitado por consentimiento (pasajero)."
        scope.launch(Dispatchers.IO) { consentLog.append(consent) }
    }

    /** Ends the projection session: the trip and its consent die with it. */
    fun endProjectionSession() {
        tripParkedCheckJob?.cancel()
        tripParkedCheckJob = null
        tripState = TripLifecyclePolicy.endSession(tripState).next
        _currentTripId.value = null
        _activeConsent.value = null
        recomputeVideoAccess()
        commitDriveSessionEnd()
    }

    /**
     * R10b: adds the last whole kilometre to the active vehicle's odometer and
     * records the drive summary. Runs on the repository's own IO scope because
     * the projection activity releases this host right after calling here.
     */
    private fun commitDriveSessionEnd() {
        if (!_projectedCarDisplay.value) return
        val vehicleId = garageRepo.state.value.activeVehicle?.id ?: return
        val trip = _driveTrip.value
        val durationMillis = IduCarTripPolicy.durationMillis(trip, SystemClock.elapsedRealtime()) ?: 0L
        garageRepo.settleDriveTripInBackground(
            vehicleId = vehicleId,
            sessionId = driveSessionId,
            cumulativeKm = trip.distanceMeters / 1_000.0,
            durationMillis = durationMillis,
        )
    }

    // --- Web apps and media (T4c P2/P3) --------------------------------------

    fun webApps(): List<CarWebApp> =
        IduCarWebApps.all(garageRepo.state.value.iduCarConfig.customWebApps)

    fun openWebApp(app: CarWebApp) {
        _currentWebApp.value = app
        _pendingWebUrl.value = app.url
        _activeTab.value = CockpitTab.WEB
    }

    fun requestWebUrl(url: String) {
        _pendingWebUrl.value = url
        _activeTab.value = CockpitTab.WEB
    }

    fun consumePendingWebUrl() {
        _pendingWebUrl.value = null
    }

    fun addCurrentWebSite(url: String) {
        val safe = IduCarWebPolicy.normalizeUserInputToHttps(url) ?: return
        val host = IduCarWebPolicy.displayHost(safe)
        val app = CarWebApp(
            id = "custom-" + UUID.randomUUID().toString().take(8),
            label = host,
            url = safe,
        )
        _currentWebApp.value = app
        scope.launch { garageRepo.addCustomWebApp(app) }
        _statusBanner.value = "Sitio agregado: $host"
    }

    fun removeCustomWebApp(id: String) {
        if (_currentWebApp.value?.id == id) _currentWebApp.value = null
        scope.launch { garageRepo.removeCustomWebApp(id) }
    }

    fun openNativeNavigation(target: IduCarNativeNavTarget) {
        platform.openNavigation(target)
    }

    /** Persists the owner's last Web surface choice. */
    fun setImmersiveWeb(enabled: Boolean) {
        scope.launch { garageRepo.setImmersiveWeb(enabled) }
    }

    fun enterImmersive() {
        setImmersiveWeb(true)
    }

    /** Persisted once per drag end (T4i); never called during the drag. */
    fun setImmersiveBubblePosition(edge: IduCarBubbleEdge, yFraction: Float) {
        scope.launch { garageRepo.setImmersiveBubblePosition(edge, yFraction) }
    }

    /**
     * Arms the tap-through guard whenever the immersive overlay goes away.
     * The DHU delivered the exit pointer-up again over the newly composed top
     * bar, so top-bar actions ignore input for [IduCarTapThroughGuard.WINDOW_MS].
     */
    private fun noteImmersiveExit() {
        immersiveExitAtMillis = System.currentTimeMillis()
    }

    fun allowTopBarInput(nowMillis: Long = System.currentTimeMillis()): Boolean =
        !IduCarTapThroughGuard.isBlocked(immersiveExitAtMillis, nowMillis)

    /** "Salir" in the immersive bubble: cockpit tab, preference unchanged. */
    fun leaveImmersiveForCockpit() {
        noteImmersiveExit()
        _activeTab.value = CockpitTab.COCKPIT
    }

    /**
     * BACK/steering-back in immersive leaves immersive first (and persists the
     * owner's choice) while staying on the Web tab. Returns true when handled.
     */
    fun exitImmersiveIfActive(): Boolean {
        val config = garageRepo.state.value.iduCarConfig
        if (!_projectedCarDisplay.value ||
            _activeTab.value != CockpitTab.WEB ||
            !config.immersiveWeb
        ) {
            return false
        }
        noteImmersiveExit()
        setImmersiveWeb(false)
        _statusBanner.value = "Vista normal."
        return true
    }

    fun setWebMediaController(controller: IduCarWebMediaController?) {
        webMediaController = controller
    }

    fun updateWebMediaState(state: WebMediaState) {
        _webMediaState.value = state
    }

    fun webMediaToggle() {
        webMediaController?.toggle()
    }

    fun webMediaSeek(deltaMs: Long) {
        webMediaController?.seekBy(deltaMs)
    }

    fun webMediaNext() {
        webMediaController?.next()
    }

    fun webMediaPrevious() {
        webMediaController?.previous()
    }

    private fun executeWebMediaCommand(command: WebMediaCommand) {
        val controller = webMediaController ?: return
        when (command) {
            WebMediaCommand.TOGGLE -> controller.toggle()
            WebMediaCommand.PLAY -> controller.play()
            WebMediaCommand.PAUSE -> controller.pause()
            WebMediaCommand.NEXT -> controller.next()
            WebMediaCommand.PREVIOUS -> controller.previous()
        }
    }

    private fun handleVoiceCommandIntent(intent: CarVoiceCommandIntent?): Boolean {
        when (intent) {
            null -> return false
            CarVoiceCommandIntent.ToggleRecording -> {
                runAction("grabadora") { toggleRecorder() }
                return true
            }
            CarVoiceCommandIntent.ReadAlertsSummary -> {
                runAction("resumen de alertas") { runAlertsBriefing() }
                return true
            }
            CarVoiceCommandIntent.VehicleBriefing -> {
                runAction("estado del vehículo") { speakVehicleBriefing() }
                return true
            }
        }
    }

    private fun handleMediaVoiceIntent(intent: CarMediaVoiceIntent?): Boolean {
        when (intent) {
            null -> return false

            is CarMediaVoiceIntent.Search -> {
                requestWebUrl(CarMediaVoiceIntentParser.searchUrl(intent.target, intent.query))
                _statusBanner.value = "Abriendo ${intent.target.label}…"
                voice.speak("Abriendo ${intent.target.label}.")
                return true
            }

            is CarMediaVoiceIntent.Transport -> {
                executeWebMediaCommand(intent.command)
                val message = when (intent.command) {
                    WebMediaCommand.PAUSE -> "Pausa."
                    WebMediaCommand.PLAY, WebMediaCommand.TOGGLE -> "Reproduciendo."
                    WebMediaCommand.NEXT -> "Siguiente."
                    WebMediaCommand.PREVIOUS -> "Anterior."
                }
                _statusBanner.value = message
                return true
            }
        }
    }

    /**
     * Runs a UI callback from the cockpit. The projection sets [guardActions]
     * so a synchronous throw becomes a logged status-banner message instead of
     * reaching the Compose key/pointer dispatch (which would kill the process).
     * The phone keeps the previous fail-fast behaviour.
     */
    fun runAction(label: String, action: () -> Unit) {
        if (!guardActions) {
            action()
            return
        }
        try {
            action()
        } catch (t: Throwable) {
            Log.e(TAG, "cockpit action failed: $label", t)
            _statusBanner.value = "IDUCar: error en $label"
        }
    }

    fun selectTab(tab: CockpitTab) {
        _activeTab.value = tab
        if (tab == CockpitTab.HOME) refreshHomeDevices()
        if (tab == CockpitTab.APPS && _installedApps.value.isEmpty()) refreshInstalledApps()
    }

    fun togglePinApp(app: CarQuickApp) {
        scope.launch { garageRepo.toggleQuickApp(app) }
    }

    fun cycleThemeMode() {
        scope.launch {
            garageRepo.updateIduCarConfig { config ->
                val next = when (config.themeMode) {
                    IduCarThemeMode.AUTO -> IduCarThemeMode.DAY
                    IduCarThemeMode.DAY -> IduCarThemeMode.NIGHT
                    IduCarThemeMode.NIGHT -> IduCarThemeMode.AUTO
                }
                config.copy(themeMode = next)
            }
        }
    }

    fun setThemeMode(mode: IduCarThemeMode) {
        scope.launch { garageRepo.setThemeMode(mode) }
    }

    fun setSteeringDoubleTap(enabled: Boolean) {
        scope.launch {
            garageRepo.updateIduCarConfig { config ->
                config.copy(enableSteeringDoubleTap = enabled)
            }
        }
    }

    /** R7d: cockpit switch for the on-device fallback; default ON. */
    fun setOnDeviceOfflineAiEnabled(enabled: Boolean) {
        scope.launch { SettingsProvider.repository.setInboxOnDeviceOfflineAiEnabled(enabled) }
        _statusBanner.value = if (enabled) {
            "IA local activada."
        } else {
            "IA local apagada."
        }
    }

    fun clearSteeringKey() {
        scope.launch { garageRepo.clearSteeringKey() }
        _statusBanner.value = "Botón del volante borrado."
    }

    fun toggleLearnKey() {
        val next = !_learningSteeringKey.value
        _learningSteeringKey.value = next
        _statusBanner.value = if (next) {
            "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
        } else {
            "Aprendizaje cancelado."
        }
    }

    fun onVoiceOrbClick() {
        // R7d: a tap while the cockpit is thinking, or while a route/assistant
        // job is still running, cancels the request instead of starting a new one.
        if (activeVoiceJob?.isActive == true ||
            activeAgentJob?.isActive == true ||
            activeNavJob?.isActive == true ||
            voice.voiceState.value == CockpitVoiceState.THINKING
        ) {
            cancelActiveRequest(IduCarVoiceCancelReason.ORB_TAP)
            return
        }
        when (voice.voiceState.value) {
            CockpitVoiceState.LISTENING -> voice.stopListening()
            CockpitVoiceState.SPEAKING -> voice.stopSpeaking()
            else -> requestVoiceCapture(reply = null)
        }
    }

    /**
     * R7d: orb tap or orb swipe during a request. Cancels the coroutine (which
     * closes the bridge call and reaches the LiteRT cancel path), returns the
     * dock to IDLE and leaves a short banner: no long spoken reply.
     */
    fun cancelActiveRequest(
        reason: IduCarVoiceCancelReason = IduCarVoiceCancelReason.ORB_TAP,
    ) {
        cancelVoiceWork(reason)
        cancelAgentTurn(reason)
        voice.stopListening(releaseFocus = false)
        voice.stopSpeaking()
        voice.setIdle()
        _statusBanner.value = CANCELLED_STATUS_BANNER
    }

    /**
     * R9a: the one cancellation path. It logs only the reason, never the words,
     * and it never kills a navigation that already started for an event
     * unrelated to it (see [IduCarVoiceCancelPolicy]).
     */
    private fun cancelVoiceWork(reason: IduCarVoiceCancelReason) {
        val voiceJob = activeVoiceJob
        val navJob = activeNavJob
        val dialogJob = replyDialogJob
        if (voiceJob == null && navJob == null && dialogJob == null) {
            clearPlaceOptions()
            return
        }
        Log.i(VOICE_LOG_TAG, IduCarVoiceCancelPolicy.logLine(reason))
        activeVoiceJob = null
        voiceJob?.cancel()
        dialogJob?.cancel()
        replyDialogJob = null
        val keepNavigation = navJob != null &&
            navJob.isActive &&
            !IduCarVoiceCancelPolicy.shouldCancelNavigation(reason)
        if (!keepNavigation) {
            activeNavJob = null
            navJob?.cancel()
        }
        clearPlaceOptions()
    }

    /**
     * R10h: stops the running PC agent turn, if any, and lets the remote side
     * know. The agent job's cancellation path fires the PC cancel; the log
     * line carries only the reason. It never touches other jobs, so a new
     * assistant question can replace just the agent turn.
     */
    private fun cancelAgentTurn(reason: IduCarVoiceCancelReason) {
        val job = activeAgentJob ?: return
        activeAgentJob = null
        if (!job.isActive) return
        Log.i(VOICE_LOG_TAG, IduCarVoiceCancelPolicy.logLine(reason))
        job.cancel()
    }

    fun stopListening() {
        voice.stopListening()
    }

    fun stopSpeaking() {
        voice.stopSpeaking()
    }

    /**
     * R9b: a typed prompt enters exactly the same dispatch as a recognized
     * spoken prompt, so nav phrases, commands, media and the PC assistant keep
     * one route. Blank input is ignored.
     */
    fun submitTypedPrompt(raw: String) {
        val prompt = IduCarHomeLayout.typedPrompt(raw) ?: return
        runAction("escribir al asistente") { dispatchAssistantPrompt(prompt) }
    }

    /**
     * R9c: the car display has no practical keyboard, so the keyboard button
     * opens the phone-side input screen on the phone's default display. The
     * submitted text comes back through [IduCarTypedPromptBus] and enters
     * [submitTypedPrompt], the same path as a recognized spoken prompt.
     */
    fun requestTypedPrompt() {
        platform.requestTypedPrompt()
    }

    /**
     * R9d: the reply button. Group chats skip the suggestion offer, and a
     * conversation without a live reply action cannot start the dialog at all.
     */
    fun requestVoiceReply(group: CarAlertGroup) {
        beginReplyDialog(group, dismissOnEnd = false)
    }

    fun requestVoiceCapture(reply: PendingVoiceReply?) {
        // Cancel any in-flight prompt/briefing job so a delayed TTS reply never
        // plays into an open microphone and creates a self-echo loop.
        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        // R10h: an open mic also silences a pending agent answer, for the same
        // self-echo reason; a plain media or tab tap never does.
        cancelAgentTurn(IduCarVoiceCancelReason.OTHER)
        replyDialogJob?.cancel()
        replyDialogJob = null
        startReplyCapture(reply)
    }

    /**
     * R9d: opens the mic for one dialog stage. It is the same capture stack as
     * [requestVoiceCapture] but never cancels the job that just finished (the
     * cleanup turn calls it from inside its own coroutine).
     */
    private fun startReplyCapture(reply: PendingVoiceReply?) {
        voice.setPendingReply(reply)
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            platform.requestMicPermission()
            return
        }
        voice.startListening(reply)
    }

    /**
     * R9d: after a message is read aloud or the owner taps Responder, offer the
     * drafted reply and one capture. The dialog itself decides what the answer
     * means; this method only speaks, listens and sends.
     */
    private fun beginReplyDialog(group: CarAlertGroup, dismissOnEnd: Boolean) {
        // A reply is not a new destination: cancel the assistant turn but
        // never a navigation that is already resolving.
        cancelVoiceWork(IduCarVoiceCancelReason.OTHER)
        replyDialogJob?.cancel()
        replyDialogJob = null

        if (!hasLiveReplyAction(group.conversationKey)) {
            Log.i(VOICE_LOG_TAG, IduCarReplyDialog.logLine(null, IduCarReplyStage.FINISHED))
            if (dismissOnEnd) dismissGroup(group) else _statusBanner.value = "Esta conversación ya no acepta respuestas."
            return
        }
        if (group.items.any { it.isGroup }) {
            // A group chat has no trustworthy single reply: the read-aloud
            // path skips the dialog; the explicit button keeps dictation.
            Log.i(VOICE_LOG_TAG, "reply dialog: skipped (group)")
            if (dismissOnEnd) {
                dismissGroup(group)
            } else {
                speakThenCapture(IduCarReplyDialog.DICTATE_QUESTION, replySession(group, dismissOnEnd, IduCarReplyStage.DICTATE))
            }
            return
        }
        if (dismissOnEnd &&
            (voice.voiceState.value == CockpitVoiceState.LISTENING ||
                voice.voiceState.value == CockpitVoiceState.THINKING)
        ) {
            // The message was read, but the driver is already in another turn.
            dismissGroup(group)
            return
        }

        replyDialogJob = voiceHostScope.launch {
            voice.setThinking()
            _statusBanner.value = "Preparando respuesta…"
            val suggestion = replySuggestionFor(group)
            if (!isActive) return@launch
            val step = IduCarReplyDialog.start(suggestion)
            Log.i(VOICE_LOG_TAG, IduCarReplyDialog.logLine(step))
            val session = replySession(group, dismissOnEnd, step.to, suggestion)
            when (step.action) {
                IduCarReplyAction.SPEAK_OFFER ->
                    speakThenCapture(IduCarReplyDialog.offerQuestion(suggestion), session)

                IduCarReplyAction.SPEAK_DICTATE ->
                    speakThenCapture(IduCarReplyDialog.DICTATE_QUESTION, session)

                else -> finishReplyDialog(session)
            }
        }
    }

    private fun replySession(
        group: CarAlertGroup,
        dismissOnEnd: Boolean,
        stage: IduCarReplyStage,
        suggestion: String = "",
        pendingText: String = "",
        attempt: Int = 0,
    ): PendingVoiceReply = PendingVoiceReply(
        conversationKey = group.conversationKey,
        senderLabel = group.senderLabel,
        group = group,
        stage = stage,
        suggestion = suggestion,
        pendingText = pendingText,
        attempt = attempt,
        dismissOnEnd = dismissOnEnd,
    )

    private fun hasLiveReplyAction(conversationKey: String): Boolean =
        if (garageRepo.state.value.iduCarConfig.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            conversationKey in _remoteBridge.value.replyableKeys
        } else {
            ReplyActionRegistry.has(conversationKey)
        }

    /**
     * R9d: the app's own suggestion first (the draft the Alertas card already
     * shows), then the assistant's one-sentence draft. A blank result makes the
     * dialog start at dictation.
     */
    private suspend fun replySuggestionFor(group: CarAlertGroup): String {
        val stored = IduCarReplyDialog.sanitizeSuggestion(group.newest.stackSuggestedReply)
        if (stored.isNotBlank()) return stored
        val drafted = withTimeoutOrNull(SUGGESTION_DRAFT_BUDGET_MS) {
            CarAssistantCoordinator.draftReplySuggestion(appContext, group)
        }
        return IduCarReplyDialog.sanitizeSuggestion(drafted.orEmpty())
    }

    /** Speaks a dialog question, then opens the mic for its stage. */
    private fun speakThenCapture(question: String, session: PendingVoiceReply) {
        _statusBanner.value = question
        voice.speak(question, onDone = {
            voiceHostScope.launch { startReplyCapture(session) }
        })
    }

    /**
     * R9d: routes every captured utterance to the dialog stage that asked for
     * it. The message, the suggestion and the driver's words never reach a log.
     */
    private fun onSpokenReply(target: PendingVoiceReply, spoken: String) {
        when (target.stage) {
            IduCarReplyStage.OFFER -> {
                val step = IduCarReplyDialog.onOffer(spoken)
                applyReplyStep(step, target, spoken)
            }

            IduCarReplyStage.DICTATE -> {
                val step = IduCarReplyDialog.onDictation(spoken)
                applyReplyStep(step, target, spoken)
            }

            IduCarReplyStage.CONFIRM -> {
                val step = IduCarReplyDialog.onConfirm(target.attempt, spoken)
                applyReplyStep(step, target, spoken)
            }

            IduCarReplyStage.CLEANING,
            IduCarReplyStage.FINISHED,
            -> Unit
        }
    }

    private fun applyReplyStep(
        step: IduCarReplyStep,
        target: PendingVoiceReply,
        spoken: String,
    ) {
        Log.i(VOICE_LOG_TAG, IduCarReplyDialog.logLine(step))
        when (step.action) {
            IduCarReplyAction.SPEAK_OFFER ->
                speakThenCapture(IduCarReplyDialog.offerQuestion(target.suggestion), target.copy(stage = step.to))

            IduCarReplyAction.SPEAK_DICTATE ->
                speakThenCapture(IduCarReplyDialog.DICTATE_QUESTION, target.copy(stage = step.to))

            IduCarReplyAction.SPEAK_CONFIRM ->
                speakThenCapture(
                    IduCarReplyDialog.confirmQuestion(target.pendingText),
                    target.copy(stage = step.to, attempt = step.attempt),
                )

            IduCarReplyAction.SPEAK_LISTO -> {
                voice.speak(IduCarReplyDialog.LISTO_LINE)
                _statusBanner.value = IduCarReplyDialog.LISTO_LINE
                finishReplyDialog(target)
            }

            IduCarReplyAction.SPEAK_NOT_SENT -> {
                voice.speak(IduCarReplyDialog.NOT_SENT_LINE)
                _statusBanner.value = IduCarReplyDialog.NOT_SENT_LINE
                finishReplyDialog(target)
            }

            IduCarReplyAction.SEND_SUGGESTION -> sendVoiceReply(target, target.suggestion)

            IduCarReplyAction.SEND_CLEANED -> sendVoiceReply(target, target.pendingText)

            IduCarReplyAction.CLEAN -> cleanAndConfirm(target, spoken)

            IduCarReplyAction.STOP -> finishReplyDialog(target)
        }
    }

    /** R9d: the assistant fixes grammar/STT errors, then the dialog confirms. */
    private fun cleanAndConfirm(target: PendingVoiceReply, dictated: String) {
        activeVoiceJob = scope.launch {
            voice.setThinking()
            _statusBanner.value = "Corrigiendo el mensaje…"
            val cleaned = withContext(Dispatchers.IO) {
                CarAssistantCoordinator.cleanDictatedReply(appContext, dictated)
            }.ifBlank { dictated }
            val step = IduCarReplyDialog.onCleaned(cleaned)
            Log.i(VOICE_LOG_TAG, IduCarReplyDialog.logLine(step))
            val session = target.copy(stage = step.to, pendingText = cleaned, attempt = step.attempt)
            if (step.action == IduCarReplyAction.SPEAK_CONFIRM) {
                speakThenCapture(IduCarReplyDialog.confirmQuestion(cleaned), session)
            } else {
                finishReplyDialog(session)
            }
        }
    }

    /** Ends a reply session; a read-aloud dialog dismisses the alert it read. */
    private fun finishReplyDialog(target: PendingVoiceReply) {
        voice.setPendingReply(null)
        if (target.dismissOnEnd) dismissGroup(target.group)
    }

    /** Result of the phone's RECORD_AUDIO dialog (the projection never shows one). */
    fun onMicPermissionResult(granted: Boolean) {
        if (granted) {
            voice.startListening(voice.pendingReply.value)
            return
        }
        val pending = voice.pendingReply.value
        voice.setPendingReply(null)
        if (pending != null) finishReplyDialog(pending)
        _statusBanner.value = "Activa el permiso de micrófono para hablar con IDUCar."
    }

    /**
     * Steering-wheel keys and learning mode. Returns true when the event was
     * consumed. Mirrors the phone Activity's former dispatchKeyEvent body.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        // A partially started host (projection crash guard) has no voice
        // controller yet; keys must fall through instead of crashing.
        if (!started || !::voice.isInitialized) return false

        val code = event.keyCode
        val config = garageRepo.state.value.iduCarConfig
        val isSteeringKey = VehicleMaintenancePolicy.isSteeringVoiceTrigger(code, config)

        // Web media owns single MEDIA_PLAY_PAUSE/NEXT/PREVIOUS presses while a
        // page has media. The single action is delayed 850 ms so a second press
        // still becomes the existing steering double-tap-for-voice gesture.
        val webCommand = MediaKeyDebouncePolicy.commandFor(code)
        val webMediaActive = webMediaController != null && _webMediaState.value.hasMedia
        if (!_learningSteeringKey.value && webMediaActive && webCommand != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (!config.enableSteeringDoubleTap) {
                    executeWebMediaCommand(webCommand)
                    return true
                }
                val (nextState, decision) = MediaKeyDebouncePolicy.onPress(
                    mediaKeyState,
                    code,
                    event.eventTime,
                )
                mediaKeyState = nextState
                when (decision) {
                    is MediaKeyDecision.Pending -> {
                        mediaKeyTimeoutJob?.cancel()
                        mediaKeyTimeoutJob = scope.launch {
                            delay(MediaKeyDebouncePolicy.WINDOW_MILLIS)
                            val (timeoutState, command) = MediaKeyDebouncePolicy.onTimeout(
                                mediaKeyState,
                                SystemClock.uptimeMillis(),
                            )
                            mediaKeyState = timeoutState
                            command?.let(::executeWebMediaCommand)
                        }
                    }

                    MediaKeyDecision.VoiceDoubleTap -> {
                        mediaKeyTimeoutJob?.cancel()
                        mediaKeyTimeoutJob = null
                        requestVoiceCapture(reply = null)
                    }

                    MediaKeyDecision.Ignored -> Unit
                }
            }
            // Consume repeats/ACTION_UP so the system media player never acts.
            return true
        }

        // Consume repeat and ACTION_UP for intercepted steering keys so a long
        // press (e.g. HEADSETHOOK) never leaks out to the system assistant.
        if (!_learningSteeringKey.value && isSteeringKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Log.i(TAG, "steering voice key intercepted code=$code")
                if (voice.voiceState.value == CockpitVoiceState.LISTENING) {
                    voice.stopListening()
                } else {
                    requestVoiceCapture(reply = null)
                }
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (_learningSteeringKey.value) {
                if (code == KeyEvent.KEYCODE_BACK) {
                    _learningSteeringKey.value = false
                    _statusBanner.value = "Aprendizaje cancelado."
                    return true
                }
                if (code !in UNLEARNABLE_KEYS) {
                    val label = KeyEvent.keyCodeToString(code)
                    _learningSteeringKey.value = false
                    scope.launch { garageRepo.setSteeringKey(code, label) }
                    _statusBanner.value = "Botón del volante guardado: $label"
                    voice.speak("Botón del volante guardado. Ya puedes presionarlo para hablar con IDUPI.")
                    return true
                }
            }

            if (config.enableSteeringDoubleTap &&
                (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) &&
                steeringDoubleTap.onKeyPress(code, event.eventTime)
            ) {
                Log.i(TAG, "steering double-tap intercepted code=$code")
                requestVoiceCapture(reply = null)
                return true
            }
        }
        return false
    }

    /**
     * R7d: one prompt -> one decision -> one log line with the decision kind,
     * its source and elapsed time only. The spoken text and the destination
     * are never logged.
     *
     * R9e/R10h: deterministic cancel phrases and strong commands stay instant
     * and model-free. Everything else runs the deterministic nav/media
     * policies and, when none matches, ONE PC agent turn with the action
     * contract. The old PC intent router is gone: a misheard phrase no longer
     * pays two PC turns, and the agent answers with an `ACCION:` directive the
     * phone executes. Typed prompts enter here too, through
     * [submitTypedPrompt].
     */
    private fun dispatchAssistantPrompt(spoken: String) {
        val startedAt = SystemClock.elapsedRealtime()

        // R9e: cancel phrases never wait for the model.
        val nav = IduCarNavVoicePolicy.match(spoken)
        if (nav is IduCarNavVoiceCommand.Cancel) {
            cancelOwnRoute()
            logVoiceDecision(IduCarVoiceDecision.NAV_CANCEL, startedAt, IduCarVoiceSource.FALLBACK)
            return
        }

        // R10h: "cancela", "olvídalo" or "detente" stops the running agent
        // turn without asking any model. A navigation cancel was handled above.
        if (IduCarVoiceCancelPolicy.isAssistantCancel(spoken)) {
            cancelActiveRequest(IduCarVoiceCancelReason.CANCEL_PHRASE)
            return
        }

        // R10g: strong deterministic commands run before the agent, so a
        // vehicle-status or alerts phrase is handled instantly instead of
        // waiting for the model. The fixed wire name reaches the decision log,
        // never the driver's words.
        val commandIntent = CarVoiceCommandIntentParser.parse(spoken)
        if (commandIntent != null) {
            cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
            handleVoiceCommandIntent(commandIntent)
            logVoiceDecision(
                decision = IduCarVoiceDecision.COMMAND,
                startedAt = startedAt,
                source = IduCarVoiceSource.FALLBACK,
                commandName = commandIntent.wireName,
            )
            return
        }

        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        dispatchDeterministicPrompt(spoken, nav, startedAt)
    }

    /** R7d/R10h: deterministic nav/media, otherwise the single agent turn. */
    private fun dispatchDeterministicPrompt(
        spoken: String,
        nav: IduCarNavVoiceCommand?,
        startedAt: Long,
    ) {
        val commandIntent = if (nav == null) CarVoiceCommandIntentParser.parse(spoken) else null
        val mediaIntent = if (nav == null && commandIntent == null) {
            CarMediaVoiceIntentParser.parse(spoken)
        } else {
            null
        }
        val decision = IduCarVoiceRoutePolicy.classify(
            nav = nav,
            hasCommandIntent = commandIntent != null,
            hasMediaIntent = mediaIntent != null,
            bridgeReady = isBridgeClientReady(garageRepo.state.value.iduCarConfig),
        )
        when (decision) {
            IduCarVoiceDecision.NAV_ROUTE -> startOwnRoute(
                query = (nav as IduCarNavVoiceCommand.Navigate).query,
                startedAt = startedAt,
                source = IduCarVoiceSource.FALLBACK,
            )

            IduCarVoiceDecision.NAV_CANCEL -> {
                cancelOwnRoute()
                logVoiceDecision(decision, startedAt, IduCarVoiceSource.FALLBACK)
            }

            IduCarVoiceDecision.COMMAND -> {
                handleVoiceCommandIntent(commandIntent)
                logVoiceDecision(
                    decision = decision,
                    startedAt = startedAt,
                    source = IduCarVoiceSource.FALLBACK,
                    commandName = commandIntent?.wireName,
                )
            }

            IduCarVoiceDecision.MEDIA -> {
                handleMediaVoiceIntent(mediaIntent)
                logVoiceDecision(decision, startedAt, IduCarVoiceSource.FALLBACK)
            }

            IduCarVoiceDecision.BRIDGE,
            IduCarVoiceDecision.ASSISTANT,
            -> askAssistant(decision, spoken, startedAt, IduCarVoiceSource.FALLBACK)
        }
    }

    private fun assistantDecision(): IduCarVoiceDecision =
        if (isBridgeClientReady(garageRepo.state.value.iduCarConfig)) {
            IduCarVoiceDecision.BRIDGE
        } else {
            IduCarVoiceDecision.ASSISTANT
        }

    /**
     * R10h: one car agent turn for an ambiguous/question prompt.
     *
     * It runs on [voiceHostScope] as [activeAgentJob], so media, navigation,
     * command prompts and tab taps never cancel it; only a new assistant
     * question (which replaces it), an explicit cancel phrase, an orb cancel or
     * the host release does. The orb is THINKING at once, the banner shows
     * "Pensando…" and then elapsed time and steps, and after 6 s the phone says
     * once that it is still working. When the answer arrives it is parsed for
     * an `ACCION:` directive: a valid one runs through the existing handlers
     * and only the spoken remainder is read; an invalid one is ignored and the
     * remainder spoken; a plain answer is spoken whole.
     */
    private fun askAssistant(
        decision: IduCarVoiceDecision,
        spoken: String,
        startedAt: Long,
        source: IduCarVoiceSource,
    ) {
        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        cancelAgentTurn(IduCarVoiceCancelReason.NEW_PROMPT)
        voice.setThinking()
        _statusBanner.value = IduCarAgentTurnBanner.THINKING
        val agentStartedAt = SystemClock.elapsedRealtime()
        Log.i(VOICE_LOG_TAG, IduCarAgentTurnLog.started())
        activeAgentJob = voiceHostScope.launch {
            val self = currentCoroutineContext()[Job]
            val steps = AtomicInteger(0)
            val pcOutcome = AtomicReference<CarPcTurnOutcome?>(null)
            var slowNoticeSpoken = false
            var finished = false
            var outcomeToken = "failed"
            val ticker = launch {
                while (true) {
                    delay(1_000L)
                    val elapsed = SystemClock.elapsedRealtime() - agentStartedAt
                    _statusBanner.value = IduCarAgentTurnBanner.progress(elapsed, steps.get())
                    if (!slowNoticeSpoken &&
                        elapsed >= IduCarAgentTurnBanner.SLOW_NOTICE_AFTER_MS
                    ) {
                        slowNoticeSpoken = true
                        voice.speak(IduCarAgentTurnBanner.SLOW_NOTICE_REPLY)
                    }
                }
            }
            try {
                val cfg = garageRepo.state.value.iduCarConfig
                val answer = withContext(Dispatchers.IO) {
                    if (isBridgeClientReady(cfg)) {
                        when (
                            val remote = IduCarBridgeClient.askAssistant(
                                cfg.bridgeHostIp,
                                cfg.bridgePort,
                                cfg.bridgeToken,
                                spoken,
                            )
                        ) {
                            is BridgeCallResult.Ok -> remote.data.message
                            is BridgeCallResult.Error -> CarAssistantCoordinator.handlePrompt(
                                context = appContext,
                                rawPrompt = spoken,
                                allowRouteDirective = true,
                                agentInstruction = IduCarActionDirective.SYSTEM_INSTRUCTION,
                                onPcOutcome = { pcOutcome.set(it) },
                                onPcTurn = { turn -> steps.set(turn.steps.size) },
                            )
                        }
                    } else {
                        CarAssistantCoordinator.handlePrompt(
                            context = appContext,
                            rawPrompt = spoken,
                            allowRouteDirective = true,
                            agentInstruction = IduCarActionDirective.SYSTEM_INSTRUCTION,
                            onPcOutcome = { pcOutcome.set(it) },
                            onPcTurn = { turn -> steps.set(turn.steps.size) },
                        )
                    }
                }

                val action = IduCarActionDirective.parse(answer)
                outcomeToken = when {
                    action != null -> carActionToken(action)
                    else -> pcOutcomeToken(pcOutcome.get()) ?: "answer"
                }
                var spokenText = IduCarActionDirective.spokenRemainder(answer)
                if (action != null) {
                    executeCarAction(action, startedAt)
                } else {
                    val place = IduCarNavRouteHandoff.parse(answer)
                    if (place != null) {
                        // R7d: the on-device model handed a destination to the
                        // own route; start it instead of reading "RUTA: …"
                        // aloud. R9a: the route runs on the host scope, so
                        // finishing this agent job never cancels it.
                        voice.setThinking()
                        _statusBanner.value = "Buscando $place…"
                        startNavJob { runOwnRoute(place) }
                        spokenText = ""
                    }
                }
                if (spokenText.isNotBlank()) {
                    _statusBanner.value = spokenText
                    voice.speak(spokenText)
                } else if (action == null) {
                    voice.setIdle()
                }
                finished = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "agent turn failed: ${error.javaClass.simpleName}")
                outcomeToken = "failed"
                _statusBanner.value = "No se pudo completar la consulta en este momento."
                voice.speak("No se pudo completar la consulta en este momento.")
                finished = true
            } finally {
                ticker.cancel()
                if (finished) {
                    Log.i(
                        VOICE_LOG_TAG,
                        IduCarAgentTurnLog.done(
                            outcome = outcomeToken,
                            elapsedMs = SystemClock.elapsedRealtime() - agentStartedAt,
                            steps = steps.get(),
                        ),
                    )
                }
                if (activeAgentJob === self) activeAgentJob = null
                logVoiceDecision(decision, startedAt, source)
            }
        }
    }

    /** R10h: one validated directive through the existing cockpit handlers. */
    private fun executeCarAction(action: IduCarAction, startedAt: Long) {
        // The agent turn set THINKING; each handler decides the next state.
        voice.setIdle()
        when (action) {
            is IduCarAction.Route -> startOwnRoute(
                query = action.destination,
                startedAt = startedAt,
                source = IduCarVoiceSource.AI,
            )

            IduCarAction.CancelRoute -> {
                cancelOwnRoute()
                logVoiceDecision(IduCarVoiceDecision.NAV_CANCEL, startedAt, IduCarVoiceSource.AI)
            }

            is IduCarAction.Command -> {
                handleVoiceCommandIntent(action.command)
                logVoiceDecision(
                    decision = IduCarVoiceDecision.COMMAND,
                    startedAt = startedAt,
                    source = IduCarVoiceSource.AI,
                    commandName = action.command.wireName,
                )
            }

            is IduCarAction.Media -> {
                handleMediaVoiceIntent(CarMediaVoiceIntent.Transport(action.command))
                logVoiceDecision(IduCarVoiceDecision.MEDIA, startedAt, IduCarVoiceSource.AI)
            }

            IduCarAction.Briefing -> {
                runAlertsBriefing()
                logVoiceDecision(
                    decision = IduCarVoiceDecision.COMMAND,
                    startedAt = startedAt,
                    source = IduCarVoiceSource.AI,
                    commandName = CarVoiceCommandIntent.ReadAlertsSummary.wireName,
                )
            }
        }
    }

    /** R10h: the fixed log token of one executed directive. */
    private fun carActionToken(action: IduCarAction): String = when (action) {
        is IduCarAction.Route -> "action:route"
        IduCarAction.CancelRoute -> "action:cancel_route"
        is IduCarAction.Command -> "action:command"
        is IduCarAction.Media -> "action:media"
        IduCarAction.Briefing -> "action:briefing"
    }

    /** R10h: the PC wait's stop reason, or null when the PC answered. */
    private fun pcOutcomeToken(outcome: CarPcTurnOutcome?): String? = when (outcome) {
        is CarPcTurnOutcome.Answer, null -> null
        CarPcTurnOutcome.Unreachable -> "unreachable"
        CarPcTurnOutcome.Failed -> "failed"
        is CarPcTurnOutcome.TimedOut -> outcome.reason.token
    }

    private fun logVoiceDecision(
        decision: IduCarVoiceDecision,
        startedAt: Long,
        source: IduCarVoiceSource,
        commandName: String? = null,
    ) {
        Log.i(
            VOICE_LOG_TAG,
            IduCarVoiceRoutePolicy.logLine(
                decision = decision,
                elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                source = source,
                commandName = commandName,
            ),
        )
    }

    /**
     * R9a: navigation work runs on [voiceHostScope] and is tracked apart from
     * the cancellable assistant job. The decision log covers both the spoken
     * prompt and the local-AI hand-off.
     */
    private fun startNavJob(
        startedAt: Long = SystemClock.elapsedRealtime(),
        source: IduCarVoiceSource = IduCarVoiceSource.FALLBACK,
        block: suspend () -> Unit,
    ) {
        activeNavJob = voiceHostScope.launch {
            try {
                block()
            } finally {
                logVoiceDecision(IduCarVoiceDecision.NAV_ROUTE, startedAt, source)
            }
        }
    }

    /**
     * Geocodes the spoken destination, fetches the OSRM route, draws it on the
     * mini map and opens Waze navigating to it. The reply stays short and
     * neutral because the owner is driving.
     */
    private fun startOwnRoute(
        query: String,
        startedAt: Long = SystemClock.elapsedRealtime(),
        source: IduCarVoiceSource = IduCarVoiceSource.FALLBACK,
    ) {
        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        voice.setThinking()
        _statusBanner.value = "Buscando $query…"
        startNavJob(startedAt, source) { runOwnRoute(query) }
    }

    private suspend fun runOwnRoute(query: String) {
        val origin = currentOrigin()
        // R9a: Google Places answers first when the owner configured a key; the
        // same call also brings the other candidates of the source that won.
        val result = withContext(Dispatchers.IO) {
            IduCarGeocoder.searchDetailed(query, origin, placesClient)
        }
        val place = result.place
        if (place == null) {
            // R8c: Waze finds places OSM lacks. Hand the raw destination to the
            // navigation app's own search instead of stopping at "no encontré".
            // The own-route line is skipped: there is no point to draw.
            // R9a: the hand-off is not cancellable, so a cancel that lands in
            // the geocode window never swallows the navigation app launch.
            withContext(NonCancellable) {
                Log.i(VOICE_LOG_TAG, "route: destination not found (${result.kind}); searching in the navigation app")
                IduCarRouteSession.stop()
                val answer = IduCarNavReplyPolicy.searchingInWaze(query)
                _statusBanner.value = answer
                platform.searchDestination(query)
                voice.speak(answer)
                clearPlaceOptions()
            }
            return
        }
        startRouteTo(place, origin, result.candidates)
    }

    /**
     * R9a: the final hand-off. A cancel that lands while OSRM is answering
     * stops before Waze opens; once the route is ready, `navigateTo` and the
     * spoken reply run to completion.
     */
    private suspend fun startRouteTo(
        place: IduCarGeocodedPlace,
        origin: IduCarRoutePoint?,
        candidates: List<IduCarGeocodedPlace>,
    ) {
        val route = IduCarRouteSession.start(
            destination = IduCarRouteDestination(
                latitude = place.latitude,
                longitude = place.longitude,
                label = place.label,
            ),
            origin = origin,
        )
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            if (route == null) {
                // Waze routes on its own, so it still opens without our line.
                Log.i(VOICE_LOG_TAG, "route: no own route (origin=${origin != null}); opening Waze anyway")
                platform.navigateTo(place.latitude, place.longitude)
                val answer = IduCarNavReplyPolicy.wazeOnly(place.label)
                _statusBanner.value = answer
                voice.speak(answer)
            } else {
                platform.navigateTo(place.latitude, place.longitude)
                val answer = IduCarNavReplyPolicy.routeSummary(
                    label = place.label,
                    distanceMeters = route.distanceMeters,
                    durationSeconds = route.durationSeconds,
                )
                _statusBanner.value = answer
                voice.speak(answer)
            }
            publishPlaceOptions(place, candidates, origin)
        }
    }

    private fun currentOrigin(): IduCarRoutePoint? =
        _lastLocation.value?.let { location ->
            IduCarRoutePoint(location.latitude, location.longitude)
        } ?: freshestLastKnown(appContext)?.let { IduCarRoutePoint(it.latitude, it.longitude) }

    /**
     * R9a: the cockpit (R9b) shows the other places of the same source. The
     * list lives 15 s, or until the driver picks one, cancels or asks again.
     */
    private fun publishPlaceOptions(
        chosen: IduCarGeocodedPlace,
        candidates: List<IduCarGeocodedPlace>,
        origin: IduCarRoutePoint?,
    ) {
        placeOptionsJob?.cancel()
        placeOptionsJob = null
        placeCandidates = IduCarPlaceOptionsPolicy.ordered(
            chosen = chosen,
            candidates = candidates,
            limit = PLACE_OPTIONS_LIMIT,
        )
        _placeOptions.value = placeCandidates.map {
            IduCarPlaceOptionsPolicy.option(it, origin)
        }
        if (placeCandidates.isEmpty()) return
        placeOptionsJob = voiceHostScope.launch {
            delay(PLACE_OPTIONS_TTL_MILLIS)
            placeCandidates = emptyList()
            _placeOptions.value = emptyList()
        }
    }

    /** R9b: the driver tapped the candidate at [index]; reroute to it. */
    fun choosePlaceOption(index: Int) {
        val place = placeCandidates.getOrNull(index) ?: return
        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        voice.setThinking()
        _statusBanner.value = "Buscando ${place.label}…"
        startNavJob { startRouteTo(place, currentOrigin(), emptyList()) }
    }

    private fun clearPlaceOptions() {
        placeOptionsJob?.cancel()
        placeOptionsJob = null
        placeCandidates = emptyList()
        _placeOptions.value = emptyList()
    }

    private fun cancelOwnRoute() {
        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        IduCarRouteSession.stop()
        _statusBanner.value = IduCarNavReplyPolicy.CANCELLED
        voice.speak(IduCarNavReplyPolicy.CANCELLED)
    }

    private fun sendVoiceReply(target: PendingVoiceReply, spokenText: String) {
        // Sending a short reply must not kill a navigation already resolving.
        cancelVoiceWork(IduCarVoiceCancelReason.OTHER)
        voice.setThinking()
        activeVoiceJob = scope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val targetIds = target.group.items.map { it.id }.filter { it.isNotBlank() }
            val (sent, msg) = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (
                        val res = IduCarBridgeClient.sendReply(
                            hostIp = cfg.bridgeHostIp,
                            port = cfg.bridgePort,
                            token = cfg.bridgeToken,
                            conversationKey = target.conversationKey,
                            replyText = spokenText,
                            itemIds = targetIds,
                        )
                    ) {
                        is BridgeCallResult.Ok -> res.data.ok to res.data.message
                        is BridgeCallResult.Error -> false to res.message
                    }
                } else {
                    val outcome = CarAssistantCoordinator.replyToAlert(
                        context = appContext,
                        conversationKey = target.conversationKey,
                        replyText = spokenText,
                    )
                    outcome.sent to outcome.message
                }
            }
            if (sent) {
                if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
                    _remoteBridge.value = _remoteBridge.value.copy(
                        groups = _remoteBridge.value.groups.filterNot { it.conversationKey == target.conversationKey },
                        replyableKeys = _remoteBridge.value.replyableKeys - target.conversationKey,
                    )
                } else {
                    dismissGroup(target.group)
                }
                _statusBanner.value = "Respuesta enviada a ${target.senderLabel}: $spokenText"
                voice.speak("Respuesta enviada a ${target.senderLabel}.")
            } else {
                _statusBanner.value = msg
                voice.speak(msg)
            }
        }
    }

    fun runAlertsBriefing() {
        cancelVoiceWork(IduCarVoiceCancelReason.NEW_PROMPT)
        voice.stopListening(releaseFocus = false)
        voice.setThinking()
        _statusBanner.value = "Preparando resumen de alertas…"
        activeVoiceJob = scope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val script = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (val res = IduCarBridgeClient.fetchBriefing(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken)) {
                        is BridgeCallResult.Ok -> res.data.message
                        is BridgeCallResult.Error -> {
                            val snap = _remoteBridge.value
                            CarAudioPolicy.buildGroupedBriefingFallback(
                                com.idupi.app.data.car.DrivingAlertsPartition(
                                    relevantItems = snap.groups.flatMap { it.items },
                                    groups = snap.groups,
                                    filteredNoiseCount = snap.filteredNoiseCount,
                                )
                            )
                        }
                    }
                } else {
                    val notices = InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
                    val silenced = runCatching {
                        SettingsProvider.repository.inboxSettings.first().silencedConversations
                    }.getOrDefault(emptySet())
                    CarAssistantCoordinator.synthesizeAlertsBriefing(notices, silenced)
                }
            }
            _statusBanner.value = script
            if (script.isNotBlank()) chime().play()
            voice.speak(script)
        }
    }

    fun speakSingleGroup(group: CarAlertGroup) {
        val newest = group.newest
        val body = newest.summary.ifBlank { newest.text }
        val clean = CarAudioPolicy.cleanForCarTts(body, maxChars = 320)
        val effectiveCount = maxOf(group.count, newest.stackCount)
        val countPrefix = if (effectiveCount > 1) " ($effectiveCount mensajes)" else ""
        val script = "${group.senderLabel} en ${group.appLabel}$countPrefix: $clean"
        _statusBanner.value = script
        // Only a fully completed utterance dismisses the spoken alert. An
        // interruption leaves it in the list (the policy is tested). R9d: a
        // completed read offers the reply dialog instead of dismissing at once.
        chime().play()
        voice.speak(script, onDone = {
            voiceHostScope.launch { beginReplyDialog(group, dismissOnEnd = true) }
        })
    }

    fun speakVehicleBriefing() {
        val state = garageRepo.state.value
        val snapshot = signalBus.snapshot.value
        val nowMillis = System.currentTimeMillis()
        val live = VehicleLiveSnapshot(
            coolantC = snapshot.fresh(IduCarSignal.COOLANT_C, nowMillis)?.value,
            batteryV = snapshot.fresh(IduCarSignal.VOLTAGE_V, nowMillis)?.value,
            rpm = snapshot.fresh(IduCarSignal.RPM, nowMillis)?.value,
            speedKmh = snapshot.fresh(IduCarSignal.SPEED_KMH, nowMillis)?.value,
        )
        val script = VehicleSpokenStatusPolicy.build(
            state = state,
            today = LocalDate.now(),
            live = live,
        )
        _statusBanner.value = script
        voice.speak(script)
    }

    fun toggleRecorder() {
        val result = if (OfflineVoiceRecorder.isRecording.value) {
            OfflineVoiceRecorder.stop(context)
        } else {
            voice.stopSpeaking()
            voice.stopListening()
            OfflineVoiceRecorder.start(context)
        }
        _statusBanner.value = result.message
        if (!OfflineVoiceRecorder.isRecording.value) voice.speak(result.message)
    }

    fun dismissGroup(group: CarAlertGroup) {
        val cfg = garageRepo.state.value.iduCarConfig
        if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            val visibleIds = group.items.map { it.id }.filter { it.isNotBlank() }
            _remoteBridge.value = _remoteBridge.value.copy(
                groups = _remoteBridge.value.groups.filterNot { it.conversationKey == group.conversationKey },
                replyableKeys = _remoteBridge.value.replyableKeys - group.conversationKey,
            )
            if (isBridgeClientReady(cfg) && visibleIds.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    IduCarBridgeClient.dismiss(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, visibleIds, group.conversationKey)
                }
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismiss(group.items)
        }
    }

    fun dismissAllAlerts() {
        val cfg = garageRepo.state.value.iduCarConfig
        if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            // M4: send ONLY the exact IDs currently visible on screen, never newly arrived unseen items.
            val visibleIds = _remoteBridge.value.groups
                .flatMap { it.items }
                .map { it.id }
                .filter { it.isNotBlank() }
                .distinct()
            _remoteBridge.value = _remoteBridge.value.copy(groups = emptyList(), replyableKeys = emptySet())
            if (isBridgeClientReady(cfg) && visibleIds.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    IduCarBridgeClient.dismiss(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, visibleIds, null)
                }
            }
            _statusBanner.value = "Alertas despejadas."
            return
        }
        scope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismissAll(emptyList())
        }
        _statusBanner.value = "Alertas despejadas."
    }

    fun refreshInstalledApps() {
        scope.launch(Dispatchers.IO) {
            _installedApps.value = garageRepo.loadInstalledLaunchableApps()
        }
    }

    fun launchQuickApp(app: CarQuickApp) {
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
                .onFailure { _statusBanner.value = "No se pudo abrir ${app.label}." }
        } else {
            _statusBanner.value = "${app.label} ya no está instalada."
        }
    }

    fun refreshHomeDevices() {
        scope.launch(Dispatchers.IO) {
            _homeDevices.value = lanRepo.devices().filter { it.driver != null }
        }
    }

    fun executeHomeAction(device: LanDevice, action: LanAction) {
        _homeActionFeedback.value = "Enviando a ${device.name}…"
        scope.launch(Dispatchers.IO) {
            val result = lanRepo.execute(device, action)
            _homeActionFeedback.value = "${device.name}: ${result.text}"
            withContext(Dispatchers.Main) {
                voice.speak("${device.name}: ${result.text}")
            }
        }
    }

    private fun isBridgeClientReady(cfg: IduCarConfig): Boolean =
        cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT &&
            IduCarBridgeProtocol.isAllowedBridgeHost(cfg.bridgeHostIp, allowTailscaleCgnat = true) &&
            IduCarBridgeProtocol.isValidSessionToken(cfg.bridgeToken)

    private fun observeRemoteBridgeLoop(lifecycle: Lifecycle) {
        bridgeLoopJob = scope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val cfg = garageRepo.state.value.iduCarConfig
                    if (cfg.bridgeRole != IduCarBridgeRole.CAR_CLIENT) {
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    if (!isBridgeClientReady(cfg)) {
                        _remoteBridge.value = _remoteBridge.value.copy(
                            connected = false,
                            statusLabel = "Emparejar puente",
                        )
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    // Pause background polling after an auth rejection until the owner re-pairs with a new token.
                    if (pausedAuthForToken == cfg.bridgeToken) {
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    when (val res = IduCarBridgeClient.fetchAlerts(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken)) {
                        is BridgeCallResult.Ok -> {
                            pausedAuthForToken = null
                            consecutiveAuthFailures = 0
                            val groups = res.data.groups.map { IduCarBridgeProtocol.mapDtoToGroup(it) }
                            val replyable = res.data.groups.filter { it.canReply }.map { it.conversationKey }.toSet()
                            _remoteBridge.value = RemoteBridgeSnapshot(
                                connected = true,
                                groups = groups,
                                replyableKeys = replyable,
                                filteredNoiseCount = res.data.filteredNoiseCount,
                                statusLabel = "Teléfono OK",
                            )
                            maybeSpeakUrgentGroup(cfg, groups)
                        }
                        is BridgeCallResult.Error -> {
                            if (res.authFailed) {
                                consecutiveAuthFailures += 1
                                if (consecutiveAuthFailures >= MAX_CONSECUTIVE_AUTH_FAILURES) {
                                    pausedAuthForToken = cfg.bridgeToken
                                }
                            } else {
                                consecutiveAuthFailures = 0
                            }
                            _remoteBridge.value = _remoteBridge.value.copy(
                                connected = false,
                                statusLabel = if (pausedAuthForToken == cfg.bridgeToken) "Re-emparejar" else "Sin enlace",
                            )
                        }
                    }
                    delay(BRIDGE_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun maybeSpeakUrgentGroup(config: IduCarConfig, groups: List<CarAlertGroup>) {
        if (!config.speakHighAlertsAutomatically) return
        if (voice.voiceState.value != CockpitVoiceState.IDLE || OfflineVoiceRecorder.isRecording.value) return
        val urgent = groups.firstOrNull { it.newest.importance == InboxImportance.HIGH } ?: return
        val newestId = urgent.newest.id
        if (newestId == lastAutoSpokenNoticeId) return
        // Persisted across car sessions/process restarts: never auto-speak the
        // same notice twice, even if the previous speech was interrupted.
        if (!heardAlerts.shouldAnnounce(newestId)) return
        if (!autoSpeakThrottle.shouldAudiblyAlert(urgent.conversationKey, System.currentTimeMillis())) return
        lastAutoSpokenNoticeId = newestId
        heardAlerts.markAnnounced(newestId)
        speakSingleGroup(urgent)
    }

    private fun observeUrgentIncomingAlerts(lifecycle: Lifecycle) {
        val provider = InboxLocalNoticesProvider.getOrNull() ?: return
        urgentAlertsJob = scope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                provider.state.collect { snapshot ->
                    val config = garageRepo.state.value.iduCarConfig
                    if (config.bridgeRole == IduCarBridgeRole.CAR_CLIENT) return@collect
                    val partition = CarAudioPolicy.partitionDrivingAlerts(snapshot?.items.orEmpty())
                    maybeSpeakUrgentGroup(config, partition.groups)
                }
            }
        }
    }

    companion object {
        const val IDLE_STATUS_BANNER = "Toca el orbe o pulsa el botón del volante para hablar."
        const val CANCELLED_STATUS_BANNER = "Solicitud cancelada."
        private const val TAG = "IduCar"
        private const val VOICE_LOG_TAG = "IduCarVoice"
        private const val BRIDGE_POLL_INTERVAL_MS = 3_000L
        private const val MAX_CONSECUTIVE_AUTH_FAILURES = 3

        /** R9a/R9b: destination candidates and how long they stay offered. */
        private const val PLACE_OPTIONS_LIMIT = 3
        private const val PLACE_OPTIONS_TTL_MILLIS = 15_000L

        /** R9d: a long draft would stall the spoken offer; fall back to dictation. */
        private const val SUGGESTION_DRAFT_BUDGET_MS = 12_000L

        /** System/volume keys that learning mode must never hijack. */
        private val UNLEARNABLE_KEYS = setOf(
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
        )
    }
}

/**
 * Renders the shared cockpit for [host]. All collection and derivation lives
 * here, identical to the phone Activity's former setContent block, so the car
 * screen and the phone see the same state and run the same callbacks.
 */
@Composable
internal fun IduCarCockpitHostContent(host: IduCarCockpitHost) {
    val garage by host.garageState.collectAsState()
    val vState by host.voiceState.collectAsState()
    val transcript by host.liveTranscript.collectAsState()
    val replyTarget by host.pendingReply.collectAsState()
    val banner by host.statusBanner.collectAsState()
    val learning by host.learningSteeringKey.collectAsState()
    val tab by host.activeTab.collectAsState()
    val lanList by host.homeDevices.collectAsState()
    val homeMsg by host.homeActionFeedback.collectAsState()
    val allApps by host.installedApps.collectAsState()
    val remote by host.remoteBridge.collectAsState()
    val isLauncher by host.launcherEnabled.collectAsState()
    val isProjected by host.projectedCarDisplay.collectAsState()
    val driving by host.drivingState.collectAsState()
    val gpsSpeedGranted by host.gpsSpeedPermissionGranted.collectAsState()
    // Phone GPS speed feeds the driving scene and the driving restrictions.
    IduCarGpsSpeedFeed(
        permissionKey = gpsSpeedGranted,
        onSpeedKmh = host::updateGpsSpeedKmh,
        onLocation = host::updateLastLocation,
    )
    val obd by host.obdState.collectAsState()
    val carNight by host.carNightMode.collectAsState()
    val lastLocation by host.lastLocation.collectAsState()
    val driveTrip by host.driveTrip.collectAsState()
    val videoAccess by host.videoAccess.collectAsState()
    val activeConsent by host.activeConsent.collectAsState()
    val webMediaState by host.webMediaState.collectAsState()
    val pendingWebUrl by host.pendingWebUrl.collectAsState()
    val currentWebApp by host.currentWebApp.collectAsState()
    val placeOptions by host.placeOptions.collectAsState()
    val webApps = remember(garage.iduCarConfig.customWebApps) {
        IduCarWebApps.all(garage.iduCarConfig.customWebApps)
    }
    val recording by OfflineVoiceRecorder.isRecording.collectAsState()
    val inboxSettings by SettingsProvider.repository.inboxSettings
        .collectAsState(initial = InboxSettings())
    val emptyNotices = remember { MutableStateFlow<InboxLocalNoticeState?>(null) }
    val noticesState by (InboxLocalNoticesProvider.getOrNull()?.state ?: emptyNotices).collectAsState()

    // Re-evaluate AUTO at least once a minute so the cockpit switches by
    // itself at dawn/dusk; the 30 s tick keeps a minute boundary worst-case.
    val now by produceState(initialValue = ZonedDateTime.now()) {
        while (true) {
            delay(30_000L)
            value = ZonedDateTime.now()
        }
    }
    val nightMode = IduCarThemePolicy.isNight(
        mode = garage.iduCarConfig.themeMode,
        carNight = carNight,
        location = lastLocation,
        now = now,
    )

    val localPartition = remember(noticesState?.revision, noticesState?.items) {
        CarAudioPolicy.partitionDrivingAlerts(noticesState?.items.orEmpty())
    }
    val isCarClient = garage.iduCarConfig.bridgeRole == IduCarBridgeRole.CAR_CLIENT
    val activeGroups = if (isCarClient) remote.groups else localPartition.groups
    val activeNoiseCount = if (isCarClient) remote.filteredNoiseCount else localPartition.filteredNoiseCount
    val remoteReplyableKeys = if (isCarClient) remote.replyableKeys else null

    IduCarCockpitScreen(
        garage = garage,
        groups = activeGroups,
        remoteReplyableKeys = remoteReplyableKeys,
        filteredNoiseCount = activeNoiseCount,
        projectedCarDisplay = isProjected,
        drivingState = driving,
        signalBus = host.signalBus,
        trip = driveTrip,
        gpsSpeedPermissionGranted = gpsSpeedGranted,
        obdState = obd.takeIf {
            garage.iduCarConfig.obdEnabled &&
                garage.iduCarConfig.obdDeviceAddress != null
        },
        nightMode = nightMode,
        location = lastLocation,
        videoAccess = videoAccess,
        activeConsent = activeConsent,
        webMediaState = webMediaState,
        webApps = webApps,
        currentWebApp = currentWebApp,
        pendingWebUrl = pendingWebUrl,
        launcherEnabled = isLauncher,
        installedApps = allApps,
        voiceState = vState,
        liveTranscript = transcript,
        statusBanner = banner,
        learningSteeringKey = learning,
        activeTab = tab,
        isRecording = recording,
        replyTarget = replyTarget,
        homeDevices = lanList,
        homeFeedback = homeMsg,
        onSelectTab = { selected -> host.runAction("seleccionar pestaña") { host.selectTab(selected) } },
        onVoiceOrbClick = { host.runAction("voz") { host.onVoiceOrbClick() } },
        onOrbCancel = {
            host.runAction("cancelar voz") {
                host.cancelActiveRequest(IduCarVoiceCancelReason.SWIPE)
            }
        },
        onTypingRequested = {
            host.runAction("escribir al asistente") { host.requestTypedPrompt() }
        },
        placeOptions = placeOptions,
        onPlaceOptionSelected = { index ->
            host.runAction("elegir destino") { host.choosePlaceOption(index) }
        },
        onDeviceAiEnabled = inboxSettings.onDeviceOfflineAiEnabled,
        onToggleOnDeviceAi = { enabled ->
            host.runAction("IA local") { host.setOnDeviceOfflineAiEnabled(enabled) }
        },
        onReadSummary = { host.runAction("resumen de alertas") { host.runAlertsBriefing() } },
        onToggleRecorder = { host.runAction("grabadora") { host.toggleRecorder() } },
        onVehicleStatus = { host.runAction("estado del vehículo") { host.speakVehicleBriefing() } },
        onReadAlert = { group -> host.runAction("leer alerta") { host.speakSingleGroup(group) } },
        onVoiceReplyAlert = { group -> host.runAction("responder alerta") { host.requestVoiceReply(group) } },
        onDismissAlert = { group -> host.runAction("descartar alerta") { host.dismissGroup(group) } },
        onDismissAllAlerts = { host.runAction("limpiar alertas") { host.dismissAllAlerts() } },
        onLaunchQuickApp = { app -> host.runAction("abrir app") { host.launchQuickApp(app) } },
        onTogglePinApp = { app -> host.runAction("fijar app") { host.togglePinApp(app) } },
        onRefreshApps = { host.runAction("actualizar apps") { host.refreshInstalledApps() } },
        onOpenMainApp = { host.runAction("abrir IDUPI") { host.platform.openMainApp() } },
        onOpenAndroidSettings = { host.runAction("abrir ajustes") { host.platform.openAndroidSettings() } },
        onOpenHomeSettings = { host.runAction("ajustes del launcher") { host.platform.openHomeSettings() } },
        onRequestLocationPermission = {
            host.runAction("permiso de ubicación") { host.requestLocationPermission() }
        },
        onToggleLearnKey = {
            if (host.allowTopBarInput()) {
                host.runAction("aprendizaje del volante") { host.toggleLearnKey() }
            }
        },
        onSelectThemeMode = { mode ->
            host.runAction("tema") { host.setThemeMode(mode) }
        },
        onToggleSteeringDoubleTap = { enabled ->
            host.runAction("doble toque del volante") { host.setSteeringDoubleTap(enabled) }
        },
        onClearSteeringKey = {
            host.runAction("borrar botón del volante") { host.clearSteeringKey() }
        },
        onConsumePendingWebUrl = { host.consumePendingWebUrl() },
        onSignVideoConsent = { purpose, url ->
            host.runAction("consentimiento") { host.signVideoConsent(purpose, url) }
        },
        onWebMediaStateChanged = { state ->
            host.runAction("estado de media") { host.updateWebMediaState(state) }
        },
        onWebControllerChanged = { controller -> host.setWebMediaController(controller) },
        onAddCurrentSite = { url -> host.runAction("agregar sitio") { host.addCurrentWebSite(url) } },
        onOpenWebApp = { app -> host.runAction("abrir web") { host.openWebApp(app) } },
        onRemoveCustomWebApp = { id -> host.runAction("quitar sitio") { host.removeCustomWebApp(id) } },
        onOpenNativeNavigation = { target ->
            host.runAction("navegación nativa") { host.openNativeNavigation(target) }
        },
        onEnterImmersive = { host.runAction("pantalla completa") { host.enterImmersive() } },
        onExitImmersive = { host.leaveImmersiveForCockpit() },
        onImmersiveBubblePositionChanged = { edge, fraction ->
            host.setImmersiveBubblePosition(edge, fraction)
        },
        onWebMediaToggle = { host.runAction("media") { host.webMediaToggle() } },
        onWebMediaSeek = { delta -> host.runAction("media") { host.webMediaSeek(delta) } },
        onWebMediaNext = { host.runAction("media") { host.webMediaNext() } },
        onWebMediaPrevious = { host.runAction("media") { host.webMediaPrevious() } },
        onRunLanAction = { device, action -> host.runAction("acción del hogar") { host.executeHomeAction(device, action) } },
        onExit = {
            if (host.allowTopBarInput()) {
                host.runAction("salir") { host.platform.exit() }
            }
        },
    )
}
