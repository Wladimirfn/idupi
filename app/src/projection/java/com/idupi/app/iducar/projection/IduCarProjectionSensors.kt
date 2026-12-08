package com.idupi.app.iducar.projection

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.support.car.Car
import android.support.car.CarConnectionCallback
import android.support.car.hardware.CarSensorEvent
import android.support.car.hardware.CarSensorManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.idupi.app.ui.iducar.IduCarCockpitHost
import com.idupi.app.ui.iducar.IduCarGear

/**
 * Driving signals for the projected cockpit (T4b).
 *
 * The bundled 2019 support-car library connects to the Android Auto host on
 * non-automotive devices (`android.support.car.Car` loads
 * `com.google.android.apps.auto.sdk.service.CarServiceLoaderGms`), so the same
 * typed [CarSensorManager] used by embedded car apps works here. Speed comes
 * in metres per second and is converted to km/h.
 *
 * When the car exposes no usable sensor (DHU without vehicle data, permission
 * denied, host not connected), a GPS speed fallback runs only if
 * ACCESS_FINE_LOCATION is ALREADY granted. The car screen never asks for it.
 */
internal class IduCarProjectionSensors(
    private val context: Context,
    private val host: IduCarCockpitHost,
) {

    private var car: Car? = null
    private var sensorManager: CarSensorManager? = null
    private var gpsManager: LocationManager? = null
    private var gpsListener: LocationListener? = null

    private val sensorListener = object : CarSensorManager.OnSensorChangedListener {
        override fun onSensorChanged(manager: CarSensorManager, event: CarSensorEvent) {
            handleSensorEvent(event)
        }
    }

    fun start() {
        startGpsFallback()
        connectCar()
    }

    /** Re-checks location permission when the car surface comes back to the foreground. */
    fun onResume() {
        if (gpsManager == null) startGpsFallback()
    }

    /** While-in-use location only: stop GPS updates as soon as the surface pauses. */
    fun onPause() {
        stopGpsFallback()
    }

    fun stop() {
        runCatching { sensorManager?.removeListener(sensorListener) }
        sensorManager = null
        runCatching { car?.disconnect() }
        car = null
        stopGpsFallback()
    }

    private fun stopGpsFallback() {
        runCatching {
            val manager = gpsManager
            val listener = gpsListener
            if (manager != null && listener != null) manager.removeUpdates(listener)
        }
        gpsManager = null
        gpsListener = null
    }

    private fun connectCar() {
        runCatching {
            val created = Car.createCar(
                context,
                object : CarConnectionCallback() {
                    override fun onConnected(car: Car) {
                        attachSensors(car)
                    }

                    override fun onDisconnected(car: Car) {
                        sensorManager = null
                    }
                },
            )
            if (created == null) {
                Log.i(TAG, "car sensor API unavailable; driving state uses GPS only")
                return
            }
            car = created
            created.connect()
        }.onFailure {
            Log.w(TAG, "car sensor connection failed; driving state uses GPS only", it)
        }
    }

    private fun attachSensors(car: Car) {
        runCatching {
            val manager = car.getCarManager(CarSensorManager::class.java) ?: return
            sensorManager = manager
            val supported = runCatching { manager.supportedSensors?.toList() }.getOrNull()
            Log.i(TAG, "car reports supported sensors: $supported")
            SENSOR_TYPES.forEach { sensorType ->
                runCatching {
                    if (!manager.isSensorSupported(sensorType)) {
                        Log.i(TAG, "car sensor $sensorType not supported by this head unit")
                        return@runCatching
                    }
                    registerWithAcceptedRate(manager, sensorType)
                    manager.getLatestSensorEvent(sensorType)?.let(::handleSensorEvent)
                }.onFailure {
                    Log.w(TAG, "car sensor $sensorType unavailable", it)
                }
            }
        }.onFailure {
            Log.w(TAG, "car sensor manager unavailable", it)
        }
    }

    /**
     * The projection host rejects some rates per sensor ("Illegal sensor rate 2"
     * for NIGHT on the DHU), so try the slower rates first and fall back.
     */
    private fun registerWithAcceptedRate(manager: CarSensorManager, sensorType: Int) {
        var lastError: Throwable? = null
        for (rate in RATE_PREFERENCE) {
            try {
                if (manager.addListener(sensorListener, sensorType, rate)) {
                    Log.i(TAG, "car sensor $sensorType registered at rate $rate")
                    return
                }
            } catch (e: IllegalArgumentException) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("no accepted rate for sensor $sensorType")
    }

    private fun handleSensorEvent(event: CarSensorEvent) {
        runCatching {
            when (event.sensorType) {
                CarSensorManager.SENSOR_TYPE_PARKING_BRAKE ->
                    host.updateParkingBrake(event.parkingBrakeData?.isEngaged)

                CarSensorManager.SENSOR_TYPE_GEAR ->
                    host.updateGear(mapGear(event.gearData?.gear))

                CarSensorManager.SENSOR_TYPE_CAR_SPEED ->
                    host.updateCarSpeedKmh(event.carSpeedData?.carSpeed?.times(MPS_TO_KMH))

                CarSensorManager.SENSOR_TYPE_NIGHT ->
                    host.setCarNightMode(event.nightData?.isNightMode)

                CarSensorManager.SENSOR_TYPE_DRIVING_STATUS ->
                    host.updateDriveRestrictions(event.drivingStatusData?.status)
            }
        }.onFailure {
            Log.w(TAG, "could not read car sensor event ${event.sensorType}", it)
        }
    }

    private fun mapGear(gear: Int?): IduCarGear = when (gear) {
        CarSensorEvent.GEAR_PARK -> IduCarGear.PARK
        CarSensorEvent.GEAR_REVERSE -> IduCarGear.REVERSE
        CarSensorEvent.GEAR_NEUTRAL -> IduCarGear.NEUTRAL
        CarSensorEvent.GEAR_DRIVE,
        CarSensorEvent.GEAR_FIRST,
        CarSensorEvent.GEAR_SECOND,
        CarSensorEvent.GEAR_THIRD,
        CarSensorEvent.GEAR_FOURTH,
        CarSensorEvent.GEAR_FIFTH,
        CarSensorEvent.GEAR_SIXTH,
        CarSensorEvent.GEAR_SEVENTH,
        CarSensorEvent.GEAR_EIGHTH,
        CarSensorEvent.GEAR_NINTH,
        CarSensorEvent.GEAR_TENTH -> IduCarGear.DRIVE

        null -> IduCarGear.UNKNOWN
        else -> IduCarGear.OTHER
    }

    @SuppressLint("MissingPermission")
    private fun startGpsFallback() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        host.setGpsSpeedPermissionGranted(granted)
        if (!granted) {
            Log.i(TAG, "ACCESS_FINE_LOCATION not granted; no GPS speed fallback")
            return
        }
        runCatching {
            val manager = context.getSystemService(LocationManager::class.java) ?: return
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    // Same fix feeds the speed fallback and AUTO sunrise/sunset.
                    host.updateLastLocation(location.latitude, location.longitude)
                    host.updateGpsSpeedKmh(
                        if (location.hasSpeed()) location.speed * MPS_TO_KMH else null,
                    )
                }

                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1_000L,
                0f,
                listener,
                Looper.getMainLooper(),
            )
            gpsManager = manager
            gpsListener = listener
        }.onFailure {
            Log.w(TAG, "GPS speed fallback unavailable", it)
        }
    }

    private companion object {
        private const val TAG = "IduCarSensors"
        private const val MPS_TO_KMH = 3.6f
        private val SENSOR_TYPES = intArrayOf(
            CarSensorManager.SENSOR_TYPE_PARKING_BRAKE,
            CarSensorManager.SENSOR_TYPE_GEAR,
            CarSensorManager.SENSOR_TYPE_CAR_SPEED,
            CarSensorManager.SENSOR_TYPE_NIGHT,
            CarSensorManager.SENSOR_TYPE_DRIVING_STATUS,
        )
        private val RATE_PREFERENCE = intArrayOf(
            CarSensorManager.SENSOR_RATE_NORMAL,
            CarSensorManager.SENSOR_RATE_UI,
            CarSensorManager.SENSOR_RATE_FAST,
            CarSensorManager.SENSOR_RATE_FASTEST,
        )
    }
}
