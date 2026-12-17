package com.idupi.app.data.health.nudge

import com.idupi.app.data.health.HealthInstalledApp
import com.idupi.app.data.health.HealthRoute
import com.idupi.app.data.health.PulseRouteDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Heart-rate nudges must not imply the owner should measure a pulse manually. */
class HealthNudgePolicyCopyTest {

    private val today = LocalDate.of(2026, 12, 17)

    private fun heartRateGap() = listOf(
        HealthNudgeDay(date = today.minusDays(2), heartRateBpm = 70),
        HealthNudgeDay(date = today.minusDays(1)),
        HealthNudgeDay(date = today),
    )

    private fun decide(pulse: PulseRouteDiagnostics?): HealthNudgeDecision? =
        HealthNudgePolicy.decide(
            days = heartRateGap(),
            now = LocalDateTime.of(2026, 12, 17, 12, 0),
            nowMillis = 1_000_000L,
            state = HealthNudgeState(),
            pulse = pulse,
        )

    private fun app(packageName: String, route: HealthRoute) =
        HealthInstalledApp(packageName = packageName, label = packageName, route = route.wire)

    @Test
    fun `missing heart rate asks to sync the health app`() {
        val decision = decide(null)

        assertNotNull(decision)
        assertEquals(HealthNudgeKind.MISSING_HEART_RATE, decision!!.kind)
        assertTrue(decision.body.contains("sincroniza"))
        assertFalse(decision.body.contains("mide tu pulso"))
    }

    @Test
    fun `hidden display asks to sync the vendor app, never to measure`() {
        val decision = decide(
            PulseRouteDiagnostics(
                hiddenDisplayApps = listOf(app("com.huawei.health", HealthRoute.HIDDEN_DISPLAY)),
            ),
        )

        assertNotNull(decision)
        assertTrue(decision!!.body.contains("reloj"))
        assertFalse(decision.body.contains("mídete el pulso"))
    }

    @Test
    fun `a writer without heart rate export asks to enable the export`() {
        val decision = decide(
            PulseRouteDiagnostics(
                lastHeartRateApp = "com.huawei.health",
                healthConnectWriters = listOf(app("com.huawei.health", HealthRoute.HEALTH_CONNECT)),
            ),
        )

        assertNotNull(decision)
        assertTrue(decision!!.body.contains("exporta"))
        assertFalse(decision.body.contains("mídete el pulso"))
    }

    @Test
    fun `only an installed heart-rate exporter may suggest measuring`() {
        val decision = decide(
            PulseRouteDiagnostics(
                healthConnectWriters = listOf(app("com.sec.android.app.shealth", HealthRoute.HEALTH_CONNECT)),
            ),
        )

        assertNotNull(decision)
        assertTrue(decision!!.body.contains("mídete el pulso"))
    }
}
