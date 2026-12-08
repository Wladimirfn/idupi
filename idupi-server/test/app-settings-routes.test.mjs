// App settings HTTP surface: GET/PUT, bearer auth, the SSE stream and the desk
// snapshot/settings event.
//
// Run (from repo root):
//   node --test idupi-server/test/app-settings-routes.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createAuthGuard } from "../../server-auth.mjs";
import { createAppSettingsStore } from "../lib/app-settings-store.mjs";
import { createAppSettingsRoutes } from "../lib/app-settings-routes.mjs";
import { createDeskRoutes } from "../lib/desk-routes.mjs";
import { createPhoneAgentRoutes } from "../lib/phone-agent-routes.mjs";
import { createPhoneAgentTurnStore } from "../lib/phone-agent-turns.mjs";

const TOKEN = "test-token-app-settings";
const silentLog = { info() {}, warn() {}, error() {} };

const OPTIONS = {
    agents: [
        { id: "claude", label: "Claude Code", turnSupported: true },
        { id: "opencode", label: "OpenCode", turnSupported: false },
    ],
    terminalAgents: [
        { id: "claude", label: "Claude Code", available: true },
        { id: "opencode", label: "OpenCode", available: true },
    ],
    providers: { claude: ["anthropic"] },
    models: {
        claude: [
            "claude-opus-5-5",
            "claude-sonnet-5-5",
            "claude-haiku-5-5",
            "claude-fable-5-2",
        ],
    },
    efforts: ["low", "medium", "high", "max"],
    modes: ["DARK", "LIGHT", "CUSTOM"],
    presets: ["INDIGO", "COBALT", "EMERALD", "AMBER", "CORAL"],
};

async function makeStore(t, extra = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-app-settings-routes-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const store = createAppSettingsStore({
        dataDir: dir,
        options: OPTIONS,
        defaults: { agent: { model: "claude-sonnet-5-5" } },
        log: silentLog,
        ...extra,
    });
    return { dir, store };
}

/** Tiny SSE parser with counted waits, so "frame after PUT" is unambiguous. */
function sseReader(response) {
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    const events = [];
    const waiters = [];

    function settle() {
        for (const waiter of [...waiters]) {
            const matching = events.filter((entry) => entry.event === waiter.event);
            if (matching.length < waiter.count) continue;
            waiters.splice(waiters.indexOf(waiter), 1);
            clearTimeout(waiter.timer);
            waiter.resolve(matching[waiter.count - 1].data);
        }
    }

    function dispatch() {
        let cut;
        while ((cut = buffer.indexOf("\n\n")) >= 0) {
            const frame = buffer.slice(0, cut);
            buffer = buffer.slice(cut + 2);
            let event = "message";
            const dataLines = [];
            for (const line of frame.split(/\r?\n/)) {
                if (line.startsWith("event:")) event = line.slice(6).trim();
                else if (line.startsWith("data:")) dataLines.push(line.slice(5).trim());
            }
            if (dataLines.length === 0) continue;
            let data;
            try {
                data = JSON.parse(dataLines.join("\n"));
            } catch {
                data = dataLines.join("\n");
            }
            events.push({ event, data });
        }
        settle();
    }

    (async () => {
        try {
            for (;;) {
                const { value, done } = await reader.read();
                if (done) break;
                buffer += decoder.decode(value, { stream: true });
                dispatch();
            }
        } catch {
            // The test closes the socket at teardown.
        }
    })();

    return {
        close: () => reader.cancel().catch(() => {}),
        waitFor(event, count = 1, timeoutMs = 3000) {
            const matching = events.filter((entry) => entry.event === event);
            if (matching.length >= count) return Promise.resolve(matching[count - 1].data);
            return new Promise((resolve, reject) => {
                const timer = setTimeout(
                    () => reject(new Error(`timed out waiting for ${event}#${count}`)),
                    timeoutMs,
                );
                waiters.push({ event, count, resolve, timer });
            });
        },
    };
}

async function startServer(t, { store, desk = null }) {
    const guard = createAuthGuard(TOKEN);
    const appSettings = createAppSettingsRoutes({ store, log: silentLog, keepaliveMs: 50_000 });
    const server = createServer(async (req, res) => {
        if (!guard(req, res)) return;
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (await appSettings(req, res, pathname)) return;
        if (desk && await desk(req, res, pathname)) return;
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: "not found" }));
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    const { port } = server.address();
    const base = `http://127.0.0.1:${port}`;
    t.after(async () => {
        appSettings.stop();
        await new Promise((resolve) => server.close(resolve));
    });
    return { base, appSettings };
}

async function api(base, path, { method = "GET", body, token = TOKEN } = {}) {
    const headers = {};
    if (token) headers.authorization = `Bearer ${token}`;
    if (body !== undefined) headers["content-type"] = "application/json";
    return fetch(base + path, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
    });
}

test("an unauthenticated request is rejected with 401", async (t) => {
    const { store } = await makeStore(t);
    const { base } = await startServer(t, { store });

    const response = await api(base, "/api/v1/app-settings", { token: null });
    assert.equal(response.status, 401);
});

test("GET returns the contract body with revision and options", async (t) => {
    const { store } = await makeStore(t);
    const { base } = await startServer(t, { store });

    const response = await api(base, "/api/v1/app-settings");
    assert.equal(response.status, 200);
    assert.match(response.headers.get("content-type"), /application\/json/);
    const body = await response.json();
    assert.equal(body.revision, 0);
    assert.equal(body.theme.mode, "DARK");
    assert.equal(body.agent.agent, "claude");
    assert.equal(body.options.efforts.length, 4);
    assert.equal(body.options.agents.find((entry) => entry.id === "opencode").turnSupported, false);
});

test("PUT merges, returns the new revision and 400s a bad field by name", async (t) => {
    const { store } = await makeStore(t);
    const { base } = await startServer(t, { store });

    const accepted = await api(base, "/api/v1/app-settings", {
        method: "PUT",
        body: { theme: { mode: "LIGHT" }, agent: { effort: "high" } },
    });
    assert.equal(accepted.status, 200);
    const acceptedBody = await accepted.json();
    assert.equal(acceptedBody.revision, 1);
    assert.equal(acceptedBody.theme.mode, "LIGHT");
    assert.equal(acceptedBody.theme.preset, "INDIGO");
    assert.equal(acceptedBody.agent.effort, "high");

    // Round 2: agent.agent is derived from terminalAgentId, so a legacy PUT
    // that disagrees is accepted and ignored instead of rejected.
    const legacy = await api(base, "/api/v1/app-settings", {
        method: "PUT",
        body: { agent: { agent: "opencode" } },
    });
    assert.equal(legacy.status, 200);
    const legacyBody = await legacy.json();
    assert.equal(legacyBody.agent.agent, "claude");
    assert.equal(legacyBody.agent.terminalAgentId, "claude");

    const rejected = await api(base, "/api/v1/app-settings", {
        method: "PUT",
        body: { agent: { effort: "extreme" } },
    });
    assert.equal(rejected.status, 400);
    const error = await rejected.json();
    assert.equal(error.code, "INVALID_SETTINGS");
    assert.equal(error.field, "agent.bindings.claude.effort");
    assert.ok(!JSON.stringify(error).includes("extreme"));

    const stale = await api(base, "/api/v1/app-settings", {
        method: "PUT",
        body: { baseRevision: 0, theme: { mode: "DARK" } },
    });
    assert.equal(stale.status, 409);
    assert.equal((await stale.json()).code, "STALE_REVISION");
});

test("the settings stream sends a first frame and one frame per PUT", async (t) => {
    const { store } = await makeStore(t);
    const { base } = await startServer(t, { store });

    const response = await api(base, "/api/v1/app-settings/stream");
    assert.equal(response.status, 200);
    assert.match(response.headers.get("content-type"), /text\/event-stream/);
    const sse = sseReader(response);
    t.after(() => sse.close());

    const first = await sse.waitFor("settings", 1);
    assert.equal(first.revision, 0);
    assert.equal(first.theme.mode, "DARK");

    const put = await api(base, "/api/v1/app-settings", {
        method: "PUT",
        body: { theme: { mode: "CUSTOM" } },
    });
    assert.equal(put.status, 200);

    const second = await sse.waitFor("settings", 2);
    assert.equal(second.revision, 1);
    assert.equal(second.theme.mode, "CUSTOM");
});

test("desk snapshot carries settings and a PUT emits the desk settings event", async (t) => {
    const { dir, store } = await makeStore(t);
    const turnStore = createPhoneAgentTurnStore({ dataDir: dir, log: silentLog });
    const desk = createDeskRoutes({
        store: turnStore,
        workspaceRoot: join(dir, "desk"),
        settings: store,
        notificationPollMs: 60_000,
        log: silentLog,
    });
    t.after(() => desk.stop());

    const { base } = await startServer(t, { store, desk });

    const response = await api(base, "/api/v1/desk/stream");
    assert.equal(response.status, 200);
    const sse = sseReader(response);
    t.after(() => sse.close());

    const snapshot = await sse.waitFor("snapshot", 1);
    assert.equal(snapshot.settings.agent.agent, "claude");
    assert.equal(snapshot.settings.theme.mode, "DARK");

    const put = await api(base, "/api/v1/app-settings", {
        method: "PUT",
        body: { theme: { mode: "LIGHT" }, agent: { model: "claude-opus-5-5" } },
    });
    assert.equal(put.status, 200);

    const change = await sse.waitFor("settings", 1);
    assert.equal(change.revision, 1);
    assert.equal(change.theme.mode, "LIGHT");
    assert.equal(change.agent.model, "claude-opus-5-5");
});

test("a catalog change emits a settings frame with the new catalogRevision", async (t) => {
    const listeners = new Set();
    const fakeCatalog = {
        revision: 0,
        getSnapshot: () => ({ catalogRevision: 0, agents: [] }),
        getRevision() {
            return this.revision;
        },
        subscribe(listener) {
            listeners.add(listener);
            return () => listeners.delete(listener);
        },
    };
    const { store } = await makeStore(t, { catalog: fakeCatalog });
    t.after(() => store.stop());
    const { base } = await startServer(t, { store });

    const response = await api(base, "/api/v1/app-settings/stream");
    const sse = sseReader(response);
    t.after(() => sse.close());

    const first = await sse.waitFor("settings", 1);
    assert.equal(first.revision, 0);
    assert.equal(first.catalogRevision, 0);

    fakeCatalog.revision = 1;
    for (const listener of [...listeners]) {
        listener({ catalogRevision: 1, agents: [] });
    }

    const second = await sse.waitFor("settings", 2);
    assert.equal(second.revision, 0);
    assert.equal(second.catalogRevision, 1);
});

test("a turn config getter reads the store at turn start", async (t) => {
    const { dir, store } = await makeStore(t);
    const turnStore = createPhoneAgentTurnStore({ dataDir: dir, log: silentLog });
    const configs = [];
    const runner = {
        supportsPhoneTurn: () => true,
        async runPhoneTurn(config) {
            configs.push(config);
            return "ok";
        },
    };
    const handle = createPhoneAgentRoutes({
        store: turnStore,
        runner,
        getConfig: () => store.getAgent(),
        log: silentLog,
    });

    // A settings change made before the turn starts must reach the runner.
    store.update({ agent: { model: "claude-opus-5-5", effort: "max" } });
    handle.startTurn({ text: "hola" });

    const deadline = Date.now() + 3000;
    while (configs.length === 0 && Date.now() < deadline) {
        await new Promise((resolve) => setTimeout(resolve, 10));
    }
    assert.equal(configs.length, 1);
    assert.equal(configs[0].model, "claude-opus-5-5");
    assert.equal(configs[0].effort, "max");
    assert.equal(configs[0].agent, "claude");
});
