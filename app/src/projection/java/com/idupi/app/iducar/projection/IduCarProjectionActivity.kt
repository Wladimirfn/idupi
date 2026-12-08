package com.idupi.app.iducar.projection

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.google.android.apps.auto.sdk.CarActivity
import com.idupi.app.MainActivity
import com.idupi.app.data.vehicle.IduCarDriveLogRecorder
import com.idupi.app.data.vehicle.IduCarLauncherManager
import com.idupi.app.data.vehicle.IduCarNativeNavTarget
import com.idupi.app.data.vehicle.IduCarNativeNavigation
import com.idupi.app.data.vehicle.obd.ObdRepository
import com.idupi.app.data.vehicle.obd.ObdRepositoryProvider
import com.idupi.app.data.vehicle.nav.IduCarRouteSession
import com.idupi.app.ui.iducar.CockpitTab
import com.idupi.app.ui.iducar.IduCarCockpitHost
import com.idupi.app.ui.iducar.IduCarCockpitHostContent
import com.idupi.app.ui.iducar.IduCarPlatform
import com.idupi.app.ui.iducar.IduCarTypedPromptLauncher
import com.idupi.app.ui.navigation.AppNavigationIntents
import com.idupi.app.ui.navigation.Screen
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The car-screen activity for IDUCar's Android Auto PROJECTION mode.
 *
 * The 2019 SDK's [CarActivity] is not a ComponentActivity (it is a
 * ContextWrapper hosted by Android Auto), so it brings no lifecycle, saved
 * state or ViewModel store. ComposeView requires all three on the view tree,
 * so this class implements them and drives them from the callbacks the car
 * host invokes.
 *
 * Since T3 it hosts the same [IduCarCockpitHost] as the phone: the real
 * cockpit renders on the car display with the phone's state and behaviour.
 * The host is created inside a crash guard because a failure here must not
 * take down the IDUPI process (bubble and services included).
 */
class IduCarProjectionActivity :
    CarActivity(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner,
    OnBackPressedDispatcherOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private val backDispatcher = OnBackPressedDispatcher()

    private var host: IduCarCockpitHost? = null
    private var projectionScope: CoroutineScope? = null
    private var sensors: IduCarProjectionSensors? = null
    private var driveLog: IduCarDriveLogRecorder? = null

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override val onBackPressedDispatcher: OnBackPressedDispatcher
        get() = backDispatcher

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Same order ComponentActivity uses: attach the registry, restore the
        // saved state, then move the lifecycle to CREATED before the first
        // composition is created.
        savedStateController.performAttach()
        savedStateController.performRestore(savedInstanceState)

        // A cockpit must survive display changes (day/night, size) instead of
        // being recreated in the middle of a drive.
        setIgnoreConfigChanges(0xFFFFFFFF.toInt())

        // Keep the car screen on while IDUCar is projected.
        c()?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hideCarChrome()

        // R9d: the phone's logcat ring can evict a whole drive. Keep our own
        // content-free lines while the projection runs; start before the host
        // so startup failures are recorded too.
        driveLog = runCatching { IduCarDriveLogRecorder(this).also { it.start() } }
            .onFailure { Log.w(TAG, "drive log recorder failed to start: ${it.javaClass.simpleName}") }
            .getOrNull()

        val scope = createGuardedScope()
        projectionScope = scope
        val platform = projectionPlatform()
        val created = runCatching {
            IduCarCockpitHost(this, scope, platform, guardActions = true)
        }
        host = created.getOrNull()
        val started = created.mapCatching { cockpitHost ->
            cockpitHost.setProjectedCarDisplay(true)
            cockpitHost.setCarNightMode(nightConfigurationOrNull(resources.configuration))
            cockpitHost.start(lifecycle)
            cockpitHost
        }
        started.exceptionOrNull()?.let {
            Log.e(TAG, "IDUCar projection cockpit failed to start", it)
        }
        started.getOrNull()?.let { cockpitHost ->
            sensors = IduCarProjectionSensors(this, cockpitHost).also { it.start() }
        }

        val content = ComposeView(this).apply {
            installViewTreeOwners(this)
            setContent {
                CompositionLocalProvider(
                    LocalOnBackPressedDispatcherOwner provides this@IduCarProjectionActivity,
                ) {
                    val cockpitHost = started.getOrNull()
                    if (cockpitHost != null) {
                        IduCarCockpitHostContent(cockpitHost)
                    } else {
                        IduCarProjectionStartupError(started.exceptionOrNull())
                    }
                }
            }
        }

        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        setContentView(content)

        // Compose's window recomposer resolves the owners from the window's
        // ROOT view (the SDK's own decor, e.g. gms.car.cy), not from the
        // ComposeView, so the tags must also live on the root and on the
        // car window's decor view. Without them the first attach crashes the
        // whole IDUPI process (bubble included).
        installViewTreeOwners(content.rootView)
        c()?.decorView?.let(::installViewTreeOwners)
    }

    /**
     * The projection side of the shared cockpit seam. The car screen cannot
     * show a runtime permission dialog nor usefully finish itself, so the few
     * phone-only actions are redirected to the phone.
     */
    private fun projectionPlatform(): IduCarPlatform = object : IduCarPlatform {
        override fun requestMicPermission() {
            val granted = ContextCompat.checkSelfPermission(
                this@IduCarProjectionActivity,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) return

            host?.setStatusBanner("Concede el micrófono a IDUPI en el teléfono")
            runCatching {
                AppNavigationIntents.request(Screen.SETTINGS)
                startActivity(
                    Intent(this@IduCarProjectionActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                Log.w(TAG, "could not open the phone permission screen", it)
            }
        }

        /**
         * R6 mini map: a car surface cannot show a runtime permission dialog.
         * Ask the owner to grant precise location on the phone, exactly like
         * the microphone request above.
         */
        override fun requestLocationPermission() {
            val granted = ContextCompat.checkSelfPermission(
                this@IduCarProjectionActivity,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) return

            host?.setStatusBanner("Concede la ubicación a IDUPI en el teléfono")
            runCatching {
                AppNavigationIntents.request(Screen.SETTINGS)
                startActivity(
                    Intent(this@IduCarProjectionActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                Log.w(TAG, "could not open the phone location settings", it)
            }
        }

        override fun exit() {
            // Finishing the projection activity is not meaningful while the
            // owner is driving; send the cockpit back to its voice tab.
            host?.selectTab(CockpitTab.COCKPIT)
        }

        override fun openMainApp() {
            runCatching {
                startActivity(
                    Intent(this@IduCarProjectionActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                Log.w(TAG, "could not open the phone app", it)
            }
        }

        override fun openAndroidSettings() {
            IduCarLauncherManager.openAndroidSettings(this@IduCarProjectionActivity)
        }

        override fun openHomeSettings() {
            IduCarLauncherManager.openHomeLauncherSettings(this@IduCarProjectionActivity)
        }

        override fun openNavigation(target: IduCarNativeNavTarget) {
            // R9a: a MAIN/LAUNCHER intent is accepted by the car host and
            // silently ignored (owner's logcat, 2026-12-04: five attempts,
            // no screen change). The car NAVIGATE intent is the one that
            // actually brings the navigation app up, exactly like navigateTo.
            val destination = IduCarRouteSession.active.value?.destination
            val position = host?.lastLocation?.value
            val geo = when {
                destination != null -> String.format(
                    java.util.Locale.US,
                    "geo:%.6f,%.6f",
                    destination.latitude,
                    destination.longitude,
                )

                position != null -> String.format(
                    java.util.Locale.US,
                    "geo:%.6f,%.6f",
                    position.latitude,
                    position.longitude,
                )

                // No fix and no own route: open the navigation app's search.
                else -> "geo:0,0?q="
            }
            val label = if (destination == null && position == null) "car-search" else "car-navigate"
            val started = runCatching {
                startCarActivity(Intent(CAR_ACTION_NAVIGATE, android.net.Uri.parse(geo)))
            }.onFailure {
                Log.w(TAG, "openNavigation $label failed: ${it.javaClass.simpleName}: ${it.message}")
            }.isSuccess
            if (started) {
                Log.i(TAG, "openNavigation ${target.name} started via $label")
                return
            }
            Log.i(TAG, "openNavigation ${target.name} falling back to the native launcher")
            IduCarNativeNavigation.open(this@IduCarProjectionActivity, target)
        }

        override fun navigateTo(latitude: Double, longitude: Double) {
            // A plain startActivity targets the car's virtual display, where
            // third-party activities are refused. Ask the Android Auto host
            // instead: first the generic car navigation intent, then Waze.
            val geo = android.net.Uri.parse(
                String.format(java.util.Locale.US, "geo:%.6f,%.6f", latitude, longitude),
            )
            val attempts = listOf(
                "car-navigate" to Intent(CAR_ACTION_NAVIGATE, geo),
                "car-waze" to Intent(Intent.ACTION_VIEW, IduCarNativeNavigation.wazeUri(latitude, longitude))
                    .setPackage("com.waze"),
            )
            for ((label, intent) in attempts) {
                val started = runCatching { startCarActivity(intent) }
                    .onFailure { Log.w(TAG, "navigateTo $label failed: ${it.javaClass.simpleName}: ${it.message}") }
                    .isSuccess
                if (started) {
                    Log.i(TAG, "navigateTo started via $label")
                    return
                }
            }
            IduCarNativeNavigation.navigateTo(applicationContext, latitude, longitude)
        }

        override fun searchDestination(query: String) {
            // R8c: Waze's own search is the fallback when IDUCar's geocoder
            // finds nothing. The car host gets the same geo: search intent
            // that navigateTo uses, then the Waze deep link, then the phone
            // fallback. Attempt labels only; the query is never logged.
            val attempts = listOf(
                "car-search" to Intent(
                    CAR_ACTION_NAVIGATE,
                    IduCarNativeNavigation.geoSearchUri(query),
                ),
                "car-waze-search" to Intent(
                    Intent.ACTION_VIEW,
                    IduCarNativeNavigation.wazeSearchUri(query),
                ).setPackage("com.waze"),
            )
            for ((label, intent) in attempts) {
                val started = runCatching { startCarActivity(intent) }
                    .onFailure {
                        // Never the message: an ActivityNotFoundException can
                        // echo the intent URI, including the destination.
                        Log.w(TAG, "searchDestination $label failed: ${it.javaClass.simpleName}")
                    }
                    .isSuccess
                if (started) {
                    Log.i(TAG, "searchDestination started via $label")
                    return
                }
            }
            Log.i(TAG, "searchDestination falling back to the phone search")
            IduCarNativeNavigation.searchDestination(applicationContext, query)
        }

        override fun requestTypedPrompt() {
            // R9c: the car display has no practical keyboard. Launch the input
            // screen on the phone's default display; the submitted text comes
            // back through IduCarTypedPromptBus.
            IduCarTypedPromptLauncher.start(this@IduCarProjectionActivity)
        }
    }

    /** CarActivity has no Activity-provided view tree owners; supply ours. */
    private fun installViewTreeOwners(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.setViewTreeOnBackPressedDispatcherOwner(this)
    }

    /**
     * Host coroutine scope: child failures are isolated by the SupervisorJob
     * and delivered to the handler instead of the process's uncaught handler.
     * The scope is a child of lifecycleScope, so it dies with the activity.
     */
    private fun createGuardedScope(): CoroutineScope {
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "Uncaught exception in the IDUCar projection host scope", throwable)
            host?.setStatusBanner("IDUCar: ${throwable.javaClass.simpleName}")
        }
        return CoroutineScope(
            SupervisorJob(lifecycleScope.coroutineContext[Job]) +
                Dispatchers.Main.immediate +
                exceptionHandler,
        )
    }

    private fun nightConfigurationOrNull(config: Configuration): Boolean? =
        when (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) {
            Configuration.UI_MODE_NIGHT_YES -> true
            Configuration.UI_MODE_NIGHT_NO -> false
            // Undefined: keep the persisted preference / manual toggle.
            else -> null
        }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Android Auto signals the car's day/night through the display
        // configuration; the host applies it as a non-persisted override.
        host?.setCarNightMode(nightConfigurationOrNull(newConfig))
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        // Starts the GPS fallback when the phone UI granted location after the
        // projection had already started (foreground while-in-use only).
        sensors?.onResume()
        ObdRepositoryProvider.get(this)
            .setActive(ObdRepository.OWNER_PROJECTION, active = true)
    }

    override fun onPause() {
        ObdRepositoryProvider.get(this)
            .setActive(ObdRepository.OWNER_PROJECTION, active = false)
        sensors?.onPause()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { sensors?.stop() }
        sensors = null
        runCatching { host?.endProjectionSession() }
            .onFailure { Log.w(TAG, "projection session end failed", it) }
        runCatching { host?.release() }
            .onFailure { Log.w(TAG, "projection host release failed", it) }
        host = null
        projectionScope?.cancel()
        projectionScope = null
        // R9d: stop the logcat child before the activity goes away, so no
        // orphan reader process survives the projection.
        runCatching { driveLog?.stop() }
            .onFailure { Log.w(TAG, "drive log recorder failed to stop", it) }
        driveLog = null
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        savedStateController.performSave(outState)
    }

    // The SDK exposes onKeyDown/onKeyUp (not dispatchKeyEvent) on the hosted
    // activity. BACK goes to Compose's dispatcher (web panel history, future
    // dialogs) when it has enabled callbacks; otherwise it returns to the
    // COCKPIT tab. Steering-key learning keeps BACK first: it cancels learning.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
            if (host?.handleKeyEvent(event) == true) return true
            // Immersive web leaves full screen first (persisting the choice);
            // the next BACK navigates web history as before.
            if (host?.exitImmersiveIfActive() == true) return true
            if (backDispatcher.hasEnabledCallbacks()) {
                backDispatcher.onBackPressed()
            } else {
                host?.selectTab(CockpitTab.COCKPIT)
            }
            return true
        }
        return host?.handleKeyEvent(event) == true || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        host?.handleKeyEvent(event) == true || super.onKeyUp(keyCode, event)

    /**
     * Removes the Android Auto app header and the drawer/menu button so the
     * cockpit owns the whole car screen. Both controllers are null-guarded
     * because the host may not have attached them on the first callback.
     */
    private fun hideCarChrome() {
        val uiController = carUiController ?: return
        uiController.statusBarController?.hideAppHeader()
        uiController.menuController?.hideMenuButton()
    }

    private companion object {
        private const val TAG = "IduCarProjection"
        /** androidx.car.app CarContext.ACTION_NAVIGATE, handled by the Android Auto host. */
        private const val CAR_ACTION_NAVIGATE = "androidx.car.app.action.NAVIGATE"
    }
}

/**
 * Crash-guard fallback: a host/start failure shows this instead of taking the
 * whole IDUPI process down with it.
 */
@Composable
private fun IduCarProjectionStartupError(error: Throwable?) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0F14)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "IDUCar no pudo iniciar",
                color = Color.White,
                fontSize = 36.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = error?.javaClass?.name ?: "Error desconocido",
                color = Color(0xFF9FB3C8),
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
