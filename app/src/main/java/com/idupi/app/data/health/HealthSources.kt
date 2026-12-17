package com.idupi.app.data.health

/**
 * Known health apps and how IDUPI can read each one (phone-health T2).
 *
 * The catalog is intentionally explicit instead of pattern based: a package is
 * either a health writer we have a route for or it stays unknown. Health
 * Connect writers are read by [HealthConnectReader]; the hidden-display apps
 * are read on the PC through ADB ([HealthRoute.HIDDEN_DISPLAY]), because
 * Huawei Health never publishes to Health Connect.
 */
enum class HealthRoute(val wire: String, val label: String) {
    HEALTH_CONNECT("health_connect", "Health Connect"),
    HIDDEN_DISPLAY("hidden_display", "Lectura desde el PC"),
    NOT_SUPPORTED("not_supported", "No compatible"),
}

/** One app in the built-in catalog, with the route IDUPI uses for it. */
data class KnownHealthApp(
    val packageName: String,
    val label: String,
    val route: HealthRoute,
)

/** The health-app catalog (labels are the official app names). */
object HealthAppCatalog {

    val APPS: List<KnownHealthApp> = listOf(
        KnownHealthApp("com.sec.android.app.shealth", "Samsung Health", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("com.mi.health", "Mi Fitness", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("com.xiaomi.wearable", "Mi Fitness", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("com.xiaomi.hm.health", "Zepp Life", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp(
            "com.huami.watch.hmwatchmanager",
            "Zepp",
            HealthRoute.HEALTH_CONNECT,
        ),
        KnownHealthApp(
            "com.google.android.apps.fitness",
            "Google Fit",
            HealthRoute.HEALTH_CONNECT,
        ),
        KnownHealthApp("com.fitbit.FitbitMobile", "Fitbit", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp(
            "com.garmin.android.apps.connectmobile",
            "Garmin Connect",
            HealthRoute.HEALTH_CONNECT,
        ),
        KnownHealthApp("com.withings.wiscale2", "Withings", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("fi.polar.polarflow", "Polar Flow", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("com.ouraring.oura", "Oura", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("com.strava", "Strava", HealthRoute.HEALTH_CONNECT),
        KnownHealthApp("com.huawei.health", "Huawei Health", HealthRoute.HIDDEN_DISPLAY),
        KnownHealthApp("com.hihonor.health", "Honor Health", HealthRoute.HIDDEN_DISPLAY),
    )

    fun entryFor(packageName: String): KnownHealthApp? =
        APPS.firstOrNull { it.packageName == packageName }
}

/**
 * Turns the installed catalog hits plus the Health Connect data origins into
 * the upload's `installedApps` list.
 *
 * Rules pinned by the tests:
 * - Only packages actually installed/hit are reported; the catalog alone is
 *   not a claim about the phone.
 * - A catalog app keeps its catalog route even when it also appears as a
 *   Health Connect origin.
 * - An origin outside the catalog is reported with route `health_connect`,
 *   labelled through PackageManager when possible and by package name
 *   otherwise, so a health app the catalog does not know still shows up.
 * - Package names are filtered to the server's accepted shape and the list is
 *   capped at the server's 40 entries.
 */
/** Whether a health app is known to publish heart rate to Health Connect. */
enum class HeartRateExport { EXPORTS, DOES_NOT_EXPORT, UNKNOWN }

/** Why IDUPI has no recent pulse, when the route can tell. */
enum class PulseGapCause {
    HIDDEN_DISPLAY_SOURCE,
    NO_HEALTH_CONNECT_WRITER,
    WRITER_WITHOUT_HEART_RATE_EXPORT,
    EXPORTER_WITHOUT_RECENT_SAMPLE,
    UNKNOWN,
}

/**
 * Structured pulse-route evidence: where the last heart-rate sample came from,
 * which installed apps can write to Health Connect and which are read from the
 * PC through the hidden display. No numeric health value is carried.
 */
data class PulseRouteDiagnostics(
    val lastHeartRateApp: String? = null,
    val healthConnectWriters: List<HealthInstalledApp> = emptyList(),
    val hiddenDisplayApps: List<HealthInstalledApp> = emptyList(),
) {
    val lastHeartRateLabel: String?
        get() = (healthConnectWriters + hiddenDisplayApps)
            .firstOrNull { it.packageName == lastHeartRateApp }
            ?.label
}

/**
 * Pure pulse-route rules (WP-03B).
 *
 * A watch connects to its vendor app, never to IDUPI: heart rate reaches IDUPI
 * only when that app writes it to Health Connect. Huawei Health 17.x declares
 * Health Connect writes for steps, active calories and sleep only, and no heart
 * rate, so its watch data stays in HiHealth/Health Kit.
 */
object PulseRouteDiagnosis {

    private val NO_HEART_RATE_EXPORT = setOf("com.huawei.health", "com.hihonor.health")

    private val KNOWN_HEART_RATE_EXPORTERS = setOf(
        "com.sec.android.app.shealth",
        "com.mi.health",
        "com.xiaomi.wearable",
        "com.fitbit.FitbitMobile",
        "com.garmin.android.apps.connectmobile",
        "com.google.android.apps.fitness",
        "com.ouraring.oura",
        "fi.polar.polarflow",
    )

    fun exportFor(packageName: String?): HeartRateExport = when {
        packageName == null -> HeartRateExport.UNKNOWN
        packageName in NO_HEART_RATE_EXPORT -> HeartRateExport.DOES_NOT_EXPORT
        packageName in KNOWN_HEART_RATE_EXPORTERS -> HeartRateExport.EXPORTS
        else -> HeartRateExport.UNKNOWN
    }

    /** Splits one upload's installed apps into the two routes IDUPI can read. */
    fun from(
        lastHeartRateApp: String?,
        installedApps: List<HealthInstalledApp>,
    ): PulseRouteDiagnostics = PulseRouteDiagnostics(
        lastHeartRateApp = lastHeartRateApp,
        healthConnectWriters = installedApps.filter { it.route == HealthRoute.HEALTH_CONNECT.wire },
        hiddenDisplayApps = installedApps.filter { it.route == HealthRoute.HIDDEN_DISPLAY.wire },
    )

    /** Null keeps the generic copy: no evidence is not a cause. */
    fun cause(diagnostics: PulseRouteDiagnostics?): PulseGapCause? {
        if (diagnostics == null) return null
        val last = diagnostics.lastHeartRateApp
        if (diagnostics.hiddenDisplayApps.any { it.packageName == last }) {
            return PulseGapCause.HIDDEN_DISPLAY_SOURCE
        }
        if (diagnostics.healthConnectWriters.isEmpty()) {
            return if (diagnostics.hiddenDisplayApps.isNotEmpty()) {
                PulseGapCause.HIDDEN_DISPLAY_SOURCE
            } else {
                PulseGapCause.NO_HEALTH_CONNECT_WRITER
            }
        }
        if (exportFor(last) == HeartRateExport.DOES_NOT_EXPORT) {
            return PulseGapCause.WRITER_WITHOUT_HEART_RATE_EXPORT
        }
        if (diagnostics.healthConnectWriters.any { exportFor(it.packageName) == HeartRateExport.EXPORTS }) {
            return PulseGapCause.EXPORTER_WITHOUT_RECENT_SAMPLE
        }
        if (diagnostics.healthConnectWriters.all { exportFor(it.packageName) == HeartRateExport.DOES_NOT_EXPORT }) {
            return PulseGapCause.WRITER_WITHOUT_HEART_RATE_EXPORT
        }
        return PulseGapCause.UNKNOWN
    }
}

object HealthSourceDetection {

    const val MAX_INSTALLED_APPS = 40
    private const val MAX_LABEL_CHARS = 80

    private val PACKAGE_PATTERN = Regex("^[A-Za-z0-9_.]{1,120}$")

    fun build(
        catalogInstalled: List<KnownHealthApp>,
        originPackages: Collection<String>,
        labelFor: (String) -> String?,
    ): List<HealthInstalledApp> {
        val byPackage = LinkedHashMap<String, HealthInstalledApp>()

        for (app in catalogInstalled) {
            if (!isValidPackageName(app.packageName)) continue
            byPackage[app.packageName] = HealthInstalledApp(
                packageName = app.packageName,
                label = clipLabel(app.label, app.packageName),
                route = app.route.wire,
            )
        }

        for (origin in originPackages) {
            if (!isValidPackageName(origin)) continue
            if (byPackage.containsKey(origin)) continue
            val label = labelFor(origin)?.let { clipLabel(it, origin) } ?: origin
            byPackage[origin] = HealthInstalledApp(
                packageName = origin,
                label = label,
                route = HealthRoute.HEALTH_CONNECT.wire,
            )
        }

        return byPackage.values
            .sortedBy { it.packageName }
            .take(MAX_INSTALLED_APPS)
    }

    fun isValidPackageName(packageName: String): Boolean =
        PACKAGE_PATTERN.matches(packageName)

    private fun clipLabel(label: String?, fallback: String): String {
        val trimmed = label?.trim().orEmpty()
        return (trimmed.ifEmpty { fallback }).take(MAX_LABEL_CHARS)
    }
}
