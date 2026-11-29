// Tests for the PC-assisted Xiaomi link routes (odd/tasks/xiaomi-home.md, T9).
//
// The wire contract is binding and lives in the task file:
//   POST   /api/v1/xiaomi/link          -> {linkId, loginUrl, expiresAt}
//   GET    /api/v1/xiaomi/link/active   -> the active link or 404
//   GET    /api/v1/xiaomi/link/:id      -> {linkId, state, regionsDone, ...}
//   POST   /api/v1/xiaomi/link/:id/claim -> {devices:[...]} once, then 410
//   DELETE /api/v1/xiaomi/link/:id      -> cancel
//
// A real http.Server wires the handler exactly as index.mjs does (the auth
// guard stands in for requireAuth, which index.mjs owns upstream). The cloud
// client is a fake: the flow's crypto is pinned in xiaomi-cloud.test.mjs.
//
// Run (from repo root):
//   node --test idupi-server/test/xiaomi-link-routes.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";

import { createXiaomiLinkRoutes } from "../lib/xiaomi-link-routes.mjs";

const TOKEN = "test-token";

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
 * Fake cloud client. `mode` decides what the QR/scan flow pretends to do:
 *   "pending"  the owner never approves (waiting forever)
 *   "ready"    approves and the scan resolves immediately
 *   "failed"   the QR session is rejected
 */
function fakeCloud({ mode = "ready", onProgress = null } = {}) {
    const calls = { start: 0, await: 0, scan: 0 };
    const linkStart = {
        loginUrl: "https://account.xiaomi.com/longPolling/login?sid=xiaomiio",
        lp: "https://account.xiaomi.com/lp?state=1",
        timeout: 120000,
    };
    return {
        calls,
        async startQrLogin() {
            calls.start += 1;
            return linkStart;
        },
        async awaitQrLogin() {
            calls.await += 1;
            if (mode === "pending") {
                await new Promise(() => {}); // never resolves
            }
            if (mode === "failed") {
                const err = new Error("El código QR venció. Genera uno nuevo.");
                err.code = "TIMEOUT";
                throw err;
            }
            return { userId: "1", ssecurity: "SSECURITY-SENTINEL-9f8e7d", serviceToken: "SERVICE-TOKEN-SENTINEL-1a2b3c" };
        },
        async fetchAllDevices(_session, options = {}) {
            calls.scan += 1;
            if (onProgress) onProgress(options);
            return { devices: DEVICES, failedRegions: 0 };
        },
    };
}

async function startHarness(t, options = {}) {
    const clock = options.clock || makeClock();
    const handle = createXiaomiLinkRoutes({
        createCloud: options.createCloud || (() => fakeCloud(options.cloud)),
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
    return { base, clock };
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

async function startedLink(base) {
    const res = await call(base, "POST", "/api/v1/xiaomi/link");
    assert.equal(res.status, 201);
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
    for (const [method, path] of [
        ["POST", "/api/v1/xiaomi/link"],
        ["GET", "/api/v1/xiaomi/link/active"],
        ["GET", "/api/v1/xiaomi/link/xln-000000000000"],
        ["POST", "/api/v1/xiaomi/link/xln-000000000000/claim"],
        ["DELETE", "/api/v1/xiaomi/link/xln-000000000000"],
    ]) {
        const res = await fetch(base + path, { method });
        assert.equal(res.status, 401, `${method} ${path}`);
        await res.arrayBuffer();
    }
});

// --- start / active / status ---------------------------------------------

test("POST starts a link and GET /active returns it; the loginUrl is not in status", async (t) => {
    const { base } = await startHarness(t, { cloud: { mode: "pending" } });
    const created = await startedLink(base);

    assert.match(created.linkId, /^xln-[0-9a-f]{12}$/);
    assert.equal(created.loginUrl, "https://account.xiaomi.com/longPolling/login?sid=xiaomiio");
    assert.ok(Date.parse(created.expiresAt) > Date.now());
    assert.equal(created.state, undefined, "POST answers exactly linkId/loginUrl/expiresAt");

    const active = await call(base, "GET", "/api/v1/xiaomi/link/active");
    assert.equal(active.status, 200);
    assert.equal(active.json.linkId, created.linkId);

    const status = await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(status.status, 200);
    assert.equal(status.json.linkId, created.linkId);
    assert.equal(status.json.state, "waiting");
    assert.equal(status.json.regionsTotal, 8);
    assert.equal(status.json.deviceCount, 0);
    for (const forbidden of ["loginUrl", "token", "beaconkey", "ssecurity", "serviceToken"]) {
        assert.equal(Object.prototype.hasOwnProperty.call(status.json, forbidden), false, forbidden);
        assert.equal(status.text.includes(forbidden), false, forbidden);
    }
});

test("starting a second link cancels the first (one active link)", async (t) => {
    const { base } = await startHarness(t, { cloud: { mode: "pending" } });
    const first = await startedLink(base);
    const second = await startedLink(base);
    assert.notEqual(first.linkId, second.linkId);

    const active = await call(base, "GET", "/api/v1/xiaomi/link/active");
    assert.equal(active.json.linkId, second.linkId);

    const old = await call(base, "GET", `/api/v1/xiaomi/link/${first.linkId}`);
    assert.equal(old.status, 404);
    const claim = await call(base, "POST", `/api/v1/xiaomi/link/${first.linkId}/claim`);
    assert.equal(claim.status, 404);
});

// --- scan -> ready -> claim ----------------------------------------------

test("a completed scan becomes ready and the claim returns devices exactly once", async (t) => {
    const { base } = await startHarness(t, { cloud: { mode: "ready" } });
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
    // Wiped: the tombstone keeps the state but no payload, and it is no longer
    // active (the contract lists `claimed` among the states).
    const claimed = await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(claimed.status, 200);
    assert.equal(claimed.json.state, "claimed");
    assert.equal(claimed.json.deviceCount, 0);
    assert.equal(claimed.text.includes("aabbccddeeff00112233445566778899"), false);
    assert.equal(claimed.text.includes("BEACON-SECRET"), false);
    assert.equal(claimed.text.includes("devices"), false);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);
});

test("a failed QR session reports failed with a message and no devices", async (t) => {
    const { base } = await startHarness(t, { cloud: { mode: "failed" } });
    const created = await startedLink(base);
    const failed = await waitForState(base, created.linkId, "failed");
    assert.equal(failed.deviceCount, 0);
    assert.ok(typeof failed.error === "string" && failed.error.length > 0);

    const claim = await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);
    assert.equal(claim.status, 409);
});

// --- cancel / expiry ------------------------------------------------------

test("DELETE cancels an active link and wipes it", async (t) => {
    const { base } = await startHarness(t, { cloud: { mode: "pending" } });
    const created = await startedLink(base);

    const cancelled = await call(base, "DELETE", `/api/v1/xiaomi/link/${created.linkId}`);
    assert.equal(cancelled.status, 204);

    assert.equal((await call(base, "GET", `/api/v1/xiaomi/link/${created.linkId}`)).status, 404);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);
    assert.equal((await call(base, "DELETE", `/api/v1/xiaomi/link/${created.linkId}`)).status, 404);
});

test("a link expires after the TTL and can no longer be claimed", async (t) => {
    const clock = makeClock();
    const { base } = await startHarness(t, { clock, ttlMs: 10 * 60 * 1000, cloud: { mode: "ready" } });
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
    const { base } = await startHarness(t, { cloud: { mode: "ready" }, log });
    const created = await startedLink(base);
    await waitForState(base, created.linkId, "ready");
    await call(base, "POST", `/api/v1/xiaomi/link/${created.linkId}/claim`);

    const joined = logs.join("\n");
    assert.ok(joined.length > 0, "states are logged");
    assert.match(joined, new RegExp(created.linkId));
    for (const secret of [
        "aabbccddeeff00112233445566778899",
        "BEACON-SECRET",
        "longPolling/login",
        "11:22:33:44:55:66",
        "AA:BB:CC:DD:EE:FF",
        "SSECURITY-SENTINEL-9f8e7d",
        "SERVICE-TOKEN-SENTINEL-1a2b3c",
    ]) {
        assert.equal(joined.includes(secret), false, `log leaked ${secret}`);
    }
});

test("unknown link ids and malformed ids answer 404", async (t) => {
    const { base } = await startHarness(t, { cloud: { mode: "ready" } });
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/xln-ffffffffffff")).status, 404);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/nope")).status, 404);
    assert.equal((await call(base, "POST", "/api/v1/xiaomi/link/nope/claim")).status, 404);
    assert.equal((await call(base, "DELETE", "/api/v1/xiaomi/link/nope")).status, 404);
    assert.equal((await call(base, "GET", "/api/v1/xiaomi/link/active")).status, 404);
});
