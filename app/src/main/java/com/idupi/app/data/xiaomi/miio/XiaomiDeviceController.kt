package com.idupi.app.data.xiaomi.miio

import com.idupi.app.data.xiaomi.home.XiaomiLanDevices
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonElement

/** Latest read of one device: local reachability, model and property values. */
data class XiaomiState(
    val device: XiaomiStoredDevice,
    val model: MiotDevice? = null,
    val local: Boolean = false,
    val cloudOnly: Boolean = false,
    val values: Map<String, JsonElement> = emptyMap(),
    val message: String? = null,
)

/** Outcome of one write/action, with the state read back from the device. */
data class XiaomiWrite(
    val ok: Boolean,
    val text: String,
    val state: XiaomiState? = null,
)

/**
 * One device, end to end: spec (cached), hello, read, write and read back.
 * Shared by Hogar and the `devices` command so both use the same rules and
 * the same Spanish copy.
 *
 * Writes always re-read the device: a control the owner just touched must show
 * what the device actually accepted, not what was sent.
 */
class XiaomiDeviceController(
    private val specs: MiotSpecRepository,
    private val clientFactory: (XiaomiStoredDevice) -> MiioControl = { MiioClient(it) },
) {

    private val clients = ConcurrentHashMap<String, MiioControl>()

    suspend fun snapshot(device: XiaomiStoredDevice, forceSpec: Boolean = false): XiaomiState {
        val doc = specs.instance(device.model, forceSpec)
            ?: return XiaomiState(
                device = device,
                cloudOnly = XiaomiLanDevices.isCloudOnly(device),
                message = "No pude leer la descripción de «${device.name}».",
            )
        var model = MiotMapper.map(doc)
        val client = client(device)
        when (val hello = client.hello()) {
            is MiioResult.Ok -> Unit
            is MiioResult.Unreachable -> return XiaomiState(
                device = device,
                model = model,
                local = false,
                cloudOnly = true,
                message = CLOUD_ONLY,
            )
            is MiioResult.TokenRejected -> return XiaomiState(
                device = device,
                model = model,
                message = TOKEN_REJECTED,
            )
            is MiioResult.MethodNotFound -> return XiaomiState(
                device = device,
                model = model,
                local = true,
                message = NO_MIOT,
            )
            is MiioResult.DeviceError -> return XiaomiState(
                device = device,
                model = model,
                local = true,
                message = "El equipo respondió con un error (${hello.code}).",
            )
            is MiioResult.ProtocolError -> return XiaomiState(
                device = device,
                model = model,
                message = "Respuesta inesperada del equipo.",
            )
        }

        val first = read(client, model)
        if (first is MiioResult.Ok) {
            return XiaomiState(device = device, model = model, local = true, values = first.value)
        }
        if (first is MiioResult.MethodNotFound) {
            return XiaomiState(device = device, model = model, local = true, message = NO_MIOT)
        }
        if (first is MiioResult.TokenRejected) {
            return XiaomiState(device = device, model = model, message = TOKEN_REJECTED)
        }
        // A stale spec (a siid/piid the document does not know) gets one refetch.
        if (!forceSpec) {
            val refreshed = specs.instance(device.model, force = true)
            if (refreshed != null) {
                model = MiotMapper.map(refreshed)
                val retry = read(client, model)
                if (retry is MiioResult.Ok) {
                    return XiaomiState(device = device, model = model, local = true, values = retry.value)
                }
            }
        }
        return XiaomiState(
            device = device,
            model = model,
            local = true,
            message = "No pude leer los valores de «${device.name}».",
        )
    }

    /** Sets one property and reads the device back. */
    suspend fun write(
        device: XiaomiStoredDevice,
        model: MiotDevice,
        control: MiotControl,
        value: JsonElement,
    ): XiaomiWrite {
        val piid = control.piid ?: return XiaomiWrite(false, "Ese control no se puede cambiar.")
        val result = client(device).setProperties(
            listOf(MiioPropertyWrite(control.siid, piid, value)),
        )
        val failure = failureText(result)
        if (failure != null) return XiaomiWrite(false, failure)
        val state = snapshot(device)
        val shown = MiotValues.display(control, value) ?: "Listo."
        val text = when (control.kind) {
            MiotControlKind.POWER -> if (value.toString() == "true") {
                "«${device.name}» encendido."
            } else {
                "«${device.name}» apagado."
            }
            MiotControlKind.MODE -> "«${device.name}»: modo $shown."
            MiotControlKind.FAN_LEVEL -> "«${device.name}»: ventilación $shown."
            MiotControlKind.BRIGHTNESS -> "«${device.name}»: brillo $shown."
            MiotControlKind.TARGET_TEMPERATURE -> "«${device.name}»: $shown."
            MiotControlKind.COLOR_TEMPERATURE -> "«${device.name}»: $shown."
            else -> "«${device.name}»: $shown."
        }
        return XiaomiWrite(true, text, state)
    }

    /** Runs one spec action and reads the device back. */
    suspend fun run(device: XiaomiStoredDevice, control: MiotControl): XiaomiWrite {
        val aiid = control.aiid ?: return XiaomiWrite(false, "Esa orden no se puede enviar.")
        val result = client(device).action(MiioActionCall(control.siid, aiid))
        val failure = failureText(result)
        if (failure != null) return XiaomiWrite(false, failure)
        return XiaomiWrite(
            ok = true,
            text = "«${device.name}»: ${control.label.lowercase()} enviado.",
            state = snapshot(device),
        )
    }

    fun client(device: XiaomiStoredDevice): MiioControl =
        clients.getOrPut(device.did) { clientFactory(device) }

    private suspend fun read(
        client: MiioControl,
        model: MiotDevice,
    ): MiioResult<Map<String, JsonElement>> {
        val keys = model.controls
            .filter { it.piid != null && !it.isAction }
            .map { MiioPropertyKey(it.siid, requireNotNull(it.piid)) }
            .distinct()
        val result = client.getProperties(keys)
        return when (result) {
            is MiioResult.Ok -> {
                val itemError = result.value.firstOrNull { it.code != 0 }?.code
                when (itemError) {
                    null -> MiioResult.Ok(
                        result.value.mapNotNull { item ->
                            val value = item.value ?: return@mapNotNull null
                            "${item.siid}.${item.piid}" to value
                        }.toMap(),
                    )
                    METHOD_NOT_FOUND_CODE -> MiioResult.MethodNotFound
                    else -> MiioResult.DeviceError(itemError)
                }
            }
            is MiioResult.Unreachable -> result
            is MiioResult.TokenRejected -> result
            is MiioResult.MethodNotFound -> result
            is MiioResult.DeviceError -> result
            is MiioResult.ProtocolError -> result
        }
    }

    private fun failureText(result: MiioResult<*>): String? = when (result) {
        is MiioResult.Ok -> null
        is MiioResult.Unreachable -> "No pude llegar al equipo por la Wi-Fi."
        is MiioResult.TokenRejected -> TOKEN_REJECTED
        is MiioResult.MethodNotFound -> NO_MIOT
        is MiioResult.DeviceError -> "El equipo rechazó el cambio (${result.code})."
        is MiioResult.ProtocolError -> "Respuesta inesperada del equipo."
    }

    companion object {
        const val CLOUD_ONLY = "Solo por la nube (próximamente)"
        const val TOKEN_REJECTED =
            "Xiaomi rechazó la clave de este equipo. Vuelve a importar la cuenta Xiaomi."
        const val NO_MIOT = "Este equipo usa un firmware que no habla MiOT."
        private const val METHOD_NOT_FOUND_CODE = -32601
    }
}
