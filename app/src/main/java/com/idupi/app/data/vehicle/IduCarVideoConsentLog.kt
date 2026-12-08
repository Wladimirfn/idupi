package com.idupi.app.data.vehicle

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.Json

/**
 * Append-only local log of signed video consents.
 *
 * One JSON object per line in `noBackupFilesDir/iduCar-video-consents.jsonl`.
 * Never uploaded; malformed lines are skipped when reading so a partial append
 * cannot poison the whole log.
 */
class IduCarVideoConsentLog(context: Context) {

    private val file = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun append(consent: VideoConsent) {
        runCatching {
            val line = json.encodeToString(VideoConsent.serializer(), consent) + "\n"
            FileOutputStream(file, true).use { output ->
                output.write(line.encodeToByteArray())
                output.flush()
                output.fd.sync()
            }
        }.onFailure {
            Log.w(TAG, "failed to append video consent", it)
        }
    }

    @Synchronized
    fun readAll(): List<VideoConsent> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines().mapNotNull { line ->
                if (line.isBlank()) {
                    null
                } else {
                    runCatching {
                        json.decodeFromString(VideoConsent.serializer(), line)
                    }.getOrNull()
                }
            }
        }.getOrElse {
            Log.w(TAG, "failed to read video consents", it)
            emptyList()
        }
    }

    private companion object {
        private const val TAG = "IduCarConsent"
        private const val FILE_NAME = "iduCar-video-consents.jsonl"
    }
}
