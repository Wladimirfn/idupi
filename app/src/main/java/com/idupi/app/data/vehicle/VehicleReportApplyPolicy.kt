package com.idupi.app.data.vehicle

/** What one applied report changes; every field is optional. */
data class VehicleReportApplyPlan(
    val permit: VehiclePermitInfo? = null,
    val odometerKm: Int? = null,
    val specSheet: VehicleSpecSheet? = null,
)

/**
 * R10f: turns a parsed [VehicleReportExtraction] and the owner's checkboxes
 * into the exact writes to persist. It never overwrites the odometer with a
 * lower reading, and it fills only blank spec rows unless the owner asked to
 * replace existing values (which marks the sheet as manual, like R10e).
 */
object VehicleReportApplyPolicy {

    /** The odometer row is offered only when the report is ahead of the car. */
    fun odometerApplies(
        extraction: VehicleReportExtraction,
        vehicle: VehicleProfile,
    ): Boolean = extraction.odometerKm?.let { it > vehicle.odometerKm } == true

    /** The permit row is offered only when a permit can actually be built. */
    fun permitApplies(
        extraction: VehicleReportExtraction,
        vehicle: VehicleProfile,
    ): Boolean {
        if (extraction.tasacionFiscalClp == null && extraction.permisoClp == null) return false
        val tasacion = extraction.tasacionFiscalClp
            ?: vehicle.documents.permit?.tasacionFiscalClp
            ?: return false
        return tasacion > 0L
    }

    fun build(
        vehicle: VehicleProfile,
        extraction: VehicleReportExtraction,
        applyPermit: Boolean,
        applyOdometer: Boolean,
        applySpec: Boolean,
        replaceSpecValues: Boolean,
        nowMillis: Long,
        currentYear: Int,
    ): VehicleReportApplyPlan = VehicleReportApplyPlan(
        permit = if (applyPermit) permitFrom(vehicle, extraction, nowMillis, currentYear) else null,
        odometerKm = extraction.odometerKm
            ?.takeIf { applyOdometer && it > vehicle.odometerKm },
        specSheet = if (applySpec) {
            mergeSpec(vehicle.specs, extraction.spec, replaceSpecValues)
        } else {
            null
        },
    )

    private fun permitFrom(
        vehicle: VehicleProfile,
        extraction: VehicleReportExtraction,
        nowMillis: Long,
        currentYear: Int,
    ): VehiclePermitInfo? {
        val existing = vehicle.documents.permit
        val tasacion = extraction.tasacionFiscalClp ?: existing?.tasacionFiscalClp ?: return null
        if (tasacion <= 0L) return null
        val year = extraction.year ?: existing?.year ?: vehicle.year ?: currentYear
        val extractedPermiso = extraction.permisoClp
        val utmJanuary = PermitCirculationPolicy.utmJanuary(year)
        val permiso: Long
        val computed: Boolean
        when {
            extractedPermiso != null && extractedPermiso > 0L -> {
                permiso = extractedPermiso
                computed = false
            }

            utmJanuary != null -> {
                permiso = PermitCirculationPolicy.compute(
                    tasacionClp = tasacion,
                    utmClp = utmJanuary,
                )
                computed = true
            }

            else -> {
                permiso = existing?.permisoClp ?: 0L
                computed = existing?.permisoComputed ?: false
            }
        }
        if (permiso <= 0L) return null
        return VehiclePermitInfo(
            year = year,
            tasacionFiscalClp = tasacion,
            permisoClp = permiso,
            permisoComputed = computed,
            siiCode = existing?.siiCode.orEmpty(),
            updatedAtMillis = nowMillis,
        )
    }

    private fun mergeSpec(
        current: VehicleSpecSheet?,
        extracted: Map<VehicleSpecKey, String>,
        replaceExisting: Boolean,
    ): VehicleSpecSheet? {
        if (extracted.isEmpty()) return null
        val base = current ?: VehicleSpecSheet()
        val values = base.values.toMutableMap()
        var changed = false
        extracted.forEach { (key, raw) ->
            val value = raw.trim()
            if (value.isEmpty()) return@forEach
            if (!replaceExisting && base.value(key).isNotEmpty()) return@forEach
            if (values[key] != value) {
                values[key] = value
                changed = true
            }
        }
        if (!changed) return null
        return base.copy(
            source = VehicleSpecSource.MANUAL,
            values = values
                .mapValues { (_, value) -> value.trim() }
                .filterValues { it.isNotEmpty() },
        )
    }
}
