// Pure Live-conversation reducer for the desk panel (WP-07C). It mirrors the
// turn-taking of Gemini Live / ChatGPT voice in the one thing this machine can
// honestly do: a half-duplex loop. The microphone is never open while the
// answer is spoken, so the recognizer cannot hear the TTS itself; barge-in is
// the owner cutting the voice on purpose, not the model detecting echo.
//
// The page owns the side effects (starting/stopping the recognizer and the
// speech synthesis); this module only decides the phase, so it is unit-tested
// without a browser, a microphone or an audio device.

export const LIVE = Object.freeze({
    IDLE: "idle",
    LISTENING: "listening",
    THINKING: "thinking",
    SPEAKING: "speaking",
    WAITING_APPROVAL: "waiting-approval",
});

export function initialLive() {
    return { active: false, phase: LIVE.IDLE };
}

/** Turns the loop on. It starts listening, never sends anything by itself. */
export function startLive(current) {
    if (current.active) return current;
    return { active: true, phase: LIVE.LISTENING };
}

/** Turns the loop off; the caller still stops the recognizer and the voice. */
export function stopLive(current) {
    if (!current.active) return current;
    return { active: false, phase: LIVE.IDLE };
}

/**
 * A final transcript arrived. Only a non-empty phrase in the listening phase
 * is worth sending: partials never are, and an answer or an approval owns the
 * turn until it ends.
 */
export function liveFinal(current, text) {
    if (!current.active || current.phase !== LIVE.LISTENING) {
        return { live: current, send: false };
    }
    const trimmed = String(text ?? "").trim();
    if (trimmed.length === 0) return { live: current, send: false };
    return { live: { ...current, phase: LIVE.THINKING }, send: true };
}

/**
 * The turn finished. Speak the answer if there is one, wait on an approval
 * (never listening over it), and otherwise reopen the microphone.
 */
export function liveTurnFinished(current, { willSpeak = false, approvalActive = false } = {}) {
    if (!current.active) return current;
    if (approvalActive) return { ...current, phase: LIVE.WAITING_APPROVAL };
    if (willSpeak) return { ...current, phase: LIVE.SPEAKING };
    return { ...current, phase: LIVE.LISTENING };
}

/** The answer finished being spoken naturally: now the microphone reopens. */
export function liveSpeechEnded(current) {
    if (!current.active || current.phase !== LIVE.SPEAKING) return current;
    return { ...current, phase: LIVE.LISTENING };
}

/** The owner cut the voice: stop speaking and listen at once. */
export function liveBargeIn(current) {
    if (!current.active) return current;
    return { ...current, phase: LIVE.LISTENING };
}

/** An approval was resolved; only then may the loop listen again. */
export function liveApprovalResolved(current) {
    if (!current.active || current.phase !== LIVE.WAITING_APPROVAL) return current;
    return { ...current, phase: LIVE.LISTENING };
}

/** An approval arrived outside a turn finish: the loop parks until it ends. */
export function liveApprovalPending(current) {
    if (!current.active) return current;
    return { ...current, phase: LIVE.WAITING_APPROVAL };
}

/** True while the loop should own the microphone. */
export function liveListening(current) {
    return current.active && current.phase === LIVE.LISTENING;
}

/** Short label for the button and the composer hint. */
export function liveLabel(current) {
    switch (current.phase) {
        case LIVE.LISTENING: return "Escuchando";
        case LIVE.THINKING: return "Trabajando";
        case LIVE.SPEAKING: return "Hablando";
        case LIVE.WAITING_APPROVAL: return "Aprobación pendiente";
        default: return "Live";
    }
}
