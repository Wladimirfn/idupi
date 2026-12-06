// App settings consumers: the options catalog, and the project terminal /
// handoff default agent.
//
// Run (from repo root):
//   node --test idupi-server/test/app-settings-consumers.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createProjectTerminalOpener } from "../lib/desk-actions.mjs";
import { createProjectRoutes } from "../lib/project-routes.mjs";
import { createAppSettingsOptions } from "../lib/app-settings-routes.mjs";
import { createAuthGuard } from "../../server-auth.mjs";

const TOKEN = "test-token-consumers";
const silentLog = { info() {}, warn() {}, error() {} };

test("the options catalog marks only turn-capable harnesses and reports availability", () => {
    const options = createAppSettingsOptions({
        availability: (id) => id === "claude",
    });

    const claude = options.agents.find((entry) => entry.id === "claude");
    const opencode = options.agents.find((entry) => entry.id === "opencode");
    assert.equal(claude.turnSupported, true);
    assert.equal(opencode.turnSupported, true);
    assert.deepEqual(opencode.turnSupportedBySurface, { phone: true, desk: true });
    // Every catalog entry is a possible terminal, with its live availability.
    assert.equal(options.terminalAgents.find((entry) => entry.id === "claude").available, true);
    assert.equal(options.terminalAgents.find((entry) => entry.id === "opencode").available, false);
    // Models/providers for the turn harnesses.
    assert.ok(options.providers.claude.includes("anthropic"));
    assert.ok(options.models.claude.includes("claude-sonnet-5-5"));
    assert.deepEqual(options.modes, ["DARK", "LIGHT", "CUSTOM"]);
    assert.deepEqual(options.presets, ["INDIGO", "COBALT", "EMERALD", "AMBER", "CORAL"]);
});

test("the project terminal falls back to the settings default agent", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-consumers-terminal-"));
    t.after(() => rm(dir, { recursive: true, force: true }));

    const launched = [];
    const tried = [];
    const opener = createProjectTerminalOpener({
        projects: () => [{ id: "p1", name: "P1", path: dir }],
        createTerminal: async (input) => {
            launched.push(input);
            return { id: `pty-${launched.length}` };
        },
        resolveAgent: async (agentId) => {
            tried.push(agentId);
            if (agentId !== "claude" && agentId !== "opencode") return null;
            return { argv: ["bash", "-lc", agentId] };
        },
        defaultAgentId: () => "claude",
    });

    const result = await opener({ projectId: "p1" });
    assert.deepEqual(tried, ["claude"]);
    assert.deepEqual(launched, [{ cwd: dir, shell: ["bash", "-lc", "claude"] }]);
    assert.equal(result.agentId, "claude");
    assert.equal(result.agentApplied, true);

    // An explicit pick still wins over the default.
    const explicit = await opener({ projectId: "p1", agentId: "opencode" });
    assert.deepEqual(tried, ["claude", "opencode"]);
    assert.equal(explicit.agentId, "opencode");

    // Without a default and without an explicit agent, it stays a plain shell.
    const plain = createProjectTerminalOpener({
        projects: () => [{ id: "p1", name: "P1", path: dir }],
        createTerminal: async (input) => {
            launched.push(input);
            return { id: `pty-${launched.length}` };
        },
        resolveAgent: async () => null,
    });
    await plain({ projectId: "p1" });
    assert.deepEqual(launched.at(-1), { cwd: dir });
});

async function startProjectServer(t, handler) {
    const guard = createAuthGuard(TOKEN);
    const server = createServer(async (req, res) => {
        if (!guard(req, res)) return;
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (await handler(req, res, pathname)) return;
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: "not found" }));
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    t.after(() => new Promise((resolve) => server.close(resolve)));
    return `http://127.0.0.1:${server.address().port}`;
}

async function handoff(base, body) {
    return fetch(`${base}/api/v1/projects/p1/handoff`, {
        method: "POST",
        headers: {
            authorization: `Bearer ${TOKEN}`,
            "content-type": "application/json",
        },
        body: JSON.stringify(body),
    });
}

test("project handoff uses terminalAgentId when the body has no agentId", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-consumers-handoff-"));
    t.after(() => rm(dir, { recursive: true, force: true }));

    const resolved = [];
    const manager = {
        create: async () => ({ id: "pty-1" }),
        subscribe: () => () => {},
        write: () => {},
    };
    const handler = createProjectRoutes({
        projects: () => [{ id: "p1", name: "P1", path: dir }],
        getBrief: async () => ({ available: false }),
        dataDir: join(dir, "data"),
        manager,
        resolveAgent: async (agentId) => {
            resolved.push(agentId);
            if (agentId !== "claude" && agentId !== "opencode") return null;
            return { id: agentId, command: agentId, argv: ["bash", "-lc", agentId] };
        },
        defaultAgentId: () => "claude",
        waitMs: 0,
        log: silentLog,
    });
    const base = await startProjectServer(t, handler);

    const response = await handoff(base, { request: "continúa" });
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.agentId, "claude");
    assert.deepEqual(resolved, ["claude"]);

    // An explicit agentId still wins.
    const explicit = await handoff(base, { request: "continúa", agentId: "opencode" });
    assert.equal(explicit.status, 200);
    assert.equal((await explicit.json()).agentId, "opencode");
    assert.deepEqual(resolved, ["claude", "opencode"]);
});

test("project handoff still rejects a missing agentId when there is no default", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-consumers-handoff-none-"));
    t.after(() => rm(dir, { recursive: true, force: true }));

    const handler = createProjectRoutes({
        projects: () => [{ id: "p1", name: "P1", path: dir }],
        getBrief: async () => ({ available: false }),
        dataDir: join(dir, "data"),
        manager: {
            create: async () => ({ id: "pty-1" }),
            subscribe: () => () => {},
            write: () => {},
        },
        resolveAgent: async () => null,
        waitMs: 0,
        log: silentLog,
    });
    const base = await startProjectServer(t, handler);

    const response = await handoff(base, { request: "continúa" });
    assert.equal(response.status, 400);
});
