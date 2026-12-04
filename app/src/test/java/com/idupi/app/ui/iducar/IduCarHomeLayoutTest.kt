package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarHomeLayoutTest {

    @Test
    fun `800x400 map takes the old speed pile plus map area`() {
        // The projected home gets 308 dp after the top bar and outer padding.
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 308,
            gapDp = 16,
        )

        assertEquals(64, piles.speedDp)
        assertEquals(212, piles.mapDp)
        assertEquals(16, piles.bottomInsetDp)
        assertTrue("map must absorb the old 72 + 124 dp piles", piles.mapDp >= 208)
    }

    @Test
    fun `533x320 map keeps the speed pile on the dock`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 246,
            gapDp = 8,
        )

        assertEquals(64, piles.speedDp)
        assertEquals(166, piles.mapDp)
        assertEquals(8, piles.bottomInsetDp)
    }

    @Test
    fun `speed pile copies the dock height exactly`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 308,
            gapDp = 16,
            dockHeightDp = 96,
        )

        assertEquals(96, piles.speedDp)
        assertEquals(180, piles.mapDp)
    }

    @Test
    fun `piles and gaps consume the available height`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 308,
            gapDp = 16,
        )

        assertEquals(
            308,
            piles.speedDp + piles.mapDp + 16 + piles.bottomInsetDp,
        )
    }

    @Test
    fun `an unusually short display still leaves a tappable map`() {
        val piles = IduCarHomeLayout.pileHeights(
            homeHeightDp = 100,
            gapDp = 8,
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
