package com.idupi.app.car.home

import android.content.Context
import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanRepository
import com.idupi.app.data.lan.wireName
import com.idupi.app.data.xiaomi.home.XiaomiHomeRepository
import com.idupi.app.data.xiaomi.home.XiaomiLanIds
import com.idupi.app.data.xiaomi.miio.MiotControlKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** [text] is null when the device never answered. */
data class CarHomeResult(val ok: Boolean, val text: String? = null)

/** Home access for the car screens; a seam so they never touch a driver. */
interface CarHomeGateway {
    suspend fun tiles(limit: Int): List<CarHomeTile>
    suspend fun state(tile: CarHomeTile): CarHomeResult
    suspend fun setPower(tile: CarHomeTile, on: Boolean): CarHomeResult
}

/** Same repositories, rules and Spanish copy as Hogar on the phone. */
class DeviceCarHomeGateway(context: Context) : CarHomeGateway {

    private val appContext = context.applicationContext
    private val lan get() = LanRepository.get(appContext)
    private val xiaomi get() = XiaomiHomeRepository.get(appContext)

    /** Stored devices only: no scan, so the list is immediate. */
    override suspend fun tiles(limit: Int): List<CarHomeTile> = withContext(Dispatchers.IO) {
        CarHomePolicy.tiles(lan.homeDevices(), limit)
    }

    override suspend fun state(tile: CarHomeTile): CarHomeResult = guarded("state") {
        if (XiaomiLanIds.didOf(tile.id) != null) {
            val stored = xiaomi.storedFor(tile.id) ?: return@guarded CarHomeResult(false)
            val snapshot = xiaomi.controller.snapshot(stored)
            val power = snapshot.model?.control(MiotControlKind.POWER)
            val on = power?.let { (snapshot.values[it.propertyKey] as? JsonPrimitive)?.booleanOrNull }
            when {
                on != null -> CarHomeResult(true, if (on) "Encendido" else "Apagado")
                else -> CarHomeResult(false, snapshot.message)
            }
        } else {
            val device = lan.devices().firstOrNull { it.id == tile.id }
                ?: return@guarded CarHomeResult(false)
            if (LanAction.Info.wireName() !in device.capabilities) {
                return@guarded CarHomeResult(false)
            }
            val result = lan.execute(device, LanAction.Info)
            CarHomeResult(result.ok, result.text)
        }
    }

    override suspend fun setPower(tile: CarHomeTile, on: Boolean): CarHomeResult = guarded("power") {
        if (XiaomiLanIds.didOf(tile.id) != null) {
            val stored = xiaomi.storedFor(tile.id) ?: return@guarded CarHomeResult(false)
            val snapshot = xiaomi.controller.snapshot(stored)
            val model = snapshot.model ?: return@guarded CarHomeResult(false, snapshot.message)
            val power = model.control(MiotControlKind.POWER)?.takeIf { it.writable }
                ?: return@guarded CarHomeResult(false, "Este equipo no se puede encender o apagar.")
            val write = xiaomi.controller.write(stored, model, power, JsonPrimitive(on))
            CarHomeResult(write.ok, write.text)
        } else {
            val device = lan.devices().firstOrNull { it.id == tile.id }
                ?: return@guarded CarHomeResult(false)
            val result = lan.execute(device, if (on) LanAction.PowerOn else LanAction.PowerOff)
            CarHomeResult(result.ok, result.text)
        }
    }

    /** DR-3: the host expects an answer within 10 s, network included. */
    private suspend fun guarded(
        what: String,
        block: suspend () -> CarHomeResult,
    ): CarHomeResult = try {
        withTimeout(TIMEOUT_MS) { withContext(Dispatchers.IO) { block() } }
    } catch (timeout: TimeoutCancellationException) {
        Log.i(TAG, "$what timed out")
        CarHomeResult(false)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "$what failed: ${error.javaClass.simpleName}")
        CarHomeResult(false)
    }

    private companion object {
        const val TAG = "IdupiCarHome"
        const val TIMEOUT_MS = 8_000L
    }
}
