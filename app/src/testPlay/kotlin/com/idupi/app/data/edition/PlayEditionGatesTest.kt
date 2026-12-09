package com.idupi.app.data.edition

import com.idupi.app.data.lan.care.CareCatalog
import com.idupi.app.data.lan.care.CareMethod
import com.idupi.app.data.lan.care.CareNeed
import com.idupi.app.ui.screens.settings.SettingsRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Google Play build really offers, with its own build flags. */
class PlayEditionGatesTest {

    @Test
    fun `every restricted feature is off`() {
        assertFalse(EditionFeatures.phoneControl)
        assertFalse(EditionFeatures.phoneShell)
        assertFalse(EditionFeatures.networkAdb)
        assertFalse(EditionFeatures.apkInstall)
        assertFalse(EditionFeatures.iduCar)
    }

    @Test
    fun `no TV care option needs adb`() {
        listOf("lg-webos", "android-tv", "samsung-tizen", "roku").forEach { driver ->
            val options = CareCatalog.forDevice(driver)
            assertTrue(driver, options.isNotEmpty())
            assertTrue(
                driver,
                options.none { it.need == CareNeed.ADB_PAIRING || it.method == CareMethod.ADB },
            )
        }
    }

    @Test
    fun `saved phone agent screens reopen on the settings hub`() {
        assertEquals(SettingsRoute.Hub, SettingsRoute.fromName("PhoneAssistant"))
        assertEquals(SettingsRoute.Hub, SettingsRoute.fromName("PhoneShell"))
        assertEquals(SettingsRoute.Alerts, SettingsRoute.fromName("Alerts"))
    }
}
