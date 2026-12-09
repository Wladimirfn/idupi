// Updates inbox routes (updates-inbox T1/T2, S2/S3/S9).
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

import { IDUPI_CLI_ERROR_CODES } from "./idupi-cli.mjs";
import { createUpdatesContent } from "./updates-summary.mjs";

const PREFIX = "/api/v1/updates";
const MAX_ERROR_CHARS = 300;

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

/** Decodes one path segment; null when the encoding is malformed. */
function decodeId(raw) {
    try {
        return decodeURIComponent(raw);
    } catch {
        return null;
    }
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
 *   log?: { warn?: Function },
 * }} [options]
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createUpdatesRoutes(service, {
    cli,
    runner = null,
    getConfig,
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
