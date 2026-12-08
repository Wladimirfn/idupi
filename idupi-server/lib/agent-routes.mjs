// HTTP routes for detected CLI agents (G1):
//   GET  /api/v1/agents            -> { agents: [{ id, label, command, available }] }
//   POST /api/v1/agents/redetect   -> probes PATH again and answers the fresh list
//
// Same dispatch contract as pty-routes.mjs: index.mjs calls the handler right
// after requireAuth and the handler answers true when the path is ours.

const PREFIX = "/api/v1/agents";
const REDETECT_PATH = `${PREFIX}/redetect`;

function sendJson(res, status, payload) {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(payload));
}

/**
 * @param {{ list: () => Promise<Array<object>>, redetect: () => Promise<Array<object>> }} registry
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createAgentRoutes(registry) {
    return async function handleAgentRoute(req, res, pathname) {
        if (pathname === PREFIX && req.method === "GET") {
            const agents = await registry.list();
            sendJson(res, 200, { agents });
            return true;
        }
        if (pathname === REDETECT_PATH && req.method === "POST") {
            const agents = await registry.redetect();
            sendJson(res, 200, { agents });
            return true;
        }
        return false;
    };
}
