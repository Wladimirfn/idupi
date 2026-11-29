package com.idupi.app.data.install

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/**
 * "Does this saved content URI still open?" — injectable so the persistence
 * rule can be tested on the JVM.
 */
fun interface DeliveryUriExists {
    fun exists(uri: String): Boolean
}

/**
 * Pure saved-file lookup (deliveries-everything T2): a remembered URI only
 * counts while it still resolves. A file the owner deleted from Downloads must
 * bring the row back to "Guardar" instead of an "Abrir" that fails.
 */
object DeliverySavedLookup {

    fun openable(savedUri: String?, exists: (String) -> Boolean): String? =
        savedUri?.takeIf { it.isNotBlank() }?.takeIf(exists)
}

/** Persisted "delivery -> saved content URI" state, small and testable. */
interface DeliverySavedState {

    fun savedUri(deliveryId: String): String?

    fun isOpenable(deliveryId: String): Boolean

    fun save(deliveryId: String, uri: String)

    fun forget(deliveryId: String)
}

/**
 * SharedPreferences-backed saved files; the URI is re-checked against
 * [DeliveryUriExists] before the row may show "Abrir".
 */
class DeliverySavedStore(
    context: Context,
    private val uriExists: DeliveryUriExists = ContentResolverDeliveryUriExists(context),
) : DeliverySavedState {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun savedUri(deliveryId: String): String? =
        if (deliveryId.isBlank()) null else preferences.getString(key(deliveryId), null)

    override fun isOpenable(deliveryId: String): Boolean =
        DeliverySavedLookup.openable(savedUri(deliveryId)) { uriExists.exists(it) } != null

    override fun save(deliveryId: String, uri: String) {
        if (deliveryId.isBlank() || uri.isBlank()) return
        preferences.edit().putString(key(deliveryId), uri).apply()
    }

    override fun forget(deliveryId: String) {
        if (deliveryId.isBlank()) return
        preferences.edit().remove(key(deliveryId)).apply()
    }

    private fun key(deliveryId: String): String = "delivery_$deliveryId"

    private companion object {
        const val PREFERENCES_NAME = "idupi_delivery_saved"
    }
}

/** ContentResolver existence check for a saved MediaStore URI. */
class ContentResolverDeliveryUriExists(context: Context) : DeliveryUriExists {

    private val resolver = context.applicationContext.contentResolver

    override fun exists(uri: String): Boolean = runCatching {
        val parsed = Uri.parse(uri)
        resolver.query(
            parsed,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> cursor.moveToFirst() } ?: false
    }.getOrDefault(false)
}
