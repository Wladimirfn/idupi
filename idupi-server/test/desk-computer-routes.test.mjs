// Route tests for desk computer use (G5a).
//
// A real http.Server wires the handler exactly as index.mjs does; the screen
// helper is a fake, so the owner's desktop is never captured or clicked. These
// tests pin the HTTP contract: the live-turn header, the owner approval card,
// the panic-stop route (no turn header), and the "computer unavailable" answer.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createPhoneAgentTurnStore } from "../lib/phone-agent-turns.mjs";
import { DESK_TURN_ID_PATTERN, createDeskRoutes } from "../lib/desk-routes.mjs";
import { DESK_TURN_HEADER } from "../lib/desk-agent.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitFor(predicate, { timeoutMs = 3000 } = {}) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
        if (await predicate()) return;
        await sleep(10);
    }
    throw new Error("condition was not met in time");
}

function fakeHelper({ monitors = [
    { id: 0, name: "primary", primary: true, x: 0, y: 0, width: 2560, height: 1440, scaleFactor: 1.5 },
], screenshot = null } = {}) {
    const calls = [];
    return {
        calls,
        monitors: async () => monitors,
        window: async (options = {}) => {
            calls.push({ kind: "window", options });
            return {
                window: { title: "Calculadora", process: "CalculatorApp.exe", pid: 1 },
                foreground: { title: "Calculadora", process: "CalculatorApp.exe", pid: 1 },
            };
        },
        input: async (payload) => {
            calls.push({ kind: "input", payload });
            return { ok: true };
        },
        screenshot: async (options) => {
            calls.push({ kind: "screenshot", options });
            if (typeof screenshot === "function") return screenshot(options);
            return {
                ok: true,
                width: 1280,
                height: 720,
                source: { x: 0, y: 0, width: 2560, height: 1440 },
            };
        },
    };
}

function pendingRunner() {
    const state = { started: null };
    return {
        state,
        supportsDeskTurn: () => true,
        runDeskTurn: (config, input) => new Promise((resolve, reject) => {
            state.started = { config, input, resolve, reject };
        }),
    };
}

async function startHarness(t, { computer = { helper: fakeHelper() } } = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-computer-routes-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const store = createPhoneAgentTurnStore({
        dataDir: dir,
        fileName: "desk-agent-turns.json",
        idPrefix: "dst",
        idPattern: DESK_TURN_ID_PATTERN,
        log: silentLog,
    });
    const runner = pendingRunner();
    const handle = createDeskRoutes({
        store,
        runner,
        getConfig: () => ({ agent: "claude", model: "claude-sonnet-5-5", effort: "medium" }),
        workspaceRoot: join(dir, "desk"),
        computer,
        approvalTimeoutMs: 1000,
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
    t.after(async () => {
        handle.stop();
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });
    return { base: `http://127.0.0.1:${server.address().port}`, runner, store, handle };
}

function postJson(base, path, body, headers = {}) {
    return fetch(base + path, {
        method: "POST",
        headers: { "Content-Type": "application/json", ...headers },
        body: JSON.stringify(body ?? {}),
    });
}

async function runningTurn(h) {
    const res = await postJson(h.base, "/api/v1/desk/turns", { text: "abre la calculadora" });
    assert.equal(res.status, 202);
    const { turn } = await res.json();
    await waitFor(() => h.runner.state.started !== null);
    return turn;
}

test("a computer action needs a live desk turn header", async (t) => {
    const h = await startHarness(t);
    const res = await postJson(h.base, "/api/v1/desk/computer/screenshot", {});
    assert.equal(res.status, 409);
    assert.equal((await res.json()).code, "NO_ACTIVE_TURN");
});

test("the first screenshot parks the owner grant and answers after approval", async (t) => {
    const h = await startHarness(t);
    const turn = await runningTurn(h);

    const pending = postJson(h.base, "/api/v1/desk/computer/screenshot", {}, {
        [DESK_TURN_HEADER]: turn.id,
    });
    let approvals = [];
    await waitFor(async () => {
        const list = await fetch(h.base + "/api/v1/desk/approvals").then((r) => r.json());
        approvals = list.approvals;
        return approvals.length === 1;
    });
    assert.equal(approvals[0].title, "IDUPI quiere usar tu PC");
    assert.equal(approvals[0].kind, "computer");
    assert.equal(approvals[0].turnId, turn.id);

    const approve = await postJson(h.base, `/api/v1/desk/approvals/${approvals[0].id}`, {
        decision: "approve",
    });
    assert.equal(approve.status, 200);

    const res = await pending;
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.ok, true);
    assert.equal(body.width, 1280);
    assert.match(body.path, /computer[\\/]captura-/);
    assert.equal(body.screen.width, 2560);
});

test("the screenshot route forwards --desktop and --monitor to the helper", async (t) => {
    const helper = fakeHelper({
        monitors: [
            { id: 0, name: "primary", primary: true, x: 0, y: 0, width: 2560, height: 1440, scaleFactor: 1.5 },
            { id: 1, name: "right", primary: false, x: 2560, y: 0, width: 1920, height: 1080, scaleFactor: 1 },
        ],
        screenshot: (options) => ({
            ok: true,
            width: 1280,
            height: 720,
            source: options.mode === "monitor"
                ? { x: 2560, y: 0, width: 1920, height: 1080 }
                : { x: 0, y: 0, width: 4480, height: 1440 },
        }),
    });
    const h = await startHarness(t, { computer: { helper } });
    const turn = await runningTurn(h);
    const headers = { [DESK_TURN_HEADER]: turn.id };

    const desktopPending = postJson(h.base, "/api/v1/desk/computer/screenshot", { desktop: true }, headers);
    let approvals = [];
    await waitFor(async () => {
        const list = await fetch(h.base + "/api/v1/desk/approvals").then((r) => r.json());
        approvals = list.approvals;
        return approvals.length === 1;
    });
    await postJson(h.base, `/api/v1/desk/approvals/${approvals[0].id}`, { decision: "approve" });
    assert.equal((await desktopPending).status, 200);
    let call = helper.calls.filter((entry) => entry.kind === "screenshot").at(-1);
    assert.equal(call.options.mode, "desktop");

    const monitorRes = await postJson(
        h.base,
        "/api/v1/desk/computer/screenshot",
        { monitor: 1 },
        headers,
    );
    assert.equal(monitorRes.status, 200);
    const body = await monitorRes.json();
    assert.equal(body.mode, "monitor");
    assert.equal(body.monitor, 1);
    call = helper.calls.filter((entry) => entry.kind === "screenshot").at(-1);
    assert.equal(call.options.mode, "monitor");
    assert.equal(call.options.monitor, 1);

    const bad = await postJson(
        h.base,
        "/api/v1/desk/computer/screenshot",
        { monitor: 9 },
        headers,
    );
    assert.equal(bad.status, 400);
    assert.equal((await bad.json()).code, "INVALID_MONITOR");
});

test("an action without a prior screenshot is refused after the grant", async (t) => {
    const h = await startHarness(t);
    const turn = await runningTurn(h);
    const pending = postJson(h.base, "/api/v1/desk/computer/move", { x: 1, y: 1 }, {
        [DESK_TURN_HEADER]: turn.id,
    });
    let approvals = [];
    await waitFor(async () => {
        const list = await fetch(h.base + "/api/v1/desk/approvals").then((r) => r.json());
        approvals = list.approvals;
        return approvals.length === 1;
    });
    await postJson(h.base, `/api/v1/desk/approvals/${approvals[0].id}`, { decision: "approve" });
    const res = await pending;
    assert.equal(res.status, 400);
    assert.equal((await res.json()).code, "NO_SHOT");
});

test("panic stop works without a turn header and halts later actions", async (t) => {
    const h = await startHarness(t);
    const turn = await runningTurn(h);
    const stop = await postJson(h.base, "/api/v1/desk/computer/stop", {});
    assert.equal(stop.status, 200);
    assert.equal((await stop.json()).stopped, true);
    const res = await postJson(h.base, "/api/v1/desk/computer/click", { x: 1, y: 1 }, {
        [DESK_TURN_HEADER]: turn.id,
    });
    assert.equal(res.status, 409);
    assert.equal((await res.json()).code, "STOPPED");
});

test("the snapshot advertises the computer state and keep preference", async (t) => {
    const h = await startHarness(t);
    const snapshot = await fetch(h.base + "/api/v1/desk").then((r) => r.json());
    assert.equal(snapshot.computer.active, false);
    assert.equal(snapshot.computer.keepScreenshots, false);
    const keep = await postJson(h.base, "/api/v1/desk/computer/keep", { enabled: true });
    assert.equal(keep.status, 200);
    assert.equal((await keep.json()).keepScreenshots, true);
    const state = await fetch(h.base + "/api/v1/desk/computer/state").then((r) => r.json());
    assert.equal(state.keepScreenshots, true);
});

test("without a helper the computer routes answer COMPUTER_UNAVAILABLE", async (t) => {
    const h = await startHarness(t, { computer: null });
    const turn = await runningTurn(h);
    const res = await postJson(h.base, "/api/v1/desk/computer/screenshot", {}, {
        [DESK_TURN_HEADER]: turn.id,
    });
    assert.equal(res.status, 503);
    assert.equal((await res.json()).code, "COMPUTER_UNAVAILABLE");
});
