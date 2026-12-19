// IDUPI Desk routes (G4a): turns, streaming, approvals, attachments, actions.
//
// Mounted after requireAuth in index.mjs, like every other API module: the
// browser page may load before the token, but every JSON/SSE byte here needs a
// valid bearer token.
//
// Flow:
//   POST /api/v1/desk/turns      one owner request; one desk agent child at a
//                                time, newest request supersedes the previous.
//   GET  /api/v1/desk/stream     SSE: turn state, live text deltas, approvals
//                                and new high-importance phone notifications.
//   POST /api/v1/desk/approvals  the owner's Aprobar/Rechazar decision.
//   POST /api/v1/desk/attachments raw body + filename; stored in the workspace.
//   POST /api/v1/desk/actions/*  what bin/idupi-desk.mjs calls.
//
// Privacy: prompts, answers, commands, attachment names and notification text
// travel to the owner's own panel and are never written to the server log. Log
// lines carry only the opaque turn id and a fixed outcome word.

import { mkdirSync, readFileSync, statSync, unlinkSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";

import {
    MAX_TURN_TEXT_CHARS,
    DEFAULT_TURN_LIST_LIMIT,
    MAX_TURN_LIST_LIMIT,
} from "./phone-agent-turns.mjs";
import {
    DESK_TURN_HEADER,
} from "./desk-agent.mjs";
import {
    DESK_APPROVAL_ID_PATTERN,
    MAX_DESK_APPROVAL_DETAIL_CHARS,
    containsHiddenCharacters,
    createDeskApprovalRegistry,
} from "./desk-approvals.mjs";
import {
    DESK_ATTACHMENT_ID_PATTERN,
    MAX_DESK_ATTACHMENTS_PER_TURN,
    MAX_DESK_ATTACHMENT_BYTES,
} from "./desk-workspace.mjs";
import {
    MAX_DESK_COMMAND_CHARS,
    MAX_DESK_COPY_CHARS,
    createClipboardCopier,
    createDefaultAppOpener,
    createDeskCommandRunner,
    resolveOpenTarget,
} from "./desk-actions.mjs";
import {
    COMPUTER_ACTIONS,
    createDeskComputer,
    validateCaptureRegion,
} from "./desk-computer.mjs";
import { decorateTerminals } from "./pty-view.mjs";

export const DESK_PREFIX = "/api/v1/desk";
export const DESK_TURN_ID_PATTERN = /^dst-[0-9a-f]{12}$/;
export const DESK_TRUST_DURATION_MS = 2 * 60 * 60 * 1000;
export const MAX_DESK_NOTIFICATION_TEXT_CHARS = 160;

const PREFIX = DESK_PREFIX;
const DEFAULT_MAX_JSON_BYTES = 64 * 1024;
const DEFAULT_NOTIFICATION_POLL_MS = 3000;
const MAX_NOTIFICATION_POLL_MS = 60_000;
const MAX_ERROR_CHARS = 300;
const MAX_TURN_WAIT_SECONDS = 30;
const SSE_KEEPALIVE_MS = 15_000;
// Round 2: the desk stream re-publishes terminal items at most once per second
// when their ids/states change (create, exit, working<->idle).
const DEFAULT_TERMINALS_POLL_MS = 1_000;

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

function methodNotAllowed(res, allow) {
    res.writeHead(405, { "Content-Type": "application/json", "Allow": allow });
    res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
}

function queryValue(req, key) {
    try {
        return new URL(req.url || "", "http://localhost").searchParams.get(key);
    } catch {
        return null;
    }
}

function readJsonBody(req, maxBytes) {
    return new Promise((resolve, reject) => {
        const chunks = [];
        let size = 0;
        let settled = false;
        req.on("data", (chunk) => {
            if (settled) return;
            const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
            size += buf.length;
            if (size > maxBytes) {
                settled = true;
                reject(typedError("TOO_LARGE", `body exceeds ${maxBytes} bytes`));
                return;
            }
            chunks.push(buf);
        });
        req.on("end", () => {
            if (settled) return;
            settled = true;
            try {
                resolve(JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}"));
            } catch {
                reject(typedError("BAD_REQUEST", "invalid JSON body"));
            }
        });
        req.on("error", (err) => {
            if (settled) return;
            settled = true;
            reject(err);
        });
    });
}

/** Raw bytes for one attachment; the cap is enforced while reading. */
function readRawBody(req, maxBytes) {
    return new Promise((resolve, reject) => {
        const chunks = [];
        let size = 0;
        let settled = false;
        req.on("data", (chunk) => {
            if (settled) return;
            const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
            size += buf.length;
            if (size > maxBytes) {
                settled = true;
                reject(typedError("TOO_LARGE", `body exceeds ${maxBytes} bytes`));
                return;
            }
            chunks.push(buf);
        });
        req.on("end", () => {
            if (settled) return;
            settled = true;
            resolve(Buffer.concat(chunks));
        });
        req.on("error", (err) => {
            if (settled) return;
            settled = true;
            reject(err);
        });
    });
}

function shortError(err) {
    const text = String(err?.message || err || "agent failed").replace(/\s+/g, " ").trim();
    return (text || "agent failed").slice(0, MAX_ERROR_CHARS);
}

function parseLimit(raw) {
    if (raw === null || raw === "") return DEFAULT_TURN_LIST_LIMIT;
    if (!/^\d+$/.test(raw)) return null;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 1 || value > MAX_TURN_LIST_LIMIT) return null;
    return value;
}

function parseWait(raw) {
    if (raw === null || raw === "") return 0;
    if (!/^\d+$/.test(raw)) return null;
    const value = Number(raw);
    if (!Number.isInteger(value) || value < 0 || value > MAX_TURN_WAIT_SECONDS) return null;
    return value;
}

/**
 * A phone notification belongs in the desk feed only while it is open and the
 * inbox classified it as important.
 */
export function isDeskNotificationItem(item) {
    return Boolean(item) && typeof item === "object" &&
        item.state === "open" &&
        item.importance === "high" &&
        typeof item.text === "string" &&
        item.text.trim().length > 0;
}

/**
 * Small, UI-shaped notification payload. These fields are the owner's own
 * notification content: they go to the panel and never to a log.
 *
 * @param {object} item inbox store item
 * @returns {object | null}
 */
export function deskNotificationFromItem(item) {
    if (!isDeskNotificationItem(item)) return null;
    return {
        id: String(item.id ?? ""),
        app: String(item.app ?? ""),
        appLabel: String(item.appLabel ?? item.app ?? ""),
        sender: String(item.sender ?? ""),
        conversation: String(item.conversation ?? ""),
        text: String(item.text).replace(/\s+/g, " ").trim().slice(0, MAX_DESK_NOTIFICATION_TEXT_CHARS),
        receivedAt: item.receivedAt ?? item.postedAt ?? null,
    };
}

/** One Server-Sent Event frame. */
export function formatSseEvent(event, data) {
    const name = String(event ?? "message").replace(/[^\w-]/g, "");
    const payload = typeof data === "string" ? data : JSON.stringify(data ?? null);
    return `event: ${name}\ndata: ${payload.replace(/\r?\n/g, "\ndata: ")}\n\n`;
}

function findProjectRecord(projects, projectId) {
    const list = Array.isArray(projects) ? projects : [];
    const wanted = String(projectId ?? "").trim();
    if (wanted.length === 0) return null;
    return list.find((project) => project && project.id === wanted) ?? null;
}

/**
 * @param {{
 *   store: ReturnType<import("./phone-agent-turns.mjs").createPhoneAgentTurnStore>,
 *   runner?: { runDeskTurn: Function, supportsDeskTurn?: Function } | null,
 *   getConfig?: () => object,
 *   settings?: { snapshot: Function, subscribe?: Function } | null,
 *   turnGrants?: ReturnType<import("./phone-turn-grants.mjs").createPhoneTurnGrants> | null,
 *   projects?: () => Array<object>,
 *   attachments?: ReturnType<import("./desk-workspace.mjs").createDeskAttachmentStore> | null,
 *   inbox?: { list?: Function, get?: Function } | null,
 *   phoneCommands?: { create: Function } | null,
 *   updates?: { get: Function, subscribe?: Function } | null,
 *   workspaceRoot: string,
 *   openProjectTerminal?: Function | null,
 *   registerProject?: Function | null,
 *   openExternal?: Function | null,
 *   copyText?: Function | null,
 *   runCommand?: Function | null,
 *   computer?: { helper: object, keepFile?: string | null, tools?: object | null } | null,
 *   terminals?: { list: () => Array<object>, context?: object } | (() => Array<object>) | null,
 *   now?: () => Date | number | string,
 *   maxJsonBytes?: number,
 *   notificationPollMs?: number,
 *   terminalsPollMs?: number,
 *   approvalTimeoutMs?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createDeskRoutes({
    store,
    runner = null,
    getConfig = () => ({}),
    settings = null,
    turnGrants = null,
    projects = () => [],
    attachments = null,
    inbox = null,
    phoneCommands = null,
    updates = null,
    workspaceRoot,
    // Random per process start. The desk shell compares it across stream
    // reconnects and reloads a page that kept the previous server's JS.
    bootId = "",
    openProjectTerminal = null,
    registerProject = null,
    openExternal = null,
    copyText = null,
    runCommand = null,
    computer = null,
    terminals = null,
    now = () => new Date(),
    // Optional JSON file that keeps "always" trust mode across restarts.
    trustFile = null,
    maxJsonBytes = DEFAULT_MAX_JSON_BYTES,
    notificationPollMs = DEFAULT_NOTIFICATION_POLL_MS,
    terminalsPollMs = DEFAULT_TERMINALS_POLL_MS,
    approvalTimeoutMs,
    log = console,
} = {}) {
    if (typeof workspaceRoot !== "string" || workspaceRoot.length === 0) {
        throw new Error("workspaceRoot is required");
    }

    const pollMs = Number.isFinite(notificationPollMs) && notificationPollMs > 0
        ? Math.min(Math.floor(notificationPollMs), MAX_NOTIFICATION_POLL_MS)
        : DEFAULT_NOTIFICATION_POLL_MS;

    const opener = typeof openExternal === "function"
        ? openExternal
        : createDefaultAppOpener();
    const copier = typeof copyText === "function"
        ? copyText
        : createClipboardCopier();
    const commandRunner = typeof runCommand === "function"
        ? runCommand
        : createDeskCommandRunner();

    let queueTail = Promise.resolve();
    const controllers = new Map();
    /** @type {Map<string, { cwd: string, project: object | null, attachments: Array<object>, relayedFrom?: string | null }>} */
    const turnContexts = new Map();

    // --- live panel ---------------------------------------------------------

    /** @type {Set<import("node:http").ServerResponse>} */
    const streamClients = new Set();

    // --- terminals (round 2) ------------------------------------------------
    const terminalPollMs = Number.isFinite(terminalsPollMs) && terminalsPollMs > 0
        ? Math.min(Math.floor(terminalsPollMs), 60_000)
        : DEFAULT_TERMINALS_POLL_MS;
    let terminalTimer = null;
    let terminalSignature = null;
    let terminalPolling = false;

    async function currentTerminalItems() {
        if (!terminals) return [];
        const provider = typeof terminals === "function" ? terminals : terminals?.list;
        let raw = [];
        try {
            raw = typeof provider === "function" ? provider() : [];
        } catch {
            raw = [];
        }
        const items = Array.isArray(raw) ? raw.map((item) => ({ ...item })) : [];
        const context = terminals && typeof terminals === "object" ? terminals.context : null;
        return decorateTerminals(items, context, clockMs());
    }

    function terminalSignatureOf(items) {
        return items
            .map((item) => `${item.id}:${item.state}:${item.alive}:${item.exitCode}`)
            .join("|");
    }

    async function startTerminalPolling() {
        if (terminalTimer || !terminals) return;
        const baseline = terminalSignatureOf(await currentTerminalItems());
        if (streamClients.size === 0) return;
        terminalSignature = baseline;
        terminalTimer = setInterval(() => {
            void pollTerminals();
        }, terminalPollMs);
        terminalTimer.unref?.();
    }

    function stopTerminalPolling() {
        if (terminalTimer) {
            clearInterval(terminalTimer);
            terminalTimer = null;
        }
        terminalSignature = null;
        terminalPolling = false;
    }

    async function pollTerminals() {
        if (terminalPolling) return;
        if (streamClients.size === 0) {
            stopTerminalPolling();
            return;
        }
        terminalPolling = true;
        try {
            const items = await currentTerminalItems();
            const signature = terminalSignatureOf(items);
            if (terminalSignature !== null && signature !== terminalSignature) {
                terminalSignature = signature;
                publish("terminals", { terminals: items });
            } else if (terminalSignature === null) {
                terminalSignature = signature;
            }
        } finally {
            terminalPolling = false;
        }
    }

    function clockMs() {
        const value = typeof now === "function" ? now() : now;
        const date = value instanceof Date ? value : new Date(value);
        return Number.isFinite(date.getTime()) ? date.getTime() : Date.now();
    }

    function clockIso(ms = clockMs()) {
        return new Date(ms).toISOString();
    }

    function publish(event, data) {
        if (streamClients.size === 0) return;
        const frame = formatSseEvent(event, data);
        for (const res of [...streamClients]) {
            if (res.writableEnded || res.destroyed) {
                streamClients.delete(res);
                continue;
            }
            try {
                res.write(frame);
            } catch {
                streamClients.delete(res);
            }
        }
    }

    // Shared app settings: the panel shows them in the snapshot and applies a
    // `settings` frame whenever any client accepts a PUT.
    function settingsSnapshot() {
        if (!settings || typeof settings.snapshot !== "function") return null;
        try {
            return settings.snapshot();
        } catch {
            return null;
        }
    }

    const unsubscribeSettings = settings && typeof settings.subscribe === "function"
        ? settings.subscribe((body) => publish("settings", body))
        : () => {};

    // Updates badge (S6/S9): the panel shows how many tracked items have a new
    // version or are broken, and the tab stays hidden at zero. Every real feed
    // change (manual refresh, apply job, auto-update) publishes the new count;
    // the optional dependency keeps desk-only servers working unchanged.
    function updatesFeed() {
        if (!updates || typeof updates.get !== "function") return null;
        try {
            return updates.get();
        } catch {
            return null;
        }
    }

    function updatesBadgeCount(feed = updatesFeed()) {
        const items = Array.isArray(feed?.items) ? feed.items : [];
        let count = 0;
        for (const item of items) {
            if (!item || typeof item !== "object") continue;
            if (item.updateAvailable === true || item.status === "broken") count += 1;
        }
        return count;
    }

    const unsubscribeUpdates = updates && typeof updates.subscribe === "function"
        ? updates.subscribe((feed) => publish("updates", { count: updatesBadgeCount(feed) }))
        : () => {};

    // --- approvals ----------------------------------------------------------

    const approvals = createDeskApprovalRegistry({
        ...(Number.isFinite(approvalTimeoutMs) && approvalTimeoutMs > 0
            ? { deadlineMs: approvalTimeoutMs }
            : {}),
        now,
        onSettled: (approval, decision) => {
            publish("approval_resolved", {
                id: approval.id,
                decision: decision.approved ? "approved" : "rejected",
                source: decision.source,
            });
        },
    });

    // --- trust mode ---------------------------------------------------------

    /** @type {{ enabledAt: string | null, expiresAt: string | null, forever: boolean }} */
    let trust = loadTrust();

    function loadTrust() {
        const off = { enabledAt: null, expiresAt: null, forever: false };
        if (!trustFile) return off;
        try {
            const saved = JSON.parse(readFileSync(trustFile, "utf8"));
            if (saved && saved.forever === true && typeof saved.enabledAt === "string") {
                return { enabledAt: saved.enabledAt, expiresAt: null, forever: true };
            }
        } catch {
            // Missing or unreadable: trust mode starts off.
        }
        return off;
    }

    function saveTrust() {
        if (!trustFile) return;
        try {
            mkdirSync(dirname(trustFile), { recursive: true });
            writeFileSync(trustFile, JSON.stringify({ forever: trust.forever, enabledAt: trust.enabledAt }));
        } catch {
            // Persistence is best effort; the in-memory state still applies.
        }
    }

    function trustState() {
        if (!trust.forever && trust.expiresAt && Date.parse(trust.expiresAt) <= clockMs()) {
            trust = { enabledAt: null, expiresAt: null, forever: false };
        }
        if (trust.forever) {
            return { enabled: true, enabledAt: trust.enabledAt, expiresAt: null, forever: true };
        }
        return trust.expiresAt
            ? { enabled: true, enabledAt: trust.enabledAt, expiresAt: trust.expiresAt, forever: false }
            : { enabled: false, enabledAt: null, expiresAt: null, forever: false };
    }

    function setTrust(enabled, forever = false) {
        if (enabled) {
            const start = clockMs();
            trust = forever
                ? { enabledAt: clockIso(start), expiresAt: null, forever: true }
                : {
                    enabledAt: clockIso(start),
                    expiresAt: clockIso(start + DESK_TRUST_DURATION_MS),
                    forever: false,
                };
        } else {
            trust = { enabledAt: null, expiresAt: null, forever: false };
        }
        saveTrust();
        const state = trustState();
        publish("trust", { trust: state });
        return state;
    }

    // --- computer use (G5a) -------------------------------------------------

    // The service owns the safety rules; the routes only parse and answer.
    // It needs this module's approval registry, live panel publisher and the
    // same trust state `run` uses, so it is built here instead of in index.mjs.
    const computerService = computer && typeof computer === "object" && computer.helper
        ? createDeskComputer({
            helper: computer.helper,
            workspaceRoot,
            approvals,
            publish,
            trust: () => trustState().enabled,
            keepFile: computer.keepFile ?? null,
            tools: computer.tools ?? null,
            log,
        })
        : null;

    function computerErrorStatus(code) {
        switch (code) {
            case "COMPUTER_DENIED":
            case "RISK_DENIED":
            case "BLOCKED_TARGET":
                return 403;
            case "STOPPED":
            case "NO_ACTIVE_TURN":
                return 409;
            case "RATE_LIMIT":
                return 429;
            case "APP_NOT_FOUND":
                return 404;
            case "SCREEN_UNAVAILABLE":
            case "INPUT_FAILED":
            case "APP_UNAVAILABLE":
            case "APP_FAILED":
                return 503;
            default:
                return 400;
        }
    }

    function sendComputerError(res, err) {
        const status = computerErrorStatus(err?.code);
        sendJson(res, status, {
            error: (err && err.message) || "computer action failed",
            code: err?.code || "COMPUTER_FAILED",
            ...(typeof err?.decision === "string" ? { decision: err.decision } : {}),
            ...(typeof err?.reason === "string" ? { reason: err.reason } : {}),
        });
    }

    // --- notifications ------------------------------------------------------

    /** @type {Map<string, object>} */
    let knownNotifications = new Map();
    let notificationTimer = null;

    function currentDeskNotifications() {
        if (!inbox || typeof inbox.list !== "function") return [];
        try {
            const items = inbox.list({ limit: 50 });
            return (Array.isArray(items) ? items : [])
                .map(deskNotificationFromItem)
                .filter(Boolean);
        } catch {
            return [];
        }
    }

    function pollNotifications() {
        const next = new Map(currentDeskNotifications().map((item) => [item.id, item]));
        for (const [id, notification] of next) {
            if (!knownNotifications.has(id)) publish("notification", notification);
        }
        for (const id of knownNotifications.keys()) {
            if (!next.has(id)) publish("notification_removed", { id });
        }
        knownNotifications = next;
    }

    function startNotificationPolling() {
        if (notificationTimer || !inbox || typeof inbox.list !== "function") return;
        notificationTimer = setInterval(pollNotifications, pollMs);
        notificationTimer.unref?.();
    }

    function stopNotificationPolling() {
        if (notificationTimer) {
            clearInterval(notificationTimer);
            notificationTimer = null;
        }
        knownNotifications = new Map();
    }

    // --- projects -----------------------------------------------------------

    function publicProjects() {
        try {
            const list = typeof projects === "function" ? projects() : projects;
            if (!Array.isArray(list)) return [];
            return list
                .filter((project) => project && typeof project === "object" && typeof project.id === "string")
                .map((project) => ({
                    id: project.id,
                    name: typeof project.name === "string" ? project.name : project.id,
                    path: typeof project.path === "string" ? project.path : "",
                    isActive: project.isActive === true,
                }));
        } catch {
            return [];
        }
    }

    function ensureWorkspace() {
        try {
            mkdirSync(workspaceRoot, { recursive: true });
        } catch {
            throw typedError("WORKSPACE_UNAVAILABLE", "desk workspace is not available");
        }
        return workspaceRoot;
    }

    // --- runner config ------------------------------------------------------

    function runnerConfig() {
        try {
            const config = getConfig();
            return config && typeof config === "object" ? config : {};
        } catch {
            return {};
        }
    }

    function runnerSupports(config) {
        if (!runner || typeof runner.runDeskTurn !== "function") return false;
        if (typeof runner.supportsDeskTurn === "function") {
            try {
                return runner.supportsDeskTurn(config?.agent) === true;
            } catch {
                return false;
            }
        }
        return true;
    }

    // --- turns --------------------------------------------------------------

    function turnPollMarker(turn) {
        return `${turn?.updatedAt ?? ""}|${turn?.status ?? ""}|${Array.isArray(turn?.steps) ? turn.steps.length : 0}`;
    }

    /**
     * Answers the current turn, or holds the response until the turn changes
     * or `waitSeconds` elapses. The panel uses the SSE stream; this is the
     * reconnect/read fallback.
     */
    function waitForTurn(req, res, id, waitSeconds) {
        const first = store.get(id);
        if (!first) {
            sendError(res, 404, "turn not found", "NOT_FOUND");
            return;
        }
        if (waitSeconds === 0 || ["done", "failed", "cancelled"].includes(first.status)) {
            sendJson(res, 200, { turn: first });
            return;
        }

        const marker = turnPollMarker(first);
        let settled = false;
        let timer = null;
        let unsubscribe = () => {};

        const finish = () => {
            if (settled) return;
            settled = true;
            if (timer) {
                clearTimeout(timer);
                timer = null;
            }
            unsubscribe();
            const next = store.get(id);
            if (!next) sendError(res, 404, "turn not found", "NOT_FOUND");
            else sendJson(res, 200, { turn: next });
        };

        const check = () => {
            if (settled) return;
            const next = store.get(id);
            if (!next || turnPollMarker(next) !== marker) finish();
        };

        const onClose = () => {
            if (settled) return;
            settled = true;
            if (timer) {
                clearTimeout(timer);
                timer = null;
            }
            unsubscribe();
        };

        timer = setTimeout(finish, waitSeconds * 1000);
        unsubscribe = store.subscribe(check);
        req.on("close", onClose);
        res.on("close", onClose);
    }

    function enqueueTurn(id) {
        queueTail = queueTail
            .then(() => runTurnJob(id), () => runTurnJob(id))
            .catch(() => {});
    }

    // Drops one turn context and deletes any ephemeral capture it owns (the
    // automatic Live screenshot), so per-turn screen frames never pile up.
    function dropTurnContext(id) {
        const context = turnContexts.get(id);
        if (context && Array.isArray(context.cleanupPaths)) {
            for (const path of context.cleanupPaths) {
                try {
                    unlinkSync(path);
                } catch {
                    // Already gone or never written.
                }
            }
        }
        turnContexts.delete(id);
    }

    async function runTurnJob(id) {
        const context = turnContexts.get(id) ?? null;
        try {
            const queued = store.get(id);
            // Cancelled while waiting behind another turn: never spawn.
            if (!queued || queued.status !== "queued" || !context) {
                turnGrants?.revoke(id);
                dropTurnContext(id);
                return;
            }

            const controller = new AbortController();
            controllers.set(id, controller);
            try {
                store.update(id, { status: "running" });
                publish("turn", { turn: store.get(id) });
                store.addStep(id, { kind: "started", summary: "Pedido iniciado" });

                const grant = turnGrants?.secretFor(id) ?? null;
                const answer = await runner.runDeskTurn(runnerConfig(), {
                    text: queued.text,
                    cwd: context.cwd,
                    project: context.project,
                    attachments: context.attachments,
                    projects: publicProjects(),
                    turnId: id,
                    grant,
                    recentTurns: store.list({ limit: 100 }),
                    currentTurnId: id,
                    relayedFrom: context.relayedFrom ?? null,
                    live: context.live === true,
                    conversationId: context.conversationId ?? "desk",
                    signal: controller.signal,
                    onDelta: (delta) => {
                        publish("turn_delta", { turnId: id, text: delta });
                    },
                    onActivity: () => {
                        try {
                            store.touchActivity(id);
                        } catch {
                            // A failed liveness write must not abort the turn.
                        }
                    },
                    onStep: (step) => {
                        try {
                            store.addStep(id, step);
                        } catch {
                            // A failed step write must not abort the turn.
                        }
                    },
                });

                turnGrants?.revoke(id);
                const current = store.get(id);
                if (!current || current.status === "cancelled") return;
                store.update(id, { status: "done", answer: String(answer ?? ""), error: null });
                store.addStep(id, { kind: "answer", summary: "Respuesta lista" });
                publish("turn_finished", { turn: store.get(id) });
                log?.info?.(`[desk] turn ${id} done`);
            } catch (err) {
                turnGrants?.revoke(id);
                const current = store.get(id);
                if (!current || current.status === "cancelled" || controller.signal.aborted) return;
                try {
                    store.update(id, { status: "failed", answer: "", error: shortError(err) });
                } catch {
                    // The file could not be written; a restart marks it failed.
                }
                publish("turn_finished", { turn: store.get(id) });
                log?.info?.(`[desk] turn ${id} failed`);
            } finally {
                approvals.cancelForTurn(id);
                turnGrants?.revoke(id);
                computerService?.endTurn(id);
                controllers.delete(id);
                dropTurnContext(id);
            }
        } catch {
            turnGrants?.revoke(id);
            approvals.cancelForTurn(id);
            computerService?.endTurn(id);
            controllers.delete(id);
            dropTurnContext(id);
        }
    }

    function beginTurn({
        text,
        attachmentIds = [],
        projectId = null,
        relayedFrom = null,
        dictated = false,
        live = false,
        conversationId = null,
        extraAttachments = [],
        cleanupPaths = [],
    } = {}) {
        // Chat sessions: a named conversation scopes the panel feed and the
        // agent's history. Absent means the legacy single "desk" session.
        let normalizedConversationId = "desk";
        if (conversationId !== null && conversationId !== undefined) {
            const raw = typeof conversationId === "string" ? conversationId.trim() : "";
            if (!/^[A-Za-z0-9-]{1,64}$/.test(raw)) {
                throw typedError("INVALID_CONVERSATION", "invalid conversation id");
            }
            normalizedConversationId = raw;
        }
        const normalized = typeof text === "string" ? text.trim() : "";
        if (normalized.length === 0) {
            throw typedError("INVALID_TEXT", "text is required");
        }
        if (normalized.length > MAX_TURN_TEXT_CHARS) {
            throw typedError("INVALID_TEXT", `text exceeds ${MAX_TURN_TEXT_CHARS} characters`);
        }
        // A relayed request keeps its phone origin; otherwise a dictated one is
        // marked so the panel may read the answer aloud.
        const origin = relayedFrom === "phone" ? "phone" : dictated ? "dictated" : null;

        const config = runnerConfig();
        if (!runnerSupports(config)) {
            throw typedError("AGENT_UNAVAILABLE", "desk agent is not available");
        }

        const ids = Array.isArray(attachmentIds)
            ? attachmentIds.filter((id) => typeof id === "string" && id.length > 0)
            : [];
        const extras = Array.isArray(extraAttachments) ? extraAttachments : [];
        if (ids.length + extras.length > MAX_DESK_ATTACHMENTS_PER_TURN) {
            throw typedError(
                "INVALID_ATTACHMENT",
                `at most ${MAX_DESK_ATTACHMENTS_PER_TURN} attachments per turn`,
            );
        }
        const attachmentList = [];
        const seenIds = new Set();
        for (const id of ids) {
            if (seenIds.has(id)) continue;
            seenIds.add(id);
            if (!DESK_ATTACHMENT_ID_PATTERN.test(id)) {
                throw typedError("UNKNOWN_ATTACHMENT", "attachment not found");
            }
            const found = attachments ? attachments.get(id) : null;
            if (!found) throw typedError("UNKNOWN_ATTACHMENT", "attachment not found");
            attachmentList.push({ name: found.name, kind: found.kind, path: found.path });
        }
        for (const extra of extras) {
            if (!extra || typeof extra !== "object") continue;
            const path = typeof extra.path === "string" ? extra.path.trim() : "";
            if (path.length === 0) continue;
            attachmentList.push({
                name: typeof extra.name === "string" ? extra.name : "pantalla-live.png",
                kind: typeof extra.kind === "string" ? extra.kind : "image",
                path,
            });
        }

        let project = null;
        if (typeof projectId === "string" && projectId.trim().length > 0) {
            project = findProjectRecord(publicProjects(), projectId);
            if (!project) throw typedError("UNKNOWN_PROJECT", "project not found");
            let stat;
            try {
                stat = statSync(project.path);
            } catch {
                throw typedError("PROJECT_UNAVAILABLE", "project directory is not available");
            }
            if (!stat.isDirectory()) {
                throw typedError("PROJECT_UNAVAILABLE", "project path is not a directory");
            }
        }

        const cwd = project ? project.path : ensureWorkspace();

        const active = store.findActive();
        if (active) {
            const wasRunning = active.status === "running";
            approvals.cancelForTurn(active.id);
            dropTurnContext(active.id);
            try {
                store.cancel(active.id);
            } finally {
                if (wasRunning) controllers.get(active.id)?.abort();
                turnGrants?.revoke(active.id);
                computerService?.endTurn(active.id);
            }
            publish("turn_finished", { turn: store.get(active.id) });
            log?.info?.(`[desk] turn ${active.id} cancelled`);
        }

        const turn = store.create({
            text: normalized,
            agent: String(config.agent ?? ""),
            conversationId: normalizedConversationId,
            ...(origin ? { origin } : {}),
        });
        turnGrants?.issue?.(turn.id);
        turnContexts.set(turn.id, {
            cwd,
            project: project
                ? { id: project.id, name: project.name, path: project.path }
                : null,
            attachments: attachmentList,
            relayedFrom: origin,
            live: live === true,
            conversationId: normalizedConversationId,
            cleanupPaths: Array.isArray(cleanupPaths)
                ? cleanupPaths.filter((path) => typeof path === "string" && path.length > 0)
                : [],
        });
        enqueueTurn(turn.id);
        log?.info?.(`[desk] turn ${turn.id} created`);
        return turn;
    }

    function cancelTurn(req, res, id) {
        const existing = store.get(id);
        if (!existing) {
            sendError(res, 404, "turn not found", "NOT_FOUND");
            return;
        }
        if (existing.status !== "queued" && existing.status !== "running") {
            sendError(res, 409, "turn already finished", "TURN_NOT_ACTIVE");
            return;
        }
        const wasRunning = existing.status === "running";
        let cancelled;
        try {
            cancelled = store.cancel(id);
        } catch {
            sendError(res, 500, "could not cancel the turn", "CANCEL_FAILED");
            return;
        }
        if (!cancelled) {
            const current = store.get(id);
            if (!current) sendError(res, 404, "turn not found", "NOT_FOUND");
            else if (current.status === "cancelled") sendJson(res, 200, { turn: current });
            else sendError(res, 409, "turn already finished", "TURN_NOT_ACTIVE");
            return;
        }
        try {
            if (wasRunning) controllers.get(id)?.abort();
        } finally {
            approvals.cancelForTurn(id);
            turnGrants?.revoke(id);
            computerService?.endTurn(id);
        }
        publish("turn_finished", { turn: store.get(id) });
        log?.info?.(`[desk] turn ${id} cancelled`);
        sendJson(res, 200, { turn: cancelled });
    }

    async function createTurn(req, res) {
        let body;        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
            } else {
                sendError(res, 400, (err && err.message) || "invalid body", "BAD_REQUEST");
            }
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "INVALID_TEXT");
            return;
        }
        if (typeof body.text !== "string") {
            sendError(res, 400, "text must be a string", "INVALID_TEXT");
            return;
        }
        const relayedFrom = body.relayedFrom === undefined ? null : body.relayedFrom;
        if (relayedFrom !== null && relayedFrom !== "phone") {
            sendError(res, 400, "relayedFrom must be \"phone\"", "INVALID_RELAY");
            return;
        }
        if (body.dictated !== undefined && typeof body.dictated !== "boolean") {
            sendError(res, 400, "dictated must be a boolean", "INVALID_TEXT");
            return;
        }
        if (body.live !== undefined && typeof body.live !== "boolean") {
            sendError(res, 400, "live must be a boolean", "INVALID_TEXT");
            return;
        }
        // Live turns see the screen automatically: the active monitor is
        // captured when the owner finishes speaking and travels as an
        // ephemeral image attachment, deleted when the turn ends.
        let liveShot = null;
        if (body.live === true && computerService && typeof computerService.captureOnce === "function") {
            const requested = Array.isArray(body.attachmentIds)
                ? body.attachmentIds.filter((id) => typeof id === "string" && id.length > 0)
                : [];
            if (requested.length < MAX_DESK_ATTACHMENTS_PER_TURN) {
                try {
                    const shot = await computerService.captureOnce({ monitor: "active" });
                    liveShot = {
                        name: `pantalla-live-${Date.now()}.png`,
                        kind: "image",
                        path: shot.path,
                    };
                    log?.info?.("[desk] live screen captured");
                } catch (err) {
                    log?.info?.(`[desk] live screen skipped kind=${err?.code || "unknown"}`);
                }
            }
        }
        try {
            const turn = beginTurn({
                text: body.text,
                attachmentIds: body.attachmentIds,
                projectId: typeof body.projectId === "string" ? body.projectId : null,
                relayedFrom,
                dictated: body.dictated === true,
                live: body.live === true,
                conversationId: typeof body.conversationId === "string" ? body.conversationId : null,
                extraAttachments: liveShot ? [liveShot] : [],
                cleanupPaths: liveShot ? [liveShot.path] : [],
            });
            liveShot = null;
            sendJson(res, 202, { turn });
        } catch (err) {
            if (liveShot) {
                try {
                    unlinkSync(liveShot.path);
                } catch {
                    // Nothing was written.
                }
            }
            const status = err?.code === "AGENT_UNAVAILABLE" ? 503
                : err?.code === "WORKSPACE_UNAVAILABLE" ? 500
                    : 400;
            sendError(res, status, (err && err.message) || "invalid turn", (err && err.code) || "INVALID_TEXT");
        }
    }

    // --- SSE ----------------------------------------------------------------

    // Chat sessions for the panel switcher: one entry per conversationId in
    // the recent window, newest activity first. Titles are the first owner
    // message of each session, clipped. Legacy turns read as "desk".
    function conversationSummaries() {
        const byId = new Map();
        for (const turn of store.list({ limit: 100 })) {
            const id = typeof turn.conversationId === "string" && turn.conversationId.trim().length > 0
                ? turn.conversationId.trim()
                : "desk";
            const at = String(turn.updatedAt || turn.createdAt || "");
            const text = String(turn.text || "").replace(/\s+/g, " ").trim().slice(0, 70);
            let entry = byId.get(id);
            if (!entry) {
                entry = { id, title: text || "Sesión", updatedAt: at, turnCount: 0 };
                byId.set(id, entry);
            }
            entry.turnCount += 1;
            if (at > entry.updatedAt) entry.updatedAt = at;
            // list() is newest-first: overwriting ends on the oldest text.
            if (text.length > 0) entry.title = text;
        }
        return [...byId.values()]
            .sort((a, b) => String(b.updatedAt).localeCompare(String(a.updatedAt)))
            .slice(0, 30);
    }

    async function snapshotPayload() {
        return {
            bootId: typeof bootId === "string" ? bootId : "",
            trust: trustState(),
            projects: publicProjects(),
            activeTurn: store.findActive(),
            recentTurns: store.list({ limit: 100 }),
            conversations: conversationSummaries(),
            approvals: approvals.pending(),
            notifications: currentDeskNotifications(),
            terminals: await currentTerminalItems(),
            computer: computerService ? computerService.status() : { active: false },
            updates: { count: updatesBadgeCount() },
            settings: settingsSnapshot(),
        };
    }

    async function handleStream(req, res) {
        res.writeHead(200, {
            "Content-Type": "text/event-stream; charset=utf-8",
            "Cache-Control": "no-cache, no-store",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        });
        res.write(": idupi desk\n\n");
        streamClients.add(res);
        res.write(formatSseEvent("snapshot", await snapshotPayload()));

        // The first client seeds the notification baseline from its snapshot;
        // later clients get their own snapshot but never re-emit seen items.
        if (streamClients.size === 1) {
            stopNotificationPolling();
            knownNotifications = new Map(currentDeskNotifications().map((item) => [item.id, item]));
            startNotificationPolling();
            await startTerminalPolling();
        }

        const keepalive = setInterval(() => {
            if (res.writableEnded || res.destroyed) return;
            try {
                res.write(": ping\n\n");
            } catch {
                // The close handler removes it.
            }
        }, SSE_KEEPALIVE_MS);
        keepalive.unref?.();

        let closed = false;
        const cleanup = () => {
            if (closed) return;
            closed = true;
            clearInterval(keepalive);
            streamClients.delete(res);
            if (streamClients.size === 0) {
                stopNotificationPolling();
                stopTerminalPolling();
            }
        };
        req.on("close", cleanup);
        res.on("close", cleanup);
        res.on("error", cleanup);
    }

    // --- actions ------------------------------------------------------------

    function turnIdFrom(req) {
        const raw = req.headers?.[DESK_TURN_HEADER];
        const value = Array.isArray(raw) ? raw[0] : raw;
        return typeof value === "string" ? value.trim() : "";
    }

    function activeTurnContext(req) {
        const id = turnIdFrom(req);
        if (!DESK_TURN_ID_PATTERN.test(id)) return null;
        const turn = store.get(id);
        if (!turn || (turn.status !== "queued" && turn.status !== "running")) return null;
        const context = turnContexts.get(id);
        if (!context) return null;
        return { id, turn, context };
    }

    async function postOpenTerminal(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "INVALID_BODY");
            return;
        }
        if (typeof openProjectTerminal !== "function") {
            sendError(res, 503, "open-terminal is not available", "ACTION_UNAVAILABLE");
            return;
        }
        try {
            const result = await openProjectTerminal({
                projectId: typeof body.projectId === "string" ? body.projectId : "",
                agentId: typeof body.agentId === "string" ? body.agentId : null,
            });
            sendJson(res, 200, result);
        } catch (err) {
            const code = err?.code || "ACTION_FAILED";
            const status = code === "UNKNOWN_PROJECT" || code === "UNKNOWN_AGENT" ? 404
                : code === "PROJECT_UNAVAILABLE" || code === "ACTION_UNAVAILABLE" ? 503
                    : code === "LIMIT" ? 429
                        : 400;
            sendError(res, status, (err && err.message) || "action failed", code);
        }
    }

    async function postAddProject(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "INVALID_BODY");
            return;
        }
        if (typeof registerProject !== "function") {
            sendError(res, 503, "add-project is not available", "ACTION_UNAVAILABLE");
            return;
        }
        let result;
        try {
            result = await registerProject({
                name: typeof body.name === "string" ? body.name : "",
                path: typeof body.path === "string" ? body.path : "",
            });
        } catch {
            // Privacy: the outcome kind only; the path, the name and the
            // owner's words never reach the log.
            log?.warn?.("[desk-actions] add-project outcome=internal");
            sendError(res, 500, "no se pudo registrar el proyecto", "REGISTER_FAILED");
            return;
        }
        if (!result || result.ok !== true) {
            const kind = result && typeof result.kind === "string" ? result.kind : "internal";
            log?.info?.(`[desk-actions] add-project outcome=${kind}`);
            if (kind === "missing_path") {
                sendError(res, 400, "Escribe o elige una carpeta.", "MISSING_PATH");
                return;
            }
            if (kind === "not_directory") {
                sendError(res, 400, "La ruta no es una carpeta", "NOT_DIRECTORY");
                return;
            }
            if (kind === "not_found") {
                sendError(res, 400, "La ruta no existe en tu PC", "NOT_FOUND");
                return;
            }
            sendError(res, 500, "no se pudo registrar el proyecto", "REGISTER_FAILED");
            return;
        }
        log?.info?.("[desk-actions] add-project outcome=ok");
        sendJson(res, 200, {
            status: "ok",
            project: result.project,
            created: result.created === true,
        });
        // The panel's Proyectos list comes from the stream snapshot; publishing
        // one right away makes the new project appear without reloading.
        publish("snapshot", await snapshotPayload());
    }

    async function postOpen(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
            return;
        }
        const owner = activeTurnContext(req);
        const cwd = owner ? owner.context.cwd : ensureWorkspace();
        const target = resolveOpenTarget({
            target: body && typeof body.target === "string" ? body.target : body?.path,
            cwd,
            trusted: trustState().enabled,
        });
        if (!target.ok) {
            // BLOCKED_TYPE / NEEDS_APPROVAL are policy refusals: the agent must
            // use `idupi-desk run`, which asks the owner.
            const status = target.code === "BLOCKED_TYPE" || target.code === "NEEDS_APPROVAL"
                ? 403
                : 400;
            sendError(res, status, target.reason, target.code || "INVALID_TARGET");
            return;
        }
        try {
            await opener(target.value);
            sendJson(res, 200, { ok: true, kind: target.kind });
        } catch (err) {
            sendError(res, 500, (err && err.message) || "could not open the target", err?.code || "OPEN_FAILED");
        }
    }

    async function postCopy(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
            return;
        }
        const text = body && typeof body.text === "string" ? body.text : "";
        if (text.length === 0) {
            sendError(res, 400, "text is required", "INVALID_TEXT");
            return;
        }
        if (text.length > MAX_DESK_COPY_CHARS) {
            sendError(res, 413, "text is too long", "TOO_LARGE");
            return;
        }
        try {
            await copier(text);
            sendJson(res, 200, { ok: true });
        } catch (err) {
            sendError(res, 500, (err && err.message) || "clipboard copy failed", err?.code || "COPY_FAILED");
        }
    }

    async function postRun(req, res) {
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
            return;
        }
        const command = body && typeof body.command === "string" ? body.command.trim() : "";
        if (command.length === 0) {
            sendError(res, 400, "command is required", "INVALID_COMMAND");
            return;
        }
        if (command.length > MAX_DESK_COMMAND_CHARS) {
            sendError(res, 413, "command is too long", "TOO_LARGE");
            return;
        }
        // A bidi/zero-width character makes the card and the executed string
        // render differently, so such a command is never run (L1). The approval
        // registry strips them too, as defense in depth.
        if (containsHiddenCharacters(command)) {
            sendError(res, 400, "el comando contiene caracteres ocultos; no se ejecutó", "HIDDEN_CHARACTERS");
            return;
        }
        const owner = activeTurnContext(req);
        if (!owner) {
            sendError(res, 409, "run needs an active desk turn", "NO_ACTIVE_TURN");
            return;
        }

        if (!trustState().enabled) {
            let pending;
            try {
                pending = approvals.register({
                    turnId: owner.id,
                    kind: "run",
                    title: "Ejecutar comando",
                    detail: command.slice(0, MAX_DESK_APPROVAL_DETAIL_CHARS),
                });
            } catch {
                sendError(res, 500, "could not create the approval", "APPROVAL_FAILED");
                return;
            }
            publish("approval", pending.approval);
            const decision = await pending.wait;
            if (!decision.approved) {
                const status = decision.source === "timeout"
                    ? "timeout"
                    : decision.source === "cancelled"
                        ? "cancelled"
                        : "rejected";
                sendJson(res, 200, { status });
                return;
            }
        }

        try {
            // The approval may land after the turn was cancelled, superseded or
            // finished: the owner approved a command nobody is waiting for, so
            // nothing may run (desk-hardening L4).
            const latestTurn = store.get(owner.id);
            if (!latestTurn || latestTurn.status !== "running") {
                sendError(res, 409, "el pedido terminó antes de que la aprobación llegara", "TURN_ENDED");
                return;
            }
            // The context may have vanished while waiting for the owner.
            const latest = turnContexts.get(owner.id);
            if (!latest) {
                sendError(res, 409, "run needs an active desk turn", "NO_ACTIVE_TURN");
                return;
            }
            const result = await commandRunner(command, { cwd: latest.cwd });
            sendJson(res, 200, { status: "ok", ...result });
        } catch (err) {
            sendError(res, 500, (err && err.message) || "command failed", err?.code || "RUN_FAILED");
        }
    }

    // --- on-demand capture --------------------------------------------------

    /**
     * Captures the screen (or a region) for the composer without starting a
     * turn. It reuses the computer service, so the same blocklist and the same
     * screen helper apply; the temporary PNG is deleted once the attachment
     * store has its bytes.
     */
    async function postCapture(req, res) {
        if (!attachments) {
            sendError(res, 503, "attachments are not available", "ATTACHMENTS_UNAVAILABLE");
            return;
        }
        if (!computerService) {
            sendError(res, 503, "computer use is not available", "COMPUTER_UNAVAILABLE");
            return;
        }
        let body;
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
            } else {
                sendError(res, 400, (err && err.message) || "invalid body", "BAD_REQUEST");
            }
            return;
        }
        if (body === null || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "INVALID_CAPTURE");
            return;
        }
        if (body.preview !== undefined && typeof body.preview !== "boolean") {
            sendError(res, 400, "preview must be a boolean", "INVALID_CAPTURE");
            return;
        }
        // A preview hands the frozen image to the page and stores nothing:
        // cancelling the crop must not leave an orphan attachment.
        const preview = body.preview === true;
        let region;
        try {
            region = validateCaptureRegion(body.region);
        } catch (err) {
            sendError(res, 400, (err && err.message) || "invalid region", err?.code || "INVALID_CAPTURE");
            return;
        }

        let shot = null;
        try {
            // The shell paints the frozen image over the real desktop, so a
            // preview keeps the screens' native pixels instead of the 1280 px
            // the agent gets; the helper never upscales.
            shot = await computerService.captureOnce({ region, maxLongSide: 16384 });
            const bytes = readFileSync(shot.path);
            if (preview) {
                // The shell paints the selection over the real screen from a
                // file copy: the image is read at native size and never has to
                // travel through the 512-byte panel message bridge. The shell
                // deletes it after reading; a leftover is overwritten by the
                // next capture. The base64 copy stays for the in-page fallback.
                const overlayPath = join(dirname(shot.path), "captura-overlay.png");
                writeFileSync(overlayPath, bytes);
                sendJson(res, 200, {
                    preview: {
                        image: bytes.toString("base64"),
                        contentType: "image/png",
                        width: shot.width,
                        height: shot.height,
                        source: shot.source,
                        imagePath: overlayPath,
                    },
                });
                return;
            }
            const info = attachments.save({
                name: region
                    ? `captura-${region.width}x${region.height}-${Date.now()}.png`
                    : `captura-pantalla-${Date.now()}.png`,
                bytes,
                contentType: "image/png",
            });
            // Ready for the composer; nothing is sent or uploaded anywhere else.
            sendJson(res, 201, { attachment: info });
        } catch (err) {
            const status = err?.code === "BLOCKED_TARGET" ? 403
                : err?.code === "INVALID_CAPTURE" ? 400
                    : 503;
            sendError(res, status, (err && err.message) || "capture failed", err?.code || "SCREEN_UNAVAILABLE");
        } finally {
            if (shot && typeof shot.path === "string") {
                try {
                    unlinkSync(shot.path);
                } catch {
                    // Already gone, or the store failed and the file is the
                    // only copy left; never mask the real error.
                }
            }
        }
    }

    // --- attachments --------------------------------------------------------

    async function postAttachment(req, res) {
        if (!attachments) {
            sendError(res, 503, "attachments are not available", "ATTACHMENTS_UNAVAILABLE");
            return;
        }
        const name = queryValue(req, "name") || req.headers["x-desk-filename"] || "";
        const contentType = String(req.headers["content-type"] || "");
        let bytes;
        try {
            bytes = await readRawBody(req, attachments.maxBytes ?? MAX_DESK_ATTACHMENT_BYTES);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
            } else {
                sendError(res, 400, "could not read the attachment", "BAD_REQUEST");
            }
            return;
        }
        try {
            const info = attachments.save({
                name,
                bytes,
                contentType,
            });
            sendJson(res, 201, { attachment: info });
        } catch (err) {
            const status = err?.code === "TOO_LARGE" ? 413 : 400;
            sendError(res, status, (err && err.message) || "invalid attachment", err?.code || "INVALID_ATTACHMENT");
        }
    }

    // --- notifications ------------------------------------------------------

    function inboxItem(id) {
        if (!inbox) return null;
        try {
            if (typeof inbox.get === "function") {
                const found = inbox.get(id);
                if (found) return found;
            }
            if (typeof inbox.list === "function") {
                const items = inbox.list({ limit: 50 });
                return (Array.isArray(items) ? items : []).find((item) => item && item.id === id) ?? null;
            }
        } catch {
            return null;
        }
        return null;
    }

    async function postNotificationReply(req, res, id) {
        if (!phoneCommands || typeof phoneCommands.create !== "function") {
            sendError(res, 503, "phone commands are not available", "PHONE_UNAVAILABLE");
            return;
        }
        const item = inboxItem(id);
        if (!item) {
            sendError(res, 404, "notification not found", "NOT_FOUND");
            return;
        }
        let body = {};
        try {
            body = await readJsonBody(req, maxJsonBytes);
        } catch (err) {
            sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
            return;
        }
        const text = typeof body?.text === "string" && body.text.trim().length > 0
            ? body.text.trim()
            : String(item.suggestedReply ?? "").trim();
        if (text.length === 0) {
            sendError(res, 400, "there is no reply text", "NO_REPLY");
            return;
        }
        if (text.length > 2000) {
            sendError(res, 400, "reply text is too long", "INVALID_TEXT");
            return;
        }
        const conversation = String(item.conversation ?? "").trim();
        if (conversation.length === 0) {
            sendError(res, 400, "the notification has no conversation", "NO_CONVERSATION");
            return;
        }
        try {
            const command = phoneCommands.create({
                type: "reply",
                args: {
                    conversationKey: `${String(item.app ?? "")}|${conversation}`,
                    text,
                    alertId: String(item.id ?? ""),
                },
            });
            sendJson(res, 201, { command: { id: command.id, state: command.state } });
        } catch (err) {
            sendError(res, 400, (err && err.message) || "could not queue the reply", err?.code || "INVALID_COMMAND");
        }
    }

    function postNotificationOpen(req, res, id) {
        if (!phoneCommands || typeof phoneCommands.create !== "function") {
            sendError(res, 503, "phone commands are not available", "PHONE_UNAVAILABLE");
            return;
        }
        const item = inboxItem(id);
        if (!item) {
            sendError(res, 404, "notification not found", "NOT_FOUND");
            return;
        }
        const conversation = String(item.conversation ?? "").trim();
        const args = { alertId: String(item.id ?? "") };
        if (conversation.length > 0) {
            args.conversationKey = `${String(item.app ?? "")}|${conversation}`;
        }
        try {
            const command = phoneCommands.create({ type: "open-alert", args });
            sendJson(res, 201, { command: { id: command.id, state: command.state } });
        } catch (err) {
            sendError(res, 400, (err && err.message) || "could not queue the action", err?.code || "INVALID_COMMAND");
        }
    }

    // --- dispatch -----------------------------------------------------------

    async function handleDeskRoute(req, res, pathname) {
        if (pathname !== PREFIX && !pathname.startsWith(PREFIX + "/")) return false;
        const parts = pathname.slice(PREFIX.length).split("/").filter(Boolean);

        const method = req.method;

        if (parts.length === 0) {
            if (method !== "GET") {
                methodNotAllowed(res, "GET");
                return true;
            }
            sendJson(res, 200, await snapshotPayload());
            return true;
        }

        if (parts[0] === "stream" && parts.length === 1) {
            if (method !== "GET") {
                methodNotAllowed(res, "GET");
                return true;
            }
            await handleStream(req, res);
            return true;
        }

        if (parts[0] === "turns") {
            if (parts.length === 1) {
                if (method === "POST") {
                    await createTurn(req, res);
                    return true;
                }
                if (method === "GET") {
                    const limit = parseLimit(queryValue(req, "limit"));
                    if (limit === null) {
                        sendError(res, 400, `limit must be between 1 and ${MAX_TURN_LIST_LIMIT}`, "INVALID_LIMIT");
                        return true;
                    }
                    sendJson(res, 200, { turns: store.list({ limit }) });
                    return true;
                }
                methodNotAllowed(res, "GET, POST");
                return true;
            }
            if (parts.length === 2) {
                const id = parts[1];
                if (!DESK_TURN_ID_PATTERN.test(id)) {
                    sendError(res, 404, "turn not found", "NOT_FOUND");
                    return true;
                }
                if (method !== "GET") {
                    methodNotAllowed(res, "GET");
                    return true;
                }
                const wait = parseWait(queryValue(req, "wait"));
                if (wait === null) {
                    sendError(res, 400, `wait must be between 0 and ${MAX_TURN_WAIT_SECONDS}`, "INVALID_WAIT");
                    return true;
                }
                const turn = store.get(id);
                if (!turn) {
                    sendError(res, 404, "turn not found", "NOT_FOUND");
                    return true;
                }
                waitForTurn(req, res, id, wait);
                return true;
            }
            if (parts.length === 3 && parts[2] === "cancel") {
                const id = parts[1];
                if (!DESK_TURN_ID_PATTERN.test(id)) {
                    sendError(res, 404, "turn not found", "NOT_FOUND");
                    return true;
                }
                if (method !== "POST") {
                    methodNotAllowed(res, "POST");
                    return true;
                }
                cancelTurn(req, res, id);
                return true;
            }
            return false;
        }

        if (parts[0] === "attachments" && parts.length === 1) {
            if (method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await postAttachment(req, res);
            return true;
        }

        if (parts[0] === "approvals") {
            if (parts.length === 1) {
                if (method !== "GET") {
                    methodNotAllowed(res, "GET");
                    return true;
                }
                sendJson(res, 200, { approvals: approvals.pending() });
                return true;
            }
            if (parts.length === 2) {
                const id = parts[1];
                if (!DESK_APPROVAL_ID_PATTERN.test(id)) {
                    sendError(res, 404, "approval not found", "NOT_FOUND");
                    return true;
                }
                if (method !== "POST") {
                    methodNotAllowed(res, "POST");
                    return true;
                }
                let body;
                try {
                    body = await readJsonBody(req, maxJsonBytes);
                } catch (err) {
                    sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
                    return true;
                }
                const decision = body && typeof body === "object" ? body.decision : undefined;
                if (decision !== "approve" && decision !== "reject") {
                    sendError(res, 400, "decision must be approve or reject", "INVALID_DECISION");
                    return true;
                }
                const result = approvals.resolve(id, decision === "approve");
                if (!result.ok) {
                    sendError(res, result.status, result.reason, result.status === 404 ? "NOT_FOUND" : "INVALID_DECISION");
                    return true;
                }
                sendJson(res, 200, {
                    approvalId: id,
                    decision: decision === "approve" ? "approved" : "rejected",
                });
                return true;
            }
            return false;
        }

        if (parts[0] === "trust" && parts.length === 1) {
            if (method === "GET") {
                sendJson(res, 200, { trust: trustState() });
                return true;
            }
            if (method !== "POST") {
                methodNotAllowed(res, "GET, POST");
                return true;
            }
            let body;
            try {
                body = await readJsonBody(req, maxJsonBytes);
            } catch (err) {
                sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
                return true;
            }
            if (!body || typeof body.enabled !== "boolean") {
                sendError(res, 400, "enabled must be a boolean", "INVALID_TRUST");
                return true;
            }
            if (body.forever !== undefined && typeof body.forever !== "boolean") {
                sendError(res, 400, "forever must be a boolean", "INVALID_TRUST");
                return true;
            }
            sendJson(res, 200, { trust: setTrust(body.enabled, body.forever === true) });
            return true;
        }

        if (parts[0] === "projects" && parts.length === 1) {
            if (method !== "GET") {
                methodNotAllowed(res, "GET");
                return true;
            }
            sendJson(res, 200, { projects: publicProjects() });
            return true;
        }

        if (parts[0] === "capture" && parts.length === 1) {
            if (method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await postCapture(req, res);
            return true;
        }

        if (parts[0] === "computer") {
            if (!computerService) {
                sendError(res, 503, "computer use is not available", "COMPUTER_UNAVAILABLE");
                return true;
            }
            const action = parts[1] ?? "";
            if (parts.length === 2 && method === "GET" && action === "state") {
                sendJson(res, 200, computerService.status());
                return true;
            }
            if (method !== "POST" || parts.length !== 2) {
                methodNotAllowed(res, "GET, POST");
                return true;
            }
            // Panic stop carries no turn header: the tray, the hotkey and the
            // panel must be able to stop the PC even after the turn died; the
            // live turn is still whose control must stop.
            if (action === "stop") {
                const active = store.findActive();
                const stoppedFor = turnIdFrom(req) || (active && active.id) || null;
                sendJson(res, 200, {
                    ok: true,
                    ...computerService.stop(stoppedFor),
                });
                return true;
            }
            if (action === "keep") {
                let body;
                try {
                    body = await readJsonBody(req, maxJsonBytes);
                } catch (err) {
                    sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
                    return true;
                }
                if (!body || typeof body.enabled !== "boolean") {
                    sendError(res, 400, "enabled must be a boolean", "INVALID_KEEP");
                    return true;
                }
                sendJson(res, 200, { ok: true, ...computerService.setKeep(body.enabled) });
                return true;
            }
            if (!["screenshot", "batch", "windows", "tabs", ...COMPUTER_ACTIONS].includes(action)) {
                return false;
            }
            const owner = activeTurnContext(req);
            if (!owner) {
                sendError(res, 409, "computer actions need an active desk turn", "NO_ACTIVE_TURN");
                return true;
            }
            let body;
            try {
                body = await readJsonBody(req, maxJsonBytes);
            } catch (err) {
                sendError(res, err?.code === "TOO_LARGE" ? 413 : 400, (err && err.message) || "invalid body", err?.code || "BAD_REQUEST");
                return true;
            }
            if (!body || typeof body !== "object" || Array.isArray(body)) {
                sendError(res, 400, "body must be a JSON object", "INVALID_BODY");
                return true;
            }
            try {
                if (action === "screenshot") {
                    const result = await computerService.screenshot(owner.id, {
                        window: body.window === true,
                        desktop: body.desktop === true,
                        ...(body.monitor !== undefined ? { monitor: body.monitor } : {}),
                    });
                    sendJson(res, 200, result);
                    return true;
                }
                if (action === "batch") {
                    const result = await computerService.batch(owner.id, body.steps);
                    sendJson(res, 200, result);
                    return true;
                }
                if (action === "windows") {
                    const result = await computerService.listWindows(owner.id);
                    sendJson(res, 200, result);
                    return true;
                }
                if (action === "tabs") {
                    const result = await computerService.listTabs(owner.id);
                    sendJson(res, 200, result);
                    return true;
                }
                const result = await computerService.act(owner.id, action, body);
                sendJson(res, 200, result);
            } catch (err) {
                sendComputerError(res, err);
            }
            return true;
        }

        if (parts[0] === "actions" && parts.length === 2) {
            if (method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            if (parts[1] === "open-terminal") {
                await postOpenTerminal(req, res);
                return true;
            }
            if (parts[1] === "add-project") {
                await postAddProject(req, res);
                return true;
            }
            if (parts[1] === "open") {
                await postOpen(req, res);
                return true;
            }
            if (parts[1] === "copy") {
                await postCopy(req, res);
                return true;
            }
            if (parts[1] === "run") {
                await postRun(req, res);
                return true;
            }
            return false;
        }

        if (parts[0] === "notifications" && parts.length === 3) {
            if (method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            const id = parts[1];
            if (!/^inb-[0-9a-f]{12}$/.test(id)) {
                sendError(res, 404, "notification not found", "NOT_FOUND");
                return true;
            }
            if (parts[2] === "reply") {
                await postNotificationReply(req, res, id);
                return true;
            }
            if (parts[2] === "open") {
                postNotificationOpen(req, res, id);
                return true;
            }
            return false;
        }

        return false;
    }

    // Test/lifecycle seam: leave nothing pending behind a stopped server.
    handleDeskRoute.stop = () => {
        unsubscribeSettings();
        unsubscribeUpdates();
        stopNotificationPolling();
        stopTerminalPolling();
        computerService?.stopAll();
        approvals.cancelAll();
        for (const controller of controllers.values()) {
            try {
                controller.abort();
            } catch {
                // Already aborted.
            }
        }
        controllers.clear();
        turnContexts.clear();
        for (const res of [...streamClients]) {
            try {
                res.end();
            } catch {
                // Socket already gone.
            }
        }
        streamClients.clear();
    };
    handleDeskRoute.beginTurn = beginTurn;
    return handleDeskRoute;
}
