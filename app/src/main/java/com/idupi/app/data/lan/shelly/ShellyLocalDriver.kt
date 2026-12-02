package com.idupi.app.data.lan.shelly

import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanAddresses
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Local-only Shelly smart relay/plug/dimmer driver over Wi-Fi HTTP.
 *
 * No pairing or cloud account is required; tries Gen2/Gen3 RPC first and falls
 * back automatically to Gen1 REST when talking to older Shelly devices.
 */
class ShellyLocalDriver : LanDriver {

    override val id: String = ShellyProtocol.DRIVER_ID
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
    )

    private val http = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    override fun matches(device: LanDevice): Boolean = ShellyProtocol.matches(device)

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        LanDriverResult(true, "Este dispositivo Shelly no necesita vinculación.")

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección del dispositivo no es de la red local.")
            }
            val port = ShellyProtocol.portOf(device)
            val gen1First = ShellyProtocol.isGen1Hint(device)
            when (action) {
                LanAction.PowerOn -> setPower(device.ip, port, on = true, gen1First = gen1First)
                LanAction.PowerOff -> setPower(device.ip, port, on = false, gen1First = gen1First)
                is LanAction.VolumeSet -> setBrightness(
                    device.ip,
                    port,
                    percent = action.value.coerceIn(0, 100),
                    gen1First = gen1First,
                )
                is LanAction.VolumeUp -> stepBrightness(
                    device.ip,
                    port,
                    delta = action.steps.coerceIn(1, 10) * BRIGHTNESS_STEP,
                    gen1First = gen1First,
                )
                is LanAction.VolumeDown -> stepBrightness(
                    device.ip,
                    port,
                    delta = -action.steps.coerceIn(1, 10) * BRIGHTNESS_STEP,
                    gen1First = gen1First,
                )
                LanAction.VolumeGet -> readLevel(device.ip, port, gen1First)
                LanAction.Info -> readInfo(device.name, device.ip, port, gen1First)
                else -> fail("Ese control no existe en Shelly.")
            }
        }

    private fun setPower(ip: String, port: Int, on: Boolean, gen1First: Boolean): LanDriverResult {
        val urls = if (gen1First) {
            listOf(
                ShellyProtocol.gen1RelayUrl(ip, on, port),
                ShellyProtocol.gen1LightUrl(ip, on, port = port),
                ShellyProtocol.gen2SwitchSetUrl(ip, on, port),
                ShellyProtocol.gen2LightSetUrl(ip, on, port = port),
            )
        } else {
            listOf(
                ShellyProtocol.gen2SwitchSetUrl(ip, on, port),
                ShellyProtocol.gen2LightSetUrl(ip, on, port = port),
                ShellyProtocol.gen1RelayUrl(ip, on, port),
                ShellyProtocol.gen1LightUrl(ip, on, port = port),
            )
        }
        val ok = urls.any { getOk(it) != null }
        return if (ok) {
            LanDriverResult(true, if (on) "Encendido." else "Apagado.")
        } else {
            fail("El Shelly no respondió. Revisa que esté conectado a la misma Wi-Fi.")
        }
    }

    private fun setBrightness(
        ip: String,
        port: Int,
        percent: Int,
        gen1First: Boolean,
    ): LanDriverResult {
        val on = percent > 0
        val urls = if (gen1First) {
            listOf(
                ShellyProtocol.gen1LightUrl(ip, on, brightness = percent, port = port),
                ShellyProtocol.gen2LightSetUrl(ip, on, brightness = percent, port = port),
            )
        } else {
            listOf(
                ShellyProtocol.gen2LightSetUrl(ip, on, brightness = percent, port = port),
                ShellyProtocol.gen1LightUrl(ip, on, brightness = percent, port = port),
            )
        }
        val ok = urls.any { getOk(it) != null }
        return if (ok) {
            LanDriverResult(
                true,
                if (on) "Brillo en $percent%." else "Apagado.",
            )
        } else {
            fail("Este Shelly no admite control de brillo o no respondió.")
        }
    }

    private fun stepBrightness(
        ip: String,
        port: Int,
        delta: Int,
        gen1First: Boolean,
    ): LanDriverResult {
        val status = readStatus(ip, port, gen1First)
            ?: return fail("No pude leer el estado actual del Shelly.")
        val current = status.brightness ?: if (status.on == true) 100 else 0
        val target = (current + delta).coerceIn(0, 100)
        return setBrightness(ip, port, target, gen1First)
    }

    private fun readLevel(ip: String, port: Int, gen1First: Boolean): LanDriverResult {
        val status = readStatus(ip, port, gen1First)
            ?: return fail("El Shelly no respondió con su estado.")
        val text = when {
            status.brightness != null ->
                "Brillo: ${status.brightness}% (${if (status.on == true) "encendido" else "apagado"})"
            status.on != null -> if (status.on) "Encendido" else "Apagado"
            else -> "Conectado"
        }
        return LanDriverResult(true, text)
    }

    private fun readInfo(name: String, ip: String, port: Int, gen1First: Boolean): LanDriverResult {
        val status = readStatus(ip, port, gen1First)
            ?: return fail("El Shelly no respondió. Revisa que esté en la misma Wi-Fi.")
        return LanDriverResult(true, ShellyProtocol.formatInfo(name, status))
    }

    private fun readStatus(ip: String, port: Int, gen1First: Boolean): ShellyStatus? {
        fun tryGen2(): ShellyStatus? {
            val statusBody = getOk(ShellyProtocol.gen2StatusUrl(ip, port)) ?: return null
            val infoBody = getOk(ShellyProtocol.gen2DeviceInfoUrl(ip, port))
            return ShellyProtocol.parseGen2Status(statusBody, infoBody)
        }

        fun tryGen1(): ShellyStatus? {
            val statusBody = getOk(ShellyProtocol.gen1StatusUrl(ip, port)) ?: return null
            return ShellyProtocol.parseGen1Status(statusBody)
        }

        return if (gen1First) {
            tryGen1() ?: tryGen2()
        } else {
            tryGen2() ?: tryGen1()
        }
    }

    private fun getOk(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) null else response.peekBody(MAX_BODY).string()
        }
    }.getOrElse {
        Log.w(TAG, "shelly request failed: ${it.javaClass.simpleName}")
        null
    }

    private fun fail(text: String) = LanDriverResult(false, text)

    private companion object {
        const val TAG = "IdupiLan"
        const val TIMEOUT_MS = 3_000L
        const val MAX_BODY = 64L * 1024L
        const val BRIGHTNESS_STEP = 10
    }
}
