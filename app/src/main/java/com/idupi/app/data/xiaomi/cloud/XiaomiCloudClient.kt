package com.idupi.app.data.xiaomi.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.security.SecureRandom

/**
 * Signed RC4 client for the MIoT cloud endpoints used by the extractor:
 * gethome, get_device_cnt (shared homes), home_device_list and
 * blt_get_beaconkey.
 *
 * A call never logs parameters or results. Region failures are counted so the
 * caller can tell "the account has no devices" from "Xiaomi did not answer".
 */
class XiaomiCloudClient(
    private val transport: XiaomiHttpTransport,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
) {

    suspend fun fetchAllDevices(
        session: XiaomiSession,
        regions: List<XiaomiCloudRegion> = XiaomiCloudRegion.entries,
        onProgress: (XiaomiScanProgress) -> Unit = {},
    ): XiaomiScanResult {
        val found = mutableListOf<XiaomiDeviceCandidate>()
        var failedRegions = 0
        var lastFailure: XiaomiCloudException? = null

        regions.forEachIndexed { index, region ->
            try {
                val ownHomes = ownHomes(region, session)
                val sharedHomes = try {
                    sharedHomes(region, session)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                val homes = (ownHomes + sharedHomes).distinctBy { it.owner to it.id }
                for (home in homes) {
                    val devices = try {
                        homeDevices(region, session, home)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        continue
                    }
                    for (device in devices) {
                        val beaconKey = if (device.did.startsWith("blt.")) {
                            beaconKeyOrNull(region, session, device.did)
                        } else {
                            null
                        }
                        found += device.copy(beaconKey = beaconKey)
                    }
                }
                XiaomiLog.info(TAG, "region=${region.code} homes=${homes.size} devices=${found.size}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedRegions += 1
                lastFailure = e as? XiaomiCloudException
                    ?: XiaomiCloudException("No se pudo consultar la región ${region.code}.")
                XiaomiLog.info(TAG, "region=${region.code} failed=${e.javaClass.simpleName}")
            }
            onProgress(XiaomiScanProgress(region, index, regions.size, found.size))
        }

        if (found.isEmpty() && failedRegions == regions.size) {
            throw lastFailure ?: XiaomiCloudException("No se pudo consultar Xiaomi.")
        }
        return XiaomiScanResult(found.distinctBy { it.did }, failedRegions)
    }

    private suspend fun ownHomes(
        region: XiaomiCloudRegion,
        session: XiaomiSession,
    ): List<XiaomiHome> {
        val result = call(
            region = region,
            path = "/v2/homeroom/gethome",
            dataJson = """{"fg":true,"fetch_share":true,"fetch_share_dev":true,"limit":300,"app_ver":7}""",
            session = session,
        )
        return result.array("homelist").mapNotNull { element ->
            val home = element.jsonObject
            val id = home.string("id") ?: return@mapNotNull null
            XiaomiHome(id = id, owner = session.userId, name = home.string("name"))
        }
    }

    private suspend fun sharedHomes(
        region: XiaomiCloudRegion,
        session: XiaomiSession,
    ): List<XiaomiHome> {
        val result = call(
            region = region,
            path = "/v2/user/get_device_cnt",
            dataJson = """{"fetch_own":true,"fetch_share":true}""",
            session = session,
        )
        val family = (result["share"] as? JsonObject)?.get("share_family") as? JsonArray
            ?: return emptyList()
        return family.mapNotNull { element ->
            val home = element.jsonObject
            val id = home.string("home_id") ?: return@mapNotNull null
            val owner = home.string("home_owner") ?: return@mapNotNull null
            XiaomiHome(id = id, owner = owner, name = home.string("home_name"))
        }
    }

    private suspend fun homeDevices(
        region: XiaomiCloudRegion,
        session: XiaomiSession,
        home: XiaomiHome,
    ): List<XiaomiDeviceCandidate> {
        val data = buildJsonObject {
            val owner = home.owner.toLongOrNull()
            if (owner != null) put("home_owner", owner) else put("home_owner", home.owner)
            val id = home.id.toLongOrNull()
            if (id != null) put("home_id", id) else put("home_id", home.id)
            put("limit", 200)
            put("get_split_device", true)
            put("support_smart_home", true)
        }
        val result = call(
            region = region,
            path = "/v2/home/home_device_list",
            dataJson = data.toString(),
            session = session,
        )
        return result.array("device_info").mapNotNull { element ->
            val device = element.jsonObject
            val did = device.string("did") ?: return@mapNotNull null
            XiaomiDeviceCandidate.fromCloud(
                did = did,
                name = device.string("name").orEmpty(),
                model = device.string("model").orEmpty(),
                mac = device.string("mac").orEmpty(),
                ip = device.string("localip").orEmpty(),
                token = device.string("token").orEmpty(),
                beaconKey = null,
                home = home,
                region = region,
            )
        }
    }

    private suspend fun beaconKeyOrNull(
        region: XiaomiCloudRegion,
        session: XiaomiSession,
        did: String,
    ): String? = try {
        val result = call(
            region = region,
            path = "/v2/device/blt_get_beaconkey",
            dataJson = buildJsonObject {
                put("did", did)
                put("pdid", 1)
            }.toString(),
            session = session,
        )
        result.string("beaconkey")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun call(
        region: XiaomiCloudRegion,
        path: String,
        dataJson: String?,
        session: XiaomiSession,
    ): JsonObject {
        val nonce = XiaomiCloudCrypto.nonce(clockMillis(), randomBytes(8))
        val signedNonce = XiaomiCloudCrypto.signedNonce(session.ssecurity, nonce)

        val plainParams = mutableListOf<Pair<String, String>>()
        if (dataJson != null) plainParams += "data" to dataJson
        val rc4Hash = XiaomiCloudCrypto.signature("POST", path, plainParams, signedNonce)
        plainParams += "rc4_hash__" to rc4Hash

        val encryptedParams = plainParams.map { (name, value) ->
            name to XiaomiCloudCrypto.encryptParam(signedNonce, value)
        }
        val signature = XiaomiCloudCrypto.signature("POST", path, encryptedParams, signedNonce)
        val query = encryptedParams +
            ("signature" to signature) +
            ("ssecurity" to session.ssecurity) +
            ("_nonce" to nonce)

        val response = transport.post(
            url = region.baseUrl + path,
            query = query,
            headers = mapOf(
                "Accept-Encoding" to "identity",
                "User-Agent" to USER_AGENT,
                "Content-Type" to "application/x-www-form-urlencoded",
                "x-xiaomi-protocal-flag-cli" to "PROTOCAL-HTTP2",
                "MIOT-ENCRYPT-ALGORITHM" to "ENCRYPT-RC4",
                "Cookie" to cookieHeader(session),
            ),
            followRedirects = false,
        )
        if (response.code != 200) {
            throw XiaomiCloudException("Xiaomi respondió ${response.code}.")
        }

        val body = try {
            XiaomiCloudCrypto.decryptParam(signedNonce, response.body)
        } catch (e: Exception) {
            throw XiaomiCloudException("La respuesta de Xiaomi no se pudo descifrar.")
        }
        val json = try {
            Json.parseToJsonElement(body) as JsonObject
        } catch (e: Exception) {
            throw XiaomiCloudException("La respuesta de Xiaomi no es válida.")
        }
        val code = (json["code"] as? JsonPrimitive)?.intOrNull ?: 0
        if (code != 0) {
            throw XiaomiCloudException("Xiaomi rechazó la petición ($code).")
        }
        return json["result"] as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun cookieHeader(session: XiaomiSession): String = listOf(
        "userId=${session.userId}",
        "yetAnotherServiceToken=${session.serviceToken}",
        "serviceToken=${session.serviceToken}",
        "locale=en_GB",
        "timezone=GMT+02:00",
        "is_daylight=1",
        "dst_offset=3600000",
        "channel=MI_APP_STORE",
    ).joinToString("; ")

    private fun JsonObject.array(name: String): JsonArray =
        this[name] as? JsonArray ?: JsonArray(emptyList())

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val TAG = "IdupiXiaomiCloud"
        const val USER_AGENT = "idupi-android APP/com.xiaomi.mihome APPV/10.5.201"
    }
}

private val secureRandom by lazy { SecureRandom() }

private fun secureRandomBytes(size: Int): ByteArray =
    ByteArray(size).also { secureRandom.nextBytes(it) }
