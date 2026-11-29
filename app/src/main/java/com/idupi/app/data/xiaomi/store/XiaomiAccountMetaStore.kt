package com.idupi.app.data.xiaomi.store

import android.content.Context

/**
 * Non-secret account metadata for Ajustes > Cuentas (T8): the last successful
 * import date, so the hub can show it without keeping any token, cookie or
 * session. The device and key stores remain the encrypted source of truth.
 */
class XiaomiAccountMetaStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun lastImportAtMillis(): Long? =
        prefs.getLong(KEY_LAST_IMPORT, 0L).takeIf { it > 0L }

    fun recordImport(atMillis: Long) {
        prefs.edit().putLong(KEY_LAST_IMPORT, atMillis).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val FILE_NAME = "idupi_xiaomi_account"
        const val KEY_LAST_IMPORT = "last_import_at"
    }
}
