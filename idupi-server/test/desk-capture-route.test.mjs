// Tests for the on-demand capture route (WP-08A).
//
// A real http.Server wires the handler as index.mjs does; the screen helper is
// a fake that writes a tiny real PNG, so the attachment store is exercised
// without touching the owner's desktop. No turn is ever created.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createPhoneAgentTurnStore } from "../lib/phone-agent-turns.mjs";
import { DESK_TURN_ID_PATTERN, createDeskRoutes } from "../lib/desk-routes.mjs";
import { createDeskAttachmentStore } from "../lib/desk-workspace.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

/** Smallest valid 1x1 PNG: the store only checks the bytes, never the pixels. */
const PNG = Buffer.from(
    "89504e470d0a1a0a0000000d494844520000000100000001080600000" +
    "01f15c4890000000d4944415478da63fcffff3f0300050001a5f645400000000049454e44ae426082",
    "hex",
);

function windowInfo({ title = "Calculadora", process = "CalculatorApp.exe" } = {}) {
    return {
        window: { title, process, pid: 1 },
        foreground: { title, process, pid: 1 },
    };
}

function fakeHelper({ info = windowInfo(), monitors = [
    { id: 0, name: "primary", primary: true, x: 0, y: 0, width: 1920, height: 1080, scaleFactor: 1 },
] } = {}) {
    const calls = [];
    return {
        calls,
        monitors: async () => monitors,
        window: async (options = {}) => {
            calls.push({ kind: "window", options });
            return typeof info === "function" ? info(options) : info;
        },
        input: async () => ({ ok: true }),
        screenshot: async (options) => {
            calls.push({ kind: "screenshot", options });
            writeFileSync(options.path, PNG);
            return {
                ok: true,
                width: 320,
                height: 180,
                source: { x: 0, y: 0, width: 1920, height: 1080 },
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

function startHarness(t, { helper = fakeHelper() } = {}) {
    const dir = mkdtempSync(join(tmpdir(), "idupi-desk-capture-"));
    t.after(() => rmSync(dir, { recursive: true, force: true }));
    const store = createPhoneAgentTurnStore({
        dataDir: dir,
        fileName: "desk-agent-turns.json",
        idPrefix: "dst",
        idPattern: DESK_TURN_ID_PATTERN,
        log: silentLog,
    });
    const runner = pendingRunner();
    const attachments = createDeskAttachmentStore({ dataDir: dir, log: silentLog });
    const handle = createDeskRoutes({
        store,
        runner,
        attachments,
        computer: { helper },
        getConfig: () => ({ agent: "claude", model: "claude-sonnet-5-5", effort: "medium" }),
        workspaceRoot: join(dir, "desk"),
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
    t.after(async () => {
        handle.stop();
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });
    return new Promise((resolve) => {
        server.listen(0, "127.0.0.1", () => {
            resolve({
                base: `http://127.0.0.1:${server.address().port}`,
                runner,
                store,
                attachments,
                helper,
                dir,
            });
        });
    });
}

function postJson(base, path, body) {
    return fetch(base + path, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body ?? {}),
    });
}

function pngLeftovers(dir) {
    const computerDir = join(dir, "desk", "computer");
    if (!existsSync(computerDir)) return [];
    return readdirSync(computerDir).filter((name) => name.endsWith(".png"));
}

test("capture without an active turn returns an attachment and starts nothing", async (t) => {
    const h = await startHarness(t);
    const res = await postJson(h.base, "/api/v1/desk/capture", {});
    assert.equal(res.status, 201);
    const { attachment } = await res.json();
    assert.match(attachment.id, /^att-[0-9a-f]{12}$/);
    assert.equal(attachment.kind, "image");

    // No turn was created and the runner was never called.
    assert.equal(h.store.list().length, 0);
    assert.equal(h.runner.state.started, null);
    assert.ok(h.attachments.get(attachment.id));
    // The temporary capture is gone; the attachment is the only copy.
    assert.deepEqual(pngLeftovers(h.dir), []);
});

test("a preview hands the shell the source and a file copy of the frozen image", async (t) => {
    const h = await startHarness(t);
    const res = await postJson(h.base, "/api/v1/desk/capture", { preview: true });
    assert.equal(res.status, 200);
    const { preview } = await res.json();
    assert.equal(preview.contentType, "image/png");
    assert.equal(preview.width, 320);
    assert.equal(preview.height, 180);
    assert.deepEqual(preview.source, { x: 0, y: 0, width: 1920, height: 1080 });
    // A preview asks for native pixels, not the agent's 1280 px cap.
    const call = h.helper.calls.find((entry) => entry.kind === "screenshot");
    assert.equal(call.options.maxLongSide, 16384);
    // The native overlay reads the file; the base64 copy is the same image.
    assert.ok(existsSync(preview.imagePath));
    assert.equal(readFileSync(preview.imagePath).toString("base64"), preview.image);
    // Nothing was attached and only the overlay copy remains on disk.
    assert.deepEqual(pngLeftovers(h.dir), ["captura-overlay.png"]);
});

test("a blocked window refuses the capture and stores nothing", async (t) => {
    const h = await startHarness(t, {
        helper: fakeHelper({ info: windowInfo({ title: "1Password", process: "1Password.exe" }) }),
    });
    const res = await postJson(h.base, "/api/v1/desk/capture", {});
    assert.equal(res.status, 403);
    assert.equal((await res.json()).code, "BLOCKED_TARGET");
    assert.deepEqual(pngLeftovers(h.dir), []);
    assert.equal(existsSync(join(h.dir, "desk", "attachments")), false);
});

test("an invalid region is refused with 400 and captures nothing", async (t) => {
    const h = await startHarness(t);
    const cases = [
        { x: 0, y: 0, width: 0, height: 10 },
        { x: 0, y: 0, width: 10 },
        { x: "a", y: 0, width: 10, height: 10 },
        { x: 0, y: 0, width: 10, height: 10001 },
    ];
    for (const region of cases) {
        const res = await postJson(h.base, "/api/v1/desk/capture", { region });
        assert.equal(res.status, 400, JSON.stringify(region));
        assert.equal((await res.json()).code, "INVALID_CAPTURE");
    }
    assert.equal(h.helper.calls.some((call) => call.kind === "screenshot"), false);
    assert.deepEqual(pngLeftovers(h.dir), []);
});

test("a region is passed to the helper and saved as an attachment", async (t) => {
    const h = await startHarness(t);
    const region = { x: -100, y: 50, width: 200, height: 100 };
    const res = await postJson(h.base, "/api/v1/desk/capture", { region });
    assert.equal(res.status, 201);
    const { attachment } = await res.json();
    assert.ok(attachment.name.includes("200x100"));

    const call = h.helper.calls.find((entry) => entry.kind === "screenshot");
    assert.deepEqual(call.options.region, region);
    assert.equal(h.store.list().length, 0);
    assert.deepEqual(pngLeftovers(h.dir), []);
});
