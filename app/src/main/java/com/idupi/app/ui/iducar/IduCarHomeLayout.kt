package com.idupi.app.ui.iducar

/** Pixel measurements keep the two piles and the dock aligned after rounding. */
internal data class IduCarPileHeights(
    val speedDp: Int,
    val mapDp: Int,
    val bottomInsetDp: Int,
)

/** Pure measurements and input rules for the projected home. */
internal object IduCarHomeLayout {

    /**
     * Resting height of the voice dock: a 56 dp orb row plus its own 4 dp
     * vertical padding. The speed pile copies it so both bottom edges sit on
     * the same line as the dock, inside the outer [gapDp] inset.
     */
    const val DOCK_HEIGHT_DP = 64

    /**
     * R9c: the map takes everything above the bottom pile. The bottom pile
     * shows the speed and matches the dock exactly, so its top and bottom
     * edges line up with the dock on the left. The map keeps the old speed
     * pile plus map area, minus the normal gap.
     *
     * The bottom inset is the same gap the dock leaves below itself.
     */
    fun pileHeights(
        homeHeightDp: Int,
        gapDp: Int,
        dockHeightDp: Int = DOCK_HEIGHT_DP,
    ): IduCarPileHeights {
        val bottomInsetDp = gapDp
        val speedDp = dockHeightDp
        val mapDp = (homeHeightDp - speedDp - gapDp - bottomInsetDp).coerceAtLeast(48)
        return IduCarPileHeights(speedDp, mapDp, bottomInsetDp)
    }

    fun typedPrompt(raw: String): String? = raw.trim().takeIf(String::isNotEmpty)

    fun visiblePlaceOptions(options: List<IduCarPlaceOption>): List<IduCarPlaceOption> =
        options.take(3)
}
