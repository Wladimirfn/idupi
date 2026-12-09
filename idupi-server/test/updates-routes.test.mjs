// Tests for the updates routes (updates-inbox T1/T2, S2/S3/S9).
//
// A real http.Server on an ephemeral port, exactly as index.mjs mounts the
// handler behind requireAuth (which this harness stands in for). The service,
// the CLI and the agent runner are fakes: these tests prove the dispatch and
// cache contracts, not idu-pi.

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

async function startHarness(t, service, options = {}) {
    const handle = createUpdatesRoutes(service, options);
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

// --- Notes and summary (updates-inbox T2, S3/S9) ---

const TEST_CONFIG = { agent: "opencode", model: "test/model", effort: "low" };

const FEED_ITEM = {
    id: "npm:left-pad",
    installed: "1.0.0",
    latest: "2.0.0",
    updateAvailable: true,
    status: "ok",
};

function fakeCli({ onNotes } = {}) {
    const calls = [];
    const cli = {
        async runJson(args, options) {
            calls.push({ args: [...args], options });
            if (onNotes) return onNotes(args);
            return {
                item: { id: args[2] },
                notes: {
                    id: args[2],
                    url: "https://example.test/releases",
                    releases: [{ version: "2.0.0", body: "changes" }],
                },
            };
        },
    };
    return { cli, calls };
}

function fakeRunner({ reply } = {}) {
    const prompts = [];
    const configs = [];
    const runner = {
        async runPrompt(config, prompt) {
            prompts.push(prompt);
            configs.push(config);
            if (reply) return reply(prompt, prompts.length);
            return '{"summary":"- Cambia algo"}';
        },
    };
    return { runner, prompts, configs };
}

function deferred() {
    let resolve;
    let reject;
    const promise = new Promise((resolvePromise, rejectPromise) => {
        resolve = resolvePromise;
        reject = rejectPromise;
    });
    return { promise, resolve, reject };
}

function notesPath(base, id) {
    return `${base}/api/v1/updates/${encodeURIComponent(id)}/notes`;
}

function summaryPath(base, id) {
    return `${base}/api/v1/updates/${encodeURIComponent(id)}/summary`;
}

async function waitForSummary(base, id, timeoutMs = 3000) {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
        const res = await fetch(summaryPath(base, id));
        const body = await res.json();
        if (body.status === "ready" || body.status === "failed") return body;
        if (Date.now() > deadline) {
            throw new Error(`summary stayed ${body.status}`);
        }
        await new Promise((resolve) => setTimeout(resolve, 10));
    }
}

test("GET notes answers the idu-pi notes shape", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli();
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const res = await fetch(notesPath(base, FEED_ITEM.id));
    const body = await res.json();

    assert.equal(res.status, 200);
    assert.deepEqual(body, {
        id: FEED_ITEM.id,
        url: "https://example.test/releases",
        releases: [{ version: "2.0.0", body: "changes" }],
    });
    assert.deepEqual(cli.calls[0].args, ["updates", "--notes", FEED_ITEM.id, "--json"]);
    assert.equal(cli.calls[0].options.timeoutMs, 60000);
    assert.equal(runner.prompts.length, 0);
});

test("GET notes for an unknown id is a 404 without running idu-pi", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli();
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const res = await fetch(notesPath(base, "npm:not-in-the-feed"));
    const body = await res.json();

    assert.equal(res.status, 404);
    assert.equal(body.code, "UPDATE_NOT_FOUND");
    assert.equal(typeof body.error, "string");
    assert.equal(cli.calls.length, 0);
});

test("GET notes decodes ids with ':', '/' and '@'", async (t) => {
    const id = "npm:@google/gemini-cli";
    const fake = fakeService({
        feed: { items: [{ id, installed: "1.5.0", latest: "2.0.0", status: "ok" }], tracked: 1 },
    });
    const cli = fakeCli();
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const res = await fetch(notesPath(base, id));
    const body = await res.json();

    assert.equal(res.status, 200);
    assert.equal(body.id, id);
    assert.deepEqual(cli.calls[0].args, ["updates", "--notes", id, "--json"]);
});

test("GET notes twice runs the CLI once per id@latest", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli();
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const first = await fetch(notesPath(base, FEED_ITEM.id));
    const second = await fetch(notesPath(base, FEED_ITEM.id));

    assert.equal(first.status, 200);
    assert.equal(second.status, 200);
    assert.equal(cli.calls.length, 1);
});

test("GET notes maps a CLI failure to a 502 with the CLI error code", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli({
        onNotes: () => {
            const err = new Error("idu-pi did not answer within 60000 ms");
            err.code = "IDUPI_CLI_TIMEOUT";
            throw err;
        },
    });
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const res = await fetch(notesPath(base, FEED_ITEM.id));
    const body = await res.json();

    assert.equal(res.status, 502);
    assert.equal(body.code, "IDUPI_CLI_TIMEOUT");
    assert.match(body.error, /did not answer/);
});

test("POST summary starts one job and GET reports pending then ready", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli();
    const gate = deferred();
    const runner = fakeRunner({ reply: () => gate.promise });
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const before = await (await fetch(summaryPath(base, FEED_ITEM.id))).json();
    assert.deepEqual(before, { status: "none", text: "", error: null });

    const first = await fetch(summaryPath(base, FEED_ITEM.id), { method: "POST" });
    assert.equal(first.status, 202);
    assert.deepEqual(await first.json(), { status: "pending" });

    const second = await fetch(summaryPath(base, FEED_ITEM.id), { method: "POST" });
    assert.equal(second.status, 202);
    assert.equal(runner.prompts.length, 1);

    const pending = await (await fetch(summaryPath(base, FEED_ITEM.id))).json();
    assert.deepEqual(pending, { status: "pending", text: "", error: null });

    gate.resolve('{"summary":"- Cambia A\\n- Cambia B"}');

    const ready = await waitForSummary(base, FEED_ITEM.id);
    assert.equal(ready.status, "ready");
    assert.match(ready.text, /Cambia A/);
    assert.equal(ready.error, null);
    assert.equal(runner.prompts.length, 1);
    assert.deepEqual(runner.configs[0], TEST_CONFIG);
    assert.match(runner.prompts[0], /npm:left-pad/);
    assert.deepEqual(cli.calls[0].args, ["updates", "--notes", FEED_ITEM.id, "--json"]);
});

test("POST summary reuses a ready summary without running the agent again", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli();
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    await fetch(summaryPath(base, FEED_ITEM.id), { method: "POST" });
    const ready = await waitForSummary(base, FEED_ITEM.id);
    assert.equal(ready.status, "ready");

    const res = await fetch(summaryPath(base, FEED_ITEM.id), { method: "POST" });
    const body = await res.json();

    assert.equal(res.status, 200);
    assert.equal(body.status, "ready");
    assert.equal(body.text, ready.text);
    assert.equal(runner.prompts.length, 1);
});

test("a malformed agent reply becomes a failed summary", async (t) => {
    const fake = fakeService({ feed: { items: [{ ...FEED_ITEM }], tracked: 1 } });
    const cli = fakeCli();
    const runner = fakeRunner({ reply: () => "no JSON in here" });
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const started = await fetch(summaryPath(base, FEED_ITEM.id), { method: "POST" });
    assert.equal(started.status, 202);

    const failed = await waitForSummary(base, FEED_ITEM.id);
    assert.equal(failed.status, "failed");
    assert.equal(failed.text, "");
    assert.equal(typeof failed.error, "string");
    assert.ok(failed.error.length > 0);
});

test("notes and summary both 404 for an id that left the feed", async (t) => {
    const fake = fakeService();
    const cli = fakeCli();
    const runner = fakeRunner();
    const { base } = await startHarness(t, fake.service, {
        cli: cli.cli,
        runner: runner.runner,
        getConfig: () => TEST_CONFIG,
    });

    const summary = await fetch(summaryPath(base, "winget:Git.Git"));
    assert.equal(summary.status, 404);
    assert.equal((await summary.json()).code, "UPDATE_NOT_FOUND");

    const post = await fetch(summaryPath(base, "winget:Git.Git"), { method: "POST" });
    assert.equal(post.status, 404);
    assert.equal((await post.json()).code, "UPDATE_NOT_FOUND");
    assert.equal(runner.prompts.length, 0);
});
