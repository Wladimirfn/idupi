// Tests for the owner style store (notify-flow T10).
//
// Run (from repo root):
//   node --test idupi-server/test/inbox-style-store.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    MAX_STYLE_SAMPLES_GLOBAL,
    MAX_STYLE_SAMPLES_PER_CONVERSATION,
    STYLE_DEDUPE_MS,
    STYLE_PROMPT_GLOBAL,
    createInboxStyleStore,
} from "../lib/inbox-style-store.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

async function makeDir(t) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-style-store-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

function clock(start = "2026-11-24T12:00:00.000Z") {
    let current = new Date(start);
    return {
        now: () => current,
        advance(ms) {
            current = new Date(current.getTime() + ms);
        },
    };
}

function sample(overrides = {}) {
    return {
        app: "whatsapp",
        conversation: "Gustavo",
        text: "Pucha amochito nada que hacerle :(",
        sentAt: "2026-11-24T11:59:00.000Z",
        source: "notification",
        ...overrides,
    };
}

test("adds a sample and a new store reloads it", async (t) => {
    const dir = await makeDir(t);
    const store = createInboxStyleStore({ dataDir: dir, log: silentLog, now: clock().now });

    const { sample: stored, created } = store.add(sample());

    assert.equal(created, true);
    assert.match(stored.id, /^sty-[0-9a-f]{12}$/);
    assert.equal(stored.text, "Pucha amochito nada que hacerle :(");
    assert.equal(stored.receivedAt, "2026-11-24T12:00:00.000Z");

    const reloaded = createInboxStyleStore({ dataDir: dir, log: silentLog });
    assert.deepEqual(reloaded.recentFor("whatsapp", "Gustavo"), [stored]);
});

test("identical text within ten minutes is one sample; after that it adds", async (t) => {
    const dir = await makeDir(t);
    const time = clock();
    const store = createInboxStyleStore({ dataDir: dir, log: silentLog, now: time.now });

    const first = store.add(sample());
    time.advance(STYLE_DEDUPE_MS - 1);
    const duplicate = store.add(sample());
    assert.equal(first.created, true);
    assert.equal(duplicate.created, false);
    assert.equal(duplicate.sample.id, first.sample.id);
    assert.equal(store.counts("whatsapp", "Gustavo").global, 1);

    time.advance(2);
    const later = store.add(sample());
    assert.equal(later.created, true);
    assert.equal(store.counts("whatsapp", "Gustavo").global, 2);

    // A different conversation or different text never dedupes.
    assert.equal(store.add(sample({ conversation: "Ana" })).created, true);
    assert.equal(store.add(sample({ text: "otra línea" })).created, true);

    // The same text still dedupes when another line arrived in between.
    time.advance(1000);
    const repeated = store.add(sample({ text: "línea repetida" }));
    time.advance(1000);
    assert.equal(store.add(sample({ text: "línea distinta" })).created, true);
    time.advance(1000);
    const repeatedAgain = store.add(sample({ text: "línea repetida" }));
    assert.equal(repeated.created, true);
    assert.equal(repeatedAgain.created, false);
    assert.equal(repeatedAgain.sample.id, repeated.sample.id);
});

test("keeps at most 40 samples per conversation and 150 globally", async (t) => {
    const dir = await makeDir(t);
    const time = clock();
    const store = createInboxStyleStore({ dataDir: dir, log: silentLog, now: time.now });

    for (let index = 0; index < MAX_STYLE_SAMPLES_PER_CONVERSATION + 5; index += 1) {
        store.add(sample({ text: `mensaje ${index}` }));
        time.advance(1000);
    }
    const local = store.recentFor("whatsapp", "Gustavo", 100);
    assert.equal(local.length, MAX_STYLE_SAMPLES_PER_CONVERSATION);
    assert.equal(local[0].text, "mensaje 5");
    assert.equal(local[local.length - 1].text, "mensaje 44");

    for (let index = 0; index < 5; index += 1) {
        for (let message = 0; message < 30; message += 1) {
            store.add(sample({
                conversation: `Chat ${index}`,
                text: `chat ${index} mensaje ${message}`,
            }));
            time.advance(1000);
        }
    }
    assert.equal(store.counts("whatsapp", "Chat 0").global, MAX_STYLE_SAMPLES_GLOBAL);
    assert.equal(store.recentGlobal(1000).length, MAX_STYLE_SAMPLES_GLOBAL);
});

test("forPrompt uses the contact samples or the global fallback", async (t) => {
    const dir = await makeDir(t);
    const time = clock();
    const store = createInboxStyleStore({ dataDir: dir, log: silentLog, now: time.now });

    store.add(sample({ conversation: "Ana", text: "hola mi amor" }));
    store.add(sample({ conversation: "Ana", text: "te quiero" }));
    // Fewer than 3 for Gustavo -> global fallback (which includes Ana's lines).
    const fallback = store.forPrompt("whatsapp", "Gustavo");
    assert.equal(fallback.length, 2);
    assert.deepEqual(fallback.map((entry) => entry.text), ["hola mi amor", "te quiero"]);

    store.add(sample({ text: "línea uno" }));
    store.add(sample({ text: "línea dos" }));
    store.add(sample({ text: "línea tres" }));
    const local = store.forPrompt("whatsapp", "Gustavo");
    assert.equal(local.length, 3);
    assert.deepEqual(local.map((entry) => entry.text), ["línea uno", "línea dos", "línea tres"]);

    // A global fallback is capped at 8.
    const empty = createInboxStyleStore({ dataDir: await makeDir(t), log: silentLog });
    assert.equal(empty.forPrompt("whatsapp", "Nadie").length, 0);
    for (let index = 0; index < STYLE_PROMPT_GLOBAL + 3; index += 1) {
        store.add(sample({ conversation: "Otro", text: `global ${index}` }));
    }
    assert.equal(store.forPrompt("whatsapp", "Nadie").length, STYLE_PROMPT_GLOBAL);
});

test("validates input and sanitizes a corrupt file on load", async (t) => {
    const dir = await makeDir(t);
    const store = createInboxStyleStore({ dataDir: dir, log: silentLog, now: clock().now });

    assert.throws(() => store.add(sample({ app: "bad app" })), /invalid app/);
    assert.throws(() => store.add(sample({ text: "   " })), /text is required/);

    const long = store.add(sample({ text: "x".repeat(1500) }));
    assert.equal(long.sample.text.length, 1000);
    assert.equal(long.sample.source, "notification", "unknown sources default");

    await writeFile(join(dir, "inbox-style-samples.json"), JSON.stringify({
        version: 1,
        samples: [
            { app: "whatsapp", conversation: "A", text: "válida", source: "compose" },
            { app: "bad app", conversation: "A", text: "descartada", source: "reply" },
            { app: "whatsapp", conversation: "A", text: "   ", source: "reply" },
            "not an object",
        ],
    }), "utf8");

    const reloaded = createInboxStyleStore({ dataDir: dir, log: silentLog });
    const samples = reloaded.recentFor("whatsapp", "A", 10);
    assert.equal(samples.length, 1);
    assert.equal(samples[0].text, "válida");
    assert.equal(samples[0].source, "compose");
    assert.match(await readFile(join(dir, "inbox-style-samples.json"), "utf8"), /válida/);
});
