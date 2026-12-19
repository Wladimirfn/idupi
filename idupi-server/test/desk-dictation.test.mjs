// Tests for the desk dictation state machine (WP-07B).

import test from "node:test";
import assert from "node:assert/strict";

import {
    DICTATION,
    beginDictation,
    dictationBusy,
    dictationFail,
    dictationFinal,
    dictationHoldClear,
    dictationHoldFinal,
    dictationPartial,
    dictationPermission,
    dictationSend,
    dictationStop,
    initialDictation,
} from "../web/desk/dictation.mjs";

function listening() {
    return dictationPermission(beginDictation(initialDictation()), true);
}

test("the happy path is Idle -> Requesting -> Listening -> Idle", () => {
    assert.equal(initialDictation().state, DICTATION.IDLE);
    const requesting = beginDictation(initialDictation());
    assert.equal(requesting.state, DICTATION.REQUESTING_PERMISSION);
    assert.equal(dictationBusy(requesting), true);

    const live = dictationPermission(requesting, true);
    assert.equal(live.state, DICTATION.LISTENING);
    assert.equal(dictationBusy(live), true);

    const done = dictationFinal(live, "abre Brave");
    assert.equal(done.state, DICTATION.IDLE);
    assert.equal(done.partial, "abre Brave");
    assert.equal(dictationBusy(done), false);
});

test("a denied permission lands in Error with a readable reason", () => {
    const denied = dictationPermission(beginDictation(initialDictation()), false);
    assert.equal(denied.state, DICTATION.ERROR);
    assert.match(denied.error, /micrófono/);
    assert.equal(dictationBusy(denied), false);
});

test("partials only update the composer text", () => {
    const live = listening();
    const partial = dictationPartial(live, "  abre  ");
    assert.equal(partial.partial, "abre");
    assert.equal(partial.state, DICTATION.LISTENING);
    // No returned value carries a send action.
    for (const value of Object.values(partial)) {
        assert.notEqual(value, "send");
    }
    // An empty partial never erases what was heard.
    assert.equal(dictationPartial(partial, "  ").partial, "abre");
    // Partials are ignored outside Listening.
    assert.equal(dictationPartial(initialDictation(), "x").partial, "");
});

test("Detener stops at once and keeps what was heard", () => {
    const live = dictationPartial(listening(), "abre");
    const stopped = dictationStop(live);
    assert.equal(stopped.state, DICTATION.IDLE);
    assert.equal(stopped.partial, "abre");
    assert.equal(dictationBusy(stopped), false);
    // Stopping an idle machine changes nothing.
    assert.deepEqual(dictationStop(stopped), stopped);
});

test("a failure keeps the partial and reports the reason", () => {
    const failed = dictationFail(dictationPartial(listening(), "hola"), "network");
    assert.equal(failed.state, DICTATION.ERROR);
    assert.equal(failed.partial, "hola");
    assert.equal(failed.error, "network");
});

test("the send description marks dictated only when there is text", () => {
    assert.deepEqual(dictationSend(initialDictation()), { text: "", dictated: false });
    assert.deepEqual(
        dictationSend(dictationFinal(listening(), "llama a Ana")),
        { text: "llama a Ana", dictated: true },
    );
});

test("continuous mode keeps listening across finals", () => {
    const live = listening();
    const held = dictationHoldFinal(live, "  abre Brave  ");
    assert.equal(held.state, DICTATION.LISTENING);
    assert.equal(held.partial, "abre Brave");
    assert.equal(dictationBusy(held), true);
    const cleared = dictationHoldClear(held);
    assert.equal(cleared.state, DICTATION.LISTENING);
    assert.equal(cleared.partial, "");
    // Empty finals never erase what is shown; non-listening is left alone.
    assert.equal(dictationHoldFinal(held, "   ").partial, "abre Brave");
    const idle = initialDictation();
    assert.equal(dictationHoldFinal(idle, "hola"), idle);
});

test("a second begin while starting or listening is ignored", () => {
    const requesting = beginDictation(initialDictation());
    assert.deepEqual(beginDictation(requesting), requesting);
    const live = dictationPermission(requesting, true);
    assert.deepEqual(beginDictation(live), live);
});
