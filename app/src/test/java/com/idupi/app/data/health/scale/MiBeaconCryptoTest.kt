package com.idupi.app.data.health.scale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * MiBeacon v4/v5 AES-CCM decrypt and 0x4E16 decoding (polish round T6).
 *
 * Vector from xiaomi-ble's `test_Xiaomi_Scale_S200_MJTZC02YM`
 * (https://github.com/Bluetooth-Devices/xiaomi-ble/blob/main/tests/test_parser.py):
 * bindkey 653b1b10e1cb35e4ac5e60fa45f3bf29, address D0:7B:6F:27:D7:29,
 * encrypted frame -> profile 1, 62.25 kg, timestamp 1762728842.
 */
class MiBeaconCryptoTest {

    private val address = hex("d07b6f27d729")
    private val bindkey = hex("653b1b10e1cb35e4ac5e60fa45f3bf29")
    private val frame = hex("4859044c019a80a275939010f0abc4fadc0600003d29c044")

    @Test
    fun `the known S200 vector decrypts to 62 point 25 kg`() {
        val reading = MiBeaconCrypto.read(frame, address, bindkey)

        requireNotNull(reading)
        assertEquals(1, reading.profile)
        assertEquals(62.25, reading.weightKg, 0.0001)
        assertEquals(1762728842L, reading.timestampSeconds)
    }

    @Test
    fun `a wrong bindkey fails the authentication tag`() {
        assertNull(MiBeaconCrypto.read(frame, address, ByteArray(16)))
    }

    @Test
    fun `an encrypted frame without a bindkey is not decoded`() {
        assertNull(MiBeaconCrypto.read(frame, address, null))
    }

    @Test
    fun `an idle frame has nothing to decode`() {
        val idle = hex("1059044c0129d7276f7bd0")

        assertNull(MiBeaconCrypto.read(idle, address, bindkey))
    }

    @Test
    fun `a plaintext S200 measurement is refused`() {
        // A plaintext 0x4E16 object is an injected reading: the S200 always
        // encrypts it, so it must never reach a measurement.
        val plaintext = hex(
            "7051" + "4c04" + "2a" +
                "ffeeddccbbaa" + "00" +
                "164e0901511800008a1b1169",
        )

        assertNull(MiBeaconCrypto.read(plaintext, address, bindkey))
    }

    @Test
    fun `the weight object decodes profile weight and timestamp`() {
        val payload = hex("164e0901511800008a1b1169")

        val reading = MiBeaconCrypto.decodeWeight(payload)

        requireNotNull(reading)
        assertEquals(1, reading.profile)
        assertEquals(62.25, reading.weightKg, 0.0001)
        assertEquals(1762728842L, reading.timestampSeconds)
    }

    @Test
    fun `a zero weight or a wrong object length is rejected`() {
        assertNull(MiBeaconCrypto.decodeWeight(hex("164e0901000000008a1b1169")))
        assertNull(MiBeaconCrypto.decodeWeight(hex("164e0801511800008a1b11")))
        assertNull(MiBeaconCrypto.decodeWeight(hex("174e0901511800008a1b1169")))
    }

    @Test
    fun `clientRecordId is stable and includes counter and timestamp`() {
        val id = MiBeaconCrypto.clientRecordId(counter = 7, timestampSeconds = 1762728842L)

        assertEquals("idupi-s200-7-1762728842", id)
        assertNotNull(MiBeaconCrypto.clientRecordId(1, 2L))
    }

    @Test
    fun `bindkey parsing accepts 32 hex with separators and rejects the rest`() {
        assertEquals(
            16,
            requireNotNull(
                MiBeaconCrypto.parseBindkey("65:3b:1b:10:e1:cb:35:e4:ac:5e:60:fa:45:f3:bf:29")
            ).size
        )
        assertEquals(
            16,
            requireNotNull(
                MiBeaconCrypto.parseBindkey("653b 1b10 e1cb 35e4 ac5e 60fa 45f3 bf29")
            ).size
        )
        assertNull(MiBeaconCrypto.parseBindkey("653b1b10e1cb35e4ac5e60fa45f3bf2"))
        assertNull(MiBeaconCrypto.parseBindkey("653b1b10e1cb35e4ac5e60fa45f3bf290"))
        assertNull(MiBeaconCrypto.parseBindkey("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
}
