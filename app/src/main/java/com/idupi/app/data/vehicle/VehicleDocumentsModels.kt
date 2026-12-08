package com.idupi.app.data.vehicle

import kotlinx.serialization.Serializable

/**
 * R10f: where a stored market value or maintenance plan came from, shown as a
 * quiet label in the "Documentos y valores" card.
 */
@Serializable
enum class VehicleDataOrigin {
    /** Typed or confirmed by the owner. */
    MANUAL,

    /** Found by the PC agent on the web. */
    AGENT,

    /** Extracted from a plate report the owner pasted. */
    REPORT,
}

/**
 * R10f: the permiso de circulación the owner paid for one year.
 *
 * [permisoClp] is what the owner paid. When [permisoComputed] is true it was
 * calculated by [PermitCirculationPolicy] from [tasacionFiscalClp] and the
 * January UTM of [year]; otherwise the owner typed it. [siiCode] is the code
 * the SII page shows for the vehicle, kept for the owner's reference only.
 * Every field has a default so garage JSON written before R10f stays readable.
 */
@Serializable
data class VehiclePermitInfo(
    val year: Int = 0,
    val tasacionFiscalClp: Long = 0L,
    val permisoClp: Long = 0L,
    val permisoComputed: Boolean = false,
    val siiCode: String = "",
    val updatedAtMillis: Long = 0L,
)

/**
 * R10f: a referential Chilean used-market price range for the vehicle. The
 * bounds are nullable because a source may quote only one end; [sources] holds
 * the http(s) pages the agent used, and [asOfIso] is `yyyy-MM-dd`.
 */
@Serializable
data class VehicleMarketValue(
    val minClp: Long? = null,
    val maxClp: Long? = null,
    val notes: String = "",
    val asOfIso: String = "",
    val sources: List<String> = emptyList(),
    val origin: VehicleDataOrigin = VehicleDataOrigin.MANUAL,
)

/** R10f: one row of the manufacturer maintenance schedule. */
@Serializable
data class VehicleMaintenancePlanItem(
    val km: Int? = null,
    val months: Int? = null,
    val items: String = "",
)

/** R10f: the manufacturer maintenance schedule (pauta de mantención). */
@Serializable
data class VehicleMaintenancePlan(
    val items: List<VehicleMaintenancePlanItem> = emptyList(),
    val notes: String = "",
    val sources: List<String> = emptyList(),
    val asOfIso: String = "",
    val origin: VehicleDataOrigin = VehicleDataOrigin.MANUAL,
)

/**
 * R10f: every online/offline document the owner keeps for one vehicle.
 * Each block is optional and clears back to null, and the whole object has a
 * default so a [VehicleProfile] written before R10f decodes unchanged.
 */
@Serializable
data class VehicleDocuments(
    val permit: VehiclePermitInfo? = null,
    val marketValue: VehicleMarketValue? = null,
    val maintenancePlan: VehicleMaintenancePlan? = null,
)
