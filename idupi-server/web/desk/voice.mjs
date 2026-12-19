// Pure speech policy for the desk panel, mirroring the phone's
// BubbleVoicePlaybackPolicy.kt. The page owns the side effects (Web Speech);
// this module only decides what would be spoken, so it is unit-tested without
// a browser or audio device.

export const MAX_SPOKEN_CHARS = 1200;

export const SPEECH_PRIORITY = {
    ANSWER: 1,
    APPROVAL: 2,
};

const MARKDOWN_LINK = /\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)/g;
const RAW_URL = /https?:\/\/\S+/gi;
const CODE_FENCE = /```[a-zA-Z0-9_-]*/g;
const HEADING_OR_BULLET = /(?:^|\n)\s*(?:#{1,6}\s+|[-*•]\s+|\d+[.)]\s+)/g;
const EMPHASIS_MARKERS = /[*_`~]+/g;
const MULTIPLE_SPACES = /[ \t]{2,}/g;
const BLANK_LINES = /\n{2,}/g;

/**
 * Cleans markdown and URLs so the voice reads natural Spanish prose, and caps
 * the length at MAX_SPOKEN_CHARS on a clean boundary.
 */
export function sanitizeForSpeech(raw) {
    const text = String(raw ?? "");
    if (text.trim().length === 0) return "";
    let cleaned = text.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    cleaned = cleaned.replace(MARKDOWN_LINK, "$1");
    cleaned = cleaned.replace(RAW_URL, "enlace");
    cleaned = cleaned.replace(CODE_FENCE, "");
    cleaned = cleaned.replace(HEADING_OR_BULLET, "");
    cleaned = cleaned.replace(EMPHASIS_MARKERS, "");
    cleaned = cleaned.replace(BLANK_LINES, ". ");
    const joined = cleaned
        .split("\n")
        .map((line) => line.trim())
        .filter((line) => line.length > 0)
        .map((line) => {
            const last = line[line.length - 1];
            return [".", "!", "?", ":", ";"].includes(last) ? line : `${line}.`;
        })
        .join(" ");
    const normalized = joined.replace(MULTIPLE_SPACES, " ").trim();
    if (normalized.length <= MAX_SPOKEN_CHARS) return normalized;
    const slice = normalized.slice(0, MAX_SPOKEN_CHARS);
    const lastBoundary = Math.max(slice.lastIndexOf("."), slice.lastIndexOf(" "));
    const clipped = lastBoundary > MAX_SPOKEN_CHARS / 2
        ? slice.slice(0, lastBoundary).trimEnd()
        : slice.trimEnd();
    return `${clipped}.`;
}

/**
 * Finds where the next speakable chunk ends in a streaming answer. Returns the
 * exclusive end index of the first complete sentence (or newline), or of a
 * long clause without punctuation, or -1 when more text is needed.
 */
export function speechChunkEnd(text, from = 0) {
    const source = String(text ?? "");
    const start = Math.max(0, Number(from) || 0);
    if (start >= source.length) return -1;
    for (let index = start; index < source.length; index += 1) {
        const char = source[index];
        if (char === "\n") return index + 1;
        if (char === "." || char === "!" || char === "?") {
            const next = source[index + 1];
            if (next === undefined || /\s/.test(next)) return index + 1;
        }
    }
    if (source.length - start >= 220) {
        const slice = source.slice(start, start + 260);
        const space = slice.lastIndexOf(" ");
        if (space > 120) return start + space + 1;
    }
    return -1;
}

/**
 * Auto-read plan for a finished turn. Only a dictated request speaks; repeated
 * status emissions and active approvals never do.
 */
export function planTurnSpeech({
    previousStatus = null,
    status,
    origin = null,
    answer = "",
    approvalActive = false,
} = {}) {
    if (origin !== "dictated") return null;
    if (approvalActive) return null;
    // Only the live transition out of a running turn speaks: a snapshot of an
    // old finished turn after a reconnect must stay silent.
    if (previousStatus !== "running" && previousStatus !== "queued") return null;
    if (status !== "done" && status !== "failed") return null;
    const speechText = sanitizeForSpeech(answer);
    if (speechText.length === 0) return null;
    return { speechText };
}

/**
 * Speaker button: tapping the message being spoken stops it; any other
 * message switches to it. An empty text is ignored, never an error.
 */
export function toggleMessagePlayback({ speakingId = null, tappedId, messageText } = {}) {
    if (speakingId !== null && speakingId === tappedId) return { action: "stop" };
    const speechText = sanitizeForSpeech(messageText);
    if (speechText.length === 0) return { action: "ignore" };
    return { action: "speak", speechText };
}

/** An approval voice always wins over an answer; an answer never cuts an approval. */
export function shouldPreempt(currentPriority, incomingPriority) {
    if (currentPriority === null || currentPriority === undefined) return true;
    return incomingPriority > currentPriority;
}
