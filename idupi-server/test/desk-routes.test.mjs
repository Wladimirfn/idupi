// Tests for the desk routes (G4a): turns, SSE, approvals, attachments,
// actions and notification actions.
//
// A real http.Server on an ephemeral port wires the handler exactly as
// index.mjs does (minus auth, which index.mjs owns upstream and a static test
// pins). The agent is a controllable fake; runCommand/open/copy are stubs, so
// no real command, PTY, clipboard or phone is touched.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createPhoneAgentTurnStore } from "../lib/phone-agent-turns.mjs";
import { createDeskAttachmentStore } from "../lib/desk-workspace.mjs";
import { DESK_TURN_ID_PATTERN, createDeskRoutes } from "../lib/desk-routes.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitFor(predicate, { timeoutMs = 2000 } = {}) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
        if (predicate()) return;
        await sleep(10);
    }
    throw new Error("condition was not met in time");
}

// --- fakes -----------------------------------------------------------------

function controlledRunner({ supported = true } = {}) {
    const calls = [];
    return {
        calls,
        supportsDeskTurn: () => supported,
        runDeskTurn: (config, input) => new Promise((resolve, reject) => {
            calls.push({ config, input, resolve, reject });
        }),
    };
}

function fakeInbox() {
    const items = [];
    return {
        items,
        list: ({ limit = 50 } = {}) => items.slice(-limit).reverse(),
        get: (id) => items.find((item) => item.id === id) ?? null,
    };
}

function fakePhoneCommands() {
    const calls = [];
    return {
        calls,
        create: (input) => {
            calls.push(input);
            return { id: "phc-000000000001", state: "pending", type: input.type, args: input.args };
        },
    };
}

// --- harness ---------------------------------------------------------------

async function startHarness(t, {
    runner = controlledRunner(),
    attachmentMaxBytes,
    inbox = null,
    phoneCommands = null,
    runCommand,
    openProjectTerminal,
    openExternal,
    copyText,
    notificationPollMs = 20,
    terminals = null,
    terminalsPollMs = 20,
    approvalTimeoutMs = 5000,
    trustFile = null,
    projects = null,
    registerProject = null,
    updates = null,
    computer = null,
} = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-routes-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const projectDir = join(dir, "mi-proyecto");
    await writeFile(join(dir, "placeholder.txt"), "x");
    // The project folder must exist for the turn validation.
    const { mkdir } = await import("node:fs/promises");
    await mkdir(projectDir, { recursive: true });

    const workspaceRoot = join(dir, "desk-workspace");
    const store = createPhoneAgentTurnStore({
        dataDir: dir,
        fileName: "desk-agent-turns.json",
        idPrefix: "dst",
        idPattern: DESK_TURN_ID_PATTERN,
        log: silentLog,
    });
    const attachments = createDeskAttachmentStore({
        dataDir: dir,
        ...(Number.isFinite(attachmentMaxBytes) ? { maxBytes: attachmentMaxBytes } : {}),
        log: silentLog,
    });

    const commands = [];
    const commandRunner = typeof runCommand === "function"
        ? runCommand
        : async (command, { cwd }) => {
            commands.push({ command, cwd });
            return { exitCode: 0, output: `ok: ${command}`, timedOut: false };
        };
    const openerCalls = [];
    const terminalOpener = typeof openProjectTerminal === "function"
        ? openProjectTerminal
        : async (input) => {
            openerCalls.push(input);
            return {
                project: { id: input.projectId, name: "Mi Proyecto" },
                terminal: { id: "pty-test0001", cwd: projectDir },
                agentApplied: false,
            };
        };

    const handle = createDeskRoutes({
        store,
        runner,
        getConfig: () => ({ agent: "claude", model: "claude-sonnet-5-5", effort: "medium" }),
        projects: typeof projects === "function"
            ? projects
            : () => projects ?? [
                { id: "mi-proyecto", name: "Mi Proyecto", path: projectDir, isActive: true },
            ],
        attachments,
        inbox,
        phoneCommands,
        workspaceRoot,
        openProjectTerminal: terminalOpener,
        registerProject,
        updates,
        openExternal: typeof openExternal === "function" ? openExternal : async () => {},
        copyText: typeof copyText === "function" ? copyText : async () => {},
        runCommand: commandRunner,
        notificationPollMs,
        terminals,
        terminalsPollMs,
        approvalTimeoutMs,
        trustFile,
        computer,
        log: silentLog,
    });

    const server = http.createServer(async (req, res) => {
        try {
            const pathname = new URL(req.url, "http://localhost").pathname;
            if (await handle(req, res, pathname)) return;
            res.writeHead(418);
            res.end("not handled");
        } catch (err) {
            if (!res.headersSent) res.writeHead(500);
            res.end(String((err && err.message) || err));
        }
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    const base = `http://127.0.0.1:${server.address().port}`;
    t.after(async () => {
        handle.stop();
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });

    return {
        base,
        dir,
        projectDir,
        workspaceRoot,
        store,
        attachments,
        runner,
        commands,
        openerCalls,
        server,
    };
}

function postJson(base, path, body, headers = {}) {
    return fetch(base + path, {
        method: "POST",
        headers: { "Content-Type": "application/json", ...headers },
        body: typeof body === "string" ? body : JSON.stringify(body ?? {}),
    });
}

// --- SSE client ------------------------------------------------------------

function createSseClient(base) {
    const events = [];
    const controller = new AbortController();
    let failure = null;
    let ready = null;

    ready = (async () => {
        const res = await fetch(base + "/api/v1/desk/stream", {
            headers: { Authorization: "Bearer test" },
            signal: controller.signal,
        });
        if (!res.ok || !res.body) throw new Error(`sse status ${res.status}`);
        const reader = res.body.getReader();
        const decoder = new TextDecoder();
        let buffer = "";
        try {
            for (;;) {
                const step = await reader.read();
                if (step.done) break;
                buffer += decoder.decode(step.value, { stream: true }).replace(/\r\n/g, "\n");
                let index;
                while ((index = buffer.indexOf("\n\n")) >= 0) {
                    const block = buffer.slice(0, index);
                    buffer = buffer.slice(index + 2);
                    const lines = block.split("\n");
                    let event = "message";
                    const data = [];
                    for (const line of lines) {
                        if (!line || line.startsWith(":")) continue;
                        const colon = line.indexOf(":");
                        const field = colon >= 0 ? line.slice(0, colon) : line;
                        let value = colon >= 0 ? line.slice(colon + 1) : "";
                        if (value.startsWith(" ")) value = value.slice(1);
                        if (field === "event") event = value;
                        else if (field === "data") data.push(value);
                    }
                    if (data.length === 0) continue;
                    try {
                        events.push({ event, data: JSON.parse(data.join("\n")), used: false });
                    } catch {
                        events.push({ event, data: data.join("\n"), used: false });
                    }
                }
            }
        } catch (err) {
            if (!controller.signal.aborted) failure = err;
        }
    })().catch((err) => {
        if (!controller.signal.aborted) failure = err;
    });

    async function waitFor(name, predicate = () => true, timeoutMs = 3000) {
        const deadline = Date.now() + timeoutMs;
        while (Date.now() < deadline) {
            if (failure) throw failure;
            for (const entry of events) {
                if (entry.used) continue;
                if (entry.event === name && predicate(entry.data)) {
                    entry.used = true;
                    return entry.data;
                }
            }
            await sleep(10);
        }
        throw new Error(`event not received: ${name}`);
    }

    return {
        waitFor,
        ready,
        events,
        close() {
            controller.abort();
        },
    };
}

// --- turns -----------------------------------------------------------------

test("POST /turns answers 503 when no desk agent can run", async (t) => {
    const h = await startHarness(t, { runner: null });
    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "hola" });
    assert.equal(res.status, 503);
    assert.equal((await res.json()).code, "AGENT_UNAVAILABLE");
});

test("POST /turns rejects empty text and bad bodies", async (t) => {
    const h = await startHarness(t);
    for (const body of [{}, { text: "" }, { text: "   " }, { text: 42 }]) {
        const res = await postJson(h.base, "/api/v1/desk/turns", body);
        assert.equal(res.status, 400);
        assert.equal((await res.json()).code, "INVALID_TEXT");
    }
    const broken = await postJson(h.base, "/api/v1/desk/turns", "{ nope");
    assert.equal(broken.status, 400);
    assert.equal((await broken.json()).code, "BAD_REQUEST");
    const array = await postJson(h.base, "/api/v1/desk/turns", [1, 2]);
    assert.equal(array.status, 400);
});

test("a turn runs in the desk workspace and streams deltas and its answer", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    await sse.waitFor("snapshot");

    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "  haz algo  " });
    assert.equal(res.status, 202);
    const { turn } = await res.json();
    assert.match(turn.id, /^dst-[0-9a-f]{12}$/);
    assert.equal(turn.text, "haz algo");

    await waitFor(() => runner.calls.length === 1);
    const call = runner.calls[0];
    assert.equal(call.input.cwd, h.workspaceRoot);
    assert.ok((await stat(h.workspaceRoot)).isDirectory());
    assert.equal(call.input.turnId, turn.id);
    assert.equal(call.config.model, "claude-sonnet-5-5");

    call.input.onDelta("Hola ");
    const delta = await sse.waitFor("turn_delta", (data) => data.turnId === turn.id);
    assert.equal(delta.text, "Hola ");

    call.resolve("Listo, hecho.");
    const finished = await sse.waitFor("turn_finished", (data) => data.turn.id === turn.id);
    assert.equal(finished.turn.status, "done");
    assert.equal(finished.turn.answer, "Listo, hecho.");

    const list = await fetch(h.base + "/api/v1/desk/turns?limit=5");
    const listed = await list.json();
    assert.equal(listed.turns.length, 1);
    assert.equal(listed.turns[0].answer, "Listo, hecho.");
});

test("a phone-relayed turn is marked and reaches the runner as relayed", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const res = await postJson(h.base, "/api/v1/desk/turns", {
        text: "abre Brave en mi computador",
        relayedFrom: "phone",
    });
    assert.equal(res.status, 202);
    const { turn } = await res.json();
    assert.equal(turn.origin, "phone");
    assert.equal(turn.text, "abre Brave en mi computador");

    await waitFor(() => runner.calls.length === 1);
    assert.equal(runner.calls[0].input.relayedFrom, "phone");

    const listed = await (await fetch(h.base + "/api/v1/desk/turns?limit=5")).json();
    assert.equal(listed.turns[0].origin, "phone");
    runner.calls[0].resolve("Listo.");
});

test("a normal turn has no origin and an unknown relay source is refused", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const bad = await postJson(h.base, "/api/v1/desk/turns", {
        text: "hola",
        relayedFrom: "watch",
    });
    assert.equal(bad.status, 400);
    assert.equal((await bad.json()).code, "INVALID_RELAY");

    const ok = await postJson(h.base, "/api/v1/desk/turns", { text: "hola" });
    assert.equal(ok.status, 202);
    const { turn } = await ok.json();
    assert.equal(turn.origin, null);
    await waitFor(() => runner.calls.length === 1);
    assert.equal(runner.calls[0].input.relayedFrom, null);
    runner.calls[0].resolve("Listo.");
});

test("a live turn captures the active screen automatically and cleans it up", async (t) => {
    const runner = controlledRunner();
    const shotCalls = [];
    const helper = {
        monitors: async () => [
            { id: 0, name: "primary", primary: true, x: 0, y: 0, width: 1920, height: 1080, scaleFactor: 1 },
            { id: 1, name: "left", primary: false, x: -1920, y: 0, width: 1920, height: 1080, scaleFactor: 1 },
        ],
        window: async () => ({
            foreground: { title: "Brave", process: "brave.exe", pid: 1, x: -1800, y: 100, width: 1200, height: 800 },
            window: { title: "Brave", process: "brave.exe", pid: 1, x: -1800, y: 100, width: 1200, height: 800 },
        }),
        screenshot: async (options) => {
            shotCalls.push(options);
            await writeFile(options.path, "fake-png");
            return { ok: true, width: 1280, height: 720, source: { x: -1920, y: 0, width: 1920, height: 1080 } };
        },
        input: async () => ({ ok: true }),
    };
    const h = await startHarness(t, { runner, computer: { helper } });

    const bad = await postJson(h.base, "/api/v1/desk/turns", { text: "hola", live: "yes" });
    assert.equal(bad.status, 400);

    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "que ves", live: true, dictated: true });
    assert.equal(res.status, 202);
    const { turn } = await res.json();
    await waitFor(() => runner.calls.length === 1);
    const input = runner.calls[0].input;
    assert.equal(input.live, true);
    const shot = input.attachments.find((entry) => entry.name.startsWith("pantalla-live-"));
    assert.ok(shot, "live screenshot attachment missing");
    assert.equal(shot.kind, "image");
    assert.equal(existsSync(shot.path), true);
    assert.equal(shotCalls.length, 1);
    assert.equal(shotCalls[0].mode, "monitor");
    assert.equal(shotCalls[0].monitor, 1);
    assert.equal(shotCalls[0].maxLongSide, 1280);

    runner.calls[0].resolve("Veo Brave.");
    await waitFor(() => h.store.get(turn.id)?.status === "done");
    await waitFor(() => !existsSync(shot.path));
});

test("a live turn still runs when the screen cannot be captured", async (t) => {
    const runner = controlledRunner();
    const helper = {
        monitors: async () => [{ id: 0, name: "primary", primary: true, x: 0, y: 0, width: 1920, height: 1080, scaleFactor: 1 }],
        window: async () => ({ foreground: { title: "Banco", process: "bank.exe", pid: 1 } }),
        screenshot: async () => { throw new Error("must not be called"); },
        input: async () => ({ ok: true }),
    };
    const h = await startHarness(t, { runner, computer: { helper } });
    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "que ves", live: true });
    assert.equal(res.status, 202);
    await waitFor(() => runner.calls.length === 1);
    const input = runner.calls[0].input;
    assert.equal(input.live, true);
    assert.equal(input.attachments.length, 0);
    runner.calls[0].resolve("No pude ver la pantalla.");
});

test("a turn carries its conversation session and the snapshot lists it", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });

    const bad = await postJson(h.base, "/api/v1/desk/turns", { text: "hola", conversationId: "bad id!" });
    assert.equal(bad.status, 400);

    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "tema nuevo", conversationId: "s-test-1" });
    assert.equal(res.status, 202);
    const { turn } = await res.json();
    assert.equal(turn.conversationId, "s-test-1");
    await waitFor(() => runner.calls.length === 1);
    assert.equal(runner.calls[0].input.conversationId, "s-test-1");
    runner.calls[0].resolve("Listo.");

    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    const snapshot = await sse.waitFor("snapshot");
    const found = (snapshot.conversations ?? []).find((entry) => entry.id === "s-test-1");
    assert.ok(found, "session missing from snapshot conversations");
    assert.match(found.title, /tema nuevo/);
    assert.equal(found.turnCount, 1);
});

test("a dictated turn is marked as its origin and an invalid flag is refused", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const bad = await postJson(h.base, "/api/v1/desk/turns", { text: "hola", dictated: "yes" });
    assert.equal(bad.status, 400);

    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "hola", dictated: true });
    assert.equal(res.status, 202);
    const { turn } = await res.json();
    assert.equal(turn.origin, "dictated");
    await waitFor(() => runner.calls.length === 1);
    runner.calls[0].resolve("Listo.");
});

test("a project turn uses the project path and resolves attachments", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });

    const upload = await fetch(h.base + "/api/v1/desk/attachments?name=" + encodeURIComponent("../nota.txt"), {
        method: "POST",
        headers: { "Content-Type": "text/plain", Authorization: "Bearer test" },
        body: Buffer.from("contenido"),
    });
    assert.equal(upload.status, 201);
    const { attachment } = await upload.json();
    assert.match(attachment.id, /^att-[0-9a-f]{12}$/);
    assert.equal(attachment.name, "nota.txt");

    const res = await postJson(h.base, "/api/v1/desk/turns", {
        text: "mira el archivo",
        projectId: "mi-proyecto",
        attachmentIds: [attachment.id],
    });
    assert.equal(res.status, 202);
    const { turn } = await res.json();

    await waitFor(() => runner.calls.length === 1);
    const input = runner.calls[0].input;
    assert.equal(input.cwd, h.projectDir);
    assert.equal(input.project.id, "mi-proyecto");
    assert.equal(input.attachments.length, 1);
    assert.equal(await readFile(input.attachments[0].path, "utf8"), "contenido");

    runner.calls[0].resolve("ok");
    await waitFor(() => h.store.get(turn.id).status === "done");
});

test("an unknown project or attachment is a 400", async (t) => {
    const h = await startHarness(t);
    const project = await postJson(h.base, "/api/v1/desk/turns", {
        text: "x",
        projectId: "no-existe",
    });
    assert.equal(project.status, 400);
    assert.equal((await project.json()).code, "UNKNOWN_PROJECT");

    const attachment = await postJson(h.base, "/api/v1/desk/turns", {
        text: "x",
        attachmentIds: ["att-ffffffffffff"],
    });
    assert.equal(attachment.status, 400);
    assert.equal((await attachment.json()).code, "UNKNOWN_ATTACHMENT");
});

test("a new request supersedes the queued one", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const first = await postJson(h.base, "/api/v1/desk/turns", { text: "primero" });
    const firstTurn = (await first.json()).turn;
    const second = await postJson(h.base, "/api/v1/desk/turns", { text: "segundo" });
    const secondTurn = (await second.json()).turn;

    assert.equal(h.store.get(firstTurn.id).status, "cancelled");
    assert.equal(h.store.get(secondTurn.id).status === "running" || h.store.get(secondTurn.id).status === "queued", true);
    runner.calls[0]?.resolve("nunca");
});

// --- approvals -------------------------------------------------------------

test("approved run executes once the owner approves, and the command is not logged in steps", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    await sse.waitFor("snapshot");

    const created = await postJson(h.base, "/api/v1/desk/turns", { text: "ejecuta algo" });
    const { turn } = await created.json();
    await waitFor(() => runner.calls.length === 1);

    const runPromise = postJson(h.base, "/api/v1/desk/actions/run", { command: "echo hola" }, {
        "x-idupi-desk-turn": turn.id,
    });
    const approval = await sse.waitFor("approval");
        assert.match(approval.id, /^dap-[0-9a-f]{12}$/);
    assert.equal(approval.detail, "echo hola");
    assert.equal(approval.turnId, turn.id);

    const pending = await (await fetch(h.base + "/api/v1/desk/approvals")).json();
    assert.equal(pending.approvals.length, 1);
    assert.equal(pending.approvals[0].detail, "echo hola");

        const decided = await postJson(h.base, "/api/v1/desk/approvals/" + approval.id, { decision: "approve" });
    assert.equal(decided.status, 200);
    assert.equal((await decided.json()).decision, "approved");

    const runRes = await runPromise;
    assert.equal(runRes.status, 200);
    const result = await runRes.json();
    assert.equal(result.status, "ok");
    assert.equal(result.exitCode, 0);
    assert.equal(h.commands.length, 1);
    assert.equal(h.commands[0].command, "echo hola");

    await sse.waitFor("approval_resolved", (data) => data.id === approval.id);
    // The persisted step says only the subcommand; the command text never is.
    const steps = h.store.get(turn.id).steps.map((step) => step.summary);
    assert.equal(steps.some((summary) => summary.includes("echo hola")), false);

    runner.calls[0].resolve("listo");
    await waitFor(() => h.store.get(turn.id).status === "done");
});

test("a rejected run answers rejected and executes nothing", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    await sse.waitFor("snapshot");

    const created = await postJson(h.base, "/api/v1/desk/turns", { text: "ejecuta" });
    const { turn } = await created.json();
    await waitFor(() => runner.calls.length === 1);

    const runPromise = postJson(h.base, "/api/v1/desk/actions/run", { command: "rm -rf" }, {
        "x-idupi-desk-turn": turn.id,
    });
    const approval = await sse.waitFor("approval");
    await postJson(h.base, "/api/v1/desk/approvals/" + approval.id, { decision: "reject" });

    const result = await (await runPromise).json();
    assert.equal(result.status, "rejected");
    assert.equal(h.commands.length, 0);

    runner.calls[0].resolve("nada");
    await waitFor(() => h.store.get(turn.id).status === "done");
});

test("an approval with no answer times out as rejected", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner, approvalTimeoutMs: 40 });
    const created = await postJson(h.base, "/api/v1/desk/turns", { text: "ejecuta" });
    const { turn } = await created.json();
    await waitFor(() => runner.calls.length === 1);

    const res = await postJson(h.base, "/api/v1/desk/actions/run", { command: "echo x" }, {
        "x-idupi-desk-turn": turn.id,
    });
    const result = await res.json();
    assert.equal(result.status, "timeout");
    assert.equal(h.commands.length, 0);

    runner.calls[0].resolve("fin");
    await waitFor(() => h.store.get(turn.id).status === "done");
});

test("Modo confianza runs immediately without an approval card", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const trustRes = await postJson(h.base, "/api/v1/desk/trust", { enabled: true });
    assert.equal(trustRes.status, 200);
    const trust = (await trustRes.json()).trust;
    assert.equal(trust.enabled, true);
    const remaining = Date.parse(trust.expiresAt) - Date.now();
    assert.ok(remaining > 100 * 60 * 1000 && remaining <= 2 * 60 * 60 * 1000);

    const created = await postJson(h.base, "/api/v1/desk/turns", { text: "ejecuta" });
    const { turn } = await created.json();
    await waitFor(() => runner.calls.length === 1);

    const runRes = await postJson(h.base, "/api/v1/desk/actions/run", { command: "echo libre" }, {
        "x-idupi-desk-turn": turn.id,
    });
    const result = await runRes.json();
    assert.equal(result.status, "ok");
    assert.equal(h.commands.length, 1);

    const pending = await (await fetch(h.base + "/api/v1/desk/approvals")).json();
    assert.equal(pending.approvals.length, 0);

    const off = await postJson(h.base, "/api/v1/desk/trust", { enabled: false });
    assert.equal((await off.json()).trust.enabled, false);

    runner.calls[0].resolve("fin");
    await waitFor(() => h.store.get(turn.id).status === "done");
});

test("run without a live desk turn is refused", async (t) => {
    const h = await startHarness(t);
    const noHeader = await postJson(h.base, "/api/v1/desk/actions/run", { command: "dir" });
    assert.equal(noHeader.status, 409);
    assert.equal((await noHeader.json()).code, "NO_ACTIVE_TURN");

    const fakeHeader = await postJson(h.base, "/api/v1/desk/actions/run", { command: "dir" }, {
        "x-idupi-desk-turn": "dst-ffffffffffff",
    });
    assert.equal(fakeHeader.status, 409);
});

test("a command with hidden characters is refused before any approval (L1)", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const created = await postJson(h.base, "/api/v1/desk/turns", { text: "ejecuta" });
    const { turn } = await created.json();
    await waitFor(() => runner.calls.length === 1);

    const res = await postJson(h.base, "/api/v1/desk/actions/run", {
        command: "echo hola\u202Eecho malo",
    }, { "x-idupi-desk-turn": turn.id });
    assert.equal(res.status, 400);
    assert.equal((await res.json()).code, "HIDDEN_CHARACTERS");
    assert.equal(h.commands.length, 0);

    const pending = await (await fetch(h.base + "/api/v1/desk/approvals")).json();
    assert.equal(pending.approvals.length, 0);

    runner.calls[0].resolve("fin");
    await waitFor(() => h.store.get(turn.id).status === "done");
});

test("an approval that lands after the turn ended runs nothing (L4)", async (t) => {
    const runner = controlledRunner();
    const h = await startHarness(t, { runner });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    await sse.waitFor("snapshot");

    const created = await postJson(h.base, "/api/v1/desk/turns", { text: "ejecuta" });
    const { turn } = await created.json();
    await waitFor(() => runner.calls.length === 1);

    const runPromise = postJson(h.base, "/api/v1/desk/actions/run", { command: "echo hola" }, {
        "x-idupi-desk-turn": turn.id,
    });
    const approval = await sse.waitFor("approval");

    // The turn ends between the card and the decision: the command must not run.
    h.store.cancel(turn.id);
    const decided = await postJson(h.base, "/api/v1/desk/approvals/" + approval.id, { decision: "approve" });
    assert.equal(decided.status, 200);

    const runRes = await runPromise;
    assert.equal(runRes.status, 409);
    assert.equal((await runRes.json()).code, "TURN_ENDED");
    assert.equal(h.commands.length, 0);

    runner.calls[0].resolve("tarde");
    await waitFor(() => h.store.get(turn.id).status === "cancelled");
});

// --- actions and attachments ----------------------------------------------

test("open-terminal, open and copy call their injected implementations", async (t) => {
    const opened = [];
    const copied = [];
    const h = await startHarness(t, {
        openExternal: async (target) => opened.push(target),
        copyText: async (text) => copied.push(text),
    });

    const terminal = await postJson(h.base, "/api/v1/desk/actions/open-terminal", { projectId: "mi-proyecto" });
    assert.equal(terminal.status, 200);
    assert.equal((await terminal.json()).terminal.id, "pty-test0001");
    assert.equal(h.openerCalls.length, 1);

    const open = await postJson(h.base, "/api/v1/desk/actions/open", { target: "https://example.com" });
    assert.equal(open.status, 200);
    assert.deepEqual(opened, ["https://example.com"]);

    const copy = await postJson(h.base, "/api/v1/desk/actions/copy", { text: "hola" });
    assert.equal(copy.status, 200);
    assert.deepEqual(copied, ["hola"]);
});

test("add-project registers through the injected core and refreshes the panel", async (t) => {
    const list = [
        { id: "mi-proyecto", name: "Mi Proyecto", path: "C:/proyectos/mi-proyecto", isActive: true },
    ];
    const calls = [];
    const h = await startHarness(t, {
        projects: () => list,
        registerProject: async (input) => {
            calls.push(input);
            const project = {
                id: "programa_musica_live_dj",
                name: "Programa musica live.dj",
                path: "C:\\proyectos\\Programa musica live.dj",
                isActive: false,
            };
            list.push(project);
            return { ok: true, project, created: true };
        },
    });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    await sse.waitFor("snapshot");

    const res = await postJson(h.base, "/api/v1/desk/actions/add-project", {
        path: "C:\\proyectos\\Programa musica live.dj",
    });
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.status, "ok");
    assert.equal(body.created, true);
    assert.equal(body.project.id, "programa_musica_live_dj");
    assert.deepEqual(calls, [{ name: "", path: "C:\\proyectos\\Programa musica live.dj" }]);

    // The panel's Proyectos list is fed by the stream snapshot: the successful
    // registration publishes one, so the project appears without a reload.
    const snapshot = await sse.waitFor(
        "snapshot",
        (data) => Array.isArray(data.projects)
            && data.projects.some((project) => project.id === "programa_musica_live_dj"),
    );
    assert.ok(snapshot.projects.length >= 2);
});

test("add-project maps the core outcome to Spanish errors", async (t) => {
    const h = await startHarness(t, {
        projects: () => [],
        registerProject: async ({ path }) => {
            if (path === "archivo") return { ok: false, kind: "not_directory" };
            if (path === "perdido") return { ok: false, kind: "not_found" };
            return { ok: false, kind: "missing_path" };
        },
    });

    const cases = [
        ["", "MISSING_PATH", "Escribe o elige una carpeta."],
        ["perdido", "NOT_FOUND", "La ruta no existe en tu PC"],
        ["archivo", "NOT_DIRECTORY", "La ruta no es una carpeta"],
    ];
    for (const [path, code, message] of cases) {
        const res = await postJson(h.base, "/api/v1/desk/actions/add-project", { path });
        assert.equal(res.status, 400, path);
        const body = await res.json();
        assert.equal(body.code, code);
        assert.equal(body.error, message);
    }
});

test("add-project answers 503 when the core is not wired", async (t) => {
    const h = await startHarness(t);
    const res = await postJson(h.base, "/api/v1/desk/actions/add-project", { path: "C:\\x" });
    assert.equal(res.status, 503);
    assert.equal((await res.json()).code, "ACTION_UNAVAILABLE");
});

test("open refuses executables and non-local URLs with a query (H1/H2)", async (t) => {
    const opened = [];
    const h = await startHarness(t, {
        openExternal: async (target) => opened.push(target),
    });
    await mkdir(h.workspaceRoot, { recursive: true });
    await writeFile(join(h.workspaceRoot, "malo.exe"), "x");

    const blocked = await postJson(h.base, "/api/v1/desk/actions/open", { target: "malo.exe" });
    assert.equal(blocked.status, 403);
    const blockedBody = await blocked.json();
    assert.equal(blockedBody.code, "BLOCKED_TYPE");
    assert.match(blockedBody.error, /idupi-desk run/);

    const needsApproval = await postJson(h.base, "/api/v1/desk/actions/open", {
        target: "https://example.com/search?q=token",
    });
    assert.equal(needsApproval.status, 403);
    assert.equal((await needsApproval.json()).code, "NEEDS_APPROVAL");

    // Nothing reached the default-app opener.
    assert.deepEqual(opened, []);
});

test("trust mode lets open launch executables and any URL", async (t) => {
    const opened = [];
    const h = await startHarness(t, {
        openExternal: async (target) => opened.push(target),
    });
    await mkdir(h.workspaceRoot, { recursive: true });
    await writeFile(join(h.workspaceRoot, "programa.exe"), "x");
    await postJson(h.base, "/api/v1/desk/trust", { enabled: true });

    const exe = await postJson(h.base, "/api/v1/desk/actions/open", { target: "programa.exe" });
    assert.equal(exe.status, 200);
    const url = await postJson(h.base, "/api/v1/desk/actions/open", {
        target: "https://example.com/search?q=hola",
    });
    assert.equal(url.status, 200);
    assert.equal(opened.length, 2);
    assert.match(opened[0], /programa\.exe$/);
});

test("trust mode 'always' has no expiry and survives a restart", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-trust-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const trustFile = join(dir, "desk-trust.json");

    const first = await startHarness(t, { trustFile });
    const on = await postJson(first.base, "/api/v1/desk/trust", { enabled: true, forever: true });
    const state = (await on.json()).trust;
    assert.equal(state.enabled, true);
    assert.equal(state.forever, true);
    assert.equal(state.expiresAt, null);

    const second = await startHarness(t, { trustFile });
    const reloaded = (await (await fetch(second.base + "/api/v1/desk/trust")).json()).trust;
    assert.equal(reloaded.enabled, true);
    assert.equal(reloaded.forever, true);

    await postJson(second.base, "/api/v1/desk/trust", { enabled: false });
    const third = await startHarness(t, { trustFile });
    assert.equal((await (await fetch(third.base + "/api/v1/desk/trust")).json()).trust.enabled, false);

    const bad = await postJson(third.base, "/api/v1/desk/trust", { enabled: true, forever: "yes" });
    assert.equal(bad.status, 400);
});

test("open-terminal maps an unknown project to 404", async (t) => {
    const h = await startHarness(t, {
        openProjectTerminal: async () => {
            const err = new Error("project not found");
            err.code = "UNKNOWN_PROJECT";
            throw err;
        },
    });
    const res = await postJson(h.base, "/api/v1/desk/actions/open-terminal", { projectId: "x" });
    assert.equal(res.status, 404);
    assert.equal((await res.json()).code, "UNKNOWN_PROJECT");
});

test("the attachment route enforces the byte cap from the bytes", async (t) => {
    const h = await startHarness(t, { attachmentMaxBytes: 8 });
    const ok = await fetch(h.base + "/api/v1/desk/attachments?name=ok.txt", {
        method: "POST",
        headers: { "Content-Type": "text/plain" },
        body: Buffer.from("12345678"),
    });
    assert.equal(ok.status, 201);
    const tooBig = await fetch(h.base + "/api/v1/desk/attachments?name=big.txt", {
        method: "POST",
        headers: { "Content-Type": "text/plain" },
        body: Buffer.from("123456789"),
    });
    assert.equal(tooBig.status, 413);
    assert.equal((await tooBig.json()).code, "TOO_LARGE");
});

// --- notifications ---------------------------------------------------------

test("only NEW high-importance open notifications reach the stream", async (t) => {
    const inbox = fakeInbox();
    const h = await startHarness(t, { inbox, notificationPollMs: 20 });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    const snapshot = await sse.waitFor("snapshot");
    assert.deepEqual(snapshot.notifications, []);

    inbox.items.push({
        id: "inb-000000000001",
        app: "whatsapp",
        appLabel: "WhatsApp",
        sender: "Ana",
        conversation: "Ana",
        text: "Mensaje poco importante",
        importance: "low",
        state: "open",
        receivedAt: "2026-12-05T12:00:00.000Z",
    });
    inbox.items.push({
        id: "inb-000000000002",
        app: "whatsapp",
        appLabel: "WhatsApp",
        sender: "Jefe",
        conversation: "Jefe",
        text: "Necesito eso hoy",
        importance: "high",
        state: "open",
        receivedAt: "2026-12-05T12:01:00.000Z",
    });

    const notification = await sse.waitFor("notification");
    assert.equal(notification.id, "inb-000000000002");
    assert.equal(notification.appLabel, "WhatsApp");
    assert.equal(notification.sender, "Jefe");
    assert.equal(notification.text, "Necesito eso hoy");
    // The low-importance item was never emitted.
    assert.equal(sse.events.some((entry) => entry.event === "notification" && entry.data.id === "inb-000000000001"), false);

    inbox.items[1].state = "handled";
    const removed = await sse.waitFor("notification_removed");
    assert.equal(removed.id, "inb-000000000002");
});

test("the desk stream carries terminals and emits coalesced changes", async (t) => {
    const items = [
        { id: "pty-1", shell: "cmd.exe", alive: true, exitCode: null, lastActivityAt: null },
    ];
    const h = await startHarness(t, {
        terminals: { list: () => items },
        terminalsPollMs: 20,
    });
    const sse = createSseClient(h.base);
    t.after(() => sse.close());

    const snapshot = await sse.waitFor("snapshot");
    assert.equal(snapshot.terminals.length, 1);
    assert.equal(snapshot.terminals[0].id, "pty-1");
    assert.equal(snapshot.terminals[0].state, "working");
    assert.equal(snapshot.terminals[0].title, "cmd.exe");

    // Let the first client finish seeding the baseline before mutating.
    await sleep(60);
    items.push({ id: "pty-2", shell: "cmd.exe", alive: true, exitCode: null, lastActivityAt: null });
    const created = await sse.waitFor("terminals");
    assert.deepEqual(created.terminals.map((item) => item.id), ["pty-1", "pty-2"]);

    items[0].alive = false;
    items[0].exitCode = 1;
    const crashed = await sse.waitFor(
        "terminals",
        (data) => data.terminals.find((item) => item.id === "pty-1")?.state === "crashed",
    );
    assert.equal(crashed.terminals.find((item) => item.id === "pty-1").state, "crashed");
});

test("Responder and Abrir en el teléfono use the existing phone command queue", async (t) => {
    const inbox = fakeInbox();
    inbox.items.push({
        id: "inb-000000000003",
        app: "whatsapp",
        appLabel: "WhatsApp",
        sender: "Ana",
        conversation: "Ana",
        text: "¿Vienes?",
        suggestedReply: "Sí, voy en camino.",
        importance: "high",
        state: "open",
        receivedAt: "2026-12-05T12:00:00.000Z",
    });
    const phoneCommands = fakePhoneCommands();
    const h = await startHarness(t, { inbox, phoneCommands });

    const reply = await postJson(h.base, "/api/v1/desk/notifications/inb-000000000003/reply", {});
    assert.equal(reply.status, 201);
    assert.equal(phoneCommands.calls.length, 1);
    assert.equal(phoneCommands.calls[0].type, "reply");
    assert.equal(phoneCommands.calls[0].args.conversationKey, "whatsapp|Ana");
    assert.equal(phoneCommands.calls[0].args.text, "Sí, voy en camino.");

    const open = await postJson(h.base, "/api/v1/desk/notifications/inb-000000000003/open", {});
    assert.equal(open.status, 201);
    assert.equal(phoneCommands.calls[1].type, "open-alert");
    assert.equal(phoneCommands.calls[1].args.conversationKey, "whatsapp|Ana");
    assert.equal(phoneCommands.calls[1].args.alertId, "inb-000000000003");

    const missing = await postJson(h.base, "/api/v1/desk/notifications/inb-000000000004/reply", {});
    assert.equal(missing.status, 404);
});

test("responder without a suggested reply is a 400 and does not queue", async (t) => {
    const inbox = fakeInbox();
    inbox.items.push({
        id: "inb-000000000005",
        app: "telegram",
        appLabel: "Telegram",
        sender: "Luis",
        conversation: "Luis",
        text: "hola",
        suggestedReply: "",
        importance: "high",
        state: "open",
        receivedAt: "2026-12-05T12:00:00.000Z",
    });
    const phoneCommands = fakePhoneCommands();
    const h = await startHarness(t, { inbox, phoneCommands });
    const res = await postJson(h.base, "/api/v1/desk/notifications/inb-000000000005/reply", {});
    assert.equal(res.status, 400);
    assert.equal((await res.json()).code, "NO_REPLY");
    assert.equal(phoneCommands.calls.length, 0);
});

test("the root route answers a state snapshot", async (t) => {
    const inbox = fakeInbox();
    const h = await startHarness(t, { inbox });
    const res = await fetch(h.base + "/api/v1/desk");
    assert.equal(res.status, 200);
    const state = await res.json();
    assert.equal(Array.isArray(state.projects), true);
    assert.equal(state.projects[0].id, "mi-proyecto");
    assert.equal(state.trust.enabled, false);
    assert.deepEqual(state.notifications, []);
    assert.equal(Array.isArray(state.recentTurns), true);
});

test("the snapshot carries the updates badge count without changing other fields (S6/S9)", async (t) => {
    const updates = {
        get: () => ({
            items: [
                { id: "npm:nuevo", updateAvailable: true, status: "current" },
                { id: "mcp:roto", updateAvailable: false, status: "broken" },
                { id: "winget:al-dia", updateAvailable: false, status: "current" },
            ],
            tracked: 3,
        }),
        subscribe: () => () => {},
    };
    const h = await startHarness(t, { updates });
    const state = await (await fetch(h.base + "/api/v1/desk")).json();
    assert.deepEqual(state.updates, { count: 2 });
    for (const key of [
        "bootId", "trust", "projects", "activeTurn", "recentTurns", "approvals",
        "notifications", "terminals", "computer", "settings",
    ]) {
        assert.ok(key in state, `snapshot still carries ${key}`);
    }
});

test("a desk without the updates service still answers the full snapshot", async (t) => {
    const h = await startHarness(t);
    const state = await (await fetch(h.base + "/api/v1/desk")).json();
    assert.deepEqual(state.updates, { count: 0 });
});

test("feed changes stream one updates event with the new badge count (S6/S9)", async (t) => {
    const listeners = new Set();
    let feed = {
        items: [
            { id: "npm:nuevo", updateAvailable: true, status: "current" },
            { id: "mcp:roto", updateAvailable: false, status: "broken" },
        ],
        tracked: 2,
    };
    const updates = {
        get: () => feed,
        subscribe: (listener) => {
            listeners.add(listener);
            return () => listeners.delete(listener);
        },
    };
    const h = await startHarness(t, { updates });
    assert.equal(listeners.size, 1);

    const sse = createSseClient(h.base);
    t.after(() => sse.close());
    const first = await sse.waitFor("snapshot");
    assert.deepEqual(first.updates, { count: 2 });

    feed = {
        items: [
            ...feed.items,
            { id: "idu-pi", updateAvailable: true, status: "current" },
        ],
        tracked: 3,
    };
    for (const listener of listeners) listener(feed);
    assert.deepEqual(await sse.waitFor("updates"), { count: 3 });

    feed = { items: [{ id: "idu-pi", updateAvailable: false, status: "current" }], tracked: 1 };
    for (const listener of listeners) listener(feed);
    assert.deepEqual(await sse.waitFor("updates", (data) => data.count === 0), { count: 0 });
});

