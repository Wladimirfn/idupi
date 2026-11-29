package com.idupi.app.data.lan

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Small app-private, no-backup secret map (lan-devices T2/T3): Android TV
 * server-key pins and Samsung pairing tokens. One JSON file per driver, atomic
 * temp-file write, corrupt content reads as empty. Values never go to a log.
 */
class LanSecretStore(context: Context, private val fileName: String) {

    private val file = File(File(context.applicationContext.noBackupFilesDir, DIRECTORY), fileName)
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun get(id: String): String? = load().values[id]?.takeIf { it.isNotBlank() }

    @Synchronized
    fun put(id: String, value: String) {
        if (id.isBlank() || value.isBlank()) return
        val current = load()
        write(current.copy(values = current.values + (id to value)))
    }

    @Synchronized
    fun remove(id: String) {
        val current = load()
        if (id !in current.values) return
        write(current.copy(values = current.values - id))
    }

    @Synchronized
    fun clear() {
        if (load().values.isNotEmpty()) write(SecretFile())
    }

    private fun load(): SecretFile {
        if (!file.isFile) return SecretFile()
        return runCatching { json.decodeFromString<SecretFile>(file.readText()) }
            .getOrDefault(SecretFile())
    }

    private fun write(value: SecretFile) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "$fileName.tmp")
            temp.writeText(json.encodeToString(value))
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText())
                temp.delete()
            }
        }
    }

    private companion object {
        const val DIRECTORY = "lan"
    }
}

@Serializable
private data class SecretFile(
    val values: Map<String, String> = emptyMap(),
)
