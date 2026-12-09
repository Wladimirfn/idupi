package com.idupi.app.data.lan.care

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ranked care menus per platform and their wire line (home-control T6/T7). */
class CareCatalogTest {

    @Test
    fun `lg menu keeps every official and community option in order`() {
        assertEquals(
            listOf(
                "lg.promotion.ssap",
                "lg.promotion.luna",
                "lg.liveplus.ssap",
                "lg.liveplus.luna",
                "lg.telemetry.luna",
                "lg.liveplus.guided",
                "lg.updates.info",
                "lg.home.cleanyourtv",
            ),
            CareCatalog.forDevice("lg-webos").map { it.key },
        )
        assertEquals(
            CareNeed.DEV_MODE,
            CareCatalog.find(CarePlatform.LG, "lg.home.cleanyourtv")?.need,
        )
        assertEquals(
            CareRisk.HIGH,
            CareCatalog.find(CarePlatform.LG, "lg.home.cleanyourtv")?.risk,
        )
        assertEquals(
            setOf("watchedListCollection", "dbgLogUpload", "faultLogUpload"),
            CareCatalog.find(CarePlatform.LG, "lg.telemetry.luna")?.settings?.keys,
        )
    }

    @Test
    fun `google tv menu has the adb and guided entries`() {
        val keys = CareCatalog.forDevice("android-tv", networkAdb = true).map { it.key }
        assertEquals(
            listOf(
                "gtv.appsonly.guided",
                "gtv.telemetry.adb",
                "gtv.optimize.adb",
                "gtv.updates.adb",
                "gtv.launcher.tvdetox",
            ),
            keys,
        )
        val telemetry = CareCatalog.find(CarePlatform.GOOGLE_TV, "gtv.telemetry.adb", networkAdb = true)!!
        assertEquals(CareMethod.ADB, telemetry.method)
        assertEquals(CareNeed.ADB_PAIRING, telemetry.need)
        assertEquals(
            listOf(
                "com.google.android.feedback",
                "com.google.android.tv.remotecontrol.logging",
            ),
            telemetry.packages,
        )
        assertEquals(
            CareNeed.ADB_PAIRING,
            CareCatalog.find(
                CarePlatform.GOOGLE_TV,
                "gtv.launcher.tvdetox",
                networkAdb = true,
            )?.need,
        )
    }

    @Test
    fun `without adb no option needs it and the other menus stay whole`() {
        assertEquals(
            listOf("gtv.appsonly.guided"),
            CareCatalog.forDevice("android-tv", networkAdb = false).map { it.key },
        )
        assertNull(
            CareCatalog.find(CarePlatform.GOOGLE_TV, "gtv.optimize.adb", networkAdb = false),
        )
        assertEquals(CareCatalog.LG, CareCatalog.forDevice("lg-webos", networkAdb = false))
        assertEquals(CareCatalog.SAMSUNG, CareCatalog.forDevice("samsung-tizen", networkAdb = false))
        assertEquals(CareCatalog.ROKU, CareCatalog.forDevice("roku", networkAdb = false))
    }

    @Test
    fun `samsung and roku menus are guided privacy and updates`() {
        assertEquals(
            listOf("samsung.privacy.guided", "samsung.updates.guided"),
            CareCatalog.forDevice("samsung-tizen").map { it.key },
        )
        assertEquals(
            listOf("roku.privacy.guided", "roku.updates.guided", "roku.device-info"),
            CareCatalog.forDevice("roku").map { it.key },
        )
        assertEquals(
            CareMethod.READ_ONLY,
            CareCatalog.find(CarePlatform.ROKU, "roku.device-info")?.method,
        )
        assertTrue(CareCatalog.forDevice(null).isEmpty())
        assertTrue(CareCatalog.forDevice("otro-driver").isEmpty())
    }

    @Test
    fun `option line is the six-field contract`() {
        val option = CareCatalog.find(CarePlatform.LG, "lg.promotion.ssap")!!
        assertEquals(
            "lg.promotion.ssap\tads\tmedium\t1\tnone\tQuitar promociones y anuncios del sistema",
            CareCatalog.line(option),
        )
        val lines = CareCatalog.lines(CareCatalog.LG)
        assertEquals(CareCatalog.LG.size, lines.lines().size)
        assertTrue(lines.lines().all { it.split('\t').size == 6 })
    }

    @Test
    fun `explain is a full Spanish paragraph`() {
        val text = CareCatalog.explain(CareCatalog.find(CarePlatform.LG, "lg.liveplus.ssap")!!)
        assertTrue(text.contains("Qué hace:"))
        assertTrue(text.contains("Por qué sí:"))
        assertTrue(text.contains("Por qué no:"))
        assertTrue(text.contains("Riesgo: medio"))
        assertTrue(text.contains("Reversible: sí"))
        assertTrue(text.contains("Cómo deshacerlo:"))
        assertTrue(text.contains("Pasos:"))
    }

    @Test
    fun `every catalog entry is complete`() {
        val all = CareCatalog.LG + CareCatalog.GOOGLE_TV + CareCatalog.SAMSUNG + CareCatalog.ROKU
        assertEquals(all.size, all.map { it.key }.distinct().size)
        all.forEach { option ->
            assertNotNull(option.key, option.title)
            assertTrue(option.key, option.key.isNotBlank())
            assertTrue(option.key, option.title.isNotBlank())
            assertTrue(option.key, option.what.isNotBlank())
            assertTrue(option.key, option.whyYes.isNotBlank())
            assertTrue(option.key, option.whyNo.isNotBlank())
            assertTrue(option.key, option.revert.isNotBlank())
            assertTrue(option.key, option.steps.isNotBlank())
        }
    }

    @Test
    fun `platform maps the four drivers and nothing else`() {
        assertEquals(CarePlatform.LG, CareCatalog.platformFor("lg-webos"))
        assertEquals(CarePlatform.GOOGLE_TV, CareCatalog.platformFor("android-tv"))
        assertEquals(CarePlatform.SAMSUNG, CareCatalog.platformFor("samsung-tizen"))
        assertEquals(CarePlatform.ROKU, CareCatalog.platformFor("roku"))
        assertNull(CareCatalog.platformFor("unknown"))
        assertNull(CareCatalog.platformFor(null))
    }
}
