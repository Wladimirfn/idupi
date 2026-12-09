// Updates inbox routes (updates-inbox T1/T2/T3, S2/S3/S4/S5/S9).
//
// The feed is served from the cached snapshot: detection, downloads, previews
// and applies all live in idu-pi. Dispatch contract mirrors
// handleDeliveryRoute: index.mjs calls the handler right after requireAuth and
// the handler answers true when the path is ours. Nothing here may run before
// the bearer token is verified upstream.
//
// T2 adds the two derived views of one feed item:
//   GET  /api/v1/updates/:id/notes    cached idu-pi release notes
//   POST /api/v1/updates/:id/summary  starts (or reuses) one agent summary
//   GET  /api/v1/updates/:id/summary  reports none|pending|ready|failed
// Item ids contain ':', '/' and '@' (npm:@scope/pkg, winget:Vendor.Tool), so
// the id is URL-decoded before it is matched against the current feed.
//
// T3 adds the apply job (installs take minutes, so they are async) and the
// auto-update setting:
//   POST /api/v1/updates/apply                 {ids} -> 202 {jobId}
//   GET  /api/v1/updates/jobs/:jobId           -> 200 job
//   POST /api/v1/updates/jobs/:jobId/confirm   {ids} -> 200 job
//   GET  /api/v1/updates/settings              -> {autoUpdate}
//   PUT  /api/v1/updates/settings              {autoUpdate} -> 200 settings
// `apply` answers 409 UPDATES_ALREADY_ACTIVE for an id a live job still handles
// and 429 UPDATES_TOO_MANY_JOBS when MAX_UNRESOLVED_JOBS jobs are open.
// The body only ever carries ids: the argv that runs comes from the feed item
// the job looked up, never from the request.

import { IDUPI_CLI_ERROR_CODES } from "./idupi-cli.mjs";
import { createUpdatesContent } from "./updates-summary.mjs";

const PREFIX = "/api/v1/updates";
const MAX_ERROR_CHARS = 300;
const MAX_JSON_BYTES = 64 * 1024;
const MAX_APPLY_IDS = 50;

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

function typedError(code, message) {
    const err = new Error(message);
    err.code = code;
    return err;
}

/** Decodes one path segment; null when the encoding is malformed. */
function decodeId(raw) {
    try {
        return decodeURIComponent(raw);
    } catch {
        return null;
    }
}

/** Reads a JSON object body, rejecting as soon as the byte cap is crossed. */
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

/**
 * @param {{
 *   get: () => object,
 *   refresh: () => Promise<object>,
 * }} service
 * @param {{
 *   cli?: { runJson: (args: string[], options?: { timeoutMs?: number }) => Promise<object> },
 *   runner?: { runPrompt: (config: object, prompt: string) => Promise<string> },
 *   getConfig?: () => object,
 *   jobs?: {
 *     start: (input: { ids: string[], origin?: string }) => object,
 *     confirm: (jobId: string, ids: string[]) => object,
 *     get: (jobId: string) => object | null,
 *     list: () => object[],
 *   } | null,
 *   settings?: { load: () => object, save: (settings: object) => object } | null,
 *   log?: { warn?: Function },
 * }} [options]
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createUpdatesRoutes(service, {
    cli,
    runner = null,
    getConfig,
    jobs = null,
    settings = null,
    log = console,
} = {}) {
    if (!service || typeof service.get !== "function" || typeof service.refresh !== "function") {
        throw new TypeError("createUpdatesRoutes requires a feed service");
    }

    const content = cli && typeof cli.runJson === "function"
        ? createUpdatesContent({ cli, runner, getConfig, log })
        : null;

    /** The current feed item for [id], or null when it left the feed. */
    function findItem(id) {
        const feed = service.get();
        const items = Array.isArray(feed?.items) ? feed.items : [];
        return items.find((item) => item && item.id === id) ?? null;
    }

    async function handleNotes(res, item) {
        try {
            const notes = await content.fetchNotes(item);
            sendJson(res, 200, {
                id: notes.id,
                url: notes.url,
                releases: notes.releases,
            });
        } catch (err) {
            const code = IDUPI_CLI_ERROR_CODES.has(err?.code) || err?.code === "UPDATES_BAD_NOTES"
                ? err.code
                : "UPDATES_NOTES_FAILED";
            const message = String(err?.message || "idu-pi notes failed").slice(0, MAX_ERROR_CHARS);
            sendError(res, 502, message, code);
        }
    }

    /**
     * Reads the `{ids}` body of apply/confirm. Answers the error itself and
     * returns null when the body is not 1..50 non-empty strings.
     */
    async function readIdsBody(req, res) {
        let body;
        try {
            body = await readJsonBody(req, MAX_JSON_BYTES);
        } catch (err) {
            if (err?.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
                return null;
            }
            sendError(res, 400, "invalid JSON body", "UPDATES_BAD_REQUEST");
            return null;
        }
        if (!body || typeof body !== "object" || Array.isArray(body)) {
            sendError(res, 400, "body must be a JSON object", "UPDATES_BAD_REQUEST");
            return null;
        }
        const raw = body.ids;
        if (!Array.isArray(raw) || raw.length < 1 || raw.length > MAX_APPLY_IDS) {
            sendError(
                res,
                400,
                `ids must be an array of 1 to ${MAX_APPLY_IDS} ids`,
                "UPDATES_BAD_REQUEST",
            );
            return null;
        }
        const ids = [];
        for (const id of raw) {
            if (typeof id !== "string" || id.length === 0) {
                sendError(res, 400, "ids must be non-empty strings", "UPDATES_BAD_REQUEST");
                return null;
            }
            if (!ids.includes(id)) ids.push(id);
        }
        return ids;
    }

    async function postApply(req, res) {
        if (!jobs) {
            sendError(res, 503, "updates jobs are not configured", "UPDATES_UNAVAILABLE");
            return;
        }
        const ids = await readIdsBody(req, res);
        if (ids === null) return;
        try {
            const job = jobs.start({ ids, origin: "owner" });
            sendJson(res, 202, { jobId: job.id });
        } catch (err) {
            if (err?.code === "UPDATE_NOT_FOUND") {
                sendError(res, 404, "update not found in the current feed", "UPDATE_NOT_FOUND");
                return;
            }
            if (err?.code === "UPDATES_BAD_REQUEST") {
                sendError(res, 400, err.message, "UPDATES_BAD_REQUEST");
                return;
            }
            if (err?.code === "UPDATES_ALREADY_ACTIVE") {
                sendError(res, 409, err.message, "UPDATES_ALREADY_ACTIVE");
                return;
            }
            if (err?.code === "UPDATES_TOO_MANY_JOBS") {
                sendError(res, 429, err.message, "UPDATES_TOO_MANY_JOBS");
                return;
            }
            sendError(res, 500, "could not start the update job", "UPDATES_JOB_FAILED");
        }
    }

    async function putSettings(req, res) {
        if (!settings) {
            sendError(res, 503, "updates settings are not configured", "UPDATES_UNAVAILABLE");
            return;
        }
        let body;
        try {
            body = await readJsonBody(req, MAX_JSON_BYTES);
        } catch (err) {
            if (err?.code === "TOO_LARGE") {
                sendError(res, 413, err.message, "TOO_LARGE");
                return;
            }
            sendError(res, 400, "invalid JSON body", "UPDATES_BAD_REQUEST");
            return;
        }
        if (!body || typeof body !== "object" || Array.isArray(body) ||
            typeof body.autoUpdate !== "boolean") {
            sendError(res, 400, "autoUpdate must be a boolean", "UPDATES_BAD_REQUEST");
            return;
        }
        try {
            sendJson(res, 200, settings.save({ autoUpdate: body.autoUpdate }));
        } catch {
            sendError(res, 500, "could not save the updates settings", "UPDATES_SETTINGS_FAILED");
        }
    }

    return async function handleUpdatesRoute(req, res, pathname) {
        if (pathname !== PREFIX && !pathname.startsWith(PREFIX + "/")) {
            return false;
        }
        const parts = pathname.slice(PREFIX.length).split("/").filter(Boolean);

        // Collection: the cached feed.
        if (parts.length === 0 && req.method === "GET") {
            sendJson(res, 200, service.get());
            return true;
        }

        // On-demand refresh: single-flight inside the service, and a failed
        // idu-pi run still answers 200 with `error` filled and the last good
        // items untouched.
        if (parts.length === 1 && parts[0] === "refresh" && req.method === "POST") {
            try {
                await service.refresh();
            } catch {
                sendError(res, 500, "failed to refresh the updates feed", "INTERNAL");
                return true;
            }
            sendJson(res, 200, service.get());
            return true;
        }

        // One apply job for one or several feed ids (S4). Installs take
        // minutes, so the request only starts the job.
        if (parts.length === 1 && parts[0] === "apply" && req.method === "POST") {
            await postApply(req, res);
            return true;
        }

        // Auto-update setting (S5).
        if (parts.length === 1 && parts[0] === "settings") {
            if (!settings) {
                sendError(res, 503, "updates settings are not configured", "UPDATES_UNAVAILABLE");
                return true;
            }
            if (req.method === "GET") {
                sendJson(res, 200, settings.load());
                return true;
            }
            if (req.method === "PUT") {
                await putSettings(req, res);
                return true;
            }
        }

        // Job status and owner confirmation of `review` items.
        if (parts[0] === "jobs") {
            if (parts.length === 2 && req.method === "GET") {
                const job = jobs ? jobs.get(parts[1]) : null;
                if (!job) {
                    sendError(res, 404, "update job not found", "UPDATES_JOB_NOT_FOUND");
                    return true;
                }
                sendJson(res, 200, job);
                return true;
            }
            if (parts.length === 3 && parts[2] === "confirm" && req.method === "POST") {
                if (!jobs) {
                    sendError(res, 503, "updates jobs are not configured", "UPDATES_UNAVAILABLE");
                    return true;
                }
                const ids = await readIdsBody(req, res);
                if (ids === null) return true;
                try {
                    sendJson(res, 200, jobs.confirm(parts[1], ids));
                } catch (err) {
                    if (err?.code === "UPDATE_JOB_NOT_FOUND") {
                        sendError(res, 404, "update job not found", "UPDATES_JOB_NOT_FOUND");
                        return true;
                    }
                    if (err?.code === "UPDATES_NOT_AWAITING") {
                        sendError(
                            res,
                            409,
                            "the requested items are not awaiting confirmation",
                            "UPDATES_NOT_AWAITING",
                        );
                        return true;
                    }
                    sendError(res, 500, "could not confirm the update job", "UPDATES_JOB_FAILED");
                }
                return true;
            }
        }

        // Per-item views. The id is every segment before the action, decoded:
        // clients percent-encode ':' '/' '@', but an unencoded id still works
        // because the segments are joined back before decoding.
        if (parts.length >= 2) {
            const action = parts[parts.length - 1];
            if (action === "notes" || action === "summary") {
                const id = decodeId(parts.slice(0, -1).join("/"));
                const item = id === null ? null : findItem(id);
                if (!item) {
                    sendError(res, 404, "update not found in the current feed", "UPDATE_NOT_FOUND");
                    return true;
                }
                if (!content) {
                    sendError(res, 503, "updates notes are not configured", "UPDATES_UNAVAILABLE");
                    return true;
                }

                if (action === "notes" && req.method === "GET") {
                    await handleNotes(res, item);
                    return true;
                }
                if (action === "summary" && req.method === "GET") {
                    sendJson(res, 200, content.getSummary(item));
                    return true;
                }
                if (action === "summary" && req.method === "POST") {
                    const { record } = content.startSummary(item);
                    sendJson(res, record.status === "ready" ? 200 : 202, record.status === "ready"
                        ? record
                        : { status: "pending" });
                    return true;
                }
                // Wrong method on a known endpoint: fall through to the 404.
            }
        }

        // The whole /api/v1/updates subtree is ours: an unknown path is a 404
        // here, never a fall-through to a route with a different prefix.
        sendError(res, 404, "updates endpoint not found", "NOT_FOUND");
        return true;
    };
}
