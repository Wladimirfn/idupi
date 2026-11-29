package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.QrChallenge
import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import com.idupi.app.domain.model.ConnectionProfile
import com.idupi.app.domain.model.ConnectionMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Secret-bearing models are printed by logs, crash reports and debugger
 * watches through their generated `toString`. These sentinels pin that a token,
 * a BLE key, a login URL and a bearer token can never appear there, alone or
 * inside a list.
 */
class XiaomiToStringRedactionTest {

    private val token = "WIFI-TOKEN-SENTINEL-0011223344556677"
    private val beaconKey = "BEACON-SENTINEL-aabbccddeeff0011"
    private val loginUrl = "https://account.xiaomi.com/login?lp=LOGIN-SENTINEL"
    private val longPollUrl = "https://account.xiaomi.com/longPolling?lp=LONGPOLL-SENTINEL"
    private val bearer = "BEARER-SENTINEL-XYZ"

    @Test
    fun `a device candidate prints no token or beacon key`() {
        val candidate = XiaomiDeviceCandidate(
            did = "123",
            name = "Purificador",
            model = "zhimi.airp.mb5",
            mac = "AA:BB:CC:DD:EE:02",
            ip = "192.168.1.20",
            token = token,
            beaconKey = beaconKey,
            home = "Casa",
            server = "us",
        )

        val alone = candidate.toString()
        val listed = listOf(candidate).toString()

        for (secret in listOf(token, beaconKey)) {
            assertFalse("candidate alone leaked $secret", alone.contains(secret))
            assertFalse("candidate list leaked $secret", listed.contains(secret))
        }
        assertTrue(alone.contains("Purificador"))
    }

    @Test
    fun `a stored device prints no token`() {
        val device = XiaomiStoredDevice(
            did = "123",
            name = "Purificador",
            model = "zhimi.airp.mb5",
            mac = "AA:BB:CC:DD:EE:02",
            ip = "192.168.1.20",
            token = token,
            home = "Casa",
        )

        assertFalse(device.toString().contains(token))
        assertFalse(listOf(device).toString().contains(token))
    }

    @Test
    fun `a qr challenge prints neither login nor long poll urls`() {
        val challenge = QrChallenge(
            image = byteArrayOf(1, 2, 3),
            loginUrl = loginUrl,
            longPollUrl = longPollUrl,
            timeoutMillis = 120_000L,
        )

        val text = listOf(challenge).toString()

        assertFalse(text.contains(loginUrl))
        assertFalse(text.contains("LOGIN-SENTINEL"))
        assertFalse(text.contains("LONGPOLL-SENTINEL"))
    }

    @Test
    fun `a connection profile prints no bearer token`() {
        val profile = ConnectionProfile(
            name = "Casa",
            mode = ConnectionMode.LOCAL_LAN,
            host = "192.168.1.10",
            port = 8788,
            token = bearer,
            useHttps = false,
        )

        assertFalse(profile.toString().contains(bearer))
        assertFalse(listOf(profile).toString().contains(bearer))
    }
}
