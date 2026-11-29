// Tests for alert-instruction routing (alert-actions, T1).
//
// The routing rule is pure: no project selected -> phone; a project selected
// -> investigation only when the instruction carries no phone verb.

import test from "node:test";
import assert from "node:assert/strict";

import {
    ALERT_CONTEXT_RELATED_LIMIT,
    buildAlertContext,
    conversationKeyFor,
    decideAlertRoute,
    hasPhoneVerb,
} from "../lib/alert-routing.mjs";

const PROJECT = { id: "idupi", name: "IDUPI", path: "/repo/idupi" };

test("phone verbs match accents, word boundaries and common forms", () => {
    for (const instruction of [
        "envíale el mensaje que sí se puede bajar el precio",
        "enviale que llegó tarde",
        "responde que ya voy",
        "respóndele a Gustavo",
        "contéstale que no puedo",
        "escríbele mañana",
        "mándale el archivo",
        "abre WhatsApp",
        "llama a Ana",
        "agenda una reunión el martes",
        "recuérdame comprar pan",
        "saca una foto y mándala",
        "toma una foto",
        "abre la cámara",
        "optimiza los recursos",
        "desinstala lo que no uso",
    ]) {
        assert.equal(hasPhoneVerb(instruction), true, instruction);
    }

    for (const instruction of [
        "revisa si este error afecta el proyecto",
        "¿esto me afecta?",
        "investiga qué pasó con el deploy",
        "resume el correo",
        "reenviar el informe",
        "",
    ]) {
        assert.equal(hasPhoneVerb(instruction), false, instruction);
    }
});

test("the route is phone by default and investigation only with a project", () => {
    // No project always means the phone, even for an investigative verb.
    assert.equal(decideAlertRoute("revisa si esto afecta el proyecto", null), "phone");
    assert.equal(decideAlertRoute("revisa si esto afecta el proyecto", {}), "phone");
    assert.equal(decideAlertRoute("revisa si esto afecta", { path: "   " }), "phone");

    // A project + an investigative instruction keeps the PC agent.
    assert.equal(decideAlertRoute("revisa si esto afecta el proyecto", PROJECT), "investigation");
    assert.equal(decideAlertRoute("¿esto me afecta?", PROJECT), "investigation");

    // A phone verb wins even when a project is selected.
    assert.equal(
        decideAlertRoute("envíale el mensaje que sí se puede bajar el precio", PROJECT),
        "phone",
    );
    assert.equal(decideAlertRoute("abre la cámara y toma una foto", PROJECT), "phone");
});

test("the conversation key is the Android app|conversation shape", () => {
    assert.equal(conversationKeyFor({ app: "whatsapp", conversation: "Gustavo" }), "whatsapp|Gustavo");
    assert.equal(conversationKeyFor({ app: "com.whatsapp", conversation: "" }), "com.whatsapp|");
    assert.equal(conversationKeyFor({}), "");
});

test("the alert context carries the fields the prompt and reply need", () => {
    const item = {
        id: "inb-1a2b3c4d5e6f",
        app: "whatsapp",
        appLabel: "WhatsApp",
        sender: "Gustavo",
        conversation: "Gustavo",
        notificationKey: "0|com.whatsapp|1|null|10123",
        text: "¿Se puede bajar el precio?",
        summary: "Gustavo pregunta por el precio.",
        suggestedReply: "Sí, se puede.",
    };
    const related = Array.from({ length: 8 }, (_, index) => ({
        sender: "Gustavo",
        text: `mensaje ${index}`,
        postedAt: "2026-11-27T15:00:00.000Z",
    }));

    const context = buildAlertContext(item, related);

    assert.equal(context.alertId, "inb-1a2b3c4d5e6f");
    assert.equal(context.app, "whatsapp");
    assert.equal(context.appLabel, "WhatsApp");
    assert.equal(context.sender, "Gustavo");
    assert.equal(context.conversation, "Gustavo");
    assert.equal(context.conversationKey, "whatsapp|Gustavo");
    assert.equal(context.notificationKey, "0|com.whatsapp|1|null|10123");
    assert.equal(context.text, "¿Se puede bajar el precio?");
    assert.equal(context.summary, "Gustavo pregunta por el precio.");
    assert.equal(context.suggestedReply, "Sí, se puede.");
    assert.equal(context.related.length, ALERT_CONTEXT_RELATED_LIMIT);
    assert.equal(context.related[0].text, "mensaje 0");

    assert.equal(buildAlertContext(null, related), null);
});

test("the alert context carries the owner's style samples", () => {
    const item = {
        id: "inb-1a2b3c4d5e6f",
        app: "whatsapp",
        conversation: "Gustavo",
        text: "¿se puede bajar?",
    };
    const styleSamples = [
        { text: "Pucha amochito nada que hacerle :(" },
        "ya voy mi amor ❤️",
        { text: "   " },
        ...Array.from({ length: 15 }, (_, index) => ({ text: `línea ${index}` })),
    ];

    const context = buildAlertContext(item, [], styleSamples);

    assert.equal(context.styleSamples.length, 12);
    assert.equal(context.styleSamples[0], "Pucha amochito nada que hacerle :(");
    assert.equal(context.styleSamples[1], "ya voy mi amor ❤️");
    assert.equal(context.styleSamples.includes("   "), false);
});
