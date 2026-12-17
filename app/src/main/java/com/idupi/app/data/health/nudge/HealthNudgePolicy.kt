package com.idupi.app.data.health.nudge

import com.idupi.app.data.health.PulseGapCause
import com.idupi.app.data.health.PulseRouteDiagnosis
import com.idupi.app.data.health.PulseRouteDiagnostics
import com.idupi.app.domain.model.HealthDaySummary
import com.idupi.app.domain.model.HealthSummary
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.serialization.Serializable

/**
 * Health protagonism (task D1): pure decision policy for the one nudge IDUPI
 * sends at a time.
 *
 * The policy only looks at what the owner already tracks. Two sources of a
 * nudge, in priority order:
 *
 * 1. Missing data: a metric that appears in the recent window but has had no
 *    value for [HealthNudgePolicy.WEIGHT_MISSING_DAYS] (weight) or
 *    [HealthNudgePolicy.OTHER_MISSING_DAYS] (the rest) days. The same ask is
 *    never repeated within 24 h.
 * 2. A learned pattern: the owner is usually active at this hour (median
 *    cumulative steps of the previous 14 days) but today's steps are clearly
 *    below that and the owner has been still for a while.
 *
 * Everything here is plain Kotlin so the JVM tests cover the rules; the worker
 * and the screen only feed data and draw the result.
 */
enum class HealthNudgeKind(val token: String) {
    MISSING_WEIGHT("missing_weight"),
    MISSING_STEPS("missing_steps"),
    MISSING_SLEEP("missing_sleep"),
    MISSING_HEART_RATE("missing_heart_rate"),
    PATTERN_BREAK("pattern_break");

    companion object {
        fun fromToken(token: String?): HealthNudgeKind? =
            entries.firstOrNull { it.token == token }
    }
}

/** One owner-local day as the policy needs it. */
data class HealthNudgeDay(
    val date: LocalDate,
    val steps: Int? = null,
    val weightKg: Double? = null,
    val sleepMinutes: Int? = null,
    val heartRateBpm: Int? = null,
    /** 24 per-hour step counts; null when the phone could not read them. */
    val hourlySteps: List<Int>? = null,
)

/** The nudge the UI and the notification render. */
data class HealthNudgeDecision(
    val kind: HealthNudgeKind,
    val title: String,
    val body: String,
    /** Button label when there is a direct action; null otherwise. */
    val actionLabel: String?,
    val atMillis: Long,
)

/**
 * Persisted nudge bookkeeping. Every field has a safe default so a fresh
 * install and a legacy value both decode (see [HealthNudgeStateCodec]).
 */
@Serializable
data class HealthNudgeState(
    /** "Recordatorios de salud"; missing means ON. */
    val enabled: Boolean = true,
    /** Last time each kind was asked, keyed by kind token. */
    val lastAskedByKind: Map<String, Long> = emptyMap(),
    /** Pattern nudges already sent today, keyed by `YYYY-MM-DD`. */
    val patternCountByDay: Map<String, Int> = emptyMap(),
    val lastPatternAtMillis: Long? = null,
    /** Last delivered nudge, for the "Hoy" card. */
    val lastBody: String = "",
    val lastKind: String = "",
    val lastDecisionAtMillis: Long? = null,
)

object HealthNudgePolicy {

    const val WEIGHT_MISSING_DAYS = 3
    const val OTHER_MISSING_DAYS = 2

    /** Days of history the policy reads (and the worker requests). */
    const val LOOKBACK_DAYS = 14
    private const val MIN_HISTORY_DAYS = 3

    const val QUIET_START_HOUR = 22
    const val QUIET_END_HOUR = 8
    const val MAX_PATTERN_PER_DAY = 2
    const val MIN_PATTERN_GAP_MILLIS = 3L * 60L * 60L * 1000L
    const val MIN_STILL_MINUTES = 90
    const val PATTERN_RATIO = 0.6
    const val MIN_USUAL_CUMULATIVE = 800

    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L

    private data class MetricSpec(
        val kind: HealthNudgeKind,
        val thresholdDays: Int,
        val title: String,
        val phrase: String,
        val actionLabel: String,
        val hasValue: (HealthNudgeDay) -> Boolean,
    )

    private val MISSING_SPECS = listOf(
        MetricSpec(
            kind = HealthNudgeKind.MISSING_WEIGHT,
            thresholdDays = WEIGHT_MISSING_DAYS,
            title = "Peso pendiente",
            phrase = "tu peso",
            actionLabel = "Registrar peso",
            hasValue = { it.weightKg != null },
        ),
        MetricSpec(
            kind = HealthNudgeKind.MISSING_STEPS,
            thresholdDays = OTHER_MISSING_DAYS,
            title = "Faltan tus pasos",
            phrase = "tus pasos",
            actionLabel = "Actualizar ahora",
            hasValue = { it.steps != null },
        ),
        MetricSpec(
            kind = HealthNudgeKind.MISSING_SLEEP,
            thresholdDays = OTHER_MISSING_DAYS,
            title = "Falta tu sueño",
            phrase = "tu sueño",
            actionLabel = "Actualizar ahora",
            hasValue = { it.sleepMinutes != null },
        ),
        MetricSpec(
            kind = HealthNudgeKind.MISSING_HEART_RATE,
            thresholdDays = OTHER_MISSING_DAYS,
            title = "Falta tu pulso",
            phrase = "tu pulso",
            actionLabel = "Actualizar ahora",
            hasValue = { it.heartRateBpm != null },
        ),
    )

    /**
     * Builds the policy days from the PC summary plus the phone-read hourly
     * steps. A day with no summary entry stays all-null, which is exactly what
     * the missing-data rule reads.
     */
    fun daysFrom(
        summary: HealthSummary,
        hourly: Map<LocalDate, List<Int>> = emptyMap(),
        today: LocalDate,
        lookbackDays: Int = LOOKBACK_DAYS,
    ): List<HealthNudgeDay> {
        val byDate = summary.days.associateBy { it.date }
        return (lookbackDays - 1 downTo 0).map { offset ->
            val date = today.minusDays(offset.toLong())
            val day: HealthDaySummary? = byDate[date.toString()]
            HealthNudgeDay(
                date = date,
                steps = day?.metrics?.steps,
                weightKg = day?.metrics?.weightKg,
                sleepMinutes = day?.metrics?.sleepMinutes,
                heartRateBpm = day?.metrics?.heartRateBpm
                    ?: day?.metrics?.restingHeartRateBpm,
                hourlySteps = hourly[date],
            )
        }
    }

    /**
     * At most one nudge, or null. [pulse] is the structured route evidence for
     * the heart-rate gap; null keeps the generic sync copy.
     */
    fun decide(
        days: List<HealthNudgeDay>,
        now: LocalDateTime,
        nowMillis: Long,
        state: HealthNudgeState,
        pulse: PulseRouteDiagnostics? = null,
    ): HealthNudgeDecision? {
        if (!state.enabled) return null
        val today = now.toLocalDate()
        val ordered = days.sortedBy { it.date }
        missingDecision(ordered, today, nowMillis, state, pulse)?.let { return it }
        return patternDecision(ordered, now, nowMillis, state)
    }

    private fun missingDecision(
        days: List<HealthNudgeDay>,
        today: LocalDate,
        nowMillis: Long,
        state: HealthNudgeState,
        pulse: PulseRouteDiagnostics?,
    ): HealthNudgeDecision? {
        if (days.isEmpty()) return null
        for (spec in MISSING_SPECS) {
            if (days.none { spec.hasValue(it) }) continue
            val todayDay = days.firstOrNull { it.date == today }
            if (todayDay != null && spec.hasValue(todayDay)) continue

            // Count today and every previous consecutive day without a value;
            // a value three days ago means "3 días sin registrar".
            var daysWithout = 0
            var cursor = today
            while (true) {
                val day = days.firstOrNull { it.date == cursor } ?: break
                if (spec.hasValue(day)) break
                daysWithout += 1
                cursor = cursor.minusDays(1)
            }
            if (daysWithout < spec.thresholdDays) continue

            val last = state.lastAskedByKind[spec.kind.token]
            if (last != null && nowMillis - last < DAY_MILLIS) continue

            val tail = if (spec.kind == HealthNudgeKind.MISSING_HEART_RATE) {
                heartRateTail(pulse)
            } else {
                askTail(spec.kind)
            }
            return HealthNudgeDecision(
                kind = spec.kind,
                title = spec.title,
                body = "Hace $daysWithout días que no registras ${spec.phrase}. " + tail,
                actionLabel = spec.actionLabel,
                atMillis = nowMillis,
            )
        }
        return null
    }

    private fun askTail(kind: HealthNudgeKind): String = when (kind) {
        HealthNudgeKind.MISSING_WEIGHT -> "¿Te subes a la báscula hoy?"
        else -> "¿Revisas tu app de salud un momento?"
    }

    /**
     * A connected watch is linked to its vendor app, not to IDUPI. The ask
     * follows the real cause, and only a source that exports heart rate may
     * suggest measuring one.
     */
    private fun heartRateTail(pulse: PulseRouteDiagnostics?): String =
        when (PulseRouteDiagnosis.cause(pulse)) {
            PulseGapCause.HIDDEN_DISPLAY_SOURCE ->
                "Tu reloj se conecta a su app, no a IDUPI: abre esa app y sincroniza."
            PulseGapCause.WRITER_WITHOUT_HEART_RATE_EXPORT ->
                "Tu app de salud no exporta el pulso a Health Connect: actívalo en sus ajustes."
            PulseGapCause.NO_HEALTH_CONNECT_WRITER ->
                "Ninguna app instalada escribe salud en Health Connect: conecta tu reloj a su app."
            PulseGapCause.EXPORTER_WITHOUT_RECENT_SAMPLE ->
                "Abre tu app de salud y sincroniza; si el reloj no toma el pulso, mídete el pulso."
            PulseGapCause.UNKNOWN, null ->
                "Abre tu app de salud y sincroniza los datos para que IDUPI vea el pulso."
        }

    private fun patternDecision(
        days: List<HealthNudgeDay>,
        now: LocalDateTime,
        nowMillis: Long,
        state: HealthNudgeState,
    ): HealthNudgeDecision? {
        val hour = now.hour
        if (hour >= QUIET_START_HOUR || hour < QUIET_END_HOUR) return null

        val today = days.firstOrNull { it.date == now.toLocalDate() } ?: return null
        val todayHourly = today.hourlySteps ?: return null
        if (todayHourly.size <= hour) return null

        val todayCumulative = cumulativeAt(todayHourly, hour)
        val history = days
            .filter { it.date < now.toLocalDate() }
            .sortedBy { it.date }
            .takeLast(LOOKBACK_DAYS)
            .mapNotNull { day ->
                val hourly = day.hourlySteps ?: return@mapNotNull null
                if (hourly.size <= hour) return@mapNotNull null
                cumulativeAt(hourly, hour)
            }
        if (history.size < MIN_HISTORY_DAYS) return null

        val usual = median(history)
        if (usual < MIN_USUAL_CUMULATIVE) return null
        if (todayCumulative >= usual * PATTERN_RATIO) return null
        if (stillMinutes(todayHourly, now) < MIN_STILL_MINUTES) return null

        val dayKey = now.toLocalDate().toString()
        if ((state.patternCountByDay[dayKey] ?: 0) >= MAX_PATTERN_PER_DAY) return null
        val lastPattern = state.lastPatternAtMillis
        if (lastPattern != null && nowMillis - lastPattern < MIN_PATTERN_GAP_MILLIS) return null

        return HealthNudgeDecision(
            kind = HealthNudgeKind.PATTERN_BREAK,
            title = "Un respiro",
            body = "Es buen momento para caminar un poco: ¿vas por un café?",
            actionLabel = null,
            atMillis = nowMillis,
        )
    }

    /** Records one delivered nudge so the next decisions honor the caps. */
    fun markAsked(
        state: HealthNudgeState,
        decision: HealthNudgeDecision,
        now: LocalDateTime,
        nowMillis: Long,
    ): HealthNudgeState {
        val dayKey = now.toLocalDate().toString()
        val patternCount = if (decision.kind == HealthNudgeKind.PATTERN_BREAK) {
            state.patternCountByDay + (dayKey to ((state.patternCountByDay[dayKey] ?: 0) + 1))
        } else {
            state.patternCountByDay
        }
        return state.copy(
            lastAskedByKind = state.lastAskedByKind + (decision.kind.token to nowMillis),
            patternCountByDay = pruneDays(patternCount, now.toLocalDate()),
            lastPatternAtMillis = if (decision.kind == HealthNudgeKind.PATTERN_BREAK) {
                nowMillis
            } else {
                state.lastPatternAtMillis
            },
            lastBody = decision.body,
            lastKind = decision.kind.token,
            lastDecisionAtMillis = nowMillis,
        )
    }

    /** The last delivered nudge, while it is still fresh enough to show. */
    fun lastDecisionVisible(
        state: HealthNudgeState,
        nowMillis: Long,
        windowMillis: Long = DAY_MILLIS,
    ): HealthNudgeDecision? {
        val at = state.lastDecisionAtMillis ?: return null
        if (nowMillis - at >= windowMillis) return null
        val kind = HealthNudgeKind.fromToken(state.lastKind) ?: return null
        if (state.lastBody.isBlank()) return null
        return HealthNudgeDecision(
            kind = kind,
            title = MISSING_SPECS.firstOrNull { it.kind == kind }?.title
                ?: "Un respiro",
            body = state.lastBody,
            actionLabel = MISSING_SPECS.firstOrNull { it.kind == kind }?.actionLabel,
            atMillis = at,
        )
    }

    fun cumulativeAt(hourly: List<Int>, hour: Int): Int {
        if (hour < 0) return 0
        return (0..hour).sumOf { index -> hourly.getOrElse(index) { 0 } }
    }

    /** Minutes since the end of the last hour bucket that had any steps. */
    fun stillMinutes(hourly: List<Int>, now: LocalDateTime): Int {
        val nowMinuteOfDay = now.hour * 60 + now.minute
        var lastActiveEnd = 0
        for (hour in 0..now.hour) {
            if (hourly.getOrElse(hour) { 0 } > 0) lastActiveEnd = (hour + 1) * 60
        }
        return (nowMinuteOfDay - lastActiveEnd).coerceAtLeast(0)
    }

    /** Median of a non-empty list; the average of the two middle values. */
    fun median(values: List<Int>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle].toDouble()
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }

    private fun pruneDays(counts: Map<String, Int>, today: LocalDate): Map<String, Int> {
        val oldest = today.minusDays(LOOKBACK_DAYS - 1L)
        return counts.filterKeys { key ->
            val date = runCatching { LocalDate.parse(key) }.getOrNull()
            date != null && !date.isBefore(oldest)
        }
    }
}
