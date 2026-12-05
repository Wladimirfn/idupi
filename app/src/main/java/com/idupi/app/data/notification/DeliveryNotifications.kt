package com.idupi.app.data.notification

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.idupi.app.MainActivity
import com.idupi.app.data.install.DeliveryViewIntents
import com.idupi.app.domain.model.DeliveryInfo

/**
 * "Llegó algo nuevo" notifications on their own channel, so the owner can mute
 * deliveries without muting supervisor alerts.
 *
 * Tapping opens [MainActivity] with [EXTRA_OPEN_DELIVERIES]; MainActivity
 * forwards it to the navigation state, which lands on the Entregas screen.
 * A non-APK delivery also offers "Guardar y abrir".
 */
class DeliveryNotifications(private val context: Context) {

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createChannel()
    }

    /**
     * `POST_NOTIFICATIONS` is a runtime permission on API 33+, and the user
     * may also have turned the channel off entirely. Deliveries still appear
     * in the list when posting is unavailable; only the ping is skipped.
     */
    fun canPost(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun show(delivery: DeliveryInfo) {
        if (!canPost()) return
        val builder = NotificationCompat.Builder(
            context,
            IduPiWaterDropSound.channelId(CHANNEL_ID),
        )
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Llegó algo nuevo")
            .setContentText(delivery.name)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openDeliveriesIntent(delivery.id.hashCode()))
        if (!delivery.isApk) {
            builder.addAction(saveAndOpenAction(delivery))
        }
        runCatching { notificationManager.notify(delivery.id.hashCode(), builder.build()) }
    }

    /**
     * The background save finished but Android may not allow starting the
     * viewer from the background. This follow-up keeps the file one tap away.
     */
    fun showReadyToOpen(delivery: DeliveryInfo, contentUri: String) {
        if (!canPost()) return
        val view = DeliveryViewIntents.view(contentUri, delivery.mimeType)
        val chooser = Intent.createChooser(view, "Abrir con")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pendingIntent = PendingIntent.getActivity(
            context,
            delivery.id.hashCode() xor READY_REQUEST_XOR,
            chooser,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(
            context,
            IduPiWaterDropSound.channelId(CHANNEL_ID),
        )
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Listo: ${delivery.name}")
            .setContentText("Toca para abrir")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        runCatching { notificationManager.notify(delivery.id.hashCode(), notification) }
    }

    /** The save from the notice failed; tapping still opens the list. */
    fun showSaveFailed(delivery: DeliveryInfo, message: String) {
        if (!canPost()) return
        val notification = NotificationCompat.Builder(
            context,
            IduPiWaterDropSound.channelId(CHANNEL_ID),
        )
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("No se pudo guardar")
            .setContentText(delivery.name)
            .setStyle(NotificationCompat.BigTextStyle().bigText(delivery.name + ". " + message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openDeliveriesIntent(delivery.id.hashCode()))
            .build()
        runCatching { notificationManager.notify(delivery.id.hashCode(), notification) }
    }

    fun cancel(deliveryId: String) {
        runCatching { notificationManager.cancel(deliveryId.hashCode()) }
    }

    private fun openDeliveriesIntent(requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_DELIVERIES, true)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** "Guardar y abrir" runs in [DeliverySaveAndOpenReceiver]. */
    private fun saveAndOpenAction(delivery: DeliveryInfo): NotificationCompat.Action {
        val intent = Intent(context, DeliverySaveAndOpenReceiver::class.java).apply {
            putExtra(DeliverySaveAndOpenReceiver.EXTRA_DELIVERY_ID, delivery.id)
            putExtra(DeliverySaveAndOpenReceiver.EXTRA_DELIVERY_NAME, delivery.name)
            putExtra(DeliverySaveAndOpenReceiver.EXTRA_DELIVERY_SIZE, delivery.size)
            putExtra(DeliverySaveAndOpenReceiver.EXTRA_DELIVERY_SHA256, delivery.sha256)
            putExtra(DeliverySaveAndOpenReceiver.EXTRA_DELIVERY_MIME, delivery.mimeType)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            delivery.id.hashCode() xor SAVE_REQUEST_XOR,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.stat_sys_download_done,
            "Guardar y abrir",
            pendingIntent
        ).build()
    }

    private fun createChannel() {
        IduPiWaterDropSound.ensureChannels(
            context = context,
            baseId = CHANNEL_ID,
            name = CHANNEL_NAME,
            importance = NotificationManager.IMPORTANCE_DEFAULT,
            description = "Archivos enviados desde la PC con idupi-push",
        )
    }

    companion object {
        const val CHANNEL_ID = "idupi_deliveries"
        const val CHANNEL_NAME = "Entregas de la PC"

        /** Boolean extra MainActivity turns into "open the Entregas screen". */
        const val EXTRA_OPEN_DELIVERIES = "com.idupi.app.extra.OPEN_DELIVERIES"

        private const val READY_REQUEST_XOR = 0x2A2A
        private const val SAVE_REQUEST_XOR = 0x5A5A
    }
}
