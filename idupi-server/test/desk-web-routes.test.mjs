// Tests for the /desk static panel (G4a).
//
// Same contract as /terminal: served before the token check, but loopback
// only, whitelisted exact paths, hardening headers, and no filesystem path is
// ever derived from the request.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

import { createDeskWebRoutes } from "../lib/desk-web-routes.mjs";

const SERVER_ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const WEB_ROOT = join(SERVER_ROOT, "web", "desk");

const CSP = [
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

const silentLog = { warn() {}, error() {} };

const handle = createDeskWebRoutes({ webRoot: WEB_ROOT, log: silentLog });

async function startServer(t) {
    const server = http.createServer(async (req, res) => {
        try {
            const pathname = new URL(req.url, "http://localhost").pathname;
            if (await handle(req, res, pathname)) return;
            res.writeHead(418);
            res.end();
        } catch (err) {
            if (!res.headersSent) res.writeHead(500);
            res.end(String((err && err.message) || err));
        }
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    t.after(async () => {
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });
    return `http://127.0.0.1:${server.address().port}`;
}

function fakeExchange({ method = "GET", address = "127.0.0.1" } = {}) {
    const req = { method, socket: address === null ? null : { remoteAddress: address } };
    const res = {
        status: null,
        headers: null,
        body: "",
        ended: false,
        writeHead(status, headers) {
            res.status = status;
            res.headers = headers || {};
            return res;
        },
        end(chunk) {
            if (chunk) res.body += chunk;
            res.ended = true;
        },
    };
    return { req, res };
}

function assertSecurityHeaders(res) {
    assert.equal(res.headers["Cache-Control"], "no-store");
    assert.equal(res.headers["X-Content-Type-Options"], "nosniff");
    assert.equal(res.headers["Content-Security-Policy"], CSP);
    assert.equal(res.headers["Referrer-Policy"], "no-referrer");
}

test("serves the panel files from loopback with security headers", async (t) => {
    const base = await startServer(t);
    const cases = [
        ["/desk/", "text/html; charset=utf-8", "<main id=\"app-view\""],
        ["/desk/app.js", "text/javascript; charset=utf-8", "/api/v1/desk/turns"],
        ["/desk/app.css", "text/css; charset=utf-8", "--primary"],
    ];
    for (const [path, contentType, marker] of cases) {
        const res = await fetch(base + path);
        assert.equal(res.status, 200, path);
        assert.equal(res.headers.get("content-type"), contentType, path);
        assert.equal(res.headers.get("cache-control"), "no-store", path);
        assert.equal(res.headers.get("x-content-type-options"), "nosniff", path);
        assert.equal(res.headers.get("content-security-policy"), CSP, path);
        assert.equal(res.headers.get("referrer-policy"), "no-referrer", path);
        const body = await res.text();
        assert.ok(body.includes(marker), `${path} body must contain ${marker}`);
        assert.ok(Number(res.headers.get("content-length")) > 0, path);
    }
});

test("HEAD returns headers and no body", async (t) => {
    const base = await startServer(t);
    const res = await fetch(base + "/desk/", { method: "HEAD" });
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("content-type"), "text/html; charset=utf-8");
    assert.ok(Number(res.headers.get("content-length")) > 0);
    assert.equal(await res.text(), "");
});

test("/desk redirects to /desk/", async (t) => {
    const base = await startServer(t);
    const res = await fetch(base + "/desk", { redirect: "manual" });
    assert.equal(res.status, 301);
    assert.equal(res.headers.get("location"), "/desk/");
});

test("non-loopback clients are refused with 403 and never see the page", async () => {
    for (const address of ["192.168.1.50", "10.0.0.7", "203.0.113.9", null]) {
        const { req, res } = fakeExchange({ address });
        assert.equal(await handle(req, res, "/desk/"), true, String(address));
        assert.equal(res.status, 403, String(address));
        assertSecurityHeaders(res);
        assert.match(res.body, /loopback/);
        assert.ok(!res.body.includes("<!DOCTYPE html>"));
    }
});

test("every loopback spelling is accepted", async () => {
    for (const address of ["127.0.0.1", "::1", "::ffff:127.0.0.1"]) {
        const { req, res } = fakeExchange({ address });
        assert.equal(await handle(req, res, "/desk/"), true, address);
        assert.equal(res.status, 200, address);
        assertSecurityHeaders(res);
    }
});

test("unknown and traversal paths under /desk answer 404", async () => {
    const paths = [
        "/desk/nope.js",
        "/desk/../index.mjs",
        "/desk/%2e%2e/index.mjs",
        "/desk/..%2f..%2fidupi-server/index.mjs",
        "/desk/vendor/xterm.js",
    ];
    for (const pathname of paths) {
        const { req, res } = fakeExchange();
        assert.equal(await handle(req, res, pathname), true, pathname);
        assert.equal(res.status, 404, pathname);
        assertSecurityHeaders(res);
        assert.equal(res.body, "not found\n", pathname);
    }
});

test("non-GET/HEAD methods on a whitelisted path answer 405", async () => {
    const { req, res } = fakeExchange({ method: "POST" });
    assert.equal(await handle(req, res, "/desk/app.js"), true);
    assert.equal(res.status, 405);
    assert.equal(res.headers.Allow, "GET, HEAD");
});

test("paths outside /desk return false so the route chain continues", async () => {
    const paths = [
        "/",
        "/index.mjs",
        "/api/v1/desk",
        "/api/v1/desk/turns",
        "/deskx",
        "/desk-app.js",
    ];
    for (const pathname of paths) {
        const { req, res } = fakeExchange();
        assert.equal(await handle(req, res, pathname), false, pathname);
        assert.equal(res.status, null, `${pathname} must not be answered`);
        assert.equal(res.ended, false, pathname);
    }
});
