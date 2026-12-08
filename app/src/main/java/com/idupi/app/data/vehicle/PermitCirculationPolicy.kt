package com.idupi.app.data.vehicle

import kotlin.math.roundToLong

/**
 * R10f: the Chilean permiso de circulación for light vehicles.
 *
 * The tax is a progressive, cumulative scale over the tasación fiscal, in
 * January UTM units of the same year:
 *
 *  - up to 60 UTM: 1%
 *  - above 60 and up to 120 UTM: 2% on that slice
 *  - above 120 and up to 250 UTM: 3% on that slice
 *  - above 250 and up to 400 UTM: 4% on that slice
 *  - above 400 UTM: 4.5% on that slice
 *
 * The result is rounded to whole pesos (half-up) and the owner never pays
 * less than half a UTM. The cumulative slices produce the same amount as the
 * SII's per-bracket rate with its fixed rebate.
 *
 * [utmJanuary] is deliberately a small table: only the January UTM of 2026 has
 * been verified (sii.cl/valores_y_fechas/utm/utm2026.htm). A new year needs a
 * new entry, and years without one return null so the UI asks the owner to
 * type the paid permiso instead of inventing a value.
 */
object PermitCirculationPolicy {

    private const val ABOVE_TOP_RATE = 0.045

    /** January UTM values in CLP, one entry per verified year. */
    private val JANUARY_UTM_CLP: Map<Int, Long> = mapOf(
        2026 to 69_751L,
    )

    private data class Bracket(val upperUtm: Long, val rate: Double)

    private val BRACKETS: List<Bracket> = listOf(
        Bracket(upperUtm = 60L, rate = 0.01),
        Bracket(upperUtm = 120L, rate = 0.02),
        Bracket(upperUtm = 250L, rate = 0.03),
        Bracket(upperUtm = 400L, rate = 0.04),
    )

    /** January UTM for [year], or null when the year has no verified value. */
    fun utmJanuary(year: Int): Long? = JANUARY_UTM_CLP[year]

    /** The minimum tax: half a UTM, rounded half-up to whole pesos. */
    fun minimum(utmClp: Long): Long =
        (utmClp.coerceAtLeast(0L) / 2.0).roundToLong()

    /**
     * The permiso for [tasacionClp] using [utmClp], rounded half-up to whole
     * pesos. Zero or a negative tasación still pays the minimum; a
     * non-positive UTM has no meaningful scale and returns 0.
     */
    fun compute(tasacionClp: Long, utmClp: Long): Long {
        if (utmClp <= 0L) return 0L
        val tasacion = tasacionClp.coerceAtLeast(0L)
        val minimumClp = minimum(utmClp)
        if (tasacion <= 0L) return minimumClp

        var tax = 0.0
        var lowerClp = 0L
        for (bracket in BRACKETS) {
            val upperClp = bracket.upperUtm * utmClp
            val slice = (minOf(tasacion, upperClp) - lowerClp).coerceAtLeast(0L)
            tax += slice * bracket.rate
            lowerClp = upperClp
            if (tasacion <= upperClp) break
        }
        if (tasacion > lowerClp) {
            tax += (tasacion - lowerClp) * ABOVE_TOP_RATE
        }
        return maxOf(tax.roundToLong(), minimumClp)
    }
}

/** R10f: deterministic Chilean-peso formatting for the documents card. */
object VehicleDocumentsFormat {

    /** `3487600` -> `"$3.487.600"`. */
    fun clp(value: Long): String {
        val grouped = value.coerceAtLeast(0L)
            .toString()
            .reversed()
            .chunked(3)
            .joinToString(".")
            .reversed()
        return "\$$grouped"
    }

    /** `"$5.000.000 – $6.200.000"`, or the single bound that exists. */
    fun range(minClp: Long?, maxClp: Long?): String? {
        val min = minClp?.coerceAtLeast(0L)
        val max = maxClp?.coerceAtLeast(0L)
        return when {
            min != null && max != null -> clp(minOf(min, max)) + " – " + clp(maxOf(min, max))
            min != null -> clp(min)
            max != null -> clp(max)
            else -> null
        }
    }
}
