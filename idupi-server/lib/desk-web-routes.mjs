// Desk web panel (G4a): static page for /desk.
//
// Same shape and the same security boundary as lib/terminal-web-routes.mjs:
//
//   - Served BEFORE requireAuth because the static files hold no secrets, but
//     only to loopback clients. A LAN or Tailscale client gets 403, so the page
//     is never exposed off the machine.
//   - The URL path is a MAP KEY, never joined into a filesystem path, so `..`,
//     `%2e%2e` or any invented path cannot select another file.
//   - Every API call the page makes still carries the bearer token; the page
//     asks for it and keeps it in sessionStorage, never in a URL that is sent
//     to the server.
//   - Same CSP and hardening headers as the terminal page.

import { readFile } from "node:fs/promises";
import { join } from "node:path";

const PREFIX = "/desk";
const LOOPBACK_ADDRESSES = new Set(["127.0.0.1", "::1", "::ffff:127.0.0.1"]);

const CONTENT_SECURITY_POLICY = [
    "default-src 'none'",
    "script-src 'self'",
    "style-src 'self' 'unsafe-inline'",
    "connect-src 'self'",
    "img-src 'self' data:",
    "font-src 'self' data:",
    "base-uri 'none'",
    "form-action 'none'",
    "frame-ancestors 'none'",
].join("; ");

const TEXT_HTML = "text/html; charset=utf-8";
const TEXT_JAVASCRIPT = "text/javascript; charset=utf-8";
const TEXT_CSS = "text/css; charset=utf-8";
const TEXT_PLAIN = "text/plain; charset=utf-8";
const IMAGE_PNG = "image/png";

function responseHeaders(extra = {}) {
    return {
        "Cache-Control": "no-store",
        "X-Content-Type-Options": "nosniff",
        "Content-Security-Policy": CONTENT_SECURITY_POLICY,
        "Referrer-Policy": "no-referrer",
        ...extra,
    };
}

function sendText(res, status, text) {
    res.writeHead(status, responseHeaders({ "Content-Type": TEXT_PLAIN }));
    res.end(text);
}

/**
 * @param {{ webRoot: string, log?: { warn?: Function, error?: Function } }} options
 * @returns {(req: import("node:http").IncomingMessage, res: import("node:http").ServerResponse, pathname: string) => Promise<boolean>}
 */
export function createDeskWebRoutes({ webRoot, log = console } = {}) {
    const files = new Map([
        ["/desk/", { path: join(webRoot, "index.html"), type: TEXT_HTML }],
        ["/desk/app.js", { path: join(webRoot, "app.js"), type: TEXT_JAVASCRIPT }],
        ["/desk/app.css", { path: join(webRoot, "app.css"), type: TEXT_CSS }],
        ["/desk/icons.mjs", { path: join(webRoot, "icons.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/ui-state.mjs", { path: join(webRoot, "ui-state.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/theme.mjs", { path: join(webRoot, "theme.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/agent-catalog.mjs", { path: join(webRoot, "agent-catalog.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/water.mjs", { path: join(webRoot, "water.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/voice.mjs", { path: join(webRoot, "voice.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/capture.mjs", { path: join(webRoot, "capture.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/dictation.mjs", { path: join(webRoot, "dictation.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/live.mjs", { path: join(webRoot, "live.mjs"), type: TEXT_JAVASCRIPT }],
        ["/desk/idupi-mark.png", { path: join(webRoot, "idupi-mark.png"), type: IMAGE_PNG }],
    ]);

    return async function handleDeskWebRoute(req, res, pathname) {
        if (pathname !== PREFIX && !pathname.startsWith(PREFIX + "/")) {
            return false;
        }

        // Fail closed: an unknown address is not loopback.
        const remote = req.socket && req.socket.remoteAddress;
        if (!LOOPBACK_ADDRESSES.has(remote)) {
            log.warn(
                `[desk-web] refused ${req.method} ${pathname} from ${remote || "unknown"}: loopback clients only`,
            );
            sendText(res, 403, "forbidden: loopback clients only\n");
            return true;
        }

        // Canonical directory URL: relative asset paths behave predictably only
        // under /desk/.
        if (pathname === PREFIX) {
            res.writeHead(301, responseHeaders({ Location: PREFIX + "/" }));
            res.end();
            return true;
        }

        const entry = files.get(pathname);
        if (!entry) {
            sendText(res, 404, "not found\n");
            return true;
        }

        if (req.method !== "GET" && req.method !== "HEAD") {
            res.writeHead(
                405,
                responseHeaders({ "Content-Type": TEXT_PLAIN, Allow: "GET, HEAD" }),
            );
            res.end("method not allowed\n");
            return true;
        }

        let body;
        try {
            body = await readFile(entry.path);
        } catch (err) {
            log.error(
                `[desk-web] cannot read ${entry.path}: ${(err && err.code) || (err && err.message)}`,
            );
            sendText(res, 500, "internal error\n");
            return true;
        }

        res.writeHead(
            200,
            responseHeaders({
                "Content-Type": entry.type,
                "Content-Length": String(body.length),
            }),
        );
        res.end(req.method === "HEAD" ? undefined : body);
        return true;
    };
}
