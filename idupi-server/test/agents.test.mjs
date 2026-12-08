// G1: CLI agent detection (lib/agents.mjs) and its HTTP surface
// (lib/agent-routes.mjs). The PATH probe is injected everywhere, so no real
// `where`/`which` ever runs.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";

import { AGENT_CATALOG, createAgentRegistry, agentShellArgv } from "../lib/agents.mjs";
import { createAgentRoutes } from "../lib/agent-routes.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

function registryWith(availableIds, { probeCalls = [], now } = {}) {
    const available = new Set(availableIds);
    return createAgentRegistry({
        probe: (command) => {
            probeCalls.push(command);
            return Promise.resolve(available.has(command));
        },
        log: silentLog,
        ...(now ? { now } : {}),
    });
}

async function startHarness(t, registry) {
    const handle = createAgentRoutes(registry);
    const server = http.createServer(async (req, res) => {
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (await handle(req, res, pathname)) return;
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: "unhandled" }));
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    const base = `http://127.0.0.1:${server.address().port}`;
    t.after(async () => {
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });
    return { base };
}

test("GET /api/v1/agents answers every catalog entry with its availability", async (t) => {
    const registry = registryWith(["claude", "opencode"]);
    const { base } = await startHarness(t, registry);

    const res = await fetch(`${base}/api/v1/agents`);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.agents.length, AGENT_CATALOG.length);

    const byId = new Map(body.agents.map((agent) => [agent.id, agent]));
    assert.equal(byId.get("claude").available, true);
    assert.equal(byId.get("claude").label, "Claude Code");
    assert.equal(byId.get("claude").command, "claude");
    assert.equal(byId.get("opencode").available, true);
    assert.equal(byId.get("codex").available, false);
});

test("detection is cached until the cache window passes", async () => {
    const probeCalls = [];
    let clock = 1_000;
    const registry = registryWith(["claude"], { probeCalls, now: () => clock });

    await registry.list();
    await registry.list();
    assert.equal(probeCalls.length, AGENT_CATALOG.length, "second list must hit the cache");

    clock += 61_000;
    await registry.list();
    assert.equal(probeCalls.length, AGENT_CATALOG.length * 2, "expired cache must re-probe");
});

test("POST /api/v1/agents/redetect probes again and answers the fresh list", async (t) => {
    const probeCalls = [];
    const available = new Set(["claude"]);
    let clock = 1_000;
    const registry = createAgentRegistry({
        probe: (command) => {
            probeCalls.push(command);
            return Promise.resolve(available.has(command));
        },
        log: silentLog,
        now: () => clock,
    });
    const { base } = await startHarness(t, registry);

    await fetch(`${base}/api/v1/agents`);
    // The owner installs OpenCode after the first detection.
    available.add("opencode");

    const res = await fetch(`${base}/api/v1/agents/redetect`, { method: "POST" });
    assert.equal(res.status, 200);
    const body = await res.json();
    const opencode = body.agents.find((agent) => agent.id === "opencode");
    assert.equal(opencode.available, true);
    assert.equal(
        probeCalls.length,
        AGENT_CATALOG.length * 2,
        "redetect must probe even inside the cache window",
    );
});

test("commandFor answers launch argv for a detected id and null otherwise", async () => {
    const registry = registryWith(["claude"]);

    const ok = await registry.commandFor("claude");
    assert.ok(ok);
    assert.deepEqual(ok.argv, agentShellArgv("claude"));

    assert.equal(await registry.commandFor("codex"), null, "undetected agent is refused");
    assert.equal(await registry.commandFor("nope"), null, "unknown id is refused");
    assert.equal(await registry.commandFor(""), null);
    assert.equal(await registry.commandFor(null), null);
});
