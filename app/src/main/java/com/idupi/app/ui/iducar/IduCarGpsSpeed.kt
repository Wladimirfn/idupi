package com.idupi.app.ui.iducar

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/** One phone GPS fix, reduced to what the speed estimate needs. */
internal data class IduCarGpsFix(
    val latitude: Double,
    val longitude: Double,
    val elapsedMillis: Long,
    val accuracyMeters: Float,
)

/**
 * Phone GPS speed for the cockpit. Until now nothing fed the speed signal, so
 * the driving scene and the driving restrictions never saw the car move.
 */
internal object IduCarGpsSpeedPolicy {

    /** Without a fix for this long the speed is unknown again. */
    const val STALE_MILLIS = 5_000L
    const val MAX_KMH = 250f
    private const val MIN_INTERVAL_MILLIS = 500L
    private const val MAX_INTERVAL_MILLIS = 10_000L

    /**
     * The chip's own speed when it reports one. Otherwise the speed between
     * two fixes; a move inside both fixes' accuracy is jitter and counts as
     * standing still, so a parked car never "drives".
     */
    fun speedKmh(reportedMps: Float?, previous: IduCarGpsFix?, current: IduCarGpsFix): Float? {
        if (reportedMps != null && reportedMps.isFinite() && reportedMps >= 0f) {
            return (reportedMps * 3.6f).coerceAtMost(MAX_KMH)
        }
        if (previous == null) return null
        val interval = current.elapsedMillis - previous.elapsedMillis
        if (interval < MIN_INTERVAL_MILLIS || interval > MAX_INTERVAL_MILLIS) return null
        val distance = IduCarMiniMapPolicy.distanceMeters(
            previous.latitude,
            previous.longitude,
            current.latitude,
            current.longitude,
        )
        if (distance <= previous.accuracyMeters + current.accuracyMeters) return 0f
        val kmh = (distance / (interval / 1000.0) * 3.6).toFloat()
        return kmh.takeIf { it <= MAX_KMH }
    }

    fun isStale(lastFixElapsedMillis: Long?, nowElapsedMillis: Long): Boolean =
        lastFixElapsedMillis == null || nowElapsedMillis - lastFixElapsedMillis > STALE_MILLIS
}

/**
 * Follows the phone GPS while the cockpit is on screen and reports the speed
 * (null when unknown) and each position. Does nothing without fine location.
 */
@SuppressLint("MissingPermission")
@Composable
internal fun IduCarGpsSpeedFeed(
    permissionKey: Any?,
    onSpeedKmh: (Float?) -> Unit,
    onLocation: (Double, Double) -> Unit,
) {
    val context = LocalContext.current
    val speedCallback = rememberUpdatedState(onSpeedKmh)
    val locationCallback = rememberUpdatedState(onLocation)
    val lastFix = remember { arrayOfNulls<IduCarGpsFix>(1) }
    // When the last fix arrived, on this device's clock. A fix's own timestamp
    // can lag (test providers, batched chips) and must not decide staleness.
    val lastReceived = remember { LongArray(1) { -1L } }

    DisposableEffect(context, permissionKey) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val manager = context.getSystemService(LocationManager::class.java)
        if (!granted || manager == null) return@DisposableEffect onDispose { }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val fix = IduCarGpsFix(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    elapsedMillis = (location.elapsedRealtimeNanos / 1_000_000L)
                        .takeIf { it > 0L } ?: SystemClock.elapsedRealtime(),
                    accuracyMeters = if (location.hasAccuracy()) location.accuracy else 0f,
                )
                val speed = IduCarGpsSpeedPolicy.speedKmh(
                    reportedMps = if (location.hasSpeed()) location.speed else null,
                    previous = lastFix[0],
                    current = fix,
                )
                lastFix[0] = fix
                lastReceived[0] = SystemClock.elapsedRealtime()
                // A fix without a usable estimate keeps the last speed; only
                // the staleness check below turns it into "unknown". Publishing
                // null here made the scene flip between driving and parked.
                if (speed != null) speedCallback.value(speed)
                locationCallback.value(location.latitude, location.longitude)
            }

            override fun onProviderEnabled(provider: String) = Unit

            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
        }
        onDispose {
            runCatching { manager.removeUpdates(listener) }
            lastFix[0] = null
            lastReceived[0] = -1L
            speedCallback.value(null)
        }
    }

    // Fixes stop arriving in tunnels and garages: the speed is unknown then,
    // not frozen at the last value.
    LaunchedEffect(Unit) {
        var reportedStale = false
        while (true) {
            delay(1_000L)
            val received = lastReceived[0].takeIf { it >= 0L }
            val stale = IduCarGpsSpeedPolicy.isStale(received, SystemClock.elapsedRealtime())
            if (stale && !reportedStale) speedCallback.value(null)
            reportedStale = stale
        }
    }
}
