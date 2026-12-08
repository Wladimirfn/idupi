package com.idupi.app.ui.icons

import androidx.compose.ui.unit.dp
import com.idupi.app.data.car.CarIconKind
import com.idupi.app.data.car.IdupiCarMediaService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies family invariants of IDUPI's bespoke icon set and ensures every
 * Android Auto browse item kind maps to its own dedicated vector tile.
 */
class IdupiIconsTest {

    @Test
    fun `every bespoke icon follows the 24dp viewport and has vector nodes`() {
        val icons = IdupiIcons.all
        assertTrue("expected full bespoke icon family", icons.size >= 16)
        assertEquals(icons.size, icons.map { it.name }.toSet().size)
        icons.forEach { vector ->
            assertEquals("${vector.name} width", 24.dp, vector.defaultWidth)
            assertEquals("${vector.name} height", 24.dp, vector.defaultHeight)
            assertEquals("${vector.name} viewportW", 24f, vector.viewportWidth, 0.01f)
            assertEquals("${vector.name} viewportH", 24f, vector.viewportHeight, 0.01f)
            assertTrue("${vector.name} must contain drawing nodes", vector.root.size > 0)
        }
    }

    @Test
    fun `every Android Auto CarIconKind maps to a distinct dedicated drawable`() {
        val mapped = CarIconKind.entries.map { kind -> kind to IdupiCarMediaService.iconResFor(kind) }
        val uniqueResources = mapped.map { it.second }.toSet()
        assertEquals(
            "each CarIconKind must map to its own distinct Android Auto icon tile",
            CarIconKind.entries.size,
            uniqueResources.size,
        )
        assertTrue(uniqueResources.all { it != 0 })
    }
}
