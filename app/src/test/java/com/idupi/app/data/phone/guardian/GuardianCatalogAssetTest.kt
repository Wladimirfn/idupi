package com.idupi.app.data.phone.guardian

import com.idupi.app.data.phone.shell.PackageNames
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shipped OEM catalog (phone-guardian T2 follow-up): real packages only,
 * restrict levels only, and every entry visible to PackageManager through the
 * manifest `<queries>` list (that is how "Sugeridas" checks installed-only
 * without QUERY_ALL_PACKAGES).
 */
class GuardianCatalogAssetTest {

    private val catalogFile = File("src/main/assets/guardian/oem-catalog.json")
    private val manifestFile = File("src/main/AndroidManifest.xml")
    private val entries = GuardianCatalog.parse(catalogFile.readText())
    private val manifest = manifestFile.readText()

    @Test
    fun `the catalog ships every oem profile plus common`() {
        assertEquals(27, entries.size)
        assertEquals(
            setOf("samsung", "motorola", "xiaomi", "honor", "common"),
            entries.map { it.oem }.toSet(),
        )
        assertEquals(5, entries.count { it.oem == "samsung" })
        assertEquals(6, entries.count { it.oem == "motorola" })
        assertEquals(6, entries.count { it.oem == "xiaomi" })
        assertEquals(6, entries.count { it.oem == "honor" })
        assertEquals(4, entries.count { it.oem == "common" })
    }

    @Test
    fun `never advertises the forbidden packages`() {
        val forbidden = setOf(
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.xiaomi.xmsf",
        )
        forbidden.forEach { pkg ->
            assertFalse("$pkg must not be suggested", entries.any { it.packageName == pkg })
        }
    }

    @Test
    fun `every entry has a valid package a real level and Spanish copy`() {
        entries.forEach { entry ->
            assertTrue(entry.packageName, PackageNames.isValid(entry.packageName))
            assertNotEquals(GuardianLevel.NONE, entry.level)
            assertTrue(entry.packageName, entry.label.isNotBlank())
            assertTrue(entry.packageName, entry.reason.isNotBlank())
            assertTrue(
                entry.packageName,
                entry.level in setOf(
                    GuardianLevel.BACKGROUND,
                    GuardianLevel.STRICT,
                    GuardianLevel.STOP,
                ),
            )
        }
    }

    @Test
    fun `every catalog package is visible to PackageManager`() {
        entries.forEach { entry ->
            assertTrue(
                "manifest queries is missing ${entry.packageName}",
                manifest.contains("android:name=\"${entry.packageName}\""),
            )
        }
    }

    @Test
    fun `the requested levels are kept`() {
        val byPackage = entries.associateBy { it.packageName }
        listOf(
            "com.samsung.android.rubin.app",
            "com.samsung.android.app.spage",
            "com.samsung.android.app.omcagent",
            "com.samsung.attribution",
            "com.samsung.android.dqagent",
            "com.motorola.motocare",
            "com.motorola.iqimotmetrics",
            "com.motorola.bug2go",
            "com.motorola.ccc.notification",
            "com.motorola.brapps",
            "com.motorola.smartfeed",
            "com.xiaomi.mipicks",
            "com.mi.globalminusscreen",
            "com.miui.bugreport",
            "com.hihonor.hiboard",
            "com.hihonor.assistant",
            "com.hihonor.search",
            "com.hihonor.appmarket",
            "com.hihonor.magazine",
            "com.hihonor.detectrepair",
            "com.facebook.appmanager",
            "com.facebook.services",
            "com.facebook.system",
            "com.google.android.apps.wellbeing",
        ).forEach { pkg ->
            assertEquals(pkg, GuardianLevel.BACKGROUND, byPackage[pkg]?.level)
        }
        listOf(
            "com.miui.msa.global",
            "com.miui.systemAdSolution",
            "com.miui.analytics",
        ).forEach { pkg ->
            assertEquals(pkg, GuardianLevel.STRICT, byPackage[pkg]?.level)
        }
    }
}
