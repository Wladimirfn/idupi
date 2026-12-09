// Updates inbox routes (updates-inbox T1, S2/S9).
//
// The feed is served from the cached snapshot: detection, downloads, previews
// and applies all live in idu-pi. Dispatch contract mirrors
// handleDeliveryRoute: index.mjs calls the handler right after requireAuth and
// the handler answers true when the path is ours. Nothing here may run before
// the bearer token is verified upstream.

const PREFIX = "/api/v1/updates";

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

/**
 * @param {{
 *   get: () => object,
 *   refresh: () => Promise<object>,
 * }} service
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createUpdatesRoutes(service) {
    if (!service || typeof service.get !== "function" || typeof service.refresh !== "function") {
        throw new TypeError("createUpdatesRoutes requires a feed service");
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

        // The whole /api/v1/updates subtree is ours: an unknown path is a 404
        // here, never a fall-through to a route with a different prefix.
        sendError(res, 404, "updates endpoint not found", "NOT_FOUND");
        return true;
    };
}
