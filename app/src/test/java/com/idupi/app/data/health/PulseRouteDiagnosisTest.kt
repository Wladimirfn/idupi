package com.idupi.app.data.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseRouteDiagnosisTest {

    private fun app(packageName: String, route: HealthRoute) =
        HealthInstalledApp(packageName = packageName, label = packageName, route = route.wire)

    @Test
    fun `a health connect writer that exports heart rate points to a stale sample`() {
        val diagnostics = PulseRouteDiagnosis.from(
            lastHeartRateApp = "com.sec.android.app.shealth",
            installedApps = listOf(app("com.sec.android.app.shealth", HealthRoute.HEALTH_CONNECT)),
        )
        assertEquals(HeartRateExport.EXPORTS, PulseRouteDiagnosis.exportFor("com.sec.android.app.shealth"))
        assertEquals(PulseGapCause.EXPORTER_WITHOUT_RECENT_SAMPLE, PulseRouteDiagnosis.cause(diagnostics))
    }

    @Test
    fun `huawei health is a health connect writer without heart rate export`() {
        val diagnostics = PulseRouteDiagnosis.from(
            lastHeartRateApp = "com.huawei.health",
            installedApps = listOf(app("com.huawei.health", HealthRoute.HEALTH_CONNECT)),
        )
        assertEquals(HeartRateExport.DOES_NOT_EXPORT, PulseRouteDiagnosis.exportFor("com.huawei.health"))
        assertEquals(PulseGapCause.WRITER_WITHOUT_HEART_RATE_EXPORT, PulseRouteDiagnosis.cause(diagnostics))
    }

    @Test
    fun `hidden display source is named as such`() {
        val diagnostics = PulseRouteDiagnosis.from(
            lastHeartRateApp = null,
            installedApps = listOf(app("com.huawei.health", HealthRoute.HIDDEN_DISPLAY)),
        )
        assertEquals(PulseGapCause.HIDDEN_DISPLAY_SOURCE, PulseRouteDiagnosis.cause(diagnostics))
        assertEquals(1, diagnostics.hiddenDisplayApps.size)
        assertTrue(diagnostics.healthConnectWriters.isEmpty())
    }

    @Test
    fun `no health app reports no writer instead of guessing`() {
        val diagnostics = PulseRouteDiagnosis.from(null, emptyList())
        assertEquals(PulseGapCause.NO_HEALTH_CONNECT_WRITER, PulseRouteDiagnosis.cause(diagnostics))
    }

    @Test
    fun `unknown evidence keeps the generic copy`() {
        assertNull(PulseRouteDiagnosis.cause(null))
        val diagnostics = PulseRouteDiagnosis.from(
            lastHeartRateApp = null,
            installedApps = listOf(app("com.example.health", HealthRoute.HEALTH_CONNECT)),
        )
        assertEquals(HeartRateExport.UNKNOWN, PulseRouteDiagnosis.exportFor("com.example.health"))
        assertEquals(PulseGapCause.UNKNOWN, PulseRouteDiagnosis.cause(diagnostics))
    }
}
