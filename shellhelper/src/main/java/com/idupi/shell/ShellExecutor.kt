package com.idupi.shell

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.VersionedPackage
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.telecom.TelecomManager
import android.text.format.Formatter
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** One typed command's outcome, already shaped for the provider Bundle. */
data class ShellExecution(
    val ok: Boolean,
    val text: String,
    val path: String,
    val freeBefore: Long? = null,
    val freeAfter: Long? = null,
)

/**
 * Executes the typed allowlist (phone-shell T4).
 *
 * Fixed argv vectors only: no `sh -c`, no concatenation of untrusted input. The
 * helper adopted the shell permission identity; whether a child process
 * inherits it is device-dependent, so `force-stop` and `trim-caches` fall back
 * to the framework APIs in-process when a child reports a SecurityException.
 * `uninstall` is the opposite (phone-shell T4c): [PackageInstaller] in-process
 * first, because `pm uninstall` as a child crashed on the owner's phone, with
 * the fixed-argv command kept only as a fallback.
 */
class ShellExecutor(private val context: Context) {

    fun execute(request: ShellRequest): ShellExecution {
        return when (request.action) {
            ShellAction.INFO -> info(request.topic ?: return failure("tema inválido"))
            ShellAction.TRIM_CACHES -> trimCaches()
            ShellAction.FORCE_STOP -> forceStop(
                request.packageName ?: return failure("falta el paquete")
            )
            ShellAction.BACKGROUND -> background(
                request.packageName ?: return failure("falta el paquete"),
                request.mode ?: return failure("modo inválido"),
            )
            ShellAction.DISABLE -> disable(
                request.packageName ?: return failure("falta el paquete")
            )
            ShellAction.ENABLE -> enable(
                request.packageName ?: return failure("falta el paquete")
            )
            ShellAction.UNINSTALL -> uninstall(
                request.packageName ?: return failure("falta el paquete")
            )
            ShellAction.FREE_RAM -> freeRam(request.packages)
            ShellAction.STANDBY -> standby(
                request.packageName ?: return failure("falta el paquete"),
                request.bucket ?: return failure("bucket inválido"),
            )
            ShellAction.APP_STATE -> appState(
                request.packageName ?: return failure("falta el paquete")
            )
            ShellAction.CHANNELS -> channels(
                request.packageName ?: return failure("falta el paquete")
            )
            ShellAction.CHANNEL_IMPORTANCE -> setChannelImportance(
                request.packageName ?: return failure("falta el paquete"),
                request.channelId ?: return failure("falta el canal"),
                request.importance ?: return failure("falta la importancia"),
            )
            ShellAction.SYSTEM_STATE -> systemState()
            ShellAction.SYSTEM_SET -> systemSet(
                request.systemTarget ?: return failure("ajuste del sistema inválido"),
                request.systemValue ?: return failure("valor del ajuste inválido"),
            )
        }
    }

    // --- info ------------------------------------------------------------

    private fun info(topic: ShellTopic): ShellExecution = when (topic) {
        ShellTopic.STORAGE -> storageInfo()
        ShellTopic.MEMORY -> memoryInfo()
        ShellTopic.BATTERY -> batteryInfo()
        ShellTopic.PACKAGES -> packagesInfo()
        ShellTopic.PROCESSES -> processesInfo()
    }

    private fun storageInfo(): ShellExecution {
        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
            ?: return failure("No se pudo leer el almacenamiento.", path = "api")
        val free = stat.availableBytes
        val total = stat.totalBytes
        val used = (total - free).coerceAtLeast(0)
        val percent = if (total > 0) used * 100 / total else 0
        return ShellExecution(
            ok = true,
            text = "Almacenamiento: ${format(free)} libres de ${format(total)} ($percent% usado).",
            path = "api",
        )
    }

    private fun memoryInfo(): ShellExecution {
        val lines = runCatching { File("/proc/meminfo").readLines() }
            .getOrElse { return failure("No se pudo leer la memoria.", path = "api") }
        val totalKb = memValueKb(lines, "MemTotal")
        val availableKb = memValueKb(lines, "MemAvailable")
            ?: memValueKb(lines, "MemFree")
        if (totalKb == null || availableKb == null) {
            return failure("No se pudo leer la memoria.", path = "api")
        }
        return ShellExecution(
            ok = true,
            text = "Memoria: ${format(availableKb * 1024L)} disponibles de ${format(totalKb * 1024L)}.",
            path = "api",
        )
    }

    private fun memValueKb(lines: List<String>, key: String): Long? =
        lines.firstOrNull { it.startsWith("$key:") }
            ?.split(Regex("\\s+"))
            ?.getOrNull(1)
            ?.toLongOrNull()

    private fun batteryInfo(): ShellExecution {
        val dump = run(listOf("/system/bin/dumpsys", "battery"), TIMEOUT_MS)
        if (dump.ok) {
            batteryText(dump.output)?.let { text ->
                return ShellExecution(ok = true, text = text, path = "exec")
            }
        }
        batteryTextFromIntent()?.let { text ->
            return ShellExecution(ok = true, text = text, path = "api")
        }
        return failure("No se pudo leer la batería.", path = "exec")
    }

    private fun batteryText(dump: String): String? {
        val values = dump.lineSequence()
            .mapNotNull { line ->
                val separator = line.indexOf(':')
                if (separator <= 0) null else line.substring(0, separator).trim() to
                    line.substring(separator + 1).trim()
            }
            .toMap()
        val level = values["level"]?.toIntOrNull() ?: return null
        val status = values["status"]?.toIntOrNull()
        val temperature = values["temperature"]?.toIntOrNull()
        return batterySentence(level, status, temperature)
    }

    @Suppress("DEPRECATION")
    private fun batteryTextFromIntent(): String? = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        batterySentence(
            level = level * 100 / scale,
            status = status,
            temperature = temperature.takeIf { it != Int.MIN_VALUE },
        )
    }.getOrNull()

    private fun batterySentence(level: Int, status: Int?, temperature: Int?): String {
        val statusText = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "cargando"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "descargando"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "no carga"
            BatteryManager.BATTERY_STATUS_FULL -> "llena"
            else -> "estado desconocido"
        }
        val temperatureText = temperature?.let {
            String.format(Locale.ROOT, "%.1f °C", it / 10.0)
        }
        return buildString {
            append("Batería: $level% · $statusText")
            if (temperatureText != null) append(" · $temperatureText")
            append('.')
        }
    }

    private fun packagesInfo(): ShellExecution {
        val dump = run(listOf("/system/bin/pm", "list", "packages", "-3"), TIMEOUT_MS)
        if (!dump.ok) {
            return failure("No se pudieron listar las apps: ${short(dump.output)}", path = "exec")
        }
        val names = dump.output.lineSequence()
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .sorted()
            .toList()
        if (names.isEmpty() && dump.output.isNotBlank()) {
            return failure("No se pudieron listar las apps: ${short(dump.output)}", path = "exec")
        }
        val shown = names.take(MAX_PACKAGE_NAMES)
        val suffix = if (names.size > MAX_PACKAGE_NAMES) "…" else ""
        return ShellExecution(
            ok = true,
            text = "Apps instaladas: ${names.size}. ${shown.joinToString(", ")}$suffix",
            path = "exec",
        )
    }

    // --- phone guardian (phone-guardian T2) ------------------------------

    private data class ProcessRow(
        val name: String,
        val label: String,
        val mb: Long,
        val state: String,
    )

    /**
     * `mem<TAB>availableMB<TAB>totalMB` then the top 20 processes by PSS as
     * `package<TAB>label<TAB>MB<TAB>state`. The API path runs under the adopted
     * shell identity; `dumpsys meminfo` is the fallback.
     */
    private fun processesInfo(): ShellExecution {
        val (available, total) = memoryTotalsBytes()
        val first = "mem\t${available / MB}\t${total / MB}"
        val apiRows = apiProcessRows()
        val rows = apiRows ?: dumpMeminfoRows()
        val text = (listOf(first) + rows.map {
            "${it.name}\t${it.label}\t${it.mb}\t${it.state}"
        }).joinToString("\n")
        return ShellExecution(true, text, if (apiRows != null) "api" else "exec")
    }

    private fun memoryTotalsBytes(): Pair<Long, Long> {
        val lines = runCatching { File("/proc/meminfo").readLines() }.getOrDefault(emptyList())
        val total = memValueKb(lines, "MemTotal") ?: 0L
        val available = memValueKb(lines, "MemAvailable")
            ?: memValueKb(lines, "MemFree")
            ?: 0L
        return available * 1024L to total * 1024L
    }

    @Suppress("DEPRECATION")
    private fun apiProcessRows(): List<ProcessRow>? {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return null
        val running = runCatching { manager.runningAppProcesses }.getOrNull().orEmpty()
        if (running.isEmpty()) return null
        val pids = running.map { it.pid }.toIntArray()
        val memory = runCatching { manager.getProcessMemoryInfo(pids) }.getOrNull()
        if (memory == null || memory.size != running.size) return null
        return running.mapIndexedNotNull { index, info ->
            val processName = info.processName?.toString().orEmpty()
            if (processName.isEmpty()) return@mapIndexedNotNull null
            val pkg = processName.substringBefore(':')
            val mb = memory[index].totalPss / 1024L
            ProcessRow(
                name = processName,
                label = appLabel(pkg) ?: processName,
                mb = mb,
                state = processState(info.importance),
            )
        }
            .filter { it.mb > 0L }
            .sortedByDescending { it.mb }
            .take(MAX_PROCESSES)
    }

    private fun processState(importance: Int): String = when {
        importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ->
            "foreground"
        importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE ->
            "visible"
        importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE ->
            "service"
        else -> "cached"
    }

    private fun dumpMeminfoRows(): List<ProcessRow> {
        val dump = run(listOf("/system/bin/dumpsys", "meminfo"), TIMEOUT_MS)
        if (!dump.ok) return emptyList()
        val start = dump.output.indexOf("Total PSS by process")
        if (start < 0) return emptyList()
        val rows = mutableListOf<ProcessRow>()
        for (line in dump.output.substring(start).lineSequence()) {
            // The section ends at the next column-zero header.
            if (rows.isNotEmpty() && line.isNotBlank() &&
                !line.startsWith(" ") && !line.startsWith("\t")
            ) {
                break
            }
            val match = PSS_LINE.find(line) ?: continue
            val mb = match.groupValues[1].replace(",", "").toLongOrNull()?.div(1024L)
                ?: continue
            val name = match.groupValues[2]
            val pkg = name.substringBefore(':')
            rows += ProcessRow(name, appLabel(pkg) ?: name, mb, "cached")
        }
        return rows.sortedByDescending { it.mb }.take(MAX_PROCESSES)
    }

    private fun freeRam(packages: List<String>): ShellExecution {
        val (before, _) = memoryTotalsBytes()
        val killAll = run(listOf("/system/bin/am", "kill-all"), TIMEOUT_MS)
        val protected = protectedNow()
        val skipped = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (packageName in packages.distinct()) {
            if (packageName in protected) {
                skipped += packageName
                continue
            }
            // `am kill` ends the package's background processes without the
            // "stopped" state that `force-stop` leaves: a force-stopped app
            // receives no push until the owner opens it again, which silenced
            // followed chat apps (Instagram) after a live free-ram on
            // 2026-11-28. The freed RAM is the same.
            val killed = run(listOf("/system/bin/am", "kill", packageName), TIMEOUT_MS)
            if (!killed.ok) failed += packageName
        }
        Thread.sleep(RAM_SETTLE_MS)
        val (after, _) = memoryTotalsBytes()
        val freed = (after - before).coerceAtLeast(0L)
        val text = buildString {
            append("RAM libre: ${format(before)} -> ${format(after)}.")
            if (freed > 0L) append(" Liberaste ${format(freed)}.")
            if (!killAll.ok) {
                append(" No se pudo limpiar la memoria: ${short(killAll.output)}.")
            }
            if (skipped.isNotEmpty()) {
                append(" Omitidas (protegidas): ${skipped.joinToString(", ")}.")
            }
            if (failed.isNotEmpty()) {
                append(" No se pudieron cerrar: ${failed.joinToString(", ")}.")
            }
        }
        return ShellExecution(true, text, "exec")
    }

    private fun standby(packageName: String, bucket: StandbyBucket): ShellExecution {
        if (packageName in protectedNow()) {
            return failure("paquete protegido")
        }
        val exec = run(
            listOf("/system/bin/am", "set-standby-bucket", packageName, bucket.amValue),
            TIMEOUT_MS,
        )
        return if (exec.ok) {
            ShellExecution(true, "Segundo plano de $packageName: ${bucket.wire}.", "exec")
        } else {
            failure(
                "No se pudo cambiar el ahorro de $packageName." + shortSuffix(exec.output),
                "exec",
            )
        }
    }

    /**
     * `runAnyInBackground<TAB><mode>` plus `standby<TAB><bucket>` (phone-guardian
     * T2 follow-up). The guardian stores this before its first restriction and
     * writes it back on restore, so a pre-existing owner or system restriction
     * is never loosened by IDUPI.
     */
    private fun appState(packageName: String): ShellExecution {
        val appOps = run(
            listOf("/system/bin/cmd", "appops", "get", packageName, "RUN_ANY_IN_BACKGROUND"),
            TIMEOUT_MS,
        )
        if (!appOps.ok) {
            return failure(
                "No se pudo leer el estado de $packageName." + shortSuffix(appOps.output),
                "exec",
            )
        }
        val mode = appOps.output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith(APP_OPS_PREFIX) }
            ?.substringAfter(':')
            ?.substringBefore(';')
            ?.trim()
            ?.substringBefore(' ')
            ?.takeIf { it.isNotEmpty() }
            ?: "unknown"
        val standby = run(
            listOf("/system/bin/am", "get-standby-bucket", packageName),
            TIMEOUT_MS,
        )
        val bucket = if (standby.ok) {
            STANDBY_NUMBER.findAll(standby.output)
                .lastOrNull()
                ?.value
                ?.toIntOrNull()
                ?.let(STANDBY_BUCKETS::get)
                ?: "unknown"
        } else {
            "unknown"
        }
        return ShellExecution(
            true,
            "runAnyInBackground\t$mode\nstandby\t$bucket",
            "exec",
        )
    }

    /**
     * Static protected ids plus what only the running phone knows: the default
     * launcher, the current IME, the dialer and the app in front. The guardian
     * never stops or restricts those.
     */
    private fun protectedNow(): Set<String> = buildSet {
        addAll(ShellRequestValidator.PROTECTED_PACKAGES)
        add(context.packageName)
        add("com.idupi.app")
        launcherPackage()?.let(::add)
        inputMethodPackage()?.let(::add)
        dialerPackage()?.let(::add)
        foregroundPackage()?.let(::add)
    }

    @Suppress("DEPRECATION")
    private fun launcherPackage(): String? = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName }
            .firstOrNull { it.isNotBlank() && it != "android" }
    }.getOrNull()

    private fun inputMethodPackage(): String? = runCatching {
        Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        )?.substringBefore('/')?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun dialerPackage(): String? = runCatching {
        (context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)
            ?.defaultDialerPackage
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun foregroundPackage(): String? = runCatching {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return null
        manager.runningAppProcesses
            ?.firstOrNull { it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
            ?.processName
            ?.substringBefore(':')
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun appLabel(packageName: String): String? = runCatching {
        if (packageName.isEmpty()) return null
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    // --- actions ---------------------------------------------------------

    private fun trimCaches(): ShellExecution {
        val before = freeBytes()
        val exec = run(
            listOf("/system/bin/cmd", "package", "trim-caches", TRIM_TARGET),
            TRIM_TIMEOUT_MS,
        )
        var path = "exec"
        var ok = exec.ok
        if (!exec.ok && exec.securityFailure) {
            path = "api"
            ok = trimCachesViaApi()
            if (ok) Thread.sleep(TRIM_SETTLE_MS)
        }
        val after = freeBytes()
        val freed = (after - before).coerceAtLeast(0)
        val text = if (ok) {
            buildString {
                append("Caché liberada. Espacio libre: ${format(before)} -> ${format(after)}.")
                if (freed > 0) append(" Liberaste ${format(freed)}.")
            }
        } else {
            "No se pudo liberar la caché. Espacio libre: ${format(before)} -> ${format(after)}." +
                shortSuffix(exec.output)
        }
        return ShellExecution(ok, text, path, freeBefore = before, freeAfter = after)
    }

    private fun forceStop(packageName: String): ShellExecution {
        // The static validator cannot know the launcher/IME/dialer/foreground
        // package of this phone; the executor refuses those here.
        if (packageName in protectedNow()) {
            return failure("paquete protegido")
        }
        val exec = run(listOf("/system/bin/am", "force-stop", packageName), TIMEOUT_MS)
        if (exec.ok) {
            return ShellExecution(true, "App detenida: $packageName.", "exec")
        }
        if (exec.securityFailure && forceStopViaApi(packageName)) {
            return ShellExecution(true, "App detenida: $packageName.", "api")
        }
        return failure(
            "No se pudo detener $packageName." + shortSuffix(exec.output),
            "exec",
        )
    }

    private fun background(packageName: String, mode: ShellMode): ShellExecution {
        val wire = mode.wire
        val exec = run(
            listOf(
                "/system/bin/cmd",
                "appops",
                "set",
                packageName,
                "RUN_ANY_IN_BACKGROUND",
                wire,
            ),
            TIMEOUT_MS,
        )
        if (!exec.ok) {
            return failure(
                "No se pudo cambiar el segundo plano de $packageName." +
                    shortSuffix(exec.output),
                "exec",
            )
        }
        val text = when (mode) {
            ShellMode.ALLOW -> "Segundo plano permitido para $packageName."
            ShellMode.IGNORE -> "Segundo plano ignorado para $packageName."
            else -> "Segundo plano de $packageName: $wire."
        }
        return ShellExecution(true, text, "exec")
    }

    private fun disable(packageName: String): ShellExecution {
        val exec = run(
            listOf("/system/bin/pm", "disable-user", "--user", "0", packageName),
            TIMEOUT_MS,
        )
        return if (exec.ok) {
            ShellExecution(true, "App desactivada: $packageName.", "exec")
        } else {
            failure("No se pudo desactivar $packageName." + shortSuffix(exec.output), "exec")
        }
    }

    private fun enable(packageName: String): ShellExecution {
        val exec = run(
            listOf("/system/bin/pm", "enable", "--user", "0", packageName),
            TIMEOUT_MS,
        )
        return if (exec.ok) {
            ShellExecution(true, "App activada: $packageName.", "exec")
        } else {
            failure("No se pudo activar $packageName." + shortSuffix(exec.output), "exec")
        }
    }

    /**
     * Uninstalls in-process through [PackageInstaller] (phone-shell T4c).
     *
     * The adopted shell identity carries `DELETE_PACKAGES`, so the installer
     * performs the removal without a confirmation screen and reports the
     * result through a dynamically registered receiver. Running `pm uninstall`
     * as a child process failed on the owner's S24 with an Android
     * NullPointerException (19 of 19 live uninstalls), so that command stays
     * only as a fallback.
     */
    private fun uninstall(packageName: String): ShellExecution {
        val api = uninstallInProcess(packageName)
        if (api.ok) {
            return ShellExecution(true, "App desinstalada: $packageName.", "api")
        }
        if (api.pendingUserAction) {
            return failure(
                "No se pudo desinstalar $packageName: Android pidió confirmación manual.",
                "api",
            )
        }
        val exec = run(
            listOf("/system/bin/pm", "uninstall", "--user", "0", packageName),
            TIMEOUT_MS,
        )
        if (exec.ok) {
            return ShellExecution(true, "App desinstalada: $packageName.", "exec")
        }
        val detail = api.detail.ifBlank { short(exec.output) }
        return failure(
            "No se pudo desinstalar $packageName." +
                detail.takeIf { it.isNotBlank() }?.let { " ($it)." }.orEmpty(),
            "exec",
        )
    }

    /**
     * One in-process uninstall attempt. The result broadcast is explicitly
     * scoped to this package with a unique action, and the receiver is
     * non-exported: only Android (through the [PendingIntent]) can answer it.
     */
    private fun uninstallInProcess(packageName: String): UninstallAttempt {
        val action = "$UNINSTALL_ACTION_PREFIX${UUID.randomUUID()}"
        val received = AtomicReference<Intent?>(null)
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                received.compareAndSet(null, intent)
                latch.countDown()
            }
        }
        var registered = false
        return try {
            registerUninstallReceiver(receiver, IntentFilter(action))
            registered = true
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or mutablePendingIntentFlag(),
            )
            context.packageManager.packageInstaller.uninstall(
                VersionedPackage(packageName, PackageManager.VERSION_CODE_HIGHEST.toLong()),
                pendingIntent.intentSender,
            )
            if (!latch.await(UNINSTALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return UninstallAttempt(ok = false, detail = "Android no respondió a tiempo")
            }
            val intent = received.get()
            val status = intent?.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
                ?: Int.MIN_VALUE
            when (status) {
                PackageInstaller.STATUS_SUCCESS -> UninstallAttempt(ok = true)
                PackageInstaller.STATUS_PENDING_USER_ACTION ->
                    UninstallAttempt(ok = false, pendingUserAction = true)
                else -> {
                    val message = intent?.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                        ?.takeIf { it.isNotBlank() }
                        ?: uninstallStatusName(status)
                    UninstallAttempt(ok = false, detail = short(message))
                }
            }
        } catch (e: SecurityException) {
            UninstallAttempt(ok = false, detail = "sin permiso para desinstalar")
        } catch (e: Exception) {
            UninstallAttempt(ok = false, detail = short(e.message.orEmpty()))
        } finally {
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private fun registerUninstallReceiver(receiver: BroadcastReceiver, filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
    }

    private fun mutablePendingIntentFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    private fun uninstallStatusName(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE -> "la instalación de paquetes falló"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "operación cancelada"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "operación bloqueada"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "conflicto con otra instalación"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "paquete incompatible"
        PackageInstaller.STATUS_FAILURE_INVALID -> "solicitud inválida"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "sin acceso al almacenamiento"
        else -> "código $status"
    }

    // --- fallbacks -------------------------------------------------------

    @Suppress("PrivateApi")
    private fun forceStopViaApi(packageName: String): Boolean = runCatching {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val method = manager.javaClass.getMethod("forceStopPackage", String::class.java)
        method.invoke(manager, packageName)
        true
    }.getOrDefault(false)

    @Suppress("PrivateApi")
    private fun trimCachesViaApi(): Boolean = runCatching {
        val manager = context.packageManager
        val observer = Class.forName("android.content.pm.IPackageDataObserver")
        val method = manager.javaClass.getMethod(
            "freeStorageAndNotify",
            java.lang.Long.TYPE,
            observer,
        )
        method.invoke(manager, Long.MAX_VALUE, null)
        true
    }.getOrDefault(false)

    // --- notification channels (T7a) -------------------------------------

    private fun channels(packageName: String): ShellExecution {
        val result = NotificationChannelBridge(context).list(packageName)
        return ShellExecution(result.ok, result.text, "api")
    }

    private fun setChannelImportance(
        packageName: String,
        channelId: String,
        importance: Int,
    ): ShellExecution {
        val result = NotificationChannelBridge(context)
            .setImportance(packageName, channelId, importance)
        return ShellExecution(result.ok, result.text, "api")
    }

    // --- system controls (typed shell allowlist) -------------------------

    private fun systemState(): ShellExecution {
        val wifiOut = runPrivileged("cmd wifi status")
        val wifi = when {
            wifiOut?.output?.contains("Wifi is enabled", ignoreCase = true) == true -> "on"
            wifiOut?.output?.contains("Wifi is disabled", ignoreCase = true) == true -> "off"
            else -> when (readGlobalSetting("wifi_on")) {
                "1", "2" -> "on"
                "0" -> "off"
                else -> "unknown"
            }
        }
        val bt = when (readGlobalSetting("bluetooth_on")) {
            "1" -> "on"
            "0" -> "off"
            else -> "unknown"
        }
        val brightnessRaw = readSystemSetting(Settings.System.SCREEN_BRIGHTNESS)?.toIntOrNull()
        val brightnessPct = brightnessRaw?.let { ((it.coerceIn(0, 255) * 100) / 255).toString() + "%" } ?: "unknown"
        val brightnessAuto = when (readSystemSetting(Settings.System.SCREEN_BRIGHTNESS_MODE)) {
            "1" -> "auto"
            "0" -> "manual"
            else -> "unknown"
        }
        val dnd = when (readGlobalSetting("zen_mode")) {
            "0" -> "off"
            "1" -> "priority"
            "2" -> "on"
            "3" -> "alarms"
            else -> "unknown"
        }
        val powerSaver = when (readGlobalSetting("low_power")) {
            "1" -> "on"
            "0" -> "off"
            else -> "unknown"
        }
        val rotation = when (readSystemSetting(Settings.System.ACCELEROMETER_ROTATION)) {
            "1" -> "on"
            "0" -> "off"
            else -> "unknown"
        }
        val nightOut = runPrivileged("cmd uimode night")
        val darkMode = when {
            nightOut?.output?.contains("yes", ignoreCase = true) == true -> "on"
            nightOut?.output?.contains("no", ignoreCase = true) == true -> "off"
            nightOut?.output?.contains("auto", ignoreCase = true) == true -> "auto"
            else -> "unknown"
        }
        val text = listOf(
            "wifi\t$wifi",
            "bluetooth\t$bt",
            "brightness\t$brightnessPct",
            "brightnessMode\t$brightnessAuto",
            "dnd\t$dnd",
            "powerSaver\t$powerSaver",
            "rotation\t$rotation",
            "darkMode\t$darkMode",
        ).joinToString("\n")
        return ShellExecution(ok = true, text = text, path = "api")
    }

    private fun readGlobalSetting(key: String): String? =
        runCatching { Settings.Global.getString(context.contentResolver, key)?.trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() && it != "null" }

    private fun readSystemSetting(key: String): String? =
        runCatching { Settings.System.getString(context.contentResolver, key)?.trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() && it != "null" }

    private fun putSystemIntSetting(key: String, value: Int): Boolean {
        val direct = runCatching {
            Settings.System.putInt(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (direct) return true
        // Closed key/int fallback through uid 2000 shell.
        return runPrivileged("settings put system $key $value")?.ok == true
    }

    /**
     * Runs a closed, literal system command via [UiAutomation] (uid 2000) first,
     * falling back to direct ProcessBuilder only if UiAutomation is unavailable.
     */
    private fun runPrivileged(literalCommand: String): UiShellResult? {
        BridgeState.runShellCommand(literalCommand)?.let { return it }
        val argv = literalCommand.split(' ')
        if (argv.isEmpty()) return null
        val bin = if (argv[0].startsWith("/")) argv[0] else "/system/bin/${argv[0]}"
        val fallback = run(listOf(bin) + argv.drop(1), TIMEOUT_MS)
        return UiShellResult(ok = fallback.ok, output = fallback.output)
    }

    private fun systemSet(target: ShellSystemTarget, value: String): ShellExecution = when (target) {
        ShellSystemTarget.WIFI -> {
            val cmd = if (value == "on") "cmd wifi set-wifi-enabled enabled" else "cmd wifi set-wifi-enabled disabled"
            val exec = runPrivileged(cmd)
            if (exec?.ok == true) ShellExecution(true, if (value == "on") "Wi-Fi activado." else "Wi-Fi desactivado.", "ui-shell")
            else failure("No se pudo cambiar el Wi-Fi." + shortSuffix(exec?.output.orEmpty()))
        }
        ShellSystemTarget.BLUETOOTH -> {
            val cmd = if (value == "on") "cmd bluetooth_manager enable" else "cmd bluetooth_manager disable"
            val exec = runPrivileged(cmd)
            if (exec?.ok == true) ShellExecution(true, if (value == "on") "Bluetooth activado." else "Bluetooth desactivado.", "ui-shell")
            else failure("No se pudo cambiar el Bluetooth." + shortSuffix(exec?.output.orEmpty()))
        }
        ShellSystemTarget.BRIGHTNESS -> {
            if (value == "auto") {
                if (putSystemIntSetting(Settings.System.SCREEN_BRIGHTNESS_MODE, 1)) {
                    ShellExecution(true, "Brillo automático activado.", "api")
                } else {
                    failure("No se pudo activar el brillo automático.")
                }
            } else {
                val pct = value.toInt().coerceIn(0, 100)
                val raw = ((pct * 255) / 100).coerceIn(1, 255)
                val modeOk = putSystemIntSetting(Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                val levelOk = putSystemIntSetting(Settings.System.SCREEN_BRIGHTNESS, raw)
                if (modeOk && levelOk) ShellExecution(true, "Brillo ajustado al $pct%.", "api")
                else failure("No se pudo cambiar el brillo.")
            }
        }
        ShellSystemTarget.DND -> {
            val dndLiteral = when (value) {
                "off" -> "off"
                "priority" -> "priority"
                "alarms" -> "alarms"
                else -> "on"
            }
            val exec = runPrivileged("cmd notification set_dnd $dndLiteral")
            if (exec?.ok == true) {
                val label = when (value) {
                    "off" -> "No molestar desactivado."
                    "priority" -> "No molestar activado (solo prioridad)."
                    "alarms" -> "No molestar activado (solo alarmas)."
                    else -> "No molestar activado."
                }
                ShellExecution(true, label, "ui-shell")
            } else {
                failure("No se pudo cambiar No molestar." + shortSuffix(exec?.output.orEmpty()))
            }
        }
        ShellSystemTarget.POWER_SAVER -> {
            val cmd = if (value == "on") "cmd power set-mode 1" else "cmd power set-mode 0"
            val exec = runPrivileged(cmd)
            if (exec?.ok == true) ShellExecution(true, if (value == "on") "Ahorro de batería activado." else "Ahorro de batería desactivado.", "ui-shell")
            else failure("No se pudo cambiar el ahorro de batería." + shortSuffix(exec?.output.orEmpty()))
        }
        ShellSystemTarget.ROTATION -> {
            val flag = if (value == "on") 1 else 0
            if (putSystemIntSetting(Settings.System.ACCELEROMETER_ROTATION, flag)) {
                ShellExecution(true, if (value == "on") "Rotación automática activada." else "Rotación automática bloqueada.", "api")
            } else {
                failure("No se pudo cambiar la rotación.")
            }
        }
        ShellSystemTarget.DARK_MODE -> {
            val cmd = when (value) {
                "on" -> "cmd uimode night yes"
                "off" -> "cmd uimode night no"
                else -> "cmd uimode night auto"
            }
            val exec = runPrivileged(cmd)
            if (exec?.ok == true) {
                val label = when (value) {
                    "on" -> "Modo oscuro activado."
                    "off" -> "Modo claro activado."
                    else -> "Modo oscuro automático activado."
                }
                ShellExecution(true, label, "ui-shell")
            } else {
                failure("No se pudo cambiar el modo oscuro." + shortSuffix(exec?.output.orEmpty()))
            }
        }
    }

    // --- process helpers -------------------------------------------------

    private data class CommandOutput(
        val exitCode: Int,
        val output: String,
        val timedOut: Boolean,
    ) {
        val ok: Boolean get() = !timedOut && exitCode == 0
        val securityFailure: Boolean
            get() = output.contains("SecurityException", ignoreCase = true) ||
                output.contains("permission denied", ignoreCase = true)
    }

    /** Outcome of the in-process uninstall path; [detail] is already short. */
    private data class UninstallAttempt(
        val ok: Boolean,
        val pendingUserAction: Boolean = false,
        val detail: String = "",
    )

    private fun run(argv: List<String>, timeoutMs: Long): CommandOutput {
        val process = try {
            ProcessBuilder(argv).redirectErrorStream(true).start()
        } catch (e: Exception) {
            return CommandOutput(-1, e.message.orEmpty(), timedOut = false)
        }
        val output = StringBuilder()
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().use { stream ->
                    val buffer = CharArray(4096)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        synchronized(output) { output.append(buffer, 0, read) }
                    }
                }
            } catch (_: Exception) {
                // The process died; whatever was read is what we report.
            }
        }.apply {
            isDaemon = true
            start()
        }

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            process.destroyForcibly()
            runCatching { process.waitFor(1, TimeUnit.SECONDS) }
        }
        runCatching { reader.join(1_000) }
        val text = synchronized(output) { output.toString().trim() }
        val code = if (finished) runCatching { process.exitValue() }.getOrDefault(-1) else -1
        return CommandOutput(code, text, timedOut = !finished)
    }

    private fun freeBytes(): Long = runCatching {
        StatFs(Environment.getDataDirectory().path).availableBytes
    }.getOrDefault(0L)

    private fun format(bytes: Long): String = Formatter.formatFileSize(context, bytes)

    private fun short(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_ERROR_CHARS)

    private fun shortSuffix(value: String): String =
        short(value).takeIf { it.isNotEmpty() }?.let { " ($it)." } ?: ""

    private fun failure(message: String, path: String = "exec") =
        ShellExecution(ok = false, text = message, path = path)

    private companion object {
        const val TIMEOUT_MS = 15_000L
        const val UNINSTALL_TIMEOUT_MS = 30_000L
        const val TRIM_TIMEOUT_MS = 60_000L
        const val TRIM_SETTLE_MS = 1_500L
        const val TRIM_TARGET = "4096G"
        const val MAX_PACKAGE_NAMES = 30
        const val MAX_ERROR_CHARS = 240
        const val UNINSTALL_ACTION_PREFIX = "com.idupi.shell.UNINSTALL_RESULT."
        const val MB = 1024L * 1024L
        const val MAX_PROCESSES = 20
        const val RAM_SETTLE_MS = 1_500L
        val PSS_LINE = Regex("^\\s*([\\d,]+)K:\\s+(\\S+)\\s+\\(pid\\s+\\d+")
        const val APP_OPS_PREFIX = "RUN_ANY_IN_BACKGROUND:"
        val STANDBY_NUMBER = Regex("\\b\\d+\\b")
        val STANDBY_BUCKETS = mapOf(
            5 to "exempted",
            10 to "active",
            20 to "working_set",
            30 to "frequent",
            40 to "rare",
            45 to "restricted",
            50 to "never",
        )
    }
}
