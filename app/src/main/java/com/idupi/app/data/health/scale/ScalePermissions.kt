package com.idupi.app.data.health.scale

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Bluetooth permissions for the S200 listen flow (polish round T6).
 *
 * Android 12+ uses the nearby-devices permissions; the scan request is
 * `neverForLocation`, so no location group is involved. Android 10-11 still
 * gates BLE scans behind fine location, so that is what they request.
 */
object ScalePermissions {

    fun required(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun granted(context: Context): Boolean = required().all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun deniedMessage(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        "IDUPI necesita permiso para buscar dispositivos Bluetooth cercanos."
    } else {
        "IDUPI necesita permiso de ubicación para buscar dispositivos Bluetooth."
    }
}
