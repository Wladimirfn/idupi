package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PermitCirculationPolicyTest {

    private val utm = 10_000L

    private fun compute(utmCount: Long): Long =
        PermitCirculationPolicy.compute(utmCount * utm, utm)

    @Test
    fun `january utm table exposes the verified 2026 value only`() {
        assertEquals(69_751L, PermitCirculationPolicy.utmJanuary(2026))
        assertNull(PermitCirculationPolicy.utmJanuary(2025))
        assertNull(PermitCirculationPolicy.utmJanuary(2027))
    }

    @Test
    fun `minimum is half a utm rounded half up`() {
        assertEquals(34_876L, PermitCirculationPolicy.minimum(69_751L))
        assertEquals(5_000L, PermitCirculationPolicy.minimum(10_000L))
        assertEquals(5_001L, PermitCirculationPolicy.minimum(10_001L))
        assertEquals(0L, PermitCirculationPolicy.minimum(0L))
    }

    @Test
    fun `the 2026 minimum test vector lands on 34876`() {
        val januaryUtm = requireNotNull(PermitCirculationPolicy.utmJanuary(2026))

        assertEquals(34_876L, PermitCirculationPolicy.compute(3_487_600L, januaryUtm))
        assertEquals(34_876L, PermitCirculationPolicy.compute(3_000_000L, januaryUtm))
    }

    @Test
    fun `each bracket boundary applies only the slices below it`() {
        assertEquals(6_000L, compute(60L))
        assertEquals(18_000L, compute(120L))
        assertEquals(57_000L, compute(250L))
        assertEquals(117_000L, compute(400L))
        assertEquals(117_450L, compute(401L))
    }

    @Test
    fun `a mid value uses every slice cumulatively`() {
        assertEquals(14_000L, compute(100L))
        assertEquals(77_000L, compute(300L))
    }

    @Test
    fun `zero or negative tasacion pays the minimum`() {
        assertEquals(
            PermitCirculationPolicy.minimum(utm),
            PermitCirculationPolicy.compute(0L, utm),
        )
        assertEquals(
            PermitCirculationPolicy.minimum(utm),
            PermitCirculationPolicy.compute(-5_000_000L, utm),
        )
    }

    @Test
    fun `a non positive utm has no meaningful scale`() {
        assertEquals(0L, PermitCirculationPolicy.compute(1_000_000L, 0L))
        assertEquals(0L, PermitCirculationPolicy.compute(1_000_000L, -69_751L))
    }

    @Test
    fun `clp formatting groups thousands deterministically`() {
        assertEquals("\$0", VehicleDocumentsFormat.clp(0L))
        assertEquals("\$999", VehicleDocumentsFormat.clp(999L))
        assertEquals("\$1.000", VehicleDocumentsFormat.clp(1_000L))
        assertEquals("\$3.487.600", VehicleDocumentsFormat.clp(3_487_600L))
        assertEquals("\$34.876", VehicleDocumentsFormat.clp(34_876L))
    }

    @Test
    fun `range renders both bounds or the single one present`() {
        assertEquals(
            "\$5.000.000 – \$6.200.000",
            VehicleDocumentsFormat.range(5_000_000L, 6_200_000L),
        )
        assertEquals(
            "\$5.000.000 – \$6.200.000",
            VehicleDocumentsFormat.range(6_200_000L, 5_000_000L),
        )
        assertEquals("\$5.000.000", VehicleDocumentsFormat.range(5_000_000L, null))
        assertEquals("\$6.200.000", VehicleDocumentsFormat.range(null, 6_200_000L))
        assertNull(VehicleDocumentsFormat.range(null, null))
    }
}
