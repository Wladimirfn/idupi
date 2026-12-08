package com.idupi.app.ui.iducar

/** Which home corner a floating focus-mode widget hugs. */
internal enum class IduCarHomeCorner {
    TOP_START,
    TOP_END,
    BOTTOM_START,
    BOTTOM_END,
}

/**
 * R9f: sizes and anchors of the widgets that float over the map while the home
 * is in focus mode. All values are in dp so the projection at 800x400 and at
 * 533x320 can be covered by plain JVM tests.
 */
internal data class IduCarMapFocusLayout(
    val mapWidthDp: Int,
    val mapHeightDp: Int,
    val orbCorner: IduCarHomeCorner,
    val speedCorner: IduCarHomeCorner,
    val speedWidthDp: Int,
    val speedHeightDp: Int,
    val speedBackgroundAlpha: Float,
)

/**
 * R9f pure decisions for the map focus mode:
 *
 * - the focused map fills the whole home area;
 * - the collapsed mic orb floats on the corner nearest the old voice dock
 *   (bottom start) and the speed chip on the corner nearest the old speed
 *   pile (bottom end), smaller than its resting pile;
 * - a map tap toggles the mode, and a second tap inside [TAP_DEBOUNCE_MS] is
 *   ignored because the drive log showed one physical tap firing twice.
 */
internal object IduCarMapFocusPolicy {

    /** Ignore a repeated map tap inside this window. */
    const val TAP_DEBOUNCE_MS = 600L

    /** Map growth/shrink animation, matching the place options' 200 ms family. */
    const val ANIMATION_MS = 250

    /** The speed chip turns translucent over the tiles but stays readable. */
    const val SPEED_BACKGROUND_ALPHA = 0.6f

    /** R9g: round recenter control; a comfortable target for a car display. */
    const val RECENTER_BUTTON_SIZE_DP = 44

    /** Below this home width the projected layout uses the compact sizes. */
    const val COMPACT_HOME_WIDTH_DP = 600

    const val WIDE_SPEED_WIDTH_DP = 200
    const val COMPACT_SPEED_WIDTH_DP = 156

    /**
     * R10a: 60 dp (still below the resting pile) fits the speed plus the two
     * car-data rows without clipping.
     */
    const val SPEED_HEIGHT_DP = 60

    fun layout(homeWidthDp: Int, homeHeightDp: Int): IduCarMapFocusLayout {
        val compact = homeWidthDp < COMPACT_HOME_WIDTH_DP
        return IduCarMapFocusLayout(
            mapWidthDp = homeWidthDp.coerceAtLeast(1),
            mapHeightDp = homeHeightDp.coerceAtLeast(1),
            orbCorner = IduCarHomeCorner.BOTTOM_START,
            speedCorner = IduCarHomeCorner.BOTTOM_END,
            speedWidthDp = if (compact) COMPACT_SPEED_WIDTH_DP else WIDE_SPEED_WIDTH_DP,
            speedHeightDp = SPEED_HEIGHT_DP,
            speedBackgroundAlpha = SPEED_BACKGROUND_ALPHA,
        )
    }

    fun nextFocused(focused: Boolean): Boolean = !focused

    /**
     * True when a map tap may toggle the focus mode. A null timestamp means no
     * tap happened yet; a backwards clock must not lock the map forever.
     */
    fun shouldHandleTap(lastTapElapsedMs: Long?, nowElapsedMs: Long): Boolean {
        val last = lastTapElapsedMs ?: return true
        val elapsed = nowElapsedMs - last
        if (elapsed < 0L) return true
        return elapsed >= TAP_DEBOUNCE_MS
    }
}
