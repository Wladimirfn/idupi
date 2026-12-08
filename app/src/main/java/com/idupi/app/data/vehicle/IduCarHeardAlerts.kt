package com.idupi.app.data.vehicle

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One notice id that was auto-spoken by the car and when. */
@Serializable
data class HeardAlert(
    val id: String,
    val spokenAtMillis: Long,
)

/**
 * Pure policy for "this alert was already auto-spoken".
 *
 * The policy instance is restored from the persisted snapshot at session start,
 * so a new IduCarCockpitHost (new car session or process) still knows what the
 * previous sessions announced. Entries older than 7 days are pruned and the
 * list is bounded to the newest 200 ids.
 */
internal class IduCarHeardAlertsPolicy(
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    private var entries: List<HeardAlert> = emptyList()

    fun restore(saved: List<HeardAlert>) {
        entries = prune(saved, nowMillis())
    }

    fun snapshot(): List<HeardAlert> = entries

    fun shouldAnnounce(id: String): Boolean =
        id.isNotBlank() && entries.none { it.id == id }

    /** Records the id before speaking; interruption still counts as "heard". */
    fun markAnnounced(id: String) {
        if (id.isBlank()) return
        val now = nowMillis()
        entries = prune(entries.filterNot { it.id == id } + HeardAlert(id, now), now)
    }

    fun pruneExpired() {
        entries = prune(entries, nowMillis())
    }

    companion object {
        const val MAX_ENTRIES = 200
        const val RETENTION_MILLIS = 7L * 24L * 60L * 60L * 1000L
    }

    private fun prune(list: List<HeardAlert>, now: Long): List<HeardAlert> =
        list
            .filter { it.id.isNotBlank() && now - it.spokenAtMillis <= RETENTION_MILLIS }
            .sortedBy { it.spokenAtMillis }
            .takeLast(MAX_ENTRIES)
}

/**
 * Small JSON-backed store in noBackupFilesDir. It keeps only ids already
 * auto-spoken; no alert content and nothing leaves the device.
 */
class IduCarHeardAlertsStore(context: Context) {

    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val policy = IduCarHeardAlertsPolicy()
    private var loaded = false

    @Synchronized
    fun shouldAnnounce(id: String): Boolean {
        ensureLoaded()
        policy.pruneExpired()
        return policy.shouldAnnounce(id)
    }

    @Synchronized
    fun markAnnounced(id: String) {
        ensureLoaded()
        policy.markAnnounced(id)
        persist()
    }

    @Synchronized
    fun snapshot(): List<HeardAlert> {
        ensureLoaded()
        return policy.snapshot()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val saved = runCatching {
            if (!file.baseFile.exists()) {
                emptyList()
            } else {
                json.decodeFromString(
                    ListSerializer(HeardAlert.serializer()),
                    file.readFully().decodeToString(),
                )
            }
        }.getOrElse {
            Log.w(TAG, "failed to read heard alerts", it)
            emptyList()
        }
        policy.restore(saved)
    }

    private fun persist() {
        runCatching {
            val bytes = json.encodeToString(
                ListSerializer(HeardAlert.serializer()),
                policy.snapshot(),
            ).encodeToByteArray()
            val output = file.startWrite()
            try {
                output.write(bytes)
                output.fd.sync()
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }.onFailure {
            Log.w(TAG, "failed to persist heard alerts", it)
        }
    }

    private companion object {
        private const val TAG = "IduCarHeardAlerts"
        private const val FILE_NAME = "iduCar-heard-alerts.json"
    }
}
