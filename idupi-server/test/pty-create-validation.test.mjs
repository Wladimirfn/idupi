// G1: create-time validation of `cwd` (must be a registered project path) and
// `agentId` (must resolve through the server-side agent table). Same real
// http.Server harness as pty-routes.test.mjs, with a fake PTY host so nothing
// spawns a real shell.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import os from "node:os";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";

import { PtyManager } from "../lib/pty-manager.mjs";
import { createPtyRoutes } from "../lib/pty-routes.mjs";
import { agentShellArgv } from "../lib/agents.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

class FakeChild extends EventEmitter {
    constructor(pid = 20_000) {
        super();
        this.pid = pid;
        this.stdin = new PassThrough();
        this.stdout = new PassThrough();
        this.stderr = new PassThrough();
        this.killed = false;
    }

    exit(code = 0) {
        this.emit("close", code, null);
    }
}

async function startHarness(t, { projects, resolveAgent } = {}) {
    const hosts = [];
    const manager = new PtyManager({
        spawnHost: (args) => {
            const child = new FakeChild(30_000 + hosts.length);
            child.args = args;
            hosts.push(child);
            return child;
        },
        log: silentLog,
        killTree: (child) => child.exit(0),
        settleMs: 5,
    });
    const registry = new Map([
        ["claude", { id: "claude", argv: agentShellArgv("claude") }],
    ]);
    const handle = createPtyRoutes(manager, {
        projects,
        resolveAgent:
            resolveAgent ??
            ((agentId) => Promise.resolve(registry.get(agentId) ?? null)),
    });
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
    return { base, hosts, manager };
}

function post(base, path, body) {
    return fetch(base + path, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
    });
}

const PROJECT_ONE = process.cwd();
const PROJECT_TWO = os.tmpdir();
const PROJECTS = () => [
    { id: "p1", path: PROJECT_ONE },
    { id: "p2", path: PROJECT_TWO },
];

test("create accepts a registered project cwd", async (t) => {
    const { base, hosts } = await startHarness(t, { projects: PROJECTS });

    const res = await post(base, "/api/v1/pty", {
        cols: 80,
        rows: 24,
        cwd: PROJECT_ONE,
    });
    assert.equal(res.status, 201);
    const info = await res.json();
    assert.equal(info.alive, true);
    assert.equal(hosts.length, 1);
    // The cwd reached the spawn argv normalized to an absolute path.
    const cwdIndex = hosts[0].args.indexOf("--cwd");
    assert.ok(cwdIndex >= 0);
    assert.equal(hosts[0].args[cwdIndex + 1], PROJECT_ONE);
});

test("create rejects a cwd outside the project registry before spawning", async (t) => {
    const { base, hosts } = await startHarness(t, { projects: PROJECTS });

    const res = await post(base, "/api/v1/pty", {
        cols: 80,
        rows: 24,
        cwd: "C:\\Windows\\System32",
    });
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.status, "error");
    assert.equal(hosts.length, 0, "an unregistered cwd must never spawn");
});

test("create with a known agentId runs the server-side agent argv", async (t) => {
    const { base, hosts } = await startHarness(t, { projects: PROJECTS });

    const res = await post(base, "/api/v1/pty", {
        cols: 80,
        rows: 24,
        cwd: PROJECT_ONE,
        agentId: "claude",
    });
    assert.equal(res.status, 201);
    assert.equal(hosts.length, 1);
    // Everything after `--` is the launch argv the registry supplied.
    const sep = hosts[0].args.indexOf("--");
    assert.ok(sep >= 0);
    assert.deepEqual(hosts[0].args.slice(sep + 1), agentShellArgv("claude"));
});

test("create rejects an unknown or unavailable agentId", async (t) => {
    const { base, hosts } = await startHarness(t, { projects: PROJECTS });

    const res = await post(base, "/api/v1/pty", {
        cols: 80,
        rows: 24,
        cwd: PROJECT_ONE,
        agentId: "rm -rf",
    });
    assert.equal(res.status, 400);
    assert.equal(hosts.length, 0);
});

test("create refuses an agentId when the route has no resolver", async (t) => {
    // A plain harness (no resolveAgent) must not silently spawn a default shell
    // for an agent request: the field is rejected instead.
    const hosts = [];
    const manager = new PtyManager({
        spawnHost: (args) => {
            const child = new FakeChild(40_000 + hosts.length);
            child.args = args;
            hosts.push(child);
            return child;
        },
        log: silentLog,
        killTree: (child) => child.exit(0),
        settleMs: 5,
    });
    const handle = createPtyRoutes(manager); // no projects, no resolveAgent
    const server = http.createServer(async (req, res) => {
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (await handle(req, res, pathname)) return;
        res.writeHead(404);
        res.end("{}");
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    const base = `http://127.0.0.1:${server.address().port}`;
    t.after(async () => {
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });

    const res = await post(base, "/api/v1/pty", { agentId: "claude" });
    assert.equal(res.status, 400);
    assert.equal(hosts.length, 0);
});
