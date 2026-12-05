package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleReportApplyPolicyTest {

    private val now = 1_765_000_000_000L

    private val vehicle = VehicleProfile(
        id = "veh-1",
        name = "Mi Celerio",
        brand = "Suzuki",
        model = "Celerio",
        year = 2023,
        odometerKm = 24_532,
    )

    private fun plan(
        extraction: VehicleReportExtraction,
        applyPermit: Boolean = false,
        applyOdometer: Boolean = false,
        applySpec: Boolean = false,
        replaceSpec: Boolean = false,
        car: VehicleProfile = vehicle,
    ): VehicleReportApplyPlan = VehicleReportApplyPolicy.build(
        vehicle = car,
        extraction = extraction,
        applyPermit = applyPermit,
        applyOdometer = applyOdometer,
        applySpec = applySpec,
        replaceSpecValues = replaceSpec,
        nowMillis = now,
        currentYear = 2026,
    )

    @Test
    fun `a report tasacion computes the permit with the january utm`() {
        val result = plan(
            VehicleReportExtraction(tasacionFiscalClp = 3_487_600L, year = 2026),
            applyPermit = true,
        )

        val permit = requireNotNull(result.permit)
        assertEquals(2026, permit.year)
        assertEquals(3_487_600L, permit.tasacionFiscalClp)
        assertEquals(34_876L, permit.permisoClp)
        assertTrue(permit.permisoComputed)
        assertEquals(now, permit.updatedAtMillis)
        assertEquals("", permit.siiCode)
    }

    @Test
    fun `an extracted permiso wins and is not marked computed`() {
        val result = plan(
            VehicleReportExtraction(
                tasacionFiscalClp = 9_000_000L,
                permisoClp = 250_000L,
                year = 2026,
            ),
            applyPermit = true,
        )

        val permit = requireNotNull(result.permit)
        assertEquals(250_000L, permit.permisoClp)
        assertFalse(permit.permisoComputed)
    }

    @Test
    fun `a year without utm keeps the stored permit and sii code`() {
        val existing = VehiclePermitInfo(
            year = 2023,
            tasacionFiscalClp = 9_000_000L,
            permisoClp = 310_000L,
            permisoComputed = false,
            siiCode = "SIICODE",
        )
        val car = vehicle.copy(documents = VehicleDocuments(permit = existing))

        val result = plan(
            VehicleReportExtraction(tasacionFiscalClp = 9_500_000L, year = 2023),
            applyPermit = true,
            car = car,
        )

        val permit = requireNotNull(result.permit)
        assertEquals(2023, permit.year)
        assertEquals(9_500_000L, permit.tasacionFiscalClp)
        assertEquals(310_000L, permit.permisoClp)
        assertFalse(permit.permisoComputed)
        assertEquals("SIICODE", permit.siiCode)
    }

    @Test
    fun `the permit row is offered only when a permit can be built`() {
        assertFalse(
            VehicleReportApplyPolicy.permitApplies(VehicleReportExtraction(year = 2023), vehicle),
        )
        assertTrue(
            VehicleReportApplyPolicy.permitApplies(
                VehicleReportExtraction(tasacionFiscalClp = 3_000_000L),
                vehicle,
            ),
        )

        val withExisting = vehicle.copy(
            documents = VehicleDocuments(
                permit = VehiclePermitInfo(year = 2026, tasacionFiscalClp = 8_000_000L),
            ),
        )
        assertTrue(
            VehicleReportApplyPolicy.permitApplies(
                VehicleReportExtraction(permisoClp = 34_876L),
                withExisting,
            ),
        )
        assertFalse(
            VehicleReportApplyPolicy.permitApplies(
                VehicleReportExtraction(permisoClp = 34_876L),
                vehicle,
            ),
        )
    }

    @Test
    fun `the odometer is offered and applied only when it moves forward`() {
        assertTrue(
            VehicleReportApplyPolicy.odometerApplies(
                VehicleReportExtraction(odometerKm = 30_000),
                vehicle,
            ),
        )
        assertFalse(
            VehicleReportApplyPolicy.odometerApplies(
                VehicleReportExtraction(odometerKm = 24_532),
                vehicle,
            ),
        )
        assertFalse(
            VehicleReportApplyPolicy.odometerApplies(
                VehicleReportExtraction(odometerKm = 20_000),
                vehicle,
            ),
        )

        assertEquals(
            30_000,
            plan(VehicleReportExtraction(odometerKm = 30_000), applyOdometer = true).odometerKm,
        )
        assertNull(
            plan(VehicleReportExtraction(odometerKm = 20_000), applyOdometer = true).odometerKm,
        )
        assertNull(
            plan(VehicleReportExtraction(odometerKm = 30_000), applyOdometer = false).odometerKm,
        )
    }

    @Test
    fun `spec fills only blank rows by default and preserves the sheet`() {
        val car = vehicle.copy(
            specs = VehicleSpecSheet(
                versionLabel = "Suzuki Celerio 5MT GL",
                source = VehicleSpecSource.CATALOG,
                values = mapOf(VehicleSpecKey.ENGINE_TYPE to "K10C Dual Jet"),
            ),
        )

        val result = plan(
            VehicleReportExtraction(
                spec = mapOf(
                    VehicleSpecKey.ENGINE_TYPE to "Otro motor",
                    VehicleSpecKey.TIRES to "165/70 R14",
                ),
            ),
            applySpec = true,
            car = car,
        )

        val sheet = requireNotNull(result.specSheet)
        assertEquals("K10C Dual Jet", sheet.value(VehicleSpecKey.ENGINE_TYPE))
        assertEquals("165/70 R14", sheet.value(VehicleSpecKey.TIRES))
        assertEquals("Suzuki Celerio 5MT GL", sheet.versionLabel)
        assertEquals(VehicleSpecSource.MANUAL, sheet.source)
    }

    @Test
    fun `replacing spec values overwrites them`() {
        val car = vehicle.copy(
            specs = VehicleSpecSheet(
                values = mapOf(VehicleSpecKey.ENGINE_TYPE to "K10C Dual Jet"),
            ),
        )

        val result = plan(
            VehicleReportExtraction(
                spec = mapOf(VehicleSpecKey.ENGINE_TYPE to "Otro motor"),
            ),
            applySpec = true,
            replaceSpec = true,
            car = car,
        )

        assertEquals(
            "Otro motor",
            requireNotNull(result.specSheet).value(VehicleSpecKey.ENGINE_TYPE),
        )
    }

    @Test
    fun `an unchanged spec produces no write`() {
        val car = vehicle.copy(
            specs = VehicleSpecSheet(values = mapOf(VehicleSpecKey.TIRES to "165/70 R14")),
        )

        val result = plan(
            VehicleReportExtraction(spec = mapOf(VehicleSpecKey.TIRES to "165/70 R14")),
            applySpec = true,
            car = car,
        )

        assertNull(result.specSheet)
    }

    @Test
    fun `a first spec sheet is created as manual`() {
        val result = plan(
            VehicleReportExtraction(spec = mapOf(VehicleSpecKey.SEATS to "5")),
            applySpec = true,
        )

        val sheet = requireNotNull(result.specSheet)
        assertEquals("5", sheet.value(VehicleSpecKey.SEATS))
        assertEquals(VehicleSpecSource.MANUAL, sheet.source)
        assertEquals("", sheet.versionLabel)
    }

    @Test
    fun `unchecked blocks produce no writes`() {
        val result = plan(
            VehicleReportExtraction(
                tasacionFiscalClp = 9_000_000L,
                permisoClp = 250_000L,
                year = 2026,
                odometerKm = 30_000,
                spec = mapOf(VehicleSpecKey.SEATS to "5"),
            ),
        )

        assertNull(result.permit)
        assertNull(result.odometerKm)
        assertNull(result.specSheet)
    }
}
