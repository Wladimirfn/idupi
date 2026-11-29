// PC-assisted Xiaomi account link routes (odd/tasks/xiaomi-home.md, T9).
//
// The binding wire contract lives in the task file; this module implements it:
//
//   POST   /api/v1/xiaomi/link                     -> 201 {linkId, method,
//                                                       loginUrl?, expiresAt}
//   GET    /api/v1/xiaomi/link/active              -> the live link or 404
//   GET    /api/v1/xiaomi/link/:id                 -> {linkId, method, state,
//                                                       regionsDone,
//                                                       regionsTotal,
//                                                       deviceCount,
//                                                       captchaImage?, error?}
//   POST   /api/v1/xiaomi/link/:id/credentials     -> {username, password}
//   POST   /api/v1/xiaomi/link/:id/code            -> {code}
//   POST   /api/v1/xiaomi/link/:id/captcha         -> {code}
//   POST   /api/v1/xiaomi/link/:id/claim           -> {devices:[...]} once, 410
//   DELETE /api/v1/xiaomi/link/:id                 -> 204 cancel
//
// `method` is `password` (default) or `qr`. One link is active at a time; a new
// one cancels the old.
//
// A credential, an email code and a captcha answer live only in this process's
// memory for that one login: they are handed to the engine once and never
// returned by any route, logged, echoed or written to disk. The link's tokens,
// beaconkeys, ssecurity and serviceToken are memory-only too and are wiped on
// claim, expiry and cancel. Log lines carry states, ids and counts only.
//
// Dispatch mirrors the other route modules: index.mjs calls this handler after
// requireAuth and it answers true when the path is ours.

import { randomBytes } from "node:crypto";

import { XIAOMI_REGIONS } from "./xiaomi-cloud.mjs";
import { createQrEngine } from "./xiaomi-link-engine.mjs";

const PREFIX = "/api/v1/xiaomi/link";
const LINK_ID_PATTERN = /^xln-[0-9a-f]{12}$/;
export const DEFAULT_LINK_TTL_MS = 10 * 60 * 1000;
// A username, a password, a 6-digit code and a short captcha all fit many
// times over; the cap is here so a body cannot grow the heap unattended.
const MAX_BODY_BYTES = 8 * 1024;

export const LINK_METHODS = ["password", "qr"];

const LIVE_STATES = new Set([
    "waiting",
    "needs_credentials",
    "needs_code",
    "needs_captcha",
    "scanning",
    "ready",
]);

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

function sendNoContent(res) {
    res.writeHead(204);
    res.end();
}

function methodNotAllowed(res, allow) {
    res.writeHead(405, { "Content-Type": "application/json", Allow: allow });
    res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
}

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/** Reads a small JSON object body; anything else is a typed 4xx. */
function readJsonBody(req, maxBytes = MAX_BODY_BYTES) {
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
                reject(typedError("TOO_LARGE", "body too large"));
                return;
            }
            chunks.push(buf);
        });
        req.on("end", () => {
            if (settled) return;
            settled = true;
            try {
                const parsed = JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}");
                if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
                    reject(typedError("BAD_BODY", "body must be a JSON object"));
                    return;
                }
                resolve(parsed);
            } catch {
                reject(typedError("BAD_BODY", "invalid JSON body"));
            }
        });
        req.on("error", (err) => {
            if (settled) return;
            settled = true;
            reject(err);
        });
    });
}

/**
 * A failed-link message safe to show: bounded, no URL, query string, MAC or
 * token-shaped blob. Anything else falls back to a generic sentence so a
 * stray library error can never leak a credential.
 */
export function sanitizeLinkError(error) {
    const text = typeof error === "string" ? error : String(error && error.message ? error.message : "");
    const trimmed = text.trim();
    if (trimmed.length === 0 || trimmed.length > 200) return "No se pudo completar la vinculación.";
    if (trimmed.includes("://") || trimmed.includes("?")) return "No se pudo completar la vinculación.";
    if (/[A-Za-z0-9+/=]{24,}/.test(trimmed)) return "No se pudo completar la vinculación.";
    if (/([0-9A-Fa-f]{2}:){5}/.test(trimmed)) return "No se pudo completar la vinculación.";
    return trimmed;
}

/** The claim payload: exactly the nine fields the app imports, nothing else. */
function publicDevice(device) {
    return {
        did: device.did,
        name: device.name,
        model: device.model,
        mac: device.mac,
        ip: device.ip,
        token: device.token,
        beaconkey: device.beaconkey,
        home: device.home,
        region: device.region,
    };
}

/**
 * @param {{
 *   createEngine?: (options: { method: string }) => object,
 *   createCloud?: () => object,
 *   now?: () => Date | number | string,
 *   ttlMs?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} [options]
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createXiaomiLinkRoutes({
    createEngine,
    createCloud,
    now = () => new Date(),
    ttlMs = DEFAULT_LINK_TTL_MS,
    log = console,
} = {}) {
    // Either factory is enough: `createEngine` returns any engine for a method,
    // `createCloud` is the older QR-only seam (a cloud client).
    const engineFor = typeof createEngine === "function"
        ? createEngine
        : (options) => createQrEngine({ cloud: createCloud(), ...options });
    if (typeof createEngine !== "function" && typeof createCloud !== "function") {
        throw new Error("createEngine or createCloud is required");
    }

    /** @type {Map<string, object>} link id -> record (live row or tombstone) */
    const records = new Map();
    let currentId = null;

    function nowMs() {
        const value = typeof now === "function" ? now() : now;
        const parsed = value instanceof Date ? value.getTime() : Date.parse(String(value));
        return Number.isFinite(parsed) ? parsed : Date.now();
    }

    function newLinkId() {
        return `xln-${randomBytes(6).toString("hex")}`;
    }

    /** Drops terminal tombstones older than one TTL; the map stays tiny. */
    function pruneTombstones(referenceMs) {
        for (const [id, record] of records) {
            if (LIVE_STATES.has(record.state)) continue;
            const doneAt = record.terminalAt ?? referenceMs;
            if (referenceMs - doneAt > ttlMs) records.delete(id);
        }
    }

    function wipe(record) {
        record.devices = null;
        record.deviceCount = 0;
        record.challenge = null;
        record.captchaImage = null;
    }

    function cancelRecord(record) {
        if (!record) return;
        record.cancelled = true;
        try {
            record.controller?.abort();
        } catch {
            /* already aborted */
        }
        try {
            record.engine?.cancel?.();
        } catch {
            /* best effort */
        }
        wipe(record);
    }

    /** Applies the TTL to a live record; a past-due link is expired and wiped. */
    function applyExpiry(record) {
        if (!record || !LIVE_STATES.has(record.state)) return record;
        if (nowMs() < record.expiresAtMs) return record;
        record.state = "expired";
        record.terminalAt = nowMs();
        wipe(record);
        try {
            record.controller?.abort();
        } catch {
            /* already aborted */
        }
        try {
            record.engine?.cancel?.();
        } catch {
            /* best effort */
        }
        log?.info?.(`[xiaomi] link expired id=${record.id}`);
        return record;
    }

    function statusOf(record) {
        const payload = {
            linkId: record.id,
            method: record.method,
            state: record.state,
            regionsDone: record.regionsDone,
            regionsTotal: record.regionsTotal,
            deviceCount: record.deviceCount,
        };
        if (record.state === "needs_captcha" && record.captchaImage) {
            payload.captchaImage = record.captchaImage;
        }
        if (record.state === "failed" && record.error) payload.error = record.error;
        return payload;
    }

    /** Applies one engine event to the record. States only; never a secret. */
    function applyEvent(record, event) {
        if (!event || record.cancelled) return;
        if (event.type === "state") {
            if (typeof event.state !== "string") return;
            record.state = event.state;
            if (event.state === "needs_captcha") {
                record.captchaImage = typeof event.captchaImage === "string" ? event.captchaImage : null;
            } else {
                record.captchaImage = null;
            }
            log?.info?.(`[xiaomi] link state=${record.state} id=${record.id}`);
            return;
        }
        if (event.type === "progress") {
            if (Number.isFinite(event.regionsTotal)) record.regionsTotal = event.regionsTotal;
            if (Number.isFinite(event.regionsDone)) {
                record.regionsDone = Math.min(event.regionsDone, record.regionsTotal);
            }
            return;
        }
        if (event.type === "devices") {
            record.devices = Array.isArray(event.devices) ? event.devices.map(publicDevice) : [];
            record.deviceCount = record.devices.length;
            return;
        }
        if (event.type === "loginUrl" && typeof event.loginUrl === "string") {
            if (record.challenge) record.challenge.loginUrl = event.loginUrl;
        }
    }

    /** Runs the engine for one record in the background. */
    function startFlow(record) {
        record.controller = new AbortController();
        const signal = record.controller.signal;
        (async () => {
            try {
                await record.engine.start({
                    signal,
                    onEvent: (event) => applyEvent(record, event),
                });
                if (record.cancelled) return;
                record.state = "ready";
                record.terminalAt = nowMs();
                record.regionsDone = record.regionsTotal;
                record.captchaImage = null;
                log?.info?.(`[xiaomi] link ready id=${record.id} devices=${record.deviceCount}`);
            } catch (error) {
                if (record.cancelled) return;
                record.state = "failed";
                record.terminalAt = nowMs();
                wipe(record);
                record.error = sanitizeLinkError(error);
                log?.warn?.(`[xiaomi] link failed id=${record.id}`);
            }
        })();
    }

    function activeLink() {
        if (!currentId) return null;
        const record = applyExpiry(records.get(currentId));
        if (!record || !LIVE_STATES.has(record.state)) return null;
        return record;
    }

    async function startLink(req, res) {
        let body = {};
        try {
            const raw = await readJsonBody(req);
            body = raw;
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, "body too large", "TOO_LARGE");
            } else {
                sendError(res, 400, "invalid body", "BAD_BODY");
            }
            return;
        }

        const method = body.method === undefined ? "password" : body.method;
        if (!LINK_METHODS.includes(method)) {
            sendError(res, 400, "method must be password or qr", "BAD_METHOD");
            return;
        }

        let engine;
        let prepared;
        try {
            engine = engineFor({ method });
            if (!engine || typeof engine.start !== "function") {
                throw new Error("engine unavailable");
            }
            prepared = typeof engine.prepare === "function" ? await engine.prepare() : {};
        } catch (error) {
            if (!res.headersSent) {
                sendError(res, 502, sanitizeLinkError(error), "XIAOMI_UNAVAILABLE");
            }
            return;
        }

        const reference = nowMs();
        // One active link: the new one cancels the old before it is created.
        if (currentId) {
            const previous = records.get(currentId);
            cancelRecord(previous);
            records.delete(currentId);
            currentId = null;
            if (previous) log?.info?.(`[xiaomi] link cancelled id=${previous.id}`);
        }
        pruneTombstones(reference);

        const record = {
            id: newLinkId(),
            method,
            // A password link is asking for credentials from the first poll; a
            // QR link waits for the owner to open loginUrl.
            state: method === "password" ? "needs_credentials" : "waiting",
            regionsDone: 0,
            regionsTotal: XIAOMI_REGIONS.length,
            deviceCount: 0,
            devices: null,
            error: null,
            captchaImage: null,
            challenge: method === "qr" && prepared && typeof prepared.loginUrl === "string"
                ? { loginUrl: prepared.loginUrl }
                : null,
            engine,
            controller: null,
            cancelled: false,
            createdAt: reference,
            expiresAtMs: reference + ttlMs,
            terminalAt: null,
        };
        records.set(record.id, record);
        currentId = record.id;
        startFlow(record);

        log?.info?.(`[xiaomi] link started id=${record.id} method=${method}`);
        const payload = {
            linkId: record.id,
            method,
            expiresAt: new Date(record.expiresAtMs).toISOString(),
        };
        if (record.challenge?.loginUrl) payload.loginUrl = record.challenge.loginUrl;
        sendJson(res, 201, payload);
    }

    function getActive(res) {
        const record = activeLink();
        if (!record) {
            sendError(res, 404, "no active link", "NOT_FOUND");
            return;
        }
        // The phone needs the loginUrl of a QR link to open it; the polling
        // status shape (GET /:id) deliberately never carries it.
        const payload = {
            ...statusOf(record),
            expiresAt: new Date(record.expiresAtMs).toISOString(),
        };
        if (record.challenge?.loginUrl) payload.loginUrl = record.challenge.loginUrl;
        sendJson(res, 200, payload);
    }

    function getStatus(res, id) {
        const record = applyExpiry(records.get(id));
        if (!record) {
            sendError(res, 404, "link not found", "NOT_FOUND");
            return;
        }
        sendJson(res, 200, statusOf(record));
    }

    function claim(res, id) {
        const record = applyExpiry(records.get(id));
        if (!record) {
            sendError(res, 404, "link not found", "NOT_FOUND");
            return;
        }
        if (record.state === "claimed" || record.state === "expired") {
            sendError(res, 410, "link is gone", "GONE");
            return;
        }
        if (record.state !== "ready") {
            sendError(res, 409, "link is not ready", "NOT_READY");
            return;
        }
        const devices = Array.isArray(record.devices) ? record.devices : [];
        // Claimed once, then wiped: the tombstone keeps only the state.
        record.devices = null;
        record.deviceCount = 0;
        record.state = "claimed";
        record.terminalAt = nowMs();
        record.challenge = null;
        record.captchaImage = null;
        try {
            record.engine?.cancel?.();
        } catch {
            /* already gone */
        }
        log?.info?.(`[xiaomi] link claimed id=${record.id}`);

        sendJson(res, 200, { devices });
    }

    function cancel(res, id) {
        const record = records.get(id);
        if (!record) {
            sendError(res, 404, "link not found", "NOT_FOUND");
            return;
        }
        cancelRecord(record);
        records.delete(id);
        if (currentId === id) currentId = null;
        log?.info?.(`[xiaomi] link cancelled id=${record.id}`);
        sendNoContent(res);
    }

    /**
     * A credential/code/captcha answer. The value goes straight into the live
     * engine's queue (and from there to its stdin or request); it is never
     * echoed, returned or stored.
     */
    async function submitAnswer(req, res, id, kind) {
        const record = applyExpiry(records.get(id));
        if (!record) {
            sendError(res, 404, "link not found", "NOT_FOUND");
            return;
        }
        if (!LIVE_STATES.has(record.state) || record.state === "ready") {
            sendError(res, 409, "link is not waiting for an answer", "NOT_WAITING");
            return;
        }

        let body;
        try {
            body = await readJsonBody(req);
        } catch (err) {
            if (err && err.code === "TOO_LARGE") {
                sendError(res, 413, "body too large", "TOO_LARGE");
            } else {
                sendError(res, 400, "invalid body", "BAD_BODY");
            }
            return;
        }

        if (kind === "credentials") {
            const username = typeof body.username === "string" ? body.username.trim() : "";
            const password = typeof body.password === "string" ? body.password : "";
            if (!username || !password) {
                sendError(res, 400, "username and password are required", "BAD_CREDENTIALS");
                return;
            }
            if (username.length > 200 || password.length > 200) {
                sendError(res, 400, "username or password too long", "BAD_CREDENTIALS");
                return;
            }
            if (typeof record.engine.submitCredentials !== "function") {
                sendError(res, 409, "this link does not take credentials", "NOT_WAITING");
                return;
            }
            record.engine.submitCredentials({ username, password });
            res.writeHead(202);
            res.end();
            return;
        }

        const code = typeof body.code === "string" ? body.code.trim() : String(body.code ?? "").trim();
        if (!code) {
            sendError(res, 400, "code is required", "BAD_CODE");
            return;
        }
        if (code.length > 64) {
            sendError(res, 400, "code too long", "BAD_CODE");
            return;
        }
        const submit = kind === "code" ? record.engine.submitCode : record.engine.submitCaptcha;
        if (typeof submit !== "function") {
            sendError(res, 409, "this link does not take that answer", "NOT_WAITING");
            return;
        }
        submit.call(record.engine, code);
        res.writeHead(202);
        res.end();
    }

    return async function handleXiaomiLinkRoute(req, res, pathname) {
        if (pathname !== PREFIX && !pathname.startsWith(PREFIX + "/")) return false;
        const parts = pathname.slice(PREFIX.length).split("/").filter(Boolean);
        if (parts.length > 2) return false;

        // Root: create a link.
        if (parts.length === 0) {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await startLink(req, res);
            return true;
        }

        // /active: the link the phone should show, if any.
        if (parts.length === 1 && parts[0] === "active") {
            if (req.method !== "GET") {
                methodNotAllowed(res, "GET");
                return true;
            }
            getActive(res);
            return true;
        }

        const id = parts[0];
        if (!LINK_ID_PATTERN.test(id)) {
            sendError(res, 404, "link not found", "NOT_FOUND");
            return true;
        }

        // /:id
        if (parts.length === 1) {
            if (req.method === "GET") {
                getStatus(res, id);
                return true;
            }
            if (req.method === "DELETE") {
                cancel(res, id);
                return true;
            }
            methodNotAllowed(res, "GET, DELETE");
            return true;
        }

        // /:id/<action>
        const action = parts[1];
        if (action === "claim") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            claim(res, id);
            return true;
        }
        if (action === "credentials" || action === "code" || action === "captcha") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            await submitAnswer(req, res, id, action);
            return true;
        }

        return false;
    };
}
