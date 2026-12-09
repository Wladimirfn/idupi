package com.idupi.app.car.home

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import com.idupi.app.BuildConfig

/**
 * Android Auto entry point of the Google Play edition: an IoT app built only
 * with Car App Library templates. Rules: docs/ANDROID_AUTO_RULES.md.
 */
class CarHomeService : CarAppService() {

    override fun createHostValidator(): HostValidator =
        if (BuildConfig.DEBUG) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen =
            CarHomeListScreen(carContext, DeviceCarHomeGateway(carContext))
    }
}
