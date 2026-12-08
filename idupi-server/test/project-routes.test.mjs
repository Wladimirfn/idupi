// Tests for the project doors routes (G5e): resume 200/404, handoff file
// location and content, argv containing no owner text, unsafe path refusal,
// startWith capture with a fake PTY, and the idle-friendly response shape.
// A real http.Server on an ephemeral port stands in for index.mjs, exactly
// like delivery-routes.test.mjs.
//
// Run (from repo root):
//   node --test idupi-server/test/project-routes.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdtemp, readFile, rm, mkdir, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createProjectRoutes } from "../lib/project-routes.mjs";
import { buildHandoffLaunch, isSafeHandoffPath, sanitizeStartWith } from "../lib/project-handoff.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

const PROJECTS = [
    { id: "ow", name: "Órdenes Web", path: "C:/Users/elmas/Ordenes-Web" },
];

function fakeManager() {
    const writes = [];
    const subscribers = [];
    let created = 0;
    return {
        writes,
        subscribers,
        create: async ({ cwd, shell }) => {
            created += 1;
            const info = { id: `pty-test-${created}`, cwd, shell };
            fakeManager.lastCreate = { cwd, shell };
            return info;
        },
        subscribe(id, onData, onExit) {
            subscribers.push({ id, onData, onExit });
            return () => {
                const index = subscribers.findIndex((s) => s.onData === onData);
                if (index >= 0) subscribers.splice(index, 1);
            };
        },
        write(id, data) {
            writes.push({ id, data });
            return true;
        },
    };
}

async function startServer(t, { projects = PROJECTS, brief, manager, resolveAgent, openOnPc, waitMs = 50, saveMemory = null, dataDir } = {}) {
    const dir = dataDir ?? await mkdtemp(join(tmpdir(), "idupi-projects-"));
    t.after(() => rm(dir, { recursive: true, force: true }));

    const handle = createProjectRoutes({
        projects: () => projects,
        getBrief: brief ?? (async (project) => ({
            available: true,
            engramProject: "ordenes-web",
            lastActivityAt: "2026-12-04T00:00:00Z",
            summary: `Meta: seguir en ${project.name}`,
            sources: ["engram"],
        })),
        saveMemory,
        dataDir: dir,
        manager: manager ?? fakeManager(),
        resolveAgent: resolveAgent ?? (async (agentId) => (
            agentId === "claude"
                ? { id: "claude", command: "claude", argv: ["cmd.exe", "/k", "claude"] }
                : null
        )),
        openOnPc: openOnPc ?? null,
        waitMs,
        log: silentLog,
    });

    const server = http.createServer(async (req, res) => {
        const pathname = new URL(req.url || "/", "http://localhost").pathname;
        if (await handle(req, res, pathname)) return;
        res.writeHead(404);
        res.end();
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    t.after(() => new Promise((resolve) => server.close(resolve)));
    const { port } = server.address();
    return { base: `http://127.0.0.1:${port}`, dir };
}

function postJson(base, path, body) {
    return fetch(`${base}${path}`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(body),
    });
}

// --- resume ----------------------------------------------------------------

test("GET resume answers the brief for a known project", async (t) => {
    const { base } = await startServer(t);
    const response = await fetch(`${base}/api/v1/projects/ow/resume`);
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.projectId, "ow");
    assert.equal(body.available, true);
    assert.equal(body.engramProject, "ordenes-web");
    assert.match(body.summary, /Meta: seguir en Órdenes Web/);
});

test("GET resume answers 404 for an unknown project", async (t) => {
    const { base } = await startServer(t);
    const response = await fetch(`${base}/api/v1/projects/nope/resume`);
    assert.equal(response.status, 404);
});

test("GET resume still answers 200 when the brief is unavailable", async (t) => {
    const { base } = await startServer(t, { brief: async () => ({ available: false }) });
    const response = await fetch(`${base}/api/v1/projects/ow/resume`);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { projectId: "ow", available: false });
});

// --- handoff ---------------------------------------------------------------

test("POST handoff writes the file under data/handoffs, not the project", async (t) => {
    const manager = fakeManager();
    const { base, dir } = await startServer(t, { manager });

    const response = await postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "claude",
        request: "Avancemos la puerta de proyectos",
        target: "phone",
        conversation: [{ role: "user", text: "hola" }],
    });

    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.status, "working");
    assert.equal(body.agentId, "claude");
    assert.match(body.ptyId, /^pty-test-/);

    // Path is inside the server data dir, never the project repo.
    assert.equal(body.path, join(dir, "handoffs", "ow.md"));
    assert.ok(!body.path.toLowerCase().includes("ordenes-web"));

    const markdown = await readFile(body.path, "utf8");
    assert.match(markdown, /# Continuación en «Órdenes Web»/);
    assert.match(markdown, /Avancemos la puerta de proyectos/);
    assert.match(markdown, /Meta: seguir en Órdenes Web/);
    assert.match(markdown, /Continúa este trabajo/);
    assert.match(markdown, /Conversación reciente/);
});

test("POST handoff argv carries only the fixed prompt, never owner text", async (t) => {
    const manager = fakeManager();
    const { base } = await startServer(t, { manager });

    const secretRequest = "PAGAR 12345 al numero 555-0000";
    const response = await postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "claude",
        request: secretRequest,
        target: "pc",
    });
    assert.equal(response.status, 200);
    const body = await response.json();

    const create = fakeManager.lastCreate;
    const commandLine = create.shell.join(" ");
    assert.ok(commandLine.includes("claude"), "launches claude");
    assert.ok(commandLine.includes(body.path), "prompt references the handoff file");
    assert.ok(commandLine.includes("Lee"), "uses the fixed prompt");
    assert.ok(!commandLine.includes("PAGAR"), "owner text never reaches the command line");
    assert.ok(!commandLine.includes("555-0000"), "phone numbers never reach the command line");

    // The file itself does carry the request (it is the handoff medium).
    const markdown = await readFile(body.path, "utf8");
    assert.match(markdown, /PAGAR 12345/);
});

test("POST handoff refuses an unsafe handoff path", async (t) => {
    // An id with a quote would produce an unsafe path; the route sanitizes the
    // file name, so here we prove the guard itself refuses hostile paths.
    assert.equal(isSafeHandoffPath("C:/data/handoffs/a b.md"), true);
    // Windows 8.3 profile names (the CI runner uses C:\Users\RUNNER~1) are
    // legal path segments and must be accepted; the prompt token is quoted.
    assert.equal(isSafeHandoffPath("C:/Users/RUNNER~1/AppData/Local/Temp/handoffs/a.md"), true);
    assert.equal(isSafeHandoffPath('C:/data/handoffs/a"b.md'), false);
    assert.equal(isSafeHandoffPath("C:/data/handoffs/../../escape.md"), false);
    assert.equal(isSafeHandoffPath("C:/data/handoffs/ok.txt"), false);
    assert.throws(
        () => buildHandoffLaunch({ agentId: "claude", command: "claude", handoffPath: 'C:/x/".md' }),
        /unsafe handoff path/,
    );
});

test("POST handoff answers 400 for an unknown agent", async (t) => {
    const manager = fakeManager();
    const { base } = await startServer(t, { manager });
    const response = await postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "nope",
        request: "x",
    });
    assert.equal(response.status, 400);
    assert.equal(manager.subscribers.length, 0);
});

test("POST handoff answers 400 without agentId", async (t) => {
    const { base } = await startServer(t);
    const response = await postJson(base, "/api/v1/projects/ow/handoff", { request: "x" });
    assert.equal(response.status, 400);
});

test("POST handoff captures startWith from the fake PTY", async (t) => {
    const manager = fakeManager();
    const { base } = await startServer(t, { manager, waitMs: 500 });

    const responsePromise = postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "claude",
        request: "sigue",
    });

    // Wait until the route subscribed, then emit the agent's first line with
    // ANSI noise and the echoed handoff path ahead of it.
    const deadline = Date.now() + 2000;
    while (manager.subscribers.length === 0 && Date.now() < deadline) {
        await new Promise((resolve) => setTimeout(resolve, 5));
    }
    const subscriber = manager.subscribers[0];
    assert.ok(subscriber, "route subscribed to the new PTY");

    subscriber.onData(Buffer.from("\x1b[2K\r\n"));
    subscriber.onData(Buffer.from("Lee C:\\x\\ow.md y continúa\r\n"));
    subscriber.onData(Buffer.from("\x1b[32mVoy a terminar el handoff de proyectos\x1b[0m\r\n"));

    const response = await responsePromise;
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.startWith, "Voy a terminar el handoff de proyectos");
});

test("POST handoff answers startWith null when the PTY stays quiet", async (t) => {
    const manager = fakeManager();
    const { base } = await startServer(t, { manager, waitMs: 50 });
    const response = await postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "claude",
        request: "sigue",
    });
    assert.equal(response.status, 200);
    assert.equal((await response.json()).startWith, null);
});

test("POST handoff opens the PC window only when target includes pc", async (t) => {
    const opened = [];
    const openOnPc = async ({ id }) => {
        opened.push(id);
        return { launcher: "wt" };
    };

    const phoneRun = await startServer(t, { openOnPc, waitMs: 30 });
    await postJson(phoneRun.base, "/api/v1/projects/ow/handoff", {
        agentId: "claude", request: "x", target: "phone",
    });
    assert.equal(opened.length, 0);

    const pcRun = await startServer(t, { openOnPc, waitMs: 30 });
    await postJson(pcRun.base, "/api/v1/projects/ow/handoff", {
        agentId: "claude", request: "x", target: "pc",
    });
    assert.equal(opened.length, 1);
});

test("POST handoff saves the Engram observation on success", async (t) => {
    const saved = [];
    const manager = fakeManager();
    const { base } = await startServer(t, {
        manager,
        waitMs: 30,
        saveMemory: async ({ project, request }) => {
            saved.push({ project: project.id, request });
            return true;
        },
    });
    await postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "claude", request: "memoriza esto",
    });
    assert.deepEqual(saved, [{ project: "ow", request: "memoriza esto" }]);
});

test("POST handoff never reaches a real path when the project is unknown", async (t) => {
    const { base } = await startServer(t);
    const response = await postJson(base, "/api/v1/projects/ghost/handoff", {
        agentId: "claude", request: "x",
    });
    assert.equal(response.status, 404);
});

test("POST handoff trims conversation to the newest 10 items", async (t) => {
    const manager = fakeManager();
    const { base } = await startServer(t, { manager, waitMs: 30 });
    const conversation = Array.from({ length: 14 }, (_, i) => ({ role: "user", text: `m${i}` }));
    const response = await postJson(base, "/api/v1/projects/ow/handoff", {
        agentId: "claude", request: "x", conversation,
    });
    const body = await response.json();
    const markdown = await readFile(body.path, "utf8");
    const lines = markdown.split("\n").filter((line) => /^- (Tú|Agente|Sistema): m\d+$/.test(line));
    assert.equal(lines.length, 10);
    assert.ok(markdown.includes("m13"), "kept the newest items");
    assert.ok(!markdown.includes("m0\n"), "dropped the oldest");
});

// --- helpers ---------------------------------------------------------------

test("sanitizeStartWith strips ANSI and clips to 200 chars", () => {
    assert.equal(sanitizeStartWith("\x1b[31mhola\x1b[0m"), "hola");
    assert.equal(sanitizeStartWith("Lee C:\\x\\ow.md y continúa\nreal line"), "real line");
    const long = sanitizeStartWith("y".repeat(500));
    assert.ok(long.length <= 200, `length ${long.length}`);
});

test("buildHandoffLaunch uses a verified flag per agent", () => {
    const claude = buildHandoffLaunch({ agentId: "claude", command: "claude", handoffPath: "C:\\data\\x.md" });
    assert.equal(claude.mode, "argv");
    assert.ok(claude.shellArgv.join(" ").includes("claude"));

    const opencode = buildHandoffLaunch({ agentId: "opencode", command: "opencode", handoffPath: "C:\\data\\x.md" });
    assert.ok(opencode.shellArgv.join(" ").includes("--prompt"));

    const qwen = buildHandoffLaunch({ agentId: "qwen", command: "qwen", handoffPath: "C:\\data\\x.md" });
    assert.ok(qwen.shellArgv.join(" ").includes("-i"));

    // An agent with no verified flag gets the prompt typed instead.
    const other = buildHandoffLaunch({ agentId: "unknown-cli", command: "unknown-cli", handoffPath: "C:\\data\\x.md" });
    assert.equal(other.mode, "typed");
    assert.equal(other.typedPrompt, "Lee C:\\data\\x.md y continúa");
    assert.ok(!other.shellArgv.join(" ").includes("Lee"));
});
