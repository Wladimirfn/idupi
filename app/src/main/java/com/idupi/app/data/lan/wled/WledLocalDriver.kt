package com.idupi.app.data.lan.wled

import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanAddresses
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Local-only WLED driver over Wi-Fi JSON API. Supports power, percentage
 * brightness, live status queries, and preset activation (`1..250`).
 */
class WledLocalDriver : LanDriver {

    override val id: String = WledProtocol.DRIVER_ID
    override val untestedLive: Boolean = true
    override val requiresPairing: Boolean = false

    override val actions: List<LanAction> = listOf(
        LanAction.PowerOn,
        LanAction.PowerOff,
        LanAction.VolumeSet(50),
        LanAction.VolumeUp(),
        LanAction.VolumeDown(),
        LanAction.VolumeGet,
        LanAction.Info,
        LanAction.Launch(""),
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    override fun matches(device: LanDevice): Boolean = WledProtocol.matches(device)

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        LanDriverResult(true, "Este dispositivo WLED no necesita vinculación.")

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección del dispositivo no es de la red local.")
            }
            val port = WledProtocol.portOf(device)
            when (action) {
                LanAction.PowerOn -> postState(
                    device.ip,
                    port,
                    WledProtocol.powerPayload(on = true),
                    "Luz encendida.",
                )
                LanAction.PowerOff -> postState(
                    device.ip,
                    port,
                    WledProtocol.powerPayload(on = false),
                    "Luz apagada.",
                )
                is LanAction.VolumeSet -> {
                    val percent = action.value.coerceIn(0, 100)
                    postState(
                        device.ip,
                        port,
                        WledProtocol.brightnessPayload(percent),
                        if (percent > 0) "Brillo en $percent%." else "Luz apagada.",
                    )
                }
                is LanAction.VolumeUp -> stepBrightness(
                    device.ip,
                    port,
                    delta = action.steps.coerceIn(1, 10) * BRIGHTNESS_STEP,
                )
                is LanAction.VolumeDown -> stepBrightness(
                    device.ip,
                    port,
                    delta = -action.steps.coerceIn(1, 10) * BRIGHTNESS_STEP,
                )
                LanAction.VolumeGet -> {
                    val state = readState(device.ip, port)
                        ?: return@withContext fail("WLED no respondió con su brillo.")
                    val status = if (state.on) {
                        "Brillo: ${state.brightnessPercent}% (encendida)"
                    } else {
                        "Apagada (brillo guardado: ${state.brightnessPercent}%)"
                    }
                    LanDriverResult(true, status)
                }
                is LanAction.Launch -> {
                    val presetId = WledProtocol.parsePresetId(action.query)
                        ?: return@withContext fail(
                            "Indica un número de preset entre 1 y 250 (por ejemplo, «preset 2»)."
                        )
                    postState(
                        device.ip,
                        port,
                        WledProtocol.presetPayload(presetId),
                        "Preset $presetId activado.",
                    )
                }
                LanAction.Info -> {
                    val info = getOk(WledProtocol.infoUrl(device.ip, port))
                        ?.let(WledProtocol::parseInfo)
                    val state = readState(device.ip, port)
                    if (info == null && state == null) {
                        fail("WLED no respondió. Revisa que esté en la misma Wi-Fi.")
                    } else {
                        LanDriverResult(true, WledProtocol.formatInfo(device.name, info, state))
                    }
                }
                else -> fail("Ese control no existe en WLED.")
            }
        }

    private fun stepBrightness(ip: String, port: Int, delta: Int): LanDriverResult {
        val current = readState(ip, port)
            ?: return fail("No pude leer el brillo actual de WLED.")
        val base = if (current.on) current.brightnessPercent else 0
        val target = (base + delta).coerceIn(0, 100)
        return postState(
            ip,
            port,
            WledProtocol.brightnessPayload(target),
            if (target > 0) "Brillo en $target%." else "Luz apagada.",
        )
    }

    private fun readState(ip: String, port: Int): WledState? =
        getOk(WledProtocol.stateUrl(ip, port))?.let(WledProtocol::parseState)

    private fun postState(ip: String, port: Int, payload: String, okText: String): LanDriverResult {
        val ok = runCatching {
            val request = Request.Builder()
                .url(WledProtocol.stateUrl(ip, port))
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            http.newCall(request).execute().use { it.isSuccessful }
        }.getOrElse {
            Log.w(TAG, "wled post failed: ${it.javaClass.simpleName}")
            false
        }
        return if (ok) {
            LanDriverResult(true, okText)
        } else {
            fail("WLED no respondió. Revisa que esté encendido y en la misma Wi-Fi.")
        }
    }

    private fun getOk(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) null else response.peekBody(MAX_BODY).string()
        }
    }.getOrElse {
        Log.w(TAG, "wled get failed: ${it.javaClass.simpleName}")
        null
    }

    private fun fail(text: String) = LanDriverResult(false, text)

    private companion object {
        const val TAG = "IdupiLan"
        const val TIMEOUT_MS = 3_000L
        const val MAX_BODY = 64L * 1024L
        const val BRIGHTNESS_STEP = 10
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
