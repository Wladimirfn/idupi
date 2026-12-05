// Pure UI decisions shared by the thin Desk client and node:test.
export const DESK_TABS = Object.freeze(["chat", "notices", "approvals", "projects", "settings"]);

export function normalizeTab(value) {
    return DESK_TABS.includes(value) ? value : "chat";
}

export function adjacentTab(current, direction) {
    const index = Math.max(0, DESK_TABS.indexOf(normalizeTab(current)));
    return DESK_TABS[(index + direction + DESK_TABS.length) % DESK_TABS.length];
}

function isActiveTurn(turn) {
    return turn?.status === "running" || turn?.status === "queued";
}

/**
 * The water header is the panel's only ambient signal. One state at a time,
 * in priority order: no connection wins over everything, then a pending human
 * decision, then the special PC-control mode, then work in progress.
 */
export function visualState({ connected = false, approvals = [], notifications = [], turns = [], computer = false } = {}) {
    if (!connected) {
        return { id: "unavailable", title: "La conexión está en pausa." };
    }
    if (approvals.length > 0 || notifications.length > 0) {
        return { id: "needs-you", title: "Hay algo que necesita de ti." };
    }
    if (computer === true) {
        return { id: "controlling", title: "Estoy cuidando tu PC." };
    }
    if (turns.some(isActiveTurn)) {
        return { id: "working", title: "Manos a la obra." };
    }
    return { id: "ready", title: "Un momento de calma." };
}

/**
 * The phone only forwards open, high-importance notifications, but the sort is
 * explicit so a future feed can carry mixed importance without reshuffling.
 */
export function sortNotifications(items) {
    const list = Array.isArray(items) ? items.slice() : [];
    return list.sort((first, second) => {
        const firstRank = first?.importance === "high" ? 0 : 1;
        const secondRank = second?.importance === "high" ? 0 : 1;
        if (firstRank !== secondRank) return firstRank - secondRank;
        return String(second?.receivedAt || "").localeCompare(String(first?.receivedAt || ""));
    });
}

export function resumeSummary(brief) {
    if (!brief || brief.available !== true || typeof brief.summary !== "string") {
        return "Aún no hay un resumen. La memoria se incluirá al continuar.";
    }
    return brief.summary.trim().slice(0, 1000) || "Aún no hay un resumen. La memoria se incluirá al continuar.";
}

export function relativeLuminance(hex) {
    const channels = hex.replace("#", "").match(/.{2}/g).map((part) => parseInt(part, 16) / 255)
        .map((value) => value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4);
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
}

export function contrastRatio(first, second) {
    const high = Math.max(relativeLuminance(first), relativeLuminance(second));
    const low = Math.min(relativeLuminance(first), relativeLuminance(second));
    return (high + 0.05) / (low + 0.05);
}
