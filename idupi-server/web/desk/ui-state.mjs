// Pure UI decisions shared by the thin Desk client and node:test.
// Kept for compatibility with older consumers; the rendered panel uses PANEL_TABS.
export const DESK_TABS = Object.freeze(["chat", "notices", "approvals", "projects", "settings"]);
export const PANEL_TABS = Object.freeze(["chat", "notices", "updates", "projects", "settings"]);

export function normalizeTab(value) {
    return DESK_TABS.includes(value) ? value : "chat";
}

export function normalizePanelTab(value) {
    return PANEL_TABS.includes(value) ? value : "chat";
}

/**
 * S6/S8: the Actualizaciones tab exists only while the feed has something to
 * show. A stored tab that is hidden falls back to chat instead of an empty page.
 */
export function panelTabVisible(tab, updates = 0) {
    if (tab === "updates") return Number.isFinite(updates) && updates > 0;
    return PANEL_TABS.includes(tab);
}

export function visiblePanelTab(value, updates = 0) {
    const tab = normalizePanelTab(value);
    return panelTabVisible(tab, updates) ? tab : "chat";
}

/** The badge counts new versions and broken launchers (S8). */
export function updatesCount(feed) {
    const items = Array.isArray(feed) ? feed : Array.isArray(feed?.items) ? feed.items : [];
    let count = 0;
    for (const item of items) {
        if (!item || typeof item !== "object") continue;
        if (item.updateAvailable === true || item.status === "broken") count += 1;
    }
    return count;
}

export function adjacentTab(current, direction) {
    const index = Math.max(0, DESK_TABS.indexOf(normalizeTab(current)));
    return DESK_TABS[(index + direction + DESK_TABS.length) % DESK_TABS.length];
}

/**
 * Keyboard order skips tabs that are currently hidden (the updates tab while
 * the feed is empty). Without `isHidden` the plain order is preserved.
 */
export function adjacentPanelTab(current, direction, isHidden) {
    const hidden = typeof isHidden === "function" ? isHidden : () => false;
    const start = Math.max(0, PANEL_TABS.indexOf(normalizePanelTab(current)));
    const step = direction < 0 ? -1 : 1;
    for (let offset = 1; offset <= PANEL_TABS.length; offset += 1) {
        const index = ((start + step * offset) % PANEL_TABS.length + PANEL_TABS.length) % PANEL_TABS.length;
        const candidate = PANEL_TABS[index];
        if (!hidden(candidate)) return candidate;
    }
    return "chat";
}

export function terminalState(terminal, now = Date.now()) {
    if (["working", "idle", "finished", "crashed"].includes(terminal?.state)) return terminal.state;
    if (terminal?.alive === false) {
        return terminal.error || (terminal.exitCode !== 0 && terminal.exitCode !== null) ? "crashed" : "finished";
    }
    const activity = Date.parse(terminal?.lastActivityAt || "");
    return Number.isFinite(activity) && now - activity < 8000 ? "working" : "idle";
}

export function relativeTimeLabel(value, now = Date.now()) {
    const timestamp = Date.parse(value || "");
    if (!Number.isFinite(timestamp)) return "sin actividad";
    const elapsed = Math.max(0, now - timestamp);
    if (elapsed < 60000) return "ahora";
    const minutes = Math.floor(elapsed / 60000);
    if (minutes < 60) return `hace ${minutes} min`;
    const hours = Math.floor(minutes / 60);
    if (hours < 24) return `hace ${hours} h`;
    return `hace ${Math.floor(hours / 24)} d`;
}

export function nextUnreadCount(current, following, arrived = 1) {
    const count = Number.isFinite(current) ? Math.max(0, Math.floor(current)) : 0;
    const incoming = Number.isFinite(arrived) ? Math.max(0, Math.floor(arrived)) : 0;
    return following ? 0 : count + incoming;
}

export function scrollFollowState({ scrollTop = 0, scrollHeight = 0, clientHeight = 0 } = {}) {
    const top = Number.isFinite(scrollTop) ? Math.max(0, scrollTop) : 0;
    const height = Number.isFinite(scrollHeight) ? Math.max(0, scrollHeight) : 0;
    const viewport = Number.isFinite(clientHeight) ? Math.max(0, clientHeight) : 0;
    const distance = Math.max(0, height - viewport - top);
    const atBottom = distance <= 24;
    return {
        atBottom,
        showJump: !atBottom && distance > Math.max(1, viewport),
    };
}

export function mergeTerminalLines(current, incoming, replace = false) {
    const base = replace ? [] : (Array.isArray(current) ? current : []);
    const added = Array.isArray(incoming) ? incoming : [];
    return base.concat(added.map((line) => String(line ?? ""))).slice(-2000);
}

function isActiveTurn(turn) {
    return turn?.status === "running" || turn?.status === "queued";
}

/**
 * The water header is the panel's only ambient signal. One state at a time,
 * in priority order: no connection wins over everything, then the special
 * PC-control mode, then a pending human decision, then work in progress.
 */
export function visualState({ connected = false, approvals = [], notifications = [], turns = [], computer = false } = {}) {
    if (!connected) {
        return { id: "unavailable", title: "La conexión está en pausa." };
    }
    if (computer === true) {
        return { id: "controlling", title: "Estoy cuidando tu PC." };
    }
    if (approvals.length > 0 || notifications.length > 0) {
        return { id: "needs-you", title: "Hay algo que necesita de ti." };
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
