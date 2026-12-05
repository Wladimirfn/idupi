import test from "node:test";
import assert from "node:assert/strict";
import {
    adjacentTab,
    contrastRatio,
    normalizeTab,
    resumeSummary,
    sortNotifications,
    visualState,
    DESK_TABS,
} from "../web/desk/ui-state.mjs";

test("tab order, keyboard wrap and safe defaults", () => {
    assert.deepEqual(DESK_TABS, ["chat", "notices", "approvals", "projects", "settings"]);
    assert.equal(normalizeTab("settings"), "settings");
    assert.equal(normalizeTab(null), "chat");
    assert.equal(normalizeTab("unexpected"), "chat");
    assert.equal(adjacentTab("chat", -1), "settings");
    assert.equal(adjacentTab("settings", 1), "chat");
    assert.equal(adjacentTab("unknown", 1), "notices");
});

test("water state has an explicit priority and Spanish copy", () => {
    assert.equal(visualState().id, "unavailable");
    assert.equal(visualState({ connected: true }).id, "ready");
    assert.equal(visualState({ connected: true, turns: [{ status: "running" }] }).id, "working");
    assert.equal(visualState({ connected: true, turns: [{ status: "queued" }] }).id, "working");
    assert.equal(visualState({ connected: true, computer: true }).id, "controlling");
    assert.equal(visualState({ connected: true, approvals: [{}], notifications: [{}] }).id, "needs-you");
    assert.equal(visualState({ connected: true, computer: true, approvals: [{}] }).id, "controlling");
    assert.equal(visualState({ connected: true, computer: true, turns: [{ status: "running" }] }).id, "controlling");
    assert.equal(visualState({ connected: true, approvals: [{}], turns: [{ status: "running" }] }).id, "needs-you");
    assert.equal(visualState({ connected: false, computer: true, approvals: [{}], turns: [{ status: "running" }] }).id, "unavailable");
    assert.equal(visualState({ connected: false, notifications: [{}] }).id, "unavailable");
    assert.equal(visualState({ connected: true }).title, "Un momento de calma.");
    assert.match(visualState().title, /conexión/);
});

test("notifications put important items first, then the newest", () => {
    const sorted = sortNotifications([
        { id: "old-high", importance: "high", receivedAt: "2026-01-01T08:00:00Z" },
        { id: "new-normal", receivedAt: "2026-01-01T12:00:00Z" },
        { id: "new-high", importance: "high", receivedAt: "2026-01-01T11:00:00Z" },
        { id: "old-normal", importance: "normal", receivedAt: "2026-01-01T09:00:00Z" },
    ]);
    assert.deepEqual(sorted.map((item) => item.id), [
        "new-high",
        "old-high",
        "new-normal",
        "old-normal",
    ]);
    assert.deepEqual(sortNotifications(null), []);
    const source = [{ id: "a" }];
    assert.notEqual(sortNotifications(source), source, "sorting must not mutate the feed");
});

test("resume summaries are bounded and safe for unavailable memory", () => {
    assert.equal(resumeSummary({ available: true, summary: " Siguiente: revisar el chat " }), "Siguiente: revisar el chat");
    assert.match(resumeSummary({ available: false }), /Aún no hay/);
    assert.match(resumeSummary({ available: true }), /Aún no hay/);
    assert.equal(resumeSummary({ available: true, summary: "x".repeat(3000) }).length, 1000);
});

test("message foregrounds pass WCAG AA on their solid dark surfaces", () => {
    assert.ok(contrastRatio("#e5e7eb", "#1b253a") >= 4.5);
    assert.ok(contrastRatio("#e5e7eb", "#090d16") >= 4.5);
    assert.ok(contrastRatio("#f8faff", "#3f3f9e") >= 4.5);
});
