package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkClaim
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkClaimDevice
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiBlobStorage
import com.idupi.app.data.xiaomi.store.XiaomiDeviceStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Import mapping from the PC claim payload into the encrypted stores (T9).
 *
 * The claim DTO is the same one the cloud/extractor routes feed, so one
 * importer keeps tokens, per-MAC BLE keys and the Spanish copy in one place.
 */
class XiaomiImporterTest {

    private val claimJsonDevices = listOf(
        XiaomiPcLinkClaimDevice(
            did = "123",
            name = "Purifier",
            model = "zhimi.airp.mb5",
            mac = "AA:BB:CC:DD:EE:01",
            ip = "192.168.1.20",
            token = "00112233445566778899aabbccddeeff",
            beaconkey = null,
            home = "Casa",
            region = "us",
        ),
        XiaomiPcLinkClaimDevice(
            did = "blt.3.1",
            name = "Scale",
            model = "xiaomi.scales.ms113",
            mac = "AA:BB:CC:DD:EE:02",
            ip = "",
            token = "",
            beaconkey = "aabbccddeeff00112233445566778899",
            home = "Casa",
            region = "de",
        ),
    )

    private val devices = MemoryStorage()
    private val keys = MemoryStorage()

    private fun importerCandidates(claim: XiaomiPcLinkClaim = XiaomiPcLinkClaim(claimJsonDevices)): List<XiaomiDeviceCandidate> =
        claim.devices.map { it.toCandidate() }

    @Test
    fun `claim devices import into the encrypted stores`() {
        val deviceStore = XiaomiDeviceStore(devices)
        val keyStore = XiaomiBleKeyStore(keys, { null }, {})

        val result = XiaomiImporter.import(deviceStore, keyStore, importerCandidates())

        assertEquals(2, result?.deviceCount)
        assertEquals(1, result?.keyCount)
        assertEquals(0, result?.skippedKeyCount)

        val stored = deviceStore.load()
        assertEquals(listOf("123", "blt.3.1"), stored.map { it.did })
        val purifier = stored.first { it.did == "123" }
        assertEquals("Purifier", purifier.name)
        assertEquals("zhimi.airp.mb5", purifier.model)
        assertEquals("192.168.1.20", purifier.ip)
        assertEquals("00112233445566778899aabbccddeeff", purifier.token)
        assertEquals("Casa", purifier.home)

        assertArrayEquals(
            XiaomiBleKeyStore.parseKeyHex("aabbccddeeff00112233445566778899"),
            keyStore.keyForMac("AA:BB:CC:DD:EE:02"),
        )
        assertNull(keyStore.keyForMac("AA:BB:CC:DD:EE:01"))
    }

    @Test
    fun `a bluetooth device without a mac keeps the device and skips its key`() {
        val deviceStore = XiaomiDeviceStore(devices)
        val keyStore = XiaomiBleKeyStore(keys, { null }, {})
        val candidates = importerCandidates(
            XiaomiPcLinkClaim(
                listOf(
                    XiaomiPcLinkClaimDevice(
                        did = "blt.9.9",
                        name = "Sensor",
                        mac = "",
                        beaconkey = "aabbccddeeff00112233445566778899",
                    ),
                ),
            ),
        )

        val result = XiaomiImporter.import(deviceStore, keyStore, candidates)

        assertEquals(1, result?.deviceCount)
        assertEquals(0, result?.keyCount)
        assertEquals(1, result?.skippedKeyCount)
        assertEquals(listOf("blt.9.9"), deviceStore.load().map { it.did })
    }

    @Test
    fun `a device store write failure reports no import and leaves the message honest`() {
        devices.failWrite = true
        val deviceStore = XiaomiDeviceStore(devices)

        assertNull(XiaomiImporter.import(deviceStore, XiaomiBleKeyStore(keys, { null }, {}), importerCandidates()))
    }

    @Test
    fun `an empty selection imports nothing`() {
        val result = XiaomiImporter.import(
            XiaomiDeviceStore(devices),
            XiaomiBleKeyStore(keys, { null }, {}),
            emptyList(),
        )

        assertEquals(0, result?.deviceCount)
        assertEquals(0, result?.keyCount)
        assertTrue(XiaomiDeviceStore(devices).load().isEmpty())
    }

    @Test
    fun `the success message counts devices and keys`() {
        assertEquals("Se importaron 2 dispositivos y 1 llave.", XiaomiImporter.message(XiaomiImportResult(2, 1, 0)))
        assertEquals("Se importó 1 dispositivo.", XiaomiImporter.message(XiaomiImportResult(1, 0, 0)))
        assertEquals("Se importaron 3 dispositivos y 2 llaves.", XiaomiImporter.message(XiaomiImportResult(3, 2, 0)))
    }

    @Test
    fun `skipped keys are reported without any key or mac`() {
        val message = XiaomiImporter.message(XiaomiImportResult(1, 0, 1))

        assertEquals(
            "Se importó 1 dispositivo. 1 llave no se guardó porque el " +
                "dispositivo no trae MAC válida.",
            message,
        )
        assertEquals(
            "Se importaron 2 dispositivos. 2 llaves no se guardaron porque el " +
                "dispositivo no trae MAC válida.",
            XiaomiImporter.message(XiaomiImportResult(2, 0, 2)),
        )
    }

    private class MemoryStorage : XiaomiBlobStorage {
        private var bytes: ByteArray? = null
        var failWrite = false

        override fun read(): ByteArray? = bytes

        override fun write(bytes: ByteArray): Boolean {
            if (failWrite) return false
            this.bytes = bytes
            return true
        }

        override fun clear() {
            bytes = null
        }
    }
}
