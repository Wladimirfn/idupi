package com.idupi.app.data.lan.lg

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Stored pairing data for one TV. */
@Serializable
data class LgCredential(
    val clientKey: String? = null,
    val mac: String? = null,
)

/**
 * LG pairing keys and the TV's MAC, app-private and excluded from every cloud
 * or device backup (`noBackupFilesDir`), as the Design's minimum requires.
 * The file is JSON so a corrupt value degrades to "not paired" instead of
 * blocking discovery; writes go through a temp file and a rename.
 */
class LgCredentialsStore(context: Context) {

    private val file = File(
        File(context.applicationContext.noBackupFilesDir, DIRECTORY),
        FILE_NAME,
    )

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    @Synchronized
    fun get(deviceId: String): LgCredential? = load().devices[deviceId]

    @Synchronized
    fun save(deviceId: String, clientKey: String?, mac: String?) {
        val current = load()
        val previous = current.devices[deviceId]
        val updated = LgCredential(
            clientKey = clientKey?.takeIf { it.isNotBlank() } ?: previous?.clientKey,
            mac = mac?.takeIf { it.isNotBlank() } ?: previous?.mac,
        )
        write(current.copy(devices = current.devices + (deviceId to updated)))
    }

    @Synchronized
    fun clear(deviceId: String) {
        val current = load()
        if (deviceId !in current.devices) return
        write(current.copy(devices = current.devices - deviceId))
    }

    private fun load(): LgCredentialFile {
        if (!file.isFile) return LgCredentialFile()
        return runCatching { json.decodeFromString<LgCredentialFile>(file.readText()) }
            .getOrDefault(LgCredentialFile())
    }

    private fun write(value: LgCredentialFile) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "$FILE_NAME.tmp")
            temp.writeText(json.encodeToString(value))
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText())
                temp.delete()
            }
        }
    }

    private companion object {
        const val DIRECTORY = "lan"
        const val FILE_NAME = "lg-credentials.json"
    }
}

@Serializable
private data class LgCredentialFile(
    val devices: Map<String, LgCredential> = emptyMap(),
)
