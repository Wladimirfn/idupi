package com.idupi.app.data.inbox.ai

import com.idupi.app.data.phone.control.CommandOutcome
import com.idupi.app.data.phone.control.GlobalAction
import com.idupi.app.data.phone.control.PhoneCommand
import com.idupi.app.data.phone.control.PhoneSystemRules
import com.idupi.app.data.phone.control.SettingsScreen
import com.idupi.app.data.phone.control.SystemAction
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.ShellTopic
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One validated, non-destructive phone/shell action runnable completely offline. */
data class OfflineActionMatch(
    val command: PhoneCommand,
    val stepLabel: String,
)

/** Parsed output from the local LLM when it decides whether to invoke a local shell tool. */
data class ParsedOfflineAiResponse(
    val action: OfflineActionMatch?,
    val reply: String?,
)

/**
 * Pure, strictly allowlisted offline phone & shell action router.
 *
 * Enables IDUPI to execute safe local controls (`PhoneSystemController` +
 * `com.idupi.shell` uid 2000 + `OpenApp` + `Global`) when the PC server or
 * internet is unavailable — either directly in <1 ms via deterministic Spanish
 * matching or via structured `ACCION:` output from the on-device LLM.
 *
 * Security invariant: destructive or outbound commands (`uninstall`, `disable`,
 * `force_stop`, `message`, `reply`, `tap`, `type`) are NEVER constructible here.
 */
object OfflinePhoneActionPolicy {

    private const val LOCAL_CMD_ID = "local-offline"

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val PUNCTUATION = Regex("[^a-z0-9:%_ ]+")
    private val MULTISPACE = Regex("\\s+")
    private val THINK_BLOCK = Regex("""<think>[\s\S]*?(?:</think>|$)""", RegexOption.IGNORE_CASE)

    private val ACTION_LINE = Regex("""^(?:\*{0,2})ACCI[OÓ]N(?:\*{0,2})\s*[:\-]\s*(?:\*{0,2})\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val REPLY_LINE = Regex("""^(?:\*{0,2})RESPUESTA(?:\*{0,2})\s*[:\-]\s*(?:\*{0,2})\s*(.*)$""", RegexOption.IGNORE_CASE)

    private val PERCENT_PATTERN = Regex("""\b(\d{1,3})\s*%?""")
    private val ALARM_PATTERN = Regex("""\balarma\b.*?(\d{1,2})(?::(\d{2}))?\b""")
    private val TIMER_PATTERN = Regex("""\b(?:temporizador|timer|cuenta regresiva)\b.*?(\d{1,4})\s*(horas?|h|minutos?|mins?|m|segundos?|segs?|s)\b""")
    private val OPEN_APP_PATTERN = Regex(
        """^(?:abre|abreme|abrir|lanza|inicia|ejecuta|entra\s+a|entrar\s+a|metete\s+a)\s+(?:la\s+app\s+(?:de\s+)?|la\s+aplicacion\s+(?:de\s+)?|app\s+(?:de\s+)?|aplicacion\s+(?:de\s+)?|(?:el|la|los|las|mi)\s+)?([a-z0-9][a-z0-9 .+\-]{1,40})$""",
    )
    private val MEDIA_SEARCH_PATTERNS = listOf(
        Regex("""^(?:busca|buscame|buscar)\s+(?:la\s+cancion\s+|el\s+tema\s+|la\s+pista\s+|cancion\s+|tema\s+|musica\s+de\s+|una\s+cancion\s+de\s+)?(.+)$"""),
        Regex("""^(?:pon|ponme|poner|reproduce|reproduceme|reproducir)\s+(?:la\s+cancion\s+|el\s+tema\s+|la\s+pista\s+|cancion\s+|tema\s+|musica\s+de\s+|algo\s+de\s+)(.+)$"""),
        Regex("""^(?:reproduce|reproduceme|reproducir|escuchar|quiero\s+escuchar)\s+(.+)$"""),
        Regex("""^(?:pon|ponme|poner)\s+(.+?)\s+en\s+(spotify|youtube\s+music|youtube|samsung\s+music|apple\s+music)$"""),
    )
    private val PLAYER_SUFFIX_PATTERN = Regex("""^(.*?)\s+en\s+(spotify|youtube\s+music|youtube|samsung\s+music|apple\s+music)$""")

    private val POLITE_PREFIXES = listOf(
        "oye idupi ", "hey idupi ", "hola idupi ", "idupi ",
        "oye ", "hey ", "hola ",
        "por favor ", "porfa ",
        "me puedes ", "puedes ", "podrias ", "puedes por favor ",
        "quiero que ", "quiero ", "necesito que ", "necesito ",
        "ve y ", "hazme el favor de ",
    )
    private val POLITE_SUFFIXES = listOf(
        " por favor", " porfa", " ahora mismo", " ahora",
        " en el telefono", " en mi telefono", " en el celular", " en mi celular",
    )

    private val VAGUE_OPEN_TARGETS = setOf(
        "esta aplicacion", "esta app", "esa aplicacion", "esa app",
        "una aplicacion", "una app", "la aplicacion", "la app",
        "aplicacion", "app", "esto", "eso", "algo",
    )

    private val RESERVED_OPEN_TARGETS = setOf(
        "la linterna", "linterna",
        "las notificaciones", "notificaciones", "barra de notificaciones",
        "el panel rapido", "panel rapido", "ajustes rapidos", "los ajustes rapidos",
        "el wifi", "wifi", "el bluetooth", "bluetooth",
    ) + VAGUE_OPEN_TARGETS

    /**
     * Deterministic <1 ms Spanish reply for direct local clock/calendar questions
     * ("¿qué día es hoy?", "¿qué fecha es hoy?", "¿qué hora es?") so offline
     * answers are instant and 100% accurate without waiting for LLM decoding.
     * Returns null for relative dates ("mañana", "ayer"), alarms/timers, or
     * notification questions so those route to the command matcher or LLM.
     */
    fun matchLocalInfoReply(
        rawPrompt: String,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String? {
        val norm = normalize(rawPrompt)
        if (norm.isEmpty()) return null

        val cleanedForOpen = stripPoliteWrappers(norm)
        OPEN_APP_PATTERN.find(cleanedForOpen)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target in VAGUE_OPEN_TARGETS) {
                return "¿Qué aplicación quieres que abra? Dime su nombre, por ejemplo Spotify o WhatsApp."
            }
        }
        if (hasAny(
                norm,
                "manana", "ayer", "pasado", "proximo", "proxima", "siguiente",
                "alarma", "temporizador", "timer", "cuenta regresiva",
                "aviso", "avisos", "alerta", "alertas", "notificacion", "notificaciones",
                "mensaje", "mensajes", "escribio", "escribieron", "whatsapp", "correo",
                "reunion", "cumpleanos", "feriado", "navidad", "falta", "faltan",
                "cambia", "cambiar", "configura", "configurar", "ajusta", "ajustar",
                "actualiza", "actualizar", "noticias", "resumen", "pon", "poner",
            )
        ) {
            return null
        }

        if (norm.contains("a que hora")) return null

        val trimmed = norm.removeSuffix(" por favor").trim()
        val asksDate = endsWithAny(
            trimmed,
            "que dia es", "que dia es hoy", "que fecha es", "que fecha es hoy",
            "que dia de la semana es", "que dia de la semana es hoy",
            "a cuanto estamos", "a cuanto estamos hoy",
            "en que dia estamos", "en que fecha estamos",
            "dime la fecha", "dime el dia", "fecha de hoy", "fecha actual", "dia de hoy",
            "fecha y hora", "dia y hora", "que fecha y hora es", "que dia y hora es",
            "fecha y hora actual", "dia y hora actual",
        )
        val asksTime = endsWithAny(
            trimmed,
            "que hora es", "que hora es ahora", "que hora es hoy",
            "que hora son", "que horas son",
            "dime la hora", "hora actual", "la hora",
            "fecha y hora", "dia y hora", "que fecha y hora es", "que dia y hora es",
            "fecha y hora actual", "dia y hora actual",
        )
        if (!asksDate && !asksTime) return null

        val esLocale = Locale.forLanguageTag("es")
        val dateText = SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", esLocale).apply {
            this.timeZone = timeZone
        }.format(Date(nowMillis))
        val calendar = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val hour24 = calendar.get(Calendar.HOUR_OF_DAY)
        val minute = calendar.get(Calendar.MINUTE)
        val timeClause = if (hour24 == 1) {
            String.format(Locale.ROOT, "es la 1:%02d", minute)
        } else {
            String.format(Locale.ROOT, "son las %02d:%02d", hour24, minute)
        }

        return when {
            asksDate && asksTime -> "Hoy es $dateText y $timeClause."
            asksDate -> "Hoy es $dateText."
            else -> timeClause.replaceFirstChar { it.uppercase(esLocale) } + "."
        }
    }

    /**
     * Deterministic fast path for clear Spanish phone/shell commands.
     * Returns null for general questions or indirect phrasing so the on-device
     * LLM can handle them.
     */
    fun matchDirectCommand(rawPrompt: String): OfflineActionMatch? {
        val rawNorm = normalize(rawPrompt)
        if (rawNorm.isEmpty()) return null
        val norm = stripPoliteWrappers(rawNorm)
        if (norm.isEmpty()) return null

        // 1. Flashlight (torch) — require an action verb or bare "linterna" so
        // informational questions ("¿cuánta batería gasta la linterna?") pass through.
        if (norm.contains("linterna") || norm.contains("flash")) {
            val mode = when {
                hasAny(norm, "apaga", "apagar", "desactiva", "desactivar", "cierra", "quita", "off") -> "off"
                hasAny(norm, "prende", "prender", "enciende", "encender", "activa", "activar", "abre", "pon", "on") -> "on"
                norm == "linterna" || hasAny(norm, "alterna", "cambia", "toggle") -> "toggle"
                else -> null
            }
            if (mode != null) {
                return sys(SystemAction.TORCH, value = mode, label = "Linterna ($mode)")
            }
        }

        // 2. Volume
        if (norm.contains("volumen")) {
            val stream = when {
                hasAny(norm, "alarma") -> "alarm"
                hasAny(norm, "timbre", "tono", "llamada") -> "ring"
                hasAny(norm, "notificacion", "notificaciones") -> "notification"
                else -> "media"
            }
            val percent = extractPercent(norm)
            val value = when {
                percent != null -> percent.toString()
                hasAny(norm, "sube", "subir", "subele", "subelo", "aumenta", "mas", "arriba", "alto", "maximo") ->
                    if (norm.contains("maximo")) "100" else "up"
                hasAny(norm, "baja", "bajar", "bajale", "bajalo", "disminuye", "menos", "abajo", "bajo", "minimo") ->
                    if (norm.contains("minimo")) "10" else "down"
                hasAny(norm, "desilencia", "reactiva", "devuelve", "unmute") -> "unmute"
                hasAny(norm, "silencia", "silenciar", "mute", "mutea", "quita", "apaga", "sin") -> "mute"
                else -> null
            }
            if (value != null) {
                return sys(SystemAction.VOLUME, value = value, stream = stream, label = "Volumen ($stream: $value)")
            }
        }

        // 3. Ringer mode
        if (hasAny(norm, "silencio", "silencioso", "mudo") &&
            hasAny(norm, "pon", "ponlo", "modo", "pasa", "activa", "telefono", "celular", "timbre")
        ) {
            val mode = if (hasAny(norm, "quita", "desactiva", "saca")) "normal" else "silent"
            return sys(SystemAction.RINGER, value = mode, label = "Timbre ($mode)")
        }
        if (hasAny(norm, "vibrar", "vibracion") &&
            hasAny(norm, "pon", "ponlo", "modo", "pasa", "activa", "telefono", "celular", "timbre")
        ) {
            return sys(SystemAction.RINGER, value = "vibrate", label = "Timbre (vibrar)")
        }
        if (hasAny(norm, "sonido normal", "timbre normal", "quita el silencio", "quitar silencio", "sacar silencio")) {
            return sys(SystemAction.RINGER, value = "normal", label = "Timbre (normal)")
        }

        // 4. Media playback (transport controls: next, previous, pause, play/resume)
        val hasMediaNoun = hasAny(norm, "musica", "cancion", "pista", "tema", "audio", "reproduccion", "spotify")
        val mediaTransport = when {
            norm in setOf("pausa", "pon pausa", "pon en pausa", "pausala", "pausalo", "deten la musica", "para la musica") -> "pause"
            norm in setOf(
                "siguiente", "pon la siguiente", "otra cancion", "otro tema",
                "cambia la cancion", "cambiame la cancion", "cambiar cancion", "cambiar la cancion",
                "pasa la cancion", "pasame la cancion", "pasa el tema", "salta la cancion", "saltar cancion",
            ) -> "next"
            norm in setOf(
                "anterior", "pon la anterior", "cancion anterior", "pista anterior", "tema anterior",
                "vuelve a la anterior", "devuelve la cancion", "regresa la cancion",
            ) -> "previous"
            norm in setOf("reanuda", "reanudar", "play", "pon musica", "pon la musica", "reproduce la musica", "sigue la musica") -> "play"
            hasMediaNoun && hasAny(norm, "pausa", "pausar", "pausala", "deten", "detener", "para", "parar", "frena") -> "pause"
            hasMediaNoun && hasAny(norm, "siguiente", "proxima", "cambia", "cambiame", "cambiar", "pasa", "pasame", "pasar", "salta", "saltar", "adelanta", "otra", "otro") -> "next"
            hasMediaNoun && hasAny(norm, "anterior", "previa", "atras", "vuelve", "devuelve", "regresa") -> "previous"
            hasMediaNoun && hasAny(norm, "reanuda", "reanudar", "continua", "continuar", "sigue", "play") && !norm.startsWith("abre") -> "play"
            else -> null
        }
        if (mediaTransport != null) {
            return sys(SystemAction.MEDIA, value = mediaTransport, label = "Multimedia ($mediaTransport)")
        }

        // 5. Typed shell system toggles (via com.idupi.shell uid 2000)
        if (hasAny(norm, "wifi", "wi fi")) {
            toggleValue(norm)?.let { value ->
                return sys(SystemAction.WIFI, value = value, label = "Shell · Wi-Fi ($value)")
            }
        }
        if (norm.contains("bluetooth")) {
            toggleValue(norm)?.let { value ->
                return sys(SystemAction.BLUETOOTH, value = value, label = "Shell · Bluetooth ($value)")
            }
        }
        if (hasAny(norm, "no molestar", "dnd")) {
            toggleValue(norm)?.let { value ->
                return sys(SystemAction.DND, value = value, label = "Shell · No molestar ($value)")
            }
        }
        if (hasAny(norm, "ahorro de bateria", "ahorro bateria", "modo ahorro")) {
            toggleValue(norm)?.let { value ->
                return sys(SystemAction.POWER_SAVER, value = value, label = "Shell · Ahorro de batería ($value)")
            }
        }
        if (norm.contains("rotacion")) {
            toggleValue(norm)?.let { value ->
                return sys(SystemAction.ROTATION, value = value, label = "Shell · Rotación ($value)")
            }
        }
        if (hasAny(norm, "modo oscuro", "tema oscuro")) {
            toggleValue(norm)?.let { value ->
                return sys(SystemAction.DARK_MODE, value = value, label = "Shell · Modo oscuro ($value)")
            }
        }
        if (hasAny(norm, "modo claro", "tema claro")) {
            return sys(SystemAction.DARK_MODE, value = "off", label = "Shell · Modo claro")
        }
        if (norm.contains("brillo")) {
            val value = when {
                hasAny(norm, "auto", "automatico") -> "auto"
                extractPercent(norm) != null -> extractPercent(norm).toString()
                hasAny(norm, "maximo", "al maximo", "tope") -> "100"
                hasAny(norm, "sube", "subir", "subele", "aumenta", "mas", "alto") -> "85"
                hasAny(norm, "minimo", "al minimo") -> "15"
                hasAny(norm, "baja", "bajar", "bajale", "disminuye", "menos", "bajo") -> "25"
                else -> null
            }
            if (value != null) {
                return sys(SystemAction.BRIGHTNESS, value = value, label = "Shell · Brillo ($value)")
            }
        }

        // 6. Alarm & Timer
        ALARM_PATTERN.find(norm)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull()
            val minute = match.groupValues[2].toIntOrNull() ?: 0
            if (hour != null && hour in 0..23 && minute in 0..59) {
                val formatted = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
                return sys(SystemAction.ALARM, value = formatted, label = "Alarma ($formatted)")
            }
        }
        TIMER_PATTERN.find(norm)?.let { match ->
            val amount = match.groupValues[1].toIntOrNull()
            val unit = match.groupValues[2]
            if (amount != null && amount > 0) {
                val seconds = when {
                    unit.startsWith("h") -> amount * 3600
                    unit.startsWith("m") -> amount * 60
                    else -> amount
                }
                if (seconds in PhoneSystemRules.MIN_TIMER_SECONDS..PhoneSystemRules.MAX_TIMER_SECONDS) {
                    return sys(SystemAction.TIMER, value = seconds.toString(), label = "Temporizador (${amount} $unit)")
                }
            }
        }

        // 7. Shell info & cache trim (com.idupi.shell uid 2000)
        if (hasAny(norm, "bateria") &&
            (norm == "bateria" || hasAny(norm, "cuanta", "como esta", "nivel", "porcentaje", "estado", "queda", "tengo", "revisa", "dime", "ver"))
        ) {
            return shell(ShellOperation.Info(ShellTopic.BATTERY), "Shell · Batería")
        }
        if (hasAny(norm, "ram", "memoria") &&
            (norm == "ram" || hasAny(norm, "cuanta", "como esta", "uso", "libre", "disponible", "estado", "tengo", "revisa", "dime", "ver"))
        ) {
            return shell(ShellOperation.Info(ShellTopic.MEMORY), "Shell · Memoria RAM")
        }
        if (hasAny(norm, "almacenamiento", "espacio", "disco") &&
            hasAny(norm, "cuanto", "como esta", "libre", "disponible", "estado", "tengo", "revisa", "dime", "ver")
        ) {
            return shell(ShellOperation.Info(ShellTopic.STORAGE), "Shell · Almacenamiento")
        }
        if (hasAny(norm, "limpia", "limpiar", "borra", "borrar", "libera", "liberar") &&
            hasAny(norm, "cache", "caches", "basura")
        ) {
            return shell(ShellOperation.TrimCaches, "Shell · Limpiar caché")
        }
        if (hasAny(norm, "estado del telefono", "estado del celular", "estado del equipo", "estado del sistema", "como esta el telefono", "como esta el celular")) {
            return sys(SystemAction.STATE, value = null, label = "Shell · Estado del sistema")
        }

        // 8. Safe global navigation & fixed Settings screens
        if (hasAny(norm, "ir al inicio", "ve al inicio", "volver al inicio", "pantalla de inicio")) {
            return OfflineActionMatch(
                command = PhoneCommand.Global(LOCAL_CMD_ID, null, GlobalAction.HOME),
                stepLabel = "Ir al inicio",
            )
        }
        if (hasAny(norm, "volver atras", "ir atras", "ve atras", "regresa atras")) {
            return OfflineActionMatch(
                command = PhoneCommand.Global(LOCAL_CMD_ID, null, GlobalAction.BACK),
                stepLabel = "Volver atrás",
            )
        }
        if (hasAny(norm, "apps recientes", "aplicaciones recientes", "ventanas recientes")) {
            return OfflineActionMatch(
                command = PhoneCommand.Global(LOCAL_CMD_ID, null, GlobalAction.RECENTS),
                stepLabel = "Aplicaciones recientes",
            )
        }
        if (hasAny(norm, "abre las notificaciones", "abrir notificaciones", "baja las notificaciones", "muestra las notificaciones")) {
            return OfflineActionMatch(
                command = PhoneCommand.Global(LOCAL_CMD_ID, null, GlobalAction.NOTIFICATIONS),
                stepLabel = "Abrir notificaciones",
            )
        }
        if (hasAny(norm, "ajustes rapidos", "panel rapido")) {
            return OfflineActionMatch(
                command = PhoneCommand.Global(LOCAL_CMD_ID, null, GlobalAction.QUICK_SETTINGS),
                stepLabel = "Abrir ajustes rápidos",
            )
        }
        if (hasAny(norm, "cuidado del dispositivo")) {
            return OfflineActionMatch(
                command = PhoneCommand.Settings(LOCAL_CMD_ID, null, SettingsScreen.DEVICE_CARE),
                stepLabel = "Abrir cuidado del dispositivo",
            )
        }
        if (hasAny(norm, "ajustes de almacenamiento", "configuracion de almacenamiento")) {
            return OfflineActionMatch(
                command = PhoneCommand.Settings(LOCAL_CMD_ID, null, SettingsScreen.STORAGE),
                stepLabel = "Abrir ajustes de almacenamiento",
            )
        }
        if (hasAny(norm, "ajustes de bateria", "uso de bateria")) {
            return OfflineActionMatch(
                command = PhoneCommand.Settings(LOCAL_CMD_ID, null, SettingsScreen.BATTERY),
                stepLabel = "Abrir uso de batería",
            )
        }
        if (hasAny(norm, "ajustes de aplicaciones", "lista de aplicaciones")) {
            return OfflineActionMatch(
                command = PhoneCommand.Settings(LOCAL_CMD_ID, null, SettingsScreen.APPS),
                stepLabel = "Abrir aplicaciones",
            )
        }

        // 9. Song / artist search in local/installed music player (works with offline playlists too)
        matchMediaSearch(norm)?.let { return it }

        // 10. Open app by display name (with polite wrappers and articles already stripped)
        OPEN_APP_PATTERN.find(norm)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target.isNotEmpty() && target !in RESERVED_OPEN_TARGETS) {
                return OfflineActionMatch(
                    command = PhoneCommand.OpenApp(LOCAL_CMD_ID, null, target),
                    stepLabel = "Abrir $target",
                )
            }
        }

        return null
    }

    /**
     * Parses structured `ACCION:` / `RESPUESTA:` or free-form conversational
     * output from the local LLM, preserving multi-line replies (such as poems
     * or bullet lists) while strictly enforcing the safe action allowlist.
     */
    fun parseModelActionAndReply(rawOutput: String): ParsedOfflineAiResponse {
        val withoutThink = THINK_BLOCK.replace(rawOutput, "").trim()
        if (withoutThink.isBlank()) return ParsedOfflineAiResponse(null, null)

        var actionSpec: String? = null
        var sawReplyHeader = false
        val replyLines = mutableListOf<String>()
        val extraLines = mutableListOf<String>()

        for (rawLine in withoutThink.replace("\r\n", "\n").split('\n')) {
            val line = rawLine.trimEnd()
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (sawReplyHeader && replyLines.isNotEmpty()) {
                    replyLines += ""
                } else if (!sawReplyHeader && extraLines.isNotEmpty()) {
                    extraLines += ""
                }
                continue
            }
            ACTION_LINE.matchEntire(trimmed)?.let { match ->
                actionSpec = match.groupValues[1].trim()
                continue
            }
            REPLY_LINE.matchEntire(trimmed)?.let { match ->
                sawReplyHeader = true
                val firstLine = match.groupValues[1].trim()
                if (firstLine.isNotEmpty()) {
                    replyLines += firstLine
                }
                continue
            }
            if (sawReplyHeader) {
                replyLines += trimmed
            } else {
                extraLines += trimmed
            }
        }

        val action = actionSpec?.let(::parseAllowlistedActionSpec)
        val rawReply = when {
            replyLines.isNotEmpty() -> replyLines.joinToString("\n").trim()
            extraLines.isNotEmpty() -> extraLines.joinToString("\n").trim()
            action != null -> null
            else -> withoutThink
        }
        val cleanReply = rawReply?.let(OnDeviceSummaryPolicy::sanitizeOfflineReply)
        return ParsedOfflineAiResponse(action = action, reply = cleanReply)
    }

    /**
     * Returns true when the owner's prompt looks like a phone/device/media/app
     * control request that benefits from the structured `ACCION:` prompt; returns
     * false for creative or open-ended conversation ("dame un poema", "hablemos",
     * "explícame...") so the local model runs in lean conversational mode.
     */
    fun looksLikeDeviceAction(rawPrompt: String): Boolean {
        val norm = normalize(rawPrompt)
        if (norm.isEmpty()) return false
        if (hasAny(
                norm,
                "poema", "poesia", "verso", "versos", "historia", "cuento", "chiste",
                "conversemos", "conversar", "hablemos", "charlemos", "platicar", "platiquemos",
                "explicame", "explica", "que opinas", "que piensas", "redactame", "redacta",
                "escribe un", "escribeme un", "dame ideas",
            )
        ) {
            return false
        }
        return hasAny(
            norm,
            "linterna", "flash", "modo oscuro", "brillo", "pantalla",
            "volumen", "modo silencio", "silencioso", "vibrar", "timbre",
            "spotify", "youtube", "reproduce", "reproducir", "pausa", "pausar",
            "wifi", "wi fi", "bluetooth", "molestar", "dnd", "ahorro", "rotacion",
            "bateria", "ram", "almacenamiento", "espacio", "cache",
            "alarma", "temporizador", "timer", "cronometro", "despiertame",
            "mapa", "mapas", "indicaciones", "grabador", "grabadora", "calendario",
            "abre", "abreme", "abrir", "lanza", "inicia", "app", "aplicacion",
            "ajustes", "configuracion", "notificaciones", "ir al inicio", "pantalla de inicio",
            "telefono", "celular", "equipo",
        ) || (
            hasAny(norm, "musica", "cancion", "pista") &&
                hasAny(norm, "pon", "poner", "ponme", "reproduce", "cambia", "cambiame", "pasa", "siguiente", "anterior", "busca", "buscame", "deten", "para", "pausa", "sube", "baja")
            )
    }

    internal fun parseAllowlistedActionSpec(rawSpec: String): OfflineActionMatch? {
        val norm = normalize(rawSpec)
        if (norm.isEmpty() || norm in setOf("ninguna", "ninguno", "none", "null", "na")) return null
        val tokens = norm.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        val cmd = tokens[0]
        val arg = tokens.getOrNull(1)
        return when (cmd) {
            "linterna", "torch" -> when (arg) {
                "on", "encender", "prender" -> sys(SystemAction.TORCH, "on", label = "Linterna (on)")
                "off", "apagar" -> sys(SystemAction.TORCH, "off", label = "Linterna (off)")
                "toggle", null -> sys(SystemAction.TORCH, "toggle", label = "Linterna")
                else -> null
            }
            "volumen", "volume" -> {
                val value = when (arg) {
                    "up", "subir" -> "up"
                    "down", "bajar" -> "down"
                    "mute", "silenciar" -> "mute"
                    "unmute", "desilenciar" -> "unmute"
                    else -> PhoneSystemRules.parsePercent(arg?.trimEnd('%'))?.toString()
                } ?: return null
                sys(SystemAction.VOLUME, value = value, stream = "media", label = "Volumen ($value)")
            }
            "timbre", "ringer" -> when (arg) {
                "silencio", "silent" -> sys(SystemAction.RINGER, "silent", label = "Timbre (silencio)")
                "vibrar", "vibracion", "vibrate" -> sys(SystemAction.RINGER, "vibrate", label = "Timbre (vibrar)")
                "normal", "sonido" -> sys(SystemAction.RINGER, "normal", label = "Timbre (normal)")
                else -> null
            }
            "musica", "media" -> when (arg) {
                "play_pause", "toggle" -> sys(SystemAction.MEDIA, "play_pause", label = "Multimedia")
                "pause", "pausa", "pausar" -> sys(SystemAction.MEDIA, "pause", label = "Pausar música")
                "play", "reproducir" -> sys(SystemAction.MEDIA, "play", label = "Reproducir música")
                "next", "siguiente" -> sys(SystemAction.MEDIA, "next", label = "Siguiente canción")
                "previous", "anterior" -> sys(SystemAction.MEDIA, "previous", label = "Canción anterior")
                else -> null
            }
            "wifi" -> parseToggle(arg)?.let { sys(SystemAction.WIFI, it, label = "Shell · Wi-Fi ($it)") }
            "bluetooth" -> parseToggle(arg)?.let { sys(SystemAction.BLUETOOTH, it, label = "Shell · Bluetooth ($it)") }
            "brillo", "brightness" -> when {
                arg == "auto" || arg == "automatico" -> sys(SystemAction.BRIGHTNESS, "auto", label = "Shell · Brillo (auto)")
                PhoneSystemRules.parsePercent(arg?.trimEnd('%')) != null -> {
                    val pct = PhoneSystemRules.parsePercent(arg?.trimEnd('%')).toString()
                    sys(SystemAction.BRIGHTNESS, pct, label = "Shell · Brillo ($pct%)")
                }
                else -> null
            }
            "oscuro", "dark_mode" -> parseToggle(arg)?.let { sys(SystemAction.DARK_MODE, it, label = "Shell · Modo oscuro ($it)") }
            "dnd", "no_molestar" -> parseToggle(arg)?.let { sys(SystemAction.DND, it, label = "Shell · No molestar ($it)") }
            "ahorro", "power_saver" -> parseToggle(arg)?.let { sys(SystemAction.POWER_SAVER, it, label = "Shell · Ahorro ($it)") }
            "rotacion", "rotation" -> parseToggle(arg)?.let { sys(SystemAction.ROTATION, it, label = "Shell · Rotación ($it)") }
            "estado", "state" -> sys(SystemAction.STATE, null, label = "Shell · Estado del sistema")
            "bateria", "battery" -> shell(ShellOperation.Info(ShellTopic.BATTERY), "Shell · Batería")
            "ram", "memoria", "memory" -> shell(ShellOperation.Info(ShellTopic.MEMORY), "Shell · Memoria RAM")
            "almacenamiento", "storage" -> shell(ShellOperation.Info(ShellTopic.STORAGE), "Shell · Almacenamiento")
            "limpiar_cache", "trim_caches" -> shell(ShellOperation.TrimCaches, "Shell · Limpiar caché")
            "limpiar" -> if (arg == "cache" || arg == "caches") {
                shell(ShellOperation.TrimCaches, "Shell · Limpiar caché")
            } else {
                null
            }
            "buscar_musica", "media_search", "reproducir" -> {
                val query = rawSpec.trim().substringAfter(' ', "").trim().take(PhoneSystemRules.MAX_MEDIA_QUERY_CHARS)
                if (query.isNotEmpty()) {
                    sys(SystemAction.MEDIA_SEARCH, value = query, label = "Buscar música ($query)")
                } else {
                    null
                }
            }
            "buscar" -> if (arg == "musica" || arg == "cancion") {
                val afterCmd = rawSpec.trim().substringAfter(' ', "").trim()
                val query = afterCmd.substringAfter(' ', "").trim().take(PhoneSystemRules.MAX_MEDIA_QUERY_CHARS)
                if (query.isNotEmpty()) {
                    sys(SystemAction.MEDIA_SEARCH, value = query, label = "Buscar música ($query)")
                } else {
                    null
                }
            } else {
                null
            }
            "abrir", "open" -> {
                val appName = rawSpec.trim().substringAfter(' ', "").trim().take(40)
                if (appName.isNotEmpty() && normalize(appName) !in RESERVED_OPEN_TARGETS) {
                    OfflineActionMatch(PhoneCommand.OpenApp(LOCAL_CMD_ID, null, appName), "Abrir $appName")
                } else {
                    null
                }
            }
            else -> null
        }
    }

    /** Formats a local command outcome into clean neutral Spanish suitable for bubble + TTS. */
    fun formatCommandOutcome(command: PhoneCommand, outcome: CommandOutcome): String {
        if (!outcome.ok) {
            return outcome.error?.takeIf { it.isNotBlank() }
                ?: "No se pudo ejecutar esa acción en el teléfono."
        }
        val text = (outcome.result as? JsonObject)
            ?.get("text")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()
            .orEmpty()

        if (command is PhoneCommand.SystemControl && command.action == SystemAction.STATE && text.isNotEmpty()) {
            return formatSystemState(text)
        }
        if (text.isNotEmpty()) return text

        return when (command) {
            is PhoneCommand.OpenApp -> "Abriendo ${command.app}."
            is PhoneCommand.Global -> "Listo."
            else -> "Acción ejecutada en el teléfono."
        }
    }

    /**
     * Returns true only when the owner's prompt actually asks about recent
     * messages, alerts, or notifications — keeping untrusted notification text
     * out of action-capable local LLM prompts (prevents indirect prompt injection).
     */
    fun shouldIncludeAlertsContext(rawPrompt: String): Boolean {
        val norm = normalize(rawPrompt)
        return hasAny(
            norm,
            "aviso", "avisos", "alerta", "alertas", "notificacion", "notificaciones",
            "mensaje", "mensajes", "escribio", "escribieron", "whatsapp", "correo",
            "correos", "mail", "chat", "chats", "pendiente", "pendientes", "quien",
        )
    }

    private fun formatSystemState(tsv: String): String {
        val map = linkedMapOf<String, String>()
        for (line in tsv.lines()) {
            val parts = line.split('\t', limit = 2)
            if (parts.size == 2) map[parts[0].trim()] = parts[1].trim()
        }
        if (map.isEmpty()) return tsv
        val parts = mutableListOf<String>()
        map["volumeMedia"]?.let { parts += "volumen multimedia $it" }
        map["ringer"]?.let {
            val label = when (it) {
                "silent" -> "silencio"
                "vibrate" -> "vibración"
                else -> "normal"
            }
            parts += "timbre en $label"
        }
        map["torch"]?.takeIf { it == "on" || it == "off" }?.let {
            parts += if (it == "on") "linterna encendida" else "linterna apagada"
        }
        map["wifi"]?.let { parts += if (it == "on") "Wi-Fi activado" else "Wi-Fi desactivado" }
        map["bluetooth"]?.let { parts += if (it == "on") "Bluetooth activado" else "Bluetooth desactivado" }
        map["brightness"]?.let { parts += "brillo $it" }
        map["dnd"]?.takeIf { it != "off" }?.let { parts += "No molestar activado" }
        map["powerSaver"]?.takeIf { it == "on" }?.let { parts += "ahorro de batería activado" }
        if (parts.isEmpty()) return tsv
        val sentence = parts.joinToString(", ")
        return sentence.replaceFirstChar { it.uppercase(Locale.ROOT) } + "."
    }

    private fun matchMediaSearch(norm: String): OfflineActionMatch? {
        if (hasAny(norm, "en internet", "en google", "en la web", "archivo", "archivos", "contacto", "contactos")) {
            return null
        }
        val mentionsMusicOrPlayer = hasAny(
            norm,
            "cancion", "tema", "pista", "musica", "spotify", "youtube music", "samsung music", "apple music",
            "reproduce", "reproduceme", "reproducir", "escuchar",
        )
        if (!mentionsMusicOrPlayer) return null

        for (pattern in MEDIA_SEARCH_PATTERNS) {
            val match = pattern.matchEntire(norm) ?: continue
            val rawQuery = match.groupValues[1].trim()
            val explicitPlayer = match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
            val (query, playerHint) = if (explicitPlayer != null) {
                rawQuery to explicitPlayer
            } else {
                PLAYER_SUFFIX_PATTERN.matchEntire(rawQuery)?.let { suffix ->
                    suffix.groupValues[1].trim() to suffix.groupValues[2].trim()
                } ?: (rawQuery to null)
            }
            val cleanQuery = query
                .removePrefix("de ")
                .removePrefix("la ")
                .removePrefix("el ")
                .trim()
                .take(PhoneSystemRules.MAX_MEDIA_QUERY_CHARS)
            if (cleanQuery.length < 2 || cleanQuery in setOf("musica", "cancion", "tema", "pista", "siguiente", "anterior", "pausa")) {
                continue
            }
            return sys(
                action = SystemAction.MEDIA_SEARCH,
                value = cleanQuery,
                commandLabel = playerHint,
                label = "Buscar música ($cleanQuery)",
            )
        }
        return null
    }

    private fun stripPoliteWrappers(norm: String): String {
        var current = norm.trim()
        var changed = true
        while (changed && current.isNotEmpty()) {
            changed = false
            for (prefix in POLITE_PREFIXES) {
                if (current.startsWith(prefix)) {
                    current = current.removePrefix(prefix).trim()
                    changed = true
                    break
                }
            }
            for (suffix in POLITE_SUFFIXES) {
                if (current.endsWith(suffix)) {
                    current = current.removeSuffix(suffix).trim()
                    changed = true
                    break
                }
            }
        }
        return current
    }

    private fun sys(
        action: SystemAction,
        value: String?,
        stream: String? = null,
        commandLabel: String? = null,
        label: String,
    ) = OfflineActionMatch(
        command = PhoneCommand.SystemControl(
            id = LOCAL_CMD_ID,
            expiresAt = null,
            action = action,
            value = value,
            stream = stream,
            label = commandLabel,
        ),
        stepLabel = label,
    )

    private fun shell(operation: ShellOperation, label: String) = OfflineActionMatch(
        command = PhoneCommand.Shell(
            id = LOCAL_CMD_ID,
            expiresAt = null,
            operation = operation,
        ),
        stepLabel = label,
    )

    private fun toggleValue(norm: String): String? = when {
        hasAny(norm, "apaga", "desactiva", "desconecta", "quita", "cierra", "bloquea", "off") -> "off"
        hasAny(norm, "prende", "enciende", "activa", "conecta", "pon", "habilita", "on") -> "on"
        else -> null
    }

    private fun parseToggle(raw: String?): String? = when (raw) {
        "on", "encender", "activar", "prender" -> "on"
        "off", "apagar", "desactivar" -> "off"
        else -> null
    }

    private fun extractPercent(norm: String): Int? =
        PERCENT_PATTERN.find(norm)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 }

    private fun endsWithAny(text: String, vararg suffixes: String): Boolean =
        suffixes.any { suffix -> text == suffix || text.endsWith(" $suffix") }

    private fun hasAny(text: String, vararg needles: String): Boolean =
        needles.any { needle ->
            if (needle.contains(' ')) text.contains(needle)
            else Regex("""\b${Regex.escape(needle)}\b""").containsMatchIn(text)
        }

    internal fun normalize(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return DIACRITICS.replace(decomposed, "")
            .lowercase(Locale.ROOT)
            .let { PUNCTUATION.replace(it, " ") }
            .let { MULTISPACE.replace(it, " ") }
            .trim()
    }
}
