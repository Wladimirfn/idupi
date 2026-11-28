package com.idupi.app.data.notification

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.install.DeliverySavedStore
import com.idupi.app.data.install.DeliveryViewIntents
import com.idupi.app.data.install.MediaStoreDeliveryFileSaver
import com.idupi.app.domain.model.DeliveryInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * "Guardar y abrir" from the delivery notice (deliveries-everything T2).
 *
 * The save downloads, verifies and publishes the file in Downloads/IDUPI. An
 * activity start from the background is restricted on Android 10+, so the
 * receiver opens it only when IDUPI already has a visible activity; otherwise
 * it posts the "Listo: <name>" follow-up whose tap opens the file.
 */
class DeliverySaveAndOpenReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val delivery = deliveryFrom(intent) ?: return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                IduPiClientProvider.configureFromStorage(appContext)
                val saver = MediaStoreDeliveryFileSaver(
                    appContext,
                    download = { id -> IduPiClientProvider.client.downloadDelivery(id) },
                )
                val uri = saver.save(delivery) { }
                DeliverySavedStore(appContext).save(delivery.id, uri)
                val notifications = DeliveryNotifications(appContext)
                if (isAppForeground(appContext) && tryOpen(appContext, uri, delivery)) {
                    notifications.cancel(delivery.id)
                } else {
                    notifications.showReadyToOpen(delivery, uri)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "save-and-open failed: ${error.javaClass.simpleName}")
                runCatching {
                    DeliveryNotifications(appContext).showSaveFailed(
                        delivery,
                        error.localizedMessage ?: "No se pudo guardar el archivo",
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun tryOpen(context: Context, uri: String, delivery: DeliveryInfo): Boolean = try {
        context.startActivity(
            DeliveryViewIntents.view(uri, delivery.mimeType)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (error: Exception) {
        Log.w(TAG, "could not open saved file: ${error.javaClass.simpleName}")
        false
    }

    /** Only a visible activity makes a background activity start legitimate. */
    private fun isAppForeground(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }.getOrDefault(false)

    private fun deliveryFrom(intent: Intent?): DeliveryInfo? {
        val id = intent?.getStringExtra(EXTRA_DELIVERY_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return DeliveryInfo(
            id = id,
            name = intent.getStringExtra(EXTRA_DELIVERY_NAME).orEmpty(),
            size = intent.getLongExtra(EXTRA_DELIVERY_SIZE, 0L),
            sha256 = intent.getStringExtra(EXTRA_DELIVERY_SHA256).orEmpty(),
            sourcePath = "",
            createdAt = null,
            kind = DeliveryInfo.KIND_FILE,
            mimeType = intent.getStringExtra(EXTRA_DELIVERY_MIME).orEmpty(),
        )
    }

    companion object {
        private const val TAG = "DeliverySaveOpen"

        const val EXTRA_DELIVERY_ID = "com.idupi.app.extra.DELIVERY_ID"
        const val EXTRA_DELIVERY_NAME = "com.idupi.app.extra.DELIVERY_NAME"
        const val EXTRA_DELIVERY_SIZE = "com.idupi.app.extra.DELIVERY_SIZE"
        const val EXTRA_DELIVERY_SHA256 = "com.idupi.app.extra.DELIVERY_SHA256"
        const val EXTRA_DELIVERY_MIME = "com.idupi.app.extra.DELIVERY_MIME"
    }
}
