package com.idupi.app.data.edition

import com.idupi.app.BuildConfig

/**
 * What this build may offer. The Google Play edition ships without the
 * components Play policy forbids (its manifest overlay removes them), so the
 * shared UI and startup code ask here before pointing at one.
 *
 * Fixed at build time on purpose: a runtime or server switch that brought a
 * removed feature back would break Play's deceptive behavior policy. Rules:
 * docs/ANDROID_AUTO_RULES.md.
 */
object EditionFeatures {

    private val personal: Boolean = !BuildConfig.PLAY_EDITION

    /** Accessibility phone agent, floating bubble and assistant key. */
    val phoneControl: Boolean = personal

    /** In-app adb, the shell helper and everything that runs through it. */
    val phoneShell: Boolean = personal

    /** adb against the owner's Google TV from Hogar > Cuidar. */
    val networkAdb: Boolean = personal

    /** Installing APK deliveries from the app. Saving and sharing stay. */
    val apkInstall: Boolean = personal

    /** IDUCar cockpit, projection, bridge, car cards and car voice. */
    val iduCar: Boolean = personal
}
