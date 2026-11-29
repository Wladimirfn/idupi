package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiDeviceStore

/** What one import wrote into the encrypted stores. */
data class XiaomiImportResult(
    val deviceCount: Int,
    val keyCount: Int,
    val skippedKeyCount: Int,
)

/**
 * The single import path for every Xiaomi source: the cloud scan (T1), the
 * extractor text and the PC-assisted claim (T9). Devices go to the encrypted
 * per-did store; Bluetooth beacon keys go to the per-MAC key store. Nothing is
 * logged here: one import is the same code and the same Spanish copy no matter
 * where the candidates came from.
 */
object XiaomiImporter {

    /**
     * @return the written counts, or null when the device store refused the
     *   write. A BLE key that cannot be saved (bad key or missing MAC) is
     *   counted in [XiaomiImportResult.skippedKeyCount] instead of failing the
     *   whole import.
     */
    fun import(
        deviceStore: XiaomiDeviceStore,
        keyStore: XiaomiBleKeyStore,
        chosen: List<XiaomiDeviceCandidate>,
    ): XiaomiImportResult? {
        if (chosen.isEmpty()) return XiaomiImportResult(0, 0, 0)
        if (!deviceStore.upsert(chosen.map { it.toStored() })) return null
        var savedKeys = 0
        var skippedKeys = 0
        for (candidate in chosen) {
            val keyHex = candidate.beaconKey
            if (!candidate.isBluetooth || keyHex.isNullOrBlank()) continue
            val key = XiaomiBleKeyStore.parseKeyHex(keyHex)
            if (key == null || candidate.mac.isBlank()) {
                skippedKeys += 1
                continue
            }
            if (keyStore.saveForMac(candidate.mac, key)) {
                savedKeys += 1
            } else {
                skippedKeys += 1
            }
        }
        return XiaomiImportResult(
            deviceCount = chosen.size,
            keyCount = savedKeys,
            skippedKeyCount = skippedKeys,
        )
    }

    fun message(result: XiaomiImportResult): String = buildString {
        if (result.deviceCount == 1) {
            append("Se importó 1 dispositivo")
        } else {
            append("Se importaron ${result.deviceCount} dispositivos")
        }
        when (result.keyCount) {
            0 -> append(".")
            1 -> append(" y 1 llave.")
            else -> append(" y ${result.keyCount} llaves.")
        }
        when (result.skippedKeyCount) {
            0 -> Unit
            1 -> append(" 1 llave no se guardó porque el dispositivo no trae MAC válida.")
            else -> append(
                " ${result.skippedKeyCount} llaves no se guardaron porque el " +
                    "dispositivo no trae MAC válida.",
            )
        }
    }
}
