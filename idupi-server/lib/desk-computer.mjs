// Desk computer use (G5a): the desk agent can see and operate the PC.
//
// The owner asked for an agent that works like Gentle Dot (MIT): screenshot,
// click, type, shortcuts, open apps. Everything that decides what is allowed
// lives HERE, server-side, because the agent prompt is not a boundary:
//
//   - session grant: the first computer action of a turn asks the owner once
//     ("IDUPI quiere usar tu PC") and the grant dies with the turn, unless
//     Modo confianza (including "Siempre") is on;
//   - blocklist: an action is refused while the foreground window (or the
//     window under the click) belongs to a password manager, UAC/consent, a
//     credential dialog or a banking site. Always on, in every mode;
//   - risky controls: clicking or pressing Enter while a window title matches
//     the risk words (send/pay/buy/delete/confirm/transfer + Spanish) asks the
//     owner, unless trust mode is on; with trust on it proceeds and logs the
//     kind only;
//   - rate limit: <= 10 actions/s and <= 600 per turn;
//   - panic stop: cancels the session and any queued batch step;
//   - screenshots are written inside the desk workspace and deleted when the
//     turn ends, unless the owner chose to keep them.
//
// Privacy: logs carry the action kind and counters only. Never typed text,
// coordinates, window titles or screenshots.
//
// Coordinates are in SCREENSHOT pixel space. mapShotPoint turns them into the
// physical desktop point, then into the monitor-relative normalised pair the Go
// screen helper already accepts (DPI aware: the helper is per-monitor aware and
// every rect here is physical).

import { spawn as nodeSpawn } from "node:child_process";
import { mkdirSync, readFileSync, rmSync, unlinkSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";

/** Longest side of a saved screenshot, in pixels. */
export const MAX_SCREENSHOT_LONG_SIDE = 1280;
/** Owner-visible rate cap: actions per second. */
export const MAX_ACTIONS_PER_SECOND = 10;
/** Owner-visible cap: actions per turn. */
export const MAX_ACTIONS_PER_TURN = 600;
/** One `screen batch` carries at most this many steps. */
export const MAX_BATCH_STEPS = 20;
/** A single `type` writes at most this many characters. */
export const MAX_TYPE_CHARS = 2000;
/** `open-app` accepts a name, never a path or arguments. */
export const MAX_APP_NAME_CHARS = 120;
export const MAX_KEY_COMBO_CHARS = 40;
/**
 * Bounded wait after a computer session starts, before the first capture. The
 * desk shell merges its open panel back into the bubble when it hears the
 * session start (~320 ms animation); a screenshot taken inside that window still
 * contains the panel. 600 ms covers the merge without stalling the agent.
 */
export const DEFAULT_PANEL_SETTLE_MS = 600;

/** Actions a computer route can run (batch shares the same set). */
export const COMPUTER_ACTIONS = Object.freeze([
    "click",
    "move",
    "drag",
    "type",
    "key",
    "scroll",
    "open-app",
]);

/** Fixed, log-safe labels shown on a risk card (never the window title). */
const ACTION_LABELS = Object.freeze({
    click: "Un clic",
    drag: "Arrastrar",
    key: "Una tecla",
    type: "Escribir",
    move: "Mover el mouse",
    scroll: "Desplazar",
    "open-app": "Abrir una app",
});

// --- blocklist -------------------------------------------------------------

// Process executable names (lowercase, no extension needed) and title text
// that identify a window no automation may touch. Matching is substring-based
// on purpose: "1Password", "Bitwarden - Vault" and "KeePassXC" all count.
const PASSWORD_MANAGER_PROCESSES = [
    "1password",
    "bitwarden",
    "keepass",
    "lastpass",
    "dashlane",
];
const PASSWORD_MANAGER_TITLES = [
    "1password",
    "bitwarden",
    "keepass",
    "lastpass",
    "dashlane",
];
const UAC_PROCESSES = ["consent", "logonui"];
const UAC_TITLES = [
    "user account control",
    "control de cuentas de usuario",
];
const CREDENTIAL_PROCESSES = [
    "credentialui",
    "securityhealthhost",
    "sechealthui",
];
const CREDENTIAL_TITLES = [
    "windows security",
    "seguridad de windows",
    "administrador de credenciales",
    "credential manager",
    "credenciales de windows",
];
// Banking sites are detected by window title: the browser tab title carries
// the site name. Bank apps on the PC match the same names.
const BANKING_TITLES = [
    "online banking",
    "banca en línea",
    "banca en linea",
    "chase",
    "bank of america",
    "wells fargo",
    "citibank",
    "hsbc",
    "barclays",
    "bbva",
    "santander",
    "banorte",
    "banamex",
    "bancolombia",
    "nubank",
    "itau",
    "banco ",
];

/** Lowercase haystack for one window descriptor. */
export function windowHaystack(win) {
    if (!win || typeof win !== "object") return "";
    const title = typeof win.title === "string" ? win.title : "";
    const process = typeof win.process === "string" ? win.process : "";
    return `${title}\n${process}`.toLowerCase();
}

function matchesAny(haystack, needles) {
    return needles.some((needle) => haystack.includes(needle));
}

/**
 * Why this window is off limits, or null when it is ordinary.
 *
 * @param {{ title?: string, process?: string } | null} win
 * @returns {"password_manager" | "uac" | "credential" | "banking" | null}
 */
export function classifyBlockedWindow(win) {
    const text = windowHaystack(win);
    if (text.length === 0) return null;
    if (matchesAny(text, PASSWORD_MANAGER_PROCESSES) || matchesAny(text, PASSWORD_MANAGER_TITLES)) {
        return "password_manager";
    }
    if (matchesAny(text, UAC_PROCESSES) || matchesAny(text, UAC_TITLES)) return "uac";
    if (matchesAny(text, CREDENTIAL_PROCESSES) || matchesAny(text, CREDENTIAL_TITLES)) return "credential";
    if (matchesAny(text, BANKING_TITLES)) return "banking";
    return null;
}

/** Owner-facing (neutral Spanish) text for one block reason. */
export function blockedReasonText(reason) {
    switch (reason) {
        case "password_manager":
            return "un gestor de contraseñas";
        case "uac":
            return "el aviso de seguridad de Windows";
        case "credential":
            return "un diálogo de credenciales";
        case "banking":
            return "una ventana de banca";
        default:
            return "una ventana protegida";
    }
}

// --- risky controls --------------------------------------------------------

// Copied from Gentle Dot's MIT risk list and extended with the phrases our
// owner's own copy of it uses. Whole words only: "Sender" and "Paypal" are not
// "send" and "pay".
const RISKY_WORDS = [
    "send",
    "pay",
    "buy",
    "purchase",
    "delete",
    "remove",
    "submit",
    "confirm",
    "transfer",
    "place order",
    "checkout",
    "enviar",
    "pagar",
    "comprar",
    "eliminar",
    "borrar",
    "confirmar",
    "transferir",
];

function words(text) {
    return String(text ?? "")
        .toLowerCase()
        .split(/[^\p{L}\p{N}]+/u)
        .filter((word) => word.length > 0);
}

/**
 * The first risky word or phrase in `text` (whole words, case-insensitive),
 * or null.
 *
 * @param {string} text
 * @returns {string | null}
 */
export function classifyRiskText(text) {
    const list = words(text);
    if (list.length === 0) return null;
    for (const entry of RISKY_WORDS) {
        const needle = entry.split(" ");
        for (let index = 0; index + needle.length <= list.length; index += 1) {
            let hit = true;
            for (let offset = 0; offset < needle.length; offset += 1) {
                if (list[index + offset] !== needle[offset]) {
                    hit = false;
                    break;
                }
            }
            if (hit) return entry;
        }
    }
    return null;
}

/** A window title that matches a risk word, or null. */
export function classifyRiskWindow(win) {
    if (!win || typeof win !== "object") return null;
    return classifyRiskText(typeof win.title === "string" ? win.title : "");
}

// --- keyboard --------------------------------------------------------------

const MODIFIER_KEYS = Object.freeze({
    ctrl: 0x11,
    control: 0x11,
    alt: 0x12,
    shift: 0x10,
    win: 0x5b,
    meta: 0x5b,
    super: 0x5b,
    windows: 0x5b,
});

const NAMED_KEYS = Object.freeze({
    space: 0x20,
    tab: 0x09,
    enter: 0x0d,
    return: 0x0d,
    esc: 0x1b,
    escape: 0x1b,
    back: 0x08,
    backspace: 0x08,
    delete: 0x2e,
    del: 0x2e,
    insert: 0x2d,
    home: 0x24,
    end: 0x23,
    pageup: 0x21,
    pgup: 0x21,
    pagedown: 0x22,
    pgdn: 0x22,
    up: 0x26,
    down: 0x28,
    left: 0x25,
    right: 0x27,
    plus: 0xbb,
    minus: 0xbd,
});

/**
 * Parses "ctrl+s", "alt+tab", "enter", "ctrl+shift+esc", "win+r", "f12".
 * Returns the virtual keys a chord needs, in a deterministic order.
 *
 * @param {string} combo
 * @returns {{ ok: true, vk: number, modifiers: number[], isEnter: boolean, key: string } | { ok: false, error: string }}
 */
export function parseKeyCombo(combo) {
    const raw = String(combo ?? "").trim().toLowerCase();
    if (raw.length === 0) return { ok: false, error: "Falta la combinación de teclas." };
    if (raw.length > MAX_KEY_COMBO_CHARS) return { ok: false, error: "La combinación es demasiado larga." };
    const parts = raw.split("+").map((part) => part.trim());
    if (parts.some((part) => part.length === 0)) {
        return { ok: false, error: "La combinación tiene un signo + vacío." };
    }
    const modifiers = [];
    let vk = null;
    let key = "";
    for (const token of parts) {
        if (Object.prototype.hasOwnProperty.call(MODIFIER_KEYS, token)) {
            const code = MODIFIER_KEYS[token];
            if (!modifiers.includes(code)) modifiers.push(code);
            continue;
        }
        if (vk !== null) return { ok: false, error: "Solo se admite una tecla por combinación." };
        const code = keyCode(token);
        if (code === null) return { ok: false, error: `No conozco la tecla "${token}".` };
        vk = code;
        key = token;
    }
    if (vk === null) {
        // A lone modifier is a legitimate key tap: "win" opens Start, "ctrl"
        // on its own is a real key. It goes out as ONE atomic keyvk (the
        // helper presses and releases it in a single SendInput call). Two or
        // more modifiers without a final key ("ctrl+alt") stay invalid: there
        // is nothing to press.
        if (parts.length === 1 && modifiers.length === 1) {
            return { ok: true, vk: modifiers[0], modifiers: [], isEnter: false, key: parts[0] };
        }
        return { ok: false, error: "La combinación no tiene una tecla final." };
    }
    return { ok: true, vk, modifiers, isEnter: vk === 0x0d, key };
}

function keyCode(token) {
    if (token.length === 1) {
        const code = token.charCodeAt(0);
        if (code >= 97 && code <= 122) return code - 97 + 65; // a-z -> VK
        if (code >= 48 && code <= 57) return code;
    }
    if (Object.prototype.hasOwnProperty.call(NAMED_KEYS, token)) return NAMED_KEYS[token];
    if (/^f([1-9]|1[0-9]|2[0-4])$/.test(token)) {
        return 0x70 + Number(token.slice(1)) - 1;
    }
    return null;
}

// --- coordinate mapping ----------------------------------------------------

function clamp01(value) {
    if (!Number.isFinite(value)) return 0;
    return Math.max(0, Math.min(1, value));
}

/**
 * Maps one screenshot pixel to the physical desktop and to the
 * monitor-relative normalised pair the Go helper takes.
 *
 * `source` is the physical rect the screenshot was cut from (the virtual
 * desktop or the active window); `shotWidth/shotHeight` is the saved PNG size.
 *
 * @param {{ x: number, y: number }} point
 * @param {{ shotWidth: number, shotHeight: number, source: { x: number, y: number, width: number, height: number } }} shot
 * @param {Array<{ x: number, y: number, width: number, height: number, primary?: boolean }>} monitors
 */
export function mapShotPoint(point, shot, monitors) {
    const x = Number(point?.x);
    const y = Number(point?.y);
    const list = Array.isArray(monitors) ? monitors.filter((m) => m && m.width > 0 && m.height > 0) : [];
    if (!Number.isFinite(x) || !Number.isFinite(y)) {
        return { ok: false, code: "INVALID_POINT", error: "Las coordenadas deben ser números." };
    }
    const shotWidth = Number(shot?.shotWidth);
    const shotHeight = Number(shot?.shotHeight);
    const source = shot?.source;
    if (
        !Number.isFinite(shotWidth) || shotWidth <= 0 ||
        !Number.isFinite(shotHeight) || shotHeight <= 0 ||
        !source || !Number.isFinite(source.x) || !Number.isFinite(source.y) ||
        !(source.width > 0) || !(source.height > 0)
    ) {
        return { ok: false, code: "NO_SHOT", error: "No hay una captura para traducir esas coordenadas." };
    }
    if (x < 0 || y < 0 || x > shotWidth - 1 || y > shotHeight - 1) {
        return {
            ok: false,
            code: "INVALID_POINT",
            error: `Las coordenadas están fuera de la captura (0..${shotWidth - 1}, 0..${shotHeight - 1}).`,
        };
    }
    const physicalX = source.x + ((x + 0.5) * source.width) / shotWidth;
    const physicalY = source.y + ((y + 0.5) * source.height) / shotHeight;

    let monitor = list.find((m) =>
        physicalX >= m.x && physicalX < m.x + m.width &&
        physicalY >= m.y && physicalY < m.y + m.height);
    if (!monitor) {
        monitor = list.find((m) => m.primary === true) ?? list[0];
    }
    if (!monitor) {
        return { ok: false, code: "NO_MONITOR", error: "No hay monitores disponibles." };
    }
    return {
        ok: true,
        monitorIndex: monitor.id ?? monitor.index ?? list.indexOf(monitor),
        // -1 so nx=1 lands on the monitor's last pixel, matching the helper.
        nx: clamp01((physicalX - monitor.x) / Math.max(1, monitor.width - 1)),
        ny: clamp01((physicalY - monitor.y) / Math.max(1, monitor.height - 1)),
        physicalX: Math.round(physicalX),
        physicalY: Math.round(physicalY),
    };
}

/**
 * Maps one physical desktop point back to the monitor-relative normalised
 * pair the helper's absolute input expects (the inverse of mapShotPoint's
 * second half). Used to hand the owner's cursor back after an agent action.
 *
 * @param {Array<{ x: number, y: number, width: number, height: number, primary?: boolean }>} monitors
 * @param {number} x physical desktop pixels
 * @param {number} y physical desktop pixels
 * @returns {{ monitorIndex: number, nx: number, ny: number } | null}
 */
export function physicalToMonitorPoint(monitors, x, y) {
    const px = Number(x);
    const py = Number(y);
    if (!Number.isFinite(px) || !Number.isFinite(py)) return null;
    const list = Array.isArray(monitors) ? monitors.filter((m) => m && m.width > 0 && m.height > 0) : [];
    if (list.length === 0) return null;
    let monitor = list.find((m) =>
        px >= m.x && px < m.x + m.width && py >= m.y && py < m.y + m.height);
    if (!monitor) monitor = list.find((m) => m.primary === true) ?? list[0];
    return {
        monitorIndex: monitor.id ?? monitor.index ?? list.indexOf(monitor),
        nx: clamp01((px - monitor.x) / Math.max(1, monitor.width - 1)),
        ny: clamp01((py - monitor.y) / Math.max(1, monitor.height - 1)),
    };
}

/** Virtual desktop rect unioning every monitor. */
export function virtualBounds(monitors) {
    const list = Array.isArray(monitors) ? monitors.filter((m) => m && m.width > 0 && m.height > 0) : [];
    if (list.length === 0) return null;
    let minX = list[0].x;
    let minY = list[0].y;
    let maxX = list[0].x + list[0].width;
    let maxY = list[0].y + list[0].height;
    for (const m of list.slice(1)) {
        minX = Math.min(minX, m.x);
        minY = Math.min(minY, m.y);
        maxX = Math.max(maxX, m.x + m.width);
        maxY = Math.max(maxY, m.y + m.height);
    }
    return { x: minX, y: minY, width: maxX - minX, height: maxY - minY };
}

function rectOverlapArea(monitor, rect) {
    const left = Math.max(monitor.x, rect.x);
    const top = Math.max(monitor.y, rect.y);
    const right = Math.min(monitor.x + monitor.width, rect.x + rect.width);
    const bottom = Math.min(monitor.y + monitor.height, rect.y + rect.height);
    if (right <= left || bottom <= top) return 0;
    return (right - left) * (bottom - top);
}

/**
 * Monitor that holds most of `win` (the foreground window rect). A window
 * straddling two screens belongs to the one with the largest visible area;
 * no usable window falls back to the primary monitor, then the first one.
 *
 * @param {{ x?: number, y?: number, width?: number, height?: number } | null} win
 * @param {Array<{ x: number, y: number, width: number, height: number, primary?: boolean }>} monitors
 */
export function monitorForWindow(win, monitors) {
    const list = Array.isArray(monitors) ? monitors.filter((m) => m && m.width > 0 && m.height > 0) : [];
    if (list.length === 0) return null;
    const primary = list.find((m) => m.primary === true) ?? list[0];
    const rect = win && typeof win === "object"
        ? {
            x: Number(win.x),
            y: Number(win.y),
            width: Number(win.width),
            height: Number(win.height),
        }
        : null;
    if (!rect || !Number.isFinite(rect.x) || !Number.isFinite(rect.y) ||
        !(rect.width > 0) || !(rect.height > 0)) {
        return primary;
    }
    let best = null;
    let bestArea = 0;
    for (const monitor of list) {
        const area = rectOverlapArea(monitor, rect);
        if (area > bestArea) {
            best = monitor;
            bestArea = area;
        }
    }
    return best ?? primary;
}

// --- rate limit ------------------------------------------------------------

/**
 * Sliding-window limiter: MAX_ACTIONS_PER_SECOND in the last 1000 ms and a
 * hard per-turn quota. Rejected attempts are not counted.
 *
 * @param {{ perSecond?: number, perTurn?: number, now?: () => number }} [options]
 */
export function createActionLimiter({
    perSecond = MAX_ACTIONS_PER_SECOND,
    perTurn = MAX_ACTIONS_PER_TURN,
    now = () => Date.now(),
} = {}) {
    const state = new Map(); // turnId -> { events: number[], total: number }

    function stateFor(turnId) {
        let entry = state.get(turnId);
        if (!entry) {
            entry = { events: [], total: 0 };
            state.set(turnId, entry);
        }
        return entry;
    }

    function prune(entry, at) {
        while (entry.events.length > 0 && at - entry.events[0] >= 1000) entry.events.shift();
    }

    return {
        /**
         * @param {string} turnId
         * @param {number} [weight]
         * @returns {{ ok: true } | { ok: false, code: string, error: string }}
         */
        allow(turnId, weight = 1) {
            const count = Math.max(1, Math.floor(weight));
            const entry = stateFor(turnId);
            const at = now();
            prune(entry, at);
            if (entry.total + count > perTurn) {
                return { ok: false, code: "RATE_LIMIT", error: "Llegaste al máximo de acciones por pedido." };
            }
            if (entry.events.length + count > perSecond) {
                return { ok: false, code: "RATE_LIMIT", error: "Demasiadas acciones seguidas; espera un momento." };
            }
            for (let index = 0; index < count; index += 1) entry.events.push(at);
            entry.total += count;
            return { ok: true };
        },
        reset(turnId) {
            state.delete(turnId);
        },
        totals(turnId) {
            return state.get(turnId)?.total ?? 0;
        },
    };
}

// --- action validation -----------------------------------------------------

function numberIn(value, min, max) {
    const number = Number(value);
    if (!Number.isFinite(number)) return null;
    if (number < min || number > max) return null;
    return number;
}

function pointParams(step) {
    const x = numberIn(step.x, 0, 100_000);
    const y = numberIn(step.y, 0, 100_000);
    if (x === null || y === null) return null;
    return { x: Math.round(x), y: Math.round(y) };
}

/**
 * Validates one action object (a single `screen <action>` body or one batch
 * step). Returns normalised params so the executor never trusts raw input.
 *
 * @param {object} step
 * @returns {{ ok: true, params: object } | { ok: false, code: string, error: string }}
 */
export function validateComputerStep(step) {
    if (!step || typeof step !== "object" || Array.isArray(step)) {
        return { ok: false, code: "INVALID_STEP", error: "Cada acción debe ser un objeto." };
    }
    const action = String(step.action ?? "").trim();
    if (!COMPUTER_ACTIONS.includes(action)) {
        return { ok: false, code: "UNKNOWN_ACTION", error: `Acción desconocida: ${action || "(vacía)"}.` };
    }
    switch (action) {
        case "click": {
            const point = pointParams(step);
            if (!point) return { ok: false, code: "INVALID_POINT", error: "click necesita x e y." };
            const button = step.button === "right" || step.right === true ? "right" : "left";
            return { ok: true, params: { action, ...point, button, double: step.double === true } };
        }
        case "move": {
            const point = pointParams(step);
            if (!point) return { ok: false, code: "INVALID_POINT", error: "move necesita x e y." };
            return { ok: true, params: { action, ...point } };
        }
        case "drag": {
            const x1 = numberIn(step.x1, 0, 100_000);
            const y1 = numberIn(step.y1, 0, 100_000);
            const x2 = numberIn(step.x2, 0, 100_000);
            const y2 = numberIn(step.y2, 0, 100_000);
            if ([x1, y1, x2, y2].some((value) => value === null)) {
                return { ok: false, code: "INVALID_POINT", error: "drag necesita x1, y1, x2 e y2." };
            }
            return {
                ok: true,
                params: {
                    action,
                    x1: Math.round(x1),
                    y1: Math.round(y1),
                    x2: Math.round(x2),
                    y2: Math.round(y2),
                },
            };
        }
        case "type": {
            const text = typeof step.text === "string" ? step.text : "";
            if (text.length === 0) return { ok: false, code: "INVALID_TEXT", error: "type necesita un texto." };
            if (text.length > MAX_TYPE_CHARS) {
                return { ok: false, code: "INVALID_TEXT", error: `El texto supera ${MAX_TYPE_CHARS} caracteres.` };
            }
            if (/[\r\n]/.test(text)) {
                return {
                    ok: false,
                    code: "INVALID_TEXT",
                    error: "type escribe una sola línea; usa key enter para enviar.",
                };
            }
            return { ok: true, params: { action, text } };
        }
        case "key": {
            const combo = typeof step.combo === "string" ? step.combo.trim() : "";
            const parsed = parseKeyCombo(combo);
            if (!parsed.ok) return { ok: false, code: "INVALID_KEY", error: parsed.error };
            return { ok: true, params: { action, combo, ...parsed } };
        }
        case "scroll": {
            const dx = numberIn(step.dx ?? 0, -50, 50);
            const dy = numberIn(step.dy ?? 0, -50, 50);
            if (dx === null || dy === null) {
                return { ok: false, code: "INVALID_SCROLL", error: "scroll necesita dx y dy entre -50 y 50." };
            }
            if (dx === 0 && dy === 0) {
                return { ok: false, code: "INVALID_SCROLL", error: "scroll necesita dx o dy distinto de cero." };
            }
            return { ok: true, params: { action, dx: Math.round(dx), dy: Math.round(dy) } };
        }
        case "open-app": {
            const name = typeof step.name === "string" ? step.name.trim() : "";
            if (name.length === 0) {
                return { ok: false, code: "INVALID_APP", error: "open-app necesita un nombre." };
            }
            if (name.length > MAX_APP_NAME_CHARS) {
                return { ok: false, code: "INVALID_APP", error: "El nombre de la app es demasiado largo." };
            }
            if (/[\u0000-\u001f]/.test(name)) {
                return { ok: false, code: "INVALID_APP", error: "El nombre de la app tiene caracteres inválidos." };
            }
            if (/[\\/]/.test(name)) {
                return {
                    ok: false,
                    code: "INVALID_APP",
                    error: "open-app usa el nombre de la app, no una ruta.",
                };
            }
            return { ok: true, params: { action, name } };
        }
        default:
            return { ok: false, code: "UNKNOWN_ACTION", error: "Acción desconocida." };
    }
}

/** Validates a whole `screen batch` array. */
/** Largest accepted capture region side, in virtual-desktop pixels. */
export const MAX_CAPTURE_REGION_SIDE = 10000;

/**
 * Validates a requested capture region. Null/undefined means the whole
 * screen. Coordinates may be negative (a monitor left of the primary one) but
 * must be integers, and the region must have a positive, bounded size.
 *
 * @param {unknown} raw
 * @returns {{ x: number, y: number, width: number, height: number } | null}
 */
export function validateCaptureRegion(raw) {
    if (raw === undefined || raw === null) return null;
    if (typeof raw !== "object" || Array.isArray(raw)) {
        throw typedError("INVALID_CAPTURE", "region must be an object with x, y, width and height.");
    }
    const values = {};
    for (const key of ["x", "y", "width", "height"]) {
        const value = raw[key];
        if (!Number.isInteger(value)) {
            throw typedError("INVALID_CAPTURE", `region.${key} must be an integer.`);
        }
        values[key] = value;
    }
    if (Math.abs(values.x) > 100000 || Math.abs(values.y) > 100000) {
        throw typedError("INVALID_CAPTURE", "region origin is out of range.");
    }
    if (
        values.width < 1 || values.height < 1 ||
        values.width > MAX_CAPTURE_REGION_SIDE || values.height > MAX_CAPTURE_REGION_SIDE
    ) {
        throw typedError("INVALID_CAPTURE", `region must be between 1x1 and ${MAX_CAPTURE_REGION_SIDE}x${MAX_CAPTURE_REGION_SIDE}.`);
    }
    return values;
}

export function validateBatchSteps(steps) {
    if (!Array.isArray(steps) || steps.length === 0) {
        return { ok: false, code: "INVALID_BATCH", error: "batch necesita una lista de pasos." };
    }
    if (steps.length > MAX_BATCH_STEPS) {
        return { ok: false, code: "INVALID_BATCH", error: `batch admite hasta ${MAX_BATCH_STEPS} pasos.` };
    }
    const params = [];
    for (const step of steps) {
        const checked = validateComputerStep(step);
        if (!checked.ok) return checked;
        params.push(checked.params);
    }
    return { ok: true, steps: params };
}

// --- app lookup (Start menu + registered App Paths) ------------------------

/**
 * Launchable registered executable: an absolute .exe path without quotes or
 * control characters. App Paths entries come from the registry, never from the
 * model; this check is the last gate before the path reaches Start-Process.
 */
export function isLaunchableExePath(path) {
    if (typeof path !== "string") return false;
    const trimmed = path.trim();
    if (trimmed.length === 0 || trimmed.length > 1024) return false;
    if (/[\u0000-\u001f"]/.test(trimmed)) return false;
    if (!/^[a-zA-Z]:\\/.test(trimmed) && !/^\\\\/.test(trimmed)) return false;
    return /\.exe$/i.test(trimmed);
}

/**
 * One PowerShell pass lists both sources:
 *   - Get-StartApps: every Start-menu entry with its AppsFolder AppID;
 *   - App Paths: the exe name registered under HKLM, HKLM\WOW6432Node and
 *     HKCU, with the registered path. Brave, for example, has no Start-menu
 *     entry but IS in HKLM App Paths.
 * Entries keep their source so the launch path never guesses: AppID entries
 * launch by shell:AppsFolder, App Paths entries launch their validated exe.
 */
const APP_CATALOG_SCRIPT = [
    "$apps = @();",
    "try { $apps = @(Get-StartApps | Select-Object Name,AppID) } catch {}",
    "$roots = @(",
    "  'HKLM:\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths',",
    "  'HKLM:\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\App Paths',",
    "  'HKCU:\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths'",
    ");",
    "$paths = @();",
    "foreach ($root in $roots) {",
    "  try {",
    "    foreach ($key in Get-ChildItem -LiteralPath $root -ErrorAction Stop) {",
    "      $exe = [string]$key.PSChildName;",
    "      $path = [string]$key.GetValue('');",
    "      if ($path) { $path = [Environment]::ExpandEnvironmentVariables($path.Trim('\"')) }",
    "      if ($exe -match '\\.exe$' -and $path -and (Test-Path -LiteralPath $path -PathType Leaf)) {",
    "        $paths += [pscustomobject]@{ Name = [System.IO.Path]::GetFileNameWithoutExtension($exe); AppID = $null; ExePath = $path }",
    "      }",
    "    }",
    "  } catch {}",
    "}",
    "$all = @();",
    "foreach ($app in $apps) { $all += [pscustomobject]@{ Name = [string]$app.Name; AppID = [string]$app.AppID; ExePath = $null } }",
    "$all += $paths;",
    "if ($all.Count -eq 0) { '[]' } else { ConvertTo-Json -InputObject @($all) -Compress }",
].join(" ");

/**
 * Parses the catalog JSON into `{ name, appId, exePath, kind }` entries.
 * Start-menu rows keep their AppID; App Paths rows must carry a launchable
 * absolute .exe and are deduplicated by name (HKLM wins over WOW6432Node and
 * HKCU because it is read first).
 *
 * @param {string} raw
 * @returns {Array<{ name: string, appId: string | null, exePath: string | null, kind: "start" | "app-path" }>}
 */
export function parseAppCatalogJson(raw) {
    let parsed;
    try {
        const text = String(raw ?? "").trim();
        parsed = JSON.parse(text.length > 0 ? text : "[]");
    } catch {
        return [];
    }
    const rows = Array.isArray(parsed) ? parsed : [parsed];
    const apps = [];
    const seenAppPaths = new Set();
    for (const row of rows) {
        if (!row || typeof row !== "object") continue;
        const name = typeof row.Name === "string" ? row.Name.trim() : "";
        if (name.length === 0) continue;
        const appId = typeof row.AppID === "string" ? row.AppID.trim() : "";
        if (appId.length > 0) {
            apps.push({ name, appId, exePath: null, kind: "start" });
            continue;
        }
        const exePath = typeof row.ExePath === "string" ? row.ExePath.trim() : "";
        if (!isLaunchableExePath(exePath)) continue;
        const key = name.toLowerCase();
        if (seenAppPaths.has(key)) continue;
        seenAppPaths.add(key);
        apps.push({ name, appId: null, exePath, kind: "app-path" });
    }
    return apps;
}

/**
 * Default app catalog: one union list plus the two launch shapes it needs.
 * `launch(entry)` accepts the catalog entry itself (never a path typed by the
 * model) and is also kept string-compatible for older callers.
 */
export function createDefaultAppCatalog() {
    return {
        list: () => new Promise((resolve) => {
            const child = spawnProcess("powershell.exe", [
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy", "Bypass",
                "-Command", APP_CATALOG_SCRIPT,
            ]);
            let stdout = "";
            let settled = false;
            const finish = (apps) => {
                if (settled) return;
                settled = true;
                clearTimeout(timer);
                resolve(apps);
            };
            const timer = setTimeout(() => {
                try {
                    child.kill?.();
                } catch {
                    // Already gone.
                }
                finish([]);
            }, 15_000);
            timer.unref?.();
            child.stdout?.on("data", (chunk) => {
                if (stdout.length < 512 * 1024) stdout += String(chunk);
            });
            child.stderr?.on("data", () => {
                // The catalog is best effort; stderr is never surfaced.
            });
            child.on?.("error", () => finish([]));
            child.on?.("close", () => finish(parseAppCatalogJson(stdout)));
        }),
        launch: (entry) => {
            if (typeof entry === "string") return launchStartApp(entry);
            if (entry && typeof entry === "object" && typeof entry.exePath === "string") {
                return launchExe(entry.exePath);
            }
            return launchStartApp(String(entry?.appId ?? ""));
        },
    };
}

function runStartProcess(script, extraEnv = null, timeoutMs = 20_000) {
    return new Promise((resolve, reject) => {
        const child = spawnProcess(
            "powershell.exe",
            ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script],
            extraEnv,
        );
        let stderr = "";
        let settled = false;
        const finish = (err) => {
            if (settled) return;
            settled = true;
            clearTimeout(timer);
            if (err) reject(err);
            else resolve();
        };
        const timer = setTimeout(() => {
            try {
                child.kill?.();
            } catch {
                // Already gone.
            }
            finish(new Error("Start-Process timed out"));
        }, timeoutMs);
        timer.unref?.();
        child.stderr?.on("data", (chunk) => {
            if (stderr.length < 4096) stderr += String(chunk);
        });
        child.on?.("error", (err) => finish(err));
        child.on?.("close", (code) => {
            if (code === 0) finish(null);
            else finish(new Error(`Start-Process exited with ${code}: ${stderr.slice(0, 200)}`));
        });
    });
}

/** Start-menu / UWP app: the AppID is the only thing the shell needs. */
function launchStartApp(appId) {
    const id = String(appId ?? "");
    if (id.length === 0) return Promise.reject(new Error("app id is required"));
    return runStartProcess(
        "Start-Process ('shell:AppsFolder\\' + $env:IDUPI_APP_ID)",
        { IDUPI_APP_ID: id },
    );
}

/**
 * Registered App Paths exe: the path travels in the environment, never in the
 * script text, so PowerShell does not parse (or the model influence) anything
 * but the validated registry value.
 */
function launchExe(exePath) {
    if (!isLaunchableExePath(exePath)) {
        return Promise.reject(new Error("registered app path is not a launchable exe"));
    }
    return runStartProcess(
        "Start-Process -FilePath $env:IDUPI_APP_EXE",
        { IDUPI_APP_EXE: exePath },
    );
}

// Spawned shell commands are injectable for tests: importing this module in a
// pure test never starts a process unless the app catalog is actually used.
let spawnProcess = (command, args, extraEnv = null) => nodeSpawn(command, args, {
    env: extraEnv ? { ...process.env, ...extraEnv } : process.env,
    windowsHide: true,
    stdio: ["ignore", "pipe", "pipe"],
});

/** Test seam: replace the process spawner used by the app catalog. */
export function _setAppCatalogSpawnerForTest(fn) {
    const previous = spawnProcess;
    spawnProcess = typeof fn === "function" ? fn : previous;
    createdCatalog = null;
    return previous;
}

let createdCatalog = null;

function appCatalog() {
    if (!createdCatalog) createdCatalog = createDefaultAppCatalog();
    return createdCatalog;
}

// --- open windows & browser tabs (read-only inspection) --------------------

/**
 * Chromium names an inactive tab by its memory use ("Uso de memoria de
 * \<title\>: 282 MB") in the accessibility tree; the page title is still
 * inside. Clean that wrapper off so the agent reads real tab titles.
 *
 * @param {unknown} raw
 * @returns {string}
 */
export function cleanBrowserTabTitle(raw) {
    const text = String(raw ?? "").replace(/\s+/g, " ").trim();
    if (text.length === 0) return "";
    const memory = text.match(/^(?:Uso de memoria de|Memory usage(?: of)?)\s+(.+):\s*[\d.,]+\s*(?:MB|KB)$/i);
    if (memory) return memory[1].trim();
    return text.length > 300 ? text.slice(0, 300) : text;
}

/**
 * One PowerShell pass over UI Automation lists every Chromium-family browser
 * window (Chrome_WidgetWin_1: Brave, Chrome, Edge) with its tab titles. The
 * script is a constant — no model input ever reaches it. Inactive tab titles
 * arrive wrapped in a memory-usage label; cleanBrowserTabTitle unwraps them.
 */
export const BROWSER_TABS_SCRIPT = [
    "Add-Type -AssemblyName UIAutomationClient",
    "Add-Type -AssemblyName UIAutomationTypes",
    "$root = [System.Windows.Automation.AutomationElement]::RootElement",
    "$winCond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::Window)",
    "$wins = $root.FindAll([System.Windows.Automation.TreeScope]::Children, $winCond)",
    "$tabCond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::TabItem)",
    "$out = @()",
    "foreach ($w in $wins) {",
    "  if ($w.Current.ClassName -ne 'Chrome_WidgetWin_1') { continue }",
    "  $tabs = $w.FindAll([System.Windows.Automation.TreeScope]::Descendants, $tabCond)",
    "  if ($tabs.Count -eq 0) { continue }",
    "  $names = @()",
    "  foreach ($t in $tabs) { if ($t.Current.Name) { $names += $t.Current.Name } }",
    "  $out += [pscustomobject]@{ window = $w.Current.Name; tabs = $names }",
    "}",
    "$out | ConvertTo-Json -Compress -Depth 3",
].join("\n");

/** Parses the tab script output (object, array, or empty) into clean rows. */
export function parseBrowserTabsJson(stdout) {
    const text = String(stdout ?? "").trim();
    if (text.length === 0) return [];
    let parsed;
    try {
        parsed = JSON.parse(text);
    } catch {
        return [];
    }
    const rows = Array.isArray(parsed) ? parsed : [parsed];
    const windows = [];
    for (const row of rows.slice(0, 10)) {
        if (!row || typeof row !== "object") continue;
        const title = String(row.window ?? "").replace(/\s+/g, " ").trim().slice(0, 200);
        const tabs = (Array.isArray(row.tabs) ? row.tabs : [])
            .map((name) => cleanBrowserTabTitle(name))
            .filter((name) => name.length > 0)
            .slice(0, 100);
        if (title.length === 0 || tabs.length === 0) continue;
        windows.push({ window: title, tabs });
    }
    return windows;
}

/** Runs the browser-tab listing script. Best effort: [] on any failure. */
export function listBrowserTabsWith(optionalSpawn = null) {
    const spawn = typeof optionalSpawn === "function" ? optionalSpawn : spawnProcess;
    return new Promise((resolve) => {
        let child;
        try {
            child = spawn("powershell.exe", [
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy", "Bypass",
                "-Command", BROWSER_TABS_SCRIPT,
            ]);
        } catch {
            resolve([]);
            return;
        }
        let stdout = "";
        let settled = false;
        const finish = (windows) => {
            if (settled) return;
            settled = true;
            clearTimeout(timer);
            resolve(windows);
        };
        const timer = setTimeout(() => {
            try {
                child.kill?.();
            } catch {
                // Already gone.
            }
            finish([]);
        }, 12_000);
        timer.unref?.();
        child.stdout?.on("data", (chunk) => {
            if (stdout.length < 512 * 1024) stdout += String(chunk);
        });
        child.stderr?.on("data", () => {
            // Best effort; stderr is never surfaced.
        });
        child.on?.("error", () => finish([]));
        child.on?.("close", () => finish(parseBrowserTabsJson(stdout)));
    });
}

/**
 * Picks the best Start-menu entry for a spoken name: exact, then prefix, then
 * substring, all case-insensitive. Ambiguous names pick the shortest match.
 *
 * @param {Array<{ name: string, appId: string }>} apps
 * @param {string} wanted
 */
export function matchApp(apps, wanted) {
    const list = Array.isArray(apps) ? apps : [];
    const needle = String(wanted ?? "").trim().toLowerCase().replace(/\.exe$/, "");
    if (needle.length === 0) return null;
    const score = (app) => {
        const name = String(app.name ?? "").toLowerCase();
        if (name === needle) return 0;
        if (name.startsWith(needle)) return 1;
        if (name.includes(needle)) return 2;
        return -1;
    };
    let best = null;
    let bestScore = -1;
    for (const app of list) {
        const value = score(app);
        if (value < 0) continue;
        if (best === null || value < bestScore ||
            (value === bestScore && String(app.name).length < String(best.name).length)) {
            best = app;
            bestScore = value;
        }
    }
    return best;
}

// --- the service -----------------------------------------------------------

function typedError(code, message, extra = null) {
    const err = new Error(message);
    err.code = code;
    if (extra) Object.assign(err, extra);
    return err;
}

function delay(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * Builds the computer-use service. Every dependency is injectable so tests
 * never touch a real screen, real input, PowerShell or the approval panel.
 *
 * @param {{
 *   helper: {
 *     monitors: () => Promise<Array<object>>,
 *     window: (options?: object) => Promise<object>,
 *     input: (payload: object) => Promise<object>,
 *     screenshot: (options: object) => Promise<object>,
 *   },
 *   workspaceRoot: string,
 *   approvals: { register: Function, resolve: Function },
 *   publish?: (event: string, data: object) => void,
 *   trust?: () => boolean,
 *   keepFile?: string | null,
 *   tools?: { listApps?: Function, launchApp?: Function } | null,
 *   now?: () => number | Date,
 *   wait?: (ms: number) => Promise<void>,
 *   panelSettleMs?: number,
 *   hasPanelViewer?: (() => boolean) | null,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createDeskComputer({
    helper,
    workspaceRoot,
    approvals,
    publish = null,
    trust = () => false,
    keepFile = null,
    tools = null,
    now = () => Date.now(),
    wait = delay,
    panelSettleMs = DEFAULT_PANEL_SETTLE_MS,
    hasPanelViewer = null,
    log = console,
} = {}) {
    if (!helper || typeof helper.input !== "function") {
        throw new Error("computer helper is required");
    }
    if (typeof workspaceRoot !== "string" || workspaceRoot.length === 0) {
        throw new Error("workspaceRoot is required");
    }
    if (!approvals || typeof approvals.register !== "function") {
        throw new Error("approvals registry is required");
    }

    const computerDir = join(workspaceRoot, "computer");
    const limiter = createActionLimiter({ now: () => clockMs() });
    /** @type {Map<string, { active: boolean, screenshots: string[], pendingApprovals: Set<string>, grantPromise: Promise<void> | null, counter: number, settlePending: boolean }>} */
    const sessions = new Map();
    /** @type {Set<string>} */ const halted = new Set();
    let keepCache = null;
    let captureCounter = 0;

    function clockMs() {
        const value = typeof now === "function" ? now() : now;
        const date = value instanceof Date ? value : new Date(value);
        return Number.isFinite(date.getTime()) ? date.getTime() : Date.now();
    }

    function notify(event, data) {
        if (typeof publish !== "function") return;
        try {
            publish(event, data);
        } catch {
            // A broken panel listener never changes the decision.
        }
    }

    function sessionFor(turnId) {
        let session = sessions.get(turnId);
        if (!session) {
            session = {
                active: false,
                denied: null,
                screenshots: [],
                pendingApprovals: new Set(),
                grantPromise: null,
                counter: 0,
                settlePending: false,
            };
            sessions.set(turnId, session);
        }
        return session;
    }

    function activate(turnId, session) {
        session.active = true;
        // The shell hides its panel on this event; the next capture must not
        // race the merge animation.
        session.settlePending = true;
        notify("computer", { active: true, turnId });
    }

    function deactivate(turnId, session) {
        if (!session.active) return;
        session.active = false;
        session.settlePending = false;
        notify("computer", { active: false, turnId });
    }

    function readKeep() {
        if (keepCache !== null) return keepCache;
        if (!keepFile) {
            keepCache = false;
            return keepCache;
        }
        try {
            const saved = JSON.parse(readFileSync(keepFile, "utf8"));
            keepCache = saved?.enabled === true;
        } catch {
            keepCache = false;
        }
        return keepCache;
    }

    function writeKeep(enabled) {
        keepCache = enabled === true;
        if (!keepFile) return keepCache;
        try {
            mkdirSync(dirname(keepFile), { recursive: true });
            writeFileSync(keepFile, JSON.stringify({ enabled: keepCache }));
        } catch {
            // Persistence is best effort; the in-memory choice still applies.
        }
        return keepCache;
    }

    function keepScreenshots() {
        return readKeep();
    }

    function removeScreenshots(paths) {
        for (const path of paths) {
            try {
                unlinkSync(path);
            } catch {
                // Already gone or never written: nothing to clean.
            }
        }
        try {
            rmSync(computerDir, { recursive: false, force: false });
        } catch {
            // The folder is kept when it still holds files the owner kept.
        }
    }

    function status() {
        let activeTurnId = null;
        let active = false;
        for (const [turnId, session] of sessions) {
            if (session.active) {
                active = true;
                activeTurnId = turnId;
            }
        }
        return {
            active,
            turnId: activeTurnId,
            keepScreenshots: keepScreenshots(),
        };
    }

    function setKeep(enabled) {
        return { keepScreenshots: writeKeep(enabled === true) };
    }

    /**
     * Panic stop: the current session (or every session) is halted for the
     * rest of its turn, pending computer approvals are rejected, and a running
     * batch stops before its next step.
     */
    function stop(turnId = null) {
        const ids = typeof turnId === "string" && turnId.length > 0
            ? [turnId]
            : [...sessions.keys()];
        for (const id of ids) {
            halted.add(id);
            const session = sessions.get(id);
            if (!session) continue;
            session.stopRequested = true;
            for (const approvalId of [...session.pendingApprovals]) {
                try {
                    approvals.resolve(approvalId, false);
                } catch {
                    // The card may have timed out first.
                }
            }
            session.pendingApprovals.clear();
            deactivate(id, session);
        }
        log?.info?.("[computer] stop");
        return { stopped: true };
    }

    function throwIfHalted(turnId) {
        if (halted.has(turnId)) {
            throw typedError("STOPPED", "El control de la PC está detenido para este pedido.");
        }
        const session = sessions.get(turnId);
        if (session?.stopRequested) {
            throw typedError("STOPPED", "El control de la PC está detenido para este pedido.");
        }
    }

    async function requestGrant(turnId, session) {
        let pending;
        try {
            pending = approvals.register({
                turnId,
                kind: "computer",
                title: "IDUPI quiere usar tu PC",
                detail: "El agente quiere ver tu pantalla y usar el mouse y el teclado. Vale solo para este pedido.",
            });
        } catch {
            throw typedError("COMPUTER_DENIED", "No se pudo pedir permiso para usar la PC.");
        }
        session.pendingApprovals.add(pending.approval.id);
        notify("approval", pending.approval);
        let decision;
        try {
            decision = await pending.wait;
        } finally {
            session.pendingApprovals.delete(pending.approval.id);
        }
        if (!decision.approved) {
            if (halted.has(turnId) || session.stopRequested) {
                throw typedError("STOPPED", "El control de la PC está detenido para este pedido.");
            }
            const source = decision.source === "timeout"
                ? "timeout"
                : decision.source === "cancelled"
                    ? "cancelled"
                    : "rejected";
            // The owner said no once: later actions in this turn do not keep
            // asking. The decision dies with the turn.
            session.denied = source;
            throw typedError("COMPUTER_DENIED", "El dueño no autorizó usar la PC en este pedido.", {
                decision: source,
            });
        }
        activate(turnId, session);
    }

    async function ensureSession(turnId) {
        throwIfHalted(turnId);
        const session = sessionFor(turnId);
        if (session.denied) {
            throw typedError("COMPUTER_DENIED", "El dueño no autorizó usar la PC en este pedido.", {
                decision: session.denied,
            });
        }
        if (session.active) return session;
        if (session.grantPromise) {
            await session.grantPromise;
            if (session.active) return session;
        }
        if (typeof trust === "function" && trust() === true) {
            activate(turnId, session);
            return session;
        }
        session.grantPromise = requestGrant(turnId, session).finally(() => {
            session.grantPromise = null;
        });
        await session.grantPromise;
        if (!session.active) {
            throw typedError("COMPUTER_DENIED", "El dueño no autorizó usar la PC en este pedido.");
        }
        log?.info?.(`[computer] turn ${turnId} granted`);
        return session;
    }

    async function confirmRisk(turnId, session, action, matched) {
        if (typeof trust === "function" && trust() === true) {
            // Trust mode proceeds without a card, but the kind is still logged.
            log?.info?.(`[computer] risky ${action}`);
            return;
        }
        const label = ACTION_LABELS[action] ?? "Una acción";
        const pending = approvals.register({
            turnId,
            kind: "risk",
            title: "Acción riesgosa",
            detail: `${label} en una ventana que menciona «${matched}» puede enviar, pagar o borrar.`,
        });
        session.pendingApprovals.add(pending.approval.id);
        notify("approval", pending.approval);
        let decision;
        try {
            decision = await pending.wait;
        } finally {
            session.pendingApprovals.delete(pending.approval.id);
        }
        if (!decision.approved) {
            if (halted.has(turnId) || session.stopRequested) {
                throw typedError("STOPPED", "El control de la PC está detenido para este pedido.");
            }
            const source = decision.source === "timeout"
                ? "timeout"
                : decision.source === "cancelled"
                    ? "cancelled"
                    : "rejected";
            throw typedError("RISK_DENIED", "La acción riesgosa no fue aprobada.", { decision: source });
        }
    }

    async function windowInfo(options = {}) {
        // Fail closed: without knowing the foreground window the blocklist
        // cannot be enforced, so no action runs.
        try {
            const info = await helper.window(options);
            return info && typeof info === "object" ? info : {};
        } catch {
            throw typedError("SCREEN_UNAVAILABLE", "No pude consultar la ventana activa de la PC.");
        }
    }

    async function guardBlocklist(point = null) {
        const info = await windowInfo(point ? { x: point.physicalX, y: point.physicalY } : {});
        const candidates = [];
        if (point) candidates.push({ label: "target", win: info.window });
        candidates.push({ label: "foreground", win: info.foreground });
        for (const candidate of candidates) {
            const reason = classifyBlockedWindow(candidate.win);
            if (reason) {
                log?.info?.(`[computer] blocked ${reason}`);
                throw typedError(
                    "BLOCKED_TARGET",
                    `No puedo actuar sobre ${blockedReasonText(reason)}.`,
                    { reason },
                );
            }
        }
        return info;
    }

    async function monitorList() {
        const monitors = await helper.monitors();
        return Array.isArray(monitors) ? monitors : [];
    }

    function screenshotSourceFor(shot) {
        return {
            shotWidth: Number(shot?.width) || 0,
            shotHeight: Number(shot?.height) || 0,
            source: shot?.source && typeof shot.source === "object"
                ? {
                    x: Number(shot.source.x) || 0,
                    y: Number(shot.source.y) || 0,
                    width: Number(shot.source.width) || 0,
                    height: Number(shot.source.height) || 0,
                }
                : { x: 0, y: 0, width: 0, height: 0 },
        };
    }

    function monitorIndexOf(monitor, monitors) {
        if (!monitor) return null;
        const id = monitor.id ?? monitor.index;
        if (Number.isInteger(id) && id >= 0 && id < monitors.length) return id;
        const at = monitors.indexOf(monitor);
        return at >= 0 ? at : null;
    }

    /**
     * One bounded wait per activation, right before the first capture: the desk
     * shell animates its panel away when the session starts, and a screenshot
     * taken inside that ~320 ms would contain the panel instead of the screen
     * the agent is about to work on. Later captures of the same activation find
     * the screen already clear.
     */
    async function settlePanelForCapture(session) {
        if (!session.settlePending) return;
        session.settlePending = false;
        if (!(panelSettleMs > 0)) return;
        // Without an injected viewer probe the shell is assumed present: the
        // delay is bounded, once per session, and the only cost of a false
        // positive is 600 ms on the first capture.
        if (typeof hasPanelViewer === "function" && hasPanelViewer() !== true) return;
        await wait(panelSettleMs);
    }

    /**
     * Captures one PNG. The default is the monitor that holds the foreground
     * window (a 4K desktop no longer collapses to an unreadable 1280x360);
     * `desktop: true` keeps the whole virtual desktop, `window: true` keeps the
     * active window and `monitor: n` picks one screen by index.
     */
    async function takeScreenshot(turnId, session, { window: windowOnly = false, desktop = false, monitor = null } = {}) {
        if (windowOnly && (desktop || monitor !== null)) {
            throw typedError("INVALID_CAPTURE", "Elige una sola forma de captura: --window, --desktop o --monitor.");
        }
        if (desktop && monitor !== null) {
            throw typedError("INVALID_CAPTURE", "Elige una sola forma de captura: --desktop o --monitor.");
        }
        await ensureSession(turnId);
        const gate = limiter.allow(turnId);
        if (!gate.ok) throw typedError(gate.code, gate.error);
        // The foreground window also names the default monitor: the blocklist
        // query is reused instead of asking the helper twice.
        const info = await guardBlocklist();
        // Let the shell finish merging its panel away before the capture.
        await settlePanelForCapture(session);
        const monitors = await monitorList();
        const virtual = virtualBounds(monitors);

        let mode = "desktop";
        let monitorIndex = null;
        if (windowOnly) {
            mode = "window";
        } else if (monitor !== null) {
            if (!Number.isInteger(monitor) || monitor < 0 || monitor >= monitors.length) {
                throw typedError("INVALID_MONITOR", `No hay un monitor ${monitor}.`);
            }
            mode = "monitor";
            monitorIndex = monitor;
        } else if (!desktop) {
            const picked = monitorForWindow(info?.foreground, monitors);
            const index = monitorIndexOf(picked, monitors);
            if (index !== null) {
                mode = "monitor";
                monitorIndex = index;
            } else if (!virtual) {
                throw typedError("SCREEN_UNAVAILABLE", "No pude leer los monitores de la PC.");
            }
        }

        mkdirSync(computerDir, { recursive: true });
        session.counter += 1;
        const suffix = String(turnId).replace(/^dst-/, "").slice(0, 8) || "turn";
        const path = join(computerDir, `captura-${suffix}-${session.counter}.png`);
        // Track before the capture: a failed request may still have written a
        // PNG, and an orphan must not survive the turn.
        session.screenshots.push(path);
        let shot;
        try {
            shot = await helper.screenshot({
                path,
                maxLongSide: MAX_SCREENSHOT_LONG_SIDE,
                mode,
                ...(monitorIndex !== null ? { monitor: monitorIndex } : {}),
            });
        } catch (err) {
            throw typedError("SCREEN_UNAVAILABLE", "No pude tomar la captura de pantalla.", {
                cause: err?.message,
            });
        }
        if (!shot || shot.ok === false || !Number.isFinite(Number(shot.width))) {
            throw typedError("SCREEN_UNAVAILABLE", "No pude tomar la captura de pantalla.");
        }
        const monitorRect = mode === "monitor" && monitors[monitorIndex]
            ? {
                x: monitors[monitorIndex].x,
                y: monitors[monitorIndex].y,
                width: monitors[monitorIndex].width,
                height: monitors[monitorIndex].height,
            }
            : null;
        const source = shot.source ?? (mode === "window" ? null : (monitorRect ?? virtual));
        log?.info?.(
            `[computer] screenshot ${Number(shot.width)}x${Number(shot.height)} mode=${mode}` +
            (monitorIndex !== null ? ` monitor=${monitorIndex}` : ""),
        );
        return {
            ok: true,
            path,
            width: Number(shot.width),
            height: Number(shot.height),
            screen: virtual
                ? { width: virtual.width, height: virtual.height }
                : { width: Number(shot.width), height: Number(shot.height) },
            scale: source && source.width > 0 ? Number(shot.width) / Number(source.width) : 1,
            window: mode === "window",
            mode,
            monitor: monitorIndex,
            source,
        };
    }

    /**
     * Captures the screen (or one region) for an attachment outside any
     * computer turn: no session, no grant, no limiter, no approval card. The
     * blocklist still runs first and fails closed, and the caller owns the
     * returned temporary file (it must delete it after storing the bytes).
     */
    async function captureOnce({ region = null, maxLongSide = MAX_SCREENSHOT_LONG_SIDE, monitor = null } = {}) {
        const info = await guardBlocklist();
        const monitors = await monitorList();
        const virtual = virtualBounds(monitors);
        if (!virtual && !region) {
            throw typedError("SCREEN_UNAVAILABLE", "No pude leer los monitores de la PC.");
        }
        // monitor: "active" picks the foreground window's screen (what a
        // live turn needs to see); an integer picks one monitor by index. The
        // default stays the whole virtual desktop for the crop preview.
        let mode = "desktop";
        let monitorIndex = null;
        if (monitor === "active") {
            const picked = monitorForWindow(info?.foreground, monitors);
            const index = monitorIndexOf(picked, monitors);
            if (index !== null) {
                mode = "monitor";
                monitorIndex = index;
            }
        } else if (Number.isInteger(monitor)) {
            if (monitor < 0 || monitor >= monitors.length) {
                throw typedError("INVALID_MONITOR", `No hay un monitor ${monitor}.`);
            }
            mode = "monitor";
            monitorIndex = monitor;
        }
        mkdirSync(computerDir, { recursive: true });
        captureCounter += 1;
        const path = join(computerDir, `captura-ruta-${process.pid}-${captureCounter}.png`);
        let shot;
        try {
            shot = await helper.screenshot({
                path,
                maxLongSide,
                mode,
                ...(monitorIndex !== null ? { monitor: monitorIndex } : {}),
                ...(region ? { region } : {}),
            });
        } catch (err) {
            try {
                rmSync(path, { force: true });
            } catch {
                // Nothing was written.
            }
            throw typedError("SCREEN_UNAVAILABLE", "No pude tomar la captura de pantalla.", {
                cause: err?.message,
            });
        }
        if (!shot || shot.ok === false || !Number.isFinite(Number(shot.width))) {
            try {
                rmSync(path, { force: true });
            } catch {
                // Nothing was written.
            }
            throw typedError("SCREEN_UNAVAILABLE", "No pude tomar la captura de pantalla.");
        }
        return {
            path,
            width: Number(shot.width),
            height: Number(shot.height),
            source: shot.source ?? virtual,
        };
    }

    async function pointFor(turnId, x, y) {
        const session = sessionFor(turnId);
        if (!session.screenshot) {
            throw typedError(
                "NO_SHOT",
                "Primero toma una captura (screen screenshot) y usa coordenadas de esa imagen.",
            );
        }
        const mapped = mapShotPoint({ x, y }, session.screenshot, await monitorList());
        if (!mapped.ok) throw typedError(mapped.code, mapped.error);
        return mapped;
    }

    // The agent drives a virtual pointer: the physical cursor is saved
    // before a pointer action and handed back right after, so the owner's
    // mouse never jumps away ("me lo quita de las manos"). The shell draws
    // the agent's pointer at the target from the `computer` SSE payload.
    async function captureCursorPos() {
        if (typeof helper.cursor !== "function") return null;
        try {
            const pos = await helper.cursor();
            const x = Number(pos?.x);
            const y = Number(pos?.y);
            return Number.isFinite(x) && Number.isFinite(y) ? { x, y } : null;
        } catch {
            return null;
        }
    }

    async function restoreCursorPos(saved) {
        if (!saved) return;
        try {
            const point = physicalToMonitorPoint(await monitorList(), saved.x, saved.y);
            if (!point) return;
            await helper.input({
                action: "move",
                monitor: point.monitorIndex,
                x: point.nx,
                y: point.ny,
            });
        } catch {
            // Best effort: a failed restore leaves the cursor where the
            // agent left it, never an error for the turn.
        }
    }

    function notifyAgentPointer(turnId, mapped) {
        if (!mapped || !Number.isFinite(mapped.physicalX) || !Number.isFinite(mapped.physicalY)) return;
        notify("computer", {
            active: true,
            turnId,
            x: mapped.physicalX,
            y: mapped.physicalY,
        });
    }

    const POINTER_ACTIONS = new Set(["click", "move", "drag"]);

    async function runInput(payload) {
        try {
            const response = await helper.input(payload);
            if (response && response.ok === false) {
                throw typedError("INPUT_FAILED", String(response.error || "No pude simular la entrada."));
            }
            return response;
        } catch (err) {
            if (err?.code) throw err;
            throw typedError("INPUT_FAILED", "No pude simular la entrada en la PC.");
        }
    }

    async function sendKeyCombo(parsed) {
        for (const modifier of parsed.modifiers) {
            await runInput({ action: "keydown", code: modifier });
        }
        try {
            await runInput({ action: "keyvk", code: parsed.vk });
        } finally {
            for (const modifier of [...parsed.modifiers].reverse()) {
                try {
                    await runInput({ action: "keyup", code: modifier });
                } catch {
                    // Releasing the rest is more important than the first error.
                }
            }
        }
    }

    async function typeText(text) {
        for (let index = 0; index < text.length; index += 1) {
            await runInput({ action: "keychar", code: text.charCodeAt(index) });
        }
    }

    async function openApp(turnId, params, session) {
        const listApps = tools?.listApps ?? (() => appCatalog().list());
        const launchApp = tools?.launchApp ?? ((entry) => appCatalog().launch(entry));
        let apps;
        try {
            apps = await listApps();
        } catch {
            throw typedError("APP_UNAVAILABLE", "No pude leer las apps instaladas.");
        }
        const match = matchApp(apps, params.name);
        if (!match) {
            throw typedError(
                "APP_NOT_FOUND",
                "No encontré esa app en el menú Inicio ni en las apps instaladas.",
            );
        }
        try {
            // The catalog entry carries the launch identity: a Start-menu
            // AppID or the registered App Paths exe. The model's name is
            // never treated as a path.
            await launchApp(match);
        } catch {
            throw typedError("APP_FAILED", "No pude abrir esa app.");
        }
        log?.info?.(`[computer] open-app ${match.kind === "app-path" ? "app-path" : "start"}`);
        return { ok: true, action: "open-app", app: match.name };
    }

    async function runOne(turnId, params, session) {
        switch (params.action) {
            case "move": {
                const mapped = await pointFor(turnId, params.x, params.y);
                notifyAgentPointer(turnId, mapped);
                await guardBlocklist(mapped);
                await runInput({
                    action: "move",
                    monitor: mapped.monitorIndex,
                    x: mapped.nx,
                    y: mapped.ny,
                });
                return { ok: true, action: "move" };
            }
            case "click": {
                const mapped = await pointFor(turnId, params.x, params.y);
                notifyAgentPointer(turnId, mapped);
                const windows = await guardBlocklist(mapped);
                const matched = classifyRiskWindow(windows.window) ?? classifyRiskWindow(windows.foreground);
                if (matched) await confirmRisk(turnId, session, "click", matched);
                const times = params.double ? 2 : 1;
                for (let index = 0; index < times; index += 1) {
                    await runInput({
                        action: "click",
                        button: params.button,
                        monitor: mapped.monitorIndex,
                        x: mapped.nx,
                        y: mapped.ny,
                    });
                    if (index + 1 < times) await wait(60);
                }
                log?.info?.(`[computer] click${params.double ? " double" : ""}`);
                return { ok: true, action: "click", double: params.double };
            }
            case "drag": {
                const from = await pointFor(turnId, params.x1, params.y1);
                const to = await pointFor(turnId, params.x2, params.y2);
                notifyAgentPointer(turnId, from);
                const windows = await guardBlocklist(from);
                const matched = classifyRiskWindow(windows.window) ?? classifyRiskWindow(windows.foreground);
                if (matched) await confirmRisk(turnId, session, "drag", matched);
                await runInput({
                    action: "down",
                    button: "left",
                    monitor: from.monitorIndex,
                    x: from.nx,
                    y: from.ny,
                });
                try {
                    await wait(40);
                    await runInput({
                        action: "move",
                        monitor: to.monitorIndex,
                        x: to.nx,
                        y: to.ny,
                    });
                    await wait(40);
                } finally {
                    // A drag that cannot be released would wedge the physical
                    // mouse; the release always travels, even after a failure.
                    await runInput({ action: "up", button: "left" }).catch(() => {});
                }
                notifyAgentPointer(turnId, to);
                log?.info?.("[computer] drag");
                return { ok: true, action: "drag" };
            }
            case "type": {
                await guardBlocklist();
                await typeText(params.text);
                log?.info?.(`[computer] type chars=${params.text.length}`);
                return { ok: true, action: "type", chars: params.text.length };
            }
            case "key": {
                const windows = await guardBlocklist();
                if (params.isEnter) {
                    const matched = classifyRiskWindow(windows.window) ?? classifyRiskWindow(windows.foreground);
                    if (matched) await confirmRisk(turnId, session, "key", matched);
                }
                await sendKeyCombo(params);
                log?.info?.("[computer] key");
                return { ok: true, action: "key" };
            }
            case "scroll": {
                await guardBlocklist();
                if (params.dy !== 0) {
                    await runInput({ action: "scroll", axis: "v", delta: -params.dy * 120 });
                }
                if (params.dx !== 0) {
                    await runInput({ action: "scroll", axis: "h", delta: params.dx * 120 });
                }
                log?.info?.("[computer] scroll");
                return { ok: true, action: "scroll" };
            }
            case "open-app":
                return openApp(turnId, params, session);
            default:
                throw typedError("UNKNOWN_ACTION", "Acción desconocida.");
        }
    }

    /**
     * Runs one computer action. `body` is the raw route body plus `action`.
     */
    async function act(turnId, action, body = {}) {
        const checked = validateComputerStep({ ...body, action });
        if (!checked.ok) throw typedError(checked.code, checked.error);
        const session = await ensureSession(turnId);
        throwIfHalted(turnId);
        const gate = limiter.allow(turnId);
        if (!gate.ok) throw typedError(gate.code, gate.error);
        if (!POINTER_ACTIONS.has(checked.params.action)) {
            return runOne(turnId, checked.params, session);
        }
        const saved = await captureCursorPos();
        try {
            return await runOne(turnId, checked.params, session);
        } finally {
            await restoreCursorPos(saved);
        }
    }

    async function batch(turnId, steps) {
        const checked = validateBatchSteps(steps);
        if (!checked.ok) throw typedError(checked.code, checked.error);
        const session = await ensureSession(turnId);
        const movesPointer = checked.steps.some((step) => POINTER_ACTIONS.has(step.action));
        const saved = movesPointer ? await captureCursorPos() : null;
        let performed = 0;
        try {
            for (const step of checked.steps) {
                throwIfHalted(turnId);
                const gate = limiter.allow(turnId);
                if (!gate.ok) throw typedError(gate.code, gate.error);
                await runOne(turnId, step, session);
                performed += 1;
            }
        } finally {
            if (movesPointer) await restoreCursorPos(saved);
        }
        log?.info?.(`[computer] batch steps=${performed}`);
        return { ok: true, performed };
    }

    /** Screenshot + the mapping data the next coordinate action needs. */
    async function screenshotAndRemember(turnId, options = {}) {
        const result = await takeScreenshot(turnId, sessionFor(turnId), options);
        const session = sessionFor(turnId);
        // Source rect: Go reports exactly what it cut. A window shot without
        // a source cannot be mapped, so it stays null and the next pointer
        // action is refused instead of clicking somewhere random.
        const source = result.source && result.source.width > 0 ? result.source : null;
        session.screenshot = source
            ? { shotWidth: result.width, shotHeight: result.height, source }
            : null;
        return { ...result, source: source ?? undefined };
    }

    /**
     * Read-only inspection: every visible top-level window (title, process,
     * rect, active flag). Blocked windows (password managers, banking, UAC)
     * are dropped by kind count only, so their titles never reach the agent.
     */
    async function listWindows(turnId) {
        await ensureSession(turnId);
        throwIfHalted(turnId);
        const gate = limiter.allow(turnId);
        if (!gate.ok) throw typedError(gate.code, gate.error);
        if (typeof helper.windows !== "function") {
            throw typedError("SCREEN_UNAVAILABLE", "No pude listar las ventanas de la PC.");
        }
        let result;
        try {
            result = await helper.windows();
        } catch {
            throw typedError("SCREEN_UNAVAILABLE", "No pude listar las ventanas de la PC.");
        }
        const rows = Array.isArray(result?.windows) ? result.windows : [];
        const windows = [];
        let blockedOmitted = 0;
        for (const row of rows) {
            if (!row || typeof row !== "object") continue;
            const title = String(row.title ?? "").replace(/\s+/g, " ").trim().slice(0, 200);
            const processName = String(row.process ?? "").trim();
            if (title.length === 0) continue;
            if (processName.toLowerCase().includes("idupi-desk")) continue;
            if (classifyBlockedWindow(row)) {
                blockedOmitted += 1;
                continue;
            }
            windows.push({
                title,
                process: processName.slice(0, 80),
                x: Number(row.x) || 0,
                y: Number(row.y) || 0,
                width: Number(row.width) || 0,
                height: Number(row.height) || 0,
                foreground: row.foreground === true,
            });
            if (windows.length >= 100) break;
        }
        log?.info?.(`[computer] windows listed=${windows.length} blockedOmitted=${blockedOmitted}`);
        return { ok: true, action: "windows", windows, blockedOmitted };
    }

    /** Read-only inspection: browser tabs per browser window (UI Automation). */
    async function listTabs(turnId) {
        await ensureSession(turnId);
        throwIfHalted(turnId);
        const gate = limiter.allow(turnId);
        if (!gate.ok) throw typedError(gate.code, gate.error);
        const windows = await listBrowserTabsWith();
        log?.info?.(`[computer] tabs windows=${windows.length}`);
        return { ok: true, action: "tabs", windows };
    }

    /** Turn end: revoke the grant, drop the halted state and clean shots. */
    function endTurn(turnId) {
        const session = sessions.get(turnId);
        let wasActive = false;
        if (session) {
            wasActive = session.active;
            for (const approvalId of [...session.pendingApprovals]) {
                try {
                    approvals.resolve(approvalId, false);
                } catch {
                    // Already settled.
                }
            }
            session.pendingApprovals.clear();
            sessions.delete(turnId);
            if (!keepScreenshots()) removeScreenshots(session.screenshots);
        }
        halted.delete(turnId);
        limiter.reset(turnId);
        if (wasActive) notify("computer", { active: false, turnId });
    }

    /** Server shutdown: nothing keeps running and nothing stays granted. */
    function stopAll() {
        for (const turnId of [...sessions.keys()]) {
            try {
                stop(turnId);
            } catch {
                // Best effort.
            }
            endTurn(turnId);
        }
        sessions.clear();
        halted.clear();
    }

    return {
        status,
        setKeep,
        stop,
        endTurn,
        stopAll,
        screenshot: screenshotAndRemember,
        captureOnce,
        listWindows,
        listTabs,
        act,
        batch,
    };
}
