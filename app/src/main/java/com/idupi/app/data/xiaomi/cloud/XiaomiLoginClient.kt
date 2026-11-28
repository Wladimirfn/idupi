package com.idupi.app.data.xiaomi.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64

/**
 * Login state machine for the unofficial Xiaomi account API, ported from
 * Xiaomi-cloud-tokens-extractor v1.5.1 (MIT).
 *
 * QR is the primary route: IDUPI shows the image and, as an alternative, opens
 * [QrChallenge.loginUrl] in the browser while it long-polls [QrChallenge].
 * The password route is secondary and supports captcha and email-ticket
 * challenges. Nothing here is persisted: the session lives in memory and is
 * dropped by the caller after the import.
 */
class XiaomiLoginClient(
    private val transport: XiaomiHttpTransport,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {

    private var pendingPassword: PendingPassword? = null
    private var pendingEmailContext: String? = null

    // --- QR -----------------------------------------------------------------

    suspend fun startQrLogin(): QrStartResult {
        val response = transport.get(
            url = "$ACCOUNT_BASE/longPolling/loginUrl",
            query = listOf(
                "_qrsize" to "480",
                "qs" to ENCODED_QS,
                "callback" to STS_CALLBACK,
                "_hasLogo" to "false",
                "sid" to "xiaomiio",
                "serviceParam" to "",
                "_locale" to "en_GB",
                "_dc" to clockMillis().toString(),
            ),
            headers = LOGIN_HEADERS,
        )
        if (response.code != 200) {
            return QrStartResult.Failure("Xiaomi no respondió al pedido del código QR.")
        }
        val json = parseAccountJson(response.body)
            ?: return QrStartResult.Failure(UNEXPECTED_RESPONSE)
        val longPollUrl = json.string("lp")
            ?: return QrStartResult.Failure("Xiaomi no devolvió la sesión del código QR.")
        val loginUrl = json.string("loginUrl")
            ?: return QrStartResult.Failure("Xiaomi no devolvió el enlace del código QR.")
        val qr = json.string("qr")
            ?: return QrStartResult.Failure("Xiaomi no devolvió la imagen del código QR.")
        val timeout = (json["timeout"] as? JsonPrimitive)?.longOrNull ?: QR_DEFAULT_TIMEOUT_MS
        val image = loadImage(qr)
            ?: return QrStartResult.Failure("No se pudo cargar el código QR.")
        XiaomiLog.info(TAG, "qr challenge ready")
        return QrStartResult.Ready(QrChallenge(image, loginUrl, longPollUrl, timeout))
    }

    /**
     * Polls [QrChallenge.longPollUrl] until the owner scans the image, the
     * server-provided timeout expires, or the server rejects the session.
     */
    suspend fun awaitQrLogin(challenge: QrChallenge): LoginResult {
        val deadline = clockMillis() + challenge.timeoutMillis
        while (clockMillis() < deadline) {
            val poll = try {
                transport.get(challenge.longPollUrl, headers = LOGIN_HEADERS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (poll != null && poll.code == 200) {
                val json = parseAccountJson(poll.body)
                if (json != null) {
                    val location = json.string("location")
                    if (location != null) {
                        val ssecurity = json.string("ssecurity")
                            ?: return LoginResult.Failure(QR_EXPIRED)
                        val token = followLocation(location)
                            ?: return LoginResult.Failure(SESSION_FAILED)
                        val userId = json.string("userId") ?: transport.cookie("userId") ?: ""
                        XiaomiLog.info(TAG, "qr login authorized")
                        return LoginResult.Success(XiaomiSession(userId, ssecurity, token))
                    }
                    val code = (json["code"] as? JsonPrimitive)?.intOrNull
                    if (code != null && code != 0) {
                        return LoginResult.Failure(QR_EXPIRED)
                    }
                }
            }
            sleep(QR_POLL_INTERVAL_MS)
        }
        return LoginResult.Failure(QR_EXPIRED)
    }

    // --- Password -----------------------------------------------------------

    suspend fun loginWithPassword(email: String, password: String): PasswordLoginResult {
        val sign = requestSign()
        return when (sign) {
            SignState.Failed -> PasswordLoginResult.Failure(INVALID_USER)
            is SignState.AlreadyAuthenticated -> {
                val token = followLocation(sign.location)
                    ?: return PasswordLoginResult.Failure(SESSION_FAILED)
                val userId = sign.userId ?: transport.cookie("userId") ?: ""
                PasswordLoginResult.Success(XiaomiSession(userId, sign.ssecurity, token))
            }
            is SignState.Sign -> {
                val fields = listOf(
                    "sid" to "xiaomiio",
                    "hash" to md5Upper(password),
                    "callback" to STS_CALLBACK,
                    "qs" to ENCODED_QS,
                    "user" to email,
                    "_sign" to sign.value,
                    "_json" to "true",
                )
                submitPassword(fields)
            }
        }
    }

    suspend fun submitCaptcha(code: String): PasswordLoginResult {
        val pending = pendingPassword
            ?: return PasswordLoginResult.Failure("La sesión del captcha venció. Vuelve a iniciar sesión.")
        return submitPassword(pending.fields + ("captCode" to code))
    }

    suspend fun submitEmailCode(code: String): PasswordLoginResult {
        val context = pendingEmailContext
            ?: return PasswordLoginResult.Failure("La verificación por correo venció. Vuelve a iniciar sesión.")
        val verify = transport.post(
            url = "$ACCOUNT_BASE/identity/auth/verifyEmail",
            query = listOf(
                "_flag" to "8",
                "_json" to "true",
                "sid" to "xiaomiio",
                "context" to context,
                "mask" to "0",
                "_locale" to "en_US",
            ),
            form = listOf(
                "_flag" to "8",
                "ticket" to code,
                "trust" to "false",
                "_json" to "true",
                "ick" to (transport.cookie("ick") ?: ""),
            ),
            headers = LOGIN_HEADERS,
            followRedirects = false,
        )
        if (verify.code != 200) {
            return PasswordLoginResult.Failure("El código del correo no es correcto.")
        }

        val verifyJson = parseAccountJson(verify.body)
        var finishUrl = verifyJson?.string("location") ?: header(verify, "Location")
        if (finishUrl == null) {
            finishUrl = RESULT_CHECK_URL.find(verify.body)?.value
        }
        if (finishUrl == null) {
            val fallback = transport.get(
                url = "$ACCOUNT_BASE/identity/result/check",
                query = listOf("sid" to "xiaomiio", "context" to context, "_locale" to "en_US"),
                headers = LOGIN_HEADERS,
                followRedirects = false,
            )
            finishUrl = header(fallback, "Location")
        }

        val endUrl = if (finishUrl != null && finishUrl.contains("identity/result/check")) {
            val hop = transport.get(finishUrl, headers = LOGIN_HEADERS, followRedirects = false)
            header(hop, "Location")
        } else {
            finishUrl
        } ?: return PasswordLoginResult.Failure(VERIFY_FAILED)

        var end = transport.get(endUrl, headers = LOGIN_HEADERS, followRedirects = false)
        if (end.code == 200 && end.body.contains("Xiaomi Account - Tips")) {
            end = transport.get(endUrl, headers = LOGIN_HEADERS, followRedirects = false)
        }
        val pragma = header(end, "extension-pragma")
        val ssecurity = pragma?.let { parseAccountJson(it)?.string("ssecurity") }
            ?: return PasswordLoginResult.Failure(VERIFY_FAILED)
        val stsUrl = header(end, "Location") ?: STS_REDIRECT_URL.find(end.body)?.value
            ?: return PasswordLoginResult.Failure(VERIFY_FAILED)
        val sts = transport.get(stsUrl, headers = LOGIN_HEADERS, followRedirects = true)
        if (sts.code != 200) {
            return PasswordLoginResult.Failure(SESSION_FAILED)
        }
        val token = transport.cookie("serviceToken")
            ?: return PasswordLoginResult.Failure(SESSION_FAILED)
        val userId = transport.cookie("userId") ?: ""
        pendingEmailContext = null
        XiaomiLog.info(TAG, "email login authorized")
        return PasswordLoginResult.Success(XiaomiSession(userId, ssecurity, token))
    }

    private suspend fun requestSign(): SignState {
        val response = transport.get(
            url = "$ACCOUNT_BASE/pass/serviceLogin",
            query = listOf("sid" to "xiaomiio", "_json" to "true"),
            headers = LOGIN_HEADERS,
        )
        if (response.code != 200) return SignState.Failed
        val json = parseAccountJson(response.body) ?: return SignState.Failed
        json.string("_sign")?.let { return SignState.Sign(it) }
        val ssecurity = json.string("ssecurity")
        val location = json.string("location")
        if (ssecurity != null && ssecurity.length > 4 && location != null) {
            return SignState.AlreadyAuthenticated(
                ssecurity = ssecurity,
                userId = json.string("userId"),
                location = location,
            )
        }
        return SignState.Failed
    }

    private suspend fun submitPassword(fields: List<Pair<String, String>>): PasswordLoginResult {
        val response = transport.post(
            url = "$ACCOUNT_BASE/pass/serviceLoginAuth2",
            query = fields,
            headers = LOGIN_HEADERS,
            followRedirects = false,
        )
        if (response.code != 200) {
            return PasswordLoginResult.Failure("Xiaomi no respondió al inicio de sesión (${response.code}).")
        }
        val json = parseAccountJson(response.body)
            ?: return PasswordLoginResult.Failure(UNEXPECTED_RESPONSE)
        return continuePassword(json, fields)
    }

    private suspend fun continuePassword(
        json: JsonObject,
        fields: List<Pair<String, String>>,
    ): PasswordLoginResult {
        val code = (json["code"] as? JsonPrimitive)?.intOrNull
        val captchaUrl = json.string("captchaUrl")

        if (code == WRONG_CAPTCHA) {
            val image = captchaUrl?.let { loadImage(it) } ?: pendingPassword?.captchaImage
            if (image != null) {
                pendingPassword = PendingPassword(baseFields(fields), image)
                return PasswordLoginResult.CaptchaRequired(image, wrongCode = true)
            }
            return PasswordLoginResult.Failure("El captcha no es correcto. Vuelve a intentarlo.")
        }

        if (captchaUrl != null) {
            val image = loadImage(captchaUrl)
                ?: return PasswordLoginResult.Failure("No se pudo cargar el captcha. Inténtalo de nuevo.")
            pendingPassword = PendingPassword(baseFields(fields), image)
            return PasswordLoginResult.CaptchaRequired(image)
        }

        val ssecurity = json.string("ssecurity")
        if (ssecurity != null && ssecurity.length > 4) {
            pendingPassword = null
            return finishPasswordLogin(json, ssecurity)
        }

        val notificationUrl = json.string("notificationUrl")
        if (notificationUrl != null) {
            pendingPassword = null
            return beginEmailFlow(notificationUrl)
        }

        return PasswordLoginResult.Failure(UNSUPPORTED_CHALLENGE)
    }

    private suspend fun finishPasswordLogin(
        json: JsonObject,
        ssecurity: String,
    ): PasswordLoginResult {
        val location = json.string("location")
            ?: return PasswordLoginResult.Failure("Xiaomi no devolvió el destino de la sesión.")
        val token = followLocation(location)
            ?: return PasswordLoginResult.Failure(SESSION_FAILED)
        val userId = json.string("userId") ?: transport.cookie("userId") ?: ""
        XiaomiLog.info(TAG, "password login authorized")
        return PasswordLoginResult.Success(XiaomiSession(userId, ssecurity, token))
    }

    private suspend fun beginEmailFlow(notificationUrl: String): PasswordLoginResult {
        val context = queryParameter(notificationUrl, "context")
            ?: return PasswordLoginResult.Failure(UNSUPPORTED_CHALLENGE)

        transport.get(notificationUrl, headers = LOGIN_HEADERS)
        val list = transport.get(
            url = "$ACCOUNT_BASE/identity/list",
            query = listOf("sid" to "xiaomiio", "context" to context, "_locale" to "en_US"),
            headers = LOGIN_HEADERS,
        )
        if (list.code != 200) return PasswordLoginResult.Failure(EMAIL_FAILED)

        val send = transport.post(
            url = "$ACCOUNT_BASE/identity/auth/sendEmailTicket",
            query = listOf(
                "_dc" to clockMillis().toString(),
                "sid" to "xiaomiio",
                "context" to context,
                "mask" to "0",
                "_locale" to "en_US",
            ),
            form = listOf(
                "retry" to "0",
                "icode" to "",
                "_json" to "true",
                "ick" to (transport.cookie("ick") ?: ""),
            ),
            headers = LOGIN_HEADERS,
        )
        if (send.code != 200) return PasswordLoginResult.Failure(EMAIL_FAILED)

        pendingEmailContext = context
        XiaomiLog.info(TAG, "email ticket requested")
        return PasswordLoginResult.EmailCodeRequired(context)
    }

    private suspend fun followLocation(location: String): String? {
        val response = transport.get(location, headers = LOGIN_HEADERS, followRedirects = true)
        if (response.code !in 200..299) return null
        return transport.cookie("serviceToken")
    }

    private suspend fun loadImage(url: String): ByteArray? {
        if (url.startsWith("data:")) {
            val encoded = url.substringAfter(',', "")
            return runCatching { Base64.getMimeDecoder().decode(encoded) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
        }
        val fullUrl = if (url.startsWith("/")) "$ACCOUNT_BASE$url" else url
        val response = transport.getBytes(fullUrl, LOGIN_HEADERS)
        return response.bytes.takeIf { response.code == 200 && it.isNotEmpty() }
    }

    private fun baseFields(fields: List<Pair<String, String>>): List<Pair<String, String>> =
        fields.filterNot { it.first == "captCode" }

    private fun header(response: XiaomiHttpResponse, name: String): String? =
        response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun parseAccountJson(body: String): JsonObject? = runCatching {
        Json.parseToJsonElement(body.replace(START_MARKER, "")) as JsonObject
    }.getOrNull()

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull

    private fun queryParameter(url: String, name: String): String? = runCatching {
        URI(url).rawQuery
            ?.split('&')
            ?.firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")
            ?.let { URLDecoder.decode(it, "UTF-8") }
    }.getOrNull()

    private fun md5Upper(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

    private data class PendingPassword(
        val fields: List<Pair<String, String>>,
        val captchaImage: ByteArray?,
    )

    private sealed interface SignState {
        data class Sign(val value: String) : SignState
        data class AlreadyAuthenticated(
            val ssecurity: String,
            val userId: String?,
            val location: String,
        ) : SignState
        data object Failed : SignState
    }

    private companion object {
        const val TAG = "IdupiXiaomiLogin"
        const val ACCOUNT_BASE = "https://account.xiaomi.com"
        const val STS_CALLBACK = "https://sts.api.io.mi.com/sts"
        const val ENCODED_QS = "%3Fsid%3Dxiaomiio%26_json%3Dtrue"
        const val START_MARKER = "&&&START&&&"
        const val QR_POLL_INTERVAL_MS = 2_000L
        const val QR_DEFAULT_TIMEOUT_MS = 120_000L
        const val WRONG_CAPTCHA = 87001

        const val UNEXPECTED_RESPONSE = "Xiaomi devolvió una respuesta inesperada."
        const val INVALID_USER = "No se pudo reconocer la cuenta. Revisa el correo o teléfono."
        const val SESSION_FAILED = "No se pudo obtener el token de la sesión."
        const val QR_EXPIRED = "El código QR venció. Genera uno nuevo."
        const val EMAIL_FAILED = "No se pudo enviar el código al correo. Prueba con el código QR."
        const val VERIFY_FAILED = "No se pudo completar la verificación por correo."
        const val UNSUPPORTED_CHALLENGE =
            "Xiaomi pide una verificación que IDUPI no puede completar. " +
                "Prueba con el código QR o con el extractor en la PC."

        val LOGIN_HEADERS = mapOf(
            "User-Agent" to "idupi-android APP/com.xiaomi.mihome APPV/10.5.201",
            "Content-Type" to "application/x-www-form-urlencoded",
        )
        val RESULT_CHECK_URL = Regex("""https://account\.xiaomi\.com/identity/result/check\?[^"']+""")
        val STS_REDIRECT_URL = Regex("""https://sts\.api\.io\.mi\.com/sts[^"']*""")
    }
}

sealed interface QrStartResult {
    data class Ready(val challenge: QrChallenge) : QrStartResult
    data class Failure(val message: String) : QrStartResult
}

data class QrChallenge(
    val image: ByteArray,
    val loginUrl: String,
    val longPollUrl: String,
    val timeoutMillis: Long,
)

sealed interface LoginResult {
    data class Success(val session: XiaomiSession) : LoginResult
    data class Failure(val message: String) : LoginResult
}

sealed interface PasswordLoginResult {
    data class Success(val session: XiaomiSession) : PasswordLoginResult
    data class CaptchaRequired(
        val image: ByteArray,
        val wrongCode: Boolean = false,
    ) : PasswordLoginResult
    data class EmailCodeRequired(val context: String) : PasswordLoginResult
    data class Failure(val message: String) : PasswordLoginResult
}
