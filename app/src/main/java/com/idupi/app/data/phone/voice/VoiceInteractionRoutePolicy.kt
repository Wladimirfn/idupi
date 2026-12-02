package com.idupi.app.data.phone.voice

/**
 * Pure routing policy for [IdupiVoiceInteractionSession.onShow].
 *
 * Keeps the decision JVM-testable without an Android framework:
 * - While connected to Android Auto with microphone permission, the system AI
 *   key hands straight off to hands-free car listening so the driver never has
 *   to unlock or look at the phone screen.
 * - Outside the car on an unlocked phone with the accessibility bubble ready,
 *   the session triggers in-bubble dictation directly (zero activity flash).
 * - Otherwise it falls back to [com.idupi.app.data.phone.bubble.AssistEntryActivity],
 *   which owns the keyguard-unlock and accessibility-hint flows.
 */
enum class VoiceInteractionRoute {
    CAR_HANDS_FREE_LISTEN,
    BUBBLE_DICTATION,
    ASSIST_ENTRY_FALLBACK,
}

object VoiceInteractionRoutePolicy {

    fun decide(
        isCarConnected: Boolean,
        isKeyguardLocked: Boolean,
        isBubbleAttached: Boolean,
        hasMicrophonePermission: Boolean,
    ): VoiceInteractionRoute = when {
        isCarConnected && hasMicrophonePermission -> VoiceInteractionRoute.CAR_HANDS_FREE_LISTEN
        !isKeyguardLocked && isBubbleAttached -> VoiceInteractionRoute.BUBBLE_DICTATION
        else -> VoiceInteractionRoute.ASSIST_ENTRY_FALLBACK
    }
}
