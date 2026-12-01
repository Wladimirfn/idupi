package com.idupi.app.data.inbox.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlin.math.roundToInt

/** Snapshot of real handset AI capability, independent of OEM/Google whitelists. */
data class DeviceAiHardware(
    val sdkInt: Int,
    val is64BitArm: Boolean,
    val totalRamBytes: Long,
    val socModel: String = "",
)

/**
 * Pure hardware-gating policy for local LiteRT-LM inference (Phase 2).
 *
 * Ensures only genuinely capable phones (64-bit ARM, Android 11+, >= 6 GB class
 * RAM) offer downloadable local LLMs, while lower-end handsets cleanly remain
 * UNAVAILABLE with zero RAM pressure or wasted storage.
 */
object OnDeviceHardwarePolicy {

    const val MIN_SDK_LITERT = 30

    /**
     * Physical 6 GB RAM phones typically report ~5.4–5.8 GiB usable kernel RAM
     * in ActivityManager.MemoryInfo.totalMem, whereas 4 GB phones report <= 3.9 GiB.
     */
    const val MIN_RAM_BYTES_LITERT = 5_200_000_000L
    const val MIN_RAM_BYTES_8GB_CLASS = 7_000_000_000L
    const val MIN_RAM_BYTES_10GB_CLASS = 9_200_000_000L

    /** Extra free flash required beyond the model file for LiteRT compilation cache. */
    const val STORAGE_HEADROOM_BYTES = 300L * 1024L * 1024L

    fun isLiteRtCapable(hw: DeviceAiHardware): Boolean =
        hw.sdkInt >= MIN_SDK_LITERT &&
            hw.is64BitArm &&
            hw.totalRamBytes >= MIN_RAM_BYTES_LITERT

    fun hasEnoughRamForPreset(hw: DeviceAiHardware, preset: OnDeviceAiModelPreset): Boolean {
        val required = when {
            preset.minRamGb >= 10 -> MIN_RAM_BYTES_10GB_CLASS
            preset.minRamGb >= 8 -> MIN_RAM_BYTES_8GB_CLASS
            else -> MIN_RAM_BYTES_LITERT
        }
        return hw.totalRamBytes >= required
    }

    fun hasEnoughStorage(usableFreeBytes: Long, preset: OnDeviceAiModelPreset): Boolean =
        usableFreeBytes >= preset.expectedBytes + STORAGE_HEADROOM_BYTES

    fun formatHardwareSummary(hw: DeviceAiHardware): String {
        val ramGb = (hw.totalRamBytes / 1_000_000_000.0).roundToInt().coerceAtLeast(1)
        val soc = hw.socModel.trim()
        return if (soc.isNotEmpty() && !soc.equals("unknown", ignoreCase = true)) {
            "$soc · $ramGb GB RAM"
        } else {
            "${if (hw.is64BitArm) "arm64" else "32-bit"} · $ramGb GB RAM"
        }
    }

    fun readDeviceHardware(context: Context): DeviceAiHardware {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val totalRam = runCatching {
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem
        }.getOrDefault(0L)
        val is64BitArm = Build.SUPPORTED_64_BIT_ABIS.any {
            it.contains("arm64", ignoreCase = true)
        }
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else {
            ""
        }
        return DeviceAiHardware(
            sdkInt = Build.VERSION.SDK_INT,
            is64BitArm = is64BitArm,
            totalRamBytes = totalRam,
            socModel = soc,
        )
    }
}
