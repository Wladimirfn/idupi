package com.idupi.app.data.health.nudge

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.idupi.app.data.health.HealthConnectAvailability
import com.idupi.app.data.health.HealthConnectPermissions
import com.idupi.app.data.health.healthConnectAvailability
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Reads the phone's steps as per-hour counts for the last [DAYS] owner-local
 * days (task D1). The nudge policy only needs an approximate "usual activity
 * by hour", so each record is attributed to the local hour of its start.
 *
 * Read-only: missing Health Connect, a missing permission or a failing read
 * return an empty map and the policy simply skips pattern nudges. No value ever
 * reaches a log line.
 */
class HealthHourlyStepsReader(private val context: Context) {

    suspend fun read(
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        days: Int = DAYS,
    ): Map<LocalDate, List<Int>> {
        if (healthConnectAvailability(context) != HealthConnectAvailability.AVAILABLE) {
            return emptyMap()
        }
        if (HealthPermission.getReadPermission(StepsRecord::class) !in
            HealthConnectPermissions.granted(context)
        ) {
            return emptyMap()
        }
        val client = runCatching { HealthConnectClient.getOrCreate(context) }.getOrNull()
            ?: return emptyMap()

        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val start = today.minusDays((days - 1).toLong()).atStartOfDay(zone).toInstant()
        val buckets = mutableMapOf<LocalDate, MutableList<Int>>()

        runCatching {
            var pageToken: String? = null
            var pages = 0
            do {
                val response = client.readRecords(
                    ReadRecordsRequest(
                        recordType = StepsRecord::class,
                        timeRangeFilter = TimeRangeFilter.between(
                            start,
                            Instant.ofEpochMilli(nowMillis),
                        ),
                        ascendingOrder = true,
                        pageSize = PAGE_SIZE,
                        pageToken = pageToken,
                    )
                )
                response.records.forEach { record ->
                    val at = record.startTime.atZone(zone)
                    val date = at.toLocalDate()
                    if (date.isBefore(today.minusDays((days - 1).toLong())) || date.isAfter(today)) {
                        return@forEach
                    }
                    val bucket = buckets.getOrPut(date) { MutableList(24) { 0 } }
                    val hour = at.hour.coerceIn(0, 23)
                    bucket[hour] = bucket[hour] + record.count.toInt()
                }
                pageToken = response.pageToken
                pages += 1
            } while (pageToken != null && pages < MAX_PAGES)
        }.onFailure { Log.w(TAG, "hourly steps read failed: ${it.javaClass.simpleName}") }

        // A day with no step records is exactly the "still all day" case the
        // pattern rule needs, so today always has a bucket (zeros).
        buckets.getOrPut(today) { MutableList(24) { 0 } }
        return buckets
    }

    private companion object {
        const val TAG = "HealthHourlySteps"
        const val DAYS = 14
        const val PAGE_SIZE = 1_000
        const val MAX_PAGES = 20
    }
}
