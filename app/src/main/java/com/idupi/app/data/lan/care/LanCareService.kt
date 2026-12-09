package com.idupi.app.data.lan.care

import android.content.Context
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.lg.LgWebOsDriver
import com.idupi.app.data.lan.roku.RokuProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Care orchestrator (home-control T6/T7): catalog, LG SSAP/Luna, Android TV
 * adb and the guided Samsung/Roku entries. The owner picks; this executes or
 * guides, records every original and reports verified/unverified.
 */
class LanCareService(
    context: Context,
    private val driverFor: (LanDevice) -> LanDriver?,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    val store = LanCareStore(context)

    /** Null in the Google Play edition, which has no adb. */
    private val androidTv: AndroidTvCare? =
        if (EditionFeatures.networkAdb) AndroidTvCare(TvAdbClient(context), store, nowMillis) else null
    private val http = OkHttpClient.Builder()
        .connectTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    fun options(device: LanDevice): List<CareOption> =
        CareCatalog.forDevice(device.driver ?: driverFor(device)?.id)

    fun find(device: LanDevice, key: String): CareOption? =
        CareCatalog.find(platform(device), key)

    fun appliedKeys(device: LanDevice): Set<String> = store.appliedKeys(device.id)

    fun adbTarget(device: LanDevice): AdbTarget? = store.adbTarget(device.id)

    suspend fun info(device: LanDevice): CareResult = when (platform(device)) {
        CarePlatform.LG -> lgInfo(device)
        CarePlatform.GOOGLE_TV -> androidTv?.info(device) ?: NO_ADB
        CarePlatform.SAMSUNG -> CareResult(
            true,
            "«${device.name}»: TV Samsung en ${device.ip}. La versión está en " +
                "Ajustes > Asistencia técnica > Acerca de esta TV.",
        )
        CarePlatform.ROKU -> rokuInfo(device)
        null -> CareResult(false, "No tengo opciones de cuidado para este equipo.")
    }

    suspend fun updates(device: LanDevice): CareResult = when (platform(device)) {
        CarePlatform.LG -> {
            val info = lgInfo(device)
            if (!info.ok) info else CareResult(
                true,
                info.text + "\nPara buscar una actualización: Ajustes > General > " +
                    "Acerca de esta TV > Buscar actualizaciones.",
            )
        }
        CarePlatform.GOOGLE_TV -> androidTv?.updates(device) ?: NO_ADB
        CarePlatform.SAMSUNG -> guidedText(device, "samsung.updates.guided")
        CarePlatform.ROKU -> guidedText(device, "roku.updates.guided")
        null -> CareResult(false, "No tengo opciones de cuidado para este equipo.")
    }

    suspend fun optimize(device: LanDevice): CareResult = when (platform(device)) {
        CarePlatform.GOOGLE_TV -> androidTv?.optimize(device) ?: NO_ADB
        CarePlatform.LG, CarePlatform.SAMSUNG, CarePlatform.ROKU -> CareResult(
            true,
            "Esta plataforma no expone un recorte de caché por red. Usa las opciones " +
                "de cuidado o los ajustes de la TV.",
        )
        null -> CareResult(false, "No tengo opciones de cuidado para este equipo.")
    }

    suspend fun apply(device: LanDevice, key: String): CareResult {
        val option = find(device, key)
            ?: return CareResult(false, "No conozco esa opción para este equipo.")
        return when {
            option.method == CareMethod.READ_ONLY -> readOnly(device, option)
            option.method == CareMethod.GUIDED -> guidedApply(device, option)
            option.platform == CarePlatform.LG -> lgApply(device, option)
            option.platform == CarePlatform.GOOGLE_TV -> when (option.key) {
                "gtv.telemetry.adb" -> androidTv?.applyTelemetry(device, option) ?: NO_ADB
                "gtv.optimize.adb" -> androidTv?.optimize(device) ?: NO_ADB
                "gtv.updates.adb" -> androidTv?.updates(device) ?: NO_ADB
                else -> guidedApply(device, option)
            }
            else -> guidedApply(device, option)
        }
    }

    suspend fun revert(device: LanDevice, key: String): CareResult {
        val option = find(device, key)
            ?: return CareResult(false, "No conozco esa opción para este equipo.")
        return when {
            option.platform == CarePlatform.LG &&
                (option.method == CareMethod.SSAP || option.method == CareMethod.LUNA) ->
                lgRevert(device, option)
            option.key == "gtv.telemetry.adb" -> androidTv?.revertTelemetry(device, key) ?: NO_ADB
            else -> CareResult(true, option.revert)
        }
    }

    suspend fun adbPair(
        device: LanDevice,
        host: String,
        port: Int,
        code: String,
    ): CareResult {
        if (platform(device) != CarePlatform.GOOGLE_TV) {
            return CareResult(false, "adb solo se usa con Android TV / Google TV.")
        }
        return androidTv?.pair(device, host, port, code) ?: NO_ADB
    }

    suspend fun adbConnect(device: LanDevice, port: Int?): CareResult {
        if (platform(device) != CarePlatform.GOOGLE_TV) {
            return CareResult(false, "adb solo se usa con Android TV / Google TV.")
        }
        return androidTv?.connect(device, port) ?: NO_ADB
    }

    suspend fun adbShell(device: LanDevice, command: String): CareResult {
        if (platform(device) != CarePlatform.GOOGLE_TV) {
            return CareResult(false, "adb solo se usa con Android TV / Google TV.")
        }
        return androidTv?.shell(device, command) ?: NO_ADB
    }

    // --- platform implementations ----------------------------------------

    private suspend fun lgInfo(device: LanDevice): CareResult {
        val driver = driverFor(device) as? LgWebOsDriver
            ?: return CareResult(false, "No tengo control para «${device.name}».")
        return try {
            val info = driver.careUpdateInfo(device)
            val details = listOfNotNull(
                info.model?.let { "modelo $it" },
                info.version?.let { "versión $it" },
                info.firmware?.let { "firmware $it" },
            ).joinToString(" · ")
            CareResult(
                true,
                if (details.isBlank()) "«${device.name}»: LG webOS" else "«${device.name}»: $details",
            )
        } catch (error: Exception) {
            CareResult(false, error.message ?: "No pude leer la información de la TV.")
        }
    }

    private suspend fun rokuInfo(device: LanDevice): CareResult = withContext(Dispatchers.IO) {
        try {
            val xml = http.newCall(
                Request.Builder().url("http://${device.ip}:${RokuProtocol.PORT}/query/device-info").build()
            ).execute().use { response ->
                if (!response.isSuccessful) null else response.peekBody(64L * 1024L).string()
            } ?: return@withContext CareResult(false, "El Roku no respondió.")
            val info = RokuProtocol.parseDeviceInfo(xml)
                ?: return@withContext CareResult(false, "El Roku no devolvió información.")
            val details = listOfNotNull(
                info.model?.let { "modelo $it" },
                info.softwareVersion?.let { "versión $it" },
                info.serial?.let { "serie $it" },
            ).joinToString(" · ")
            CareResult(
                true,
                if (details.isBlank()) "«${device.name}»: Roku" else "«${device.name}»: $details",
            )
        } catch (error: Exception) {
            CareResult(false, error.message ?: "No pude leer la información del Roku.")
        }
    }

    private suspend fun lgApply(device: LanDevice, option: CareOption): CareResult {
        val driver = driverFor(device) as? LgWebOsDriver
            ?: return CareResult(false, "No tengo control para «${device.name}».")
        val category = option.settingsCategory
            ?: return CareResult(false, "Esa opción no tiene ajustes que escribir.")
        val luna = option.method == CareMethod.LUNA
        val write = try {
            driver.careApplySettings(device, category, option.settings, luna)
        } catch (error: Exception) {
            return CareResult(false, error.message ?: "La TV no aceptó el cambio.")
        }
        val method = if (luna) "luna" else "ssap"
        val records = option.settings.keys.map { setting ->
            CareRecord(
                deviceId = device.id,
                key = option.key,
                setting = setting,
                original = write.originals[setting],
                appliedAt = nowMillis(),
                method = method,
            )
        }
        store.addRecords(records)
        return CareResult(
            write.verified,
            if (write.verified) {
                "«${option.title}»: aplicado y verificado en la TV."
            } else {
                "Se envió «${option.title}», pero la TV no confirmó el valor. " +
                    "Puedes deshacerlo desde esta misma ficha."
            },
        )
    }

    private suspend fun lgRevert(device: LanDevice, option: CareOption): CareResult {
        val driver = driverFor(device) as? LgWebOsDriver
            ?: return CareResult(false, "No tengo control para «${device.name}».")
        val records = store.records(device.id, option.key)
        if (records.isEmpty()) {
            return CareResult(true, "No hay nada que deshacer para «${option.title}».")
        }
        val category = option.settingsCategory
            ?: return CareResult(false, "Esa opción no tiene ajustes que restaurar.")
        val originals = records.associate { it.setting to it.original }
        val luna = records.firstOrNull()?.method == "luna"
        val write = try {
            driver.careRevertSettings(device, category, originals, luna)
        } catch (error: Exception) {
            return CareResult(false, error.message ?: "La TV no aceptó la restauración.")
        }
        return if (write.verified) {
            store.removeRecords(device.id, option.key)
            CareResult(true, "«${option.title}»: restaurado y verificado.")
        } else {
            CareResult(
                false,
                "La TV no confirmó la restauración. Los valores originales siguen guardados.",
            )
        }
    }

    private suspend fun guidedApply(device: LanDevice, option: CareOption): CareResult {
        val prefix = if (option.platform == CarePlatform.LG) {
            val driver = driverFor(device) as? LgWebOsDriver
            if (driver != null && driver.careOpenSettings(device)) {
                "Dejé Ajustes abierto en la TV. "
            } else {
                ""
            }
        } else {
            ""
        }
        return CareResult(
            true,
            prefix + option.steps + "\n\n" + option.whyNo,
        )
    }

    private suspend fun guidedText(device: LanDevice, key: String): CareResult {
        val option = find(device, key)
            ?: return CareResult(false, "No conozco esa opción para este equipo.")
        return CareResult(true, option.steps)
    }

    private suspend fun readOnly(device: LanDevice, option: CareOption): CareResult =
        when (option.key) {
            "lg.updates.info" -> info(device)
            "roku.device-info" -> info(device)
            else -> info(device)
        }

    private fun platform(device: LanDevice): CarePlatform? =
        CareCatalog.platformFor(device.driver ?: driverFor(device)?.id)

    private companion object {
        val NO_ADB = CareResult(false, "Esta versión de IDUPI no usa adb con la TV.")
        const val HTTP_TIMEOUT_MS = 3_000L
    }
}
