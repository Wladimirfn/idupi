package com.idupi.app.data.health.scale

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Mass
import com.idupi.app.data.health.HealthConnectAvailability
import com.idupi.app.data.health.HealthConnectPermissions
import com.idupi.app.data.health.healthConnectAvailability
import java.time.Instant
import java.time.ZoneId

/** Health Connect write surface used by the scale confirmation buttons. */
object ScaleHealth {

    /** `android.permission.health.WRITE_WEIGHT`; also goes in the manifest. */
    val WEIGHT_WRITE_PERMISSION: String =
        HealthPermission.getWritePermission(WeightRecord::class)

    /** `android.permission.health.WRITE_HEART_RATE`; also goes in the manifest. */
    val HEART_RATE_WRITE_PERMISSION: String =
        HealthPermission.getWritePermission(HeartRateRecord::class)

    /**
     * Health Connect 1.1.0 has no body-impedance record type, so an impedance
     * reading is shown in the card and never written. Flip this only when a
     * fitting record type ships; the card copy follows the same flag.
     */
    const val IMPEDANCE_RECORD_SUPPORTED = false
}

/**
 * Writes owner-confirmed scale readings to Health Connect (T3). Weight is the
 * primary record; a measured heart rate is a second single-sample record.
 * Every record carries a stable clientRecordId, so re-saving the same
 * measurement updates it instead of duplicating it.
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

    /** Writes one heart-rate sample; false without availability or permission. */
    suspend fun writeHeartRate(
        bpm: Int,
        timestampSeconds: Long,
        clientRecordId: String,
    ): Boolean {
        if (!isAvailable()) return false
        if (bpm !in MIN_BPM..MAX_BPM) return false
        if (ScaleHealth.HEART_RATE_WRITE_PERMISSION !in HealthConnectPermissions.granted(context)) {
            return false
        }
        val instant = Instant.ofEpochSecond(timestampSeconds)
        val offset = ZoneId.systemDefault().rules.getOffset(instant)
        val record = HeartRateRecord(
            startTime = instant,
            startZoneOffset = offset,
            endTime = instant,
            endZoneOffset = offset,
            samples = listOf(HeartRateRecord.Sample(instant, bpm.toLong())),
            metadata = Metadata.manualEntryWithId(clientRecordId),
        )
        return runCatching {
            HealthConnectClient.getOrCreate(context).insertRecords(listOf(record))
            true
        }.getOrDefault(false)
    }

    private companion object {
        const val MIN_BPM = 20
        const val MAX_BPM = 250
    }
}
