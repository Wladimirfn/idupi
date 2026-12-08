// Tests for the phone agent store (phone-agent, T1).
//
// Run (from repo root):
//   node --test idupi-server/test/phone-store.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    COMMAND_ID_PATTERN,
    COMMAND_TYPES,
    createPhoneStore,
    normalizeCommandArgs,
} from "../lib/phone-store.mjs";
import {
    APPROVAL_ID_PATTERN,
    createPhoneApprovalStore,
} from "../lib/phone-approval-store.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

async function makeDir(t) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-phone-store-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

function makeClock(start = "2026-11-24T12:00:00.000Z") {
    let current = new Date(start);
    return {
        now: () => current,
        advance(ms) {
            current = new Date(current.getTime() + ms);
        },
    };
}

function snapshot(overrides = {}) {
    return {
        battery: { percent: 87, charging: true },
        signal: { level: 4, dbm: -78, operator: "Claro", networkType: "LTE" },
        ...overrides,
    };
}

test("recordStatus keeps the latest snapshot plus a server receivedAt", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    const latest = store.recordStatus(snapshot());

    assert.equal(latest.battery.percent, 87);
    assert.equal(latest.receivedAt, "2026-11-24T12:00:00.000Z");
    const info = store.getStatusInfo();
    assert.deepEqual(info.latest, latest);
    assert.equal(info.online, true);
    assert.equal(info.lastSeenAt, "2026-11-24T12:00:00.000Z");
    assert.equal(info.history.length, 1);
});

test("recordStatus passes largestApps through untouched", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });
    const largestApps = [
        { label: "WhatsApp", packageName: "com.whatsapp", totalBytes: 2_147_483_648, cacheBytes: 1_073_741_824 },
        { label: "Chrome", packageName: "com.android.chrome", totalBytes: 1_073_741_824, cacheBytes: 536_870_912 },
    ];

    const latest = store.recordStatus(snapshot({ largestApps }));

    assert.deepEqual(latest.largestApps, largestApps);
    assert.deepEqual(store.getStatusInfo().latest.largestApps, largestApps);

    // The field is additive: a snapshot without it stays valid.
    store.recordStatus(snapshot());
    assert.equal(store.getStatusInfo().latest.largestApps, undefined);
});

test("recordStatus persists and a new store reloads latest + history", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const first = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });
    first.recordStatus(snapshot());

    const second = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });
    const info = second.getStatusInfo();

    assert.equal(info.latest.battery.percent, 87);
    assert.equal(info.history.length, 1);
    // A recent snapshot still counts as a live phone after a restart.
    assert.equal(info.online, true);

    const raw = JSON.parse(await readFile(join(dir, "phone-status.json"), "utf8"));
    assert.equal(raw.version, 1);
    assert.equal(raw.latest.battery.percent, 87);
    assert.equal(raw.history.length, 1);
});

test("history samples at most once per interval and prunes by age and cap", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({
        dataDir: dir,
        now: clock.now,
        log: silentLog,
        historyIntervalMs: 60_000,
        historyLimit: 2,
        historyTtlMs: 5 * 60_000,
    });

    store.recordStatus(snapshot({ battery: { percent: 1 } }));
    clock.advance(30_000);
    store.recordStatus(snapshot({ battery: { percent: 2 } }));
    // Within the sampling interval: latest changes, history does not.
    assert.equal(store.getStatusInfo().latest.battery.percent, 2);
    assert.equal(store.getStatusInfo().history.length, 1);

    clock.advance(30_000);
    store.recordStatus(snapshot({ battery: { percent: 3 } }));
    assert.equal(store.getStatusInfo().history.length, 2);

    clock.advance(60_000);
    store.recordStatus(snapshot({ battery: { percent: 4 } }));
    // Cap at 2: the oldest sample is dropped.
    assert.deepEqual(
        store.getStatusInfo().history.map((entry) => entry.battery.percent),
        [3, 4],
    );

    // Older than the 5 min TTL: everything but the newest is gone.
    clock.advance(10 * 60_000);
    store.recordStatus(snapshot({ battery: { percent: 5 } }));
    assert.deepEqual(
        store.getStatusInfo().history.map((entry) => entry.battery.percent),
        [5],
    );
});

test("recordStatus rejects non-objects and oversized payloads", async (t) => {
    const dir = await makeDir(t);
    const store = createPhoneStore({ dataDir: dir, now: makeClock().now, log: silentLog });

    assert.throws(() => store.recordStatus([]), /JSON object/);
    assert.throws(() => store.recordStatus("x"), /JSON object/);

    const tiny = createPhoneStore({
        dataDir: dir,
        now: makeClock().now,
        log: silentLog,
        maxStatusBytes: 64,
    });
    assert.throws(() => tiny.recordStatus({ blob: "x".repeat(200) }), /exceeds 64 bytes/);
});

test("online follows the 2 min window and every poll marks the phone seen", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    store.recordStatus(snapshot());
    clock.advance(3 * 60_000);
    assert.equal(store.getStatusInfo().online, false);

    store.markSeen();
    assert.equal(store.getStatusInfo().online, true);
    assert.equal(store.getStatusInfo().lastSeenAt, "2026-11-24T12:03:00.000Z");
});

test("rejects an invalid status file instead of crashing", async (t) => {
    const dir = await makeDir(t);
    await writeFile(join(dir, "phone-status.json"), "{ not json", "utf8");
    const store = createPhoneStore({ dataDir: dir, now: makeClock().now, log: silentLog });
    assert.equal(store.getStatusInfo().latest, null);
    assert.equal(store.getStatusInfo().online, false);
});

test("normalizeCommandArgs validates every command type", () => {
    assert.deepEqual(normalizeCommandArgs("screen", undefined), {});
    assert.deepEqual(normalizeCommandArgs("status", {}), {});
    assert.deepEqual(normalizeCommandArgs("tap", { text: "Iniciar sesión" }), {
        text: "Iniciar sesión",
    });
    assert.deepEqual(normalizeCommandArgs("tap", { id: "com.app:id/ok" }), {
        id: "com.app:id/ok",
    });
    assert.deepEqual(normalizeCommandArgs("long_press", { x: 10, y: 20 }), { x: 10, y: 20 });
    assert.deepEqual(normalizeCommandArgs("type", { text: "hola", submit: true }), {
        text: "hola",
        submit: true,
    });
    assert.deepEqual(normalizeCommandArgs("type", { text: "hola", submit: false }), {
        text: "hola",
    });
    assert.deepEqual(normalizeCommandArgs("scroll", { direction: "up" }), { direction: "up" });
    assert.deepEqual(normalizeCommandArgs("global", { action: "quick_settings" }), {
        action: "quick_settings",
    });
    assert.deepEqual(normalizeCommandArgs("open", { app: "com.whatsapp" }), {
        app: "com.whatsapp",
    });
    assert.deepEqual(normalizeCommandArgs("wait", { ms: 0 }), { ms: 0 });
    // alert-actions T1.
    assert.deepEqual(
        normalizeCommandArgs("reply", { conversationKey: "whatsapp|Gustavo", text: "hola" }),
        { conversationKey: "whatsapp|Gustavo", text: "hola" },
    );
    assert.deepEqual(
        normalizeCommandArgs("reply", {
            conversationKey: "whatsapp|Gustavo",
            text: "hola",
            alertId: "inb-1a2b3c4d5e6f",
        }),
        { conversationKey: "whatsapp|Gustavo", text: "hola", alertId: "inb-1a2b3c4d5e6f" },
    );
    assert.deepEqual(
        normalizeCommandArgs("open-alert", { conversationKey: "whatsapp|Gustavo" }),
        { conversationKey: "whatsapp|Gustavo" },
    );
    assert.deepEqual(
        normalizeCommandArgs("open-alert", { alertId: "inb-1a2b3c4d5e6f" }),
        { alertId: "inb-1a2b3c4d5e6f" },
    );

    // agent-direct-actions T4: message sends to a recipient as said, contacts
    // is a read with a bounded limit.
    for (const app of ["whatsapp", "telegram", "messenger", "instagram", "sms"]) {
        assert.deepEqual(
            normalizeCommandArgs("message", { app, to: "mi cachonín amada", text: "hola" }),
            { app, to: "mi cachonín amada", text: "hola" },
        );
    }
    assert.deepEqual(
        normalizeCommandArgs("contacts", { query: "amada" }),
        { query: "amada", limit: 5 },
    );
    assert.deepEqual(
        normalizeCommandArgs("contacts", { query: "amada", limit: 10 }),
        { query: "amada", limit: 10 },
    );

    // phone-dashboard T7: a fixed allowlist of settings screens, never a
    // free-form intent, and an app screen keyed by package name.
    for (const screen of ["device-care", "storage", "battery", "apps"]) {
        assert.deepEqual(normalizeCommandArgs("settings", { screen }), { screen });
    }
    assert.deepEqual(
        normalizeCommandArgs("settings", { screen: "app", package: "com.whatsapp" }),
        { screen: "app", package: "com.whatsapp" },
    );
    assert.deepEqual(
        normalizeCommandArgs("settings", { screen: "app", package: "com.whatsapp.w4b" }),
        { screen: "app", package: "com.whatsapp.w4b" },
    );

    const invalid = [
        ["nope", {}],
        ["screen", { extra: 1 }],
        ["tap", {}],
        ["tap", { text: "a", id: "b" }],
        ["tap", { x: 1 }],
        ["tap", { x: -1, y: 2 }],
        ["tap", { text: "   " }],
        ["long_press", { y: 2 }],
        ["type", { text: "" }],
        ["type", { text: "hi", submit: "yes" }],
        ["scroll", { direction: "sideways" }],
        ["global", { action: "unlock" }],
        ["open", { app: "" }],
        ["open", { app: "x", extra: true }],
        ["wait", { ms: 10_001 }],
        ["wait", { ms: 1.5 }],
        // settings: the allowlist is closed and its args are exact.
        ["settings", {}],
        ["settings", { screen: "wifi" }],
        ["settings", { screen: "APP" }],
        ["settings", { screen: "device-care", package: "com.whatsapp" }],
        ["settings", { screen: "device-care", intent: "android.settings.SETTINGS" }],
        ["settings", { screen: "app" }],
        ["settings", { screen: "app", package: "" }],
        ["settings", { screen: "app", package: "whatsapp" }],
        ["settings", { screen: "app", package: "com..x" }],
        ["settings", { screen: "app", package: "com.whatsapp", extra: true }],
        ["settings", { screen: "app", package: `com.${"a".repeat(300)}` }],
        // alert-actions T1: reply and open-alert are closed shapes.
        ["reply", {}],
        ["reply", { text: "hola" }],
        ["reply", { conversationKey: "whatsapp|Gustavo" }],
        ["reply", { conversationKey: "   ", text: "hola" }],
        ["reply", { conversationKey: "whatsapp|Gustavo", text: "   " }],
        ["reply", { conversationKey: "whatsapp|Gustavo", text: "hola", extra: true }],
        ["reply", {
            conversationKey: `k${"x".repeat(401)}`,
            text: "hola",
        }],
        ["open-alert", {}],
        ["open-alert", { conversationKey: "" }],
        ["open-alert", { alertId: "   " }],
        ["open-alert", { conversationKey: "whatsapp|Gustavo", extra: true }],
        // agent-direct-actions T4: message and contacts are closed shapes.
        ["message", {}],
        ["message", { app: "whatsapp", to: "Ana" }],
        ["message", { app: "whatsapp", text: "hola" }],
        ["message", { app: "signal", to: "Ana", text: "hola" }],
        ["message", { app: "WHATSAPP", to: "Ana", text: "hola" }],
        ["message", { app: "whatsapp", to: "   ", text: "hola" }],
        ["message", { app: "whatsapp", to: "Ana", text: "   " }],
        ["message", { app: "whatsapp", to: "a".repeat(121), text: "hola" }],
        ["message", { app: "whatsapp", to: "Ana", text: "x".repeat(4001) }],
        ["message", { app: "whatsapp", to: "Ana", text: "hola", extra: true }],
        ["contacts", {}],
        ["contacts", { query: "   " }],
        ["contacts", { query: "a".repeat(121) }],
        ["contacts", { query: "ana", limit: 0 }],
        ["contacts", { query: "ana", limit: 11 }],
        ["contacts", { query: "ana", limit: 2.5 }],
        ["contacts", { query: "ana", limit: "5" }],
        ["contacts", { query: "ana", extra: true }],
    ];
    for (const [type, args] of invalid) {
        assert.throws(
            () => normalizeCommandArgs(type, args),
            (err) => err.code === "INVALID_COMMAND",
            `${type} ${JSON.stringify(args)} should be rejected`,
        );
    }
});

test("createCommand builds a pending command that expires after 60 s", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    const command = store.createCommand({ type: "tap", args: { text: "OK" } });

    assert.match(command.id, COMMAND_ID_PATTERN);
    assert.ok(COMMAND_TYPES.includes(command.type));
    assert.deepEqual(command.args, { text: "OK" });
    assert.equal(command.state, "pending");
    assert.equal(command.createdAt, "2026-11-24T12:00:00.000Z");
    assert.equal(command.expiresAt, "2026-11-24T12:01:00.000Z");
    assert.equal(command.deliveredAt, null);
    assert.equal(command.finishedAt, null);
    assert.equal(command.result, null);
    assert.equal(command.error, null);
});

test("takeNext delivers the oldest pending command and skips nothing silently", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    assert.equal(store.takeNext(), null);
    const first = store.createCommand({ type: "screen" });
    clock.advance(1000);
    const second = store.createCommand({ type: "global", args: { action: "home" } });

    const delivered = store.takeNext();
    assert.equal(delivered.id, first.id);
    assert.equal(delivered.state, "delivered");
    assert.equal(delivered.deliveredAt, "2026-11-24T12:00:01.000Z");

    const next = store.takeNext();
    assert.equal(next.id, second.id);
    assert.equal(store.takeNext(), null);
});

test("pending commands expire after 60 s and are never delivered", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    const command = store.createCommand({ type: "tap", args: { text: "OK" } });
    clock.advance(61_000);

    assert.equal(store.takeNext(), null);
    assert.equal(store.getCommand(command.id).state, "expired");
});

test("finishCommand records done and failed, then refuses a second report", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    const doneCommand = store.createCommand({ type: "screen" });
    store.takeNext();
    clock.advance(500);
    const done = store.finishCommand(doneCommand.id, {
        ok: true,
        result: { text: "[0] TextView \"Hola\"" },
    });
    assert.equal(done.ok, true);
    assert.equal(done.command.state, "done");
    assert.equal(done.command.finishedAt, "2026-11-24T12:00:00.500Z");
    assert.deepEqual(done.command.result, { text: "[0] TextView \"Hola\"" });
    assert.equal(done.command.error, null);

    const repeated = store.finishCommand(doneCommand.id, { ok: true });
    assert.deepEqual(repeated, { ok: false, reason: "finished" });

    const failedCommand = store.createCommand({ type: "tap", args: { text: "OK" } });
    store.finishCommand(failedCommand.id, { ok: false, error: "no node found" });
    const failed = store.getCommand(failedCommand.id);
    assert.equal(failed.state, "failed");
    assert.equal(failed.error, "no node found");
    assert.equal(failed.result, null);

    assert.deepEqual(store.finishCommand("phc-000000000000", { ok: true }), {
        ok: false,
        reason: "not_found",
    });
});

test("finishCommand refuses expired commands and bad bodies", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    const command = store.createCommand({ type: "screen" });
    clock.advance(61_000);
    assert.deepEqual(store.finishCommand(command.id, { ok: true }), {
        ok: false,
        reason: "expired",
    });

    const fresh = store.createCommand({ type: "screen" });
    assert.throws(() => store.finishCommand(fresh.id, { ok: "yes" }), /boolean/);

    const tiny = createPhoneStore({
        dataDir: dir,
        now: clock.now,
        log: silentLog,
        maxResultBytes: 64,
    });
    const tinyCommand = tiny.createCommand({ type: "screen" });
    assert.throws(
        () => tiny.finishCommand(tinyCommand.id, { ok: true, result: { blob: "x".repeat(200) } }),
        /exceeds/,
    );
});

test("the queue keeps at most the last N finished commands", async (t) => {
    const dir = await makeDir(t);
    const store = createPhoneStore({
        dataDir: dir,
        now: makeClock().now,
        log: silentLog,
        maxFinished: 3,
    });

    const ids = [];
    for (let index = 0; index < 6; index += 1) {
        const command = store.createCommand({ type: "wait", args: { ms: 0 } });
        ids.push(command.id);
        store.finishCommand(command.id, { ok: true });
    }

    const listed = store.listCommands({ limit: 100 });
    assert.equal(listed.length, 3);
    assert.deepEqual(listed.map((command) => command.id), [ids[5], ids[4], ids[3]]);
});

test("listCommands is newest first and caps the limit", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });

    store.createCommand({ type: "screen" });
    clock.advance(1000);
    store.createCommand({ type: "global", args: { action: "back" } });

    const listed = store.listCommands({ limit: 1 });
    assert.equal(listed.length, 1);
    assert.equal(listed[0].type, "global");
    assert.equal(store.listCommands({ limit: 100 }).length, 2);
});

test("subscribers hear about enqueue, delivery and result", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const store = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });
    const events = [];
    const unsubscribe = store.subscribe(() => events.push(events.length + 1));

    const command = store.createCommand({ type: "screen" });
    store.takeNext();
    store.finishCommand(command.id, { ok: true });
    unsubscribe();
    store.createCommand({ type: "screen" });

    assert.equal(events.length, 3);
});

// --- approvals (phone-approvals, T1) --------------------------------------

function approvalHarness(dir, clock, overrides = {}) {
    const approvals = createPhoneApprovalStore({
        dataDir: dir,
        now: clock.now,
        log: silentLog,
    });
    const store = createPhoneStore({
        dataDir: dir,
        now: clock.now,
        log: silentLog,
        approvalStore: approvals,
        ...overrides,
    });
    return { store, approvals };
}

test("a risky command parks in awaiting_approval and is never delivered", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);
    store.recordStatus({ foregroundApp: { packageName: "com.whatsapp", label: "WhatsApp" } });

    const command = store.createCommand({ type: "tap", args: { text: "Enviar" } });

    assert.equal(command.state, "awaiting_approval");
    assert.equal(command.expiresAt, null);
    assert.match(command.approvalId, APPROVAL_ID_PATTERN);
    assert.equal(command.approvalReason, "risky_text");
    assert.equal(command.approvalTarget, "Enviar");
    assert.equal(store.takeNext(), null);

    const pending = approvals.listApprovals();
    assert.equal(pending.length, 1);
    assert.equal(pending[0].id, command.approvalId);
    assert.equal(pending[0].commandId, command.id);
    assert.deepEqual(pending[0].command, { type: "tap", args: { text: "Enviar" } });
    assert.equal(pending[0].target, "Enviar");
    assert.deepEqual(pending[0].foregroundApp, {
        packageName: "com.whatsapp",
        label: "WhatsApp",
    });
    assert.equal(pending[0].requestedBy, "cli");

    // The 60 s command TTL does not apply while the owner decides.
    clock.advance(5 * 60_000);
    assert.equal(store.takeNext(), null);
    assert.equal(store.getCommand(command.id).state, "awaiting_approval");
});

test("a settings command stays free and is delivered without approval (T7)", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);
    // A sensitive app in front does not matter: a settings intent opens a
    // screen, it never taps or types inside that app.
    store.recordStatus({ foregroundApp: { packageName: "com.whatsapp", label: "WhatsApp" } });

    const command = store.createCommand({
        type: "settings",
        args: { screen: "app", package: "com.whatsapp" },
    });

    assert.equal(command.state, "pending");
    assert.equal(command.approvalId, undefined);
    assert.equal(approvals.listApprovals().length, 0);
    assert.equal(store.takeNext()?.id, command.id);
});

test("approve requeues the command with a fresh TTL, approvalId and approvedTarget", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "tap", args: { text: "Pagar" } });
    clock.advance(30_000);

    const outcome = store.decideApproval(command.approvalId, "approve");
    assert.equal(outcome.ok, true);
    assert.equal(outcome.approval.state, "approved");
    assert.equal(outcome.approval.resultCommandId, command.id);
    assert.equal(approvals.getApproval(command.approvalId).resultCommandId, command.id);

    const requeued = store.getCommand(command.id);
    assert.equal(requeued.state, "pending");
    assert.equal(requeued.expiresAt, "2026-11-24T12:01:30.000Z");
    assert.equal(requeued.approvalId, command.approvalId);
    assert.equal(requeued.args.approvalId, command.approvalId);
    assert.equal(requeued.args.approvedTarget, "Pagar");

    const delivered = store.takeNext();
    assert.equal(delivered.id, command.id);
    assert.equal(delivered.args.approvedTarget, "Pagar");
});

test("a rejected command fails with APPROVAL_REJECTED and never runs", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "type", args: { text: "hola", submit: true } });
    assert.equal(command.state, "awaiting_approval");

    const outcome = store.decideApproval(command.approvalId, "reject");
    assert.equal(outcome.ok, true);
    assert.equal(outcome.approval.state, "rejected");

    const failed = store.getCommand(command.id);
    assert.equal(failed.state, "failed");
    assert.equal(failed.error, "APPROVAL_REJECTED");
    assert.equal(failed.finishedAt, "2026-11-24T12:00:00.000Z");
    assert.equal(store.takeNext(), null);
    assert.equal(approvals.getApproval(command.approvalId).state, "rejected");
});

test("an expired approval fails the command with APPROVAL_EXPIRED and never approves", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "tap", args: { text: "Enviar" } });
    clock.advance(10 * 60_000);

    // Reading the command expires the approval and fails the command.
    const failed = store.getCommand(command.id);
    assert.equal(failed.state, "failed");
    assert.equal(failed.error, "APPROVAL_EXPIRED");
    assert.equal(approvals.getApproval(command.approvalId).state, "expired");
    assert.equal(store.takeNext(), null);

    assert.deepEqual(store.decideApproval(command.approvalId, "approve"), {
        ok: false,
        reason: "expired",
    });
    assert.equal(store.takeNext(), null);
});

test("subscribers hear every approval transition", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store } = approvalHarness(dir, clock);
    const events = [];
    const unsubscribe = store.subscribe(() => events.push(events.length + 1));

    const command = store.createCommand({ type: "tap", args: { text: "Enviar" } });
    store.decideApproval(command.approvalId, "approve");
    unsubscribe();

    assert.equal(events.length, 2);
});

test("APPROVAL_REQUIRED from the phone becomes a new approval for the same command", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "tap", args: { x: 900, y: 2100 } });
    assert.equal(command.state, "pending");
    store.takeNext();

    const outcome = store.finishCommand(command.id, {
        ok: false,
        error: "APPROVAL_REQUIRED",
        result: { nodeText: "Enviar mensaje" },
    });
    assert.equal(outcome.ok, true);
    assert.equal(outcome.command.state, "awaiting_approval");
    assert.equal(outcome.command.error, null);

    const pending = approvals.listApprovals();
    assert.equal(pending.length, 1);
    assert.equal(pending[0].commandId, command.id);
    assert.equal(pending[0].reason, "phone_detected_risky_target");
    assert.equal(pending[0].target, "Enviar mensaje");

    store.decideApproval(pending[0].id, "approve");
    const requeued = store.getCommand(command.id);
    assert.equal(requeued.state, "pending");
    assert.equal(requeued.args.approvedTarget, "Enviar mensaje");
    assert.equal(requeued.args.approvalId, pending[0].id);
    assert.equal(store.takeNext().id, command.id);
});

test("the bypass option exists for tests only and no grant auto-approves", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const gated = store.createCommand({ type: "tap", args: { text: "Enviar" } });
    assert.equal(gated.state, "awaiting_approval");
    assert.equal(approvals.getApproval(gated.approvalId).state, "pending");

    const bypassed = createPhoneStore({
        dataDir: dir,
        now: clock.now,
        log: silentLog,
        approvalStore: approvals,
        bypassApprovals: true,
    });
    assert.equal(bypassed.createCommand({ type: "tap", args: { text: "Enviar" } }).state, "pending");

    // Without an approval store there is nothing to decide against, so the
    // gate is inert; production always wires one in index.mjs.
    const bare = createPhoneStore({ dataDir: dir, now: clock.now, log: silentLog });
    assert.equal(bare.createCommand({ type: "tap", args: { text: "Enviar" } }).state, "pending");
});

test("requestedBy defaults to cli and can be overridden", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    store.createCommand({ type: "tap", args: { text: "Enviar" } });
    store.createCommand({ type: "tap", args: { text: "Enviar" }, requestedBy: "agent" });

    const listed = approvals.listApprovals();
    assert.deepEqual(listed.map((entry) => entry.requestedBy), ["agent", "cli"]);
});

// --- owner bubble turns (phone-bubble, T13) -------------------------------

const OWNER_TURN = "pat-0123456789ab";

test("an owner turn approves a message submit without a pending card", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "type",
        args: { text: "hola Ana", submit: true },
        ownerTurnId: OWNER_TURN,
    });

    // Deliverable at once: no awaiting_approval state and no pending card.
    assert.equal(command.state, "pending");
    assert.match(command.approvalId, APPROVAL_ID_PATTERN);
    assert.equal(command.args.approvalId, command.approvalId);
    assert.equal(command.args.approvedTarget, null);
    assert.equal(command.approvalReason, "type_submit");
    assert.deepEqual(approvals.listApprovals(), []);

    // The approval exists, approved, with the owner's turn as the decision.
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "approved");
    assert.equal(approval.commandId, command.id);
    assert.equal(approval.resultCommandId, command.id);
    assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(approval.requestedBy, "cli");

    const delivered = store.takeNext();
    assert.equal(delivered.id, command.id);
    assert.equal(delivered.args.approvalId, command.approvalId);
    // The phone needs to know WHICH bubble turn approved the step, so it can
    // bind the grant to a turn it started itself (phone-bubble, T18).
    assert.equal(delivered.args.ownerTurnId, OWNER_TURN);
    assert.equal(delivered.args.approvalCategory, "message");
});

test("an owner turn approves a messaging tap inside a messaging app", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);
    store.recordStatus({ foregroundApp: { packageName: "com.whatsapp", label: "WhatsApp" } });

    const byText = store.createCommand({
        type: "tap",
        args: { text: "Enviar" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(byText.state, "pending");
    assert.equal(byText.args.approvedTarget, "Enviar");
    assert.equal(approvals.getApproval(byText.approvalId).state, "approved");

    const byId = store.createCommand({
        type: "tap",
        args: { id: "com.whatsapp:id/send" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(byId.state, "pending");
    assert.equal(byId.approvalReason, "sensitive_app");
    assert.equal(byId.args.approvedTarget, "com.whatsapp:id/send");
    assert.equal(approvals.getApproval(byId.approvalId).state, "approved");

    assert.equal(approvals.listApprovals().length, 0, "nothing stays pending");
});

test("reply is a message gate and open-alert is free navigation", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const reply = store.createCommand({
        type: "reply",
        args: { conversationKey: "whatsapp|Gustavo", text: "Sí se puede bajar." },
    });
    assert.equal(reply.state, "awaiting_approval");
    assert.equal(reply.approvalReason, "type_submit");
    assert.equal(approvals.getApproval(reply.approvalId).state, "pending");

    const open = store.createCommand({
        type: "open-alert",
        args: { conversationKey: "whatsapp|Gustavo" },
    });
    assert.equal(open.state, "pending");
    assert.equal(open.approvalId, undefined);
    assert.equal(store.takeNext()?.id, open.id, "open-alert never waits");

    // The owner's own turn covers the reply like any other message.
    const auto = store.createCommand({
        type: "reply",
        args: { conversationKey: "whatsapp|Gustavo", text: "Sí se puede bajar." },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(auto.state, "pending");
    const autoApproval = approvals.getApproval(auto.approvalId);
    assert.equal(autoApproval.state, "approved");
    assert.equal(autoApproval.decidedBy, `owner-request:${OWNER_TURN}`);
});

test("message is a message gate and contacts is a free read (agent-direct-actions T4)", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const message = store.createCommand({
        type: "message",
        args: { app: "whatsapp", to: "mi cachonín amada", text: "hola mi amor" },
    });
    assert.equal(message.state, "awaiting_approval");
    assert.equal(message.approvalReason, "type_submit");
    assert.equal(approvals.getApproval(message.approvalId).state, "pending");

    const contacts = store.createCommand({
        type: "contacts",
        args: { query: "amada" },
    });
    assert.equal(contacts.state, "pending");
    assert.equal(contacts.approvalId, undefined);
    assert.equal(store.takeNext()?.id, contacts.id, "contacts never waits");

    // The owner's own turn covers the send like any other message.
    const auto = store.createCommand({
        type: "message",
        args: { app: "whatsapp", to: "mi cachonín amada", text: "hola mi amor" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(auto.state, "pending");
    const autoApproval = approvals.getApproval(auto.approvalId);
    assert.equal(autoApproval.state, "approved");
    assert.equal(autoApproval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(auto.args.approvalCategory, "message");
});

test("money keeps the gate in an owner turn; other gated categories are auto-approved", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    // Money stays exactly as today: the owner decides on the notification.
    for (const args of [{ text: "Pagar" }, { text: "Comprar ahora" }, { text: "Transferir" }]) {
        const command = store.createCommand({ type: "tap", args, ownerTurnId: OWNER_TURN });
        assert.equal(command.state, "awaiting_approval", JSON.stringify(args));
        assert.equal(approvals.getApproval(command.approvalId).state, "pending");
    }
    // A bank app is money even when the target has no risky word.
    store.recordStatus({
        foregroundApp: { packageName: "cl.bancoestado.app", label: "Banco Estado" },
    });
    const banking = store.createCommand({
        type: "tap",
        args: { id: "cl.bancoestado.app:id/transfer" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(banking.state, "awaiting_approval");
    assert.equal(banking.approvalReason, "sensitive_app");

    // Back to a messaging app: outside a money foreground these labels keep
    // their own categories (phase 2, F1 gates them as money only in a bank).
    store.recordStatus({ foregroundApp: { packageName: "com.whatsapp", label: "WhatsApp" } });

    // Every other gated category is the owner's own request: auto-approved.
    for (const args of [
        { text: "Eliminar chat" },
        { text: "Borrar" },
        { text: "Confirmar" },
    ]) {
        const command = store.createCommand({ type: "tap", args, ownerTurnId: OWNER_TURN });
        assert.equal(command.state, "pending", JSON.stringify(args));
        const approval = approvals.getApproval(command.approvalId);
        assert.equal(approval.state, "approved", JSON.stringify(args));
        assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    }
});

test("a tap on any label in a money app stays gated inside an owner turn", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);
    store.recordStatus({
        foregroundApp: { packageName: "cl.bancoestado.app", label: "Banco Estado" },
    });

    // Phase 2, F1: "Enviar" and a neutral "Continuar" both leave the account in
    // a bank app, so the owner's turn never auto-approves them.
    for (const args of [{ text: "Enviar" }, { text: "Continuar" }, { text: "Aceptar" }]) {
        const command = store.createCommand({ type: "tap", args, ownerTurnId: OWNER_TURN });
        assert.equal(command.state, "awaiting_approval", JSON.stringify(args));
        assert.equal(command.args.approvalCategory, undefined, JSON.stringify(args));
        assert.equal(approvals.getApproval(command.approvalId).state, "pending");
    }
    assert.equal(store.takeNext(), null, "nothing is delivered unasked");

    // The same label outside the bank keeps the owner-turn grant.
    store.recordStatus({ foregroundApp: { packageName: "com.whatsapp", label: "WhatsApp" } });
    const send = store.createCommand({
        type: "tap",
        args: { text: "Enviar" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(send.state, "pending");
    assert.equal(send.args.approvalCategory, "message");
    assert.equal(approvals.getApproval(send.approvalId).state, "approved");
});

test("requestedBy from the body never authorizes an owner turn", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "type",
        args: { text: "hola", submit: true },
        requestedBy: `owner-request:${OWNER_TURN}`,
    });

    assert.equal(command.state, "awaiting_approval");
    assert.equal(approvals.getApproval(command.approvalId).state, "pending");
    assert.equal(approvals.getApproval(command.approvalId).decidedBy ?? null, null);
});

test("manual approvals and free commands never claim an owner turn", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const manual = store.createCommand({ type: "tap", args: { text: "Enviar" } });
    store.decideApproval(manual.approvalId, "approve");
    const manualDelivered = store.takeNext();
    assert.equal(manualDelivered.id, manual.id);
    assert.equal(manualDelivered.state, "delivered");
    assert.equal(manualDelivered.args.ownerTurnId, undefined);
    assert.equal(manualDelivered.args.approvalCategory, undefined);

    // A money step created inside an owner turn and approved by hand is a
    // manual grant: the command must not claim the turn auto-approved it.
    const gated = store.createCommand({
        type: "tap",
        args: { text: "Pagar" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(gated.state, "awaiting_approval");
    store.decideApproval(gated.approvalId, "approve");
    const gatedDelivered = store.takeNext();
    assert.equal(gatedDelivered.id, gated.id);
    assert.equal(gatedDelivered.args.ownerTurnId, undefined);
    assert.equal(gatedDelivered.args.approvalCategory, undefined);

    // A free step never creates an approval, so it carries nothing either.
    const free = store.createCommand({
        type: "tap",
        args: { text: "Chats" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(free.state, "pending");
    assert.equal(free.args.ownerTurnId, undefined);
    assert.equal(free.args.approvalCategory, undefined);
    assert.equal(approvals.listApprovals().length, 0);
});

test("a manual decision leaves decidedBy empty and still requeues", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "tap", args: { text: "Enviar" } });
    const outcome = store.decideApproval(command.approvalId, "approve");

    assert.equal(outcome.ok, true);
    assert.equal(approvals.getApproval(command.approvalId).decidedBy ?? null, null);
    assert.equal(store.getCommand(command.id).state, "pending");
});


// --- data wipe is a gated destructive step (phone-dashboard, T3 + T6) -----

test("a data wipe tap creates a gated destructive approval", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const wipes = ["Borrar datos", "clear storage", "Eliminar datos", "borrar todos los datos"];
    for (const type of ["tap", "long_press"]) {
        for (const text of wipes) {
            const command = store.createCommand({ type, args: { text } });

            assert.equal(command.state, "awaiting_approval", `${type} ${text}`);
            assert.equal(command.approvalReason, "risky_text", `${type} ${text}`);
            assert.equal(command.approvalTarget, text);
            assert.match(command.approvalId, APPROVAL_ID_PATTERN);

            const approval = approvals.getApproval(command.approvalId);
            assert.equal(approval.state, "pending");
            assert.equal(approval.riskKind, "data_wipe");
            assert.equal(approval.target, text);
            assert.equal(approval.command.type, type);
            assert.deepEqual(approval.command.args, { text });
        }
    }

    // It is a normal gate: approving requeues the command with the same
    // approvalId/approvedTarget a cache clear gets.
    const first = approvals.listApprovals({ state: "pending" })[0];
    const decided = store.decideApproval(first.id, "approve");
    assert.equal(decided.ok, true);
    assert.equal(decided.command.state, "pending");
    assert.equal(decided.command.args.approvalId, first.id);
    assert.equal(decided.command.args.approvedTarget, first.target);
});

test("an owner turn auto-approves a data wipe and keeps its risk kind", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "tap",
        args: { text: "Borrar datos" },
        ownerTurnId: OWNER_TURN,
    });

    // alert-actions T1: every non-money category is the owner's own request.
    assert.equal(command.state, "pending");
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "approved");
    assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(approval.ownerTurnId, OWNER_TURN);
    assert.equal(approval.riskKind, "data_wipe");
});

test("a phone-detected data wipe carries the data-wipe kind", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    // A coordinate tap is free at creation; the phone refuses the wipe node it
    // found under the point and the server turns that into an approval.
    const command = store.createCommand({ type: "tap", args: { x: 540, y: 1200 } });
    assert.equal(command.state, "pending");

    const outcome = store.finishCommand(command.id, {
        ok: false,
        error: "APPROVAL_REQUIRED",
        result: { nodeText: "Borrar datos" },
    });

    assert.equal(outcome.ok, true);
    assert.equal(outcome.command.state, "awaiting_approval");
    const approval = approvals.getApproval(outcome.command.approvalId);
    assert.equal(approval.reason, "phone_detected_risky_target");
    assert.equal(approval.riskKind, "data_wipe");
    assert.equal(approval.target, "Borrar datos");
});

test("clearing the cache is gated without the data-wipe kind", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "tap", args: { text: "Borrar caché" } });

    assert.equal(command.state, "awaiting_approval");
    assert.equal(command.approvalReason, "risky_text");
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "pending");
    assert.equal(approval.riskKind, null);
});

test("an owner turn auto-approves a destructive tap and records its turn id", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "tap",
        args: { text: "Borrar caché" },
        ownerTurnId: OWNER_TURN,
    });

    // alert-actions T1: destructive is not money, so the owner turn covers it.
    assert.equal(command.state, "pending");
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "approved");
    assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(approval.ownerTurnId, OWNER_TURN);
    assert.equal(approval.requestedBy, "cli");
});

test("a phone-detected approval inherits the owner turn of its command", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    // A coordinate tap is free at creation; the phone then refuses the risky
    // node it found under the point and the server turns that into an approval.
    const command = store.createCommand({
        type: "tap",
        args: { x: 540, y: 1200 },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(command.state, "pending");

    const outcome = store.finishCommand(command.id, {
        ok: false,
        error: "APPROVAL_REQUIRED",
        result: { nodeText: "Borrar caché" },
    });
    assert.equal(outcome.ok, true);
    assert.equal(outcome.command.state, "awaiting_approval");
    assert.equal(outcome.command.approvalReason, "phone_detected_risky_target");

    const approval = approvals.getApproval(outcome.command.approvalId);
    assert.equal(approval.state, "pending");
    assert.equal(approval.ownerTurnId, OWNER_TURN);
    assert.equal(approval.requestedBy, "phone");
});

test("a manual approval never carries an owner turn id", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({ type: "tap", args: { text: "Borrar caché" } });

    assert.equal(approvals.getApproval(command.approvalId).ownerTurnId ?? null, null);
});

// --- typed shell command (phone-shell, T4) --------------------------------

test("shell is a command type and validates every action of the contract", () => {
    assert.ok(COMMAND_TYPES.includes("shell"));

    for (const topic of ["storage", "memory", "battery", "packages"]) {
        assert.deepEqual(normalizeCommandArgs("shell", { action: "info", topic }), {
            action: "info",
            topic,
        });
    }
    assert.deepEqual(normalizeCommandArgs("shell", { action: "trim-caches" }), {
        action: "trim-caches",
    });
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "force-stop", package: "com.whatsapp" }),
        { action: "force-stop", package: "com.whatsapp" },
    );
    assert.deepEqual(
        normalizeCommandArgs("shell", {
            action: "background",
            package: "com.whatsapp",
            mode: "ignore",
        }),
        { action: "background", package: "com.whatsapp", mode: "ignore" },
    );
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "background", package: "com.whatsapp", mode: "allow" }),
        { action: "background", package: "com.whatsapp", mode: "allow" },
    );
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "disable", package: "com.facebook.katana" }),
        { action: "disable", package: "com.facebook.katana" },
    );
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "enable", package: "com.facebook.katana" }),
        { action: "enable", package: "com.facebook.katana" },
    );
    // T4b: scan, uninstall and the one-approval batch.
    assert.deepEqual(normalizeCommandArgs("shell", { action: "scan" }), { action: "scan" });
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "uninstall", package: "com.facebook.katana" }),
        { action: "uninstall", package: "com.facebook.katana" },
    );
    const steps = [
        { action: "trim-caches" },
        { action: "uninstall", package: "com.facebook.katana" },
        { action: "background", package: "com.whatsapp", mode: "ignore" },
    ];
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "batch", steps }),
        { action: "batch", steps },
    );

    const invalid = [
        ["shell", {}],
        ["shell", { action: "exec" }],
        ["shell", { action: "scan", topic: "storage" }],
        ["shell", { action: "scan", package: "com.whatsapp" }],
        ["shell", { action: "uninstall" }],
        ["shell", { action: "uninstall", package: "whatsapp" }],
        ["shell", { action: "uninstall", package: "com..x" }],
        ["shell", { action: "uninstall", package: "com.whatsapp", mode: "ignore" }],
        ["shell", { action: "batch" }],
        ["shell", { action: "batch", steps: {} }],
        ["shell", { action: "batch", steps: [] }],
        ["shell", { action: "batch", steps: [{ action: "info", topic: "storage" }] }],
        ["shell", { action: "batch", steps: [{ action: "scan" }] }],
        ["shell", { action: "batch", steps: [{ action: "batch", steps: [{ action: "trim-caches" }] }] }],
        ["shell", { action: "batch", steps: [{ action: "trim-caches" }, { action: "trim-caches" }] }],
        ["shell", { action: "batch", steps: [{ action: "trim-caches", extra: true }] }],
        ["shell", { action: "batch", steps: [{ action: "force-stop" }] }],
        ["shell", { action: "batch", steps: [{ action: "force-stop", package: "whatsapp" }] }],
        ["shell", { action: "batch", steps: [{ action: "background", package: "com.whatsapp", mode: "stop" }] }],
        ["shell", { action: "batch", steps: ["trim-caches"] }],
        ["shell", { action: "batch", steps: [{ action: "trim-caches" }], extra: true }],
        ["shell", {
            action: "batch",
            steps: Array.from({ length: 31 }, (_, index) => ({
                action: "enable",
                package: `com.app${index}`,
            })),
        }],
        ["shell", { action: "info" }],
        ["shell", { action: "info", topic: "wifi" }],
        ["shell", { action: "info", topic: "storage", package: "com.whatsapp" }],
        ["shell", { action: "info", topic: "storage", extra: true }],
        ["shell", { action: "trim-caches", package: "com.whatsapp" }],
        ["shell", { action: "trim-caches", extra: true }],
        ["shell", { action: "force-stop" }],
        ["shell", { action: "force-stop", package: "whatsapp" }],
        ["shell", { action: "force-stop", package: "com..x" }],
        ["shell", { action: "force-stop", package: "" }],
        ["shell", { action: "force-stop", package: `com.${"a".repeat(300)}` }],
        ["shell", { action: "force-stop", package: "com.whatsapp", mode: "ignore" }],
        ["shell", { action: "background", package: "com.whatsapp" }],
        ["shell", { action: "background", package: "com.whatsapp", mode: "stop" }],
        ["shell", { action: "background", mode: "ignore" }],
        ["shell", { action: "disable" }],
        ["shell", { action: "disable", package: "com.whatsapp", mode: "allow" }],
        ["shell", { action: "enable" }],
        ["shell", { action: "enable", command: "pm disable com.x" }],
    ];
    for (const [type, args] of invalid) {
        assert.throws(
            () => normalizeCommandArgs(type, args),
            (err) => err.code === "INVALID_COMMAND",
            `shell ${JSON.stringify(args)} should be rejected`,
        );
    }
});

test("shell batch accepts exactly 1..30 distinct steps", () => {
    for (const count of [1, 30]) {
        const steps = Array.from({ length: count }, (_, index) => ({
            action: "enable",
            package: `com.app${index}`,
        }));
        assert.deepEqual(
            normalizeCommandArgs("shell", { action: "batch", steps }),
            { action: "batch", steps },
        );
    }
});

test("shell info processes, free-ram and standby validate their contract (phone-guardian T3)", () => {
    assert.deepEqual(normalizeCommandArgs("shell", { action: "info", topic: "processes" }), {
        action: "info",
        topic: "processes",
    });
    assert.deepEqual(normalizeCommandArgs("shell", { action: "free-ram" }), {
        action: "free-ram",
    });
    assert.deepEqual(
        normalizeCommandArgs("shell", { action: "free-ram", packages: [] }),
        { action: "free-ram", packages: [] },
    );
    assert.deepEqual(
        normalizeCommandArgs("shell", {
            action: "free-ram",
            packages: ["com.facebook.katana", "com.instagram.android"],
        }),
        { action: "free-ram", packages: ["com.facebook.katana", "com.instagram.android"] },
    );
    for (const bucket of ["active", "working_set", "frequent", "rare", "restricted"]) {
        assert.deepEqual(
            normalizeCommandArgs("shell", {
                action: "standby",
                package: "com.facebook.katana",
                bucket,
            }),
            { action: "standby", package: "com.facebook.katana", bucket },
        );
    }

    const invalid = [
        ["shell", { action: "free-ram", package: "com.facebook.katana" }],
        ["shell", { action: "free-ram", packages: "com.facebook.katana" }],
        ["shell", { action: "free-ram", packages: ["whatsapp"] }],
        ["shell", { action: "free-ram", packages: ["com.idupi.app"] }],
        ["shell", { action: "free-ram", packages: ["com.android.systemui"] }],
        ["shell", {
            action: "free-ram",
            packages: Array.from({ length: 21 }, (_, index) => `com.app${index}`),
        }],
        ["shell", { action: "free-ram", packages: ["com.a.b"], extra: true }],
        ["shell", { action: "standby" }],
        ["shell", { action: "standby", package: "com.x.y" }],
        ["shell", { action: "standby", bucket: "rare" }],
        ["shell", { action: "standby", package: "whatsapp", bucket: "rare" }],
        ["shell", { action: "standby", package: "com.idupi.app", bucket: "rare" }],
        ["shell", { action: "standby", package: "com.x.y", bucket: "cached" }],
        ["shell", { action: "standby", package: "com.x.y", bucket: "rare", extra: true }],
    ];
    for (const [type, args] of invalid) {
        assert.throws(
            () => normalizeCommandArgs(type, args),
            (err) => err.code === "INVALID_COMMAND",
            `shell ${JSON.stringify(args)} should be rejected`,
        );
    }
});

test("guardian validates its closed surface (phone-guardian T3)", () => {
    assert.ok(COMMAND_TYPES.includes("guardian"));
    assert.deepEqual(normalizeCommandArgs("guardian", { action: "list" }), { action: "list" });
    assert.deepEqual(normalizeCommandArgs("guardian", { action: "run" }), { action: "run" });
    for (const level of ["none", "background", "strict", "stop"]) {
        assert.deepEqual(
            normalizeCommandArgs("guardian", {
                action: "add",
                package: "com.facebook.katana",
                level,
            }),
            { action: "add", package: "com.facebook.katana", level },
        );
    }
    assert.deepEqual(
        normalizeCommandArgs("guardian", { action: "remove", package: "com.facebook.katana" }),
        { action: "remove", package: "com.facebook.katana" },
    );

    const invalid = [
        ["guardian", {}],
        ["guardian", { action: "exec" }],
        ["guardian", { action: "list", package: "com.x.y" }],
        ["guardian", { action: "list", level: "strict" }],
        ["guardian", { action: "run", package: "com.x.y" }],
        ["guardian", { action: "add", level: "strict" }],
        ["guardian", { action: "add", package: "com.x.y" }],
        ["guardian", { action: "add", package: "whatsapp", level: "strict" }],
        ["guardian", { action: "add", package: "com.x.y", level: "high" }],
        ["guardian", { action: "add", package: "com.x.y", level: "strict", extra: true }],
        ["guardian", { action: "remove" }],
        ["guardian", { action: "remove", package: "whatsapp" }],
        ["guardian", { action: "remove", package: "com.x.y", level: "none" }],
        ["guardian", { action: "remove", package: `com.${"a".repeat(300)}` }],
    ];
    for (const [type, args] of invalid) {
        assert.throws(
            () => normalizeCommandArgs(type, args),
            (err) => err.code === "INVALID_COMMAND",
            `guardian ${JSON.stringify(args)} should be rejected`,
        );
    }
});

test("free-ram, standby and guardian changes are optimization steps", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const gated = [
        { type: "shell", args: { action: "free-ram", packages: ["com.facebook.katana"] } },
        {
            type: "shell",
            args: { action: "standby", package: "com.facebook.katana", bucket: "restricted" },
        },
        {
            type: "guardian",
            args: { action: "add", package: "com.facebook.katana", level: "strict" },
        },
        { type: "guardian", args: { action: "remove", package: "com.facebook.katana" } },
        { type: "guardian", args: { action: "run" } },
    ];
    for (const command of gated) {
        const created = store.createCommand(command);
        assert.equal(created.state, "awaiting_approval", JSON.stringify(command));
        assert.equal(created.approvalReason, "shell_optimization", JSON.stringify(command));
        assert.equal(approvals.getApproval(created.approvalId).state, "pending");
    }
    assert.equal(store.takeNext(), null);

    // Reads change nothing: delivered at once.
    for (const command of [
        { type: "shell", args: { action: "info", topic: "processes" } },
        { type: "guardian", args: { action: "list" } },
    ]) {
        const created = store.createCommand(command);
        assert.equal(created.state, "pending", JSON.stringify(command));
        assert.equal(created.approvalId, undefined, JSON.stringify(command));
    }

    // Inside an owner turn the same changes are auto-approved.
    const auto = store.createCommand({
        type: "guardian",
        args: { action: "add", package: "com.facebook.katana", level: "strict" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(auto.state, "pending");
    assert.equal(auto.args.approvalCategory, "optimization");
    assert.equal(approvals.getApproval(auto.approvalId).state, "approved");
});

test("devices validates its closed surface (lan-devices T4)", () => {
    assert.ok(COMMAND_TYPES.includes("devices"));
    assert.deepEqual(normalizeCommandArgs("devices", { action: "list" }), { action: "list" });
    assert.deepEqual(normalizeCommandArgs("devices", { action: "scan" }), { action: "scan" });
    assert.deepEqual(normalizeCommandArgs("devices", { action: "pair", id: "dev1" }), {
        action: "pair",
        id: "dev1",
    });
    // A name with spaces is a valid id: the phone resolves it like a contact.
    assert.deepEqual(
        normalizeCommandArgs("devices", { action: "pair", id: "LG webOS TV E533" }),
        { action: "pair", id: "LG webOS TV E533" },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", { action: "pin", id: "dev1", pin: "1A2B3C" }),
        { action: "pin", id: "dev1", pin: "1A2B3C" },
    );

    // home-control T3: `set` labels a device; at least one of room/nickname.
    assert.deepEqual(
        normalizeCommandArgs("devices", { action: "set", id: "dev1", room: "Living" }),
        { action: "set", id: "dev1", room: "Living" },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", { action: "set", id: "dev1", nickname: "Tele grande" }),
        { action: "set", id: "dev1", nickname: "Tele grande" },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", {
            action: "set",
            id: "dev1",
            room: "Cuarto",
            nickname: "Tele chica",
        }),
        { action: "set", id: "dev1", room: "Cuarto", nickname: "Tele chica" },
    );

    // home-control T9: care reads/ranks; explain/apply/revert use one key.
    for (const op of ["options", "info", "updates", "optimize"]) {
        assert.deepEqual(normalizeCommandArgs("devices", { action: "care", id: "dev1", op }), {
            action: "care",
            id: "dev1",
            op,
        });
    }
    for (const action of ["explain", "apply", "revert"]) {
        assert.deepEqual(
            normalizeCommandArgs("devices", { action, id: "dev1", key: "lg.homepromotion" }),
            { action, id: "dev1", key: "lg.homepromotion" },
        );
    }
    assert.deepEqual(
        normalizeCommandArgs("devices", {
            action: "adb-pair",
            id: "dev1",
            port: 37123,
            code: "123456",
        }),
        { action: "adb-pair", id: "dev1", port: 37123, code: "123456" },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", {
            action: "adb-pair",
            id: "dev1",
            host: "192.168.1.12",
            port: 1,
            code: "000000",
        }),
        { action: "adb-pair", id: "dev1", host: "192.168.1.12", port: 1, code: "000000" },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", { action: "adb-connect", id: "dev1" }),
        { action: "adb-connect", id: "dev1" },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", { action: "adb-connect", id: "dev1", port: 65535 }),
        { action: "adb-connect", id: "dev1", port: 65535 },
    );
    assert.deepEqual(
        normalizeCommandArgs("devices", {
            action: "adb-shell",
            id: "dev1",
            cmd: "getprop ro.build.version.release",
        }),
        { action: "adb-shell", id: "dev1", cmd: "getprop ro.build.version.release" },
    );

    const doCommand = (action, value) => {
        const args = { action: "do", id: "dev1", do: value === undefined ? { action } : { action, value } };
        return normalizeCommandArgs("devices", args);
    };
    for (const apply of ["power_off", "power_on", "volume_up", "volume_down", "volume_get", "info"]) {
        assert.deepEqual(doCommand(apply), {
            action: "do",
            id: "dev1",
            do: { action: apply },
        });
    }
    for (const volume of ["0", "50", "100"]) {
        assert.deepEqual(doCommand("volume_set", volume), {
            action: "do",
            id: "dev1",
            do: { action: "volume_set", value: volume },
        });
    }
    // `volume_up`/`volume_down` take an optional step count (1..50).
    for (const [action, steps] of [
        ["volume_up", "1"],
        ["volume_up", "50"],
        ["volume_down", "4"],
        ["volume_down", "50"],
    ]) {
        assert.deepEqual(doCommand(action, steps), {
            action: "do",
            id: "dev1",
            do: { action, value: steps },
        });
    }
    for (const mute of ["on", "off"]) {
        assert.deepEqual(doCommand("mute", mute), {
            action: "do",
            id: "dev1",
            do: { action: "mute", value: mute },
        });
    }
    for (const key of ["home", "back", "up", "down", "left", "right", "ok", "play", "pause", "menu"]) {
        assert.deepEqual(doCommand("key", key), {
            action: "do",
            id: "dev1",
            do: { action: "key", value: key },
        });
    }
    for (const value of ["YouTube", "com.google.android.youtube"]) {
        assert.deepEqual(doCommand("launch", value), {
            action: "do",
            id: "dev1",
            do: { action: "launch", value },
        });
    }
    for (const value of ["http://192.168.1.11:9080", "https://example.com/x?q=1"]) {
        assert.deepEqual(doCommand("open_url", value), {
            action: "do",
            id: "dev1",
            do: { action: "open_url", value },
        });
    }
    assert.deepEqual(doCommand("input", "HDMI1"), {
        action: "do",
        id: "dev1",
        do: { action: "input", value: "HDMI1" },
    });

    const invalid = [
        ["devices", {}],
        ["devices", { action: "exec" }],
        ["devices", { action: "list", id: "dev1" }],
        ["devices", { action: "scan", pin: "1234" }],
        ["devices", { action: "list", extra: true }],
        ["devices", { action: "pair" }],
        ["devices", { action: "pair", id: "" }],
        ["devices", { action: "pair", id: "x".repeat(121) }],
        ["devices", { action: "pair", id: "dev1", pin: "1234" }],
        ["devices", { action: "pair", id: "dev1", do: { action: "info" } }],
        ["devices", { action: "pin", id: "dev1" }],
        ["devices", { action: "pin", id: "dev1", pin: "123" }],
        ["devices", { action: "pin", id: "dev1", pin: "123456789" }],
        ["devices", { action: "pin", id: "dev1", pin: "zzzz" }],
        ["devices", { action: "pin", id: "dev1", pin: "1234", do: { action: "info" } }],
        ["devices", { action: "do", id: "dev1" }],
        ["devices", { action: "do", do: { action: "info" } }],
        ["devices", { action: "do", id: "dev1", do: "power_off" }],
        ["devices", { action: "do", id: "dev1", do: { action: "exec" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "power_off", value: "1" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_set" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_set", value: "-1" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_set", value: "101" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_set", value: "50.5" } }],
        // volume steps are 1..50 and volume_get takes no value.
        ["devices", { action: "do", id: "dev1", do: { action: "volume_down", value: "0" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_down", value: "51" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_up", value: "4.5" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_up", value: "abc" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_get", value: "1" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "volume_get", extra: true } }],
        ["devices", { action: "do", id: "dev1", do: { action: "mute" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "mute", value: "maybe" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "key" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "key", value: "power" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "launch" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "open_url", value: "file:///etc/passwd" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "open_url", value: "javascript:alert(1)" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "open_url", value: "not a url" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "input" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "info", value: "x" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "info", extra: true } }],
        ["devices", { action: "do", id: "dev1", pin: "1234", do: { action: "info" } }],
        ["devices", { action: "do", id: "dev1", do: { action: "launch", value: "x".repeat(301) } }],
        // home-control T3: set requires id and at least one 1..40 char label.
        ["devices", { action: "set" }],
        ["devices", { action: "set", room: "Living" }],
        ["devices", { action: "set", id: "" }],
        ["devices", { action: "set", id: "dev1" }],
        ["devices", { action: "set", id: "dev1", room: "" }],
        ["devices", { action: "set", id: "dev1", nickname: "   " }],
        ["devices", { action: "set", id: "dev1", room: "x".repeat(41) }],
        ["devices", { action: "set", id: "dev1", nickname: "x".repeat(41) }],
        ["devices", { action: "set", id: "dev1", room: "Living", pin: "1234" }],
        ["devices", { action: "set", id: "dev1", room: "Living", do: { action: "info" } }],
        ["devices", { action: "set", id: "dev1", extra: true }],
        ["devices", { action: "pair", id: "dev1", room: "Living" }],
        ["devices", { action: "pin", id: "dev1", pin: "1234", nickname: "x" }],
        ["devices", { action: "do", id: "dev1", room: "Living", do: { action: "info" } }],
        ["devices", { action: "list", room: "Living" }],
        // home-control T9: care/explain/apply/revert/adb-* are closed shapes.
        ["devices", { action: "care", id: "dev1" }],
        ["devices", { action: "care", id: "dev1", op: "exec" }],
        ["devices", { action: "care", id: "dev1", op: "options", key: "x.y.z" }],
        ["devices", { action: "explain", id: "dev1" }],
        ["devices", { action: "apply", id: "dev1", key: "ab" }],
        ["devices", { action: "revert", id: "dev1", key: "UPPER" }],
        ["devices", { action: "revert", id: "dev1", key: "x".repeat(61) }],
        ["devices", { action: "explain", id: "dev1", key: "a.b", extra: true }],
        ["devices", { action: "adb-pair", id: "dev1", code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", port: 37123 }],
        ["devices", { action: "adb-pair", id: "dev1", port: 0, code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", port: 65536, code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", port: 1.5, code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", port: "37123", code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", port: 37123, code: "12345" }],
        ["devices", { action: "adb-pair", id: "dev1", port: 37123, code: "12345a" }],
        ["devices", { action: "adb-pair", id: "dev1", host: "  ", port: 37123, code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", host: "a b", port: 37123, code: "123456" }],
        ["devices", { action: "adb-pair", id: "dev1", port: 37123, code: "123456", pin: "1234" }],
        ["devices", { action: "adb-connect" }],
        ["devices", { action: "adb-connect", id: "dev1", port: 0 }],
        ["devices", { action: "adb-connect", id: "dev1", port: 65536 }],
        ["devices", { action: "adb-connect", id: "dev1", port: 1, code: "123456" }],
        ["devices", { action: "adb-shell", id: "dev1" }],
        ["devices", { action: "adb-shell", id: "dev1", cmd: "" }],
        ["devices", { action: "adb-shell", id: "dev1", cmd: "ls\0" }],
        ["devices", { action: "adb-shell", id: "dev1", cmd: "x".repeat(2001) }],
        ["devices", { action: "adb-shell", id: "dev1", cmd: "ls", port: 5555 }],
    ];
    for (const [type, args] of invalid) {
        assert.throws(
            () => normalizeCommandArgs(type, args),
            (err) => err.code === "INVALID_COMMAND",
            `devices ${JSON.stringify(args)} should be rejected`,
        );
    }
});

test("devices get takes an optional sensor and only get accepts one (T5)", () => {
    assert.deepEqual(normalizeCommandArgs("devices", { action: "get", id: "xiaomi:1" }), {
        action: "get",
        id: "xiaomi:1",
    });
    for (const sensor of ["humidity", "pm2.5-density", "filter-life-level", "temperature"]) {
        assert.deepEqual(
            normalizeCommandArgs("devices", { action: "get", id: "xiaomi:1", sensor }),
            { action: "get", id: "xiaomi:1", sensor },
        );
    }

    // The sensor key is 2..40 chars of letters, digits, dot, dash or underscore.
    for (const sensor of ["a", "x".repeat(41), "temperatura del aire", "pm2.5/now", ""]) {
        assert.throws(
            () => normalizeCommandArgs("devices", { action: "get", id: "xiaomi:1", sensor }),
            (err) => err.code === "INVALID_COMMAND",
            `sensor ${JSON.stringify(sensor)} should be rejected`,
        );
    }
    assert.throws(
        () => normalizeCommandArgs("devices", { action: "get", id: "xiaomi:1", sensor: 42 }),
        (err) => err.code === "INVALID_COMMAND",
    );
    assert.throws(
        () => normalizeCommandArgs("devices", { action: "get" }),
        (err) => err.code === "INVALID_COMMAND",
    );

    // Any other action carrying a sensor is refused.
    for (const args of [
        { action: "list", sensor: "humidity" },
        { action: "scan", sensor: "humidity" },
        { action: "pair", id: "dev1", sensor: "humidity" },
        { action: "set", id: "dev1", room: "Living", sensor: "humidity" },
        {
            action: "do",
            id: "dev1",
            do: { action: "power", value: "on" },
            sensor: "humidity",
        },
    ]) {
        assert.throws(
            () => normalizeCommandArgs("devices", args),
            (err) => err.code === "INVALID_COMMAND",
            JSON.stringify(args),
        );
    }
});

test("devices do accepts the Xiaomi value actions (T5)", () => {
    const doCommand = (action, value) =>
        normalizeCommandArgs("devices", {
            action: "do",
            id: "xiaomi:1",
            do: { action, value },
        });

    for (const power of ["on", "off"]) {
        assert.deepEqual(doCommand("power", power), {
            action: "do",
            id: "xiaomi:1",
            do: { action: "power", value: power },
        });
    }
    for (const mode of ["0", "3", "12"]) {
        assert.deepEqual(doCommand("mode", mode), {
            action: "do",
            id: "xiaomi:1",
            do: { action: "mode", value: mode },
        });
    }
    for (const level of ["0", "1", "3"]) {
        assert.deepEqual(doCommand("fan_level", level), {
            action: "do",
            id: "xiaomi:1",
            do: { action: "fan_level", value: level },
        });
    }
    for (const brightness of ["1", "50", "100"]) {
        assert.deepEqual(doCommand("brightness", brightness), {
            action: "do",
            id: "xiaomi:1",
            do: { action: "brightness", value: brightness },
        });
    }
    for (const temperature of ["16", "24", "32"]) {
        assert.deepEqual(doCommand("target_temperature", temperature), {
            action: "do",
            id: "xiaomi:1",
            do: { action: "target_temperature", value: temperature },
        });
    }
    for (const slug of ["toggle", "reset-filter-life", "set_mode", "reset_filter"]) {
        assert.deepEqual(doCommand("action", slug), {
            action: "do",
            id: "xiaomi:1",
            do: { action: "action", value: slug },
        });
    }

    const invalid = [
        ["power", "maybe"],
        ["power", "true"],
        ["power", undefined],
        ["mode", "abc"],
        ["mode", "1234"],
        ["mode", "1.5"],
        ["mode", undefined],
        ["fan_level", "abc"],
        ["fan_level", "1.5"],
        ["fan_level", "-1"],
        ["fan_level", undefined],
        ["brightness", "0"],
        ["brightness", "101"],
        ["brightness", "abc"],
        ["brightness", undefined],
        ["target_temperature", "15"],
        ["target_temperature", "33"],
        ["target_temperature", "abc"],
        ["target_temperature", undefined],
        ["action", "a"],
        ["action", "UPPER"],
        ["action", "reset filter"],
        ["action", "x".repeat(61)],
        ["action", undefined],
    ];
    for (const [action, value] of invalid) {
        assert.throws(
            () => doCommand(action, value),
            (err) => err.code === "INVALID_COMMAND",
            `${action} ${JSON.stringify(value)} should be rejected`,
        );
    }
});

test("devices pair/pin/do are device-category gates and list/scan are free", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const gated = [
        { type: "devices", args: { action: "pair", id: "dev1" } },
        { type: "devices", args: { action: "pin", id: "dev1", pin: "1A2B3C" } },
        {
            type: "devices",
            args: { action: "do", id: "dev1", do: { action: "power_off" } },
        },
        {
            type: "devices",
            args: { action: "do", id: "dev1", do: { action: "volume_set", value: "15" } },
        },
        {
            type: "devices",
            args: { action: "do", id: "dev1", do: { action: "volume_down", value: "4" } },
        },
        // home-control T9: care optimize and the apply/revert/adb actions
        // change the device, so they wait for the owner outside a turn.
        { type: "devices", args: { action: "care", id: "dev1", op: "optimize" } },
        { type: "devices", args: { action: "apply", id: "dev1", key: "lg.homepromotion" } },
        { type: "devices", args: { action: "revert", id: "dev1", key: "lg.homepromotion" } },
        {
            type: "devices",
            args: { action: "adb-pair", id: "dev1", port: 37123, code: "123456" },
        },
        { type: "devices", args: { action: "adb-connect", id: "dev1" } },
        {
            type: "devices",
            args: { action: "adb-shell", id: "dev1", cmd: "getprop ro.build.version.release" },
        },
    ];
    for (const command of gated) {
        const created = store.createCommand(command);
        assert.equal(created.state, "awaiting_approval", JSON.stringify(command));
        assert.equal(created.approvalReason, "device_control", JSON.stringify(command));
        assert.equal(created.approvalTarget, "dev1", JSON.stringify(command));
        assert.equal(approvals.getApproval(created.approvalId).state, "pending");
    }
    assert.equal(store.takeNext(), null);

    // Reads and labels are free outside an owner turn: list/scan/set and the
    // care reads/ranks (`options`/`info`/`updates`) plus `explain`.
    for (const args of [
        { action: "list" },
        { action: "scan" },
        { action: "set", id: "dev1", room: "Living" },
        { action: "set", id: "dev1", nickname: "Tele grande" },
        { action: "care", id: "dev1", op: "options" },
        { action: "care", id: "dev1", op: "info" },
        { action: "care", id: "dev1", op: "updates" },
        { action: "explain", id: "dev1", key: "lg.homepromotion" },
        // Volume read only: no gate.
        { action: "do", id: "dev1", do: { action: "volume_get" } },
    ]) {
        const created = store.createCommand({ type: "devices", args });
        assert.equal(created.state, "pending", JSON.stringify(args));
        assert.equal(created.approvalId, undefined, JSON.stringify(args));
    }

    // Inside an owner turn the device actions are auto-approved (not money).
    const auto = store.createCommand({
        type: "devices",
        args: { action: "do", id: "dev1", do: { action: "volume_set", value: "30" } },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(auto.state, "pending");
    assert.equal(auto.args.approvalCategory, "device");
    assert.equal(approvals.getApproval(auto.approvalId).state, "approved");
});

test("adb-shell is never auto-approved by an owner turn (M3)", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "devices",
        args: { action: "adb-shell", id: "dev1", cmd: "getprop ro.build.version.release" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(command.state, "awaiting_approval");
    assert.equal(command.approvalReason, "device_control");
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "pending");
    assert.equal(approval.decidedBy ?? null, null);
    assert.equal(store.takeNext(), null);

    // The owner can still approve it by hand.
    const decided = store.decideApproval(command.approvalId, "approve");
    assert.equal(decided.ok, true);
    assert.equal(store.takeNext().id, command.id);
});

test("devices get is free and a Xiaomi do is gated then auto-approved in a turn (T5)", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    // `get` reads sensors: free, delivered at once.
    for (const args of [
        { action: "get", id: "xiaomi:1" },
        { action: "get", id: "xiaomi:1", sensor: "relative-humidity" },
    ]) {
        const created = store.createCommand({ type: "devices", args });
        assert.equal(created.state, "pending", JSON.stringify(args));
        assert.equal(created.approvalId, undefined, JSON.stringify(args));
    }

    // Every Xiaomi do action waits for the owner outside a turn...
    const gated = [
        { action: "power", value: "on" },
        { action: "mode", value: "1" },
        { action: "fan_level", value: "3" },
        { action: "brightness", value: "100" },
        { action: "target_temperature", value: "24" },
        { action: "action", value: "reset-filter-life" },
    ];
    for (const doAction of gated) {
        const created = store.createCommand({
            type: "devices",
            args: { action: "do", id: "xiaomi:1", do: doAction },
        });
        assert.equal(created.state, "awaiting_approval", JSON.stringify(doAction));
        assert.equal(created.approvalReason, "device_control", JSON.stringify(doAction));
        assert.equal(created.approvalTarget, "xiaomi:1", JSON.stringify(doAction));
        assert.equal(approvals.getApproval(created.approvalId).state, "pending");
    }

    // ...and is auto-approved inside an owner turn, money rules untouched.
    for (const doAction of gated) {
        const auto = store.createCommand({
            type: "devices",
            args: { action: "do", id: "xiaomi:1", do: doAction },
            ownerTurnId: OWNER_TURN,
        });
        assert.equal(auto.state, "pending", JSON.stringify(doAction));
        assert.equal(auto.args.approvalCategory, "device", JSON.stringify(doAction));
        assert.equal(approvals.getApproval(auto.approvalId).state, "approved");
    }
});

test("shell refuses the protected packages for stop, background, disable and uninstall", () => {
    const protectedPackages = [
        "com.idupi.app",
        "com.idupi.shell",
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers.settings",
        "com.google.android.gms",
        "com.sec.android.app.launcher",
        "com.samsung.android.honeyboard",
    ];
    for (const packageName of protectedPackages) {
        for (const action of ["force-stop", "disable", "uninstall"]) {
            assert.throws(
                () => normalizeCommandArgs("shell", { action, package: packageName }),
                (err) => err.code === "INVALID_COMMAND" && /protected/.test(err.message),
                `${action} ${packageName} must be refused`,
            );
        }
        assert.throws(
            () => normalizeCommandArgs("shell", { action: "background", package: packageName, mode: "ignore" }),
            (err) => err.code === "INVALID_COMMAND" && /protected/.test(err.message),
            `background ${packageName} must be refused`,
        );
    }
    // Enabling is the undo, so the protected list never blocks it. `android`
    // itself is not a package id by the shared regex, so only the dotted ids
    // are reachable at all.
    for (const packageName of protectedPackages.filter((name) => name.includes("."))) {
        assert.deepEqual(
            normalizeCommandArgs("shell", { action: "enable", package: packageName }),
            { action: "enable", package: packageName },
        );
    }
});

test("shell info, trim-caches, force-stop and background park for the owner", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const gated = [
        { action: "trim-caches" },
        { action: "force-stop", package: "com.whatsapp" },
        { action: "background", package: "com.whatsapp", mode: "ignore" },
    ];
    for (const args of gated) {
        const command = store.createCommand({ type: "shell", args });
        assert.equal(command.state, "awaiting_approval", JSON.stringify(args));
        assert.equal(command.approvalReason, "shell_optimization");
        assert.equal(approvals.getApproval(command.approvalId).state, "pending");
    }
    assert.equal(store.takeNext(), null, "nothing optimization-level runs unasked");

    // info and enable change nothing: they are delivered at once.
    const info = store.createCommand({ type: "shell", args: { action: "info", topic: "storage" } });
    assert.equal(info.state, "pending");
    assert.equal(info.approvalId, undefined);
    assert.equal(store.takeNext()?.id, info.id);

    const enable = store.createCommand({
        type: "shell",
        args: { action: "enable", package: "com.facebook.katana" },
    });
    assert.equal(enable.state, "pending");
    assert.equal(enable.approvalId, undefined);
});

test("shell disable is auto-approved inside an owner turn and gated outside", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "shell",
        args: { action: "disable", package: "com.facebook.katana" },
        ownerTurnId: OWNER_TURN,
    });

    // T4c: the owner's own shell request is the consent.
    assert.equal(command.state, "pending");
    assert.equal(command.args.approvalCategory, "destructive");
    assert.equal(command.args.ownerTurnId, OWNER_TURN);
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "approved");
    assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(approval.ownerTurnId, OWNER_TURN);
    assert.deepEqual(approval.command, {
        type: "shell",
        args: { action: "disable", package: "com.facebook.katana" },
    });

    // Without an owner turn the same step keeps its gate.
    const gated = store.createCommand({
        type: "shell",
        args: { action: "disable", package: "com.facebook.katana" },
    });
    assert.equal(gated.state, "awaiting_approval");
    assert.equal(approvals.getApproval(gated.approvalId).state, "pending");
});

test("shell scan is free: it reads what the batch will propose", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store } = approvalHarness(dir, clock);

    const scan = store.createCommand({ type: "shell", args: { action: "scan" } });

    assert.equal(scan.state, "pending");
    assert.equal(scan.approvalId, undefined);
    assert.equal(store.takeNext()?.id, scan.id);
});

test("shell uninstall is auto-approved inside an owner turn and gated outside", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "shell",
        args: { action: "uninstall", package: "com.facebook.katana" },
        ownerTurnId: OWNER_TURN,
    });

    // T4c: the owner's own request covers a single shell uninstall.
    assert.equal(command.state, "pending");
    assert.equal(command.approvalReason, "shell_destructive");
    assert.equal(command.args.approvalCategory, "destructive");
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "approved");
    assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(approval.ownerTurnId, OWNER_TURN);
    // It is deliverable now, unlike the gated one below.
    assert.equal(store.takeNext()?.id, command.id);

    // Outside an owner turn the uninstall never runs unasked.
    const gated = store.createCommand({
        type: "shell",
        args: { action: "uninstall", package: "com.facebook.katana" },
    });
    assert.equal(gated.state, "awaiting_approval");
    assert.equal(approvals.getApproval(gated.approvalId).state, "pending");
    assert.equal(store.takeNext()?.id ?? null, null);
});

test("shell batch is auto-approved inside an owner turn and one plan outside", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const steps = [
        { action: "trim-caches" },
        { action: "uninstall", package: "com.facebook.katana" },
    ];
    const command = store.createCommand({
        type: "shell",
        args: { action: "batch", steps },
        ownerTurnId: OWNER_TURN,
    });

    // T4c: the owner's own request is the consent for its plan.
    assert.equal(command.state, "pending");
    assert.equal(command.approvalReason, "shell_plan");
    assert.equal(command.args.approvalCategory, "plan");
    assert.equal(command.args.ownerTurnId, OWNER_TURN);
    const approval = approvals.getApproval(command.approvalId);
    assert.equal(approval.state, "approved");
    assert.equal(approval.decidedBy, `owner-request:${OWNER_TURN}`);
    assert.equal(approval.ownerTurnId, OWNER_TURN);
    assert.equal(approval.riskKind, "batch_destructive");

    // A batch without uninstall/disable is auto-approved the same way and has
    // no destructive kind.
    const safe = store.createCommand({
        type: "shell",
        args: { action: "batch", steps: [{ action: "trim-caches" }] },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(safe.state, "pending");
    assert.equal(safe.args.approvalCategory, "plan");
    const safeApproval = approvals.getApproval(safe.approvalId);
    assert.equal(safeApproval.state, "approved");
    assert.equal(safeApproval.riskKind ?? null, null);
    // Both auto-approved plans are deliverable; drain them before proving the
    // gated one is not.
    assert.equal(store.takeNext()?.id, command.id);
    assert.equal(store.takeNext()?.id, safe.id);

    // Outside an owner turn the same batch waits as exactly ONE plan approval.
    const gated = store.createCommand({
        type: "shell",
        args: { action: "batch", steps },
    });
    assert.equal(gated.state, "awaiting_approval");
    assert.equal(gated.approvalReason, "shell_plan");
    const gatedApproval = approvals.getApproval(gated.approvalId);
    assert.equal(gatedApproval.state, "pending");
    assert.equal(gatedApproval.riskKind, "batch_destructive");
    assert.equal(store.takeNext(), null);
});

test("an owner turn auto-approves an optimization shell step like a message", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const trims = store.createCommand({
        type: "shell",
        args: { action: "trim-caches" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(trims.state, "pending", "clearing caches needs no pending card");
    assert.equal(trims.args.approvalId, trims.approvalId);
    assert.equal(trims.approvalReason, "shell_optimization");
    const trimApproval = approvals.getApproval(trims.approvalId);
    assert.equal(trimApproval.state, "approved");
    assert.equal(trimApproval.decidedBy, `owner-request:${OWNER_TURN}`);

    for (const args of [
        { action: "force-stop", package: "com.whatsapp" },
        { action: "background", package: "com.whatsapp", mode: "ignore" },
    ]) {
        const command = store.createCommand({ type: "shell", args, ownerTurnId: OWNER_TURN });
        assert.equal(command.state, "pending", JSON.stringify(args));
        assert.equal(approvals.getApproval(command.approvalId).state, "approved");
    }
    assert.deepEqual(approvals.listApprovals(), [], "nothing stays pending");

    // The delivered command carries the turn id and the category that
    // justified the grant, exactly like an auto-approved message step.
    const delivered = store.takeNext();
    assert.equal(delivered.id, trims.id);
    assert.equal(delivered.args.ownerTurnId, OWNER_TURN);
    assert.equal(delivered.args.approvalCategory, "optimization");
});

test("optimization auto-approval leaves the message behaviour unchanged", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const message = store.createCommand({
        type: "type",
        args: { text: "hola Ana", submit: true },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(message.state, "pending");
    assert.equal(message.args.approvalCategory, "message");
    assert.equal(approvals.getApproval(message.approvalId).state, "approved");
});

test("an optimization shell step without an owner turn keeps the normal gate", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    const command = store.createCommand({
        type: "shell",
        args: { action: "trim-caches" },
    });

    assert.equal(command.state, "awaiting_approval");
    assert.equal(approvals.getApproval(command.approvalId).state, "pending");
    assert.equal(command.args.ownerTurnId, undefined);
    assert.equal(command.args.approvalCategory, undefined);
});

test("system commands validate arguments, keep reads free, and auto-approve device controls in owner turns", async (t) => {
    const dir = await makeDir(t);
    const clock = makeClock();
    const { store, approvals } = approvalHarness(dir, clock);

    // Read-only state and safe URL navigation are free without an owner turn.
    const stateCmd = store.createCommand({ type: "system", args: { action: "state" } });
    assert.equal(stateCmd.state, "pending");
    assert.deepEqual(stateCmd.args, { action: "state" });

    const urlCmd = store.createCommand({
        type: "system",
        args: { action: "open-url", value: "https://example.com/docs" },
    });
    assert.equal(urlCmd.state, "pending");
    assert.deepEqual(urlCmd.args, { action: "open-url", value: "https://example.com/docs" });
    assert.deepEqual(approvals.listApprovals(), []);

    // Hardware/system toggles are gated outside an owner turn...
    const externalTorch = store.createCommand({
        type: "system",
        args: { action: "torch", value: "on" },
    });
    assert.equal(externalTorch.state, "awaiting_approval");
    assert.equal(externalTorch.approvalReason, "device_control");
    assert.equal(approvals.getApproval(externalTorch.approvalId).state, "pending");

    // ...and auto-approved inside an owner bubble turn with category "device".
    const ownerBrightness = store.createCommand({
        type: "system",
        args: { action: "brightness", value: "60" },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(ownerBrightness.state, "pending");
    assert.equal(ownerBrightness.args.ownerTurnId, OWNER_TURN);
    assert.equal(ownerBrightness.args.approvalCategory, "device");
    assert.equal(approvals.getApproval(ownerBrightness.approvalId).state, "approved");

    // Alarm and timer preserve optional trimmed labels; invalid payloads throw.
    const ownerAlarm = store.createCommand({
        type: "system",
        args: { action: "alarm", value: "07:15", label: "  Despertar  " },
        ownerTurnId: OWNER_TURN,
    });
    assert.equal(ownerAlarm.args.value, "07:15");
    assert.equal(ownerAlarm.args.label, "Despertar");

    for (const badArgs of [
        {},
        { action: "bogus" },
        { action: "state", value: "on" },
        { action: "torch", value: "strobe" },
        { action: "volume", stream: "media", value: "105" },
        { action: "open-url", value: "javascript:alert(1)" },
        { action: "open-url", value: "file:///etc/passwd" },
        { action: "alarm", value: "24:00" },
        { action: "timer", value: "0" },
        { action: "wifi", value: "toggle" },
        { action: "brightness", value: "101" },
        { action: "dark-mode", value: "night" },
    ]) {
        assert.throws(
            () => store.createCommand({ type: "system", args: badArgs }),
            (err) => err instanceof Error && err.code === "INVALID_COMMAND",
            JSON.stringify(badArgs),
        );
    }
});
