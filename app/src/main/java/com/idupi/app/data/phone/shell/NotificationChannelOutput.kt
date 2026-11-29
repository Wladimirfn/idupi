package com.idupi.app.data.phone.shell

/** One notification channel as the helper reports it (T7a). */
data class NotificationChannelInfo(
    val id: String,
    val name: String,
    val importance: Int,
    val ringtone: Boolean,
)

/** Helper `channels` outcome plus the parsed channel list. */
data class ChannelListResult(
    val ok: Boolean,
    val channels: List<NotificationChannelInfo>,
    val text: String,
    val path: String? = null,
)

/** Helper `channel-importance` outcome with the importance read back. */
data class ChannelImportanceResult(
    val ok: Boolean,
    val importance: Int?,
    val text: String,
    val path: String? = null,
)

/** Pure parse outcome: the list, or the first line that broke the contract. */
sealed interface ChannelListParse {
    data class Parsed(val channels: List<NotificationChannelInfo>) : ChannelListParse
    data class Invalid(val line: String) : ChannelListParse
}

/**
 * Wire format of the helper's channel actions (T7a).
 *
 * `channels` returns one line per channel:
 * `id<TAB>name<TAB>importance<TAB>ringtone(0|1)`; an empty text means the
 * package has no channels. `channel-importance` answers with the importance
 * read back from the system, as a plain integer.
 */
object NotificationChannelOutput {

    /** Same limit as the helper validator. */
    const val MAX_CHANNEL_ID_CHARS = 200

    fun parseChannels(text: String): ChannelListParse {
        if (text.isBlank()) return ChannelListParse.Parsed(emptyList())
        val channels = mutableListOf<NotificationChannelInfo>()
        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            val fields = line.split('\t')
            if (fields.size != CHANNEL_FIELDS) return ChannelListParse.Invalid(line)
            val id = fields[0]
            if (id.isEmpty() || id.length > MAX_CHANNEL_ID_CHARS || id.any { it.isISOControl() }) {
                return ChannelListParse.Invalid(line)
            }
            val importance = fields[2].toIntOrNull()?.takeIf { it in MIN_IMPORTANCE..MAX_IMPORTANCE }
                ?: return ChannelListParse.Invalid(line)
            val ringtone = when (fields[3]) {
                "0" -> false
                "1" -> true
                else -> return ChannelListParse.Invalid(line)
            }
            channels += NotificationChannelInfo(
                id = id,
                name = fields[1],
                importance = importance,
                ringtone = ringtone,
            )
        }
        return ChannelListParse.Parsed(channels)
    }

    /** Reads the importance the helper read back; null when the text is not one. */
    fun parseImportance(text: String): Int? =
        text.trim().toIntOrNull()?.takeIf { it in MIN_IMPORTANCE..MAX_IMPORTANCE }

    private const val CHANNEL_FIELDS = 4
    private const val MIN_IMPORTANCE = 0
    private const val MAX_IMPORTANCE = 5
}
