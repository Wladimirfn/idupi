package com.idupi.app.data.vehicle

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.idupi.app.R
import com.idupi.app.ui.iducar.IduCarActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Listens for Bluetooth ACL connections to the owner's configured vehicle and
 * posts a driving-safe quick-launch notification to open IDUCar with one tap.
 */
class VehicleBluetoothReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return

        val hasBtConnect = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        val deviceName = if (hasBtConnect) {
            runCatching { device.name }.getOrNull()
        } else {
            null
        } ?: return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val state = VehicleGarageProvider.get(appContext).ensureLoaded()
                val vehicle = state.activeVehicle ?: return@launch
                if (!state.iduCarConfig.autoNotifyOnCarBluetooth) return@launch
                if (!VehicleMaintenancePolicy.matchesCarBluetooth(deviceName, vehicle)) return@launch
                Log.i(TAG, "car bluetooth connected for vehicle=${vehicle.id}")
                postLaunchNotification(appContext, vehicle)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun postLaunchNotification(context: Context, vehicle: VehicleProfile) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID) == null
        ) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "IDUCar · Conexión de vehículo",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Ofrece abrir IDUCar al conectar el Bluetooth de tu vehículo."
            }
            manager.createNotificationChannel(channel)
        }
        val launchIntent = Intent(context, IduCarActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.idupi_mark)
            .setContentTitle("Conectado a ${vehicle.displayTitle}")
            .setContentText("Toca para abrir IDUCar en modo manejo.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private companion object {
        const val TAG = "IdupiVehicleBT"
        const val CHANNEL_ID = "idupi_iducar_bluetooth"
        const val NOTIFICATION_ID = 94_250
    }
}
