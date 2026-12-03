package com.idupi.app.data.vehicle.obd

/** Failure classes shown by the phone card and the cockpit tag. */
enum class ObdErrorKind(val retryable: Boolean) {
    /** Bluetooth is off or the device has no adapter. */
    BLUETOOTH_OFF(retryable = true),

    /** BLUETOOTH_CONNECT was not granted (Android 12+). */
    NO_PERMISSION(retryable = false),

    /** The configured MAC is not in the bonded device list. */
    NOT_PAIRED(retryable = false),

    /** The SPP socket could not be opened (adapter off, out of range, busy). */
    ADAPTER_UNREACHABLE(retryable = true),

    /** The adapter is reachable but ATZ/ATI never answered. */
    ADAPTER_SILENT(retryable = true),

    /** The adapter answered, but the car did not answer 0100. */
    CAR_SILENT(retryable = true),

    /** A working session dropped (socket read/write failure). */
    CONNECTION_LOST(retryable = true),
}

/**
 * Retry schedule while the owner keeps OBD enabled: 8 s for the first five
 * attempts, then 15, 30 and 60 s forever. Non-retryable kinds stop.
 */
object ObdRetryPolicy {

    fun retryDelayMs(kind: ObdErrorKind, attempt: Int): Long? {
        if (!kind.retryable) return null
        return when (attempt.coerceAtLeast(1)) {
            in 1..5 -> 8_000L
            6 -> 15_000L
            7 -> 30_000L
            else -> 60_000L
        }
    }
}

/** Live adapter state for the phone card and the cockpit badge. */
sealed interface ObdState {
    data object Off : ObdState
    data object Connecting : ObdState
    data class On(val adapterVersion: String, val protocol: String) : ObdState
    data class Error(val kind: ObdErrorKind) : ObdState
}

/** One bonded Bluetooth device, name + MAC, for the phone picker. */
data class ObdBondedDevice(
    val name: String,
    val address: String,
)
