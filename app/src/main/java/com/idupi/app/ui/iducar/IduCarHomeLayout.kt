package com.idupi.app.ui.iducar

/** Pixel measurements keep the three piles and the dock aligned after rounding. */
internal data class IduCarPileHeights(
    val speedDp: Int,
    val mapDp: Int,
    val alertsDp: Int,
    val bottomInsetDp: Int,
)

/** Pure measurements and input rules for the projected home. */
internal object IduCarHomeLayout {

    /**
     * Resting height of the voice dock: a 56 dp orb row plus its own 4 dp
     * vertical padding. The alerts pile copies it so both bottom edges sit on
     * the same line as the dock, inside the outer [gapDp] inset.
     */
    const val DOCK_HEIGHT_DP = 64

    /**
     * Speed keeps the old readout's compact height and the map takes the rest.
     * The alerts pile matches the dock exactly, so its top and bottom edges
     * line up with the dock on the left. The bottom inset is the same gap the
     * dock leaves below itself.
     */
    fun pileHeights(
        homeHeightDp: Int,
        gapDp: Int,
        compact: Boolean,
        dockHeightDp: Int = DOCK_HEIGHT_DP,
    ): IduCarPileHeights {
        val speedDp = if (compact) 72 else 80
        val bottomInsetDp = gapDp
        val alertsDp = dockHeightDp
        val mapDp = (homeHeightDp - speedDp - alertsDp - 2 * gapDp - bottomInsetDp)
            .coerceAtLeast(48)
        return IduCarPileHeights(speedDp, mapDp, alertsDp, bottomInsetDp)
    }

    fun typedPrompt(raw: String): String? = raw.trim().takeIf(String::isNotEmpty)

    fun visiblePlaceOptions(options: List<IduCarPlaceOption>): List<IduCarPlaceOption> =
        options.take(3)
}
