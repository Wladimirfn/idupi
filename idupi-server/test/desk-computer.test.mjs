// Tests for the desk computer-use core (G5a).
//
// Everything is faked: no real screen, mouse, keyboard, PowerShell, approval
// panel or server. The pure classifiers and mappers are exercised directly;
// the service is driven through a fake helper so the safety rules (grant,
// blocklist, risk, rate limit, panic stop, cleanup) are pinned without touching
// the owner's desktop.

import test from "node:test";
import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    DEFAULT_PANEL_SETTLE_MS,
    MAX_ACTIONS_PER_SECOND,
    MAX_BATCH_STEPS,
    _setAppCatalogSpawnerForTest,
    classifyBlockedWindow,
    classifyRiskText,
    classifyRiskWindow,
    cleanBrowserTabTitle,
    createActionLimiter,
    createDefaultAppCatalog,
    createDeskComputer,
    isLaunchableExePath,
    mapShotPoint,
    matchApp,
    monitorForWindow,
    parseAppCatalogJson,
    parseBrowserTabsJson,
    parseKeyCombo,
    physicalToMonitorPoint,
    validateBatchSteps,
    validateComputerStep,
    virtualBounds,
} from "../lib/desk-computer.mjs";

const TURN = "dst-0123456789ab";

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitFor(predicate, { timeoutMs = 2000 } = {}) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
        if (predicate()) return;
        await sleep(5);
    }
    throw new Error("condition was not met in time");
}

// --- fakes -----------------------------------------------------------------

function fakeMonitors() {
    return [{ id: 0, name: "\\\\.\\DISPLAY1", primary: true, x: 0, y: 0, width: 2560, height: 1440, scaleFactor: 1.5 }];
}

function fakeWindow(title = "Editor", process = "Code.exe") {
    return {
        window: { title, process, pid: 10 },
        foreground: { title, process, pid: 10 },
    };
}

function fakeHelper({ windowInfo = fakeWindow(), monitors = fakeMonitors(), screenshot } = {}) {
    const calls = [];
    return {
        calls,
        monitors: async () => monitors,
        window: async (options = {}) => {
            calls.push({ kind: "window", options });
            return typeof windowInfo === "function" ? windowInfo(options) : windowInfo;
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

/** Approval registry whose cards are answered as soon as they are created. */
function autoApprovals(decision = { approved: true, source: "owner" }) {
    const entries = [];
    return {
        entries,
        register(input) {
            const approval = {
                id: `dap-${String(entries.length + 1).padStart(12, "0")}`,
                ...input,
            };
            let resolveWait;
            const wait = new Promise((resolve) => {
                resolveWait = resolve;
            });
            entries.push({ approval, resolve: resolveWait });
            queueMicrotask(() => resolveWait(decision));
            return { approval, wait };
        },
        resolve(id, approved) {
            const entry = entries.find((item) => item.approval.id === id);
            if (!entry) return { ok: false, status: 404 };
            entry.resolve({ approved, source: "owner" });
            return { ok: true };
        },
        last() {
            return entries[entries.length - 1] ?? null;
        },
    };
}

/** Approval registry that waits for the test to answer. */
function manualApprovals() {
    const entries = [];
    return {
        entries,
        register(input) {
            const approval = {
                id: `dap-${String(entries.length + 1).padStart(12, "0")}`,
                ...input,
            };
            let resolveWait;
            const wait = new Promise((resolve) => {
                resolveWait = resolve;
            });
            entries.push({ approval, resolve: resolveWait });
            return { approval, wait };
        },
        resolve(id, approved) {
            const entry = entries.find((item) => item.approval.id === id);
            if (!entry) return { ok: false, status: 404 };
            entry.resolve({ approved, source: "owner" });
            return { ok: true };
        },
    };
}

async function makeService(t, { approvals = autoApprovals(), trust = () => false, ...rest } = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-computer-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const helper = rest.helper ?? fakeHelper(rest.helperOptions ?? {});
    const service = createDeskComputer({
        helper,
        workspaceRoot: dir,
        approvals,
        trust,
        publish: rest.publish ?? (() => {}),
        keepFile: rest.keepFile ?? null,
        tools: rest.tools ?? null,
        now: rest.now ?? (() => Date.now()),
        // Deterministic: the structural waits (drag, panel settle) resolve
        // immediately unless a test records them.
        wait: rest.wait ?? (async () => {}),
        panelSettleMs: rest.panelSettleMs,
        hasPanelViewer: rest.hasPanelViewer ?? null,
    });
    service.dir = dir;
    service.helper = helper;
    service.approvals = approvals;
    return service;
}

// --- coordinate mapping ----------------------------------------------------

test("screenshot coordinates map through the shot scale to the monitor", () => {
    const shot = { shotWidth: 1280, shotHeight: 720, source: { x: 0, y: 0, width: 2560, height: 1440 } };
    const center = mapShotPoint({ x: 640, y: 360 }, shot, fakeMonitors());
    assert.equal(center.ok, true);
    assert.equal(center.monitorIndex, 0);
    assert.equal(center.physicalX, 1281);
    assert.equal(center.physicalY, 721);
    assert.ok(Math.abs(center.nx - 0.5) < 0.002);
    assert.ok(Math.abs(center.ny - 0.5) < 0.002);

    const corner = mapShotPoint({ x: 0, y: 0 }, shot, fakeMonitors());
    assert.equal(corner.physicalX, 1);
    assert.equal(corner.physicalY, 1);
    assert.ok(corner.nx < 0.001);
    assert.ok(corner.ny < 0.001);
});

test("a left monitor with negative origin maps to its own index", () => {
    const monitors = [
        { id: 0, name: "left", primary: false, x: -1920, y: 0, width: 1920, height: 1080 },
        { id: 1, name: "right", primary: true, x: 0, y: 0, width: 1920, height: 1080 },
    ];
    const virtual = virtualBounds(monitors);
    assert.deepEqual(virtual, { x: -1920, y: 0, width: 3840, height: 1080 });
    const shot = { shotWidth: 1920, shotHeight: 540, source: virtual };
    const left = mapShotPoint({ x: 0, y: 270 }, shot, monitors);
    assert.equal(left.monitorIndex, 0);
    assert.equal(left.physicalX, -1919);
    const right = mapShotPoint({ x: 1919, y: 270 }, shot, monitors);
    assert.equal(right.monitorIndex, 1);
    assert.equal(right.physicalX, 1919);
});

test("window shots map against their own source rect", () => {
    const shot = { shotWidth: 640, shotHeight: 320, source: { x: 100, y: 200, width: 1280, height: 640 } };
    const point = mapShotPoint({ x: 320, y: 160 }, shot, fakeMonitors());
    assert.equal(point.ok, true);
    assert.equal(point.physicalX, 741);
    assert.equal(point.physicalY, 521);
});

test("the foreground window picks its monitor, negative origin included", () => {
    const monitors = [
        { id: 0, primary: false, x: -1920, y: 0, width: 1920, height: 1080 },
        { id: 1, primary: true, x: 0, y: 0, width: 2560, height: 1440 },
    ];
    assert.equal(monitorForWindow({ x: -1800, y: 100, width: 900, height: 700 }, monitors).id, 0);
    // Straddling the seam: the larger visible area wins.
    assert.equal(monitorForWindow({ x: 1650, y: 100, width: 800, height: 600 }, monitors).id, 1);
    assert.equal(monitorForWindow(null, monitors).id, 1);
    assert.equal(monitorForWindow({ width: 0, height: 0 }, monitors).id, 1);
    assert.equal(monitorForWindow({}, []), null);
});

test("out-of-range and malformed coordinates are refused", () => {
    const shot = { shotWidth: 100, shotHeight: 100, source: { x: 0, y: 0, width: 100, height: 100 } };
    assert.equal(mapShotPoint({ x: 100, y: 10 }, shot, fakeMonitors()).code, "INVALID_POINT");
    assert.equal(mapShotPoint({ x: -1, y: 10 }, shot, fakeMonitors()).code, "INVALID_POINT");
    assert.equal(mapShotPoint({ x: "a", y: 10 }, shot, fakeMonitors()).code, "INVALID_POINT");
    assert.equal(mapShotPoint({ x: 10, y: 10 }, null, fakeMonitors()).code, "NO_SHOT");
});

// --- blocklist -------------------------------------------------------------

test("password managers, UAC and credential dialogs are blocked by title and process", () => {
    assert.equal(classifyBlockedWindow({ title: "1Password", process: "1Password.exe" }), "password_manager");
    assert.equal(classifyBlockedWindow({ title: "Bitwarden - Mi caja", process: "Bitwarden.exe" }), "password_manager");
    assert.equal(classifyBlockedWindow({ title: "KeePassXC — base", process: "KeePassXC.exe" }), "password_manager");
    assert.equal(classifyBlockedWindow({ title: "LastPass", process: "chrome.exe" }), "password_manager");
    assert.equal(classifyBlockedWindow({ title: "Dashlane", process: "Dashlane.exe" }), "password_manager");
    assert.equal(classifyBlockedWindow({ title: "User Account Control", process: "consent.exe" }), "uac");
    assert.equal(classifyBlockedWindow({ title: "Control de cuentas de usuario", process: "consent.exe" }), "uac");
    assert.equal(classifyBlockedWindow({ title: "Windows Security", process: "SecurityHealthHost.exe" }), "credential");
    assert.equal(classifyBlockedWindow({ title: "Credential Manager", process: "rundll32.exe" }), "credential");
});

test("banking windows are blocked by title and ordinary windows are not", () => {
    assert.equal(classifyBlockedWindow({ title: "Chase Online - Chrome", process: "chrome.exe" }), "banking");
    assert.equal(classifyBlockedWindow({ title: "BBVA Net Cash", process: "chrome.exe" }), "banking");
    assert.equal(classifyBlockedWindow({ title: "Banca en línea", process: "msedge.exe" }), "banking");
    assert.equal(classifyBlockedWindow({ title: "Editor de código", process: "Code.exe" }), null);
    assert.equal(classifyBlockedWindow({ title: "", process: "" }), null);
    assert.equal(classifyBlockedWindow(null), null);
});

// --- risk classifier -------------------------------------------------------

test("risk words match whole words in English and Spanish", () => {
    assert.equal(classifyRiskText("Send"), "send");
    assert.equal(classifyRiskText("Pagar ahora"), "pagar");
    assert.equal(classifyRiskText("Eliminar conversación"), "eliminar");
    assert.equal(classifyRiskText("Proceed to Checkout"), "checkout");
    assert.equal(classifyRiskText("Place Order"), "place order");
    assert.equal(classifyRiskText("SENDER"), null);
    assert.equal(classifyRiskText("Paypal"), null);
    assert.equal(classifyRiskText("send-button"), "send");
    assert.equal(classifyRiskText("Comprar entradas"), "comprar");
    assert.equal(classifyRiskText("Confirmar transferencia"), "confirmar");
    assert.equal(classifyRiskText(""), null);
});

test("risk reads the window title only", () => {
    assert.equal(classifyRiskWindow({ title: "Pagar factura", process: "chrome.exe" }), "pagar");
    assert.equal(classifyRiskWindow({ title: "Editor", process: "send.exe" }), null);
    assert.equal(classifyRiskWindow(null), null);
});

// --- key combos ------------------------------------------------------------

test("key combos parse to virtual-key chords", () => {
    assert.deepEqual(parseKeyCombo("ctrl+s"), { ok: true, vk: 0x53, modifiers: [0x11], isEnter: false, key: "s" });
    const altTab = parseKeyCombo("alt+tab");
    assert.equal(altTab.ok, true);
    assert.equal(altTab.vk, 0x09);
    assert.equal(parseKeyCombo("enter").isEnter, true);
    assert.equal(parseKeyCombo("ctrl+shift+esc").modifiers.length, 2);
    assert.equal(parseKeyCombo("win+r").vk, 0x52);
    assert.equal(parseKeyCombo("f12").vk, 0x7b);
});

test("a lone modifier is one atomic key tap", () => {
    for (const [combo, vk] of [
        ["win", 0x5b],
        ["windows", 0x5b],
        ["super", 0x5b],
        ["meta", 0x5b],
        ["ctrl", 0x11],
        ["alt", 0x12],
        ["shift", 0x10],
    ]) {
        assert.deepEqual(parseKeyCombo(combo), {
            ok: true,
            vk,
            modifiers: [],
            isEnter: false,
            key: combo,
        }, combo);
    }
    assert.equal(parseKeyCombo(" WIN ").vk, 0x5b);
});

test("key combos reject malformed or unknown chords", () => {
    for (const combo of ["", "ctrl+alt", "ctrl+shift", "alt+win", "ctrl++a", "ctrl+notakey", "ctrl+a+b", "a b"]) {
        assert.equal(parseKeyCombo(combo).ok, false, combo);
    }
});

// --- action validation -----------------------------------------------------

test("action bodies are validated before anything runs", () => {
    assert.equal(validateComputerStep({ action: "click", x: 10, y: 20 }).params.button, "left");
    assert.equal(validateComputerStep({ action: "click", x: 10, y: 20, right: true }).params.button, "right");
    assert.equal(validateComputerStep({ action: "type", text: "hola" }).ok, true);
    assert.equal(validateComputerStep({ action: "type", text: "a\nb" }).code, "INVALID_TEXT");
    assert.equal(validateComputerStep({ action: "scroll", dx: 0, dy: 0 }).code, "INVALID_SCROLL");
    assert.equal(validateComputerStep({ action: "batch" }).code, "UNKNOWN_ACTION");
    assert.equal(validateComputerStep(null).code, "INVALID_STEP");
});

test("a batch is capped at the documented step count", () => {
    const step = { action: "move", x: 1, y: 1 };
    assert.equal(validateBatchSteps(Array.from({ length: MAX_BATCH_STEPS }, () => step)).ok, true);
    assert.equal(
        validateBatchSteps(Array.from({ length: MAX_BATCH_STEPS + 1 }, () => step)).code,
        "INVALID_BATCH",
    );
    assert.equal(validateBatchSteps([]).code, "INVALID_BATCH");
});

// --- rate limit ------------------------------------------------------------

test("the limiter allows ten actions per second and refuses the eleventh", () => {
    let clock = 0;
    const limiter = createActionLimiter({ now: () => clock });
    for (let index = 0; index < MAX_ACTIONS_PER_SECOND; index += 1) {
        assert.equal(limiter.allow(TURN).ok, true);
    }
    assert.equal(limiter.allow(TURN).code, "RATE_LIMIT");
    clock = 1000;
    assert.equal(limiter.allow(TURN).ok, true);
});

test("the limiter enforces the per-turn quota and resets with the turn", () => {
    let clock = 0;
    const limiter = createActionLimiter({ perSecond: 1000, perTurn: 3, now: () => clock });
    assert.equal(limiter.allow(TURN).ok, true);
    assert.equal(limiter.allow(TURN, 2).ok, true);
    assert.equal(limiter.allow(TURN).code, "RATE_LIMIT");
    limiter.reset(TURN);
    clock += 10_000;
    assert.equal(limiter.allow(TURN).ok, true);
});

// --- app matching ----------------------------------------------------------

test("app matching prefers exact, then prefix, then substring", () => {
    const apps = [
        { name: "Bloc de notas", appId: "A" },
        { name: "Calculadora", appId: "B" },
        { name: "Notepad++", appId: "C" },
        { name: "Excel", appId: "D" },
    ];
    assert.equal(matchApp(apps, "excel").appId, "D");
    assert.equal(matchApp(apps, "bloc").appId, "A");
    assert.equal(matchApp(apps, "note").appId, "C");
    assert.equal(matchApp(apps, "inexistente"), null);
    assert.equal(matchApp([], "x"), null);
    // The agent may say the exe name; matching uses the base name.
    assert.equal(matchApp([{ name: "brave", appId: null, exePath: "C:\\Brave\\brave.exe" }], "brave.exe").name, "brave");
});

// --- app catalog -----------------------------------------------------------

function fakePowerShellChild(stdout, { code = 0 } = {}) {
    const child = new EventEmitter();
    child.stdout = new EventEmitter();
    child.stderr = new EventEmitter();
    child.kill = () => {};
    queueMicrotask(() => {
        if (stdout !== undefined) child.stdout.emit("data", Buffer.from(stdout));
        child.emit("close", code);
    });
    return child;
}

test("only absolute .exe paths are launchable registered apps", () => {
    assert.equal(isLaunchableExePath("C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe"), true);
    assert.equal(isLaunchableExePath("D:\\apps\\obs64.EXE"), true);
    assert.equal(isLaunchableExePath("\\\\nas\\apps\\tool.exe"), true);
    assert.equal(isLaunchableExePath("relative\\app.exe"), false);
    assert.equal(isLaunchableExePath("C:\\apps\\setup.msi"), false);
    assert.equal(isLaunchableExePath("C:\\apps\\bad\".exe"), false);
    assert.equal(isLaunchableExePath(""), false);
    assert.equal(isLaunchableExePath(null), false);
});

test("the catalog parser unions the Start menu with registered App Paths", () => {
    const raw = JSON.stringify([
        { Name: "Calculadora", AppID: "Calc" },
        { Name: "Brave", AppID: "", ExePath: "C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe" },
        // Same exe name registered twice: HKLM wins because it is read first.
        { Name: "brave", AppID: null, ExePath: "D:\\Otra\\brave.exe" },
        { Name: "Relativa", AppID: null, ExePath: "evil\\evil.exe" },
        { Name: "Instalador", AppID: null, ExePath: "C:\\apps\\setup.msi" },
        { Name: "", AppID: "SinNombre" },
    ]);
    assert.deepEqual(parseAppCatalogJson(raw), [
        { name: "Calculadora", appId: "Calc", exePath: null, kind: "start" },
        {
            name: "Brave",
            appId: null,
            exePath: "C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe",
            kind: "app-path",
        },
    ]);
    assert.deepEqual(parseAppCatalogJson("not json"), []);
    assert.deepEqual(parseAppCatalogJson(""), []);
});

test("the default catalog launches an App Paths exe through the env, never the script", async (t) => {
    const calls = [];
    const previous = _setAppCatalogSpawnerForTest((command, args, env) => {
        calls.push({ command, args, env });
        const script = args[args.length - 1];
        if (script.includes("Get-StartApps")) {
            return fakePowerShellChild(JSON.stringify([
                { Name: "Calculadora", AppID: "Calc" },
                { Name: "brave", AppID: null, ExePath: "C:\\Brave\\brave.exe" },
            ]));
        }
        return fakePowerShellChild(JSON.stringify({ ok: true }));
    });
    t.after(() => _setAppCatalogSpawnerForTest(previous));

    const catalog = createDefaultAppCatalog();
    const apps = await catalog.list();
    assert.deepEqual(apps.map((app) => app.name), ["Calculadora", "brave"]);
    assert.match(calls[0].args.join(" "), /Get-StartApps/);
    assert.match(calls[0].args.join(" "), /App Paths/);
    assert.match(calls[0].args.join(" "), /WOW6432Node/);

    await catalog.launch(apps[1]);
    const launchCall = calls[1];
    assert.match(launchCall.args.join(" "), /\$env:IDUPI_APP_EXE/);
    // The path travels in the environment; PowerShell never parses it.
    assert.equal(launchCall.args.join(" ").includes("C:\\Brave"), false);
    assert.equal(launchCall.env.IDUPI_APP_EXE, "C:\\Brave\\brave.exe");

    await assert.rejects(
        () => catalog.launch({ exePath: "relative\\brave.exe" }),
        /launchable/,
    );
});

// --- service: session grant ------------------------------------------------

test("the first computer action asks once per turn and then acts", async (t) => {
    const service = await makeService(t);
    const shot = await service.screenshot(TURN, {});
    assert.equal(shot.ok, true);
    assert.equal(shot.width, 1280);
    assert.equal(shot.screen.width, 2560);
    assert.equal(shot.scale, 0.5);
    assert.equal(service.approvals.entries.length, 1);
    assert.equal(service.approvals.entries[0].approval.title, "IDUPI quiere usar tu PC");
    assert.equal(service.approvals.entries[0].approval.kind, "computer");

    await service.act(TURN, "move", { x: 640, y: 360 });
    assert.equal(service.approvals.entries.length, 1, "the grant is reused inside the turn");
    const input = service.helper.calls.filter((call) => call.kind === "input").at(-1);
    assert.equal(input.payload.action, "move");
    assert.equal(input.payload.x.toFixed(2), "0.50");
});

test("trust mode skips the card entirely", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await service.screenshot(TURN, {});
    assert.equal(service.approvals.entries.length, 0);
});

// --- service: panel settle before the first capture ------------------------

test("the first capture of a session waits for the shell to merge its panel", async (t) => {
    const events = [];
    const helper = fakeHelper({
        screenshot: () => {
            events.push("capture");
            return { ok: true, width: 1280, height: 720, source: { x: 0, y: 0, width: 2560, height: 1440 } };
        },
    });
    const service = await makeService(t, {
        helper,
        trust: () => true,
        wait: async (ms) => {
            events.push(`wait:${ms}`);
        },
    });

    await service.screenshot(TURN, {});
    assert.deepEqual(events, [`wait:${DEFAULT_PANEL_SETTLE_MS}`, "capture"]);
    assert.equal(DEFAULT_PANEL_SETTLE_MS, 600);
});

test("only the first capture after each activation waits", async (t) => {
    const waits = [];
    const service = await makeService(t, {
        trust: () => true,
        wait: async (ms) => {
            waits.push(ms);
        },
    });

    await service.screenshot(TURN, {});
    await service.screenshot(TURN, { desktop: true });
    assert.deepEqual(waits, [DEFAULT_PANEL_SETTLE_MS], "one wait per activation");

    service.endTurn(TURN);
    await service.screenshot(TURN, {});
    assert.deepEqual(
        waits,
        [DEFAULT_PANEL_SETTLE_MS, DEFAULT_PANEL_SETTLE_MS],
        "a new session gets its own wait",
    );
});

test("without a panel viewer, or with the wait disabled, the capture does not stall", async (t) => {
    const noViewerWaits = [];
    const noViewer = await makeService(t, {
        trust: () => true,
        hasPanelViewer: () => false,
        wait: async (ms) => {
            noViewerWaits.push(ms);
        },
    });
    await noViewer.screenshot(TURN, {});
    assert.deepEqual(noViewerWaits, []);

    const disabledWaits = [];
    const disabled = await makeService(t, {
        trust: () => true,
        panelSettleMs: 0,
        wait: async (ms) => {
            disabledWaits.push(ms);
        },
    });
    await disabled.screenshot(TURN, {});
    assert.deepEqual(disabledWaits, []);
});

test("the default screenshot follows the foreground window's monitor", async (t) => {
    const monitors = [
        { id: 0, primary: false, x: -1920, y: 0, width: 1920, height: 1080 },
        { id: 1, primary: true, x: 0, y: 0, width: 2560, height: 1440 },
    ];
    const helper = fakeHelper({
        monitors,
        windowInfo: {
            window: { title: "Editor", process: "Code.exe" },
            foreground: { x: -1800, y: 100, width: 900, height: 700 },
        },
        screenshot: () => ({
            ok: true,
            width: 1280,
            height: 720,
            source: { x: -1920, y: 0, width: 1920, height: 1080 },
        }),
    });
    const service = await makeService(t, { helper, trust: () => true });
    const shot = await service.screenshot(TURN, {});
    const call = helper.calls.find((entry) => entry.kind === "screenshot");
    assert.equal(call.options.mode, "monitor");
    assert.equal(call.options.monitor, 0);
    assert.deepEqual(shot.source, { x: -1920, y: 0, width: 1920, height: 1080 });
    assert.equal(shot.mode, "monitor");
    assert.equal(shot.monitor, 0);

    // A click inside that shot maps to the negative-origin monitor.
    await service.act(TURN, "click", { x: 0, y: 0 });
    const input = helper.calls.filter((entry) => entry.kind === "input").at(-1);
    assert.equal(input.payload.monitor, 0);
    assert.ok(input.payload.x < 0.001);
    assert.ok(input.payload.y < 0.001);
});

test("screenshot modes: desktop, explicit monitor and active window", async (t) => {
    const monitors = [
        { id: 0, primary: true, x: 0, y: 0, width: 2560, height: 1440 },
        { id: 1, primary: false, x: 2560, y: 0, width: 1920, height: 1080 },
    ];
    const helper = fakeHelper({
        monitors,
        screenshot: (options) => ({
            ok: true,
            width: 1280,
            height: 720,
            source: options.mode === "monitor"
                ? { x: 2560, y: 0, width: 1920, height: 1080 }
                : { x: 0, y: 0, width: 4480, height: 1440 },
        }),
    });
    const service = await makeService(t, { helper, trust: () => true });

    await service.screenshot(TURN, { desktop: true });
    let call = helper.calls.filter((entry) => entry.kind === "screenshot").at(-1);
    assert.equal(call.options.mode, "desktop");
    assert.equal(call.options.monitor, undefined);

    const shot = await service.screenshot(TURN, { monitor: 1 });
    call = helper.calls.filter((entry) => entry.kind === "screenshot").at(-1);
    assert.equal(call.options.mode, "monitor");
    assert.equal(call.options.monitor, 1);
    assert.deepEqual(shot.source, { x: 2560, y: 0, width: 1920, height: 1080 });

    await service.screenshot(TURN, { window: true });
    call = helper.calls.filter((entry) => entry.kind === "screenshot").at(-1);
    assert.equal(call.options.mode, "window");
});

test("conflicting screenshot choices and unknown monitors are refused", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await assert.rejects(
        () => service.screenshot(TURN, { window: true, desktop: true }),
        (err) => err.code === "INVALID_CAPTURE",
    );
    await assert.rejects(
        () => service.screenshot(TURN, { monitor: 4 }),
        (err) => err.code === "INVALID_MONITOR",
    );
    await assert.rejects(
        () => service.screenshot(TURN, { monitor: -1 }),
        (err) => err.code === "INVALID_MONITOR",
    );
});

test("a rejected grant refuses the action and runs nothing", async (t) => {
    const approvals = autoApprovals({ approved: false, source: "owner" });
    const service = await makeService(t, { approvals });
    await assert.rejects(() => service.screenshot(TURN, {}), (err) => err.code === "COMPUTER_DENIED");
    assert.equal(service.helper.calls.filter((call) => call.kind === "screenshot").length, 0);
    // A second action must not park a second card in the same turn.
    await assert.rejects(() => service.screenshot(TURN, {}), (err) => err.code === "COMPUTER_DENIED");
    assert.equal(approvals.entries.length, 1);
});

test("a coordinate action before any screenshot is refused", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await assert.rejects(
        () => service.act(TURN, "click", { x: 10, y: 10 }),
        (err) => err.code === "NO_SHOT",
    );
});

// --- service: blocklist + risk ---------------------------------------------

test("a blocked foreground window refuses the screenshot", async (t) => {
    const helper = fakeHelper({ windowInfo: fakeWindow("Bitwarden", "Bitwarden.exe") });
    const service = await makeService(t, { helper, trust: () => true });
    await assert.rejects(
        () => service.screenshot(TURN, {}),
        (err) => err.code === "BLOCKED_TARGET" && err.reason === "password_manager",
    );
    assert.equal(helper.calls.filter((call) => call.kind === "screenshot").length, 0);
});

test("a risky click asks the owner unless trust mode is on", async (t) => {
    const helper = fakeHelper({ windowInfo: fakeWindow("Pagar factura", "chrome.exe") });
    const service = await makeService(t, { helper });
    await service.screenshot(TURN, {});
    await service.act(TURN, "click", { x: 100, y: 100 });
    assert.equal(service.approvals.entries.length, 2);
    assert.equal(service.approvals.entries[1].approval.kind, "risk");
    assert.match(service.approvals.entries[1].approval.detail, /pagar/);
    // The window title itself never reaches the approval card.
    assert.doesNotMatch(service.approvals.entries[1].approval.detail, /factura/);

    const trusted = await makeService(t, { helper: fakeHelper({ windowInfo: fakeWindow("Pagar factura") }), trust: () => true });
    await trusted.screenshot(TURN, {});
    await trusted.act(TURN, "click", { x: 100, y: 100 });
    assert.equal(trusted.approvals.entries.length, 0);
});

test("Enter on a risky window asks the owner; other keys do not", async (t) => {
    const helper = fakeHelper({ windowInfo: fakeWindow("Confirmar transferencia") });
    const service = await makeService(t, { helper });
    await service.screenshot(TURN, {});
    await service.act(TURN, "key", { combo: "ctrl+s" });
    assert.equal(service.approvals.entries.length, 1);
    await service.act(TURN, "key", { combo: "enter" });
    assert.equal(service.approvals.entries.length, 2);
    assert.equal(service.approvals.entries[1].approval.kind, "risk");
});

test("a lone modifier tap is one atomic keyvk with no half events", async (t) => {
    const helper = fakeHelper();
    const service = await makeService(t, { helper, trust: () => true });
    await service.screenshot(TURN, {});
    await service.act(TURN, "key", { combo: "win" });
    const inputs = helper.calls
        .filter((call) => call.kind === "input")
        .map((call) => call.payload);
    assert.deepEqual(inputs, [{ action: "keyvk", code: 0x5b }]);
});

// --- service: type, scroll, drag, open-app ---------------------------------

test("type writes every UTF-16 unit through the helper", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await service.screenshot(TURN, {});
    await service.act(TURN, "type", { text: "Hola 😀" });
    const codes = service.helper.calls
        .filter((call) => call.kind === "input" && call.payload.action === "keychar")
        .map((call) => call.payload.code);
    assert.equal(codes.length, "Hola 😀".length);
    assert.equal(codes[0], "H".charCodeAt(0));
});

test("drag presses, moves and always releases", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await service.screenshot(TURN, {});
    await service.act(TURN, "drag", { x1: 10, y1: 10, x2: 200, y2: 120 });
    const actions = service.helper.calls
        .filter((call) => call.kind === "input")
        .map((call) => call.payload.action);
    assert.deepEqual(actions, ["down", "move", "up"]);
});

test("scroll sends wheel deltas on the requested axes", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await service.screenshot(TURN, {});
    await service.act(TURN, "scroll", { dx: 1, dy: 2 });
    const scrolls = service.helper.calls
        .filter((call) => call.kind === "input" && call.payload.action === "scroll")
        .map((call) => ({ axis: call.payload.axis, delta: call.payload.delta }));
    assert.deepEqual(scrolls, [
        { axis: "v", delta: -240 },
        { axis: "h", delta: 120 },
    ]);
});

test("open-app matches the catalog and launches its entry", async (t) => {
    const launched = [];
    const service = await makeService(t, {
        trust: () => true,
        tools: {
            listApps: async () => [
                { name: "Calculadora", appId: "Calc" },
                { name: "Bloc de notas", appId: "Notepad" },
            ],
            launchApp: async (app) => launched.push(app.appId),
        },
    });
    const result = await service.act(TURN, "open-app", { name: "bloc" });
    assert.deepEqual(launched, ["Notepad"]);
    assert.equal(result.app, "Bloc de notas");

    await assert.rejects(
        () => service.act(TURN, "open-app", { name: "Photoshop" }),
        (err) => err.code === "APP_NOT_FOUND",
    );
});

test("open-app launches an App Paths entry by its catalog exe, never a model path", async (t) => {
    const exePath = "C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe";
    const launched = [];
    const service = await makeService(t, {
        trust: () => true,
        tools: {
            listApps: async () => [{ name: "brave", appId: null, exePath, kind: "app-path" }],
            launchApp: async (app) => launched.push(app),
        },
    });
    const result = await service.act(TURN, "open-app", { name: "brave" });
    assert.equal(result.app, "brave");
    assert.deepEqual(launched, [{ name: "brave", appId: null, exePath, kind: "app-path" }]);
});

test("open-app refuses a path-shaped name before the catalog", () => {
    const pathStep = validateComputerStep({ action: "open-app", name: "C:\\Windows\\notepad.exe" });
    assert.equal(pathStep.code, "INVALID_APP");
    assert.match(pathStep.error, /nombre/);
    assert.equal(validateComputerStep({ action: "open-app", name: "\\\\nas\\share\\tool.exe" }).code, "INVALID_APP");
});

// --- service: rate limit + batch + panic stop ------------------------------

test("the service enforces the per-turn rate limit", async (t) => {
    const service = await makeService(t, { trust: () => true });
    await service.screenshot(TURN, {});
    // The screenshot consumed one slot; the next nine fit in the second.
    for (let index = 0; index < MAX_ACTIONS_PER_SECOND - 1; index += 1) {
        await service.act(TURN, "move", { x: 1, y: 1 });
    }
    await assert.rejects(
        () => service.act(TURN, "move", { x: 1, y: 1 }),
        (err) => err.code === "RATE_LIMIT",
    );
});

test("panic stop halts the turn and a queued batch stops before the next step", async (t) => {
    let release;
    const helper = fakeHelper();
    const originalInput = helper.input;
    helper.input = async (payload) => {
        if (payload.action === "move" && payload.x > 0.7) {
            await new Promise((resolve) => {
                release = resolve;
            });
        }
        return originalInput(payload);
    };
    const service = await makeService(t, { helper, trust: () => true });
    await service.screenshot(TURN, {});
    const running = service.batch(TURN, [
        { action: "move", x: 10, y: 10 },
        { action: "move", x: 900, y: 10 },
        { action: "move", x: 30, y: 30 },
    ]);
    await waitFor(() => typeof release === "function");
    await service.stop(TURN);
    release();
    await assert.rejects(() => running, (err) => err.code === "STOPPED");
    const moves = service.helper.calls.filter((call) => call.kind === "input" && call.payload.action === "move");
    assert.equal(moves.length, 2, "the third step never ran");
    await assert.rejects(
        () => service.act(TURN, "move", { x: 1, y: 1 }),
        (err) => err.code === "STOPPED",
    );
});

test("panic stop cancels a pending session grant", async (t) => {
    const approvals = manualApprovals();
    const service = await makeService(t, { approvals });
    const pending = service.screenshot(TURN, {});
    await waitFor(() => approvals.entries.length === 1);
    service.stop(TURN);
    await assert.rejects(() => pending, (err) => err.code === "STOPPED");
});

// --- service: cleanup ------------------------------------------------------

test("physical points map back to their monitor for cursor restore", () => {
    const monitors = [
        { id: 0, name: "primary", primary: true, x: 0, y: 0, width: 1920, height: 1080 },
        { id: 1, name: "left", primary: false, x: -1920, y: 0, width: 1920, height: 1080 },
    ];
    const left = physicalToMonitorPoint(monitors, -960, 540);
    assert.equal(left.monitorIndex, 1);
    assert.ok(Math.abs(left.nx - 0.5) < 0.01);
    assert.ok(Math.abs(left.ny - 0.5) < 0.01);
    const right = physicalToMonitorPoint(monitors, 960, 540);
    assert.equal(right.monitorIndex, 0);
    assert.equal(physicalToMonitorPoint(monitors, NaN, 0), null);
    assert.equal(physicalToMonitorPoint([], 0, 0), null);
});

test("a click restores the owner's cursor and publishes the agent pointer", async (t) => {
    const published = [];
    const helper = fakeHelper();
    helper.cursor = async () => ({ x: 1280, y: 720 });
    const service = await makeService(t, {
        helper,
        trust: () => true,
        publish: (event, data) => published.push({ event, data }),
    });
    await service.screenshot(TURN, {});
    await service.act(TURN, "click", { x: 100, y: 100 });
    const inputs = helper.calls.filter((call) => call.kind === "input").map((call) => call.payload);
    const restore = inputs[inputs.length - 1];
    assert.equal(restore.action, "move");
    assert.equal(restore.monitor, 0);
    assert.ok(Math.abs(restore.x - 0.5) < 0.01, `restore x=${restore.x}`);
    assert.ok(Math.abs(restore.y - 0.5) < 0.01, `restore y=${restore.y}`);
    const pointer = published.find((entry) => entry.event === "computer" && Number.isFinite(entry.data?.x));
    assert.ok(pointer, "agent pointer was not published");
    assert.equal(pointer.data.x, 201);
    assert.equal(pointer.data.y, 201);
});

test("browser tab titles unwrap the memory-usage label", () => {
    assert.equal(cleanBrowserTabTitle("Uso de memoria de (29) WhatsApp: 406 MB"), "(29) WhatsApp");
    assert.equal(cleanBrowserTabTitle("Uso de memoria de Studio - Command Code: 282 MB"), "Studio - Command Code");
    assert.equal(cleanBrowserTabTitle("ChatGPT"), "ChatGPT");
    assert.equal(cleanBrowserTabTitle("  ACE-Music  x"), "ACE-Music x");
    assert.equal(cleanBrowserTabTitle(""), "");
    assert.equal(cleanBrowserTabTitle(null), "");
    const rows = parseBrowserTabsJson(JSON.stringify({
        window: "Studio - Brave",
        tabs: ["Uso de memoria de WhatsApp: 406 MB", "ChatGPT"],
    }));
    assert.deepEqual(rows, [{ window: "Studio - Brave", tabs: ["WhatsApp", "ChatGPT"] }]);
    assert.deepEqual(parseBrowserTabsJson(""), []);
    assert.deepEqual(parseBrowserTabsJson("not json"), []);
});

test("listWindows drops blocked and IDUPI windows and flags the active one", async (t) => {
    const helper = fakeHelper();
    helper.windows = async () => ({
        ok: true,
        windows: [
            { title: "Studio - Brave", process: "brave.exe", pid: 1, x: -1800, y: 0, width: 1200, height: 800, foreground: true },
            { title: "1Password - Vault", process: "1Password.exe", pid: 2, x: 0, y: 0, width: 900, height: 700 },
            { title: "IDUPI Desk", process: "idupi-desk.exe", pid: 3, x: 0, y: 0, width: 60, height: 60 },
            { title: "", process: "explorer.exe", pid: 4, x: 0, y: 0, width: 100, height: 100 },
        ],
    });
    const service = await makeService(t, { helper, trust: () => true });
    const result = await service.listWindows(TURN);
    assert.equal(result.ok, true);
    assert.equal(result.action, "windows");
    assert.equal(result.blockedOmitted, 1);
    assert.deepEqual(result.windows, [{
        title: "Studio - Brave",
        process: "brave.exe",
        x: -1800,
        y: 0,
        width: 1200,
        height: 800,
        foreground: true,
    }]);
});

test("screenshots are deleted at turn end unless the owner keeps them", async (t) => {
    const service = await makeService(t, { trust: () => true });
    const shot = await service.screenshot(TURN, {});
    await writeFile(shot.path, "png");
    assert.equal(existsSync(shot.path), true);
    service.endTurn(TURN);
    assert.equal(existsSync(shot.path), false);
});

test("keeping screenshots survives the turn end", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-computer-keep-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const keepFile = join(dir, "keep.json");
    const service = createDeskComputer({
        helper: fakeHelper(),
        workspaceRoot: join(dir, "desk"),
        approvals: autoApprovals(),
        trust: () => true,
        keepFile,
        publish: () => {},
        wait: async () => {},
    });
    assert.equal(service.setKeep(true).keepScreenshots, true);
    const shot = await service.screenshot(TURN, {});
    await mkdir(join(dir, "desk", "computer"), { recursive: true });
    await writeFile(shot.path, "png");
    service.endTurn(TURN);
    assert.equal(existsSync(shot.path), true);
});
