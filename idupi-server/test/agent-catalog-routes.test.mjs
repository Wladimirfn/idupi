// Agent catalog HTTP surface: list, single agent, 404 and method handling.
//
// Run (from repo root):
//   node --test idupi-server/test/agent-catalog-routes.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";

import { createAgentCatalogRoutes } from "../lib/agent-catalog-routes.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

const SNAPSHOT = {
    catalogRevision: 4,
    agents: [
        {
            id: "opencode",
            label: "OpenCode",
            available: true,
            status: "ok",
            stale: false,
            refreshedAt: "2026-12-06T00:00:00.000Z",
            providers: [{ id: "openai", label: "OpenAI", keyActive: true }],
            models: [{ id: "openai/gpt-5.4", provider: "openai", label: "gpt-5.4", efforts: ["low"] }],
        },
    ],
};

async function startServer(t, options = {}) {
    const handler = createAgentCatalogRoutes({
        catalog: {
            getSnapshot: () => options.snapshot ?? SNAPSHOT,
            getAgent: (id) => (SNAPSHOT.agents.find((agent) => agent.id === id) ?? null),
            getRevision: () => (options.snapshot ?? SNAPSHOT).catalogRevision,
        },
        log: silentLog,
    });
    const server = createServer(async (req, res) => {
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (handler(req, res, pathname)) return;
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: "not found" }));
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    t.after(() => new Promise((resolve) => server.close(resolve)));
    return `http://127.0.0.1:${server.address().port}`;
}

test("GET /api/v1/agent-catalog returns every agent with the catalogRevision", async (t) => {
    const base = await startServer(t);
    const response = await fetch(`${base}/api/v1/agent-catalog`);
    assert.equal(response.status, 200);
    assert.match(response.headers.get("content-type"), /application\/json/);
    assert.deepEqual(await response.json(), SNAPSHOT);
});

test("GET /api/v1/agent-catalog/{agent} returns one entry", async (t) => {
    const base = await startServer(t);
    const response = await fetch(`${base}/api/v1/agent-catalog/opencode`);
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.catalogRevision, 4);
    assert.equal(body.agent.id, "opencode");
    assert.equal(body.agent.models[0].id, "openai/gpt-5.4");
});

test("an unknown agent is a 404 and a non-GET is a 405", async (t) => {
    const base = await startServer(t);

    const missing = await fetch(`${base}/api/v1/agent-catalog/nope`);
    assert.equal(missing.status, 404);
    assert.equal((await missing.json()).code, "NOT_FOUND");

    const method = await fetch(`${base}/api/v1/agent-catalog`, { method: "POST" });
    assert.equal(method.status, 405);
    assert.equal(method.headers.get("allow"), "GET");
});

test("only the catalog prefix is handled", async (t) => {
    const base = await startServer(t);
    const other = await fetch(`${base}/api/v1/app-settings`);
    assert.equal(other.status, 404);
});

test("a broken catalog answers 500 instead of crashing the route", async (t) => {
    const handler = createAgentCatalogRoutes({
        catalog: {
            getSnapshot: () => { throw new Error("boom"); },
            getAgent: () => null,
        },
        log: silentLog,
    });
    const server = createServer(async (req, res) => {
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (handler(req, res, pathname)) return;
        res.writeHead(404);
        res.end();
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    t.after(() => new Promise((resolve) => server.close(resolve)));
    const port = server.address().port;

    const response = await fetch(`http://127.0.0.1:${port}/api/v1/agent-catalog`);
    assert.equal(response.status, 500);
    assert.equal((await response.json()).code, "INTERNAL");
});
