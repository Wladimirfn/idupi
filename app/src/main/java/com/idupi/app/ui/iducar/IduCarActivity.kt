package com.idupi.app.ui.iducar

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.idupi.app.MainActivity
import com.idupi.app.data.vehicle.IduCarLauncherManager
import com.idupi.app.data.vehicle.IduCarNativeNavTarget
import com.idupi.app.data.vehicle.IduCarNativeNavigation
import com.idupi.app.data.vehicle.obd.ObdRepository
import com.idupi.app.data.vehicle.obd.ObdRepositoryProvider

/**
 * Full-screen landscape automotive cockpit ("IDUCar" Phase 1), phone side.
 *
 * A thin adapter since T3: window/orientation/immersive mode, Back handling,
 * intents and key dispatch live here; all cockpit state and behaviour live in
 * [IduCarCockpitHost], shared with the Android Auto PROJECTION activity.
 */
class IduCarActivity : ComponentActivity() {

    private lateinit var host: IduCarCockpitHost
    private var launchedAsHome: Boolean = false

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        host.onMicPermissionResult(granted)
    }

    /**
     * R6 mini map: the first time the projected map appears it asks for precise
     * location here, on the phone (a car surface cannot show the dialog).
     */
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        if (::host.isInitialized) {
            host.setGpsSpeedPermissionGranted(fine)
            updateLastKnownLocation()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isProjected = detectProjectedCarDisplay(intent)
        // Obey Android Auto parked-app adaptive layout guidelines: never force
        // orientation on a car display; keep landscape lock only on handheld phone.
        if (!isProjected) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveFullscreen()

        launchedAsHome = isHomeLaunchIntent(intent)

        host = IduCarCockpitHost(
            context = this,
            scope = lifecycleScope,
            platform = object : IduCarPlatform {
                override fun requestMicPermission() {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }

                override fun requestLocationPermission() {
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }

                override fun exit() {
                    if (launchedAsHome) {
                        IduCarLauncherManager.openHomeLauncherSettings(this@IduCarActivity)
                    } else {
                        finish()
                    }
                }

                override fun openMainApp() {
                    startActivity(
                        Intent(this@IduCarActivity, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }

                override fun openAndroidSettings() {
                    IduCarLauncherManager.openAndroidSettings(this@IduCarActivity)
                }

                override fun openHomeSettings() {
                    IduCarLauncherManager.openHomeLauncherSettings(this@IduCarActivity)
                }

                override fun openNavigation(target: IduCarNativeNavTarget) {
                    IduCarNativeNavigation.open(this@IduCarActivity, target)
                }

                override fun navigateTo(latitude: Double, longitude: Double) {
                    IduCarNativeNavigation.navigateTo(this@IduCarActivity, latitude, longitude)
                }

                override fun searchDestination(query: String) {
                    val attempts = listOf(
                        "waze-search" to Intent(
                            Intent.ACTION_VIEW,
                            IduCarNativeNavigation.wazeSearchUri(query),
                        ).setPackage("com.waze"),
                        "geo-search" to Intent(
                            Intent.ACTION_VIEW,
                            IduCarNativeNavigation.geoSearchUri(query),
                        ),
                    )
                    for ((label, intent) in attempts) {
                        val started = runCatching {
                            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure {
                            // Never the message: an ActivityNotFoundException can
                            // echo the intent URI, including the destination.
                            Log.w(TAG, "searchDestination $label failed: ${it.javaClass.simpleName}")
                        }.isSuccess
                        if (started) {
                            Log.i(TAG, "searchDestination started via $label")
                            return
                        }
                    }
                }

                override fun requestTypedPrompt() {
                    IduCarTypedPromptLauncher.start(this@IduCarActivity)
                }
            },
        )
        host.setProjectedCarDisplay(isProjected)
        host.start(lifecycle)

        if (isInternalLearnExtra(intent)) host.beginSteeringKeyLearning()

        // M6: when running as the device's Home launcher, Back returns to the
        // voice cockpit instead of calling finish() and flickering Home.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (host.activeTab.value != CockpitTab.COCKPIT) {
                        host.selectTab(CockpitTab.COCKPIT)
                    } else if (!launchedAsHome) {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )

        setContent { IduCarCockpitHostContent(host) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val isProjected = detectProjectedCarDisplay(intent)
        host.setProjectedCarDisplay(isProjected)
        requestedOrientation = if (isProjected) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (isHomeLaunchIntent(intent)) launchedAsHome = true
        if (isInternalLearnExtra(intent)) host.beginSteeringKeyLearning()
    }

    override fun onResume() {
        super.onResume()
        host.refreshLauncherEnabled()
        updateLastKnownLocation()
        ObdRepositoryProvider.get(this)
            .setActive(ObdRepository.OWNER_PHONE, active = true)
    }

    override fun onPause() {
        ObdRepositoryProvider.get(this)
            .setActive(ObdRepository.OWNER_PHONE, active = false)
        super.onPause()
    }

    /**
     * One-shot foreground read for AUTO sunrise/sunset. Never requests the
     * permission and never registers updates; the vehicle settings row owns
     * the grant.
     */
    private fun updateLastKnownLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = getSystemService(LocationManager::class.java) ?: return
        val location = runCatching {
            manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull() ?: return
        host.updateLastLocation(location.latitude, location.longitude)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (host.handleKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        if (::host.isInitialized) host.release()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun isHomeLaunchIntent(intent: Intent?): Boolean =
        intent?.hasCategory(Intent.CATEGORY_HOME) == true ||
            intent?.hasCategory(Intent.CATEGORY_CAR_DOCK) == true

    private fun detectProjectedCarDisplay(intent: Intent?): Boolean {
        val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { display?.displayId }.getOrNull() ?: Display.DEFAULT_DISPLAY
        } else {
            Display.DEFAULT_DISPLAY
        }
        if (displayId != Display.DEFAULT_DISPLAY) return true
        if (intent?.hasCategory(CATEGORY_CAR_LAUNCHER) == true) return true
        return intent?.component?.className == AUTO_PARKED_ALIAS_CLASS
    }

    /** Only honor steering-key learning when launched explicitly via the unexported activity. */
    private fun isInternalLearnExtra(intent: Intent?): Boolean =
        intent?.getBooleanExtra(EXTRA_LEARN_STEERING_KEY, false) == true &&
            intent.component?.className == IduCarActivity::class.java.name

    companion object {
        private const val TAG = "IduCarActivity"
        const val EXTRA_LEARN_STEERING_KEY = "com.idupi.app.iducar.LEARN_STEERING_KEY"
        private const val CATEGORY_CAR_LAUNCHER = "android.intent.category.CAR_LAUNCHER"
        private const val AUTO_PARKED_ALIAS_CLASS = "com.idupi.app.ui.iducar.IduCarAutoParkedAlias"
    }
}
