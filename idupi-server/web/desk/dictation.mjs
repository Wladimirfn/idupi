// Pure dictation state machine for the desk panel (WP-07B), mirroring the
// phone BubbleVoice contract: explicit states, partials that only fill the
// composer, and a hard stop whenever the owner or a new turn takes over.
//
// The engine (WebView2 speech or the shell's local recognizer) is a side
// effect owned by app.js and the Go shell; this module never sends a turn and
// never touches audio by itself.

export const DICTATION = Object.freeze({
    IDLE: "idle",
    REQUESTING_PERMISSION: "requesting_permission",
    LISTENING: "listening",
    ERROR: "error",
});

export function initialDictation() {
    return { state: DICTATION.IDLE, partial: "", error: null };
}

/** Ask to listen. A second press while starting/listening is a no-op. */
export function beginDictation(current) {
    if (
        current.state === DICTATION.LISTENING ||
        current.state === DICTATION.REQUESTING_PERMISSION
    ) {
        return current;
    }
    return { state: DICTATION.REQUESTING_PERMISSION, partial: "", error: null };
}

/** The permission answer arrives: listen, or show a readable error. */
export function dictationPermission(current, granted) {
    if (current.state !== DICTATION.REQUESTING_PERMISSION) return current;
    if (granted) return { ...current, state: DICTATION.LISTENING, error: null };
    return {
        ...current,
        state: DICTATION.ERROR,
        error: "permiso de micrófono denegado",
    };
}

/** Interim words: shown in the composer, never sent. */
export function dictationPartial(current, text) {
    if (current.state !== DICTATION.LISTENING) return current;
    const partial = String(text ?? "").trim();
    return partial.length > 0 ? { ...current, partial } : current;
}

/** Final words: the composer keeps them; the owner still decides to send. */
export function dictationFinal(current, text) {
    if (current.state !== DICTATION.LISTENING) return current;
    const finalText = String(text ?? "").trim();
    return {
        state: DICTATION.IDLE,
        partial: finalText.length > 0 ? finalText : current.partial,
        error: null,
    };
}

/** Live continuous mode: keep listening after a final, showing it in the composer. */
export function dictationHoldFinal(current, text) {
    if (current.state !== DICTATION.LISTENING) return current;
    const finalText = String(text ?? "").trim();
    if (finalText.length === 0) return current;
    return { state: DICTATION.LISTENING, partial: finalText, error: null };
}

/** After a continuous phrase was sent, the same microphone keeps listening. */
export function dictationHoldClear(current) {
    if (current.state !== DICTATION.LISTENING) return current;
    return { state: DICTATION.LISTENING, partial: "", error: null };
}

/** Detener, panic stop or a new turn: stop at once and keep what was heard. */
export function dictationStop(current) {
    if (current.state === DICTATION.IDLE) return current;
    return { state: DICTATION.IDLE, partial: current.partial, error: null };
}

export function dictationFail(current, reason) {
    return {
        state: DICTATION.ERROR,
        partial: current.partial,
        error: String(reason ?? "error de dictado"),
    };
}

/** True while the microphone owns the owner's attention: TTS stops at once. */
export function dictationBusy(current) {
    return (
        current.state === DICTATION.REQUESTING_PERMISSION ||
        current.state === DICTATION.LISTENING
    );
}

/**
 * What the composer would send: the text plus the dictated flag WP-07 reads
 * to speak the answer. It is a description, never an automatic send.
 */
export function dictationSend(current) {
    return { text: current.partial, dictated: current.partial.length > 0 };
}
