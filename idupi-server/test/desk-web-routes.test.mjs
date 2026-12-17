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
import { readFile } from "node:fs/promises";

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
        ["/desk/icons.mjs", "text/javascript; charset=utf-8", "createIcon"],
        ["/desk/ui-state.mjs", "text/javascript; charset=utf-8", "visualState"],
        ["/desk/theme.mjs", "text/javascript; charset=utf-8", "resolveTheme"],
        ["/desk/agent-catalog.mjs", "text/javascript; charset=utf-8", "providersWithActiveKeys"],
        ["/desk/water.mjs", "text/javascript; charset=utf-8", "createWaterAnimation"],
        ["/desk/voice.mjs", "text/javascript; charset=utf-8", "sanitizeForSpeech"],
        ["/desk/capture.mjs", "text/javascript; charset=utf-8", "normalizeSelection"],
        ["/desk/dictation.mjs", "text/javascript; charset=utf-8", "initialDictation"],
        ["/desk/live.mjs", "text/javascript; charset=utf-8", "initialLive"],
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

test("the module page only loads assets the route serves", async (t) => {
    const base = await startServer(t);
    const html = await (await fetch(base + "/desk/")).text();

    assert.match(html, /<script type="module" src="app\.js"><\/script>/);
    assert.ok(!/<script(?![^>]*\bsrc=)/i.test(html), "no inline script (CSP has no unsafe-inline for scripts)");
    assert.ok(!/<style[\s>]/i.test(html), "no inline style element");

    const assets = [...html.matchAll(/(?:src|href)="([^"]+)"/g)]
        .map((match) => match[1])
        .filter((asset) => !asset.startsWith("data:") && !asset.startsWith("http"));
    assert.ok(assets.includes("app.css"), "stylesheet is declared");
    assert.ok(assets.includes("app.js"), "module entry is declared");
    for (const asset of assets) {
        const res = await fetch(new URL(asset, base + "/desk/"));
        assert.equal(res.status, 200, asset);
    }

    const appJs = await (await fetch(base + "/desk/app.js")).text();
    const imports = [...appJs.matchAll(/\bfrom\s+"([^"]+)"/g)].map((match) => match[1]);
    assert.ok(imports.length >= 2, "app.js imports its modules");
    for (const specifier of imports) {
        assert.ok(specifier.startsWith("./"), `${specifier} must stay local`);
        const res = await fetch(new URL(specifier, base + "/desk/app.js"));
        assert.equal(res.status, 200, specifier);
    }
});

test("the ordered tab contract is present in the markup", async (t) => {
    const base = await startServer(t);
    const html = await (await fetch(base + "/desk/")).text();
    const labels = ["Chat", "Avisos", "Actualizaciones", "Proyectos", "Ajustes"];
    let cursor = -1;
    for (const label of labels) {
        const index = html.indexOf(`>${label}<`, cursor + 1);
        assert.ok(index > cursor, `${label} must follow the previous tab`);
        cursor = index;
    }
    assert.match(html, /role="tablist"/);
    assert.match(html, /role="tabpanel"/);
    assert.match(html, /aria-live="polite"/);
    assert.match(html, /id="close-window"/);
});

test("the glass shell keeps html and body transparent for the native window", async (t) => {
    const base = await startServer(t);
    const css = await (await fetch(base + "/desk/app.css")).text();
    assert.match(css, /html,\s*\n\s*body\s*\{[^}]*background:\s*transparent/);
    assert.match(css, /backdrop-filter:\s*blur\(/);
    assert.match(css, /border-radius:\s*22px/);
    assert.match(css, /-webkit-app-region:\s*drag/);
    assert.match(css, /prefers-reduced-motion/);
    assert.match(css, /\.app\[data-state="unavailable"\]/);
});

test("serves the real phone logo as a whitelisted PNG", async (t) => {
    const base = await startServer(t);
    const res = await fetch(base + "/desk/idupi-mark.png");
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("content-type"), "image/png");
    const served = Buffer.from(await res.arrayBuffer());
    const phoneLogo = await readFile(join(SERVER_ROOT, "..", "app", "src", "main", "res", "drawable-nodpi", "idupi_mark.png"));
    assert.deepEqual(served, phoneLogo, "desk must serve the exact phone asset");
    assert.deepEqual([...served.subarray(0, 8)], [137, 80, 78, 71, 13, 10, 26, 10]);
});

test("compact branded header, shared settings and canvas water are present", async (t) => {
    const base = await startServer(t);
    const html = await (await fetch(base + "/desk/")).text();
    assert.doesNotMatch(html, /TU ASISTENTE PERSONAL|Un momento de calma\.|Hay algo que necesita de ti\./);
    assert.match(html, /id="presence-title" class="sr-only" aria-live="polite"/);
    assert.ok((html.match(/class="orb-logo" src="idupi-mark\.png"/g) || []).length >= 2);
    assert.match(html, /class="brand-mark" src="idupi-mark\.png"/);
    assert.match(html, /<canvas id="water-canvas"/);
    assert.doesNotMatch(html, /class="wave wave-|class="meniscus"/);
    for (const id of ["agent-chip-model", "agent-chip-terminal", "agent-provider", "agent-model", "agent-effort", "agent-terminal", "theme-mode", "theme-preset"]) {
        assert.match(html, new RegExp(`id="${id}"`), id);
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

test("every asset the panel references is served, and app.js imports resolve", async (t) => {
    const base = await startServer(t);
    const html = await (await fetch(base + "/desk/")).text();

    const references = [...html.matchAll(/(?:src|href)="([^"]+)"/g)]
        .map((match) => match[1])
        .filter((href) => !href.startsWith("data:") && !href.startsWith("#"));
    assert.ok(references.includes("app.css"), "the page links its stylesheet");
    assert.ok(references.includes("app.js"), "the page loads its client module");
    for (const reference of references) {
        const res = await fetch(new URL(reference, base + "/desk/"));
        assert.equal(res.status, 200, reference);
    }

    const appSource = await (await fetch(base + "/desk/app.js")).text();
    const imports = [...appSource.matchAll(/from\s+"(\.[^"]+)"/g)].map((match) => match[1]);
    assert.deepEqual(imports, ["./icons.mjs", "./ui-state.mjs", "./theme.mjs", "./agent-catalog.mjs", "./water.mjs", "./voice.mjs", "./capture.mjs", "./dictation.mjs", "./live.mjs"]);
    for (const specifier of imports) {
        const res = await fetch(new URL(specifier, base + "/desk/"));
        assert.equal(res.status, 200, specifier);
        assert.equal(res.headers.get("content-type"), "text/javascript; charset=utf-8", specifier);
    }
});

test("the panel markup keeps the required ordered tabs and no inline code", async (t) => {
    const base = await startServer(t);
    const html = await (await fetch(base + "/desk/")).text();

    const labels = ["Chat", "Avisos", "Actualizaciones", "Proyectos", "Ajustes"];
    let cursor = -1;
    for (const label of labels) {
        const next = html.indexOf(`<span>${label}</span>`, cursor + 1);
        assert.ok(next > cursor, `${label} must appear in order`);
        cursor = next;
    }
    assert.equal((html.match(/role="tab"/g) || []).length, labels.length);
    assert.match(html, /role="tablist"/);
    assert.match(html, /<script type="module" src="app\.js"><\/script>/);
    assert.doesNotMatch(html, /<style[\s>]/i);
    assert.doesNotMatch(html, /<script(?![^>]*\bsrc=)[^>]*>/i);
});

test("the stylesheet keeps the transparent shell, glass and reduced-motion fallback", async (t) => {
    const base = await startServer(t);
    const css = await (await fetch(base + "/desk/app.css")).text();
    assert.match(css, /html,\s*body\s*\{[^}]*background:\s*transparent/s);
    assert.match(css, /backdrop-filter:\s*blur\(2[0-9]px\)/);
    assert.match(css, /border-radius:\s*22px/);
    assert.match(css, /-webkit-app-region:\s*drag/);
    assert.match(css, /@media\s*\(prefers-reduced-motion:\s*reduce\)/);
});

test("the native in-shell mode removes only the duplicate outer frame", async (t) => {
    const base = await startServer(t);
    const css = await (await fetch(base + "/desk/app.css")).text();
    const block = (selector) => {
        const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
        const match = css.match(new RegExp(escaped + "\\s*\\{([^}]*)\\}", "s"));
        assert.ok(match, `missing ${selector}`);
        return match[1];
    };

    assert.match(css, /html\.in-shell\s*\{[^}]*background:\s*transparent/s);
    const body = block("html.in-shell body");
    assert.match(body, /padding:\s*0;/);
    const app = block("html.in-shell .app");
    for (const declaration of [
        /max-width:\s*none;/,
        /margin:\s*0;/,
        /border:\s*0;/,
        /border-radius:\s*0;/,
        /box-shadow:\s*none;/,
        /backdrop-filter:\s*none;/,
        /-webkit-backdrop-filter:\s*none;/,
    ]) {
        assert.match(app, declaration);
    }
    // The native material can render light, so the body lays a dark tint over
    // the whole window; it stays translucent so the glass still shows through.
    const bodyAlphas = [...body.matchAll(/rgba\(.*?,\s*(0?\.\d+)\s*\)/g)].map((m) => Number(m[1]));
    assert.ok(bodyAlphas.length > 0, "the in-shell body needs a tint");
    for (const alpha of bodyAlphas) {
        assert.ok(alpha >= 0.46 && alpha <= 0.5, `in-shell body tint must stay visibly translucent: ${alpha}`);
    }
    for (const match of app.matchAll(/rgba\(.*?,\s*(0?\.\d+)\s*\)/g)) {
        assert.ok(Number(match[1]) <= 0.35, `inner app tint is too opaque: ${match[0]}`);
    }
    assert.match(block("html.in-shell .ambient"), /display:\s*none;/);
    assert.match(css, /html,\s*\n\s*body\s*\{[^}]*background:\s*transparent/);
    assert.match(css, /padding:\s*8px;/);
    assert.match(css, /border-radius:\s*22px;/);
    assert.match(css, /-webkit-app-region:\s*drag/);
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

test("app.js refocuses a turn from hashchange while the panel stays loaded", async () => {
    const source = await readFile(join(WEB_ROOT, "app.js"), "utf8");
    assert.match(source, /addEventListener\(\s*["']hashchange["']/, "hashchange listener is required");
    assert.match(source, /turnFromHash\(\)/, "listener reads the turn from the fragment");
    assert.match(source, /focusTurnWhenReady\(turnId,\s*\d+\)/, "listener focuses the finished turn");
    assert.match(source, /replaceState\(/, "fragment is cleared after it is consumed");
});
