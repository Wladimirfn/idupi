package com.idupi.app.data.xiaomi.miio

import android.content.Context
import com.idupi.app.data.xiaomi.home.XiaomiHomeCatalog

/**
 * Real wiring of [XiaomiDeviceCommands] for the phone executor. The spec cache
 * lives in `filesDir` and the device list in the encrypted Xiaomi store.
 */
object XiaomiPhoneBridge {

    fun create(context: Context): XiaomiDeviceCommands {
        val specs = MiotSpecRepository(context)
        val catalog = XiaomiHomeCatalog(context)
        return XiaomiDeviceCommands(
            stored = catalog::stored,
            controller = XiaomiDeviceController(specs),
            specs = specs,
        )
    }
}
