// Text view of a PTY stream (round 2): the SSE tail the app shows instead of
// the binary firehose. Complete lines only, ANSI stripped, CR/LF normalized.
//
// Kept pure so the route can be tested without a server and the same rules are
// reused for the replay tail and live lines.

// CSI: ESC [ params intermediates final. OSC: ESC ] ... BEL or ESC \. Other
// two-byte escapes (charset selection, etc.) are dropped last.
const ANSI_CSI = /\x1b\[[0-?]*[ -/]*[@-~]/g;
const ANSI_OSC = /\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)/g;
const ANSI_ESCAPE = /\x1b[@-Z\\-_]/g;
const CONTROL = /[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g;

/** Normalizes CRLF and lone CR to "\n". */
export function normalizeNewlines(value) {
    return String(value ?? "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
}

/** Removes ANSI/OSC sequences and normalizes CR/LF to "\n". */
export function stripAnsi(value) {
    return normalizeNewlines(value)
        .replace(ANSI_OSC, "")
        .replace(ANSI_CSI, "")
        .replace(ANSI_ESCAPE, "")
        .replace(CONTROL, "");
}

/**
 * Splits raw text into complete lines (without their "\n") and the trailing
 * partial line. A leading "\n" yields one empty line, which is a real blank
 * line in terminal output. CR is normalized first so a Windows CRLF counts as
 * one line break.
 *
 * @param {string} value
 * @returns {{ lines: string[], pending: string }}
 */
export function splitRawLines(value) {
    const text = normalizeNewlines(value);
    const last = text.lastIndexOf("\n");
    if (last < 0) return { lines: [], pending: text };
    return {
        lines: text.slice(0, last).split("\n"),
        pending: text.slice(last + 1),
    };
}

/** Strips ANSI and returns the last `limit` complete lines. */
export function tailLines(value, limit = 200) {
    const max = Number.isInteger(limit) && limit > 0 ? limit : 200;
    const { lines } = splitRawLines(stripAnsi(value));
    return lines.slice(-max);
}

/** SSE frame, same shape desk-routes.mjs uses. */
export function formatSseEvent(event, data) {
    const name = String(event ?? "message").replace(/[^\w-]/g, "");
    const payload = typeof data === "string" ? data : JSON.stringify(data ?? null);
    return `event: ${name}\ndata: ${payload.replace(/\r?\n/g, "\ndata: ")}\n\n`;
}
