package com.idupi.app.data.lan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Permission helpers for LAN discovery (lan-devices T1).
 *
 * Android 13+ gates NsdManager mDNS discovery behind NEARBY_WIFI_DEVICES; the
 * manifest declares it with `neverForLocation`, so no location permission is
 * ever requested. SSDP keeps working without it, which is why a denied
 * permission degrades the scan instead of disabling the whole feature.
 */
object LanPermissions {

    val NEARBY_WIFI_DEVICES: String = Manifest.permission.NEARBY_WIFI_DEVICES

    fun needsNearbyPermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun hasNearby(context: Context): Boolean =
        !needsNearbyPermission() ||
            ContextCompat.checkSelfPermission(context, NEARBY_WIFI_DEVICES) ==
            PackageManager.PERMISSION_GRANTED
}
