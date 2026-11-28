package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.XiaomiCloudClient
import com.idupi.app.data.xiaomi.cloud.XiaomiCloudRegion
import com.idupi.app.data.xiaomi.cloud.XiaomiHttpResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiSession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Device discovery: own homes plus shared homes, BLE beaconkeys, and a BLE
 * device whose beaconkey call returns nothing. The fake transport answers with
 * bodies encrypted by the independent reference RC4, and the request signature
 * is verified against the documented formula.
 */
class XiaomiCloudClientTest {

    private val ssecurity = "MDEyMzQ1Njc4OWFiY2RlZg=="
    private val session = XiaomiSession(
        userId = "42",
        ssecurity = ssecurity,
        serviceToken = "service-token-value",
    )

    @Test
    fun `fetch all devices reads own and shared homes and beaconkeys`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            val path = request.url.substringAfter("api.io.mi.com/app")
            when (path) {
                "/v2/homeroom/gethome" -> ReferenceCrypto.apiResponse(
                    request,
                    """{"code":0,"result":{"homelist":[{"id":100,"name":"Casa"}]}}""",
                )
                "/v2/user/get_device_cnt" -> ReferenceCrypto.apiResponse(
                    request,
                    """{"code":0,"result":{"share":{"share_family":[{"home_id":200,"home_owner":77}]}}}""",
                )
                "/v2/home/home_device_list" -> {
                    val data = decryptedData(request)
                    if (data.contains("\"home_id\":200")) {
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"device_info":[""" +
                                """{"did":"blt.3.shared","name":"Shared sensor","model":"lumi.sensor_ht","mac":"AA:BB:CC:DD:EE:04","localip":"","token":""},""" +
                                """{"did":"wifi.shared","name":"Shared lamp","model":"yeelink.light.bslamp2","mac":"AA:BB:CC:DD:EE:05","localip":"192.168.1.60","token":"00112233445566778899aabbccddee10"}""" +
                                """]}}""",
                        )
                    } else {
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"device_info":[""" +
                                """{"did":"1234567890","name":"Purifier","model":"zhimi.airp.mb5","mac":"AA:BB:CC:DD:EE:01","localip":"192.168.1.50","token":"00112233445566778899aabbccddee01"},""" +
                                """{"did":"blt.3.own","name":"S200","model":"xiaomi.scales.ms113","mac":"AA:BB:CC:DD:EE:02","localip":"","token":""}""" +
                                """]}}""",
                        )
                    }
                }
                "/v2/device/blt_get_beaconkey" -> {
                    val data = decryptedData(request)
                    if (data.contains("blt.3.own")) {
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"beaconkey":"00112233445566778899aabbccddee02"}}""",
                        )
                    } else {
                        ReferenceCrypto.apiResponse(request, """{"code":0,"result":{}}""")
                    }
                }
                else -> throw AssertionError("unexpected path: $path")
            }
        }

        val client = XiaomiCloudClient(
            transport = transport,
            clockMillis = { 0L },
            randomBytes = { ByteArray(8) },
        )

        val result = client.fetchAllDevices(session, listOf(XiaomiCloudRegion.US))

        assertEquals(4, result.devices.size)
        assertEquals(0, result.failedRegions)
        val byDid = result.devices.associateBy { it.did }
        assertEquals("Casa", byDid.getValue("1234567890").home)
        assertEquals("Wi-Fi", byDid.getValue("1234567890").typeLabel)
        assertTrue(byDid.getValue("1234567890").hasToken)
        assertEquals("Bluetooth", byDid.getValue("blt.3.own").typeLabel)
        assertTrue(byDid.getValue("blt.3.own").hasKey)
        assertEquals("200", byDid.getValue("blt.3.shared").home)
        assertNull(byDid.getValue("blt.3.shared").beaconKey)
        assertTrue(byDid.getValue("wifi.shared").hasToken)
    }

    @Test
    fun `signed request matches the documented rc4 hash and signature`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            val path = request.url.substringAfter("api.io.mi.com/app")
            when (path) {
                "/v2/homeroom/gethome" -> ReferenceCrypto.apiResponse(
                    request,
                    """{"code":0,"result":{"homelist":[]}}""",
                )
                "/v2/user/get_device_cnt" -> ReferenceCrypto.apiResponse(
                    request,
                    """{"code":0,"result":{"share":{"share_family":[]}}}""",
                )
                else -> throw AssertionError("unexpected path: $path")
            }
        }

        val client = XiaomiCloudClient(
            transport = transport,
            clockMillis = { 0L },
            randomBytes = { ByteArray(8) },
        )
        client.fetchAllDevices(session, listOf(XiaomiCloudRegion.US))

        val request = transport.requests.first { it.url.endsWith("/v2/homeroom/gethome") }
        assertEquals(
            listOf("data", "rc4_hash__", "signature", "ssecurity", "_nonce"),
            request.query.map { it.first },
        )
        assertEquals("ENCRYPT-RC4", request.headers["MIOT-ENCRYPT-ALGORITHM"])
        assertEquals("PROTOCAL-HTTP2", request.headers["x-xiaomi-protocal-flag-cli"])
        assertTrue(request.headers.getValue("Cookie").contains("serviceToken=service-token-value"))
        assertEquals(false, request.followRedirects)

        val signedNonce = ReferenceCrypto.sha256Base64(
            request.queryValue("ssecurity")!!,
            request.queryValue("_nonce")!!,
        )
        val encryptedData = request.queryValue("data")!!
        val encryptedHash = request.queryValue("rc4_hash__")!!
        val plainData = ReferenceCrypto.decryptParam(signedNonce, encryptedData)
        val plainHash = ReferenceCrypto.decryptParam(signedNonce, encryptedHash)

        assertEquals(
            ReferenceCrypto.sha1Base64("POST&/v2/homeroom/gethome&data=$plainData&$signedNonce"),
            plainHash,
        )
        assertEquals(
            ReferenceCrypto.sha1Base64(
                "POST&/v2/homeroom/gethome&data=$encryptedData&rc4_hash__=$encryptedHash&$signedNonce",
            ),
            request.queryValue("signature"),
        )
    }

    @Test
    fun `api error code surfaces a redacted exception`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            ReferenceCrypto.apiResponse(
                request,
                """{"code":401,"message":"token expired for 0011223344556677"}""",
            )
        }

        val client = XiaomiCloudClient(transport = transport, clockMillis = { 0L }, randomBytes = { ByteArray(8) })
        val failure = runCatching { client.fetchAllDevices(session, listOf(XiaomiCloudRegion.US)) }

        assertTrue(failure.isFailure)
        val message = failure.exceptionOrNull()?.message.orEmpty()
        assertTrue(message.contains("401"))
        assertTrue(!message.contains("0011223344556677"))
    }

    @Test
    fun `region urls follow the extractor table`() {
        assertEquals("https://api.io.mi.com/app", XiaomiCloudRegion.CN.baseUrl)
        assertEquals("https://us.api.io.mi.com/app", XiaomiCloudRegion.US.baseUrl)
        assertEquals("https://i2.api.io.mi.com/app", XiaomiCloudRegion.I2.baseUrl)
        assertNotNull(XiaomiCloudRegion.fromCode("sg"))
        assertEquals(8, XiaomiCloudRegion.entries.size)
    }

    private fun decryptedData(request: RecordedRequest): String {
        val signedNonce = ReferenceCrypto.sha256Base64(
            request.queryValue("ssecurity")!!,
            request.queryValue("_nonce")!!,
        )
        return ReferenceCrypto.decryptParam(signedNonce, request.queryValue("data")!!)
    }
}
