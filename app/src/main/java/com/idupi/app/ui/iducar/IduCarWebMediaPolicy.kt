package com.idupi.app.ui.iducar

/**
 * Web media transport commands shared by the toolbar, the steering-wheel
 * debounce and the Spanish voice parser.
 */
internal enum class WebMediaCommand {
    TOGGLE,
    PLAY,
    PAUSE,
    NEXT,
    PREVIOUS,
}

/** Last state reported by the page's <video>/<audio> through the JS bridge. */
internal data class WebMediaState(
    val hasMedia: Boolean = false,
    val playing: Boolean = false,
    val title: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
)

/** Transport surface implemented by the web panel's WebView. */
internal interface IduCarWebMediaController {
    fun toggle()
    fun play()
    fun pause()
    fun seekBy(deltaMs: Long)
    fun next()
    fun previous()
    fun loadUrl(url: String)
}

/** Tunable user agent for the in-car media WebView. */
internal object IduCarWebMediaPolicy {

    /**
     * Android WebView appends " wv" to its Chrome Mobile UA; m.youtube.com and
     * music.youtube.com then serve the degraded embedded player. Removing the
     * token (and the old "Version/4.0" prefix) keeps a normal Chrome Mobile UA
     * while preserving the device model and Chrome build.
     */
    fun tunedUserAgent(defaultUserAgent: String): String =
        defaultUserAgent
            .replace("; wv", "")
            .replace(Regex("""\s+wv$"""), "")
            .replace("Version/4.0 ", "")
            .replace("  ", " ")
            .trim()
}

internal data class MediaKeyPressState(
    val pendingCommand: WebMediaCommand? = null,
    val pressedAtMillis: Long? = null,
)

internal sealed interface MediaKeyDecision {
    data class Pending(val command: WebMediaCommand) : MediaKeyDecision
    data object VoiceDoubleTap : MediaKeyDecision
    data object Ignored : MediaKeyDecision
}

/**
 * Pure 850 ms single/double-press policy: the first media-key press schedules a
 * single transport action; a second press inside the window becomes the
 * existing voice double-tap instead.
 */
internal object MediaKeyDebouncePolicy {

    const val WINDOW_MILLIS = 850L

    // KeyEvent.KEYCODE_MEDIA_* numeric values; kept Android-free for JVM tests.
    const val KEY_MEDIA_PLAY_PAUSE = 85
    const val KEY_MEDIA_NEXT = 87
    const val KEY_MEDIA_PREVIOUS = 88

    fun commandFor(keyCode: Int): WebMediaCommand? = when (keyCode) {
        KEY_MEDIA_PLAY_PAUSE -> WebMediaCommand.TOGGLE
        KEY_MEDIA_NEXT -> WebMediaCommand.NEXT
        KEY_MEDIA_PREVIOUS -> WebMediaCommand.PREVIOUS
        else -> null
    }

    fun onPress(
        state: MediaKeyPressState,
        keyCode: Int,
        nowMillis: Long,
    ): Pair<MediaKeyPressState, MediaKeyDecision> {
        val command = commandFor(keyCode)
            ?: return state to MediaKeyDecision.Ignored

        val pending = state.pendingCommand
        val pressedAt = state.pressedAtMillis
        if (pending != null && pressedAt != null && nowMillis - pressedAt <= WINDOW_MILLIS) {
            return MediaKeyPressState() to MediaKeyDecision.VoiceDoubleTap
        }
        return MediaKeyPressState(pendingCommand = command, pressedAtMillis = nowMillis) to
            MediaKeyDecision.Pending(command)
    }

    fun onTimeout(
        state: MediaKeyPressState,
        nowMillis: Long,
    ): Pair<MediaKeyPressState, WebMediaCommand?> {
        val command = state.pendingCommand ?: return state to null
        val pressedAt = state.pressedAtMillis ?: return state to null
        return if (nowMillis - pressedAt >= WINDOW_MILLIS) {
            MediaKeyPressState() to command
        } else {
            state to null
        }
    }
}
