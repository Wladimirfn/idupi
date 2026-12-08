package com.idupi.app.iducar.projection

import com.google.android.apps.auto.sdk.CarActivity
import com.google.android.apps.auto.sdk.CarActivityService

/**
 * Android Auto PROJECTION entry point (T2).
 *
 * Android Auto binds this service through the manifest categories
 * CATEGORY_PROJECTION / CATEGORY_PROJECTION_OEM, asks the SDK which
 * [CarActivity] to host and renders it on the car display. The service is
 * only enabled when the opt-in `local-libs/aauto.aar` was present at build
 * time; without it the manifest entry stays disabled.
 */
class IduCarProjectionService : CarActivityService() {

    override fun getCarActivity(): Class<out CarActivity> =
        IduCarProjectionActivity::class.java
}
