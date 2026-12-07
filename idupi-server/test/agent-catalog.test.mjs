// Agent catalog service: provider filtering, stale-while-revalidate,
// single-flight probes, revision changes and mtime-only watchers.
//
// Run (from repo root):
//   node --test idupi-server/test/agent-catalog.test.mjs

import test from "node:test";
import assert from "node:assert/strict";

import {
    AGENT_CATALOG_TTL_MS,
    createAgentCatalog,
} from "../lib/agent-catalog.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

function deferred() {
    let resolve;
    let reject;
    const promise = new Promise((res, rej) => {
        resolve = res;
        reject = rej;
    });
    return { promise, resolve, reject };
}

function tick() {
    return new Promise((resolve) => setImmediate(resolve));
}

function delay(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

function adapter(id, {
    models = () => [],
    providers = () => [],
    defaultEfforts = () => [],
    watchPaths = [],
} = {}) {
    const counts = { models: 0, auth: 0 };
    return {
        id,
        label: id.toUpperCase(),
        watchPaths,
        counts,
        async readModels() {
            counts.models += 1;
            return { models: models(), defaultEfforts: defaultEfforts() };
        },
        async readAuth() {
            counts.auth += 1;
            return { providers: providers() };
        },
    };
}

test("models are filtered to keyActive providers and inherit auth efforts", async () => {
    const catalog = createAgentCatalog({
        adapters: [adapter("alpha", {
            models: () => [
                { id: "a/one", provider: "a", label: "one", efforts: [] },
                { id: "b/two", provider: "b", label: "two", efforts: ["low"] },
            ],
            providers: () => [
                { id: "a", label: "A", keyActive: true },
                { id: "b", label: "B", keyActive: false },
            ],
            defaultEfforts: () => ["low", "high", "max"],
        })],
        watch: false,
        log: silentLog,
    });

    await catalog.refresh({ agentId: "alpha" });
    const snapshot = catalog.getSnapshot();
    const entry = snapshot.agents[0];

    assert.equal(snapshot.catalogRevision, 1);
    assert.equal(entry.id, "alpha");
    assert.equal(entry.status, "ok");
    assert.equal(entry.stale, false);
    assert.deepEqual(entry.providers, [
        { id: "a", label: "A", keyActive: true },
        { id: "b", label: "B", keyActive: false },
    ]);
    // b/two is filtered out even though it declared its own effort.
    assert.deepEqual(entry.models, [{
        id: "a/one",
        provider: "a",
        label: "one",
        efforts: ["low", "high", "max"],
    }]);
    assert.ok(entry.refreshedAt);
});

test("stale reads answer from cache and start one single-flight refresh", async (t) => {
    let clock = 1_000;
    let calls = 0;
    let gate = null;
    const catalog = createAgentCatalog({
        adapters: [{
            id: "alpha",
            label: "Alpha",
            watchPaths: [],
            async readModels() {
                calls += 1;
                if (gate) return gate.promise;
                return { models: [{ id: "a/one", provider: "a", label: "one", efforts: [] }] };
            },
            async readAuth() {
                return { providers: [{ id: "a", label: "A", keyActive: true }] };
            },
        }],
        now: () => clock,
        ttlMs: { models: 100, auth: 10_000 },
        watch: false,
        log: silentLog,
    });
    t.after(() => catalog.stop());

    await catalog.refresh({ agentId: "alpha" });
    assert.equal(calls, 1);
    assert.equal(catalog.getAgent("alpha").models.length, 1);

    // Expire only the models resource, then hold the refresh open.
    clock += 500;
    gate = deferred();
    const first = catalog.getSnapshot();
    const second = catalog.getSnapshot();
    assert.equal(calls, 2, "two stale reads share one in-flight probe");
    assert.equal(first.agents[0].stale, true);
    assert.equal(first.agents[0].models[0].id, "a/one");

    gate.resolve({ models: [{ id: "a/two", provider: "a", label: "two", efforts: [] }] });
    await tick();
    assert.equal(calls, 2);
    const after = catalog.getSnapshot();
    assert.deepEqual(after.agents[0].models.map((model) => model.id), ["a/two"]);
    assert.equal(after.catalogRevision, 2);
    assert.equal(second.agents[0].models[0].id, "a/one");
});

test("the revision changes only when provider/model data changes", async (t) => {
    const state = {
        providers: [{ id: "a", label: "A", keyActive: true }],
        models: [{ id: "a/one", provider: "a", label: "one", efforts: [] }],
    };
    const catalog = createAgentCatalog({
        adapters: [adapter("alpha", {
            models: () => state.models,
            providers: () => state.providers,
        })],
        watch: false,
        log: silentLog,
    });
    t.after(() => catalog.stop());

    const seen = [];
    catalog.subscribe((body) => seen.push(body.catalogRevision));

    await catalog.refresh({ agentId: "alpha" });
    assert.equal(catalog.getRevision(), 1);
    await catalog.refresh({ agentId: "alpha" });
    assert.equal(catalog.getRevision(), 1);
    assert.deepEqual(seen, [1]);

    state.providers = [
        { id: "a", label: "A", keyActive: true },
        { id: "b", label: "B", keyActive: true },
    ];
    await catalog.refresh({ agentId: "alpha" });
    assert.equal(catalog.getRevision(), 2);
    assert.deepEqual(seen, [1, 2]);
});

test("mtime watchers debounce and never need the file contents", async (t) => {
    const handles = [];
    const unwatched = [];
    const watched = adapter("alpha", {
        models: () => [{ id: "a/one", provider: "a", label: "one", efforts: [] }],
        providers: () => [{ id: "a", label: "A", keyActive: true }],
        watchPaths: [
            { path: "C:/auth.json", kind: "auth" },
            { path: "C:/models.json", kind: "models" },
        ],
    });
    const catalog = createAgentCatalog({
        adapters: [watched],
        watch: true,
        watchFile: (path, options, listener) => handles.push({ path, options, listener }),
        unwatchFile: (path) => unwatched.push(path),
        debounceMs: 5,
        log: silentLog,
    });
    t.after(() => catalog.stop());

    await catalog.refresh({ agentId: "alpha" });
    assert.equal(watched.counts.models, 1);
    assert.equal(watched.counts.auth, 1);
    assert.equal(handles.length, 2);
    assert.ok(handles.every((handle) => handle.options.persistent === false));

    const authHandle = handles.find((handle) => handle.path.endsWith("auth.json"));
    const modelHandle = handles.find((handle) => handle.path.endsWith("models.json"));

    // Two stats with the SAME mtime are one file event: one refresh.
    authHandle.listener({ mtimeMs: 10 });
    authHandle.listener({ mtimeMs: 10 });
    assert.equal(watched.counts.auth, 1, "no synchronous refresh");
    await delay(30);
    assert.equal(watched.counts.auth, 2);

    // A model change is debounced, then refreshes only the models resource.
    modelHandle.listener({ mtimeMs: 20 });
    modelHandle.listener({ mtimeMs: 21 });
    assert.equal(watched.counts.models, 1);
    await delay(30);
    assert.equal(watched.counts.models, 2);
    assert.equal(watched.counts.auth, 2);

    catalog.stop();
    assert.deepEqual(unwatched.sort(), ["C:/auth.json", "C:/models.json"]);
});

test("a failed probe keeps the last good data and reports degraded", async (t) => {
    let fail = false;
    const catalog = createAgentCatalog({
        adapters: [{
            id: "alpha",
            label: "Alpha",
            watchPaths: [],
            async readModels() {
                if (fail) throw Object.assign(new Error("boom"), { code: "PROBE_FAILED" });
                return { models: [{ id: "a/one", provider: "a", label: "one", efforts: [] }] };
            },
            async readAuth() {
                return { providers: [{ id: "a", label: "A", keyActive: true }] };
            },
        }],
        now: () => 5_000,
        ttlMs: { models: 1, auth: 1 },
        watch: false,
        log: silentLog,
    });
    t.after(() => catalog.stop());

    await catalog.refresh({ agentId: "alpha" });
    assert.equal(catalog.getAgent("alpha").status, "ok");

    fail = true;
    await catalog.refresh({ agentId: "alpha" });
    const entry = catalog.getAgent("alpha");
    assert.equal(entry.status, "degraded");
    assert.equal(entry.stale, true);
    assert.deepEqual(entry.models.map((model) => model.id), ["a/one"]);
});

test("an agent whose CLI is not installed reports not_installed and is not probed", async () => {
    const alpha = adapter("alpha");
    const beta = adapter("beta");
    const catalog = createAgentCatalog({
        adapters: [alpha, beta],
        isAgentAvailable: (agentId) => agentId === "alpha",
        watch: false,
        log: silentLog,
    });
    const snapshot = catalog.getSnapshot();
    const entry = snapshot.agents.find((agent) => agent.id === "beta");
    assert.equal(entry.available, false);
    assert.equal(entry.status, "not_installed");
    // No install means no probe: the counts stay at zero.
    assert.equal(beta.counts.models, 0);
    assert.equal(beta.counts.auth, 0);
    catalog.stop();
});

test("unknown agents are null and stop() closes the catalog", async () => {
    const catalog = createAgentCatalog({
        adapters: [adapter("alpha")],
        watch: false,
        log: silentLog,
    });
    assert.equal(catalog.getAgent("nope"), null);
    catalog.stop();
    assert.equal(catalog.getSnapshot().agents.length, 1);
    // The default TTL contract stays stable for callers that import it.
    assert.equal(AGENT_CATALOG_TTL_MS.models, 60_000);
    assert.equal(AGENT_CATALOG_TTL_MS.auth, 300_000);
});

test("an adapter whose auth needs models waits for the models probe", async () => {
    const gate = deferred();
    let seenModels = null;
    const catalog = createAgentCatalog({
        adapters: [{
            id: "pi",
            label: "Pi",
            watchPaths: [],
            authNeedsModels: true,
            async readModels() {
                await gate.promise;
                return { models: [{ id: "p/m", provider: "p", label: "m", efforts: [] }] };
            },
            async readAuth({ models }) {
                seenModels = models.map((m) => m.provider);
                return { providers: [...new Set(seenModels)].map((id) => ({ id, label: id, keyActive: true })) };
            },
        }],
        watch: false,
        log: silentLog,
    });

    const done = catalog.refresh({ agentId: "pi" });
    await tick();
    gate.resolve();
    await done;
    await delay(5);

    assert.deepEqual(seenModels, ["p"]);
    const entry = catalog.getSnapshot().agents[0];
    assert.deepEqual(entry.models.map((m) => m.id), ["p/m"]);
    catalog.stop();
});
