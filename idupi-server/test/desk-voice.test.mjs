// Tests for the desk speech policy (WP-07), mirroring the phone's
// BubbleVoicePlaybackPolicyTest.kt.

import test from "node:test";
import assert from "node:assert/strict";

import {
    MAX_SPOKEN_CHARS,
    SPEECH_PRIORITY,
    planTurnSpeech,
    sanitizeForSpeech,
    shouldPreempt,
    speechChunkEnd,
    toggleMessagePlayback,
} from "../web/desk/voice.mjs";

test("streaming speech chunks complete sentences and long clauses", () => {
    assert.equal(speechChunkEnd("Listo, abrí Brave. Ahora", 0), 18);
    assert.equal(speechChunkEnd("Listo, abrí Brave. Ahora", 18), -1);
    assert.equal(speechChunkEnd("¿Qué hago?\nSigo", 0), 10);
    assert.equal(speechChunkEnd("3.14 es pi", 0), -1);
    const long = "palabra ".repeat(40);
    const cut = speechChunkEnd(long, 0);
    assert.ok(cut > 120 && cut < long.length);
    assert.equal(long[cut - 1], " ");
    assert.equal(speechChunkEnd("", 0), -1);
});

test("a dictated finished turn speaks its answer", () => {
    const plan = planTurnSpeech({
        previousStatus: "running",
        status: "done",
        origin: "dictated",
        answer: "Listo, abrí Brave.",
    });
    assert.deepEqual(plan, { speechText: "Listo, abrí Brave." });
});

test("a dictated failure speaks the short error", () => {
    const plan = planTurnSpeech({
        previousStatus: "running",
        status: "failed",
        origin: "dictated",
        answer: "El agente no está disponible.",
    });
    assert.deepEqual(plan, { speechText: "El agente no está disponible." });
});

test("typed turns, repeated finishes and active approvals never auto-speak", () => {
    const base = { previousStatus: "running", status: "done", answer: "Todo listo." };
    assert.equal(planTurnSpeech({ ...base, origin: null }), null);
    assert.equal(planTurnSpeech({ ...base, origin: "phone" }), null);
    assert.equal(planTurnSpeech({ ...base, origin: "dictated", previousStatus: "done" }), null);
    assert.equal(planTurnSpeech({ ...base, origin: "dictated", approvalActive: true }), null);
    assert.equal(planTurnSpeech({ ...base, origin: "dictated", status: "running" }), null);
    assert.equal(planTurnSpeech({ ...base, origin: "dictated", answer: "  " }), null);
});

test("sanitizer strips markdown and URLs and caps oversized answers", () => {
    const raw = "**Resumen:**\n- Brillo al `60%`\n- Revisa [Mapa](https://maps.google.com/abc)\nhttps://example.com/long";
    const cleaned = sanitizeForSpeech(raw);
    assert.equal(cleaned.includes("*"), false);
    assert.equal(cleaned.includes("`"), false);
    assert.equal(cleaned.includes("https://"), false);
    assert.ok(cleaned.includes("Resumen:"));
    assert.ok(cleaned.includes("Brillo al 60%"));
    assert.ok(cleaned.includes("Mapa"));
    assert.ok(cleaned.includes("enlace"));

    const huge = "Palabra ".repeat(400);
    const clipped = sanitizeForSpeech(huge);
    assert.ok(clipped.length <= MAX_SPOKEN_CHARS + 1);
});

test("the speaker button stops the active message and switches cleanly", () => {
    assert.deepEqual(
        toggleMessagePlayback({ speakingId: null, tappedId: "t2", messageText: "Hola **mundo**" }),
        { action: "speak", speechText: "Hola mundo." },
    );
    assert.deepEqual(
        toggleMessagePlayback({ speakingId: "t2", tappedId: "t2", messageText: "Hola mundo" }),
        { action: "stop" },
    );
    assert.deepEqual(
        toggleMessagePlayback({ speakingId: "t2", tappedId: "t4", messageText: "Otra respuesta" }),
        { action: "speak", speechText: "Otra respuesta." },
    );
    assert.deepEqual(
        toggleMessagePlayback({ speakingId: null, tappedId: "t5", messageText: "```" }),
        { action: "ignore" },
    );
});

test("an approval voice preempts an answer, never the reverse", () => {
    assert.equal(shouldPreempt(null, SPEECH_PRIORITY.ANSWER), true);
    assert.equal(shouldPreempt(SPEECH_PRIORITY.ANSWER, SPEECH_PRIORITY.APPROVAL), true);
    assert.equal(shouldPreempt(SPEECH_PRIORITY.APPROVAL, SPEECH_PRIORITY.ANSWER), false);
    assert.equal(shouldPreempt(SPEECH_PRIORITY.ANSWER, SPEECH_PRIORITY.ANSWER), false);
});
