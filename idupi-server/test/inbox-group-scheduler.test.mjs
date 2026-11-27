// Tests for the group digest scheduler (notify-flow T1).
//
// The scheduler mirrors createHealthScheduler: one run at a time, an interval
// read from the inbox config, timers unref'd and a failure logged instead of
// thrown.

import test from "node:test";
import assert from "node:assert/strict";

import {
    DEFAULT_GROUP_DIGEST_MS,
    createInboxGroupDigestScheduler,
} from "../lib/inbox-group-scheduler.mjs";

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

test("start arms with the configured interval and re-arms after each run", async () => {
    let minutes = 30;
    const runs = [];
    const timers = fakeTimers();
    const scheduler = createInboxGroupDigestScheduler({
        runGroupDigests: () => {
            runs.push("run");
            return { ok: true, started: 0 };
        },
        getIntervalMs: () => minutes * 60 * 1000,
        setTimeoutFn: timers.setTimeoutFn,
        clearTimeoutFn: timers.clearTimeoutFn,
        log: silentLog,
    });

    assert.equal(scheduler.intervalMs(), 30 * 60 * 1000);
    scheduler.start();
    assert.equal(timers.timers.length, 1);
    assert.equal(timers.timers[0].ms, 30 * 60 * 1000);
    assert.equal(timers.timers[0].unrefCalled, true);

    minutes = 5;
    await timers.timers[0].fn();

    assert.deepEqual(runs, ["run"]);
    assert.equal(timers.timers.length, 2);
    assert.equal(timers.timers[1].ms, 5 * 60 * 1000, "the new setting applies after the run");

    scheduler.stop();
    assert.deepEqual(timers.cleared, [timers.timers[1]]);
    await timers.timers[1].fn();
    assert.equal(timers.timers.length, 2, "a stopped scheduler never re-arms");
});

test("start is idempotent and stop is safe", () => {
    const timers = fakeTimers();
    const scheduler = createInboxGroupDigestScheduler({
        runGroupDigests: () => ({ ok: true }),
        getIntervalMs: () => 60 * 1000,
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
});

test("runNow never overlaps and reports failures instead of throwing", async () => {
    let release;
    const pending = new Promise((resolve) => {
        release = resolve;
    });
    const scheduler = createInboxGroupDigestScheduler({
        runGroupDigests: async () => {
            await pending;
            return { ok: true, started: 1 };
        },
        log: silentLog,
    });

    const first = scheduler.runNow();
    assert.equal(scheduler.isRunning(), true);
    assert.deepEqual(await scheduler.runNow(), { ok: false, skipped: "overlap" });
    release();
    assert.deepEqual(await first, { ok: true, started: 1 });
    assert.equal(scheduler.isRunning(), false);

    const failing = createInboxGroupDigestScheduler({
        runGroupDigests: () => {
            throw new Error("boom");
        },
        log: silentLog,
    });
    assert.deepEqual(await failing.runNow(), { ok: false, skipped: "error" });
});

test("an unusable interval falls back to 30 minutes", () => {
    for (const getIntervalMs of [
        () => 0,
        () => -5,
        () => Number.NaN,
        () => "nope",
        () => {
            throw new Error("config unavailable");
        },
    ]) {
        const scheduler = createInboxGroupDigestScheduler({
            runGroupDigests: () => ({ ok: true }),
            getIntervalMs,
            log: silentLog,
        });
        assert.equal(scheduler.intervalMs(), DEFAULT_GROUP_DIGEST_MS);
    }
});
