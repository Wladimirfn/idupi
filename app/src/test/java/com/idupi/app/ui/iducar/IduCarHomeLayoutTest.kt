package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarHomeLayoutTest {

    @Test
    fun `800x400 home gives the map more than the old mini map`() {
        // The projected home gets 308 dp after the top bar and outer padding.
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 308,
            gapDp = 16,
            compact = true,
        )

        assertEquals(72, piles.speedDp)
        assertEquals(124, piles.mapDp)
        assertTrue("map pile must beat the old 84 dp mini map", piles.mapDp >= 120)
        assertEquals(64, piles.alertsDp)
        assertEquals(16, piles.bottomInsetDp)
    }

    @Test
    fun `533x320 home keeps the alerts pile on the dock`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 246,
            gapDp = 8,
            compact = true,
        )

        assertEquals(72, piles.speedDp)
        assertEquals(86, piles.mapDp)
        assertEquals(64, piles.alertsDp)
        assertEquals(8, piles.bottomInsetDp)
    }

    @Test
    fun `alerts pile copies the dock height exactly`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 308,
            gapDp = 16,
            compact = true,
            dockHeightDp = 96,
        )

        assertEquals(96, piles.alertsDp)
        assertEquals(92, piles.mapDp)
    }

    @Test
    fun `all piles and gaps consume the available height`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 308,
            gapDp = 16,
            compact = true,
        )

        assertEquals(
            308,
            piles.speedDp + piles.mapDp + piles.alertsDp + 2 * 16 + piles.bottomInsetDp,
        )
    }

    @Test
    fun `an unusually short display still leaves a tappable map`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 180,
            gapDp = 8,
            compact = true,
        )

        assertEquals(48, piles.mapDp)
    }

    @Test
    fun `typed prompt trims its edges but preserves the command text`() {
        assertEquals(
            "llévame a  Punta Arenas",
            IduCarHomeLayout.typedPrompt("  llévame a  Punta Arenas\n"),
        )
    }

    @Test
    fun `blank typed prompts never reach dispatch`() {
        assertNull(IduCarHomeLayout.typedPrompt(" \n\t "))
    }

    @Test
    fun `place panel exposes at most three options with their original indices`() {
        val options = listOf("A", "B", "C", "D").map { name ->
            IduCarPlaceOption(
                label = name,
                detail = "$name detail",
                distanceText = name.takeIf { it != "B" }?.let { "$it km" },
            )
        }

        val visible = IduCarHomeLayout.visiblePlaceOptions(options)

        assertEquals(listOf("A", "B", "C"), visible.map { it.label })
        assertEquals(null, visible[1].distanceText)
    }
}
