package com.idupi.app.data.routines

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.Serializable

/** The four things IDUPI may suggest (task H1). */
enum class RoutineSuggestionKind(val token: String) {
    UPCOMING_ROUTINE("upcoming_routine"),
    EVENING_ALARM("evening_alarm"),
    UNFINISHED_WORK("unfinished_work"),
    MEAL_ROUTINE("meal_routine");

    companion object {
        fun fromToken(token: String?): RoutineSuggestionKind? =
            entries.firstOrNull { it.token == token }
    }
}

/** What the notification's action button does when tapped. */
sealed interface RoutineAction {
    /** Launch the most used app of the category. */
    data class OpenApp(val packageName: String) : RoutineAction

    /** Open a PC project terminal on the phone. */
    data class OpenProject(val ptyId: String) : RoutineAction

    /** Open the clock app at the owner's usual wake time. */
    data class SetAlarm(val hour: Int, val minute: Int) : RoutineAction

    data object None : RoutineAction
}

data class RoutineSuggestion(
    val kind: RoutineSuggestionKind,
    val title: String,
    val body: String,
    val actionLabel: String? = null,
    val action: RoutineAction = RoutineAction.None,
    val atMillis: Long,
)

/** One PC terminal the policy may treat as unfinished work. */
data class RoutineProjectActivity(
    val ptyId: String,
    val projectName: String,
    val lastActiveMillis: Long,
)

/**
 * Everything the policy needs from the world for one pass. Built by the engine
 * (which reads usage, alarms, terminals and the food log) and consumed here
 * without touching Android, so every rule is unit-tested.
 */
data class RoutineSuggestionInput(
    val now: LocalDateTime,
    val nowMillis: Long,
    /** Owner-local zone, used to decide whether a project was active today. */
    val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    val learning: RoutineLearning,
    val mealWindows: List<RoutineWindow> = emptyList(),
    /** Minute-of-day of the next system alarm, or null when none is set. */
    val nextAlarmMinuteOfDay: Int? = null,
    /** True when the next alarm is for late today, i.e. not a morning alarm. */
    val nextAlarmIsTodayEvening: Boolean = false,
    val projects: List<RoutineProjectActivity> = emptyList(),
)

/**
 * Persisted suggestion bookkeeping (task H1). Every field has a safe default so
 * a fresh install and a legacy blob both decode.
 */
@Serializable
data class RoutineSuggestionState(
    /** "Sugerencias de rutina"; missing means ON. */
    val enabled: Boolean = true,
    /** Last time any suggestion was delivered, for the 2 h gap. */
    val lastSuggestionAtMillis: Long? = null,
    /** Last time each kind was delivered, keyed by kind token. */
    val lastSuggestionByKind: Map<String, Long> = emptyMap(),
    /** Delivered count per `YYYY-MM-DD`, for the 3/day cap. */
    val countByDay: Map<String, Int> = emptyMap(),
    /** Kind token to the instant its 7-day dismissal ends. */
    val dismissedUntilByKind: Map<String, Long> = emptyMap(),
    val lastKind: String = "",
    val lastBody: String = "",
    val lastDecisionAtMillis: Long? = null,
)

/**
 * Pure decision policy for routine suggestions (task H1).
 *
 * At most one suggestion per pass, max [MAX_PER_DAY] a day, at least
 * [MIN_GAP_MILLIS] apart, only during waking hours
 * ([WAKE_START]..[WAKE_END]), per-kind 24 h cooldown, and a kind the owner
 * dismissed stays quiet for [DISMISS_DAYS] days. Priority per pass:
 * evening alarm (only 21:00-22:30) → upcoming routine → meal → unfinished work.
 */
object RoutineSuggestionPolicy {

    val WAKE_START: LocalTime = LocalTime.of(8, 0)
    val WAKE_END: LocalTime = LocalTime.of(22, 30)
    val EVENING_START: LocalTime = LocalTime.of(21, 0)
    val EVENING_END: LocalTime = LocalTime.of(22, 30)

    const val MAX_PER_DAY = 3
    const val MIN_GAP_MILLIS = 2L * 60L * 60L * 1000L
    const val KIND_COOLDOWN_MILLIS = 24L * 60L * 60L * 1000L
    const val DISMISS_DAYS = 7

    /** Suggest 10-20 min before a learned window starts. */
    const val LEAD_MIN_MINUTES = 10
    const val LEAD_MAX_MINUTES = 20

    /** Unfinished work: idle between these bounds. */
    const val WORK_IDLE_MIN_MINUTES = 2 * 60
    const val WORK_IDLE_MAX_MINUTES = 6 * 60

    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L

    fun decide(
        input: RoutineSuggestionInput,
        state: RoutineSuggestionState,
    ): RoutineSuggestion? {
        if (!state.enabled) return null
        val now = input.now
        if (!withinWakingHours(now.toLocalTime())) return null
        if (!capsAllow(input, state)) return null

        return eveningAlarm(input, state)
            ?: upcomingRoutine(input, state)
            ?: mealRoutine(input, state)
            ?: unfinishedWork(input, state)
    }

    private fun capsAllow(input: RoutineSuggestionInput, state: RoutineSuggestionState): Boolean {
        val dayKey = input.now.toLocalDate().toString()
        if ((state.countByDay[dayKey] ?: 0) >= MAX_PER_DAY) return false
        val last = state.lastSuggestionAtMillis
        if (last != null && input.nowMillis - last < MIN_GAP_MILLIS) return false
        return true
    }

    private fun kindAllowed(
        kind: RoutineSuggestionKind,
        input: RoutineSuggestionInput,
        state: RoutineSuggestionState,
    ): Boolean {
        val nowMillis = input.nowMillis
        val dismissedUntil = state.dismissedUntilByKind[kind.token]
        if (dismissedUntil != null && nowMillis < dismissedUntil) return false
        val last = state.lastSuggestionByKind[kind.token]
        if (last != null && nowMillis - last < KIND_COOLDOWN_MILLIS) return false
        return true
    }

    /** 21:00-22:30 on the eve of a workday, when the morning alarm is wrong. */
    private fun eveningAlarm(
        input: RoutineSuggestionInput,
        state: RoutineSuggestionState,
    ): RoutineSuggestion? {
        val kind = RoutineSuggestionKind.EVENING_ALARM
        if (!kindAllowed(kind, input, state)) return null
        val time = input.now.toLocalTime()
        if (time < EVENING_START || time > EVENING_END) return null

        val tomorrow = input.now.toLocalDate().plusDays(1)
        if (RoutineDayType.of(tomorrow) != RoutineDayType.WORKDAY) return null
        val wakeMinute = input.learning.usualWakeMinuteOfDay ?: return null

        if (alarmIsFine(input, wakeMinute)) return null
        val label = hhmm(wakeMinute)
        return RoutineSuggestion(
            kind = kind,
            title = "La alarma de mañana",
            body = "Mañana no tienes alarma a tu hora de siempre ($label). ¿La programo?",
            actionLabel = "Programar $label",
            action = RoutineAction.SetAlarm(wakeMinute / 60, wakeMinute % 60),
            atMillis = input.nowMillis,
        )
    }

    /**
     * The alarm is fine when it exists for the morning and no later than the
     * usual wake time (a few minutes of slack for a rounded habit).
     */
    private fun alarmIsFine(input: RoutineSuggestionInput, wakeMinute: Int): Boolean {
        if (input.nextAlarmIsTodayEvening) return false
        val alarm = input.nextAlarmMinuteOfDay ?: return false
        if (alarm >= 12 * 60) return false
        return alarm <= wakeMinute + 15
    }

    /** 10-20 min before a learned app window. */
    private fun upcomingRoutine(
        input: RoutineSuggestionInput,
        state: RoutineSuggestionState,
    ): RoutineSuggestion? {
        val kind = RoutineSuggestionKind.UPCOMING_ROUTINE
        if (!kindAllowed(kind, input, state)) return null
        val minuteOfDay = input.now.hour * 60 + input.now.minute
        val todayType = RoutineDayType.of(input.now.toLocalDate())
        val window = input.learning.windows.firstOrNull { candidate ->
            candidate.dayType == todayType && leadIn(minuteOfDay, candidate.startHour)
        } ?: return null
        return RoutineSuggestion(
            kind = kind,
            title = "Tu rutina de ahora",
            body = "Sueles ${verbFor(window.category)} a esta hora: " +
                "¿te dejo listo${articleFor(window.category)}?",
            actionLabel = "Abrir",
            action = window.topPackage?.let { RoutineAction.OpenApp(it) } ?: RoutineAction.None,
            atMillis = input.nowMillis,
        )
    }

    /** Around a learned meal hour from the food log. */
    private fun mealRoutine(
        input: RoutineSuggestionInput,
        state: RoutineSuggestionState,
    ): RoutineSuggestion? {
        val kind = RoutineSuggestionKind.MEAL_ROUTINE
        if (!kindAllowed(kind, input, state)) return null
        val minuteOfDay = input.now.hour * 60 + input.now.minute
        val todayType = RoutineDayType.of(input.now.toLocalDate())
        val window = input.mealWindows.firstOrNull { candidate ->
            candidate.dayType == todayType && leadIn(minuteOfDay, candidate.startHour)
        } ?: return null
        val phrase = mealPhrase(window.startHour)
        return RoutineSuggestion(
            kind = kind,
            title = "Es la hora",
            body = "$phrase: ¿te pido algo o te preparas algo?",
            actionLabel = null,
            action = RoutineAction.None,
            atMillis = input.nowMillis,
        )
    }

    /** PC work left half-done: idle 2-6 h today. */
    private fun unfinishedWork(
        input: RoutineSuggestionInput,
        state: RoutineSuggestionState,
    ): RoutineSuggestion? {
        val kind = RoutineSuggestionKind.UNFINISHED_WORK
        if (!kindAllowed(kind, input, state)) return null
        val today = input.now.toLocalDate()
        val candidate = input.projects.firstOrNull { project ->
            val lastDate = java.time.Instant.ofEpochMilli(project.lastActiveMillis)
                .atZone(input.zone).toLocalDate()
            if (lastDate != today) return@firstOrNull false
            val idle = (input.nowMillis - project.lastActiveMillis) / 60_000L
            idle in WORK_IDLE_MIN_MINUTES..WORK_IDLE_MAX_MINUTES
        } ?: return null
        return RoutineSuggestion(
            kind = kind,
            title = "Trabajo a medias",
            body = "Dejaste a medias el trabajo en «${candidate.projectName}». ¿Lo retomamos?",
            actionLabel = "Abrir",
            action = RoutineAction.OpenProject(candidate.ptyId),
            atMillis = input.nowMillis,
        )
    }

    private fun leadIn(minuteOfDay: Int, startHour: Int): Boolean {
        val startMinute = startHour * 60
        return minuteOfDay in (startMinute - LEAD_MAX_MINUTES)..(startMinute - LEAD_MIN_MINUTES)
    }

    fun withinWakingHours(time: LocalTime): Boolean =
        time >= WAKE_START && time <= WAKE_END

    /** Records one delivered suggestion so the next decisions honor the caps. */
    fun markSuggested(
        state: RoutineSuggestionState,
        suggestion: RoutineSuggestion,
        now: LocalDateTime,
        nowMillis: Long,
    ): RoutineSuggestionState {
        val dayKey = now.toLocalDate().toString()
        val counts = state.countByDay + (dayKey to ((state.countByDay[dayKey] ?: 0) + 1))
        return state.copy(
            lastSuggestionAtMillis = nowMillis,
            lastSuggestionByKind = state.lastSuggestionByKind + (suggestion.kind.token to nowMillis),
            countByDay = pruneDays(counts, now.toLocalDate()),
            lastKind = suggestion.kind.token,
            lastBody = suggestion.body,
            lastDecisionAtMillis = nowMillis,
        )
    }

    /** "No me sugieras esto": silences [kind] for [DISMISS_DAYS] days. */
    fun dismiss(
        state: RoutineSuggestionState,
        kind: RoutineSuggestionKind,
        nowMillis: Long,
    ): RoutineSuggestionState = state.copy(
        dismissedUntilByKind = state.dismissedUntilByKind +
            (kind.token to nowMillis + DISMISS_DAYS * DAY_MILLIS),
    )

    /** The last delivered suggestion, while it is still fresh enough to show. */
    fun lastSuggestionVisible(
        state: RoutineSuggestionState,
        nowMillis: Long,
        windowMillis: Long = DAY_MILLIS,
    ): RoutineSuggestion? {
        val at = state.lastDecisionAtMillis ?: return null
        if (nowMillis - at >= windowMillis) return null
        val kind = RoutineSuggestionKind.fromToken(state.lastKind) ?: return null
        if (state.lastBody.isBlank()) return null
        return RoutineSuggestion(
            kind = kind,
            title = titleFor(kind),
            body = state.lastBody,
            atMillis = at,
        )
    }

    private fun titleFor(kind: RoutineSuggestionKind): String = when (kind) {
        RoutineSuggestionKind.UPCOMING_ROUTINE -> "Tu rutina de ahora"
        RoutineSuggestionKind.EVENING_ALARM -> "La alarma de mañana"
        RoutineSuggestionKind.UNFINISHED_WORK -> "Trabajo a medias"
        RoutineSuggestionKind.MEAL_ROUTINE -> "Es la hora"
    }

    private fun verbFor(category: RoutineCategory): String = when (category) {
        RoutineCategory.GAMES -> "jugar"
        RoutineCategory.SOCIAL -> "revisar tus redes"
        RoutineCategory.VIDEO -> "ver videos"
        RoutineCategory.MUSIC -> "escuchar música"
        RoutineCategory.PRODUCTIVITY -> "trabajar"
        RoutineCategory.FOOD -> "pedir comida"
        RoutineCategory.OTHER -> "usar el teléfono"
    }

    private fun articleFor(category: RoutineCategory): String = when (category) {
        RoutineCategory.GAMES -> " el juego"
        RoutineCategory.VIDEO -> " el video"
        RoutineCategory.MUSIC -> " la música"
        RoutineCategory.SOCIAL -> " las redes"
        RoutineCategory.PRODUCTIVITY -> " el trabajo"
        RoutineCategory.FOOD -> " la comida"
        RoutineCategory.OTHER -> " la app"
    }

    private fun mealPhrase(hour: Int): String = when (hour) {
        in 5..10 -> "Es hora del desayuno"
        in 11..14 -> "Es hora del almuerzo"
        in 15..18 -> "Es hora del aperitivo"
        in 19..21 -> "Es hora de la cena"
        else -> "Es hora de comer algo"
    }

    private fun hhmm(minuteOfDay: Int): String =
        String.format(java.util.Locale.US, "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)

    private fun pruneDays(counts: Map<String, Int>, today: LocalDate): Map<String, Int> {
        val oldest = today.minusDays(RoutineLearner.LOOKBACK_DAYS - 1L)
        return counts.filterKeys { key ->
            val date = runCatching { LocalDate.parse(key) }.getOrNull()
            date != null && !date.isBefore(oldest)
        }
    }
}
