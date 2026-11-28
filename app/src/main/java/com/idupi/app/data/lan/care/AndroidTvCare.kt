package com.idupi.app.data.lan.care

import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.phone.shell.ShellResult
import java.io.IOException

/**
 * Android TV / Google TV care over a network adb session (home-control T6).
 *
 * Every action runs one bounded shell command on the TV. The catalog packages
 * are the only ones disabled, the original enabled/disabled state is recorded,
 * and launcherx/gms/setupwraith are always refused.
 */
class AndroidTvCare(
    private val adb: TvAdbClient,
    private val store: LanCareStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    fun target(device: LanDevice): AdbTarget? = store.adbTarget(device.id)

    suspend fun pair(device: LanDevice, host: String, port: Int, code: String): CareResult {
        val result = adb.pair(device.id, host, port, code)
        return result.fold(
            onSuccess = {
                store.saveAdbTarget(device.id, AdbTarget(host, AdbTargets.DEFAULT_PORT))
                CareResult(
                    true,
                    "adb vinculado con «${device.name}». Ahora conecta con el puerto de " +
                        "conexión de la TV.",
                )
            },
            onFailure = { CareResult(false, it.message ?: "No pude vincular adb con la TV.") },
        )
    }

    suspend fun connect(device: LanDevice, port: Int?): CareResult {
        // Classic network debugging (5555) has no pairing port: the first
        // connect can create the target from the device IP and let the TV show
        // its RSA prompt.
        val existing = store.adbTarget(device.id)
        val host = existing?.host ?: device.ip
        val connectPort = port ?: existing?.port ?: AdbTargets.DEFAULT_PORT
        val result = adb.connect(device.id, host, connectPort)
        return result.fold(
            onSuccess = {
                store.saveAdbTarget(device.id, AdbTarget(host, connectPort))
                CareResult(true, "adb conectado a $host:$connectPort.")
            },
            onFailure = {
                CareResult(
                    false,
                    it.message
                        ?: "La TV no aceptó la conexión adb. Activa Depuración inalámbrica.",
                )
            },
        )
    }

    suspend fun shell(device: LanDevice, command: String): CareResult {
        val result = exec(device, command)
            ?: return CareResult(false, "Activa adb en la TV primero.")
        val shell = result.getOrElse {
            return CareResult(false, it.message ?: "La TV no respondió por adb.")
        }
        val text = CareOutput.cap(shell.output).ifBlank { "(sin salida)" }
        val suffix = if (shell.exitCode > 0) "\n(exit ${shell.exitCode})" else ""
        return CareResult(shell.exitCode == 0 || shell.exitCode == -1, text + suffix)
    }

    suspend fun info(device: LanDevice): CareResult {
        val result = exec(device, INFO_COMMAND)
            ?: return CareResult(false, "Activa adb en la TV primero.")
        val shell = result.getOrElse {
            return CareResult(false, it.message ?: "La TV no respondió por adb.")
        }
        if (shell.exitCode != 0) {
            return CareResult(false, shell.output.ifBlank { "La TV rechazó la lectura." })
        }
        val values = shell.output.lineSequence()
            .map { it.trim() }
            .filter { it.contains('=') }
            .associate { line ->
                line.substringBefore('=').trim() to line.substringAfter('=').trim()
            }
        val model = values["model"]?.takeIf { it.isNotEmpty() } ?: device.model.orEmpty()
        val android = values["android"]?.takeIf { it.isNotEmpty() }
        val build = values["build"]?.takeIf { it.isNotEmpty() }
        val patch = values["patch"]?.takeIf { it.isNotEmpty() }
        val details = listOfNotNull(
            model.takeIf { it.isNotBlank() }?.let { "modelo $it" },
            android?.let { "Android $it" },
            build?.let { "compilación $it" },
            patch?.let { "parche de seguridad $it" },
        ).joinToString(" · ")
        return CareResult(
            true,
            if (details.isBlank()) "«${device.name}» (Android TV)" else "«${device.name}»: $details",
        )
    }

    suspend fun updates(device: LanDevice): CareResult {
        val info = info(device)
        if (!info.ok) return info
        val opened = exec(device, "am start -a android.settings.SYSTEM_UPDATE_SETTINGS")
            ?.getOrNull()
            ?.exitCode == 0
        val tail = if (opened) {
            "Dejé abierta la pantalla de actualizaciones de la TV."
        } else {
            "Abre Ajustes > Sistema > Actualización del sistema en la TV."
        }
        return CareResult(true, info.text + "\n" + tail)
    }

    suspend fun optimize(device: LanDevice): CareResult {
        val before = exec(device, "df -h /data")?.getOrNull()
            ?: return CareResult(false, "Activa adb en la TV primero.")
        if (before.exitCode != 0) {
            return CareResult(false, before.output.ifBlank { "No pude leer el espacio de /data." })
        }
        val trim = exec(device, "pm trim-caches 999G")?.getOrNull()
            ?: return CareResult(false, "La TV no respondió al recorte.")
        val after = exec(device, "df -h /data")?.getOrNull()
        val text = buildString {
            append("Antes de /data:\n").append(CareOutput.cap(before.output.trim()))
            append("\n\nRecorte de caché:\n").append(
                CareOutput.cap(trim.output.trim().ifBlank { "(sin salida)" })
            )
            if (after != null) append("\n\nDespués de /data:\n").append(
                CareOutput.cap(after.output.trim())
            )
            append("\nNo detuve ninguna app.")
        }
        return CareResult(trim.exitCode == 0, text)
    }

    /** Disables the catalog packages that are present and enabled, recording state. */
    suspend fun applyTelemetry(device: LanDevice, option: CareOption): CareResult {
        val disabledList = exec(device, "pm list packages -d --user 0")?.getOrNull()
            ?: return CareResult(false, "Activa adb en la TV primero.")
        val disabled = disabledList.output.lineSequence()
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (disabledList.exitCode != 0) {
            return CareResult(false, disabledList.output.ifBlank { "No pude leer los paquetes." })
        }
        val candidates = option.packages
            .filter { it !in FORBIDDEN_PACKAGES }
            .filter { pkg -> pkg !in disabled }
            .filter { pkg ->
                val present = exec(device, "pm list packages --user 0 $pkg")?.getOrNull()
                present != null && present.output.lineSequence()
                    .map { it.removePrefix("package:").trim() }
                    .any { it == pkg }
            }
        if (candidates.isEmpty()) {
            return CareResult(true, "No encontré paquetes candidatos activos en esta TV.")
        }
        val records = mutableListOf<CareRecord>()
        val failed = mutableListOf<String>()
        var justDisabled = emptySet<String>()
        for (pkg in candidates) {
            val disabledNow = exec(device, "pm disable-user --user 0 $pkg")?.getOrNull()
            if (disabledNow == null || disabledNow.exitCode != 0) {
                failed += pkg
                continue
            }
            justDisabled = justDisabled + pkg
        }
        // Read back the disabled list: only a package the TV reports disabled
        // is recorded and counted as applied.
        val verified = exec(device, "pm list packages -d --user 0")?.getOrNull()
        val nowDisabled = verified?.output?.lineSequence()
            ?.map { it.removePrefix("package:").trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
        for (pkg in justDisabled) {
            if (pkg in nowDisabled) {
                records += CareRecord(
                    deviceId = device.id,
                    key = option.key,
                    setting = pkg,
                    original = "enabled",
                    appliedAt = nowMillis(),
                    method = "adb",
                )
            } else {
                failed += pkg
            }
        }
        store.addRecords(records)
        val text = buildString {
            if (records.isNotEmpty()) {
                append("Desactivé: ").append(records.joinToString(", ") { it.setting }).append(".")
            }
            if (failed.isNotEmpty()) {
                append(" No pude desactivar: ").append(failed.joinToString(", ")).append(".")
            }
        }
        return CareResult(failed.isEmpty(), text.trim().ifBlank { "No cambié nada." })
    }

    /** Enables only the packages that were enabled before IDUPI touched them. */
    suspend fun revertTelemetry(device: LanDevice, key: String): CareResult {
        val records = store.records(device.id, key)
        val enable = CareRevert.adbEnablePlan(records)
        val leave = CareRevert.adbLeaveDisabled(records)
        if (enable.isEmpty()) {
            store.removeRecords(device.id, key)
            return CareResult(
                true,
                if (leave.isEmpty()) "No había nada que deshacer." else
                    "Los paquetes ya estaban desactivados antes; no toqué nada.",
            )
        }
        val failed = mutableListOf<String>()
        for (pkg in enable) {
            val result = exec(device, "pm enable --user 0 $pkg")?.getOrNull()
            if (result == null || result.exitCode != 0) failed += pkg
        }
        if (failed.isEmpty()) {
            val missing = enable.filterNot { pkg ->
                val present = exec(device, "pm list packages --user 0 $pkg")?.getOrNull()
                present != null && present.output.lineSequence()
                    .map { it.removePrefix("package:").trim() }
                    .any { it == pkg }
            }
            if (missing.isEmpty()) {
                store.removeRecords(device.id, key)
                return CareResult(true, "Volví a habilitar: ${enable.joinToString(", ")}.")
            }
            failed += missing
        }
        return CareResult(
            false,
            "No pude volver a habilitar: ${failed.joinToString(", ")}. " +
                "Los demás quedaron restaurados.",
        )
    }

    private suspend fun exec(device: LanDevice, command: String): Result<ShellResult>? {
        val target = store.adbTarget(device.id) ?: return null
        return adb.exec(device.id, target.host, target.port, command)
    }

    companion object {
        const val DEFAULT_CONNECT_PORT = 5555
        private val FORBIDDEN_PACKAGES = setOf(
            "com.google.android.apps.tv.launcherx",
            "com.google.android.gms",
            "com.google.android.setupwraith",
            "com.google.android.tungsten.setupwraith",
        )
        private const val INFO_COMMAND =
            "echo model=\$(getprop ro.product.model); " +
                "echo build=\$(getprop ro.build.display.id); " +
                "echo android=\$(getprop ro.build.version.release); " +
                "echo patch=\$(getprop ro.build.version.security_patch)"
    }
}
