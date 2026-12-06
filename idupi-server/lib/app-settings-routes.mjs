// Shared app settings routes (phone + desk).
//
// Mounted after `requireAuth` in index.mjs, like every other /api/v1 module:
// the handler answers true when the path is its own and nothing here runs
// before the bearer token is verified upstream.
//
//   GET  /api/v1/app-settings         full body: revision + theme + agent + options
//   PUT  /api/v1/app-settings         partial merge; 400 INVALID_SETTINGS on bad input
//   GET  /api/v1/app-settings/stream  SSE: first `settings` frame, one per accepted PUT
//
// Privacy: the server log carries section counts and revisions only. Setting
// values never reach it.

import { AGENT_CATALOG } from "./agents.mjs";
import { DESK_TURN_AGENTS } from "./desk-agent.mjs";
import { PHONE_TURN_AGENTS } from "./phone-agent.mjs";
import {
    AppSettingsConflictError,
    AppSettingsError,
    CLAUDE_MODELS,
    CLAUDE_PROVIDERS,
    EFFORTS,
    THEME_MODES,
    THEME_PRESETS,
} from "./app-settings-store.mjs";

export const APP_SETTINGS_PREFIX = "/api/v1/app-settings";
export const APP_SETTINGS_STREAM = `${APP_SETTINGS_PREFIX}/stream`;
export const APP_SETTINGS_KEEPALIVE_MS = 15_000;

const DEFAULT_MAX_JSON_BYTES = 64 * 1024;

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code, extra = {}) {
    sendJson(res, status, { error: message, code, ...extra });
}

function methodNotAllowed(res, allow) {
    res.writeHead(405, { "Content-Type": "application/json", "Allow": allow });
    res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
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
                reject(Object.assign(new Error(`body exceeds ${maxBytes} bytes`), {
                    code: "TOO_LARGE",
                }));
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
                reject(Object.assign(new Error("invalid JSON body"), { code: "BAD_REQUEST" }));
            }
        });
        req.on("error", (err) => {
            if (settled) return;
            settled = true;
            reject(err);
        });
    });
}

function formatSseEvent(event, data) {
    const name = String(event ?? "message").replace(/[^\w-]/g, "");
    const payload = typeof data === "string" ? data : JSON.stringify(data ?? null);
    return `event: ${name}\ndata: ${payload.replace(/\r?\n/g, "\ndata: ")}\n\n`;
}

/**
 * The catalog the settings UI shows. `terminalAgents` comes from the existing
 * agent discovery table plus its live availability; only harnesses whose turn
 * runner exists today may be a turn agent (`turnSupported`).
 *
 * @param {{ availability?: (id: string) => boolean }} [options]
 */
export function createAppSettingsOptions({ availability = () => true } = {}) {
    const turnAgents = new Set([...PHONE_TURN_AGENTS, ...DESK_TURN_AGENTS]);
    let isAvailable = () => true;
    if (typeof availability === "function") isAvailable = availability;
    return {
        agents: AGENT_CATALOG.map(({ id, label }) => ({
            id,
            label,
            turnSupported: turnAgents.has(id),
        })),
        terminalAgents: AGENT_CATALOG.map(({ id, label }) => ({
            id,
            label,
            available: isAvailable(id) === true,
        })),
        providers: { claude: [...CLAUDE_PROVIDERS] },
        models: { claude: [...CLAUDE_MODELS] },
        efforts: [...EFFORTS],
        modes: [...THEME_MODES],
        presets: [...THEME_PRESETS],
    };
}

/**
 * @param {{
 *   store: ReturnType<import("./app-settings-store.mjs").createAppSettingsStore>,
 *   maxJsonBytes?: number,
 *   keepaliveMs?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createAppSettingsRoutes({
    store,
    maxJsonBytes = DEFAULT_MAX_JSON_BYTES,
    keepaliveMs = APP_SETTINGS_KEEPALIVE_MS,
    log = console,
} = {}) {
    if (!store || typeof store.snapshot !== "function" || typeof store.update !== "function") {
        throw new Error("store is required");
    }

    /** @type {Set<import("node:http").ServerResponse>} */
    const streamClients = new Set();

    function publish(body) {
        if (streamClients.size === 0) return;
        const frame = formatSseEvent("settings", body);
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

    const unsubscribe = store.subscribe(publish);

    function getSettings(res) {
        sendJson(res, 200, store.snapshot());
    }

    async function putSettings(req, res) {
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
        try {
            const settings = store.update(body);
            sendJson(res, 200, settings);
        } catch (err) {
            if (err instanceof AppSettingsConflictError || err?.code === "STALE_REVISION") {
                sendError(res, 409, "settings revision is stale", "STALE_REVISION", {
                    revision: err.revision ?? store.getRevision?.() ?? null,
                });
                return;
            }
            if (err instanceof AppSettingsError || err?.code === "INVALID_SETTINGS") {
                // The field name is required; the offending value never is.
                sendError(res, 400, `invalid settings: ${err.field ?? "body"}`, "INVALID_SETTINGS", {
                    field: err.field ?? "body",
                });
                return;
            }
            log?.warn?.(`[app-settings] update failed kind=${err?.code ?? "internal"}`);
            sendError(res, 500, "settings could not be saved", "INTERNAL");
        }
    }

    function handleStream(req, res) {
        res.writeHead(200, {
            "Content-Type": "text/event-stream; charset=utf-8",
            "Cache-Control": "no-cache, no-store",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        });
        res.write(": idupi app-settings\n\n");
        streamClients.add(res);
        // First frame: the full current body, before any future change arrives.
        res.write(formatSseEvent("settings", store.snapshot()));

        const keepalive = setInterval(() => {
            if (res.writableEnded || res.destroyed) return;
            try {
                res.write(": ping\n\n");
            } catch {
                // The close handler removes it.
            }
        }, keepaliveMs);
        keepalive.unref?.();

        let closed = false;
        const cleanup = () => {
            if (closed) return;
            closed = true;
            clearInterval(keepalive);
            streamClients.delete(res);
        };
        req.on("close", cleanup);
        res.on("close", cleanup);
        res.on("error", cleanup);
    }

    async function handleAppSettingsRoute(req, res, pathname) {
        if (pathname === APP_SETTINGS_PREFIX) {
            if (req.method === "GET") {
                getSettings(res);
                return true;
            }
            if (req.method === "PUT") {
                await putSettings(req, res);
                return true;
            }
            methodNotAllowed(res, "GET, PUT");
            return true;
        }
        if (pathname === APP_SETTINGS_STREAM) {
            if (req.method !== "GET") {
                methodNotAllowed(res, "GET");
                return true;
            }
            handleStream(req, res);
            return true;
        }
        return false;
    }

    // Test/lifecycle seam: drop the store subscription and any live SSE client.
    handleAppSettingsRoute.stop = () => {
        unsubscribe();
        for (const res of [...streamClients]) {
            try {
                res.end();
            } catch {
                // Socket already gone.
            }
        }
        streamClients.clear();
    };

    return handleAppSettingsRoute;
}
