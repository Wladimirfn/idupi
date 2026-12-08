package com.idupi.app.data.car

import com.idupi.app.data.inbox.InboxConversationNormalizer
import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import com.idupi.app.data.phone.offline.OfflineAssistantPolicy
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import java.text.Normalizer

/** Icon hint for Android Auto media browser items. */
enum class CarIconKind {
    ALERTS,
    ASSISTANT,
    RECORDINGS,
    PLAY,
    MIC,
    STOP,
    NOTES,
    STATUS,
}

/** Pure representation of one Android Auto media browser entry. */
data class CarBrowseNode(
    val id: String,
    val title: String,
    val subtitle: String,
    val browsable: Boolean,
    val iconKind: CarIconKind,
    val groupTitle: String? = null,
    val preferGrid: Boolean = false,
)

/** Grouped open driving alerts belonging to one conversation/sender. */
data class CarAlertGroup(
    val conversationKey: String,
    val appLabel: String,
    val senderLabel: String,
    val items: List<InboxItem>,
    val highestImportanceRank: Int,
) {
    val count: Int get() = items.size
    val newest: InboxItem get() = items.first()
}

/** Partition of open alerts into driving-relevant groups vs. filtered distraction noise. */
data class DrivingAlertsPartition(
    val relevantItems: List<InboxItem>,
    val groups: List<CarAlertGroup>,
    val filteredNoiseCount: Int,
)

/** Pure metadata for a saved `.m4a` voice recording in `Music/IDUPI-Grabaciones`. */
data class CarRecordingEntry(
    val id: String,
    val displayName: String,
    val durationLabel: String,
    val uriString: String,
)

/**
 * Pure Kotlin policy layer for IDUPI's Android Auto media browser, driving
 * noise filtering, conversation grouping, and natural Spanish TTS briefings
 * (zero Android framework imports for JVM testing).
 *
 * Strictly enforces Android Auto's root rule: every item under [ROOT_ID]
 * MUST have `browsable = true` so the car head unit never stalls on "Loading".
 */
object CarAudioPolicy {

    const val ROOT_ID = "idupi_car_root"
    const val TAB_ALERTS = "idupi_tab_alerts"
    const val TAB_ASSISTANT = "idupi_tab_assistant"
    const val TAB_RECORDINGS = "idupi_tab_recordings"

    const val ITEM_PLAY_ALERTS_BRIEFING = "idupi_play_alerts_briefing"
    const val ITEM_ALERT_PREFIX = "idupi_alert:"
    const val ITEM_LISTEN_DIRECT = "idupi_listen_direct"
    const val ITEM_ASK_ASSISTANT_CARD = "idupi_ask_assistant_card"
    const val ITEM_REPEAT_LAST_ANSWER = "idupi_repeat_last_answer"
    const val ITEM_READ_NOTES_REMINDERS = "idupi_read_notes_reminders"
    const val ITEM_TOGGLE_RECORDER = "idupi_toggle_recorder"
    const val ITEM_SPEAK_STATUS = "idupi_speak_status"
    const val ITEM_EMPTY_RECORDINGS = "idupi_empty_recordings"
    const val ITEM_RECORDING_PREFIX = "idupi_rec:"

    private const val MAX_ALERT_ITEMS = 12
    private const val MAX_RECORDING_ITEMS = 15
    private const val MAX_TTS_CHARS = 700

    private val MARKDOWN_LINK = Regex("""\[([^\]]+)]\(([^)]+)\)""")
    private val BARE_URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val MARKDOWN_TOKENS = Regex("""[*_`#~>]+""")
    private val BULLET_PREFIX = Regex("""(?m)^\s*[-•]\s+""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val COMBINING_MARKS = Regex("""\p{Mn}+""")
    private val EMOJI_AND_SYMBOLS = Regex("""[\p{So}\p{Cs}]+""")
    private val CURRENCY_CLP = Regex("""\$\s*([0-9]{1,3}(?:\.[0-9]{3})+|[0-9]+)""")
    private val DASH_DATE_DMY = Regex("""\b(0?[1-9]|[12][0-9]|3[01])[-/](0?[1-9]|1[0-2])[-/](20\d{2})\b""")
    private val OPAQUE_MERCHANT_CODE = Regex("""\b\d{4,}-[a-z0-9]{2,}\b""", RegexOption.IGNORE_CASE)

    private val SPANISH_MONTHS = arrayOf(
        "", "enero", "febrero", "marzo", "abril", "mayo", "junio",
        "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre",
    )

    private val TRUSTED_MEDIA_PACKAGES = setOf(
        "com.google.android.projection.gearhead", // Android Auto
        "com.google.android.googlequicksearchbox", // Google Assistant / Voice Search
        "com.android.systemui", // System media controls / Media Output
        "com.android.bluetooth", // Bluetooth AVRCP steering-wheel controls
        "com.google.android.bluetooth",
        "com.android.car.media", // Android Automotive OS Media Center
        "com.samsung.android.app.aodservice", // Samsung Always-On Display controls
    )

    /** Non-conversational feed/browser/retail packages filtered out while driving unless HIGH importance. */
    private val DRIVING_NOISE_PACKAGES = setOf(
        "com.microsoft.emmx", // Edge news
        "com.android.chrome",
        "com.sec.android.app.sbrowser",
        "com.brave.browser",
        "com.google.android.googlequicksearchbox", // Weather / Discover cards
        "com.reddit.frontpage",
        "com.twitter.android",
        "com.linkedin.android",
        "com.instagram.android",
        "com.facebook.katana",
        "com.samsung.android.app.spage",
        "cl.ripley.rapp",
        "com.salcobrand",
        "com.google.android.youtube",
    )

    private val DRIVING_NOISE_APP_LABELS = setOf(
        "edge", "chrome", "brave", "google", "reddit", "linkedin", "x", "twitter",
        "ripley", "salcobrand", "youtube", "facebook", "instagram",
    )

    private val DRIVING_NOISE_PHRASES = listOf(
        "ubicacion en tiempo real",
        "compartiendo ubicacion",
        "publicacion sugerida",
        "podrias encajar bien en la vacante",
        "impresiones y generado",
        "sensacion termica",
        "pronostico por hora",
        "solo por hoy",
        "dcto",
        "descuento",
        "indie select",
    )

    /**
     * Verifies whether a MediaBrowser client is allowed to browse IDUPI's car menu.
     *
     * Requires BOTH an allowlisted host package name AND system/updated-system
     * installation status (unless UID is own process or `SYSTEM_UID`), defeating
     * package-name squatting by sideloaded third-party apps.
     */
    fun isTrustedMediaBrowserClient(
        packageName: String,
        clientUid: Int,
        ownUid: Int,
        isSystemOrUpdatedSystemApp: Boolean,
    ): Boolean {
        if (clientUid == ownUid || clientUid == 1000) return true
        return isSystemOrUpdatedSystemApp && packageName in TRUSTED_MEDIA_PACKAGES
    }

    /**
     * Returns true when a notification is distraction noise that should never
     * interrupt a driver (promotions, live-location ongoing banners, browser
     * news, social feed suggestions) unless explicitly escalated to HIGH.
     */
    fun isDrivingNoise(item: InboxItem): Boolean {
        if (item.promotion) return true
        val importance = effectiveImportance(item)
        val combined = normalizeForMatch("${item.conversation} ${item.sender} ${item.text}")
        if (combined.contains("ubicacion en tiempo real") || combined.contains("compartiendo ubicacion")) {
            return true
        }
        if (importance == InboxImportance.HIGH) return false
        val appPkg = item.app.trim().lowercase()
        val appLabel = normalizeForMatch(item.appLabel)
        if (appPkg in DRIVING_NOISE_PACKAGES || appLabel in DRIVING_NOISE_APP_LABELS) {
            return true
        }
        return DRIVING_NOISE_PHRASES.any { combined.contains(it) }
    }

    /** Convenience overload for live listener notifications before InboxItem assembly. */
    fun isDrivingNoise(
        app: String,
        appLabel: String,
        conversation: String,
        sender: String,
        text: String,
        promotion: Boolean,
        importance: String? = null,
    ): Boolean = isDrivingNoise(
        InboxItem(
            id = "live",
            app = app,
            appLabel = appLabel,
            conversation = conversation,
            sender = sender,
            text = text,
            promotion = promotion,
            importance = importance,
            state = InboxItemState.OPEN,
        ),
    )

    /**
     * Root tabs for Android Auto. Every root node is strictly `browsable = true`
     * so Android Auto renders clean top-level tabs on the car dashboard.
     */
    fun buildRootTabs(
        openAlertsCount: Int,
        isRecording: Boolean,
        recordingsCount: Int,
    ): List<CarBrowseNode> = listOf(
        CarBrowseNode(
            id = TAB_ALERTS,
            title = "Alertas",
            subtitle = when (openAlertsCount) {
                0 -> "Sin alertas pendientes"
                1 -> "1 conversación pendiente"
                else -> "$openAlertsCount alertas prioritarias"
            },
            browsable = true,
            iconKind = CarIconKind.ALERTS,
        ),
        CarBrowseNode(
            id = TAB_ASSISTANT,
            title = "Asistente",
            subtitle = if (isRecording) "Grabando audio ahora" else "Voz manos libres y estado",
            browsable = true,
            iconKind = CarIconKind.ASSISTANT,
            preferGrid = true,
        ),
        CarBrowseNode(
            id = TAB_RECORDINGS,
            title = "Grabaciones",
            subtitle = when (recordingsCount) {
                0 -> "Sin notas de voz"
                1 -> "1 grabación"
                else -> "$recordingsCount grabaciones"
            },
            browsable = true,
            iconKind = CarIconKind.RECORDINGS,
        ),
    )

    /** Partitions open, non-superseded, non-silenced alerts into driving-safe groups + filtered noise count. */
    fun partitionDrivingAlerts(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
    ): DrivingAlertsPartition {
        val normalizedSilenced = silencedConversations
            .map { InboxConversationNormalizer.normalizeCompositeKey(it) }
            .toSet()

        val candidates = items.filter { item ->
            item.state == InboxItemState.OPEN &&
                item.supersededBy.isNullOrBlank() &&
                InboxConversationNormalizer.matchKey(item.app, item.conversation) !in normalizedSilenced
        }

        var noiseCount = 0
        val relevant = mutableListOf<InboxItem>()
        for (item in candidates) {
            if (isDrivingNoise(item)) {
                noiseCount += 1
            } else {
                relevant += item
            }
        }

        val sortedRelevant = relevant
            .sortedWith(
                compareBy<InboxItem> { importanceRank(effectiveImportance(it)) }
                    .thenByDescending { it.updatedAt.ifBlank { it.receivedAt } },
            )
            .take(MAX_ALERT_ITEMS)

        val groupedMap = LinkedHashMap<String, MutableList<InboxItem>>()
        for (item in sortedRelevant) {
            val key = InboxConversationNormalizer.matchKey(item.app, item.conversation)
            groupedMap.getOrPut(key) { mutableListOf() }.add(item)
        }

        val groups = groupedMap.entries.map { (key, list) ->
            val first = list.first()
            val appName = InboxApp.displayLabel(first.appLabel, first.app)
            val sender = first.sender.ifBlank { first.conversation }.ifBlank { appName }
            val bestRank = list.minOf { importanceRank(effectiveImportance(it)) }
            CarAlertGroup(
                conversationKey = key,
                appLabel = appName,
                senderLabel = sender,
                items = list,
                highestImportanceRank = bestRank,
            )
        }.sortedWith(
            compareBy<CarAlertGroup> { it.highestImportanceRank }
                .thenByDescending { it.newest.updatedAt.ifBlank { it.newest.receivedAt } },
        )

        return DrivingAlertsPartition(
            relevantItems = sortedRelevant,
            groups = groups,
            filteredNoiseCount = noiseCount,
        )
    }

    /** Prioritizes open, non-superseded, non-noise, non-silenced alerts for safe driving review. */
    fun prioritizeOpenAlerts(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
    ): List<InboxItem> = partitionDrivingAlerts(items, silencedConversations).relevantItems

    /** Stable content fingerprint over driving alerts to cache AI executive briefings safely. */
    fun alertsBriefingSignature(partition: DrivingAlertsPartition): String {
        val relevantSig = partition.groups.joinToString("|") { group ->
            val bodies = group.items.take(3).joinToString(";") { item ->
                "${item.id}:${item.stackSummary.ifBlank { item.text }.take(80)}"
            }
            "${group.conversationKey}#${group.count}:$bodies"
        }
        return "${partition.filteredNoiseCount}::$relevantSig"
    }

    /** Playable list under the "Alertas" Android Auto tab, grouped with clean section headers. */
    fun buildAlertsTabItems(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
    ): List<CarBrowseNode> {
        val partition = partitionDrivingAlerts(items, silencedConversations)
        val open = partition.relevantItems
        val filteredNote = when (partition.filteredNoiseCount) {
            0 -> ""
            1 -> " · 1 ruido filtrado"
            else -> " · ${partition.filteredNoiseCount} ruidos filtrados"
        }
        val out = mutableListOf(
            CarBrowseNode(
                id = ITEM_PLAY_ALERTS_BRIEFING,
                title = "Escuchar resumen inteligente",
                subtitle = when (open.size) {
                    0 -> "Todo despejado$filteredNote"
                    1 -> "1 alerta importante$filteredNote"
                    else -> "${partition.groups.size} chats prioritarios$filteredNote"
                },
                browsable = false,
                iconKind = CarIconKind.PLAY,
                groupTitle = "Resumen de conducción",
            ),
        )
        open.forEach { item ->
            val appName = InboxApp.displayLabel(item.appLabel, item.app)
            val sender = item.sender.ifBlank { item.conversation }.ifBlank { appName }
            val snippet = cleanForCarTts(
                item.stackSummary.ifBlank { item.text },
                maxChars = 110,
            ).ifBlank { "Tocar para escuchar" }
            out += CarBrowseNode(
                id = "$ITEM_ALERT_PREFIX${item.id}",
                title = "$sender · $appName",
                subtitle = snippet,
                browsable = false,
                iconKind = CarIconKind.ALERTS,
                groupTitle = "Alertas priorizadas",
            )
        }
        return out
    }

    /** Playable actions under the "Asistente" Android Auto tab (rendered as colorful cockpit grid tiles). */
    fun buildAssistantTabItems(
        lastAnswer: String?,
        isRecording: Boolean,
        notesCount: Int,
        remindersCount: Int,
    ): List<CarBrowseNode> {
        val remindersText = if (remindersCount == 1) "1 recordatorio" else "$remindersCount recordatorios"
        val notesText = if (notesCount == 1) "1 nota guardada" else "$notesCount notas guardadas"
        return listOf(
            CarBrowseNode(
                id = ITEM_LISTEN_DIRECT,
                title = "Hablar ahora",
                subtitle = "Micrófono directo manos libres",
                browsable = false,
                iconKind = CarIconKind.MIC,
                groupTitle = "Voz manos libres",
                preferGrid = true,
            ),
            CarBrowseNode(
                id = ITEM_PLAY_ALERTS_BRIEFING,
                title = "Resumen IA",
                subtitle = "Escuchar solo lo importante",
                browsable = false,
                iconKind = CarIconKind.ALERTS,
                groupTitle = "Voz manos libres",
                preferGrid = true,
            ),
            CarBrowseNode(
                id = ITEM_TOGGLE_RECORDER,
                title = if (isRecording) "Detener grabación" else "Grabar nota de voz",
                subtitle = if (isRecording) {
                    "Tocar para guardar el audio"
                } else {
                    "Audio local en el teléfono"
                },
                browsable = false,
                iconKind = if (isRecording) CarIconKind.STOP else CarIconKind.RECORDINGS,
                groupTitle = "Voz manos libres",
                preferGrid = true,
            ),
            CarBrowseNode(
                id = ITEM_READ_NOTES_REMINDERS,
                title = "Notas y agenda",
                subtitle = "$remindersText · $notesText",
                browsable = false,
                iconKind = CarIconKind.NOTES,
                groupTitle = "Cockpit y memoria",
                preferGrid = true,
            ),
            CarBrowseNode(
                id = ITEM_SPEAK_STATUS,
                title = "Estado cockpit",
                subtitle = "Hora, batería e IA local",
                browsable = false,
                iconKind = CarIconKind.STATUS,
                groupTitle = "Cockpit y memoria",
                preferGrid = true,
            ),
            CarBrowseNode(
                id = ITEM_REPEAT_LAST_ANSWER,
                title = "Repetir respuesta",
                subtitle = lastAnswer?.let { cleanForCarTts(it, maxChars = 75) }
                    ?: "Sin respuesta reciente",
                browsable = false,
                iconKind = CarIconKind.PLAY,
                groupTitle = "Cockpit y memoria",
                preferGrid = true,
            ),
            CarBrowseNode(
                id = ITEM_ASK_ASSISTANT_CARD,
                title = "Tarjeta Responder",
                subtitle = "Vía micrófono de Android Auto",
                browsable = false,
                iconKind = CarIconKind.ASSISTANT,
                groupTitle = "Cockpit y memoria",
                preferGrid = true,
            ),
        )
    }

    /** Playable voice recordings under the "Grabaciones" Android Auto tab. */
    fun buildRecordingsTabItems(recordings: List<CarRecordingEntry>): List<CarBrowseNode> {
        if (recordings.isEmpty()) {
            return listOf(
                CarBrowseNode(
                    id = ITEM_EMPTY_RECORDINGS,
                    title = "Sin grabaciones todavía",
                    subtitle = "Usa «Grabar nota de voz» en Asistente",
                    browsable = false,
                    iconKind = CarIconKind.RECORDINGS,
                ),
            )
        }
        return recordings.take(MAX_RECORDING_ITEMS).map { rec ->
            CarBrowseNode(
                id = "$ITEM_RECORDING_PREFIX${rec.id}",
                title = rec.displayName.removeSuffix(".m4a"),
                subtitle = rec.durationLabel.ifBlank { "Grabación de voz" },
                browsable = false,
                iconKind = CarIconKind.PLAY,
            )
        }
    }

    /**
     * Builds a concise, driving-safe grouped Spanish spoken summary of open alerts.
     * Used directly when offline AI is unavailable or as instant fallback, and
     * preserves exact noise-filtering accountability ("Filtré X avisos de ruido").
     */
    fun buildAlertsBriefingScript(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
        maxItems: Int = 5,
    ): String {
        val partition = partitionDrivingAlerts(items, silencedConversations)
        return buildGroupedBriefingFallback(partition, maxGroups = maxItems)
    }

    fun buildGroupedBriefingFallback(
        partition: DrivingAlertsPartition,
        maxGroups: Int = 4,
    ): String {
        val noiseTail = when (partition.filteredNoiseCount) {
            0 -> ""
            1 -> " Filtré un aviso de ruido o promoción."
            else -> " Filtré ${partition.filteredNoiseCount} avisos de ruido y promociones."
        }
        val groups = partition.groups
        if (groups.isEmpty()) {
            return cleanForCarTts("No tienes alertas importantes pendientes en este momento.$noiseTail")
        }
        val totalOpen = partition.relevantItems.size
        val countIntro = when {
            totalOpen == 1 -> "Tienes una alerta abierta."
            groups.size == 1 -> "Tienes $totalOpen mensajes de ${groups.first().senderLabel}."
            else -> "Tienes $totalOpen alertas abiertas."
        }
        val slice = groups.take(maxGroups)
        val details = slice.mapIndexed { idx, group ->
            val newest = group.newest
            val body = cleanForCarTts(newest.stackSummary.ifBlank { newest.text }, maxChars = 150)
            val prefix = if (idx == 0) "Primero" else "Siguiente"
            val countNote = if (group.count > 1) " (${group.count} mensajes)" else ""
            "$prefix, ${group.senderLabel} por ${group.appLabel}$countNote: $body."
        }.joinToString(" ")
        val remainingItems = groups.drop(slice.size).sumOf { it.count }
        val tail = when (remainingItems) {
            0 -> ""
            1 -> " Y una alerta más en tu bandeja."
            else -> " Y $remainingItems alertas más en tu bandeja."
        }
        return cleanForCarTts("$countIntro $details$tail$noiseTail", maxChars = MAX_TTS_CHARS)
    }

    /**
     * Compact prompt for local LLM (Qwen3 / Gemma4) to synthesize a warm,
     * ultra-concise 2-3 sentence spoken driving briefing without codes or noise.
     */
    fun buildAiBriefingPrompt(partition: DrivingAlertsPartition): String {
        val lines = partition.groups.take(5).map { group ->
            val snippets = group.items.take(2).joinToString(" / ") { item ->
                cleanForCarTts(item.stackSummary.ifBlank { item.text }, maxChars = 120)
            }
            val countTag = if (group.count > 1) " (${group.count} mensajes)" else ""
            "- ${group.senderLabel} [${group.appLabel}]$countTag: $snippets"
        }
        return buildString {
            appendLine("Resume estas notificaciones para leerlas en voz alta al conductor en el auto.")
            appendLine("REGLAS: Responde SOLO en español natural, máximo 3 oraciones cortas (menos de 420 caracteres).")
            appendLine("Prioriza personas y correos de trabajo primero. No digas códigos raros, enlaces ni listas con viñetas.")
            appendLine("Alertas priorizadas:")
            lines.forEach(::appendLine)
            if (partition.filteredNoiseCount > 0) {
                appendLine("Al final menciona brevemente que filtraste ${partition.filteredNoiseCount} avisos de ruido o promociones.")
            }
        }.trim()
    }

    /** Formats a single alert for full spoken playback in the car. */
    fun buildAlertReadoutScript(item: InboxItem): String {
        val appName = InboxApp.displayLabel(item.appLabel, item.app)
        val sender = item.sender.ifBlank { item.conversation }.ifBlank { appName }
        val body = cleanForCarTts(item.stackSummary.ifBlank { item.text }, maxChars = 340)
        val reply = item.stackSuggestedReply.trim()
        val replyPart = if (reply.isNotEmpty()) {
            " Respuesta sugerida: ${cleanForCarTts(reply, maxChars = 140)}."
        } else {
            ""
        }
        return cleanForCarTts("Alerta de $sender por $appName. $body.$replyPart", maxChars = MAX_TTS_CHARS)
    }

    /** Formats saved local reminders and notepad items for spoken car readout. */
    fun buildNotesAndRemindersScript(memories: List<PhoneMemoryEntry>): String {
        val reminders = memories.filter { isReminderEntry(it) }
            .sortedByDescending { it.updatedAtMillis }
            .take(5)
        val notes = memories.filter { !isReminderEntry(it) && isNoteEntry(it) }
            .sortedByDescending { it.updatedAtMillis }
            .take(5)
        if (reminders.isEmpty() && notes.isEmpty()) {
            return "No tienes recordatorios ni notas guardadas en la memoria local."
        }
        val parts = mutableListOf<String>()
        if (reminders.isNotEmpty()) {
            parts += "Recordatorios: " + reminders.joinToString(". ") { cleanForCarTts(it.content, 120) } + "."
        }
        if (notes.isNotEmpty()) {
            parts += "Notas: " + notes.joinToString(". ") { cleanForCarTts(it.content, 120) } + "."
        }
        return cleanForCarTts(parts.joinToString(" "), maxChars = MAX_TTS_CHARS)
    }

    /** Formats a concise spoken cockpit status briefing. */
    fun buildStatusBriefingScript(
        timeText: String,
        dateText: String,
        batteryPct: Int?,
        isCharging: Boolean,
        openAlertsCount: Int,
        modelLabel: String?,
        isRecording: Boolean,
    ): String {
        val hourPart = timeText.substringBefore(':').toIntOrNull()
        val timeSentence = if (hourPart == 1) {
            "Es la $timeText, $dateText."
        } else {
            "Son las $timeText, $dateText."
        }
        val parts = mutableListOf(timeSentence)
        if (batteryPct != null) {
            parts += if (isCharging) {
                "Batería al $batteryPct por ciento, cargando."
            } else {
                "Batería al $batteryPct por ciento."
            }
        }
        parts += when (openAlertsCount) {
            0 -> "Sin alertas abiertas."
            1 -> "Tienes una alerta abierta."
            else -> "Tienes $openAlertsCount alertas abiertas."
        }
        if (!modelLabel.isNullOrBlank()) {
            parts += "IA local activa: $modelLabel."
        }
        if (isRecording) {
            parts += "El grabador de voz está activo."
        }
        return cleanForCarTts(parts.joinToString(" "), maxChars = MAX_TTS_CHARS)
    }

    /**
     * Cleans markdown, links, emojis, opaque merchant codes, dates, currencies,
     * and excess length so Spanish Android TTS reads smoothly at the wheel.
     */
    fun cleanForCarTts(raw: String, maxChars: Int = MAX_TTS_CHARS): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        text = MARKDOWN_LINK.replace(text, "$1")
        text = BARE_URL.replace(text, "un enlace")
        text = BULLET_PREFIX.replace(text, "")
        text = MARKDOWN_TOKENS.replace(text, "")
        text = EMOJI_AND_SYMBOLS.replace(text, "")
        text = OPAQUE_MERCHANT_CODE.replace(text, "")
        text = CURRENCY_CLP.replace(text) { match -> "${match.groupValues[1]} pesos" }
        text = DASH_DATE_DMY.replace(text) { match ->
            val day = match.groupValues[1].toIntOrNull()
            val month = match.groupValues[2].toIntOrNull()
            if (day != null && month != null && month in 1..12) {
                "$day de ${SPANISH_MONTHS[month]}"
            } else {
                match.value
            }
        }
        text = text.replace(Regex("""(?<![.!?:])\s*\r?\n\s*"""), ". ")
            .replace(Regex("""\s*\r?\n\s*"""), " ")
        text = MULTI_SPACE.replace(text, " ").trim()
        if (text.length <= maxChars) return text
        val cut = text.take(maxChars)
        val lastBreak = maxOf(cut.lastIndexOf('.'), cut.lastIndexOf(' '))
        return (if (lastBreak > maxChars / 2) cut.take(lastBreak) else cut).trimEnd(',', ';', ' ') + "…"
    }

    fun countNotes(memories: List<PhoneMemoryEntry>): Int =
        memories.count { !isReminderEntry(it) && isNoteEntry(it) }

    fun countReminders(memories: List<PhoneMemoryEntry>): Int =
        memories.count { isReminderEntry(it) }

    private fun normalizeForMatch(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return COMBINING_MARKS.replace(decomposed, "").trim()
    }

    private fun isReminderEntry(entry: PhoneMemoryEntry): Boolean =
        entry.topicKey.startsWith("reminder/") ||
            OfflineAssistantPolicy.normalize(entry.content).startsWith("recordatorio") ||
            OfflineAssistantPolicy.normalize(entry.content).startsWith("agenda")

    private fun isNoteEntry(entry: PhoneMemoryEntry): Boolean =
        entry.category == PhoneMemoryEntry.CATEGORY_NOTE || entry.topicKey.startsWith("note/")

    private fun effectiveImportance(item: InboxItem): String? =
        item.digest?.importance?.takeIf { it.isNotBlank() }
            ?: item.digestImportance?.takeIf { it.isNotBlank() }
            ?: item.importance

    private fun importanceRank(importance: String?): Int = when (importance) {
        InboxImportance.HIGH -> 0
        InboxImportance.MEDIUM -> 1
        InboxImportance.LOW -> 2
        else -> 1
    }
}
