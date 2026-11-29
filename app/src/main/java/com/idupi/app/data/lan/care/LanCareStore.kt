package com.idupi.app.data.lan.care

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Everything the care feature persists: applied records and adb targets. */
@Serializable
data class CareState(
    val records: List<CareRecord> = emptyList(),
    val adbTargets: Map<String, AdbTarget> = emptyMap(),
)

/** JSON codec for the care store; blank or corrupt content reads as empty. */
object CareCodec {

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: CareState): String = json.encodeToString(state)

    fun decode(raw: String?): CareState {
        if (raw.isNullOrBlank()) return CareState()
        val decoded = runCatching { json.decodeFromString<CareState>(raw) }
            .getOrDefault(CareState())
        val records = decoded.records.filter {
            it.deviceId.isNotBlank() && it.key.isNotBlank() && it.setting.isNotBlank()
        }
        val targets = decoded.adbTargets.filter { (id, target) ->
            id.isNotBlank() && target.host.isNotBlank() && target.port in 1..65535
        }
        return CareState(records = records, adbTargets = targets)
    }
}

/**
 * Persisted care state in `noBackupFilesDir/lan/care.json`: the original value
 * of every setting/package IDUPI changed, plus the adb host/port of each TV.
 * Only exact values are stored; nothing here is secret.
 */
class LanCareStore(context: Context) {

    private val file = File(File(context.applicationContext.noBackupFilesDir, "lan"), "care.json")
    private val lock = Any()

    @Synchronized
    fun load(): CareState = CareCodec.decode(
        runCatching { if (file.isFile) file.readText() else null }.getOrNull()
    )

    @Synchronized
    fun save(state: CareState) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "care.json.tmp")
            temp.writeText(CareCodec.encode(state))
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText())
                temp.delete()
            }
        }
    }

    fun records(deviceId: String): List<CareRecord> =
        load().records.filter { it.deviceId == deviceId }

    fun records(deviceId: String, key: String): List<CareRecord> =
        load().records.filter { it.deviceId == deviceId && it.key == key }

    fun appliedKeys(deviceId: String): Set<String> =
        records(deviceId).mapTo(mutableSetOf()) { it.key }

    fun addRecords(records: List<CareRecord>) {
        if (records.isEmpty()) return
        val state = load()
        save(state.copy(records = CareRecords.merge(state.records, records)))
    }

    fun removeRecords(deviceId: String, key: String) {
        val state = load()
        val remaining = state.records.filterNot { it.deviceId == deviceId && it.key == key }
        if (remaining.size != state.records.size) save(state.copy(records = remaining))
    }

    fun adbTarget(deviceId: String): AdbTarget? = load().adbTargets[deviceId]

    fun saveAdbTarget(deviceId: String, target: AdbTarget) {
        if (deviceId.isBlank() || target.host.isBlank() || target.port !in 1..65535) return
        val state = load()
        save(state.copy(adbTargets = state.adbTargets + (deviceId to target)))
    }
}

/**
 * Record merge: the first original for a (device, key, setting) wins, so
 * applying the same option twice still reverts to the state before IDUPI.
 */
object CareRecords {

    fun merge(existing: List<CareRecord>, incoming: List<CareRecord>): List<CareRecord> {
        val seen = existing.mapTo(mutableSetOf()) { Triple(it.deviceId, it.key, it.setting) }
        val added = incoming.filter { Triple(it.deviceId, it.key, it.setting) !in seen }
        return existing + added
    }
}

/**
 * Pure revert planning. LG records keep the exact original value; Android TV
 * records keep `enabled`/`disabled` and only enable packages that were enabled.
 */
object CareRevert {

    fun plan(records: List<CareRecord>): List<RevertWrite> = records.mapNotNull { record ->
        val original = record.original ?: return@mapNotNull null
        RevertWrite(record.key, record.setting, original)
    }

    /** Packages to `pm enable` after an adb apply. */
    fun adbEnablePlan(records: List<CareRecord>): List<String> =
        records.filter { it.method == "adb" && it.original == "enabled" }
            .map { it.setting }

    /** Packages that were already disabled are left alone. */
    fun adbLeaveDisabled(records: List<CareRecord>): List<String> =
        records.filter { it.method == "adb" && it.original == "disabled" }
            .map { it.setting }
}
