// Tests for the project idle notifier (G5e): one notification per quiet
// period, exit notification, ANSI stripping and the ≤ 300-char cap. A fake
// clock and fake subscribe stand in for the PTY manager.
//
// Run (from repo root):
//   node --test idupi-server/test/project-idle.test.mjs

import test from "node:test";
import assert from "node:assert/strict";

import {
    IDLE_MS,
    MAX_QUIET_TEXT_CHARS,
    buildIdleNotification,
    createIdleNotifier,
    createIdleNotifierRegistry,
    quietTailText,
} from "../lib/project-idle.mjs";

const silentLog = { info() {}, warn() {} };

/** Fake scheduler: timers fire only when `advance()` reaches them. */
function fakeClock() {
    let time = 0;
    let nextId = 1;
    const timers = new Map();
    return {
        now: () => time,
        setTimer(fn, ms) {
            const id = nextId++;
            timers.set(id, { at: time + ms, fn });
            return id;
        },
        clearTimer(id) {
            timers.delete(id);
        },
        advance(ms) {
            time += ms;
            for (const [id, timer] of [...timers]) {
                if (timer.at <= time) {
                    timers.delete(id);
                    timer.fn();
                }
            }
        },
        pending: () => timers.size,
    };
}

/** Fake subscribe that lets a test push data and exit. */
function fakeSubscribe() {
    const handlers = new Map();
    let nextId = 1;
    const subscribe = (id, onData, onExit) => {
        const token = nextId++;
        handlers.set(token, { id, onData, onExit });
        return () => handlers.delete(token);
    };
    return {
        subscribe,
        handlers,
        emit(chunk) {
            for (const handler of handlers.values()) handler.onData(chunk);
        },
        exit(code = 0) {
            for (const handler of [...handlers.values()]) handler.onExit(code);
        },
    };
}

// --- text helpers ----------------------------------------------------------

test("quietTailText keeps the last three non-empty ANSI-stripped lines", () => {
    const output = "\x1b[32mline one\x1b[0m\r\n\nline two\r\nline three\r\nline four\r\n";
    assert.equal(quietTailText(output), "line two · line three · line four");
});

test("quietTailText caps at 300 chars", () => {
    const long = "z".repeat(1000);
    assert.ok(quietTailText(long).length <= MAX_QUIET_TEXT_CHARS);
});

test("buildIdleNotification uses the Spanish-neutral sentence and the project name", () => {
    const notification = buildIdleNotification({ projectName: "Órdenes Web", tail: "listo" });
    assert.equal(notification.app, "idupi");
    assert.equal(notification.text, "«Órdenes Web» terminó o te necesita\nlisto");
    assert.equal(notification.notificationKey, "idupi-handoff:Órdenes Web");
});

test("buildIdleNotification works without a tail", () => {
    const notification = buildIdleNotification({ projectName: "X", tail: "" });
    assert.equal(notification.text, "«X» terminó o te necesita");
});

// --- quiet periods ---------------------------------------------------------

test("one notification per quiet period", () => {
    const clock = fakeClock();
    const stream = fakeSubscribe();
    const notifications = [];

    const notifier = createIdleNotifier({
        ptyId: "pty-1",
        projectName: "Proyecto",
        subscribe: stream.subscribe,
        isAlive: () => true,
        notify: (n) => notifications.push(n),
        idleMs: IDLE_MS,
        now: clock.now,
        setTimer: clock.setTimer,
        clearTimer: clock.clearTimer,
        log: silentLog,
    });

    // Silence before any output must NOT notify.
    clock.advance(IDLE_MS + 1);
    assert.equal(notifications.length, 0);

    stream.emit("trabajando\r\n");
    clock.advance(IDLE_MS - 1);
    assert.equal(notifications.length, 0, "not yet idle");

    clock.advance(2);
    assert.equal(notifications.length, 1, "notified after 90 s of quiet");
    assert.match(notifications[0].text, /trabajando/);

    // Still quiet: the same period must not notify again.
    clock.advance(IDLE_MS * 3);
    assert.equal(notifications.length, 1, "one per quiet period");

    // New output starts a new period.
    stream.emit("mas trabajo\r\n");
    clock.advance(IDLE_MS + 1);
    assert.equal(notifications.length, 2, "a new period notifies once more");
    assert.equal(notifier.quietPeriods(), 2);

    notifier.stop();
});

test("exit notifies once with the tail and stops the timer", () => {
    const clock = fakeClock();
    const stream = fakeSubscribe();
    const notifications = [];

    const notifier = createIdleNotifier({
        ptyId: "pty-2",
        projectName: "Proyecto",
        subscribe: stream.subscribe,
        isAlive: () => false,
        notify: (n) => notifications.push(n),
        idleMs: IDLE_MS,
        now: clock.now,
        setTimer: clock.setTimer,
        clearTimer: clock.clearTimer,
        log: silentLog,
    });

    stream.emit("ya terminé\r\n");
    stream.exit(0);
    assert.equal(notifications.length, 1);
    assert.match(notifications[0].text, /ya terminé/);
    assert.equal(clock.pending(), 0, "exit cleared the idle timer");

    // An exit after an exit is a no-op.
    stream.exit(1);
    assert.equal(notifications.length, 1);
    notifier.stop();
});

test("exit without output sends no notification", () => {
    const clock = fakeClock();
    const stream = fakeSubscribe();
    const notifications = [];

    createIdleNotifier({
        ptyId: "pty-3",
        projectName: "Proyecto",
        subscribe: stream.subscribe,
        notify: (n) => notifications.push(n),
        idleMs: IDLE_MS,
        now: clock.now,
        setTimer: clock.setTimer,
        clearTimer: clock.clearTimer,
        log: silentLog,
    });

    stream.exit(0);
    assert.equal(notifications.length, 0);
});

test("a dead terminal never notifies from the idle timer", () => {
    const clock = fakeClock();
    const stream = fakeSubscribe();
    const notifications = [];

    createIdleNotifier({
        ptyId: "pty-4",
        projectName: "Proyecto",
        subscribe: stream.subscribe,
        isAlive: () => false,
        notify: (n) => notifications.push(n),
        idleMs: IDLE_MS,
        now: clock.now,
        setTimer: clock.setTimer,
        clearTimer: clock.clearTimer,
        log: silentLog,
    });

    stream.emit("trabajando\r\n");
    clock.advance(IDLE_MS + 1);
    assert.equal(notifications.length, 0, "exit callback owns the dead case");
});

test("notify failures never break the watcher", () => {
    const clock = fakeClock();
    const stream = fakeSubscribe();

    const notifier = createIdleNotifier({
        ptyId: "pty-5",
        projectName: "Proyecto",
        subscribe: stream.subscribe,
        isAlive: () => true,
        notify: () => {
            throw new Error("boom");
        },
        idleMs: IDLE_MS,
        now: clock.now,
        setTimer: clock.setTimer,
        clearTimer: clock.clearTimer,
        log: silentLog,
    });

    stream.emit("trabajando\r\n");
    assert.doesNotThrow(() => clock.advance(IDLE_MS + 1));
    notifier.stop();
});

test("registry stops tracked notifiers on shutdown", () => {
    const clock = fakeClock();
    const stream = fakeSubscribe();
    const registry = createIdleNotifierRegistry({ log: silentLog });

    const notifier = registry.track(createIdleNotifier({
        ptyId: "pty-6",
        projectName: "Proyecto",
        subscribe: stream.subscribe,
        isAlive: () => true,
        notify: () => {},
        idleMs: IDLE_MS,
        now: clock.now,
        setTimer: clock.setTimer,
        clearTimer: clock.clearTimer,
        log: silentLog,
    }), "pty-6");

    assert.equal(registry.size(), 1);
    assert.equal(registry.stop("pty-6"), true);
    assert.equal(registry.size(), 0);
    registry.stopAll();
    assert.equal(registry.stop("pty-6"), false);
    notifier.stop();
});
