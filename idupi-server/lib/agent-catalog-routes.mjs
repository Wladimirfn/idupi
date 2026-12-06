// ============================================================================
// idupi-server/lib/agent-catalog-routes.mjs
//
// HTTP surface for the per-agent provider/model/effort catalog.
//
//   GET /api/v1/agent-catalog           every agent, current catalogRevision
//   GET /api/v1/agent-catalog/{agent}  one agent (claude, opencode, pi, codex,
//                                      gemini, qwen, cmdc)
//
// Mounted after `requireAuth` in index.mjs, like every other /api/v1 route.
// Reads are stale-while-revalidate: a stale catalog answers immediately and
// refreshes in the background. Unknown agents answer 404.
// ============================================================================

export const AGENT_CATALOG_PREFIX = "/api/v1/agent-catalog";

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

function sendError(res, status, message, code) {
    sendJson(res, status, { error: message, code });
}

function methodNotAllowed(res) {
    res.writeHead(405, { "Content-Type": "application/json", "Allow": "GET" });
    res.end(JSON.stringify({ error: "method not allowed", code: "METHOD_NOT_ALLOWED" }));
}

/**
 * @param {{
 *   catalog: {
 *     getSnapshot: Function,
 *     getAgent: Function,
 *     getRevision?: Function,
 *   },
 *   log?: { warn?: Function },
 * }} options
 */
export function createAgentCatalogRoutes({ catalog, log = console } = {}) {
    if (!catalog || typeof catalog.getSnapshot !== "function" || typeof catalog.getAgent !== "function") {
        throw new Error("catalog is required");
    }

    function handleAgentCatalogRoute(req, res, pathname) {
        if (pathname !== AGENT_CATALOG_PREFIX && !pathname.startsWith(AGENT_CATALOG_PREFIX + "/")) {
            return false;
        }
        if (req.method !== "GET") {
            methodNotAllowed(res);
            return true;
        }

        try {
            if (pathname === AGENT_CATALOG_PREFIX || pathname === AGENT_CATALOG_PREFIX + "/") {
                sendJson(res, 200, catalog.getSnapshot());
                return true;
            }

            const raw = pathname.slice(AGENT_CATALOG_PREFIX.length + 1);
            if (raw.length === 0 || raw.includes("/")) {
                sendError(res, 404, "unknown agent", "NOT_FOUND");
                return true;
            }

            let agentId;
            try {
                agentId = decodeURIComponent(raw);
            } catch {
                sendError(res, 400, "invalid agent id", "BAD_REQUEST");
                return true;
            }

            const agent = catalog.getAgent(agentId);
            if (!agent) {
                sendError(res, 404, "unknown agent", "NOT_FOUND");
                return true;
            }
            const catalogRevision = typeof catalog.getRevision === "function"
                ? catalog.getRevision()
                : catalog.getSnapshot().catalogRevision ?? 0;
            sendJson(res, 200, { catalogRevision, agent });
            return true;
        } catch (err) {
            log?.warn?.(`[agent-catalog] route failed kind=${err?.code || err?.name || "unknown"}`);
            sendError(res, 500, "catalog unavailable", "INTERNAL");
            return true;
        }
    }

    return handleAgentCatalogRoute;
}
