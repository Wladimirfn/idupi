// Tests for the updates feed routes (updates-inbox T1, S2/S9).
//
// A real http.Server on an ephemeral port, exactly as index.mjs mounts the
// handler behind requireAuth (which this harness stands in for). The service is
// a fake: these tests prove the dispatch contract, not idu-pi.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";

import { createUpdatesRoutes } from "../lib/updates-routes.mjs";

function fakeService({ feed = {}, onRefresh } = {}) {
    let state = {
        items: [],
        tracked: 0,
        refreshedAt: null,
        refreshing: false,
        error: null,
        ...feed,
    };
    const calls = { get: 0, refresh: 0 };
    return {
        calls,
        state: () => state,
        service: {
            get() {
                calls.get += 1;
                return { ...state };
            },
            async refresh() {
                calls.refresh += 1;
                if (onRefresh) state = await onRefresh(state);
                return { ...state };
            },
        },
    };
}

async function startHarness(t, service) {
    const handle = createUpdatesRoutes(service);
    const server = http.createServer(async (req, res) => {
        try {
            const pathname = new URL(req.url, "http://localhost").pathname;
            if (await handle(req, res, pathname)) return;
            // Anything the handler does not own stands in for the rest of the
            // route chain: a distinct status proves it was not answered here.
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
    return { base };
}

test("GET /api/v1/updates answers the cached feed", async (t) => {
    const feed = {
        items: [{ id: "npm:x", latest: "2.0.0", status: "ok" }],
        tracked: 3,
        refreshedAt: "2026-12-08T12:00:00.000Z",
    };
    const fake = fakeService({ feed });
    const { base } = await startHarness(t, fake.service);

    const res = await fetch(base + "/api/v1/updates");

    assert.equal(res.status, 200);
    assert.deepEqual(await res.json(), {
        ...feed,
        refreshing: false,
        error: null,
    });
});

test("POST /api/v1/updates/refresh awaits one refresh and answers the new feed", async (t) => {
    const refreshed = {
        items: [{ id: "npm:y", latest: "9.0.0", status: "ok" }],
        tracked: 4,
        refreshedAt: "2026-12-08T13:00:00.000Z",
        refreshing: false,
        error: null,
    };
    const fake = fakeService({
        feed: { items: [{ id: "npm:x" }], tracked: 3 },
        onRefresh: () => refreshed,
    });
    const { base } = await startHarness(t, fake.service);

    const res = await fetch(base + "/api/v1/updates/refresh", { method: "POST" });

    assert.equal(res.status, 200);
    assert.equal(fake.calls.refresh, 1);
    assert.deepEqual(await res.json(), refreshed);
});

test("POST /api/v1/updates/refresh stays 200 with the error filled and the last good items", async (t) => {
    const lastGoodItems = [{ id: "npm:x", latest: "2.0.0", status: "ok" }];
    const fake = fakeService({
        feed: { items: lastGoodItems, tracked: 3 },
        onRefresh: (state) => ({
            ...state,
            error: { code: "IDUPI_CLI_FAILED", message: "idu-pi updates failed" },
        }),
    });
    const { base } = await startHarness(t, fake.service);

    const res = await fetch(base + "/api/v1/updates/refresh", { method: "POST" });
    const body = await res.json();

    assert.equal(res.status, 200);
    assert.deepEqual(body.items, lastGoodItems);
    assert.deepEqual(body.error, {
        code: "IDUPI_CLI_FAILED",
        message: "idu-pi updates failed",
    });
});

test("unknown subpaths under /api/v1/updates are a 404 with error and code", async (t) => {
    const fake = fakeService();
    const { base } = await startHarness(t, fake.service);

    const res = await fetch(base + "/api/v1/updates/unknown");
    const body = await res.json();

    assert.equal(res.status, 404);
    assert.equal(typeof body.error, "string");
    assert.equal(body.code, "NOT_FOUND");
});

test("other prefixes fall through to the rest of the route chain", async (t) => {
    const fake = fakeService();
    const { base } = await startHarness(t, fake.service);

    const res = await fetch(base + "/api/v1/other");

    assert.equal(res.status, 418);
});
