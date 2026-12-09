package com.idupi.app.car.home

import androidx.car.app.HandshakeInfo
import androidx.car.app.Screen
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.idupi.app.data.lan.LanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Builds the real car templates. Car App Library checks its constraints only at
 * runtime, inside the builders, so JVM tests cannot see a violation.
 */
@RunWith(AndroidJUnit4::class)
class CarHomeTemplatesTest {

    private val light = CarHomeTile("1", "Luz living", "Living", LanKind.LIGHT, canTurnOn = true, canTurnOff = true)
    private val tv = CarHomeTile("2", "Tele", null, LanKind.TV, canTurnOn = false, canTurnOff = true)

    private class FakeGateway(
        val tiles: List<CarHomeTile>,
        val result: CarHomeResult = CarHomeResult(true, "Encendida"),
    ) : CarHomeGateway {
        override suspend fun tiles(limit: Int) = tiles.take(limit)
        override suspend fun state(tile: CarHomeTile) = result
        override suspend fun setPower(tile: CarHomeTile, on: Boolean) = result
    }

    private fun templateOf(screen: (TestCarContext) -> Screen): Any {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var controller: ScreenController
        instrumentation.runOnMainSync {
            val context = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
            // The host sets this on connection; level 1 is our declared minimum.
            context.updateHandshakeInfo(HandshakeInfo("test.host", CarAppApiLevels.LEVEL_1))
            controller = ScreenController(screen(context)).moveToState(Lifecycle.State.RESUMED)
        }
        instrumentation.waitForIdleSync()
        var last: Any? = null
        instrumentation.runOnMainSync { last = controller.screen.onGetTemplate() }
        return last!!
    }

    @Test
    fun deviceListIsAGridWithOneTilePerDevice() {
        val template = templateOf { CarHomeListScreen(it, FakeGateway(listOf(light, tv))) } as GridTemplate

        val items = template.singleList!!.items.map { it as GridItem }
        assertEquals(listOf("Luz living", "Tele"), items.map { it.title.toString() })
        assertEquals("Living", items[0].text.toString())
    }

    @Test
    fun noDevicesIsAMessageNotAnEmptyGrid() {
        val template = templateOf { CarHomeListScreen(it, FakeGateway(emptyList())) }

        assertTrue(template is MessageTemplate)
    }

    @Test
    fun deviceScreenShowsStateAndOnlyTheSupportedActions() {
        val both = templateOf { CarHomeDeviceScreen(it, FakeGateway(listOf(light)), light) } as PaneTemplate
        val offOnly = templateOf { CarHomeDeviceScreen(it, FakeGateway(listOf(tv)), tv) } as PaneTemplate

        assertEquals("Encendida", both.pane.rows.single().texts.single().toString())
        assertEquals(listOf("Encender", "Apagar"), both.pane.actions.map { it.title.toString() })
        assertEquals(listOf("Apagar"), offOnly.pane.actions.map { it.title.toString() })
    }

    @Test
    fun unreachableHomeSaysSo() {
        val template = templateOf {
            CarHomeDeviceScreen(it, FakeGateway(listOf(light), CarHomeResult(false)), light)
        } as PaneTemplate

        assertEquals("Sin conexión con tu hogar", template.pane.rows.single().texts.single().toString())
    }
}
