package com.idupi.app

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Device-matrix smoke test (T2): a fresh install with no PC configured must
 * reach the main shell, open every drawer destination and render its screen
 * without crashing. A missing server is expected — an error banner is data,
 * not a failure — so the test asserts only that each destination appears.
 *
 * Screenshots go to the app's external files dir under `device-matrix/`, one
 * PNG per screen; `scripts/device-matrix.ps1` pulls that folder per AVD.
 */
@RunWith(AndroidJUnit4::class)
class DeviceMatrixSmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private data class Destination(
        /** Text of the drawer row. */
        val drawerLabel: String,
        /** Text the destination's top bar shows once it is open. */
        val screenTitle: String,
        val screenshot: String,
    )

    private val destinations = listOf(
        Destination("Terminales", "Terminales", "terminals"),
        Destination("Entregas", "Entregas", "deliveries"),
        Destination("Procesos", "Procesos", "console"),
        Destination("Dashboard", "Dashboard", "dashboard"),
        Destination("Hogar", "Hogar", "home"),
        Destination("Proyectos", "Proyectos", "projects"),
        Destination("Alertas", "Alertas", "alerts"),
        Destination("Agenda", "Agenda", "agenda"),
        Destination("Salud", "Salud", "health"),
        Destination("Escritorio Remoto", "Pantalla Remota", "remote"),
        Destination("Ajustes", "Ajustes", "settings"),
    )

    @Test
    fun everyDrawerDestinationOpens() {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).waitForIdle(1_000)
        clearScreenshots()
        skipOnboardingIfNeeded()

        destinations.forEach { destination ->
            try {
                selectDestination(destination)
                waitForScreen(destination.screenTitle)
            } catch (error: Throwable) {
                screenshot("failure-${destination.screenshot}")
                throw AssertionError(
                    "destination '${destination.drawerLabel}' did not open",
                    error
                )
            }
            screenshot(destination.screenshot)
        }
    }

    /**
     * The app opens on Terminales, but an older state could leave Welcome or
     * Connection in front. Enter demo mode (no server needed) or go back.
     */
    private fun skipOnboardingIfNeeded() {
        if (isTextDisplayed("Bienvenido")) {
            composeRule.onAllNodes(hasText("Entrar en Modo Demo"))
                .onFirst()
                .performClick()
        }
        if (isTextDisplayed("Configuración de Conexión")) {
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        }
        composeRule.waitUntil(15_000) { isTextDisplayed("Terminales") }
    }

    /**
     * Opens the drawer if needed and clicks one destination. A click can be
     * lost while the drawer is still settling, so the drawer must actually
     * close; otherwise the same row is clicked again.
     */
    private fun selectDestination(destination: Destination) {
        repeat(3) {
            openDrawer()
            // Invoke the row's own click action instead of injecting a tap:
            // the transient error snackbar can cover the lower drawer rows,
            // and this still exercises the exact onClick the owner uses.
            drawerItem(destination.drawerLabel)
                .performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            Thread.sleep(250)
            if (!isDrawerOpen()) return
        }
        error("the drawer did not close after selecting '${destination.drawerLabel}'")
    }

    private fun openDrawer() {
        if (isDrawerOpen()) return
        val menu = composeRule.onAllNodes(
            hasContentDescription("Menú") or hasContentDescription("Menu")
        )
        val visibleMenu = menu.fetchSemanticsNodes().indices
            .firstOrNull { menu[it].isDisplayed() }
            ?: error("the menu button was not visible")
        menu[visibleMenu].performClick()

        // The drawer keeps its scroll position between openings, so wait for
        // its fixed header instead of assuming the first destination is visible.
        composeRule.waitUntil(5_000) { isDrawerOpen() }
        Thread.sleep(250)
    }

    /**
     * The drawer header, not "IDUPI": the Ajustes hub also shows the app name
     * in its About card, which made a closed drawer look open on API 34.
     */
    private fun isDrawerOpen(): Boolean = anyDisplayed(hasText("Cliente Conectado"))

    /**
     * The drawer rows live in a scrollable column and may be off screen (that
     * is exactly the 1.96 regression for Ajustes). The left-most clickable
     * match is the drawer row: body content can carry the same label.
     */
    private fun drawerItem(label: String): SemanticsNodeInteraction {
        val matches = composeRule.onAllNodes(hasText(label) and hasClickAction())
        val nodes = matches.fetchSemanticsNodes()
        check(nodes.isNotEmpty()) { "drawer item '$label' was not found" }
        val index = nodes.indices.minByOrNull { nodes[it].boundsInRoot.left } ?: 0
        return matches[index]
    }

    private fun waitForScreen(title: String) {
        composeRule.waitUntil(10_000) { anyDisplayed(hasText(title)) }
        composeRule.onAllNodes(hasText(title)).onFirst().assertExists()
    }

    private fun isTextDisplayed(text: String): Boolean = anyDisplayed(hasText(text))

    private fun anyDisplayed(matcher: SemanticsMatcher): Boolean {
        val collection = composeRule.onAllNodes(matcher)
        return collection.fetchSemanticsNodes().indices.any { collection[it].isDisplayed() }
    }

    /** A previous run's PNGs must not inflate this run's screenshot count. */
    private fun clearScreenshots() {
        val external = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getExternalFilesDir(null)
            ?: return
        File(external, "device-matrix").listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun screenshot(name: String) {
        composeRule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        UiDevice.getInstance(instrumentation).waitForIdle(2_000)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
            ?: error("could not capture $name")
        val external = instrumentation.targetContext.getExternalFilesDir(null)
            ?: error("external files dir is unavailable")
        val dir = File(external, "device-matrix")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                "could not write $name.png"
            }
        }
        bitmap.recycle()
    }
}
