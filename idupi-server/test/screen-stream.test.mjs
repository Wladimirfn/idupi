import test from "node:test";
import assert from "node:assert/strict";

import { createScreenStream, UNACKED_WINDOW } from "../lib/screen-stream.mjs";

function fakeHelper({ latencyMs = 5 } = {}) {
    const calls = [];
    let seq = 0;
    return {
        calls,
        async capture({ monitor, width, height, quality }) {
            calls.push({ monitor, width, height, quality });
            // Simulate helper latency so in-flight rules are observable.
            if (latencyMs > 0) await new Promise((r) => setTimeout(r, latencyMs));
            const id = ++seq;
            return {
                meta: { id, w: width, h: height },
                jpeg: Buffer.from([0xff, 0xd8, id]),
            };
        },
    };
}

// Deterministic pacing for tests: overrides whatever the preset dictates.
function pacedStream(helper, extra = {}) {
    return createScreenStream({
        helper,
        monitor: 0,
        width: 800,
        height: 450,
        paceIntervalMs: 15,
        ...extra,
    });
}

// A capture stream that keeps its pace timer alive on purpose. If an assertion
// throws before `stop()`, that timer would reschedule forever and the file
// would hang until the CI loop's `timeout 180` kills it -- reporting a fake
// "hung" failure on top of the real one. Registering the stop with the test
// makes cleanup unconditional; `stop()` is idempotent.
function streamFor(t, helper, extra = {}) {
    const stream = pacedStream(helper, extra);
    t.after(() => stream.stop());
    return stream;
}

const settle = (ms = 60) => new Promise((r) => setTimeout(r, ms));

// --- Phase D contract: captures ride a TIMER at the preset's fps; acks only
// feed the ladder and bound an unacked window. The old design waited for
// each ack before capturing -- one frame per network round trip -- which on
// a 157ms-ping link capped sessions at ~5fps regardless of everything else.

test("start() sends the first frame immediately", async (t) => {
    const stream = streamFor(t, fakeHelper());
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    assert.equal(frames.length, 1);
    await stream.stop();
});

test("captures flow on the pace timer without waiting for any ack", async (t) => {
    const stream = streamFor(t, fakeHelper());
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    // The runner is a shared Windows VM: never map wall clock to ticks. Wait
    // (bounded) until the pace timer delivers three frames instead of assuming
    // 80 ms buys five ticks; a broken timer still fails, just after the bound.
    const deadline = Date.now() + 1500;
    while (frames.length < 3 && Date.now() < deadline) await settle(15);
    assert.ok(frames.length >= 3, `timer must push frames, got ${frames.length}`);
    await stream.stop();
});

test("an unacked window bounds how far the server runs ahead", async (t) => {
    const stream = streamFor(t, fakeHelper({ latencyMs: 2 }));
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    // No acks AT ALL: once WINDOW frames are outstanding, captures skip --
    // always fresh content, never a stale queue.
    await settle(300);
    const plateau = frames.length;
    await settle(150);
    assert.equal(frames.length, plateau, "window full must stop new captures");
    assert.ok(
        plateau <= UNACKED_WINDOW + 1,
        `plateau should sit near the window size (${UNACKED_WINDOW}), got ${plateau}`,
    );
    await stream.stop();
});

test("acking reopens the window and the flow continues", async (t) => {
    const stream = streamFor(t, fakeHelper({ latencyMs: 2 }));
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    await settle(250); // window fills, flow stalls
    const stalled = frames.length;
    for (const f of frames.slice()) await stream.onAck({ frameId: f.meta.id, renderMs: 5 });
    await settle(120);
    assert.ok(frames.length > stalled, "acks must reopen the flow");
    await stream.stop();
});

test("auto starts at ALTA: full-size capture at the alta jpeg quality", async (t) => {
    const helper = fakeHelper();
    const stream = streamFor(t, helper, { quality: "auto" });
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    assert.equal(frames.length, 1);
    assert.equal(helper.calls[0].width, 800); // alta scale is 1.0
    assert.equal(helper.calls[0].quality, 75);
    await stream.stop();
});

test("a congested ack steps down fast and announces it as a control", async (t) => {
    const stream = streamFor(t, fakeHelper(), { quality: "auto" });
    const frames = [];
    const controls = [];
    stream.onFrame((f) => frames.push(f));
    stream.onControl((c) => controls.push(c));
    await stream.start();
    while (frames.length === 0) await settle(10);

    // Two consecutive bad acks fall one step (ALTA -> MEDIA): a single
    // jitter spike on a cellular link must not tank the session.
    await settle(60);
    await stream.onAck({ frameId: frames[0].meta.id, renderMs: 400 });
    await stream.onAck({ frameId: frames.at(-1).meta.id, renderMs: 400 });
    const changed = controls.filter((c) => c.type === "quality_changed").at(-1);
    assert.ok(changed, "a quality_changed control must be announced");
    assert.equal(changed.name, "media");

    // ...and subsequent captures ride the new preset's geometry.
    await settle(60);
    const recent = frames.at(-1);
    assert.equal(recent.meta.w, Math.round(800 * 0.7)); // 560
    await stream.stop();
});

test("manual numeric quality keeps fixed geometry and never announces", async (t) => {
    const helper = fakeHelper();
    const stream = streamFor(t, helper, { quality: 75 });
    const frames = [];
    const controls = [];
    stream.onFrame((f) => frames.push(f));
    stream.onControl((c) => controls.push(c));
    await stream.start();
    await settle(60);
    for (const f of frames.slice()) await stream.onAck({ frameId: f.meta.id, renderMs: 900 });
    await settle(40);

    assert.equal(helper.calls[0].width, 800); // unscaled
    assert.equal(helper.calls[0].quality, 75);
    // Manual mode never moves and never announces: the human owns it.
    assert.equal(controls.length, 0);
    await stream.stop();
});

// --- Live quality changes: presets pinned by name, or auto restored,
// without tearing the session down (owner request).

test("creation accepts a named preset as the starting quality", async (t) => {
    const helper = fakeHelper();
    const stream = streamFor(t, helper, { quality: "baja" });
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    assert.equal(frames.length, 1);
    assert.equal(helper.calls[0].width, Math.round(800 * 0.4)); // 320
    assert.equal(helper.calls[0].quality, 40);
    await stream.stop();
});

test("setQuality pins a named preset for subsequent captures", async (t) => {
    const helper = fakeHelper();
    const stream = streamFor(t, helper, { quality: 55 });
    const frames = [];
    const controls = [];
    stream.onFrame((f) => frames.push(f));
    stream.onControl((c) => controls.push(c));
    await stream.start();
    await settle(40);

    stream.setQuality("ultra");
    await settle(80);

    const changed = controls.find((c) => c.type === "quality_changed");
    assert.ok(changed, "pinning a preset must announce quality_changed");
    assert.equal(changed.name, "ultra");
    assert.equal(helper.calls.at(-1).quality, 80);
    assert.equal(helper.calls.at(-1).width, 800); // ultra scale is 1.0
    await stream.stop();
});

test("setQuality('auto') hands the ladder back the wheel", async (t) => {
    const stream = streamFor(t, fakeHelper(), { quality: 75 });
    const controls = [];
    stream.onControl((c) => controls.push(c));
    await stream.start();
    await settle(30);

    stream.setQuality("auto");
    await settle(40);

    const changed = controls.find((c) => c.type === "quality_changed");
    assert.ok(changed, "switching to auto must announce the ladder's preset");
    assert.equal(changed.name, "alta"); // a fresh ladder starts at ALTA
    await stream.stop();
});

test("setQuality rejects unknown values", async (t) => {
    const stream = streamFor(t, fakeHelper());
    await stream.start();
    assert.throws(() => stream.setQuality("nope"));
    await stream.stop();
});

test("stop() ends the flow", async (t) => {
    const stream = streamFor(t, fakeHelper());
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    await settle(50);
    await stream.stop();
    const at = frames.length;
    await settle(80);
    assert.equal(frames.length, at, "nothing flows after stop()");
});

// --- Instrumentation (optimization phase B) ---

test("stats() exposes frame count and average helper latency", async (t) => {
    const stream = streamFor(t, fakeHelper()); // ~5ms simulated helper latency
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    await settle(80);

    const stats = stream.stats();
    assert.equal(stats.frames, frames.length);
    assert.ok(stats.avgHelperMs >= 4, `avgHelperMs should reflect the ~5ms fake delay, got ${stats.avgHelperMs}`);
    await stream.stop();
});

test("each frame's meta carries the measured helper latency", async (t) => {
    const stream = streamFor(t, fakeHelper());
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();

    const f = frames[0];
    assert.equal(typeof f.meta.helperMs, "number");
    assert.ok(f.meta.helperMs >= 0);
    await stream.stop();
});

// --- Pacing: the period is max(helper time, preset interval), nothing added.
// A fixed 15ms floor AFTER every capture turned a 65ms helper into an 80ms
// period (~12fps) at any preset.

test("the next capture starts right after a slow one, with no extra floor", async (t) => {
    const starts = [];
    const ends = [];
    let seq = 0;
    const helper = {
        async capture({ width, height }) {
            starts.push(Date.now());
            await new Promise((r) => setTimeout(r, 30));
            ends.push(Date.now());
            const id = ++seq;
            return { meta: { id, w: width, h: height }, jpeg: Buffer.from([0xff, 0xd8, id]) };
        },
    };
    // Interval (10ms) is shorter than the helper (30ms): helper-bound.
    const stream = streamFor(t, helper, { paceIntervalMs: 10 });
    const frames = [];
    stream.onFrame((f) => {
        frames.push(f);
        stream.onAck({ frameId: f.meta.id, renderMs: 5 }); // keep the window open
    });
    await stream.start();
    const deadline = Date.now() + 3000;
    while (frames.length < 10 && Date.now() < deadline) await settle(15);
    await stream.stop();
    assert.ok(frames.length >= 10, `needs 10 frames, got ${frames.length}`);

    const gaps = [];
    for (let i = 1; i < 10; i++) gaps.push(starts[i] - ends[i - 1]);
    gaps.sort((a, b) => a - b);
    const median = gaps[Math.floor(gaps.length / 2)];
    assert.ok(median < 10, `median gap between captures should be ~0ms, got ${median}ms (${gaps})`);
});

test("a skipped or failed capture still waits, never spins the CPU", async (t) => {
    let calls = 0;
    const helper = {
        async capture() {
            calls += 1;
            throw new Error("capture boom");
        },
    };
    const originalError = console.error;
    console.error = () => {};
    t.after(() => { console.error = originalError; });
    const stream = streamFor(t, helper, { paceIntervalMs: 1 });
    await stream.start();
    await settle(200);
    await stream.stop();
    // 200ms with a 15ms retry floor is ~13 attempts; a hot loop would be thousands.
    assert.ok(calls < 40, `failed captures must back off, got ${calls} calls`);
});

// --- Ladder wiring: the ack's AGE (round trip + render) reaches the ladder.

test("an ack that comes back very late counts as congestion", async (t) => {
    let clock = 1_000_000;
    const stream = streamFor(t, fakeHelper(), { quality: "auto", now: () => clock });
    const frames = [];
    const controls = [];
    stream.onFrame((f) => frames.push(f));
    stream.onControl((c) => controls.push(c));
    await stream.start();
    while (frames.length === 0) await settle(10);

    clock += 900; // the ack takes 900ms to come home; the phone rendered in 5ms
    await stream.onAck({ frameId: frames[0].meta.id, renderMs: 5 });
    // One late ack is a strike; the second consecutive one steps down.
    while (frames.length < 2) await settle(10);
    clock += 900;
    await stream.onAck({ frameId: frames.at(-1).meta.id, renderMs: 5 });
    const changed = controls.filter((c) => c.type === "quality_changed").at(-1);
    assert.equal(changed.name, "media", "a late ack must step the ladder down");
    await stream.stop();
});

// --- High-RTT links (cellular): the unacked window grows with the measured
// round trip instead of capping fps at WINDOW/RTT forever.

test("the unacked window grows with the measured ack round trip", async (t) => {
    let clock = 1_000_000;
    const stream = streamFor(t, fakeHelper({ latencyMs: 1 }), { now: () => clock });
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    assert.equal(stream.stats().window, UNACKED_WINDOW);
    while (frames.length === 0) await settle(10);

    clock += 600; // one ack comes home after a 600ms cellular-style RTT
    await stream.onAck({ frameId: frames[0].meta.id, renderMs: 5 });
    // paceIntervalMs is 15 (~66fps): 66 * 0.6s ≈ 40 frames of BDP, capped at 24.
    assert.ok(stream.stats().window > UNACKED_WINDOW, `window must grow, got ${stream.stats().window}`);
    assert.ok(stream.stats().avgAckMs >= 600 - 50, `avgAckMs=${stream.stats().avgAckMs}`);
    await stream.stop();
});

// --- Unchanged screens: empty tile frames are suppressed (keepalive 1/s),
// so a static desktop over cellular costs no wire bytes or ack slots.

test("unchanged tile frames are suppressed instead of emitted", async (t) => {
    let seq = 0;
    const helper = {
        calls: [],
        async capture({ width, height }) {
            this.calls.push({ width, height });
            seq += 1;
            if (seq === 1) {
                return { meta: { id: seq, w: width, h: height }, jpeg: Buffer.from([1, 2, 3]) };
            }
            return {
                meta: { id: seq, w: width, h: height, type: "tiles", tiles: [] },
                jpeg: Buffer.alloc(0),
            };
        },
    };
    const stream = streamFor(t, helper);
    const frames = [];
    stream.onFrame((f) => frames.push(f));
    await stream.start();
    await settle(250);
    assert.equal(frames.length, 1, "only the keyframe may be emitted");
    assert.ok(stream.stats().suppressed > 0, "suppressed counter must move");
    assert.ok(helper.calls.length > 3, "captures still run on the pace timer");
    await stream.stop();
});
