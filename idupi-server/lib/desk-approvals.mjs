// Desk approval registry (G4a).
//
// `idupi-desk run` is the only way the desk agent may execute a shell command.
// That helper asks the server for permission; the server parks one entry here
// and answers the long poll only when the owner clicks Aprobar or Rechazar in
// the desk panel.
//
// Fail-closed rules:
//   - Every entry has a deadline (120 s). At expiry it resolves as rejected,
//     never as approved: nobody answered, so nothing may run.
//   - Only a live desk turn can open an entry. Cancelling or finishing that
//     turn rejects everything it left pending.
//   - `detail` is the command the owner sees. It is never logged and never
//     persisted: the approval exists in memory for one decision.
//   - A second decision on the same id answers 409; the first one wins.

import { randomBytes } from "node:crypto";

export const DESK_APPROVAL_ID_PATTERN = /^dap-[0-9a-f]{12}$/;
export const DEFAULT_DESK_APPROVAL_TIMEOUT_MS = 120_000;
export const MAX_DESK_APPROVAL_DETAIL_CHARS = 2000;
export const MAX_DESK_APPROVAL_TITLE_CHARS = 120;

// Bidi overrides/isolates reorder what the owner reads (a card can show a
// harmless command while the executed bytes differ), and zero-width characters
// are invisible separators that survive trim(). Both are stripped from the
// card and flagged.
const HIDDEN_CHARACTERS_PATTERN = /[\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/g;

/** True when `value` carries bidi controls or zero-width characters. */
export function containsHiddenCharacters(value) {
    return /[\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/.test(String(value ?? ""));
}

/** Removes bidi controls and zero-width characters from `value`. */
export function stripHiddenCharacters(value) {
    return String(value ?? "").replace(HIDDEN_CHARACTERS_PATTERN, "");
}

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function clip(value, maxChars) {
    const text = String(value ?? "").replace(/\s+$/g, "");
    return text.length > maxChars ? text.slice(0, maxChars) : text;
}

/**
 * @param {{
 *   deadlineMs?: number,
 *   now?: () => Date | number | string,
 *   onSettled?: (approval: object, decision: { approved: boolean, source: string }) => void,
 * }} [options]
 */
export function createDeskApprovalRegistry({
    deadlineMs = DEFAULT_DESK_APPROVAL_TIMEOUT_MS,
    now = () => new Date(),
    onSettled = null,
} = {}) {
    const deadline = Number.isFinite(deadlineMs) && deadlineMs > 0
        ? Math.floor(deadlineMs)
        : DEFAULT_DESK_APPROVAL_TIMEOUT_MS;

    /** @type {Map<string, { approval: object, resolve: Function, timer: any }>} */
    const entries = new Map();

    function clockMs() {
        const value = typeof now === "function" ? now() : now;
        const date = value instanceof Date ? value : new Date(value);
        return Number.isFinite(date.getTime()) ? date.getTime() : Date.now();
    }

    function publicApproval(entry) {
        return { ...entry.approval };
    }

    function settle(entry, decision) {
        if (!entries.has(entry.approval.id)) return false;
        entries.delete(entry.approval.id);
        if (entry.timer) {
            clearTimeout(entry.timer);
            entry.timer = null;
        }
        entry.approval.resolvedAt = new Date(clockMs()).toISOString();
        entry.approval.decision = decision.approved ? "approved" : "rejected";
        entry.resolve({ approved: decision.approved, source: decision.source });
        if (typeof onSettled === "function") {
            try {
                onSettled(publicApproval(entry), decision);
            } catch {
                // A broken panel listener never changes the decision.
            }
        }
        return true;
    }

    /**
     * Registers one pending command.
     *
     * @param {{ turnId?: string, kind?: string, title?: string, detail?: string }} input
     * @returns {{ approval: object, wait: Promise<{ approved: boolean, source: string }> }}
     */
    function register({ turnId, kind = "run", title = "Ejecutar comando", detail = "" } = {}) {
        const owner = String(turnId ?? "").trim();
        if (owner.length === 0) {
            throw typedError("INVALID_APPROVAL", "turnId is required");
        }
        const createdAtMs = clockMs();
        // The owner reads `detail`; hidden characters would make the shown and
        // the executed strings differ. Strip them and keep a flag so the panel
        // can warn even if a future caller forgets to refuse the command.
        const rawDetail = clip(detail, MAX_DESK_APPROVAL_DETAIL_CHARS);
        const suspicious = containsHiddenCharacters(rawDetail);
        const approval = {
            id: `dap-${randomBytes(6).toString("hex")}`,
            turnId: owner,
            kind: clip(kind, 40) || "run",
            title: clip(title, MAX_DESK_APPROVAL_TITLE_CHARS) || "Ejecutar comando",
            detail: stripHiddenCharacters(rawDetail),
            ...(suspicious ? { suspicious: true } : {}),
            createdAt: new Date(createdAtMs).toISOString(),
            expiresAt: new Date(createdAtMs + deadline).toISOString(),
        };

        let resolveWait;
        const wait = new Promise((resolve) => {
            resolveWait = resolve;
        });
        const entry = { approval, resolve: resolveWait, timer: null };
        entries.set(approval.id, entry);
        entry.timer = setTimeout(() => {
            settle(entry, { approved: false, source: "timeout" });
        }, deadline);
        entry.timer.unref?.();

        return { approval: publicApproval(entry), wait };
    }

    /**
     * Owner decision.
     *
     * @param {string} id
     * @param {boolean} approved
     * @returns {{ ok: true, approval: object } | { ok: false, status: number, reason: string }}
     */
    function resolve(id, approved) {
        if (typeof id !== "string" || !DESK_APPROVAL_ID_PATTERN.test(id)) {
            return { ok: false, status: 404, reason: "unknown approval" };
        }
        const entry = entries.get(id);
        if (!entry) {
            return { ok: false, status: 404, reason: "unknown approval" };
        }
        if (typeof approved !== "boolean") {
            return { ok: false, status: 400, reason: "decision must be a boolean" };
        }
        settle(entry, { approved, source: "owner" });
        return { ok: true, approval: publicApproval(entry) };
    }

    function pending() {
        return [...entries.values()].map(publicApproval);
    }

    function pendingForTurn(turnId) {
        const owner = String(turnId ?? "");
        return pending().filter((approval) => approval.turnId === owner);
    }

    function cancelForTurn(turnId) {
        const owner = String(turnId ?? "");
        let cancelled = 0;
        for (const entry of [...entries.values()]) {
            if (entry.approval.turnId !== owner) continue;
            if (settle(entry, { approved: false, source: "cancelled" })) cancelled += 1;
        }
        return cancelled;
    }

    function cancelAll() {
        let cancelled = 0;
        for (const entry of [...entries.values()]) {
            if (settle(entry, { approved: false, source: "cancelled" })) cancelled += 1;
        }
        return cancelled;
    }

    return {
        deadlineMs: deadline,
        register,
        resolve,
        pending,
        pendingForTurn,
        cancelForTurn,
        cancelAll,
    };
}
