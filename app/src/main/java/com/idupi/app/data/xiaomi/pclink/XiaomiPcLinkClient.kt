package com.idupi.app.data.xiaomi.pclink

import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import com.idupi.app.domain.model.ConnectionProfile
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder

/**
 * Typed failures of the PC-assisted link contract (T9).
 *
 * 404 and 410 are first-class because the contract uses them to mean "no active
 * link" and "this link was already claimed/wiped", not "the PC is broken".
 */
sealed class XiaomiPcLinkException(message: String) : Exception(message) {
    class NotFound : XiaomiPcLinkException("La PC no tiene un enlace activo.")
    class Gone : XiaomiPcLinkException("Ese enlace ya se usó o venció.")
    class Rejected(val status: Int, val code: String? = null) :
        XiaomiPcLinkException("La PC respondió $status.")
    class Malformed : XiaomiPcLinkException("La PC devolvió una respuesta inesperada.")
}

/** User-facing copy for every way the PC link can fail; never includes a URL. */
object XiaomiPcLinkErrors {

    /**
     * The landed server may still be the QR-only build (no `/credentials`,
     * `/code` or `/captcha`). A 404/405 there means "this PC doesn't take the
     * account form yet", not that the link is gone, so the app can fall back to
     * the QR/browser route instead of failing the owner.
     */
    fun meansServerHasNoPasswordRoute(error: Throwable): Boolean = when (error) {
        is XiaomiPcLinkException.NotFound -> true
        is XiaomiPcLinkException.Rejected -> error.status == 404 || error.status == 405
        else -> false
    }

    fun message(error: Throwable): String = when (error) {
        is XiaomiPcLinkException.NotFound ->
            "La PC no tiene ese enlace activo. Empieza de nuevo."
        is XiaomiPcLinkException.Gone ->
            "Ese enlace ya se usó o venció. Empieza de nuevo."
        is XiaomiPcLinkException.Rejected -> when (error.status) {
            401, 403 -> "La PC rechazó la sesión. Revisa el token en Conexión."
            404 -> "La PC no tiene ese enlace activo. Empieza de nuevo."
            410 -> "Ese enlace ya se usó o venció. Empieza de nuevo."
            else -> "La PC respondió ${error.status}. ¿Sigue encendida?"
        }
        is XiaomiPcLinkException.Malformed ->
            error.message ?: "La PC devolvió una respuesta inesperada."
        else -> "No pude hablar con la PC. Revisa la conexión."
    }
}

/** One raw response from the transport; the client owns parsing and errors. */
data class XiaomiPcLinkResponse(val status: Int, val body: String)

/**
 * Minimal HTTP seam for the link client. Production uses
 * [KtorXiaomiPcLinkTransport]; tests use a fake, exactly like the Xiaomi cloud
 * tests do, so the contract is pinned without a network. [body] is already
 * JSON and may carry credentials: never log it.
 */
fun interface XiaomiPcLinkTransport {
    suspend fun call(method: String, path: String, body: String?): XiaomiPcLinkResponse
}

/**
 * The PC-assisted link contract (T9), including the owner's revision that makes
 * the password route primary:
 * `POST /api/v1/xiaomi/link {method}`, `GET .../active`, `GET .../:id`,
 * `POST .../:id/credentials`, `POST .../:id/code`, `POST .../:id/captcha`,
 * `POST .../:id/claim` and `DELETE .../:id`.
 *
 * The phone never starts the extractor flow itself: it asks the PC, supplies
 * the account credentials once for that login, and reads progress.
 * [activeLink] returns null on the contract's 404 so opening Cuentas is quiet
 * when no link exists.
 */
interface XiaomiPcLinkApi {
    suspend fun startLink(method: XiaomiPcLinkMethod = XiaomiPcLinkMethod.PASSWORD): XiaomiPcLinkStart
    suspend fun activeLink(): XiaomiPcLinkStart?
    suspend fun status(linkId: String): XiaomiPcLinkStatus
    suspend fun submitCredentials(linkId: String, username: String, password: String)
    suspend fun submitCode(linkId: String, code: String)
    suspend fun submitCaptcha(linkId: String, code: String)
    suspend fun claim(linkId: String): XiaomiPcLinkClaim
    suspend fun cancel(linkId: String): Boolean
}

class XiaomiPcLinkClient(
    private val transport: XiaomiPcLinkTransport,
) : XiaomiPcLinkApi {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun startLink(method: XiaomiPcLinkMethod): XiaomiPcLinkStart {
        val response = transport.call("POST", LINK_PATH, methodBody(method))
        requireSuccess(response)
        log("pc_link start method=${method.wire} status=${response.status}")
        return parseStart(response.body)
    }

    override suspend fun activeLink(): XiaomiPcLinkStart? {
        val response = transport.call("GET", "$LINK_PATH/active", null)
        if (response.status == 404) {
            log("pc_link active found=no")
            return null
        }
        requireSuccess(response)
        log("pc_link active found=yes")
        return parseStart(response.body)
    }

    override suspend fun status(linkId: String): XiaomiPcLinkStatus {
        val response = transport.call("GET", linkPath(linkId), null)
        requireSuccess(response)
        val status = decode<XiaomiPcLinkStatus>(response.body)
        log(
            "pc_link status state=${XiaomiPcLinkPhase.logName(status.state)} " +
                "regions=${status.regionsDone}/${status.regionsTotal} " +
                "devices=${status.deviceCount}",
        )
        return status
    }

    override suspend fun submitCredentials(linkId: String, username: String, password: String) {
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
        }.toString()
        submit(linkId, "credentials", body, "credentials")
    }

    override suspend fun submitCode(linkId: String, code: String) {
        submit(linkId, "code", codeBody(code), "code")
    }

    override suspend fun submitCaptcha(linkId: String, code: String) {
        submit(linkId, "captcha", codeBody(code), "captcha")
    }

    override suspend fun claim(linkId: String): XiaomiPcLinkClaim {
        val response = transport.call("POST", "${linkPath(linkId)}/claim", null)
        requireSuccess(response)
        val claim = decode<XiaomiPcLinkClaim>(response.body)
            .let { parsed -> parsed.copy(devices = parsed.devices.filter { it.did.isNotBlank() }) }
        log("pc_link claim devices=${claim.devices.size}")
        return claim
    }

    override suspend fun cancel(linkId: String): Boolean {
        val response = transport.call("DELETE", linkPath(linkId), null)
        log("pc_link cancel status=${response.status}")
        // A link that is already gone needs no cancellation.
        return response.status in 200..299 || response.status == 404 || response.status == 410
    }

    // --- Requests and parsing ----------------------------------------------

    /** One secret-bearing POST; the body never reaches a log. */
    private suspend fun submit(linkId: String, action: String, body: String, label: String) {
        val response = transport.call("POST", "${linkPath(linkId)}/$action", body)
        requireSuccess(response)
        log("pc_link $label submitted status=${response.status}")
    }

    private fun methodBody(method: XiaomiPcLinkMethod): String =
        buildJsonObject { put("method", method.wire) }.toString()

    private fun codeBody(code: String): String =
        buildJsonObject { put("code", code) }.toString()

    private fun parseStart(body: String): XiaomiPcLinkStart {
        val link = decode<XiaomiPcLinkStart>(body)
        if (link.linkId.isBlank() || link.loginUrl.isBlank()) throw XiaomiPcLinkException.Malformed()
        return link
    }

    private inline fun <reified T> decode(body: String): T = try {
        json.decodeFromString<T>(body)
    } catch (e: Exception) {
        throw XiaomiPcLinkException.Malformed()
    }

    private fun requireSuccess(response: XiaomiPcLinkResponse) {
        if (response.status in 200..299) return
        when (response.status) {
            404 -> throw XiaomiPcLinkException.NotFound()
            410 -> throw XiaomiPcLinkException.Gone()
            else -> throw XiaomiPcLinkException.Rejected(
                status = response.status,
                code = errorCode(response.body),
            )
        }
    }

    /** The server may add a short `code`; the body itself is never logged. */
    private fun errorCode(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["code"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private fun linkPath(linkId: String): String =
        "$LINK_PATH/${URLEncoder.encode(linkId, "UTF-8").replace("+", "%20")}"

    private fun log(message: String) {
        XiaomiLog.info(TAG, message)
    }

    private companion object {
        const val TAG = "IdupiXiaomi"
        const val LINK_PATH = "/api/v1/xiaomi/link"
    }
}

/**
 * Ktor transport with the same bearer-auth story as [com.idupi.app.data.remote.RealIduPiClient]:
 * one Authorization header, the saved connection profile and short timeouts
 * (a link poll must not hang the sheet).
 */
class KtorXiaomiPcLinkTransport(
    profile: ConnectionProfile,
    private val client: HttpClient = defaultClient(),
) : XiaomiPcLinkTransport {

    private val baseUrl = buildString {
        append(if (profile.useHttps) "https" else "http")
        append("://")
        append(profile.host.trim())
        append(":")
        append(if (profile.port <= 0) DEFAULT_PORT else profile.port)
    }
    private val token = profile.token

    override suspend fun call(method: String, path: String, body: String?): XiaomiPcLinkResponse {
        val response = client.request("$baseUrl$path") {
            this.method = HttpMethod.parse(method)
            header("Authorization", "Bearer $token")
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        return XiaomiPcLinkResponse(response.status.value, response.bodyAsText())
    }

    companion object {
        private const val DEFAULT_PORT = 8788

        fun defaultClient(): HttpClient = HttpClient(CIO) {
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 30_000
            }
        }
    }
}
