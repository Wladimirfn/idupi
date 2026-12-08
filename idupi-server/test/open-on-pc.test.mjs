// G3 "Continuar en PC": unit tests for lib/open-on-pc.mjs (argv plan, env
// scrubbing, launcher choice) and HTTP-level tests for
// POST /api/v1/pty/:id/open-on-pc on the same fake-host harness as
// pty-routes.test.mjs, so no window and no real shell is ever spawned.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";

import { PtyManager } from "../lib/pty-manager.mjs";
import { createPtyRoutes } from "../lib/pty-routes.mjs";
import {
    buildLaunchPlan,
    createOpenOnPcLauncher,
    labelFor,
    sanitizeChildEnv,
} from "../lib/open-on-pc.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

class FakeChild extends EventEmitter {
    constructor(pid = 30_000) {
        super();
        this.pid = pid;
        this.stdin = new PassThrough();
        this.stdout = new PassThrough();
        this.stderr = new PassThrough();
        this.unrefCalled = false;
    }

    unref() {
        this.unrefCalled = true;
    }

    exit(code = 0) {
        this.emit("close", code, null);
    }
}

// A spawn double that answers 'spawn' on the next tick and records the call.
function recordingSpawn({ fail = false } = {}) {
    const calls = [];
    const spawn = (command, args, options) => {
        calls.push({ command, args, options });
        const child = new FakeChild();
        queueMicrotask(() => {
            if (fail) {
                child.emit("error", Object.assign(new Error("boom"), { code: "ENOENT" }));
            } else {
                child.emit("spawn");
            }
        });
        return child;
    };
    return { spawn, calls };
}

// --- pure helpers ----------------------------------------------------------

test("sanitizeChildEnv strips agent harness variables and pins TERM", () => {
    const env = {
        PATH: "C:\\bin",
        CLAUDECODE: "1",
        CLAUDE_CODE_ENTRYPOINT: "cli",
        CLAUDE_CODE_SESSION: "abc",
        AI_AGENT: "command-code",
        TERM: "dumb",
        KEEP: "me",
    };
    const clean = sanitizeChildEnv(env);
    assert.equal(clean.PATH, "C:\\bin");
    assert.equal(clean.KEEP, "me");
    assert.equal(clean.TERM, "xterm-256color");
    assert.equal(clean.CLAUDECODE, undefined);
    assert.equal(clean.CLAUDE_CODE_ENTRYPOINT, undefined);
    assert.equal(clean.CLAUDE_CODE_SESSION, undefined);
    assert.equal(clean.AI_AGENT, undefined);
});

test("labelFor uses the folder name and a stable fallback", () => {
    assert.equal(labelFor("C:\\Users\\elmas\\proj\\"), "proj");
    assert.equal(labelFor("/home/elmas/app"), "app");
    assert.equal(labelFor(""), "terminal");
    assert.equal(labelFor(undefined), "terminal");
});

test("buildLaunchPlan: wt gets its own window and server-owned argv", () => {
    const plan = buildLaunchPlan({
        launcher: "wt",
        id: "pty-abc123",
        label: "proj",
        nodePath: "C:\\node.exe",
        scriptPath: "C:\\srv\\bin\\idupi-term.mjs",
        wtPath: "C:\\WindowsApps\\wt.exe",
    });
    assert.equal(plan.command, "C:\\WindowsApps\\wt.exe");
    assert.deepEqual(plan.args, [
        "-w", "new",
        "nt",
        "--title", "IDUPI · proj",
        "C:\\node.exe",
        "C:\\srv\\bin\\idupi-term.mjs",
        "attach",
        "pty-abc123",
    ]);
});

test("buildLaunchPlan: cmd uses start and refuses an unsafe id", () => {
    const plan = buildLaunchPlan({
        launcher: "cmd",
        id: "pty-abc123",
        label: "proj",
        nodePath: "C:\\node.exe",
        scriptPath: "C:\\srv\\bin\\idupi-term.mjs",
        cmdPath: "C:\\Windows\\System32\\cmd.exe",
    });
    assert.equal(plan.command, "C:\\Windows\\System32\\cmd.exe");
    assert.equal(plan.windowsVerbatimArguments, true);
    assert.equal(plan.args[0], "/d");
    const line = plan.args[3];
    assert.match(line, /^start "IDUPI · proj" "C:\\node\.exe" "C:\\srv\\bin\\idupi-term\.mjs" attach pty-abc123$/);

    assert.throws(
        () => buildLaunchPlan({
            launcher: "cmd",
            id: "pty-abc & calc",
            label: "proj",
            nodePath: "node",
            scriptPath: "s",
        }),
        (err) => err.code === "BAD_REQUEST",
    );
});

// --- launcher --------------------------------------------------------------

test("launcher prefers wt when it is found, detached with a clean env", async () => {
    const { spawn, calls } = recordingSpawn();
    const launch = createOpenOnPcLauncher({
        spawn,
        findExecutable: () => "C:\\WindowsApps\\wt.exe",
        nodePath: "C:\\node.exe",
        scriptPath: "C:\\srv\\bin\\idupi-term.mjs",
        env: { PATH: "C:\\bin", CLAUDECODE: "1", TERM: "dumb" },
        platform: "win32",
        log: silentLog,
    });

    const result = await launch({ id: "pty-abc", cwd: "C:\\Users\\elmas\\proj" });
    assert.deepEqual(result, { launcher: "wt" });
    assert.equal(calls.length, 1);
    assert.equal(calls[0].command, "C:\\WindowsApps\\wt.exe");
    assert.equal(calls[0].options.detached, true);
    assert.equal(calls[0].options.env.CLAUDECODE, undefined);
    assert.equal(calls[0].options.env.TERM, "xterm-256color");
    assert.deepEqual(calls[0].args.slice(-2), ["attach", "pty-abc"]);
});

test("launcher falls back to cmd when wt is missing", async () => {
    const { spawn, calls } = recordingSpawn();
    const launch = createOpenOnPcLauncher({
        spawn,
        findExecutable: () => null,
        nodePath: "C:\\node.exe",
        scriptPath: "C:\\srv\\bin\\idupi-term.mjs",
        env: { ComSpec: "C:\\Windows\\System32\\cmd.exe" },
        platform: "win32",
        log: silentLog,
    });

    const result = await launch({ id: "pty-def", cwd: "C:\\work\\app" });
    assert.deepEqual(result, { launcher: "cmd" });
    assert.equal(calls[0].command, "C:\\Windows\\System32\\cmd.exe");
    assert.match(calls[0].args[3], /attach pty-def$/);
});

test("launcher surfaces a spawn failure as SPAWN_FAILED", async () => {
    const { spawn } = recordingSpawn({ fail: true });
    const launch = createOpenOnPcLauncher({
        spawn,
        findExecutable: () => "C:\\wt.exe",
        nodePath: "node",
        scriptPath: "s",
        platform: "win32",
        log: silentLog,
    });
    await assert.rejects(
        () => launch({ id: "pty-err", cwd: "C:\\x" }),
        (err) => err.code === "SPAWN_FAILED",
    );
});

test("launcher refuses platforms other than Windows", async () => {
    const launch = createOpenOnPcLauncher({ spawn: () => {}, platform: "linux", log: silentLog });
    await assert.rejects(
        () => launch({ id: "pty-x" }),
        (err) => err.code === "UNSUPPORTED",
    );
});

// --- HTTP route ------------------------------------------------------------

async function startHarness(t, { openOnPc }) {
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
    const handle = createPtyRoutes(manager, { openOnPc });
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
    return { manager, base, hosts };
}

function post(base, path) {
    return fetch(base + path, { method: "POST" });
}

test("POST open-on-pc launches the window server-side and answers the launcher", async (t) => {
    const launched = [];
    const { base, manager } = await startHarness(t, {
        openOnPc: async (target) => {
            launched.push(target);
            return { launcher: "wt" };
        },
    });
    const info = await manager.create({ cols: 80, rows: 24, cwd: process.cwd() });

    const res = await post(base, `/api/v1/pty/${info.id}/open-on-pc`);
    assert.equal(res.status, 200);
    assert.deepEqual(await res.json(), { ok: true, launcher: "wt" });
    assert.equal(launched.length, 1);
    assert.equal(launched[0].id, info.id);
    assert.equal(launched[0].cwd, manager.get(info.id).cwd);
});

test("POST open-on-pc on an unknown id answers 404 and never launches", async (t) => {
    let calls = 0;
    const { base } = await startHarness(t, {
        openOnPc: async () => {
            calls++;
            return { launcher: "wt" };
        },
    });

    const res = await post(base, "/api/v1/pty/pty-nope/open-on-pc");
    assert.equal(res.status, 404);
    assert.deepEqual(await res.json(), { status: "error", message: "not found" });
    assert.equal(calls, 0);
});

test("POST open-on-pc maps an unsupported platform to 501", async (t) => {
    const { base, manager } = await startHarness(t, {
        openOnPc: async () => {
            throw Object.assign(new Error("solo Windows"), { code: "UNSUPPORTED" });
        },
    });
    const info = await manager.create({ cols: 80, rows: 24, cwd: process.cwd() });

    const res = await post(base, `/api/v1/pty/${info.id}/open-on-pc`);
    assert.equal(res.status, 501);
    assert.equal((await res.json()).status, "error");
});

test("POST open-on-pc on a dead terminal answers 409", async (t) => {
    let calls = 0;
    const { base, manager, hosts } = await startHarness(t, {
        openOnPc: async () => {
            calls++;
            return { launcher: "cmd" };
        },
    });
    const info = await manager.create({ cols: 80, rows: 24, cwd: process.cwd() });
    hosts[0].exit(0);
    // Give the manager's close handler a turn.
    await new Promise((resolve) => setTimeout(resolve, 20));

    const res = await post(base, `/api/v1/pty/${info.id}/open-on-pc`);
    assert.equal(res.status, 409);
    assert.equal(calls, 0);
});

test("labelFor drops characters cmd.exe could interpret", async () => {
    const { labelFor } = await import("../lib/open-on-pc.mjs");
    assert.equal(labelFor(String.raw`C:\proj\a%PATH%&b^c!d`), "aPATHbcd");
    assert.equal(labelFor(String.raw`C:\proj\Mi Proyecto_ñ-1.2\ `.trimEnd()), "Mi Proyecto_ñ-1.2");
    assert.equal(labelFor(String.raw`C:\proj\%%%`), "terminal");
});
