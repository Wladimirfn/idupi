package com.idupi.app.data.car

import com.idupi.app.data.inbox.InboxConversationNormalizer
import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import com.idupi.app.data.phone.offline.OfflineAssistantPolicy
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState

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
)

/** Pure metadata for a saved `.m4a` voice recording in `Music/IDUPI-Grabaciones`. */
data class CarRecordingEntry(
    val id: String,
    val displayName: String,
    val durationLabel: String,
    val uriString: String,
)

/**
 * Pure Kotlin policy layer for IDUPI's Android Auto media browser and
 * hands-free TTS briefings (zero Android framework imports for JVM testing).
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

    private val TRUSTED_MEDIA_PACKAGES = setOf(
        "com.google.android.projection.gearhead", // Android Auto
        "com.google.android.googlequicksearchbox", // Google Assistant / Voice Search
        "com.android.systemui", // System media controls / Media Output
        "com.android.bluetooth", // Bluetooth AVRCP steering-wheel controls
        "com.google.android.bluetooth",
        "com.android.car.media", // Android Automotive OS Media Center
        "com.samsung.android.app.aodservice", // Samsung Always-On Display controls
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
                0 -> "Sin alertas abiertas"
                1 -> "1 alerta abierta"
                else -> "$openAlertsCount alertas abiertas"
            },
            browsable = true,
            iconKind = CarIconKind.ALERTS,
        ),
        CarBrowseNode(
            id = TAB_ASSISTANT,
            title = "Asistente",
            subtitle = if (isRecording) "Grabando audio ahora" else "Voz, notas y estado",
            browsable = true,
            iconKind = CarIconKind.ASSISTANT,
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

    /** Prioritizes open, non-superseded, non-promotional, non-silenced alerts for safe driving review. */
    fun prioritizeOpenAlerts(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
    ): List<InboxItem> {
        val normalizedSilenced = silencedConversations
            .map { InboxConversationNormalizer.normalizeCompositeKey(it) }
            .toSet()
        return items.asSequence()
            .filter { item ->
                item.state == InboxItemState.OPEN &&
                    item.supersededBy.isNullOrBlank() &&
                    !item.promotion &&
                    InboxConversationNormalizer.matchKey(item.app, item.conversation) !in normalizedSilenced
            }
            .sortedWith(
                compareBy<InboxItem> { importanceRank(effectiveImportance(it)) }
                    .thenByDescending { it.updatedAt.ifBlank { it.receivedAt } },
            )
            .take(MAX_ALERT_ITEMS)
            .toList()
    }

    /** Playable list under the "Alertas" Android Auto tab. */
    fun buildAlertsTabItems(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
    ): List<CarBrowseNode> {
        val open = prioritizeOpenAlerts(items, silencedConversations)
        val out = mutableListOf(
            CarBrowseNode(
                id = ITEM_PLAY_ALERTS_BRIEFING,
                title = "Escuchar resumen de alertas",
                subtitle = when (open.size) {
                    0 -> "No hay alertas pendientes"
                    1 -> "1 alerta para escuchar"
                    else -> "${open.size} alertas priorizadas"
                },
                browsable = false,
                iconKind = CarIconKind.PLAY,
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
            )
        }
        return out
    }

    /** Playable actions under the "Asistente" Android Auto tab. */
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
                id = ITEM_ASK_ASSISTANT_CARD,
                title = "Hablar con IDUPI (tarjeta en pantalla)",
                subtitle = "Abre una tarjeta para responder con el micrófono del volante",
                browsable = false,
                iconKind = CarIconKind.MIC,
            ),
            CarBrowseNode(
                id = ITEM_REPEAT_LAST_ANSWER,
                title = "Repetir última respuesta",
                subtitle = lastAnswer?.let { cleanForCarTts(it, maxChars = 90) }
                    ?: "Aún no hay respuestas en esta sesión",
                browsable = false,
                iconKind = CarIconKind.PLAY,
            ),
            CarBrowseNode(
                id = ITEM_READ_NOTES_REMINDERS,
                title = "Leer recordatorios y notas",
                subtitle = "$remindersText · $notesText",
                browsable = false,
                iconKind = CarIconKind.NOTES,
            ),
            CarBrowseNode(
                id = ITEM_TOGGLE_RECORDER,
                title = if (isRecording) "Detener grabación de voz" else "Grabar nota de voz",
                subtitle = if (isRecording) {
                    "Tocar para detener y guardar el audio"
                } else {
                    "Guarda audio local en Música/IDUPI-Grabaciones"
                },
                browsable = false,
                iconKind = if (isRecording) CarIconKind.STOP else CarIconKind.MIC,
            ),
            CarBrowseNode(
                id = ITEM_SPEAK_STATUS,
                title = "Hora, batería y estado",
                subtitle = "Lectura rápida de estado del teléfono",
                browsable = false,
                iconKind = CarIconKind.STATUS,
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

    /** Formats a driving-safe spoken Spanish summary of open alerts. */
    fun buildAlertsBriefingScript(
        items: List<InboxItem>,
        silencedConversations: Set<String> = emptySet(),
        maxItems: Int = 5,
    ): String {
        val open = prioritizeOpenAlerts(items, silencedConversations)
        if (open.isEmpty()) return "No tienes alertas pendientes en este momento."
        val slice = open.take(maxItems)
        val countIntro = if (open.size == 1) {
            "Tienes una alerta abierta."
        } else {
            "Tienes ${open.size} alertas abiertas."
        }
        val details = slice.mapIndexed { idx, item ->
            val appName = InboxApp.displayLabel(item.appLabel, item.app)
            val sender = item.sender.ifBlank { item.conversation }.ifBlank { appName }
            val body = cleanForCarTts(item.stackSummary.ifBlank { item.text }, maxChars = 160)
            val prefix = if (idx == 0) "Primero" else "Siguiente"
            "$prefix, $sender por $appName: $body."
        }.joinToString(" ")
        val remaining = open.size - slice.size
        val tail = when (remaining) {
            0 -> ""
            1 -> " Y una alerta más en tu bandeja."
            else -> " Y $remaining alertas más en tu bandeja."
        }
        return cleanForCarTts("$countIntro $details$tail", maxChars = MAX_TTS_CHARS)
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

    /** Cleans markdown, links, bullets, and excess length so car TTS reads smoothly. */
    fun cleanForCarTts(raw: String, maxChars: Int = MAX_TTS_CHARS): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        text = MARKDOWN_LINK.replace(text, "$1")
        text = BARE_URL.replace(text, "un enlace")
        text = BULLET_PREFIX.replace(text, "")
        text = MARKDOWN_TOKENS.replace(text, "")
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
