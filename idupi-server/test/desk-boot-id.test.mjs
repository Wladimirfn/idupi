// Tests for the desk boot id: the shell needs it to notice that a stream
// reconnect landed on a restarted server whose JS differs from the loaded page.

import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createPhoneAgentTurnStore } from "../lib/phone-agent-turns.mjs";
import { DESK_TURN_ID_PATTERN, createDeskRoutes } from "../lib/desk-routes.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

async function startHarness(t, { bootId } = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-desk-boot-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const store = createPhoneAgentTurnStore({
        dataDir: dir,
        fileName: "desk-agent-turns.json",
        idPrefix: "dst",
        idPattern: DESK_TURN_ID_PATTERN,
        log: silentLog,
    });
    const handle = createDeskRoutes({
        store,
        workspaceRoot: join(dir, "desk-workspace"),
        ...(bootId === undefined ? {} : { bootId }),
        log: silentLog,
    });
    const server = http.createServer(async (req, res) => {
        const pathname = new URL(req.url, "http://localhost").pathname;
        if (await handle(req, res, pathname)) return;
        res.writeHead(418);
        res.end("not handled");
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    t.after(async () => {
        handle.stop();
        server.closeAllConnections?.();
        await new Promise((resolve) => server.close(resolve));
    });
    return { base: `http://127.0.0.1:${server.address().port}` };
}

test("the desk snapshot carries the process boot id", async (t) => {
    const h = await startHarness(t, { bootId: "boot-abc" });
    const snapshot = await fetch(h.base + "/api/v1/desk").then((r) => r.json());
    assert.equal(snapshot.bootId, "boot-abc");
});

test("without a boot id the snapshot reports an empty string", async (t) => {
    const h = await startHarness(t);
    const snapshot = await fetch(h.base + "/api/v1/desk").then((r) => r.json());
    assert.equal(snapshot.bootId, "");
});
