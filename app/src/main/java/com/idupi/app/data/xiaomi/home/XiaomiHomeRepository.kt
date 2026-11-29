package com.idupi.app.data.xiaomi.home

import android.content.Context
import com.idupi.app.data.xiaomi.miio.MiotSpecRepository
import com.idupi.app.data.xiaomi.miio.XiaomiDeviceController
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice

/**
 * Hogar's view of the imported Xiaomi devices: encrypted store, spec cache and
 * one controller (which keeps the miIO session per device).
 */
class XiaomiHomeRepository private constructor(context: Context) {

    private val catalog = XiaomiHomeCatalog(context)
    private val specs = MiotSpecRepository(context)
    val controller = XiaomiDeviceController(specs)

    fun storedFor(deviceId: String): XiaomiStoredDevice? = catalog.storedForLanId(deviceId)

    fun lanDevices() = catalog.lanDevices()

    companion object {
        @Volatile
        private var instance: XiaomiHomeRepository? = null

        fun get(context: Context): XiaomiHomeRepository {
            instance?.let { return it }
            synchronized(LOCK) {
                instance?.let { return it }
                return XiaomiHomeRepository(context.applicationContext).also { instance = it }
            }
        }

        private val LOCK = Any()
    }
}
