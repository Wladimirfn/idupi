package com.idupi.app.data.phone.offline

import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import com.idupi.app.data.phone.memory.PhoneMemoryPolicy
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Pure offline assistant intents parsed deterministically without internet or LLM round-trips. */
sealed interface OfflineAssistantIntent {
    data object StartRecording : OfflineAssistantIntent
    data object StopRecording : OfflineAssistantIntent
    data object RecordingStatus : OfflineAssistantIntent
    data class SaveNote(val text: String) : OfflineAssistantIntent
    data object ListNotes : OfflineAssistantIntent
    data object ListReminders : OfflineAssistantIntent
    data class OpenMaps(val query: String?, val navigate: Boolean) : OfflineAssistantIntent
    data object OpenStopwatch : OfflineAssistantIntent
    data class SetAlarm(val hour24: Int, val minute: Int, val label: String? = null) : OfflineAssistantIntent
    data class SetTimer(val seconds: Int, val label: String? = null) : OfflineAssistantIntent
    data class ScheduleEvent(
        val title: String,
        val startMillis: Long,
        val endMillis: Long,
        val isReminder: Boolean,
        val dateTimeLabel: String,
    ) : OfflineAssistantIntent
    data class DirectMemoryRecall(val query: String, val preferredTopicKey: String? = null) : OfflineAssistantIntent
}

/**
 * Deterministic Spanish natural-language parser for offline everyday phone tasks:
 * - Maps & directions (`geo:0,0?q=...`)
 * - Relative & absolute alarms / wake-ups / timers / stopwatch
 * - Calendar events & reminders with Spanish dates and times
 * - Local notepad (`bloc de notas`) save & read
 * - Built-in offline voice recorder start & stop
 * - Direct personal-memory recall (so small local LLMs never hallucinate "no puedo")
 *
 * Pure Kotlin (no Android imports) for fast JVM unit testing.
 */
object OfflineAssistantPolicy {

    private const val ONE_HOUR_MS = 60L * 60L * 1000L
    private const val MAX_LABEL_CHARS = 80
    private const val MAX_NOTE_CHARS = 240
    private const val MAX_MAP_QUERY_CHARS = 160

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM = Regex("[^a-z0-9:% ]+")
    private val MULTISPACE = Regex("\\s+")

    private val POLITE_PREFIX = Regex(
        """^(?:(?:oye|hey|hola|por favor|disculpa|me puedes|puedes|podrias|quiero que|necesito que|te pido que|hazme el favor de)[,\s]+)+""",
        RegexOption.IGNORE_CASE,
    )

    private val START_RECORDING_PHRASES = setOf(
        "activa el grabador", "activar el grabador", "activar grabador",
        "activa la grabadora", "activar la grabadora", "activar grabadora",
        "enciende el grabador", "prende el grabador", "inicia el grabador",
        "empieza a grabar", "comienza a grabar", "empezar a grabar",
        "inicia la grabacion", "iniciar grabacion", "inicia grabacion",
        "pon a grabar", "graba audio", "graba una nota de voz", "grabar nota de voz",
        "grabar audio", "grabar voz", "graba voz",
    )

    private val STOP_RECORDING_PHRASES = setOf(
        "corta la grabacion", "cortar la grabacion", "corta el grabador", "cortar grabador",
        "deten la grabacion", "detener la grabacion", "deten el grabador", "detener grabador",
        "para la grabacion", "parar la grabacion", "para el grabador", "parar grabador",
        "apaga el grabador", "apagar el grabador", "apaga la grabadora",
        "termina de grabar", "termina la grabacion", "finaliza la grabacion",
        "deja de grabar", "dejar de grabar", "para de grabar", "frena la grabacion",
    )

    private val START_RECORDING_REGEX = Regex(
        """^(?:activa|activar|enciende|encender|prende|prender|inicia|iniciar|empieza|empezar|comienza|comenzar|pon|poner)\s+(?:el\s+|la\s+|a\s+)?(?:grabador|grabadora|grabacion|grabar)\b""",
    )

    private val STOP_RECORDING_REGEX = Regex(
        """^(?:corta|cortar|deten|detener|para|parar|apaga|apagar|termina|terminar|finaliza|finalizar|deja\s+de|frena|frenar)\s+(?:la\s+|el\s+|de\s+)?(?:grabacion|grabador|grabadora|grabar)\b""",
    )

    private val SAVE_NOTE_PATTERNS = listOf(
        Regex(
            """^(?:(?:por favor|oye|hey|puedes|quiero que)[,\s]+)*(?:guarda|gu[aá]rdalo|anota|an[oó]talo|apunta|ap[uú]ntalo|escribe|agrega|crea|toma)\s+(?:esto\s+)?(?:en\s+(?:mi\s+|el\s+)?(?:bloc|block)\s+de\s+notas|en\s+(?:mis\s+|las\s+)?notas)\s*[:,-]?\s*(?:que\s+)?(.+?)[.!?]*$""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """^(?:(?:por favor|oye|hey|puedes)[,\s]+)*(?:toma\s+una\s+nota|crea\s+una\s+nota|haz\s+una\s+nota|nueva\s+nota|anota\s+una\s+nota)\s*[:,-]?\s*(?:de\s+|sobre\s+|que\s+)?(.+?)[.!?]*$""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """^(?:(?:por favor|oye|hey|puedes)[,\s]+)*(?:guarda|gu[aá]rdalo|anota|an[oó]talo|apunta|ap[uú]ntalo)\s+(.+?)\s+en\s+(?:mi\s+|el\s+)?(?:(?:bloc|block)\s+de\s+notas|mis\s+notas|notas)[.!?]*$""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val LIST_NOTES_PHRASES = setOf(
        "muestra mis notas", "ver mis notas", "lee mis notas", "leer mis notas",
        "que tengo en mis notas", "que hay en mis notas", "cuales son mis notas",
        "que tengo en mi bloc de notas", "que hay en mi bloc de notas",
        "que tengo en mi block de notas", "que hay en mi block de notas",
        "lee mi bloc de notas", "muestra mi bloc de notas", "mis notas",
    )

    private val LIST_REMINDERS_PHRASES = setOf(
        "mis recordatorios", "que recordatorios tengo", "cuales son mis recordatorios",
        "muestra mis recordatorios", "ver mis recordatorios", "lee mis recordatorios",
        "que tengo agendado", "que eventos tengo", "muestra mi agenda",
    )

    private val MAP_NAV_PATTERNS = listOf(
        Regex("""^(?:llevame|como llegar|como llego|indicaciones para ir|indicaciones para|indicaciones a|dame indicaciones para ir|dame indicaciones para|dame indicaciones a|ruta a|ruta hacia|ruta para|navega a|navegar a|guiame a)\s+(?:a\s+|al\s+|a la\s+|hasta\s+)?(.+)$""", RegexOption.IGNORE_CASE),
    )

    private val MAP_SEARCH_PATTERNS = listOf(
        Regex("""^(?:busca|buscar|encuentra|encontrar|muestra|mostrar|ubica|ubicar)\s+(.+?)\s+en\s+(?:el\s+mapa|los\s+mapas|google\s+maps|maps)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:abre|abrir)\s+(?:el\s+mapa|google\s+maps|maps)\s+(?:en|de|para|hacia|a)\s+(.+)$""", RegexOption.IGNORE_CASE),
    )

    private val RELATIVE_DURATION = Regex(
        """\b(?:en|de)\s+(?:(?:(\d+|una|un|media)\s*(?:horas?|hrs?|h)\b)(?:\s*(?:y\s+)?(?:(\d+|media|cuarto)\s*(?:minutos?|mins?|m)?\b))?|(\d+|un|una|medio|media)\s*(?:minutos?|mins?|m)\b|(\d+|un|una)\s*(?:segundos?|segs?|s)\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val CLOCK_TIME = Regex(
        """\ba\s+la[s]?\s+(\d{1,2})(?::(\d{2})|\s+y\s+(media|cuarto)|\s+con\s+(\d{1,2}))?(?:\s*(a\s*m|p\s*m|de la manana|de la tarde|de la noche|de la madrugada)\b)?""",
        RegexOption.IGNORE_CASE,
    )

    private val PAST_TOMORROW = Regex("""\bpasado\s+manana\b""")
    private val TOMORROW_DAY = Regex("""(?<!de la )\bmanana\b""")

    private val WEEKDAYS = mapOf(
        "domingo" to Calendar.SUNDAY,
        "lunes" to Calendar.MONDAY,
        "martes" to Calendar.TUESDAY,
        "miercoles" to Calendar.WEDNESDAY,
        "jueves" to Calendar.THURSDAY,
        "viernes" to Calendar.FRIDAY,
        "sabado" to Calendar.SATURDAY,
    )

    private val MONTHS = mapOf(
        "enero" to Calendar.JANUARY,
        "febrero" to Calendar.FEBRUARY,
        "marzo" to Calendar.MARCH,
        "abril" to Calendar.APRIL,
        "mayo" to Calendar.MAY,
        "junio" to Calendar.JUNE,
        "julio" to Calendar.JULY,
        "agosto" to Calendar.AUGUST,
        "septiembre" to Calendar.SEPTEMBER,
        "setiembre" to Calendar.SEPTEMBER,
        "octubre" to Calendar.OCTOBER,
        "noviembre" to Calendar.NOVEMBER,
        "diciembre" to Calendar.DECEMBER,
    )

    private val DAY_OF_MONTH = Regex(
        """\bel\s+(?:dia\s+)?(\d{1,2})(?:\s+de\s+(enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|setiembre|octubre|noviembre|diciembre))?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val IN_DAYS = Regex("""\ben\s+(\d{1,2})\s+dias?\b""", RegexOption.IGNORE_CASE)

    /**
     * Parses a user prompt into a deterministic offline assistant intent if it
     * matches one of the phone-local personal assistant capabilities.
     */
    fun match(
        rawPrompt: String,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): OfflineAssistantIntent? {
        val trimmed = rawPrompt.trim()
        if (trimmed.isEmpty()) return null
        val normFull = normalize(trimmed)
        if (normFull.isEmpty()) return null
        val cleaned = stripPolite(normFull)

        // 1. Offline voice recorder controls (start / stop / status)
        if (cleaned in START_RECORDING_PHRASES || START_RECORDING_REGEX.containsMatchIn(cleaned)) {
            return OfflineAssistantIntent.StartRecording
        }
        if (cleaned in STOP_RECORDING_PHRASES || STOP_RECORDING_REGEX.containsMatchIn(cleaned)) {
            return OfflineAssistantIntent.StopRecording
        }
        if (cleaned in setOf("estas grabando", "esta grabando", "estado de la grabacion", "sigue grabando")) {
            return OfflineAssistantIntent.RecordingStatus
        }

        // 2. Local notes / bloc de notas (save & read)
        if (cleaned in LIST_NOTES_PHRASES) {
            return OfflineAssistantIntent.ListNotes
        }
        if (cleaned in LIST_REMINDERS_PHRASES) {
            return OfflineAssistantIntent.ListReminders
        }
        for (pattern in SAVE_NOTE_PATTERNS) {
            val match = pattern.matchEntire(trimmed) ?: continue
            val noteText = match.groupValues[1].trim().trimEnd('.', '!', '?').take(MAX_NOTE_CHARS)
            if (noteText.length >= 2) {
                return OfflineAssistantIntent.SaveNote(
                    noteText.replaceFirstChar { it.uppercase(Locale.forLanguageTag("es")) },
                )
            }
        }

        // 3. Stopwatch
        if (hasAny(cleaned, "cronometro") &&
            hasAny(cleaned, "pon", "poner", "inicia", "iniciar", "abre", "abrir", "activa", "activar", "empieza")
        ) {
            return OfflineAssistantIntent.OpenStopwatch
        }

        // 4. Maps & directions (offline Google Maps / Waze via geo: URI)
        if (cleaned in setOf("abre el mapa", "abrir el mapa", "abre mapas", "abrir mapas", "abre google maps", "abrir google maps")) {
            return OfflineAssistantIntent.OpenMaps(query = null, navigate = false)
        }
        for (pattern in MAP_SEARCH_PATTERNS) {
            val match = pattern.matchEntire(cleaned) ?: continue
            val place = match.groupValues[1].trim().take(MAX_MAP_QUERY_CHARS)
            if (place.length >= 2) {
                return OfflineAssistantIntent.OpenMaps(query = place, navigate = false)
            }
        }
        for (pattern in MAP_NAV_PATTERNS) {
            val match = pattern.matchEntire(cleaned) ?: continue
            val place = match.groupValues[1].trim()
                .removeSuffix(" por favor")
                .removeSuffix(" en el mapa")
                .removeSuffix(" en google maps")
                .trim()
                .take(MAX_MAP_QUERY_CHARS)
            if (place.length >= 2 && place !in setOf("casa de", "la", "el", "inicio", "atras", "arriba", "abajo")) {
                return OfflineAssistantIntent.OpenMaps(query = place, navigate = true)
            }
        }

        // 5. Wake-up alarms (relative "despiértame en 30 min" or absolute "despiértame a las 7:30")
        matchWakeOrAlarm(trimmed, cleaned, nowMillis, timeZone)?.let { return it }

        // 6. Calendar events & reminders with date/time or relative duration
        matchReminderOrSchedule(trimmed, cleaned, nowMillis, timeZone)?.let { return it }

        // 7. Direct personal memory questions (guaranteed recall independent of LLM size)
        matchDirectMemoryQuestion(cleaned)?.let { return it }

        return null
    }

    /** Formats a safe `geo:0,0?q=...` URI for maps & directions (works offline with downloaded maps). */
    fun buildGeoUri(query: String): String {
        val encoded = URLEncoder.encode(query.trim().take(MAX_MAP_QUERY_CHARS), "UTF-8")
            .replace("+", "%20")
        return "geo:0,0?q=$encoded"
    }

    /** Resolves a [OfflineAssistantIntent.DirectMemoryRecall] against saved phone memories. */
    fun answerDirectMemoryRecall(
        intent: OfflineAssistantIntent.DirectMemoryRecall,
        memories: List<PhoneMemoryEntry>,
    ): String? {
        if (memories.isEmpty()) return null
        val byKey = intent.preferredTopicKey?.let { key ->
            memories.filter { it.topicKey.equals(key, ignoreCase = true) }
        }.orEmpty()
        val matches = if (byKey.isNotEmpty()) {
            byKey
        } else {
            PhoneMemoryPolicy.selectRelevantMemories(
                query = intent.query,
                memories = memories,
                maxItems = 4,
                maxChars = 600,
                requireMatch = true,
            )
        }
        if (matches.isEmpty()) return null
        return if (matches.size == 1) {
            "Según tu memoria guardada: ${matches.first().content}."
        } else {
            buildString {
                appendLine("Esto tengo guardado en tu memoria:")
                matches.forEach { appendLine("• ${it.content}") }
            }.trim()
        }
    }

    /** Formats saved notes or reminders from [PhoneMemoryRepository] for instant local display. */
    fun formatStoredItems(
        memories: List<PhoneMemoryEntry>,
        remindersOnly: Boolean,
    ): String {
        val filtered = if (remindersOnly) {
            memories.filter {
                it.topicKey.startsWith("reminder/") ||
                    normalize(it.content).startsWith("recordatorio") ||
                    normalize(it.content).startsWith("agenda")
            }
        } else {
            memories.filter {
                it.category == PhoneMemoryEntry.CATEGORY_NOTE || it.topicKey.startsWith("note/")
            }
        }.sortedByDescending { it.updatedAtMillis }.take(12)

        if (filtered.isEmpty()) {
            return if (remindersOnly) {
                "No tienes recordatorios ni eventos guardados en la memoria local."
            } else {
                "Todavía no tienes notas guardadas. Puedes decir «guarda en mi bloc de notas» seguido del texto."
            }
        }
        val header = if (remindersOnly) "Tus recordatorios y agenda guardados:" else "Tus notas guardadas:"
        return buildString {
            appendLine(header)
            filtered.forEach { entry -> appendLine("• ${entry.content}") }
        }.trim()
    }

    private fun matchWakeOrAlarm(
        rawTrimmed: String,
        cleaned: String,
        nowMillis: Long,
        timeZone: TimeZone,
    ): OfflineAssistantIntent? {
        val isWake = hasAny(cleaned, "despiertame", "despertame", "despertador")
        val isAlarm = hasAny(cleaned, "alarma") &&
            hasAny(cleaned, "pon", "poner", "crea", "crear", "programa", "programar", "configura", "configurar", "activa", "activar", "agrega")
        if (!isWake && !isAlarm) return null

        // Relative: "despiértame en 30 minutos" / "pon una alarma en 1 hora y media"
        parseRelativeSeconds(cleaned)?.let { deltaSeconds ->
            val targetMillis = nowMillis + deltaSeconds * 1_000L
            val cal = Calendar.getInstance(timeZone).apply { timeInMillis = targetMillis }
            val label = extractAlarmOrTimerLabel(rawTrimmed) ?: if (isWake) "Despertador" else null
            return OfflineAssistantIntent.SetAlarm(
                hour24 = cal.get(Calendar.HOUR_OF_DAY),
                minute = cal.get(Calendar.MINUTE),
                label = label,
            )
        }

        // Absolute clock time: "despiértame a las 7:30", "alarma a las 8 de la noche", "alarma a las 6 y media"
        parseClockTime(cleaned)?.let { (hour, minute) ->
            val label = extractAlarmOrTimerLabel(rawTrimmed) ?: if (isWake) "Despertador" else null
            return OfflineAssistantIntent.SetAlarm(hour24 = hour, minute = minute, label = label)
        }
        return null
    }

    private fun matchReminderOrSchedule(
        rawTrimmed: String,
        cleaned: String,
        nowMillis: Long,
        timeZone: TimeZone,
    ): OfflineAssistantIntent? {
        val isReminder = cleaned.startsWith("recuerdame ") ||
            cleaned.startsWith("avisame ") ||
            hasAny(cleaned, "crea un recordatorio", "crear recordatorio", "genera un recordatorio", "generar recordatorio", "pon un recordatorio", "poner recordatorio", "recordatorio para", "recordatorio de")
        val isAgenda = cleaned.startsWith("agenda ") ||
            cleaned.startsWith("agendar ") ||
            cleaned.startsWith("agendame ") ||
            cleaned.startsWith("programa una ") ||
            cleaned.startsWith("programa un ") ||
            hasAny(cleaned, "crea un evento", "crear evento", "agrega al calendario", "agregar al calendario", "anota en el calendario", "pon en el calendario")
        if (!isReminder && !isAgenda) return null

        // Case A: relative reminder ("recuérdame sacar el pan en 30 minutos", "avísame en 15 min") -> real ringing timer!
        val relativeSeconds = parseRelativeSeconds(cleaned)
        if (isReminder && relativeSeconds != null && relativeSeconds in 1..86_400 && !hasExplicitFutureDay(cleaned)) {
            val title = extractScheduleTitle(rawTrimmed)
            return OfflineAssistantIntent.SetTimer(
                seconds = relativeSeconds,
                label = title.ifBlank { "Recordatorio" }
                    .replaceFirstChar { it.uppercase(Locale.forLanguageTag("es")) }
                    .take(MAX_LABEL_CHARS),
            )
        }

        // Case B: dated/timed reminder or calendar event -> Calendar insert intent + local memory record
        val hasTimeOrDay = parseClockTime(cleaned) != null ||
            hasExplicitFutureDay(cleaned) ||
            hasAny(cleaned, "hoy") ||
            relativeSeconds != null
        if (!hasTimeOrDay) return null

        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)

        var explicitDateApplied = false
        when {
            PAST_TOMORROW.containsMatchIn(cleaned) -> {
                cal.add(Calendar.DAY_OF_YEAR, 2)
                explicitDateApplied = true
            }
            TOMORROW_DAY.containsMatchIn(cleaned) -> {
                cal.add(Calendar.DAY_OF_YEAR, 1)
                explicitDateApplied = true
            }
            IN_DAYS.containsMatchIn(cleaned) -> {
                val days = IN_DAYS.find(cleaned)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 365) ?: 1
                cal.add(Calendar.DAY_OF_YEAR, days)
                explicitDateApplied = true
            }
            DAY_OF_MONTH.containsMatchIn(cleaned) -> {
                val m = DAY_OF_MONTH.find(cleaned)!!
                val day = m.groupValues[1].toIntOrNull()?.coerceIn(1, 31)
                val monthName = m.groupValues[2].lowercase(Locale.ROOT)
                if (day != null) {
                    val monthIdx = MONTHS[monthName]
                    if (monthIdx != null) {
                        cal.set(Calendar.DAY_OF_MONTH, 1)
                        cal.set(Calendar.MONTH, monthIdx)
                        cal.set(Calendar.DAY_OF_MONTH, day.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
                        if (cal.timeInMillis < nowMillis - 12 * ONE_HOUR_MS) {
                            cal.add(Calendar.YEAR, 1)
                            cal.set(Calendar.DAY_OF_MONTH, day.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
                        }
                    } else {
                        val todayDay = cal.get(Calendar.DAY_OF_MONTH)
                        if (day < todayDay) {
                            cal.set(Calendar.DAY_OF_MONTH, 1)
                            cal.add(Calendar.MONTH, 1)
                        }
                        cal.set(Calendar.DAY_OF_MONTH, day.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
                    }
                    explicitDateApplied = true
                }
            }
            else -> {
                for ((name, targetDow) in WEEKDAYS) {
                    if (Regex("""\b(?:el\s+)?$name\b""").containsMatchIn(cleaned)) {
                        val currentDow = cal.get(Calendar.DAY_OF_WEEK)
                        var delta = (targetDow - currentDow + 7) % 7
                        if (delta == 0) delta = 7
                        cal.add(Calendar.DAY_OF_YEAR, delta)
                        explicitDateApplied = true
                        break
                    }
                }
            }
        }

        val clock = parseClockTime(cleaned)
        if (clock != null) {
            cal.set(Calendar.HOUR_OF_DAY, clock.first)
            cal.set(Calendar.MINUTE, clock.second)
            if (!explicitDateApplied && cal.timeInMillis <= nowMillis) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        } else if (relativeSeconds != null) {
            cal.timeInMillis = nowMillis + relativeSeconds * 1_000L
        } else {
            // Default to 09:00 on an explicit future date, or next full hour today.
            if (explicitDateApplied) {
                cal.set(Calendar.HOUR_OF_DAY, 9)
                cal.set(Calendar.MINUTE, 0)
            } else {
                cal.add(Calendar.HOUR_OF_DAY, 1)
                cal.set(Calendar.MINUTE, 0)
            }
        }

        val title = extractScheduleTitle(rawTrimmed).ifBlank {
            if (isReminder) "Recordatorio" else "Evento"
        }.replaceFirstChar { it.uppercase(Locale.forLanguageTag("es")) }.take(MAX_LABEL_CHARS)
        val startMillis = cal.timeInMillis
        val endMillis = startMillis + ONE_HOUR_MS
        val esLocale = Locale.forLanguageTag("es")
        val labelFmt = SimpleDateFormat("EEEE d 'de' MMMM 'a las' HH:mm", esLocale).apply {
            this.timeZone = timeZone
        }
        return OfflineAssistantIntent.ScheduleEvent(
            title = title,
            startMillis = startMillis,
            endMillis = endMillis,
            isReminder = isReminder,
            dateTimeLabel = labelFmt.format(Date(startMillis)),
        )
    }

    private fun matchDirectMemoryQuestion(cleaned: String): OfflineAssistantIntent.DirectMemoryRecall? {
        if (hasAny(
                cleaned,
                "que auto tengo", "cual es mi auto", "que carro tengo", "cual es mi carro",
                "que coche tengo", "cual es mi coche", "que modelo es mi auto",
                "recuerdas que auto tengo", "te acuerdas que auto tengo", "acuerdas de mi auto",
                "recuerdas cual es mi auto", "dime que auto tengo", "cual auto tengo",
            )
        ) {
            return OfflineAssistantIntent.DirectMemoryRecall(query = "auto", preferredTopicKey = "profile/car")
        }
        if (hasAny(cleaned, "como me llamo", "cual es mi nombre", "recuerdas mi nombre", "recuerdas como me llamo")) {
            return OfflineAssistantIntent.DirectMemoryRecall(query = "nombre", preferredTopicKey = "profile/name")
        }
        if (hasAny(cleaned, "donde vivo", "en que ciudad vivo", "de donde soy", "recuerdas donde vivo")) {
            return OfflineAssistantIntent.DirectMemoryRecall(query = "vivo", preferredTopicKey = "profile/location")
        }
        if (hasAny(cleaned, "donde trabajo", "en que trabajo", "a que me dedico", "recuerdas donde trabajo")) {
            return OfflineAssistantIntent.DirectMemoryRecall(query = "trabajo", preferredTopicKey = "profile/work")
        }
        return null
    }

    internal fun parseRelativeSeconds(norm: String): Int? {
        val m = RELATIVE_DURATION.find(norm) ?: return null
        val hRaw = m.groupValues[1]
        val hmRaw = m.groupValues[2]
        val mRaw = m.groupValues[3]
        val sRaw = m.groupValues[4]
        var totalSeconds = 0
        if (hRaw.isNotEmpty()) {
            val hours = when (hRaw.lowercase(Locale.ROOT)) {
                "un", "una" -> 1.0
                "media" -> 0.5
                else -> hRaw.toDoubleOrNull() ?: return null
            }
            totalSeconds += (hours * 3600).toInt()
            if (hmRaw.isNotEmpty()) {
                val extraMins = when (hmRaw.lowercase(Locale.ROOT)) {
                    "media" -> 30
                    "cuarto" -> 15
                    else -> hmRaw.toIntOrNull() ?: 0
                }
                totalSeconds += extraMins * 60
            }
        } else if (mRaw.isNotEmpty()) {
            val mins = when (mRaw.lowercase(Locale.ROOT)) {
                "un", "una" -> 1.0
                "medio", "media" -> 0.5
                else -> mRaw.toDoubleOrNull() ?: return null
            }
            totalSeconds += (mins * 60).toInt()
        } else if (sRaw.isNotEmpty()) {
            val secs = when (sRaw.lowercase(Locale.ROOT)) {
                "un", "una" -> 1
                else -> sRaw.toIntOrNull() ?: return null
            }
            totalSeconds += secs
        }
        return totalSeconds.takeIf { it in 1..86_400 }
    }

    internal fun parseClockTime(norm: String): Pair<Int, Int>? {
        val m = CLOCK_TIME.find(norm) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minColon = m.groupValues[2].toIntOrNull()
        val minWord = m.groupValues[3].lowercase(Locale.ROOT)
        val minCon = m.groupValues[4].toIntOrNull()
        val period = m.groupValues[5].lowercase(Locale.ROOT).replace(" ", "")
        val minute = when {
            minColon != null -> minColon
            minWord == "media" -> 30
            minWord == "cuarto" -> 15
            minCon != null -> minCon
            else -> 0
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        when (period) {
            "pm", "delatarde" -> if (hour in 1..11) hour += 12
            "delanoche" -> when {
                hour == 12 -> hour = 0
                hour in 1..11 -> hour += 12
            }
            "am", "delamanana", "delamadrugada" -> if (hour == 12) hour = 0
        }
        return hour to minute
    }

    private fun hasExplicitFutureDay(norm: String): Boolean =
        PAST_TOMORROW.containsMatchIn(norm) ||
            TOMORROW_DAY.containsMatchIn(norm) ||
            IN_DAYS.containsMatchIn(norm) ||
            DAY_OF_MONTH.containsMatchIn(norm) ||
            WEEKDAYS.keys.any { Regex("""\b(?:el\s+)?$it\b""").containsMatchIn(norm) }

    private fun extractAlarmOrTimerLabel(raw: String): String? {
        val match = Regex("""\b(?:para|con etiqueta|llamada|de)\s+([a-zA-ZÁÉÍÓÚÑáéíóúñ0-9 ,\-]{3,60})$""", RegexOption.IGNORE_CASE)
            .find(raw.trim().trimEnd('.')) ?: return null
        val candidate = match.groupValues[1].trim()
        val normCand = normalize(candidate)
        if (normCand in setOf("la manana", "la tarde", "la noche", "la madrugada") ||
            Regex("""^\d+\s*(?:minutos?|horas?|segundos?)""").containsMatchIn(normCand)
        ) {
            return null
        }
        return candidate.replaceFirstChar { it.uppercase(Locale.forLanguageTag("es")) }.take(MAX_LABEL_CHARS)
    }

    private fun extractScheduleTitle(raw: String): String {
        var text = raw.trim().trimEnd('.', '?', '!')
        text = text.replace(
            Regex(
                """^(?:(?:por favor|oye|hey|puedes|quiero que)[,\s]+)*(?:recu[eé]rdame|av[ií]same|ag[eé]ndame|agendar|agenda|crea un recordatorio|crear recordatorio|genera un recordatorio|generar recordatorio|pon un recordatorio|crea un evento|agrega al calendario|programa un[a]?)\s+(?:para\s+|de\s+|que\s+)?""",
                RegexOption.IGNORE_CASE,
            ),
            "",
        )
        // Strip clock-time fragments BEFORE day words so "a las 9 de la mañana" is removed cleanly.
        text = text
            .replace(
                Regex(
                    """\ba\s+la[s]?\s+\d{1,2}(?::\d{2}|\s+y\s+(?:media|cuarto)|\s+con\s+\d{1,2})?(?:\s*(?:a\.?\s*m\.?|p\.?\s*m\.?|de la ma[nñ]ana|de la tarde|de la noche|de la madrugada))?(?=\s|$|[,;.!?])""",
                    RegexOption.IGNORE_CASE,
                ),
                " ",
            )
            .replace(Regex("""\b(?:pasado\s+ma[nñ]ana|ma[nñ]ana|hoy)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\ben\s+\d+\s+d[ií]as?\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\bel\s+(?:d[ií]a\s+)?\d{1,2}(?:\s+de\s+[a-zA-Z]+)?\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\b(?:el\s+)?(?:lunes|martes|mi[eé]rcoles|jueves|viernes|s[aá]bado|domingo)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(
                Regex(
                    """\ben\s+(?:\d+|un[a]?|medi[oa])\s*(?:horas?|hrs?|minutos?|mins?|segundos?|segs?)(?:\s+y\s+(?:\d+|media|cuarto)(?:\s*(?:minutos?|mins?))?)?\b""",
                    RegexOption.IGNORE_CASE,
                ),
                " ",
            )
            .replace(Regex("""^\s*(?:para|de|que|en|a)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:para|de|en|el|la)\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(MULTISPACE, " ")
            .trim(' ', ',', '-', ':')
        return text
    }

    private fun stripPolite(norm: String): String =
        POLITE_PREFIX.replace(norm, "").removeSuffix(" por favor").trim()

    private fun hasAny(text: String, vararg needles: String): Boolean =
        needles.any { needle ->
            if (needle.contains(' ')) text.contains(needle)
            else Regex("""(?<![a-z0-9])${Regex.escape(needle)}(?![a-z0-9])""").containsMatchIn(text)
        }

    internal fun normalize(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return DIACRITICS.replace(decomposed, "")
            .lowercase(Locale.ROOT)
            .let { NON_ALNUM.replace(it, " ") }
            .let { MULTISPACE.replace(it, " ") }
            .trim()
    }
}
