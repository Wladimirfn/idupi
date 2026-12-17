// Tests for the desk Live-conversation reducer (WP-07C): a half-duplex loop
// that auto-sends one finished phrase, speaks the answer, and only then
// reopens the microphone.

import test from "node:test";
import assert from "node:assert/strict";

import {
    LIVE,
    initialLive,
    liveApprovalPending,
    liveApprovalResolved,
    liveBargeIn,
    liveFinal,
    liveLabel,
    liveListening,
    liveSpeechEnded,
    liveTurnFinished,
    startLive,
    stopLive,
} from "../web/desk/live.mjs";

test("Live starts listening and stops idle", () => {
    const on = startLive(initialLive());
    assert.equal(on.active, true);
    assert.equal(on.phase, LIVE.LISTENING);
    assert.equal(liveListening(on), true);
    const off = stopLive(on);
    assert.equal(off.active, false);
    assert.equal(off.phase, LIVE.IDLE);
    assert.equal(liveListening(off), false);
    // Starting twice keeps the same state.
    assert.deepEqual(startLive(on), on);
});

test("a final phrase is sent once; partials and empty text never are", () => {
    const on = startLive(initialLive());
    const empty = liveFinal(on, "   ");
    assert.equal(empty.send, false);
    assert.deepEqual(empty.live, on);

    const first = liveFinal(on, "abre Brave");
    assert.equal(first.send, true);
    assert.equal(first.live.phase, LIVE.THINKING);

    // While the turn runs, more finals do not start a second turn.
    const second = liveFinal(first.live, "y busca algo");
    assert.equal(second.send, false);
    assert.deepEqual(second.live, first.live);

    // Nothing is sent when Live is off.
    assert.equal(liveFinal(initialLive(), "hola").send, false);
});

test("after the turn: speak, approve, or listen again", () => {
    const thinking = liveFinal(startLive(initialLive()), "hola").live;

    const speaking = liveTurnFinished(thinking, { willSpeak: true });
    assert.equal(speaking.phase, LIVE.SPEAKING);
    // The mic reopens only when the answer finished speaking.
    assert.deepEqual(liveSpeechEnded(speaking), { ...speaking, phase: LIVE.LISTENING });
    // A barge-in cuts the voice early and listens at once.
    assert.equal(liveBargeIn(speaking).phase, LIVE.LISTENING);

    const silent = liveTurnFinished(thinking, { willSpeak: false });
    assert.equal(silent.phase, LIVE.LISTENING);

    const waiting = liveTurnFinished(thinking, { approvalActive: true });
    assert.equal(waiting.phase, LIVE.WAITING_APPROVAL);
    // Never listening while an approval is pending.
    assert.equal(liveListening(waiting), false);
    assert.equal(liveSpeechEnded(waiting).phase, LIVE.WAITING_APPROVAL);
    assert.equal(liveApprovalResolved(waiting).phase, LIVE.LISTENING);
    // An approval outside a turn finish parks the loop too.
    assert.equal(liveApprovalPending(thinking).phase, LIVE.WAITING_APPROVAL);
});

test("stopping Live freezes every transition", () => {
    const off = stopLive(liveFinal(startLive(initialLive()), "hola").live);
    assert.deepEqual(liveTurnFinished(off, { willSpeak: true }), off);
    assert.deepEqual(liveSpeechEnded(off), off);
    assert.deepEqual(liveApprovalPending(off), off);
    assert.equal(liveFinal(off, "otra cosa").send, false);
});

test("the label names the phase", () => {
    assert.equal(liveLabel(initialLive()), "Live");
    assert.equal(liveLabel(startLive(initialLive())), "Escuchando");
    assert.equal(liveLabel({ active: true, phase: LIVE.SPEAKING }), "Hablando");
    assert.equal(liveLabel({ active: true, phase: LIVE.WAITING_APPROVAL }), "Aprobación pendiente");
});
