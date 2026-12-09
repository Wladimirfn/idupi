// Tests for the updates feed store and service (updates-inbox T1, S1/S2/S9).
//
// One temp directory per test. The feed file is written and re-read exactly as
// the server does, and the CLI is always a fake so no idu-pi process starts.

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    createUpdatesService,
    createUpdatesSettingsStore,
    createUpdatesStore,
} from "../lib/updates-store.mjs";

const silentLog = { log() {}, info() {}, warn() {}, error() {} };

async function makeTempDir(t) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-updates-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    return dir;
}

function item(overrides = {}) {
    return {
        id: "npm-pin:@upstash/context7-mcp",
        installed: "1.0.0",
        latest: "2.0.0",
        updateAvailable: true,
        update: ["npm", "install", "-g", "@upstash/context7-mcp"],
        status: "ok",
        notesUrl: "https://example.test/notes",
        ...overrides,
    };
}

/** Fake of createIduPiCli().runJson with queued results. */
function fakeCli() {
    const calls = [];
    const queue = [];
    return {
        calls,
        next(...results) {
            queue.push(...results);
        },
        runJson(args, options) {
            calls.push({ args, options });
            const result = queue.shift();
            if (result instanceof Error) return Promise.reject(result);
            return Promise.resolve(result);
        },
    };
}

test("a missing or corrupt feed file loads as an empty feed", async (t) => {
    const dataDir = await makeTempDir(t);
    const store = createUpdatesStore({ dataDir, log: silentLog });

    assert.deepEqual(store.load(), { items: [], tracked: 0, refreshedAt: null });

    await writeFile(join(dataDir, "updates.json"), "{ this is not json");
    assert.deepEqual(
        createUpdatesStore({ dataDir, log: silentLog }).load(),
        { items: [], tracked: 0, refreshedAt: null },
    );
});

test("save writes the feed atomically and load reads it back", async (t) => {
    const dataDir = await makeTempDir(t);
    const store = createUpdatesStore({ dataDir });
    const feed = {
        items: [item()],
        tracked: 46,
        refreshedAt: "2026-12-08T12:00:00.000Z",
    };

    store.save(feed);

    assert.deepEqual(createUpdatesStore({ dataDir }).load(), feed);
    const leftovers = (await readdir(dataDir)).filter((name) => name.endsWith(".tmp"));
    assert.deepEqual(leftovers, []);
    assert.deepEqual(
        JSON.parse(await readFile(join(dataDir, "updates.json"), "utf8")),
        feed,
    );
});

test("refresh is single-flight: two concurrent callers share one CLI run", async (t) => {
    const dataDir = await makeTempDir(t);
    const store = createUpdatesStore({ dataDir });
    const cli = fakeCli();
    let release;
    const gate = new Promise((resolve) => {
        release = resolve;
    });
    cli.runJson = (args) => {
        cli.calls.push({ args });
        return gate.then(() => ({ items: [item()], tracked: 46 }));
    };
    const service = createUpdatesService({
        cli,
        store,
        log: silentLog,
        now: () => new Date("2026-12-08T12:00:00Z"),
    });

    const first = service.refresh();
    const second = service.refresh();
    assert.equal(service.get().refreshing, true);

    release();
    const [a, b] = await Promise.all([first, second]);

    assert.equal(cli.calls.length, 1);
    assert.deepEqual(a, b);
    assert.equal(a.refreshing, false);
    assert.equal(a.refreshedAt, "2026-12-08T12:00:00.000Z");
    assert.equal(a.items.length, 1);
    assert.equal(a.tracked, 46);
    assert.equal(a.error, null);
    assert.deepEqual(
        JSON.parse(await readFile(join(dataDir, "updates.json"), "utf8")),
        { items: [item()], tracked: 46, refreshedAt: "2026-12-08T12:00:00.000Z" },
    );
});

test("a failed refresh keeps the last good feed and reports the error", async (t) => {
    const dataDir = await makeTempDir(t);
    const store = createUpdatesStore({ dataDir });
    const cli = fakeCli();
    cli.next({ items: [item()], tracked: 46 });
    const service = createUpdatesService({
        cli,
        store,
        log: silentLog,
        now: () => new Date("2026-12-08T12:00:00Z"),
    });

    const good = await service.refresh();
    assert.equal(good.error, null);

    cli.next(Object.assign(new Error("boom"), { code: "IDUPI_CLI_FAILED" }));
    const after = await service.refresh();

    assert.deepEqual(after.items, good.items);
    assert.equal(after.tracked, good.tracked);
    assert.equal(after.refreshedAt, good.refreshedAt);
    assert.deepEqual(after.error, { code: "IDUPI_CLI_FAILED", message: "boom" });
    assert.equal(after.refreshing, false);
});

test("onChange fires only when an (id, latest, status) triple changes", async (t) => {
    const dataDir = await makeTempDir(t);
    const store = createUpdatesStore({ dataDir });
    const cli = fakeCli();
    const changes = [];
    const service = createUpdatesService({
        cli,
        store,
        log: silentLog,
        onChange: (feed) => changes.push(feed),
    });

    cli.next({ items: [item()], tracked: 46 });
    await service.refresh();
    assert.equal(changes.length, 1, "empty feed -> one item is a change");

    cli.next({ items: [item({ usedBy: ["desk"], source: "npm" })], tracked: 46 });
    await service.refresh();
    assert.equal(changes.length, 1, "unrelated item fields do not fire");

    cli.next({ items: [item({ usedBy: ["desk"], source: "npm" })], tracked: 99 });
    await service.refresh();
    assert.equal(changes.length, 1, "a tracked-only change does not fire");

    cli.next({ items: [item({ latest: "3.0.0" })], tracked: 99 });
    await service.refresh();
    assert.equal(changes.length, 2, "a version change fires");
    assert.equal(changes[1].items[0].latest, "3.0.0");
});

// --- Settings (updates-inbox T3, S5/S9) ---

test("settings default to autoUpdate false when the file is missing", async (t) => {
    const dataDir = await makeTempDir(t);
    const settings = createUpdatesSettingsStore({ dataDir, log: silentLog });

    assert.deepEqual(settings.load(), { autoUpdate: false });
});

test("a corrupt or ill-typed settings file falls back to the default", async (t) => {
    const dataDir = await makeTempDir(t);
    await writeFile(join(dataDir, "updates-settings.json"), "{ not json");
    assert.deepEqual(
        createUpdatesSettingsStore({ dataDir, log: silentLog }).load(),
        { autoUpdate: false },
    );

    await writeFile(join(dataDir, "updates-settings.json"), '{"autoUpdate":"yes"}');
    assert.deepEqual(
        createUpdatesSettingsStore({ dataDir, log: silentLog }).load(),
        { autoUpdate: false },
    );
});

test("save writes the settings atomically and load reads them back", async (t) => {
    const dataDir = await makeTempDir(t);
    const settings = createUpdatesSettingsStore({ dataDir });

    const saved = settings.save({ autoUpdate: true });

    assert.deepEqual(saved, { autoUpdate: true });
    assert.deepEqual(
        createUpdatesSettingsStore({ dataDir }).load(),
        { autoUpdate: true },
    );
    assert.deepEqual(
        JSON.parse(await readFile(join(dataDir, "updates-settings.json"), "utf8")),
        { autoUpdate: true },
    );
    const leftovers = (await readdir(dataDir)).filter((name) => name.endsWith(".tmp"));
    assert.deepEqual(leftovers, []);
});
