package com.idupi.app.data.health.scale

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Mass
import com.idupi.app.data.health.HealthConnectAvailability
import com.idupi.app.data.health.HealthConnectPermissions
import com.idupi.app.data.health.healthConnectAvailability
import java.time.Instant
import java.time.ZoneId

/** Health Connect write surface used by the S200 confirmation buttons. */
object ScaleHealth {

    /** `android.permission.health.WRITE_WEIGHT`; also goes in the manifest. */
    val WEIGHT_WRITE_PERMISSION: String =
        HealthPermission.getWritePermission(WeightRecord::class)
}

/**
 * Writes the owner-confirmed S200 weight to Health Connect (polish round T6).
 * The record carries a stable clientRecordId so re-saving the same measurement
 * updates the same record instead of duplicating it.
 */
class HealthWeightWriter(private val context: Context) {

    fun isAvailable(): Boolean =
        healthConnectAvailability(context) == HealthConnectAvailability.AVAILABLE

    suspend fun hasWritePermission(): Boolean =
        ScaleHealth.WEIGHT_WRITE_PERMISSION in HealthConnectPermissions.granted(context)

    suspend fun write(
        weightKg: Double,
        timestampSeconds: Long,
        clientRecordId: String,
    ): Boolean {
        if (!isAvailable() || !hasWritePermission()) return false
        if (weightKg <= 0.0) return false
        val instant = Instant.ofEpochSecond(timestampSeconds)
        val record = WeightRecord(
            time = instant,
            zoneOffset = ZoneId.systemDefault().rules.getOffset(instant),
            weight = Mass.kilograms(weightKg),
            metadata = Metadata.manualEntryWithId(clientRecordId),
        )
        return runCatching {
            HealthConnectClient.getOrCreate(context).insertRecords(listOf(record))
            true
        }.getOrDefault(false)
    }
}
