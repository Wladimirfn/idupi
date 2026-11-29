package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.PasswordLoginResult
import com.idupi.app.data.xiaomi.cloud.XiaomiCloudClient
import com.idupi.app.data.xiaomi.cloud.XiaomiCloudRegion
import com.idupi.app.data.xiaomi.cloud.XiaomiHttpResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import com.idupi.app.data.xiaomi.cloud.XiaomiLoginClient
import com.idupi.app.data.xiaomi.cloud.XiaomiSession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The flows log counts and regions only. This test captures every line the
 * production code emits while it handles synthetic credentials, tokens and
 * keys, and fails if any secret reaches the log sink.
 */
class XiaomiNoSecretsInLogsTest {

    private val ssecurity = "U0VDUkVULVNFQ1JFVA=="
    private val serviceToken = "SERVICE-TOKEN-MUST-NOT-LOG"
    private val deviceToken = "00112233445566778899aabbccddeeff"
    private val beaconKey = "aabbccddeeff00112233445566778899"
    private val password = "PASSWORD-MUST-NOT-LOG"

    @Test
    fun `login and scan never log credentials tokens or keys`() = runTest {
        val lines = mutableListOf<String>()
        val previous = XiaomiLog.sink
        XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            val transport = FakeXiaomiTransport()
            transport.handler = { request ->
                when {
                    request.url == "https://account.xiaomi.com/pass/serviceLogin" ->
                        XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN"}""", emptyMap())
                    request.url == "https://account.xiaomi.com/pass/serviceLoginAuth2" ->
                        XiaomiHttpResponse(
                            200,
                            """&&&START&&&{"ssecurity":"$ssecurity","userId":7,""" +
                                """"location":"https://sts.api.io.mi.com/sts/token"}""",
                        emptyMap(),
                        )
                    request.url == "https://sts.api.io.mi.com/sts/token" -> {
                        transport.cookies["serviceToken"] = serviceToken
                        XiaomiHttpResponse(200, "", emptyMap())
                    }
                    request.url.contains("api.io.mi.com/app/v2/homeroom/gethome") ->
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"homelist":[{"id":1,"name":"Casa"}]}}""",
                        )
                    request.url.contains("api.io.mi.com/app/v2/user/get_device_cnt") ->
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"share":{"share_family":[]}}}""",
                        )
                    request.url.contains("api.io.mi.com/app/v2/home/home_device_list") ->
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"device_info":[""" +
                                """{"did":"blt.3.1","name":"Scale","model":"xiaomi.scales.ms113","mac":"AA:BB:CC:DD:EE:01","localip":"","token":""},""" +
                                """{"did":"123","name":"Purifier","model":"zhimi.airp.mb5","mac":"AA:BB:CC:DD:EE:02","localip":"192.168.1.20","token":"$deviceToken"}""" +
                                """]}}""",
                        )
                    request.url.contains("api.io.mi.com/app/v2/device/blt_get_beaconkey") ->
                        ReferenceCrypto.apiResponse(
                            request,
                            """{"code":0,"result":{"beaconkey":"$beaconKey"}}""",
                        )
                    else -> throw AssertionError("unexpected ${request.method} ${request.url}")
                }
            }
            transport.bytesHandler = { com.idupi.app.data.xiaomi.cloud.XiaomiBinaryResponse(200, byteArrayOf(1)) }

            val login = XiaomiLoginClient(transport, clockMillis = { 0L }, sleep = {})
            val result = login.loginWithPassword("owner@example.com", password)
            assertTrue(result is PasswordLoginResult.Success)
            val session = (result as PasswordLoginResult.Success).session

            XiaomiCloudClient(transport, clockMillis = { 0L }, randomBytes = { ByteArray(8) })
                .fetchAllDevices(session, listOf(XiaomiCloudRegion.US))
        } finally {
            XiaomiLog.sink = previous
        }

        assertTrue("the flows should log progress", lines.isNotEmpty())
        val secrets = listOf(
            password,
            ssecurity,
            serviceToken,
            deviceToken,
            beaconKey,
            "AA:BB:CC:DD:EE:01",
            "AA:BB:CC:DD:EE:02",
            "owner@example.com",
        )
        for (secret in secrets) {
            assertFalse(
                "secret leaked into logs: $secret",
                lines.any { it.contains(secret, ignoreCase = true) },
            )
        }
    }

    @Test
    fun `scan logs regions and counts without device values`() = runTest {
        val lines = mutableListOf<String>()
        val previous = XiaomiLog.sink
        XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            val transport = FakeXiaomiTransport()
            val session = XiaomiSession("7", ssecurity, serviceToken)
            transport.handler = { request ->
                val path = request.url.substringAfter("api.io.mi.com/app")
                when (path) {
                    "/v2/homeroom/gethome" -> ReferenceCrypto.apiResponse(
                        request,
                        """{"code":0,"result":{"homelist":[{"id":1,"name":"Casa"}]}}""",
                    )
                    "/v2/user/get_device_cnt" -> ReferenceCrypto.apiResponse(
                        request,
                        """{"code":0,"result":{"share":{"share_family":[]}}}""",
                    )
                    "/v2/home/home_device_list" -> ReferenceCrypto.apiResponse(
                        request,
                        """{"code":0,"result":{"device_info":[]}}""",
                    )
                    else -> throw AssertionError("unexpected path: $path")
                }
            }

            val client = XiaomiCloudClient(transport, clockMillis = { 0L }, randomBytes = { ByteArray(8) })
            client.fetchAllDevices(session, listOf(XiaomiCloudRegion.US, XiaomiCloudRegion.DE))
        } finally {
            XiaomiLog.sink = previous
        }

        assertTrue(lines.any { it.contains("region=us") })
        assertTrue(lines.any { it.contains("region=de") })
    }
}
