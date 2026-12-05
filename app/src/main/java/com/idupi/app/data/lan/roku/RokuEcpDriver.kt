package com.idupi.app.data.lan.roku

import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanAddresses
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Roku ECP driver (lan-devices T3): plain HTTP on 8060, no pairing. Public
 * protocol but marked untested-live until a user proves it on a real unit.
 */
class RokuEcpDriver : LanDriver {

    override val id: String = RokuProtocol.DRIVER_ID
    override val untestedLive: Boolean = true
    override val requiresPairing: Boolean = false

    override val actions: List<LanAction> = listOf(
        LanAction.PowerOff,
        LanAction.PowerOn,
        LanAction.VolumeUp(),
        LanAction.VolumeDown(),
        LanAction.VolumeGet,
        LanAction.MuteOn,
        LanAction.MuteOff,
        LanAction.Home,
        LanAction.Back,
        LanAction.Up,
        LanAction.Down,
        LanAction.Left,
        LanAction.Right,
        LanAction.Ok,
        LanAction.Play,
        LanAction.Pause,
        LanAction.Info,
        LanAction.TvSearch,
        LanAction.Launch(""),
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    override fun matches(device: LanDevice): Boolean {
        if (device.ip.isBlank()) return false
        val services = device.services.map { it.lowercase() }
        return services.any { it == "roku:ecp" || it.contains("roku") } ||
            device.uuid?.contains("roku:ecp", ignoreCase = true) == true ||
            device.model?.contains("roku", ignoreCase = true) == true
    }

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        LanDriverResult(true, "Este dispositivo no necesita vinculación.")

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección del dispositivo no es de la red local.")
            }
            when (action) {
                is LanAction.Launch -> launch(device, action.query)
                LanAction.VolumeGet -> volumeGet(device)
                is LanAction.VolumeUp -> volumeSteps(device, up = true, action.steps)
                is LanAction.VolumeDown -> volumeSteps(device, up = false, action.steps)
                LanAction.Info -> LanDriverResult(true, "Roku «${device.name}».")
                else -> {
                    val key = RokuProtocol.keyPressPath(action)
                        ?: return@withContext fail("Ese control no existe en Roku.")
                    val ok = post(RokuProtocol.keyPressUrl(device.ip, key))
                    if (ok) {
                        LanDriverResult(true, textFor(action))
                    } else {
                        fail("El Roku no respondió. Revisa que esté encendido y en la misma Wi-Fi.")
                    }
                }
            }
        }

    private fun volumeGet(device: LanDevice): LanDriverResult {
        val volume = readVolume(device)
            ?: return fail("El Roku no respondió con el volumen.")
        return LanDriverResult(true, volumeText(volume, includeMuted = true))
    }

    private fun volumeSteps(
        device: LanDevice,
        up: Boolean,
        steps: Int,
    ): LanDriverResult {
        val key = if (up) "VolumeUp" else "VolumeDown"
        val count = steps.coerceIn(1, 50)
        repeat(count) {
            if (!post(RokuProtocol.keyPressUrl(device.ip, key))) {
                return fail("El Roku no respondió. Revisa que esté encendido y en la misma Wi-Fi.")
            }
            Thread.sleep(VOLUME_STEP_MS)
        }
        val volume = readVolume(device)
        val suffix = volume?.let { " " + volumeText(it, includeMuted = false) } ?: ""
        return LanDriverResult(
            true,
            (if (up) "Subiendo el volumen." else "Bajando el volumen.") + suffix,
        )
    }

    private fun readVolume(device: LanDevice): RokuVolume? = runCatching {
        http.newCall(Request.Builder().url(RokuProtocol.volumeUrl(device.ip)).get().build())
            .execute().use { response ->
                if (!response.isSuccessful) null
                else RokuProtocol.parseVolume(response.peekBody(MAX_BODY).string())
            }
    }.getOrNull()

    private fun volumeText(volume: RokuVolume, includeMuted: Boolean): String =
        "Volumen: ${volume.level}/${volume.max}" +
            if (includeMuted && volume.muted) " (silenciado)" else ""

    private fun launch(device: LanDevice, query: String): LanDriverResult {
        val apps = runCatching {
            http.newCall(Request.Builder().url(RokuProtocol.appsUrl(device.ip)).get().build())
                .execute().use { response ->
                    if (!response.isSuccessful) null else response.peekBody(MAX_BODY).string()
                }
        }.getOrNull()?.let(RokuProtocol::parseApps).orEmpty()
        if (apps.isEmpty()) return fail("No pude leer las apps del Roku.")
        val appId = RokuProtocol.appIdFor(query, apps)
            ?: return fail(
                "No encontré «$query» en el Roku. Prueba con: " +
                    RokuProtocol.supportedNames(apps).joinToString(", ") + "."
            )
        return if (post(RokuProtocol.launchUrl(device.ip, appId))) {
            LanDriverResult(true, "Abriendo «$query».")
        } else {
            fail("El Roku no respondió.")
        }
    }

    private fun post(url: String): Boolean = runCatching {
        http.newCall(
            Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)).build()
        ).execute().use { response -> response.isSuccessful }
    }.getOrElse {
        Log.w(TAG, "roku request failed: ${it.javaClass.simpleName}")
        false
    }

    private fun textFor(action: LanAction): String = when (action) {
        LanAction.PowerOff -> "Apagando el Roku."
        LanAction.PowerOn -> "Encendiendo el Roku."
        is LanAction.VolumeUp -> "Subiendo el volumen."
        is LanAction.VolumeDown -> "Bajando el volumen."
        LanAction.MuteOn, LanAction.MuteOff -> "Silencio alternado."
        LanAction.Home -> "Inicio."
        LanAction.Back -> "Atrás."
        else -> "Tecla enviada."
    }

    private fun fail(text: String) = LanDriverResult(false, text)

    private companion object {
        const val TAG = "IdupiLan"
        const val TIMEOUT_MS = 3_000L
        const val VOLUME_STEP_MS = 120L
        const val MAX_BODY = 64L * 1024L
    }
}
