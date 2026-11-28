package com.idupi.app.data.lan.care

import kotlinx.serialization.Serializable

/** Platform a care option belongs to. */
enum class CarePlatform(val wire: String) {
    LG("lg-webos"),
    GOOGLE_TV("android-tv"),
    SAMSUNG("samsung-tizen"),
    ROKU("roku"),
    ;
}

enum class CareRisk(val wire: String, val label: String) {
    LOW("low", "Bajo"),
    MEDIUM("medium", "Medio"),
    HIGH("high", "Alto"),
}

enum class CareNeed(val wire: String, val label: String) {
    NONE("none", "Sin pasos"),
    TV_STEPS("tv-steps", "Con el control de la TV"),
    ADB_PAIRING("adb-pairing", "Activar adb"),
    DEV_MODE("dev-mode", "Modo desarrollador"),
    ROOT("root", "Root"),
}

/** How an option is applied, which also drives what revert can do. */
enum class CareMethod {
    SSAP,
    LUNA,
    ADB,
    GUIDED,
    READ_ONLY,
}

/**
 * One ranked care option (home-control T6/T7). The owner rule is binding:
 * unofficial/community paths are options with risk and a revert step, never
 * hidden. [settings] and [packages] are the fixed payload the catalog allows;
 * nothing here is user-supplied.
 */
data class CareOption(
    val key: String,
    val platform: CarePlatform,
    val goal: String,
    val risk: CareRisk,
    val reversible: Boolean,
    val need: CareNeed,
    val title: String,
    val what: String,
    val whyYes: String,
    val whyNo: String,
    val revert: String,
    val steps: String,
    val method: CareMethod,
    val settingsCategory: String? = null,
    val settings: Map<String, String> = emptyMap(),
    val packages: List<String> = emptyList(),
)

/** One care execution answer; [text] is what the owner/agent reads. */
data class CareResult(val ok: Boolean, val text: String)

/** A stored value to write back on revert. */
@Serializable
data class CareRecord(
    val deviceId: String,
    val key: String,
    val setting: String,
    val original: String?,
    val appliedAt: Long,
    val method: String,
)

/** An adb target persisted for an Android TV. */
@Serializable
data class AdbTarget(
    val host: String,
    val port: Int,
)

/** One planned write of a revert. */
data class RevertWrite(
    val key: String,
    val setting: String,
    val value: String?,
)
