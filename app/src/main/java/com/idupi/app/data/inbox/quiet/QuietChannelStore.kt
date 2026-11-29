package com.idupi.app.data.inbox.quiet

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class QuietRecordFile(val records: List<QuietChannelRecord> = emptyList())

/**
 * JSON face of the lowered-channel ledger (T7b). Pure so a corrupt or
 * truncated value is tested without an Android Context: keeping the ledger is
 * what makes a restore possible after a restart, so a bad blob must read as
 * "nothing recorded" instead of crashing the listener.
 */
object QuietRecordsCodec {

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(records: List<QuietChannelRecord>): String =
        json.encodeToString(QuietRecordFile(records))

    fun decode(raw: String?): List<QuietChannelRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        // A hand-edited or corrupt value must never make the manager restore an
        // importance the helper would refuse (0 blocks listener delivery).
        return runCatching { json.decodeFromString<QuietRecordFile>(raw).records }
            .getOrDefault(emptyList())
            .filter {
                it.packageName.isNotBlank() &&
                    it.channelId.isNotBlank() &&
                    it.originalImportance in MIN_RESTORABLE_IMPORTANCE..MAX_IMPORTANCE
            }
    }

    private const val MIN_RESTORABLE_IMPORTANCE = 1
    private const val MAX_IMPORTANCE = 5
}

/**
 * Durable ledger of the channels quiet mode lowered (T7b).
 *
 * SharedPreferences with `commit()` on purpose: a record must be on disk
 * BEFORE the helper changes another app's channel, or a process death would
 * leave a muted app that nothing can restore.
 */
class QuietChannelStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(): List<QuietChannelRecord> =
        QuietRecordsCodec.decode(preferences.getString(KEY_RECORDS, null))

    /** Persists [record]; false means it is NOT safe to lower the channel. */
    fun add(record: QuietChannelRecord): Boolean = synchronized(LOCK) {
        val current = load()
        if (current.any { QuietChannelKey(it) == QuietChannelKey(record) }) return true
        write(current + record)
    }

    fun keepOnly(records: List<QuietChannelRecord>): Boolean = synchronized(LOCK) {
        write(records)
    }

    private fun write(records: List<QuietChannelRecord>): Boolean =
        preferences.edit()
            .putString(KEY_RECORDS, QuietRecordsCodec.encode(records))
            .commit()

    private companion object {
        const val PREFERENCES_NAME = "idupi_quiet_channels"
        const val KEY_RECORDS = "records"
        val LOCK = Any()
    }
}
