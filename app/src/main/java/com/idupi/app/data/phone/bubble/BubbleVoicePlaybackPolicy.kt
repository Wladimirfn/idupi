package com.idupi.app.data.phone.bubble

/** Which bubble flow currently owns the shared TextToSpeech engine. */
enum class BubbleTtsMode { IDLE, CONFIRM, ANSWER }

/** Plan produced when a dictated turn finishes and should be read aloud. */
data class BubbleAnswerSpeechPlan(
    val speechText: String,
    val messageIndex: Int,
    val followUpAfterTts: Boolean,
)

/** Result of tapping the speaker icon next to a bubble message. */
sealed interface BubbleSpeakToggle {
    data object Stop : BubbleSpeakToggle
    data object Ignore : BubbleSpeakToggle
    data class Speak(val messageIndex: Int, val speechText: String) : BubbleSpeakToggle
}

/**
 * Pure policy for spoken assistant answers and per-message audio playback.
 *
 * Keeps hands-free dictation natural:
 * - A dictated request speaks the finished answer (or short error) aloud.
 * - If the answer asks a follow-up question, the mic waits until TTS finishes
 *   so the recognizer never captures IDUPI's own voice.
 * - A typed request never auto-speaks, yet every assistant answer still exposes
 *   a manual speaker button that plays or stops that exact message on demand.
 */
object BubbleVoicePlaybackPolicy {
    const val MAX_SPOKEN_CHARS = 1200

    private val MARKDOWN_LINK = Regex("""\[([^\]]+)\]\((https?://[^)\s]+)\)""")
    private val RAW_URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val CODE_FENCE = Regex("""```[a-zA-Z0-9_-]*""")
    private val HEADING_OR_BULLET = Regex("""(?m)^\s*(?:#{1,6}\s+|[-*•]\s+|\d+[.)]\s+)""")
    private val EMPHASIS_MARKERS = Regex("""[*_`~]+""")
    private val MULTIPLE_SPACES = Regex("""[ \t]{2,}""")
    private val BLANK_LINES = Regex("""\n{2,}""")

    /**
     * Cleans markdown formatting and excessive whitespace so Android TTS reads
     * natural Spanish prose without spelling out asterisks, backticks, or raw
     * URLs. Caps length at [MAX_SPOKEN_CHARS] at a clean boundary.
     */
    fun sanitizeForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        var cleaned = raw.replace("\r\n", "\n").replace("\r", "\n")
        cleaned = MARKDOWN_LINK.replace(cleaned) { it.groupValues[1] }
        cleaned = RAW_URL.replace(cleaned, "enlace")
        cleaned = CODE_FENCE.replace(cleaned, "")
        cleaned = HEADING_OR_BULLET.replace(cleaned, "")
        cleaned = EMPHASIS_MARKERS.replace(cleaned, "")
        cleaned = BLANK_LINES.replace(cleaned, ". ")
        val joined = cleaned
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ") { line ->
                if (line.last() in charArrayOf('.', '!', '?', ':', ';')) line else "$line."
            }
        val normalized = MULTIPLE_SPACES.replace(joined, " ").trim()
        if (normalized.length <= MAX_SPOKEN_CHARS) return normalized
        val slice = normalized.substring(0, MAX_SPOKEN_CHARS)
        val lastBoundary = maxOf(slice.lastIndexOf('.'), slice.lastIndexOf(' '))
        val clipped = if (lastBoundary > MAX_SPOKEN_CHARS / 2) {
            slice.substring(0, lastBoundary).trimEnd()
        } else {
            slice.trimEnd()
        }
        return "$clipped."
    }

    /**
     * Decides whether a turn state transition should auto-speak the final
     * assistant response, and whether hands-free follow-up listening should
     * open right after speech completes.
     */
    fun planTurnSpeech(
        previousPhase: BubbleChatPhase,
        state: BubbleChatState,
        origin: BubbleRequestOrigin,
        confirmActive: Boolean,
        voiceApprovalActive: Boolean,
    ): BubbleAnswerSpeechPlan? {
        if (origin != BubbleRequestOrigin.DICTATED) return null
        if (confirmActive || voiceApprovalActive) return null
        if (previousPhase == state.phase) return null
        if (state.phase != BubbleChatPhase.DONE && state.phase != BubbleChatPhase.FAILED) {
            return null
        }
        val lastIndex = state.messages.lastIndex
        val last = state.messages.getOrNull(lastIndex) ?: return null
        val eligibleRole = when (state.phase) {
            BubbleChatPhase.DONE -> last.role == BubbleMessageRole.ANSWER
            BubbleChatPhase.FAILED -> last.role == BubbleMessageRole.ERROR
            else -> false
        }
        if (!eligibleRole) return null
        val speechText = sanitizeForSpeech(last.text)
        if (speechText.isEmpty()) return null
        val followUp = state.phase == BubbleChatPhase.DONE &&
            BubbleVoiceFollowUp.shouldListen(origin, state.phase, last.text)
        return BubbleAnswerSpeechPlan(
            speechText = speechText,
            messageIndex = lastIndex,
            followUpAfterTts = followUp,
        )
    }

    /** Computes the action when the user taps the speaker icon on a message. */
    fun toggleMessagePlayback(
        currentMode: BubbleTtsMode,
        currentSpeakingIndex: Int?,
        tappedIndex: Int,
        messageText: String,
    ): BubbleSpeakToggle {
        if (currentMode == BubbleTtsMode.ANSWER && currentSpeakingIndex == tappedIndex) {
            return BubbleSpeakToggle.Stop
        }
        val speechText = sanitizeForSpeech(messageText)
        if (speechText.isEmpty()) return BubbleSpeakToggle.Ignore
        return BubbleSpeakToggle.Speak(messageIndex = tappedIndex, speechText = speechText)
    }
}
