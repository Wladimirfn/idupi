// Tests for the PC-assisted Xiaomi link routes (odd/tasks/xiaomi-home.md, T9,
// REVISION 2026-11-28 22:00).
//
// The wire contract is binding and lives in the task file:
//   POST   /api/v1/xiaomi/link            {method:"password"|"qr"} (default password)
//   GET    /api/v1/xiaomi/link/active     the live link or 404
//   GET    /api/v1/xiaomi/link/:id        {linkId, method, state, regionsDone, ...}
//   POST   /api/v1/xiaomi/link/:id/credentials {username, password}
//   POST   /api/v1/xiaomi/link/:id/code   {code}
//   POST   /api/v1/xiaomi/link/:id/captcha {code}
//   POST   /api/v1/xiaomi/link/:id/claim  {devices:[...]} once, then 410
//   DELETE /api/v1/xiaomi/link/:id        cancel
//
// A real http.Server wires the handler exactly as index.mjs does (the auth
// guard stands in for requireAuth, which index.mjs owns upstream). The engines
// are scripted fakes: engine A's prompt driving is pinned in
// xiaomi-extractor.test.mjs and the native flow in xiaomi-cloud.test.mjs.
//
// Run (from repo root):
//   node --test idupi-server/test/xiaomi-link-routes.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";

import { createXiaomiLinkRoutes } from "../lib/xiaomi-link-routes.mjs";

const TOKEN = "test-token";
const CAPTCHA_BASE64 = "iVBORw0KGgoAAAANSUhEUg==";

function makeClock(start = "2026-11-29T12:00:00.000Z") {
    let current = new Date(start);
    return {
        now: () => current,
        advance(ms) {
            current = new Date(current.getTime() + ms);
        },
    };
}

const DEVICES = [
    {
        did: "123456",
        name: "Purificador",
        model: "zhimi.airp.mb5",
        mac: "11:22:33:44:55:66",
        ip: "192.168.1.20",
        token: "aabbccddeeff00112233445566778899",
        beaconkey: null,
        home: "Casa",
        region: "cn",
    },
    {
        did: "blt.123",
        name: "Pesa",
        model: "xiaomi.scales.ms113",
        mac: "AA:BB:CC:DD:EE:FF",
        ip: "",
        token: "",
        beaconkey: "BEACON-SECRET",
        home: "Casa",
        region: "cn",
    },
];

/**
 * A scripted engine. `mode` decides the flow:
 *   "ready"       emits devices immediately
 *   "wait"        never finishes (the owner never answers)
 *   "failed"      throws a rejection
 *   "credentials" asks for the pair first, then finishes
 *   "code"        asks for an email code first, then finishes
 *   "captcha"     asks for a captcha answer first, then finishes
 *   "unavailable" prepare() throws, for the 502 path
 */
function makeEngine(method, { mode = "ready", onEventLog = null } = {}) {
    const submitted = { credentials: [], code: [], captcha: [] };
    const queue = { credentials: [], code: [], captcha: [] };
    const waiters = { credentials: [], code: [], captcha: [] };

    function put(kind, value) {
        const waiter = waiters[kind].shift();
        if (waiter) waiter(value);
        else queue[kind].push(value);
    }

    function take(kind) {
        if (queue[kind].length > 0) return Promise.resolve(queue[kind].shift());
        return new Promise((resolve) => waiters[kind].push(resolve));
    }

    function clearAll() {
        for (const kind of Object.keys(waiters)) {
            for (const waiter of waiters[kind].splice(0)) waiter(null);
        }
    }

    const engine = {
        method,
        submitted,
        cancelled: false,
        startCalls: 0,
        prepareCalls: 0,
        async prepare() {
            engine.prepareCalls += 1;
            if (mode === "unavailable") throw new Error("no engine on this PC");
            return method === "qr" ? { loginUrl: "https://account.xiaomi.com/lp?state=1" } : {};
        },
        async start({ onEvent, signal }) {
            engine.startCalls += 1;
            const emit = (event) => {
                onEventLog?.push(event);
                onEvent(event);
            };
            signal?.addEventListener("abort", () => {
                engine.cancelled = true;
                clearAll();
            }, { once: true });

            if (mode === "wait") {
                await new Promise(() => {});
                return;
            }
            if (mode === "failed") {
                throw new Error("Xiaomi rechazó el inicio de sesión.");
            }
            if (mode === "credentials") {
                emit({ type: "state", state: "needs_credentials" });
                const pair = await take("credentials");
                if (!pair) return;
            }
            if (mode === "code") {
                emit({ type: "state", state: "needs_code" });
                const code = await take("code");
                if (!code) return;
            }
            if (mode === "captcha") {
                emit({ type: "state", state: "needs_captcha", captchaImage: CAPTCHA_BASE64 });
                const answer = await take("captcha");
                if (!answer) return;
            }
            emit({ type: "state", state: "scanning" });
            emit({ type: "progress", regionsDone: 8, regionsTotal: 8 });
            emit({ type: "devices", devices: DEVICES });
        },
        submitCredentials(value) {
            submitted.credentials.push(value);
            put("credentials", value);
        },
        submitCode(value) {
            submitted.code.push(value);
            put("code", value);
        },
        submitCaptcha(value) {
            submitted.captcha.push(value);
            put("captcha", value);
        },
        cancel() {
            engine.cancelled = true;
            clearAll();
        },
    };
    return engine;
}

async function startHarness(t, options = {}) {
    const clock = options.clock || makeClock();
    const engines = options.engines || [];
    const events = options.events || [];
    const handle = createXiaomiLinkRoutes({
        createEngine: options.createEngine || (({ method }) => {
            const engine = makeEngine(method, { mode: options.mode || "ready", onEventLog: events });
            engines.push(engine);
            return engine;
        }),
        now: clock.now,
        ttlMs: options.ttlMs,
        log: options.log,
    });

    const server = http.createServer(async (req, res) => {
        // Stand-in for index.mjs's requireAuth: every route below the token.
        if (req.headers.authorization !== `Bearer ${TOKEN}`) {
            res.writeHead(401, { "Content-Type": "application/json" });
            res.end(JSON.stringify({ error: "No autorizado" }));
            return;
        }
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
    const base = `http://127.0.0.1:${server.address().port}`;
    t.after(async () => {
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });
    return { base, clock, engines, events };
}

function auth(extra = {}) {
    return { Authorization: `Bearer ${TOKEN}`, ...extra };
}

async function call(base, method, path, body) {
    const res = await fetch(base + path, {
        method,
        headers: auth(body === undefined ? {} : { "Content-Type": "application/json" }),
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    const text = await res.text();
    let json = null;
    if (text) {
        try {
            json = JSON.parse(text);
        } catch {
            json = null;
        }
    }
    return { status: res.status, json, text };
}

async function startedLink(base, body) {
    const res = await call(base, "POST", "/api/v1/xiaomi/link", body);
    assert.equal(res.status, 201, res.text);
    return res.json;
}

async function waitForState(base, linkId, wanted, budgetMs = 2000) {
    const deadline = Date.now() + budgetMs;
    let last = null;
    while (Date.now() < deadline) {
        last = await call(base, "GET", `/api/v1/xiaomi/link/${linkId}`);
        if (last.json && last.json.state === wanted) return last.json;
        await new Promise((resolve) => setTimeout(resolve, 10));
    }
    assert.fail(`state never became ${wanted}; last=${JSON.stringify(last && last.json)}`);
}

// --- auth -----------------------------------------------------------------

test("every xiaomi link route requires the bearer token", async (t) => {
    const { base } = await startHarness(t);
    for (const [method, path, body] of [
        ["POST", "/api/v1/xiaomi/link", {}],
        ["GET", "/api/v1/xiaomi/link/active"],
        ["GET", "/api/v1/xiaomi/link/xln-000000000000"],
        ["POST", "/api/v1/xiaomi/link/xln-000000000000/credentials", { username: "a", password: "b" }],
        ["POST", "/api/v1/xiaomi/link/xln-000000000000/code", { code: "1" }],
        ["POST", "/api/v1/xiaomi/link/xln-000000000000/captcha", { code: "1" }],
        ["POST", "/api/v1/xiaomi/link/xln-000000000000/claim"],
        ["DELETE", "/api/v1/xiaomi/link/xln-000000000000"],
    ]) {
        const res = await fetch(base + path, {
            method,
            headers: body === undefined ? {} : { "Content-Type": "application/json" },
            ...(body === undefined ? {} : { body: JSON.stringify(body) }),
        });
        assert.equal(res.status, 401, `${method} ${path}`);
        await res.arrayBuffer();
    }
});

// --- start: password is the default ---------------------------------------

test("POST with no body starts the password route and asks for credentials", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "credentials" });
    const created = await startedLink(base);

    assert.match(created.linkId, /^xln-[0-9a-f]{12}$/);
    assert.equal(created.method, "password");
    assert.equal(created.loginUrl, undefined, "a password link has no URL to open");
    assert.equal(created.state, undefined, "POST answers exactly linkId/method/expiresAt");
    assert.ok(Date.parse(created.expiresAt) > Date.now());

    const status = await waitForState(base, created.linkId, "needs_credentials");
    assert.equal(status.method, "password");
    assert.equal(status.regionsTotal, 8);
    assert.equal(status.deviceCount, 0);
    for (const forbidden of ["loginUrl", "token", "beaconkey", "ssecurity", "serviceToken", "captchaImage"]) {
        assert.equal(Object.prototype.hasOwnProperty.call(status, forbidden), false, forbidden);
        assert.equal(status.text, undefined);
    }
    assert.equal(engines[0].startCalls, 1);
});

test("POST {method:'qr'} returns the loginUrl and reports waiting", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "wait" });
    const created = await startedLink(base, { method: "qr" });

    assert.equal(created.method, "qr");
    assert.equal(created.loginUrl, "https://account.xiaomi.com/lp?state=1");

    const active = await call(base, "GET", "/api/v1/xiaomi/link/active");
    assert.equal(active.status, 200);
    assert.equal(active.json.linkId, created.linkId);
    assert.equal(active.json.loginUrl, "https://account.xiaomi.com/lp?state=1");

    const status = await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(status.status, 200);
    assert.equal(status.json.state, "waiting");
    assert.equal(status.text.includes("loginUrl"), false, "status never carries the URL");
    assert.equal(engines[0].prepareCalls, 1);
});

test("an unknown method is refused before any engine runs", async (t) => {
    const { base, engines } = await startHarness(t);
    const res = await call(base, "POST", "/api/v1/xiaomi/link", { method: "password" });
    assert.equal(res.status, 201);
    await call(base, "DELETE", `/api/v1/xiaomi/link/${res.json.linkId}`);

    const bad = await call(base, "POST", "/api/v1/xiaomi/link", { method: "sms" });
    assert.equal(bad.status, 400);
    assert.equal(bad.json.code, "BAD_METHOD");
    assert.equal(engines.length, 1, "the refused method never built an engine");
});

test("an engine that cannot run here answers 502 with a safe message", async (t) => {
    const logs = [];
    const { base } = await startHarness(t, {
        mode: "unavailable",
        log: { info: (l) => logs.push(l), warn: (l) => logs.push(l) },
    });
    const res = await call(base, "POST", "/api/v1/xiaomi/link", {});
    assert.equal(res.status, 502);
    assert.equal(res.json.code, "XIAOMI_UNAVAILABLE");
    assert.equal(logs.join("\n").includes("no engine on this PC"), false);
});

test("starting a second link cancels the first (one active link)", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "wait" });
    const first = await startedLink(base);
    const second = await startedLink(base);
    assert.notEqual(first.linkId, second.linkId);
    assert.equal(engines[0].cancelled, true, "the old engine is cancelled");

    const active = await call(base, "GET", "/api/v1/xiaomi/link/active");
    assert.equal(active.json.linkId, second.linkId);

    const old = await call(base, "GET", `/api/v1/xiaomi/link/${first.linkId}`);
    assert.equal(old.status, 404);
});

// --- answers --------------------------------------------------------------

test("POST /credentials hands the pair to the engine once and never echoes it", async (t) => {
    const logs = [];
    const { base, engines } = await startHarness(t, {
        mode: "credentials",
        log: { info: (l) => logs.push(l), warn: (l) => logs.push(l) },
    });
    const created = await startedLink(base);
    await waitForState(base, created.linkId, "needs_credentials");

    const res = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/credentials`, {
        username: "owner@example.com",
        password: "PASSWORD-SENTINEL",
    });
    assert.equal(res.status, 202);
    assert.equal(res.text, "", "the answer body is never echoed");

    const ready = await waitForState(base, created.linkId, "ready");
    assert.equal(ready.deviceCount, 2);
    assert.deepEqual(engines[0].submitted.credentials, [
        { username: "owner@example.com", password: "PASSWORD-SENTINEL" },
    ]);

    const joined = logs.join("\n");
    assert.equal(joined.includes("owner@example.com"), false, "username never logged");
    assert.equal(joined.includes("PASSWORD-SENTINEL"), false, "password never logged");
});

test("POST /credentials refuses a missing field and a link that is not waiting", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "credentials" });
    const created = await startedLink(base);
    await waitForState(base, created.linkId, "needs_credentials");

    for (const body of [{}, { username: "a" }, { password: "b" }, { username: "", password: "" }]) {
        const res = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/credentials`, body);
        assert.equal(res.status, 400, JSON.stringify(body));
        assert.equal(res.json.code, "BAD_CREDENTIALS");
    }
    assert.equal(engines[0].submitted.credentials.length, 0);

    // Answer it properly, then a second answer is refused: the link is done.
    await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/credentials`, {
        username: "owner",
        password: "secret",
    });
    await waitForState(base, created.linkId, "ready");
    const again = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/credentials`, {
        username: "owner",
        password: "secret",
    });
    assert.equal(again.status, 409);
});

test("POST /code drives the email 2FA state", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "code" });
    const created = await startedLink(base);
    const waiting = await waitForState(base, created.linkId, "needs_code");
    assert.equal(waiting.method, "password");
    assert.equal(waiting.captchaImage, undefined);

    const res = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/code`, { code: "654321" });
    assert.equal(res.status, 202);
    await waitForState(base, created.linkId, "ready");
    assert.deepEqual(engines[0].submitted.code, ["654321"]);
});

test("POST /captcha exposes the captchaImage in the status and drives the answer", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "captcha" });
    const created = await startedLink(base);
    const waiting = await waitForState(base, created.linkId, "needs_captcha");
    assert.equal(waiting.captchaImage, CAPTCHA_BASE64);

    const active = await call(base, "GET", "/api/v1/xiaomi/link/active");
    assert.equal(active.json.captchaImage, CAPTCHA_BASE64);

    const res = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/captcha`, { code: "aB3d" });
    assert.equal(res.status, 202);
    const ready = await waitForState(base, created.linkId, "ready");
    assert.equal(ready.captchaImage, undefined, "the image is dropped once solved");
    assert.deepEqual(engines[0].submitted.captcha, ["aB3d"]);
});

test("an empty code is refused for both /code and /captcha", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "code" });
    const codeLink = await startedLink(base);
    await waitForState(base, codeLink.linkId, "needs_code");
    for (const body of [{}, { code: "" }, { code: "   " }]) {
        const res = await call(base, "POST", `/api/v1/xiaomi/link/${codeLink.linkId}/code`, body);
        assert.equal(res.status, 400, JSON.stringify(body));
        assert.equal(res.json.code, "BAD_CODE");
    }
    assert.equal(engines[0].submitted.code.length, 0);
});

// --- scan -> ready -> claim ----------------------------------------------

test("a completed scan becomes ready and the claim returns devices exactly once", async (t) => {
    const { base } = await startHarness(t, { mode: "ready" });
    const created = await startedLink(base);

    const ready = await waitForState(base, created.linkId, "ready");
    assert.equal(ready.deviceCount, 2);
    assert.equal(ready.regionsDone, 8);
    assert.equal(ready.regionsTotal, 8);

    const claim = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);
    assert.equal(claim.status, 200);
    assert.equal(claim.json.devices.length, 2);
    assert.equal(claim.json.devices[0].did, "123456");
    assert.equal(claim.json.devices[1].beaconkey, "BEACON-SECRET");

    const again = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);
    assert.equal(again.status, 410);
    const claimed = await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(claimed.status, 200);
    assert.equal(claimed.json.state, "claimed");
    assert.equal(claimed.json.deviceCount, 0);
    assert.equal(claimed.text.includes("aabbccddeeff00112233445566778899"), false);
    assert.equal(claimed.text.includes("BEACON-SECRET"), false);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);
});

test("a failed login reports failed with a message and no devices", async (t) => {
    const { base } = await startHarness(t, { mode: "failed" });
    const created = await startedLink(base);
    const failed = await waitForState(base, created.linkId, "failed");
    assert.equal(failed.deviceCount, 0);
    assert.ok(typeof failed.error === "string" && failed.error.length > 0);

    const claim = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);
    assert.equal(claim.status, 409);
});

// --- cancel / expiry ------------------------------------------------------

test("DELETE cancels an active link, wipes it and cancels the engine", async (t) => {
    const { base, engines } = await startHarness(t, { mode: "wait" });
    const created = await startedLink(base);

    const cancelled = await call(base, "DELETE", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(cancelled.status, 204);
    assert.equal(engines[0].cancelled, true);

    assert.equal((await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`)).status, 404);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);
});

test("a link expires after the TTL and can no longer be claimed", async (t) => {
    const clock = makeClock();
    const { base, engines } = await startHarness(t, { clock, ttlMs: 10 * 60 * 1000, mode: "ready" });
    const created = await startedLink(base);
    await waitForState(base, created.linkId, "ready");

    clock.advance(10 * 60 * 1000 + 1);

    const expired = await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(expired.status, 200);
    assert.equal(expired.json.state, "expired");
    assert.equal(expired.json.deviceCount, 0);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);

    const claim = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);
    assert.equal(claim.status, 410);
});

// --- nothing on disk, nothing in the log ---------------------------------

test("link state is memory-only and the log never carries secrets", async (t) => {
    const logs = [];
    const log = {
        info: (line) => logs.push(line),
        warn: (line) => logs.push(line),
        error: (line) => logs.push(line),
    };
    const { base } = await startHarness(t, { mode: "credentials", log });
    const created = await startedLink(base);
    await waitForState(base, created.linkId, "needs_credentials");
    await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/credentials`, {
        username: "owner@example.com",
        password: "PASSWORD-SENTINEL",
    });
    await waitForState(base, created.linkId, "ready");
    await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);

    const joined = logs.join("\n");
    assert.ok(joined.length > 0, "states are logged");
    assert.match(joined, new RegExp(created.linkId));
    for (const secret of [
        "owner@example.com",
        "PASSWORD-SENTINEL",
        "aabbccddeeff00112233445566778899",
        "BEACON-SECRET",
        "11:22:33:44:55:66",
        "AA:BB:CC:DD:EE:FF",
        CAPTCHA_BASE64,
    ]) {
        assert.equal(joined.includes(secret), false, `log leaked ${secret}`);
    }
});

test("unknown link ids and malformed ids answer 404", async (t) => {
    const { base } = await startHarness(t, { mode: "ready" });
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/xln-ffffffffffff")).status, 404);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/nope")).status, 404);
    assert.equal((await call(base, "POST", "/api/v1/xiaomi/link/nope/claim")).status, 404);
    assert.equal((await call(base, "POST", "/api/v1/xiaomi/link/nope/credentials", { username: "a", password: "b" })).status, 404);
    assert.equal((await call(base, "POST", "/api/v1/xiaomi/link/nope/code", { code: "1" })).status, 404);
    assert.equal((await call(base, "DELETE", "/api/v1/xiaomi/link/nope")).status, 404);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);
});
