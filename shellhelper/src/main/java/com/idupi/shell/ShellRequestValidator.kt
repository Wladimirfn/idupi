package com.idupi.shell

/**
 * Typed shell request the helper accepts (phone-shell T4/T4b contract).
 *
 * Mirrors the app-side `ShellOperation`: info topic, trim-caches, force-stop,
 * background allow/ignore, disable, enable and uninstall, plus the T7a
 * notification-channel reads/writes. Nothing else is reachable.
 */
enum class ShellAction(val wire: String) {
    INFO("info"),
    TRIM_CACHES("trim-caches"),
    FORCE_STOP("force-stop"),
    BACKGROUND("background"),
    DISABLE("disable"),
    ENABLE("enable"),
    UNINSTALL("uninstall"),

    /** phone-guardian T2: kill cached processes and optionally stop packages. */
    FREE_RAM("free-ram"),

    /** phone-guardian T2: `am set-standby-bucket`. */
    STANDBY("standby"),

    /** phone-guardian T2 follow-up: read the current appops mode and bucket. */
    APP_STATE("app-state"),

    /** T7a: list one package's notification channels. */
    CHANNELS("channels"),

    /** T7a: set one channel's importance (1..5). */
    CHANNEL_IMPORTANCE("channel-importance"),

    /** Read live system toggle states (wifi, bluetooth, brightness, dnd, power-saver, rotation, dark-mode). */
    SYSTEM_STATE("system-state"),

    /** Set one typed system toggle via fixed-argv shell commands. */
    SYSTEM_SET("system-set"),
}

/** Fixed allowlist of phone system toggles editable by `system-set`. */
enum class ShellSystemTarget(val wire: String) {
    WIFI("wifi"),
    BLUETOOTH("bluetooth"),
    BRIGHTNESS("brightness"),
    DND("dnd"),
    POWER_SAVER("power-saver"),
    ROTATION("rotation"),
    DARK_MODE("dark-mode"),
    ;

    companion object {
        fun fromWire(value: String?): ShellSystemTarget? =
            entries.firstOrNull { it.wire == value }
    }
}

/**
 * RUN_ANY_IN_BACKGROUND modes. The public `background` action uses allow and
 * ignore; the guardian also restores whatever the app had before it restricted
 * it, so the read action can return the other AppOps modes too.
 */
enum class ShellMode(val wire: String) {
    ALLOW("allow"),
    IGNORE("ignore"),
    DEFAULT("default"),
    DENY("deny"),
    FOREGROUND("foreground"),
}

enum class ShellTopic(val wire: String) {
    STORAGE("storage"),
    MEMORY("memory"),
    BATTERY("battery"),
    PACKAGES("packages"),

    /** phone-guardian T2: per-process PSS, top 20. */
    PROCESSES("processes"),
}

/** App standby buckets the guardian may set (wire -> `am` value). */
enum class StandbyBucket(val wire: String, val amValue: String) {
    ACTIVE("active", "active"),
    WORKING_SET("working_set", "working-set"),
    FREQUENT("frequent", "frequent"),
    RARE("rare", "rare"),
    RESTRICTED("restricted", "restricted"),
}

data class ShellRequest(
    val action: ShellAction,
    val packageName: String? = null,
    val mode: ShellMode? = null,
    val topic: ShellTopic? = null,
    val channelId: String? = null,
    val importance: Int? = null,
    /** `free-ram`'s optional force-stop list. */
    val packages: List<String> = emptyList(),
    /** `standby`'s bucket. */
    val bucket: StandbyBucket? = null,
    /** `system-set` target toggle. */
    val systemTarget: ShellSystemTarget? = null,
    /** `system-set` validated value (on|off|auto|priority|alarms|0..100). */
    val systemValue: String? = null,
)

sealed interface ShellValidation {
    data class Valid(val request: ShellRequest) : ShellValidation

    /** Owner-facing neutral Spanish; the app shows it when the helper refuses. */
    data class Invalid(val message: String) : ShellValidation
}

/**
 * Execution-boundary validation (phone-shell T4).
 *
 * The server and the app already validate the same contract; this is the last
 * check before an argv is built. It re-validates the action, the package, the
 * mode/topic and the protected-package list, so a forged Binder call cannot
 * widen the surface.
 */
object ShellRequestValidator {

    const val MAX_PACKAGE_CHARS = 200
    const val MAX_CHANNEL_ID_CHARS = 200
    const val MAX_FREE_RAM_PACKAGES = 20

    /** `IMPORTANCE_NONE` (0) is refused: it blocks listener delivery (T7). */
    const val MIN_IMPORTANCE = 1
    const val MAX_IMPORTANCE = 5

    /**
     * Packages the helper refuses to force-stop, background or disable. `enable`
     * is always allowed: it is the undo of a disable.
     */
    val PROTECTED_PACKAGES: Set<String> = setOf(
        "com.idupi.app",
        "com.idupi.shell",
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers.settings",
        "com.google.android.gms",
        "com.sec.android.app.launcher",
        "com.samsung.android.honeyboard",
        // phone-guardian T2: the dialers are never stopped or restricted.
        "com.samsung.android.dialer",
        "com.google.android.dialer",
    )

    /** Same rule as the app's PackageNames: at least two letter-first segments. */
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun validate(
        action: String?,
        packageName: String?,
        mode: String?,
        topic: String?,
        channelId: String? = null,
        importance: Int? = null,
        packages: List<String>? = null,
        bucket: String? = null,
        systemTarget: String? = null,
        systemValue: String? = null,
    ): ShellValidation {
        val requested = ShellAction.entries.firstOrNull { it.wire == action }
            ?: return ShellValidation.Invalid("acción inválida")
        // Exact wire values: never trim a package or a mode into validity.
        val pkg = packageName?.takeIf { it.isNotEmpty() }
        val modeValue = mode?.takeIf { it.isNotEmpty() }
        val topicValue = topic?.takeIf { it.isNotEmpty() }
        val bucketValue = bucket?.takeIf { it.isNotEmpty() }
        val packagesValue = packages?.takeIf { it.isNotEmpty() }
        val sysTargetValue = systemTarget?.takeIf { it.isNotEmpty() }
        val sysValValue = systemValue?.takeIf { it.isNotEmpty() }
        if (requested != ShellAction.SYSTEM_SET && (sysTargetValue != null || sysValValue != null)) {
            return ShellValidation.Invalid("argumento no permitido")
        }

        return when (requested) {
            ShellAction.INFO -> {
                if (pkg != null || modeValue != null ||
                    packagesValue != null || bucketValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                val requestedTopic = ShellTopic.entries.firstOrNull { it.wire == topicValue }
                    ?: return ShellValidation.Invalid("tema inválido")
                ShellValidation.Valid(ShellRequest(ShellAction.INFO, topic = requestedTopic))
            }
            ShellAction.TRIM_CACHES -> {
                if (pkg != null || modeValue != null || topicValue != null ||
                    packagesValue != null || bucketValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                ShellValidation.Valid(ShellRequest(ShellAction.TRIM_CACHES))
            }
            ShellAction.FORCE_STOP,
            ShellAction.DISABLE,
            ShellAction.UNINSTALL,
            ShellAction.ENABLE,
            -> {
                if (packagesValue != null || bucketValue != null) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                packageOnly(
                    requested,
                    pkg,
                    modeValue,
                    topicValue,
                    refuseProtected = requested != ShellAction.ENABLE,
                )
            }
            ShellAction.BACKGROUND -> {
                if (packagesValue != null || bucketValue != null) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                // The mode is valid here, so it must not be rejected as an
                // extra argument; topic still is.
                val validated = packageOnly(
                    requested,
                    pkg,
                    mode = null,
                    topic = topicValue,
                    refuseProtected = true,
                )
                if (validated is ShellValidation.Invalid) return validated
                val requestedMode = ShellMode.entries.firstOrNull { it.wire == modeValue }
                    ?: return ShellValidation.Invalid("modo inválido")
                ShellValidation.Valid(
                    ShellRequest(
                        ShellAction.BACKGROUND,
                        packageName = pkg,
                        mode = requestedMode,
                    )
                )
            }
            ShellAction.FREE_RAM -> {
                if (pkg != null || modeValue != null || topicValue != null || bucketValue != null) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                val list = packages.orEmpty()
                if (list.size > MAX_FREE_RAM_PACKAGES) {
                    return ShellValidation.Invalid("demasiados paquetes")
                }
                val clean = mutableListOf<String>()
                for (item in list) {
                    if (item in PROTECTED_PACKAGES) {
                        return ShellValidation.Invalid("paquete protegido")
                    }
                    if (item.length > MAX_PACKAGE_CHARS || !PACKAGE_NAME.matches(item)) {
                        return ShellValidation.Invalid("paquete inválido")
                    }
                    clean += item
                }
                ShellValidation.Valid(
                    ShellRequest(ShellAction.FREE_RAM, packages = clean.distinct())
                )
            }
            ShellAction.STANDBY -> {
                if (modeValue != null || topicValue != null || packagesValue != null) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                val target = packageName ?: return ShellValidation.Invalid("falta el paquete")
                // Protected first: framework ids like "android" fail the shape
                // regex and must still be refused.
                if (target in PROTECTED_PACKAGES) {
                    return ShellValidation.Invalid("paquete protegido")
                }
                if (target.length > MAX_PACKAGE_CHARS || !PACKAGE_NAME.matches(target)) {
                    return ShellValidation.Invalid("paquete inválido")
                }
                val requestedBucket = StandbyBucket.entries.firstOrNull { it.wire == bucketValue }
                    ?: return ShellValidation.Invalid("bucket inválido")
                ShellValidation.Valid(
                    ShellRequest(
                        ShellAction.STANDBY,
                        packageName = target,
                        bucket = requestedBucket,
                    )
                )
            }
            ShellAction.CHANNELS -> {
                if (modeValue != null || topicValue != null || channelId != null ||
                    importance != null || packagesValue != null || bucketValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                val pkg = validatedPackage(packageName) ?: return packageError(packageName)
                ShellValidation.Valid(ShellRequest(ShellAction.CHANNELS, packageName = pkg))
            }
            ShellAction.APP_STATE -> {
                if (modeValue != null || topicValue != null || channelId != null ||
                    importance != null || packagesValue != null || bucketValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                val pkg = validatedPackage(packageName) ?: return packageError(packageName)
                ShellValidation.Valid(ShellRequest(ShellAction.APP_STATE, packageName = pkg))
            }
            ShellAction.CHANNEL_IMPORTANCE -> {
                if (modeValue != null || topicValue != null ||
                    packagesValue != null || bucketValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                // Protected first: the list also names framework ids that the
                // shape regex would reject. Lowering another app's channels is
                // a write, so the same packages the helper refuses to stop are
                // refused here.
                if (packageName != null && packageName in PROTECTED_PACKAGES) {
                    return ShellValidation.Invalid("paquete protegido")
                }
                val pkg = validatedPackage(packageName) ?: return packageError(packageName)
                if (!isValidChannelId(channelId)) {
                    return ShellValidation.Invalid(
                        if (channelId.isNullOrEmpty()) "falta el canal" else "canal inválido",
                    )
                }
                val value = importance ?: return ShellValidation.Invalid("falta la importancia")
                if (value !in MIN_IMPORTANCE..MAX_IMPORTANCE) {
                    return ShellValidation.Invalid("importancia inválida")
                }
                ShellValidation.Valid(
                    ShellRequest(
                        ShellAction.CHANNEL_IMPORTANCE,
                        packageName = pkg,
                        channelId = channelId,
                        importance = value,
                    )
                )
            }
            ShellAction.SYSTEM_STATE -> {
                if (pkg != null || modeValue != null || topicValue != null ||
                    channelId != null || importance != null || packagesValue != null ||
                    bucketValue != null || sysTargetValue != null || sysValValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                ShellValidation.Valid(ShellRequest(ShellAction.SYSTEM_STATE))
            }
            ShellAction.SYSTEM_SET -> {
                if (pkg != null || modeValue != null || topicValue != null ||
                    channelId != null || importance != null || packagesValue != null ||
                    bucketValue != null
                ) {
                    return ShellValidation.Invalid("argumento no permitido")
                }
                val target = ShellSystemTarget.fromWire(sysTargetValue)
                    ?: return ShellValidation.Invalid("ajuste del sistema inválido")
                val validatedVal = validateSystemValue(target, sysValValue)
                    ?: return ShellValidation.Invalid("valor del ajuste inválido")
                ShellValidation.Valid(
                    ShellRequest(
                        ShellAction.SYSTEM_SET,
                        systemTarget = target,
                        systemValue = validatedVal,
                    )
                )
            }
        }
    }

    private fun validateSystemValue(target: ShellSystemTarget, value: String?): String? {
        if (value == null) return null
        return when (target) {
            ShellSystemTarget.WIFI,
            ShellSystemTarget.BLUETOOTH,
            ShellSystemTarget.POWER_SAVER,
            ShellSystemTarget.ROTATION,
            -> value.takeIf { it == "on" || it == "off" }
            ShellSystemTarget.DARK_MODE -> value.takeIf { it == "on" || it == "off" || it == "auto" }
            ShellSystemTarget.DND -> value.takeIf {
                it == "on" || it == "off" || it == "priority" || it == "alarms"
            }
            ShellSystemTarget.BRIGHTNESS -> when {
                value == "auto" -> "auto"
                value.all(Char::isDigit) && value.length <= 3 -> {
                    val pct = value.toIntOrNull()
                    if (pct != null && pct in 0..100) pct.toString() else null
                }
                else -> null
            }
        }
    }

    private fun validatedPackage(packageName: String?): String? =
        packageName?.takeIf {
            it.length <= MAX_PACKAGE_CHARS && PACKAGE_NAME.matches(it)
        }

    private fun packageError(packageName: String?): ShellValidation.Invalid =
        if (packageName.isNullOrEmpty()) {
            ShellValidation.Invalid("falta el paquete")
        } else {
            ShellValidation.Invalid("paquete inválido")
        }

    private fun isValidChannelId(channelId: String?): Boolean =
        !channelId.isNullOrEmpty() &&
            channelId.length <= MAX_CHANNEL_ID_CHARS &&
            channelId.none { it.isISOControl() }

    private fun packageOnly(
        action: ShellAction,
        packageName: String?,
        mode: String?,
        topic: String?,
        refuseProtected: Boolean,
    ): ShellValidation {
        if (mode != null || topic != null) {
            return ShellValidation.Invalid("argumento no permitido")
        }
        val pkg = packageName ?: return ShellValidation.Invalid("falta el paquete")
        // Protected first: the list also names framework ids that the shape
        // regex would reject, and they must never be stopped or disabled.
        if (refuseProtected && pkg in PROTECTED_PACKAGES) {
            return ShellValidation.Invalid("paquete protegido")
        }
        if (pkg.length > MAX_PACKAGE_CHARS || !PACKAGE_NAME.matches(pkg)) {
            return ShellValidation.Invalid("paquete inválido")
        }
        return ShellValidation.Valid(ShellRequest(action, packageName = pkg))
    }
}
