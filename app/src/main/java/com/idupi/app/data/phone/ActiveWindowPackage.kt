package com.idupi.app.data.phone

/**
 * Package of the app the accessibility service sees in front (agent direct
 * actions T1).
 *
 * The accessibility service updates it from `rootInActiveWindow` (or the
 * focused application window) on every window change; the status collector
 * reads it as the preferred foreground source. Process-wide because the
 * status reporter and the service live in the same process but not in the same
 * object graph. Null means "the service does not know" and the collector falls
 * back to the window tracker and UsageStats.
 */
object ActiveWindowPackage {

    @Volatile
    private var packageName: String? = null

    fun update(value: String?) {
        packageName = value?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun current(): String? = packageName
}
