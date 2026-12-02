package com.idupi.app.data.car

/**
 * Pure driving-safety throttling & steering-wheel gesture policies (JVM-testable).
 *
 * 1) [CarAlertThrottle]: prevents notification bursts (such as 8 rapid group
 *    messages arriving in 7 seconds) from spamming repeated audible pings on
 *    Android Auto while still updating the notification card silently.
 * 2) [SteeringDoubleTapDetector]: detects a rapid double-press of a steering
 *    wheel media key (e.g., Next or Play/Pause within 850 ms) routed legally
 *    through Android Auto / Bluetooth AVRCP to our active MediaSession, giving
 *    the driver an eyes-free hardware voice trigger with zero root required.
 */
class CarAlertThrottle(
    private val conversationCooldownMs: Long = DEFAULT_CONVERSATION_COOLDOWN_MS,
    private val globalBurstCooldownMs: Long = DEFAULT_GLOBAL_BURST_COOLDOWN_MS,
) {
    private val lock = Any()
    private val lastByConversation = LinkedHashMap<String, Long>()
    private var lastGlobalPingMs = 0L

    /**
     * Returns true when this alert should ping audibly on Android Auto, or false
     * when the card should update silently because a recent ping already fired.
     */
    fun shouldAudiblyAlert(conversationKey: String, nowMs: Long): Boolean = synchronized(lock) {
        val lastGlobal = lastGlobalPingMs
        if (lastGlobal > 0L && nowMs - lastGlobal < globalBurstCooldownMs) {
            return false
        }
        val lastConv = lastByConversation[conversationKey]
        if (lastConv != null && nowMs - lastConv < conversationCooldownMs) {
            return false
        }
        lastGlobalPingMs = nowMs
        lastByConversation[conversationKey] = nowMs
        if (lastByConversation.size > MAX_TRACKED_CONVERSATIONS) {
            val oldestKey = lastByConversation.keys.firstOrNull()
            if (oldestKey != null) lastByConversation.remove(oldestKey)
        }
        true
    }

    fun reset() = synchronized(lock) {
        lastByConversation.clear()
        lastGlobalPingMs = 0L
    }

    companion object {
        const val DEFAULT_CONVERSATION_COOLDOWN_MS = 15_000L
        const val DEFAULT_GLOBAL_BURST_COOLDOWN_MS = 5_000L
        private const val MAX_TRACKED_CONVERSATIONS = 64

        /** Process-wide shared throttle instance used by InboxNotificationListener. */
        val shared = CarAlertThrottle()
    }
}

/**
 * Detects a deliberate double-press of the same media hardware key within
 * [windowMs] (default 850 ms) to trigger hands-free IDUPI voice listening
 * directly from the steering wheel without root.
 */
class SteeringDoubleTapDetector(
    private val windowMs: Long = DEFAULT_DOUBLE_TAP_WINDOW_MS,
) {
    private val lock = Any()
    private var lastKeyCode: Int = -1
    private var lastTapMs: Long = 0L

    /**
     * Registers a key-down press for [keyCode] at [nowMs]. Returns true on the
     * second rapid press of the same key and resets the state so a third press
     * starts a fresh pair.
     */
    fun onKeyPress(keyCode: Int, nowMs: Long): Boolean = synchronized(lock) {
        val isSecondTap = keyCode == lastKeyCode &&
            lastTapMs > 0L &&
            nowMs >= lastTapMs &&
            (nowMs - lastTapMs) <= windowMs
        if (isSecondTap) {
            lastKeyCode = -1
            lastTapMs = 0L
            true
        } else {
            lastKeyCode = keyCode
            lastTapMs = nowMs
            false
        }
    }

    fun reset() = synchronized(lock) {
        lastKeyCode = -1
        lastTapMs = 0L
    }

    companion object {
        const val DEFAULT_DOUBLE_TAP_WINDOW_MS = 850L
    }
}
