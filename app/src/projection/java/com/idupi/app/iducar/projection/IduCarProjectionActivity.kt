package com.idupi.app.iducar.projection

import android.os.Bundle
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.google.android.apps.auto.sdk.CarActivity
import kotlinx.coroutines.delay

/**
 * The car-screen activity for IDUCar's Android Auto PROJECTION mode (T2).
 *
 * The 2019 SDK's [CarActivity] is not a ComponentActivity (it is a
 * ContextWrapper hosted by Android Auto), so it brings no lifecycle, saved
 * state or ViewModel store. ComposeView requires all three on the view tree,
 * so this class implements them and drives them from the callbacks the car
 * host invokes.
 */
class IduCarProjectionActivity :
    CarActivity(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    override val viewModelStore: ViewModelStore
        get() = store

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

        hideCarChrome()

        val content = ComposeView(this).apply {
            installViewTreeOwners(this)
            setContent { IduCarProjectionScreen() }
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

    /** CarActivity has no Activity-provided view tree owners; supply ours. */
    private fun installViewTreeOwners(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onPause() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        savedStateController.performSave(outState)
    }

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
}

/**
 * T2 placeholder: a full-screen dark frame with the IDUCar mark and a live
 * clock, enough to prove the projection surface renders. T3 replaces it with
 * the shared cockpit screen.
 */
@Composable
private fun IduCarProjectionScreen() {
    var clock by remember { mutableStateOf(currentTimeText()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            clock = currentTimeText()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0F14)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "IDUCar",
                color = Color.White,
                fontSize = 96.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Proyección activa",
                color = Color(0xFF9FB3C8),
                fontSize = 28.sp
            )
            Text(
                text = clock,
                color = Color(0xFF4ADE80),
                fontSize = 42.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

private fun currentTimeText(): String =
    android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
