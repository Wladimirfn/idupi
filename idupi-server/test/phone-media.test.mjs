// Tests for the phone media pull (presentations F1): the staging store, the
// upload route, the `media` command contract and its risk verdict.
//
// Run (from repo root):
//   node --test idupi-server/test/phone-media.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    MAX_PHONE_MEDIA_BYTES,
    PHONE_MEDIA_REQUEST_PATTERN,
    createPhoneMediaStore,
} from "../lib/phone-media-store.mjs";
import { createPhoneMediaRoutes } from "../lib/phone-media-routes.mjs";
import { COMMAND_TYPES, normalizeCommandArgs } from "../lib/phone-store.mjs";
import { classifyCommand } from "../lib/phone-risk.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };
const REQUEST_ID = "phc-0123456789ab";

async function makeTempDir(t, prefix) {
    const dir = await mkdtemp(join(tmpdir(), prefix));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

async function startServer(t, handler) {
    const server = http.createServer((req, res) => {
        const { pathname } = new URL(req.url || "/", "http://localhost");
        handler(req, res, pathname).then((handled) => {
            if (!handled) {
                res.writeHead(404, { "Content-Type": "application/json" });
                res.end(JSON.stringify({ error: "not handled" }));
            }
        });
    });
    await new Promise((resolve, reject) => {
        server.once("error", reject);
        server.listen(0, "127.0.0.1", resolve);
    });
    t.after(() => new Promise((resolve) => server.close(resolve)));
    const { port } = server.address();
    return { base: `http://127.0.0.1:${port}` };
}

// --- store -----------------------------------------------------------------

test("the store stages files under the request folder and sanitizes names", async (t) => {
    const dataDir = await makeTempDir(t, "idupi-media-store-");
    const store = createPhoneMediaStore({ dataDir, log: silentLog });

    const stored = store.save({
        request: REQUEST_ID,
        name: "../../WhatsApp Images/foto.jpg",
        bytes: Buffer.from("jpeg-bytes"),
    });

    assert.equal(stored.name, "foto.jpg");
    assert.equal(stored.size, 10);
    assert.equal(stored.path, join(dataDir, "media", REQUEST_ID, `${stored.path.split(/[\\/]/).pop()}`));
    assert.ok(stored.path.includes(REQUEST_ID));
    assert.ok(!stored.path.includes(".."));
    assert.deepEqual(await readFile(stored.path), Buffer.from("jpeg-bytes"));
});

test("the store refuses a bad request id, empty files and oversized files", async (t) => {
    const dataDir = await makeTempDir(t, "idupi-media-store-");
    const store = createPhoneMediaStore({ dataDir, maxBytes: 8, log: silentLog });

    assert.throws(() => store.save({ request: "../escape", name: "x.jpg", bytes: Buffer.from("x") }),
        /command id/);
    assert.throws(() => store.save({ request: REQUEST_ID, name: "x.jpg", bytes: Buffer.alloc(0) }),
        /empty/);
    assert.throws(() => store.save({ request: REQUEST_ID, name: "x.jpg", bytes: Buffer.alloc(9) }),
        /exceeds/);
    assert.equal(PHONE_MEDIA_REQUEST_PATTERN.test(REQUEST_ID), true);
});

test("the store caps how many files one request may hold", async (t) => {
    const dataDir = await makeTempDir(t, "idupi-media-store-");
    const store = createPhoneMediaStore({ dataDir, maxPerRequest: 2, log: silentLog });

    store.save({ request: REQUEST_ID, name: "a.jpg", bytes: Buffer.from("a") });
    store.save({ request: REQUEST_ID, name: "b.jpg", bytes: Buffer.from("b") });
    assert.throws(
        () => store.save({ request: REQUEST_ID, name: "c.jpg", bytes: Buffer.from("c") }),
        /holds 2 files/,
    );
    assert.equal(store.list(REQUEST_ID).length, 2);
});

// --- route -----------------------------------------------------------------

test("POST /api/v1/phone/media/upload stores one image and answers its path", async (t) => {
    const dataDir = await makeTempDir(t, "idupi-media-route-");
    const store = createPhoneMediaStore({ dataDir, log: silentLog });
    const handler = createPhoneMediaRoutes(store);
    const server = await startServer(t, handler);

    const response = await fetch(
        `${server.base}/api/v1/phone/media/upload?request=${REQUEST_ID}&name=${encodeURIComponent("foto uno.jpg")}`,
        { method: "POST", body: Buffer.from("hello-image") },
    );

    assert.equal(response.status, 201);
    const body = await response.json();
    assert.equal(body.media.name, "foto uno.jpg");
    assert.equal(body.media.size, 11);
    assert.deepEqual(await readFile(body.media.path), Buffer.from("hello-image"));
});

test("the upload route caps the body and validates request and name", async (t) => {
    const dataDir = await makeTempDir(t, "idupi-media-route-");
    const store = createPhoneMediaStore({ dataDir, log: silentLog });
    const handler = createPhoneMediaRoutes(store, { maxBodyBytes: 8 });
    const server = await startServer(t, handler);

    const tooLarge = await fetch(
        `${server.base}/api/v1/phone/media/upload?request=${REQUEST_ID}&name=a.jpg`,
        { method: "POST", body: Buffer.alloc(9) },
    );
    assert.equal(tooLarge.status, 413);
    assert.equal((await tooLarge.json()).code, "TOO_LARGE");

    const badRequest = await fetch(
        `${server.base}/api/v1/phone/media/upload?request=../x&name=a.jpg`,
        { method: "POST", body: Buffer.from("a") },
    );
    assert.equal(badRequest.status, 400);
    assert.equal((await badRequest.json()).code, "INVALID_REQUEST");

    const noName = await fetch(
        `${server.base}/api/v1/phone/media/upload?request=${REQUEST_ID}`,
        { method: "POST", body: Buffer.from("a") },
    );
    assert.equal(noName.status, 400);
    assert.equal((await noName.json()).code, "INVALID_NAME");

    const get = await fetch(
        `${server.base}/api/v1/phone/media/upload?request=${REQUEST_ID}&name=a.jpg`,
    );
    assert.equal(get.status, 405);

    assert.equal(await handler({ method: "GET" }, {}, "/api/v1/phone/status"), false);
    assert.ok(MAX_PHONE_MEDIA_BYTES > 0);
});

// --- command contract ------------------------------------------------------

test("media is a known command type and list applies defaults", () => {
    assert.ok(COMMAND_TYPES.includes("media"));
    assert.deepEqual(normalizeCommandArgs("media", { action: "list" }), {
        action: "list",
        app: "all",
        limit: 30,
    });
    assert.deepEqual(
        normalizeCommandArgs("media", {
            action: "list",
            app: "whatsapp",
            since: 240,
            limit: 5,
        }),
        { action: "list", app: "whatsapp", since: 240, limit: 5 },
    );
});

test("media pull accepts unique MediaStore ids and rejects bad shapes", () => {
    assert.deepEqual(
        normalizeCommandArgs("media", { action: "pull", ids: ["12", "13", "12"] }),
        { action: "pull", ids: ["12", "13"] },
    );
    for (const args of [
        { action: "pull" },
        { action: "pull", ids: [] },
        { action: "pull", ids: ["abc"] },
        { action: "pull", ids: ["-1"] },
        { action: "pull", ids: ["1".repeat(21)] },
        { action: "pull", ids: ["1"], app: "camera" },
        { action: "list", app: "gallery" },
        { action: "list", since: 0 },
        { action: "list", limit: 61 },
        { action: "list", ids: ["1"] },
        { action: "nope" },
    ]) {
        assert.throws(() => normalizeCommandArgs("media", args), /INVALID_COMMAND|action|app|since|limit|ids|id/i);
    }
});

test("listing and pulling images stay free of approvals", () => {
    assert.deepEqual(classifyCommand({ type: "media", args: { action: "list" } }),
        { gated: false, reason: "free" });
    assert.deepEqual(classifyCommand({ type: "media", args: { action: "pull", ids: ["1"] } }),
        { gated: false, reason: "free" });
});
