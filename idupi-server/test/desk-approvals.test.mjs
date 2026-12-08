// Tests for the desk approval registry (G4a).
//
// The registry is the gate between `idupi-desk run` and the owner's click.
// These tests pin the fail-closed behaviour: no owner answer means rejected,
// cancellation rejects, the first decision wins and a bad id is unknown.

import test from "node:test";
import assert from "node:assert/strict";

import { createDeskApprovalRegistry } from "../lib/desk-approvals.mjs";
import { containsHiddenCharacters, stripHiddenCharacters } from "../lib/desk-approvals.mjs";

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

test("approve resolves the waiting command with source owner", async () => {
    const settled = [];
    const registry = createDeskApprovalRegistry({
        onSettled: (approval, decision) => settled.push({ id: approval.id, decision }),
    });

    const { approval, wait } = registry.register({
        turnId: "dst-000000000001",
        detail: "dir",
    });
    assert.match(approval.id, /^dap-[0-9a-f]{12}$/);
    assert.equal(approval.turnId, "dst-000000000001");
    assert.equal(registry.pending().length, 1);

    const result = registry.resolve(approval.id, true);
    assert.equal(result.ok, true);
    assert.deepEqual(await wait, { approved: true, source: "owner" });
    assert.equal(registry.pending().length, 0);
    assert.equal(settled.length, 1);
    assert.equal(settled[0].decision.approved, true);

    // A second decision cannot flip the first one.
    const second = registry.resolve(approval.id, false);
    assert.equal(second.ok, false);
    assert.equal(second.status, 404);
});

test("a rejected command resolves with approved false", async () => {
    const registry = createDeskApprovalRegistry();
    const { approval, wait } = registry.register({ turnId: "dst-000000000002" });
    registry.resolve(approval.id, false);
    assert.deepEqual(await wait, { approved: false, source: "owner" });
});

test("the deadline rejects instead of approving", async (t) => {
    const settled = [];
    const registry = createDeskApprovalRegistry({
        deadlineMs: 30,
        onSettled: (approval, decision) => settled.push(decision),
    });
    const { wait } = registry.register({ turnId: "dst-000000000003", detail: "npm install" });
    // The deadline timer is unref'd on purpose so a pending approval never
    // holds the server process open. Hold this test's loop open the same way
    // the server's other handles do; otherwise an empty loop can end before
    // the timeout fires (seen on the Windows CI runner).
    const keepAlive = setInterval(() => {}, 1000);
    t.after(() => clearInterval(keepAlive));
    const result = await wait;
    assert.deepEqual(result, { approved: false, source: "timeout" });
    assert.equal(settled.length, 1);
    assert.equal(registry.pending().length, 0);
});

test("cancelling a turn rejects everything it left pending", async () => {
    const registry = createDeskApprovalRegistry();
    const first = registry.register({ turnId: "dst-000000000004", detail: "a" });
    const second = registry.register({ turnId: "dst-000000000004", detail: "b" });
    const other = registry.register({ turnId: "dst-000000000005", detail: "c" });

    assert.equal(registry.cancelForTurn("dst-000000000004"), 2);
    assert.deepEqual(await first.wait, { approved: false, source: "cancelled" });
    assert.deepEqual(await second.wait, { approved: false, source: "cancelled" });
    assert.equal(registry.pending().length, 1);
    assert.equal(registry.pending()[0].id, other.approval.id);

    registry.cancelAll();
    assert.deepEqual(await other.wait, { approved: false, source: "cancelled" });
});

test("an unknown or malformed id is a 404 and does not throw", () => {
    const registry = createDeskApprovalRegistry();
    assert.equal(registry.resolve("dap-ffffffffffff", true).status, 404);
    assert.equal(registry.resolve("../x", true).status, 404);
    assert.equal(registry.resolve(undefined, true).status, 404);
});

test("a registered entry keeps only bounded fields", async () => {
    const registry = createDeskApprovalRegistry();
    const { approval, wait } = registry.register({
        turnId: "dst-000000000006",
        title: "x".repeat(500),
        detail: "y".repeat(5000),
    });
    assert.ok(approval.title.length <= 120);
    assert.ok(approval.detail.length <= 2000);
    registry.resolve(approval.id, false);
    await wait;
    assert.equal(typeof approval.expiresAt, "string");
});

test("bidi and zero-width characters are stripped and flagged (L1)", async () => {
    const registry = createDeskApprovalRegistry();
    const plain = registry.register({ turnId: "dst-000000000008", detail: "echo hola" });
    assert.equal(plain.approval.detail, "echo hola");
    assert.equal(plain.approval.suspicious, undefined);
    registry.cancelForTurn("dst-000000000008");

    const sneaky = `echo hola\u202Eevil\u200B.exe\uFEFF`;
    assert.equal(containsHiddenCharacters(sneaky), true);
    assert.equal(stripHiddenCharacters(sneaky), "echo holaevil.exe");
    const { approval, wait } = registry.register({
        turnId: "dst-000000000009",
        detail: sneaky,
    });
    assert.equal(approval.detail, "echo holaevil.exe");
    assert.equal(approval.suspicious, true);
    registry.resolve(approval.id, false);
    await wait;
});

test("waiters can be checked without racing the deadline", async () => {
    const registry = createDeskApprovalRegistry({ deadlineMs: 50 });
    const { approval, wait } = registry.register({ turnId: "dst-000000000007" });
    await sleep(10);
    registry.resolve(approval.id, true);
    assert.deepEqual(await wait, { approved: true, source: "owner" });
});
