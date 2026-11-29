// PC-assisted Xiaomi account link routes (odd/tasks/xiaomi-home.md, T9).
//
// The binding wire contract lives in the task file and this module implements
// exactly it:
//
//   POST   /api/v1/xiaomi/link             -> 201 {linkId, loginUrl, expiresAt}
//   GET    /api/v1/xiaomi/link/active      -> the active link or 404
//   GET    /api/v1/xiaomi/link/:id         -> {linkId, state, regionsDone,
//                                             regionsTotal, deviceCount, error?}
//   POST   /api/v1/xiaomi/link/:id/claim   -> {devices:[...]} once, then 410
//   DELETE /api/v1/xiaomi/link/:id         -> 204 cancel
//
// One link is active at a time; a new one cancels the old. The link and every
// token/beaconkey/ssecurity/serviceToken it produced live ONLY in this
// process's memory and are wiped on claim, expiry and cancel. Nothing is ever
// written to disk and no log line carries a token, a beaconkey, an ssecurity, a
// serviceToken, the login URL's query, a MAC or an email: logs carry states,
// ids and counts only.
//
// Dispatch mirrors the other route modules: index.mjs calls this handler after
// requireAuth and it answers true when the path is ours. Nothing here runs
// before the bearer token is verified upstream.

import { randomBytes } from "node:crypto";

import { XIAOMI_REGIONS } from "./xiaomi-cloud.mjs";

const PREFIX = "/api/v1/xiaomi/link";
const LINK_ID_PATTERN = /^xln-[0-9a-f]{12}$/;
// The QR challenge itself expires on Xiaomi's side long before this; the TTL is
// the contract's 10 minutes and starts when the link is created.
export const DEFAULT_LINK_TTL_MS = 10 * 60 * 1000;

const LIVE_STATES = new Set(["waiting", "scanning", "ready"]);
const TERMINAL_STATES = new Set(["ready", "failed", "expired", "claimed"]);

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
 *   createCloud?: () => ReturnType<import("./xiaomi-cloud.mjs").createXiaomiCloud>,
 *   now?: () => Date | number | string,
 *   ttlMs?: number,
 *   log?: { info?: Function, warn?: Function },
 * }} [options]
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createXiaomiLinkRoutes({
    createCloud,
    now = () => new Date(),
    ttlMs = DEFAULT_LINK_TTL_MS,
    log = console,
} = {}) {
    if (typeof createCloud !== "function") {
        throw new Error("createCloud is required");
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

    function cancelRecord(record) {
        if (!record) return;
        record.cancelled = true;
        try {
            record.controller?.abort();
        } catch {
            /* already aborted */
        }
        // A live record's payload is wiped the moment it is cancelled.
        record.devices = null;
        record.deviceCount = 0;
        record.challenge = null;
    }

    /** Applies the TTL to a live record; a past-due link is expired and wiped. */
    function applyExpiry(record) {
        if (!record || !LIVE_STATES.has(record.state)) return record;
        if (nowMs() < record.expiresAtMs) return record;
        record.state = "expired";
        record.terminalAt = nowMs();
        record.devices = null;
        record.deviceCount = 0;
        record.challenge = null;
        try {
            record.controller?.abort();
        } catch {
            /* already aborted */
        }
        log?.info?.(`[xiaomi] link expired id=${record.id}`);
        return record;
    }

    function statusOf(record) {
        const payload = {
            linkId: record.id,
            state: record.state,
            regionsDone: record.regionsDone,
            regionsTotal: record.regionsTotal,
            deviceCount: record.deviceCount,
        };
        if (record.state === "failed" && record.error) payload.error = record.error;
        return payload;
    }

    /** Runs the QR -> session -> scan flow for one record in the background. */
    function startFlow(record, cloud) {
        record.controller = new AbortController();
        const signal = record.controller.signal;
        (async () => {
            try {
                const session = await cloud.awaitQrLogin(record.challenge, { signal });
                if (record.cancelled) return;
                record.state = "scanning";
                log?.info?.(`[xiaomi] link scanning id=${record.id}`);

                const outcome = await cloud.fetchAllDevices(session, {
                    signal,
                    onProgress: ({ index, total }) => {
                        if (record.cancelled) return;
                        if (Number.isFinite(total)) record.regionsTotal = total;
                        if (Number.isFinite(index)) record.regionsDone = Math.min(index + 1, record.regionsTotal);
                    },
                });
                if (record.cancelled) return;

                const devices = Array.isArray(outcome && outcome.devices) ? outcome.devices : [];
                record.devices = devices.map(publicDevice);
                record.deviceCount = record.devices.length;
                record.regionsDone = record.regionsTotal;
                record.state = "ready";
                record.terminalAt = nowMs();
                log?.info?.(`[xiaomi] link ready id=${record.id} devices=${record.deviceCount}`);
            } catch (error) {
                if (record.cancelled) return;
                record.state = "failed";
                record.terminalAt = nowMs();
                record.devices = null;
                record.deviceCount = 0;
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

    async function startLink(res) {
        const cloud = createCloud();
        const challenge = await cloud.startQrLogin();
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
            state: "waiting",
            regionsDone: 0,
            regionsTotal: XIAOMI_REGIONS.length,
            deviceCount: 0,
            devices: null,
            error: null,
            challenge,
            controller: null,
            cancelled: false,
            createdAt: reference,
            expiresAtMs: reference + ttlMs,
            terminalAt: null,
        };
        records.set(record.id, record);
        currentId = record.id;
        startFlow(record, cloud);

        log?.info?.(`[xiaomi] link started id=${record.id}`);
        sendJson(res, 201, {
            linkId: record.id,
            loginUrl: challenge.loginUrl,
            expiresAt: new Date(record.expiresAtMs).toISOString(),
        });
    }

    function getActive(res) {
        const record = activeLink();
        if (!record) {
            sendError(res, 404, "no active link", "NOT_FOUND");
            return;
        }
        // The phone needs the loginUrl to open it; the polling status shape
        // (GET /:id) deliberately never carries it.
        sendJson(res, 200, {
            ...statusOf(record),
            loginUrl: record.challenge?.loginUrl ?? null,
            expiresAt: new Date(record.expiresAtMs).toISOString(),
        });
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
            // The binding contract takes no body; drain whatever a client sent
            // so the keep-alive socket is reusable for the next request.
            try {
                req.resume();
            } catch {
                /* no body */
            }
            try {
                await startLink(res);
            } catch (error) {
                if (!res.headersSent) {
                    sendError(res, 502, sanitizeLinkError(error), "XIAOMI_UNAVAILABLE");
                }
            }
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

        // /:id/claim
        if (parts[1] === "claim") {
            if (req.method !== "POST") {
                methodNotAllowed(res, "POST");
                return true;
            }
            claim(res, id);
            return true;
        }

        return false;
    };
}
