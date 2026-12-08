package com.idupi.app.data.lan.homeassistant

import android.content.Context
import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanAddresses
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import com.idupi.app.data.lan.LanSecretStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Local Home Assistant bridge driver over Wi-Fi REST API.
 *
 * Authenticates via a user-supplied Long-Lived Access Token persisted in
 * [LanSecretStore] (no-backup private file, never logged). Exposes safe local
 * entity/scene/service execution and live inventory without any cloud relay.
 */
class HomeAssistantDriver(context: Context) : LanDriver {

    override val id: String = HomeAssistantProtocol.DRIVER_ID
    override val untestedLive: Boolean = true
    override val requiresPairing: Boolean = true

    override val actions: List<LanAction> = listOf(
        LanAction.Info,
        LanAction.Launch(""),
        LanAction.Input(""),
    )

    private val tokens = LanSecretStore(context, "home-assistant-tokens.json")

    private val http = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    override fun matches(device: LanDevice): Boolean = HomeAssistantProtocol.matches(device)

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección de Home Assistant no es de la red local.")
            }
            val port = HomeAssistantProtocol.portOf(device)
            if (pin.isNullOrBlank()) {
                val existing = tokens.get(device.id)
                if (existing != null && verifyToken(device.ip, port, existing)) {
                    return@withContext LanDriverResult(true, "Ya está vinculado «${device.name}».")
                }
                return@withContext LanDriverResult(
                    ok = false,
                    text = "Pega un token de acceso de larga duración de Home Assistant " +
                        "(Perfil → Seguridad → Tokens).",
                    needsPin = true,
                )
            }
            val cleanToken = HomeAssistantProtocol.sanitizeToken(pin)
                ?: return@withContext LanDriverResult(
                    ok = false,
                    text = "El token no tiene un formato válido. Cópialo completo desde Home Assistant.",
                    needsPin = true,
                )
            if (!verifyToken(device.ip, port, cleanToken)) {
                return@withContext LanDriverResult(
                    ok = false,
                    text = "Home Assistant rechazó el token o no respondió en el puerto $port.",
                    needsPin = true,
                )
            }
            tokens.put(device.id, cleanToken)
            Log.i(TAG, "paired home-assistant id=${device.id}")
            LanDriverResult(true, "Vinculado «${device.name}».")
        }

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección de Home Assistant no es de la red local.")
            }
            val token = tokens.get(device.id)
                ?: return@withContext fail("Vincula Home Assistant con un token primero.")
            val port = HomeAssistantProtocol.portOf(device)
            when (action) {
                LanAction.Info -> readInfo(device.name, device.ip, port, token)
                is LanAction.Launch -> runQuery(device.ip, port, token, action.query)
                is LanAction.Input -> runQuery(device.ip, port, token, action.name)
                else -> fail("Usa una escena, entidad o consulta de estado en Home Assistant.")
            }
        }

    private fun readInfo(
        name: String,
        ip: String,
        port: Int,
        token: String,
    ): LanDriverResult {
        val config = getAuthorized(HomeAssistantProtocol.configUrl(ip, port), token)
            ?.let(HomeAssistantProtocol::parseConfig)
        val states = getAuthorized(HomeAssistantProtocol.statesUrl(ip, port), token, MAX_STATES_BODY)
            ?.let(HomeAssistantProtocol::parseStates)
        if (config == null && states == null) {
            return fail("Home Assistant no respondió. Revisa el token y la Wi-Fi.")
        }
        return LanDriverResult(
            true,
            HomeAssistantProtocol.formatSummary(name, config, states.orEmpty()),
        )
    }

    private fun runQuery(
        ip: String,
        port: Int,
        token: String,
        query: String,
    ): LanDriverResult {
        val states = getAuthorized(HomeAssistantProtocol.statesUrl(ip, port), token, MAX_STATES_BODY)
            ?.let(HomeAssistantProtocol::parseStates)
            ?: return fail("No pude leer las entidades de Home Assistant.")
        return when (val plan = HomeAssistantProtocol.planCommand(query, states)) {
            is HaCommandPlan.ServiceCall -> callService(ip, port, token, plan)
            is HaCommandPlan.Ambiguous -> fail(
                "Hay varias coincidencias: " +
                    plan.candidates.joinToString(", ") { "${it.friendlyName} (${it.entityId})" } +
                    "."
            )
            is HaCommandPlan.Invalid -> fail(plan.reason)
            HaCommandPlan.NotFound -> {
                val examples = states
                    .filter { it.domain in HomeAssistantProtocol.CONTROLLABLE_DOMAINS }
                    .take(5)
                    .joinToString(", ") { it.friendlyName }
                val hint = if (examples.isNotEmpty()) " Prueba con: $examples." else ""
                fail("No encontré «$query» en Home Assistant.$hint")
            }
        }
    }

    private fun callService(
        ip: String,
        port: Int,
        token: String,
        plan: HaCommandPlan.ServiceCall,
    ): LanDriverResult {
        val url = HomeAssistantProtocol.serviceUrl(ip, plan.domain, plan.service, port)
            ?: return fail("Servicio inválido para Home Assistant.")
        val payload = HomeAssistantProtocol.entityServicePayload(plan.entityId)
        val ok = runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            http.newCall(request).execute().use { it.isSuccessful }
        }.getOrElse {
            Log.w(TAG, "home-assistant service failed: ${it.javaClass.simpleName}")
            false
        }
        if (!ok) {
            return fail("Home Assistant no pudo ejecutar ${plan.domain}.${plan.service}.")
        }
        val verb = when (plan.service) {
            "turn_on", "open_cover" -> "Activado"
            "turn_off", "close_cover" -> "Apagado"
            "toggle" -> "Alternado"
            else -> "Ejecutado"
        }
        return LanDriverResult(true, "$verb «${plan.displayLabel}».")
    }

    private fun verifyToken(ip: String, port: Int, token: String): Boolean {
        val body = getAuthorized(HomeAssistantProtocol.apiRootUrl(ip, port), token)
            ?: return false
        return HomeAssistantProtocol.isApiRunningResponse(body)
    }

    private fun getAuthorized(url: String, token: String, maxBytes: Long = MAX_BODY): String? =
        runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.peekBody(maxBytes).string()
            }
        }.getOrElse {
            Log.w(TAG, "home-assistant get failed: ${it.javaClass.simpleName}")
            null
        }

    private fun fail(text: String) = LanDriverResult(false, text)

    private companion object {
        const val TAG = "IdupiLan"
        const val TIMEOUT_MS = 4_000L
        const val MAX_BODY = 64L * 1024L
        const val MAX_STATES_BODY = 1024L * 1024L
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
