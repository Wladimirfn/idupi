// Tests for the updates feed scheduler (updates-inbox T1, S2/A2).
//
// Mirrors createInboxGroupDigestScheduler: one refresh shortly after start,
// then every 4 h; one run at a time, timers unref'd, a failure logged instead
// of thrown.

import test from "node:test";
import assert from "node:assert/strict";

import {
    DEFAULT_UPDATES_INTERVAL_MS,
    DEFAULT_UPDATES_START_DELAY_MS,
    createUpdatesScheduler,
} from "../lib/updates-scheduler.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

function fakeTimers() {
    const timers = [];
    const cleared = [];
    return {
        timers,
        cleared,
        setTimeoutFn(fn, ms) {
            const timer = {
                fn,
                ms,
                unrefCalled: false,
                unref() {
                    this.unrefCalled = true;
                },
            };
            timers.push(timer);
            return timer;
        },
        clearTimeoutFn(timer) {
            cleared.push(timer);
        },
    };
}

test("start runs once shortly after start, then every 4 hours", async () => {
    assert.equal(DEFAULT_UPDATES_INTERVAL_MS, 4 * 60 * 60 * 1000);
    assert.ok(DEFAULT_UPDATES_START_DELAY_MS > 0 && DEFAULT_UPDATES_START_DELAY_MS <= 60 * 1000);

    const runs = [];
    const timers = fakeTimers();
    const scheduler = createUpdatesScheduler({
        refresh: async () => {
            runs.push("run");
            return { items: [], tracked: 0, refreshedAt: null, refreshing: false, error: null };
        },
        setTimeoutFn: timers.setTimeoutFn,
        clearTimeoutFn: timers.clearTimeoutFn,
        log: silentLog,
    });

    scheduler.start();
    assert.equal(timers.timers.length, 1);
    assert.equal(timers.timers[0].ms, DEFAULT_UPDATES_START_DELAY_MS);
    assert.equal(timers.timers[0].unrefCalled, true);

    await timers.timers[0].fn();

    assert.deepEqual(runs, ["run"]);
    assert.equal(timers.timers.length, 2);
    assert.equal(timers.timers[1].ms, DEFAULT_UPDATES_INTERVAL_MS);
});

test("start is idempotent, stop clears the timer and prevents re-arming", async () => {
    const timers = fakeTimers();
    const scheduler = createUpdatesScheduler({
        refresh: () => ({ items: [], error: null }),
        setTimeoutFn: timers.setTimeoutFn,
        clearTimeoutFn: timers.clearTimeoutFn,
        log: silentLog,
    });

    scheduler.start();
    scheduler.start();
    assert.equal(timers.timers.length, 1);

    scheduler.stop();
    scheduler.stop();
    assert.equal(timers.cleared.length, 1);

    await timers.timers[0].fn();
    assert.equal(timers.timers.length, 1, "a stopped scheduler never re-arms");
});

test("runNow never overlaps and reports failures instead of throwing", async () => {
    let release;
    const pending = new Promise((resolve) => {
        release = resolve;
    });
    const scheduler = createUpdatesScheduler({
        refresh: async () => {
            await pending;
            return { items: [], error: null };
        },
        log: silentLog,
    });

    const first = scheduler.runNow();
    assert.equal(scheduler.isRunning(), true);
    assert.deepEqual(await scheduler.runNow(), { ok: false, skipped: "overlap" });
    release();
    const result = await first;
    assert.equal(result.ok, true);
    assert.equal(scheduler.isRunning(), false);

    const failing = createUpdatesScheduler({
        refresh: () => {
            throw new Error("boom");
        },
        log: silentLog,
    });
    assert.deepEqual(await failing.runNow(), { ok: false, skipped: "error" });
});

test("a refresh that returns a feed error is reported as not ok", async () => {
    const scheduler = createUpdatesScheduler({
        refresh: () => ({
            items: [],
            error: { code: "IDUPI_CLI_FAILED", message: "boom" },
        }),
        log: silentLog,
    });

    const result = await scheduler.runNow();

    assert.equal(result.ok, false);
    assert.equal(result.feed.error.code, "IDUPI_CLI_FAILED");
});
