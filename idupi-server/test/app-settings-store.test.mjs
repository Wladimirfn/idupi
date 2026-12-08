// Shared app settings store: defaults, validation, partial merge, revision and
// atomic persistence.
//
// Run (from repo root):
//   node --test idupi-server/test/app-settings-store.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    APP_SETTINGS_FILE,
    AppSettingsConflictError,
    AppSettingsError,
    createAppSettingsStore,
} from "../lib/app-settings-store.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

const OPTIONS = {
    agents: [
        { id: "claude", label: "Claude Code", turnSupported: true, turnSupportedBySurface: { phone: true, desk: true } },
        { id: "opencode", label: "OpenCode", turnSupported: false, turnSupportedBySurface: { phone: false, desk: false } },
    ],
    terminalAgents: [
        { id: "claude", label: "Claude Code", available: true },
        { id: "opencode", label: "OpenCode", available: true },
        { id: "codex", label: "Codex", available: false },
    ],
    providers: { claude: ["anthropic"] },
    models: {
        claude: [
            "claude-opus-5-5",
            "claude-sonnet-5-5",
            "claude-haiku-5-5",
            "claude-fable-5-2",
        ],
    },
    agentCatalogs: {},
    efforts: ["low", "medium", "high", "max"],
    modes: ["DARK", "LIGHT", "CUSTOM"],
    presets: ["INDIGO", "COBALT", "EMERALD", "AMBER", "CORAL"],
};

async function makeStore(t, extra = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-app-settings-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const store = createAppSettingsStore({
        dataDir: dir,
        options: OPTIONS,
        defaults: { agent: { model: "claude-sonnet-5-5" } },
        log: silentLog,
        ...extra,
    });
    return { dir, store };
}

test("a missing file starts on the contract defaults at revision 0", async (t) => {
    const { store } = await makeStore(t);
    const body = store.snapshot();

    assert.equal(body.revision, 0);
    assert.deepEqual(body.theme, {
        mode: "DARK",
        preset: "INDIGO",
        custom: {
            accentArgb: 0xFF6366F1,
            backgroundArgb: 0xFF0B0F19,
            cardArgb: 0xFF161E2E,
            textArgb: 0xFFF8FAFC,
        },
    });
    assert.deepEqual(body.agent, {
        agent: "claude",
        provider: "anthropic",
        model: "claude-sonnet-5-5",
        effort: "medium",
        terminalAgentId: "claude",
        bindings: {
            claude: { provider: "anthropic", model: "claude-sonnet-5-5", effort: "medium" },
            // Terminal agents without catalog data keep an empty placeholder.
            opencode: { provider: "", model: "", effort: "medium" },
            codex: { provider: "", model: "", effort: "medium" },
        },
    });
    assert.deepEqual(body.options, OPTIONS);
});

test("every invalid field is reported by name and never by value", async (t) => {
    const { store } = await makeStore(t);

    const cases = [
        [{ theme: { mode: "BLUE" } }, "theme.mode"],
        [{ theme: { preset: "PINK" } }, "theme.preset"],
        [{ theme: { custom: { accentArgb: "not-a-color" } } }, "theme.custom.accentArgb"],
        [{ theme: { custom: { cardArgb: 1.5 } } }, "theme.custom.cardArgb"],
        [{ theme: { wat: true } }, "theme.wat"],
        [{ agent: { provider: "openai" } }, "agent.bindings.claude.provider"],
        [{ agent: { model: "no-such-model" } }, "agent.bindings.claude.model"],
        [{ agent: { effort: "extreme" } }, "agent.bindings.claude.effort"],
        [{ agent: { terminalAgentId: "codex" } }, "agent.terminalAgentId"],
        [{ agent: { terminalAgentId: "nope" } }, "agent.terminalAgentId"],
        [{ wat: 1 }, "wat"],
        [{ agent: { model: "" } }, "agent.model"],
    ];

    for (const [patch, field] of cases) {
        assert.throws(
            () => store.update(patch),
            (error) => {
                assert.ok(error instanceof AppSettingsError);
                assert.equal(error.code, "INVALID_SETTINGS");
                assert.equal(error.field, field);
                assert.ok(!error.message.includes("PINK"));
                return true;
            },
            `expected ${field} to be rejected`,
        );
    }

    // Nothing was persisted by any rejected update.
    assert.equal(store.getRevision(), 0);
});

test("the turn agent is derived from the terminal agent", async (t) => {
    const { store } = await makeStore(t);

    const updated = store.update({ agent: { terminalAgentId: "opencode" } });
    assert.equal(updated.agent.terminalAgentId, "opencode");
    // opencode is not a turn agent, so the derived turn agent stays claude.
    assert.equal(updated.agent.agent, "claude");

    // A PUT that carries agent.agent is accepted but ignored when it
    // disagrees with the derivation.
    const compat = store.update({ agent: { agent: "opencode" } });
    assert.equal(compat.agent.agent, "claude");
    assert.equal(compat.agent.terminalAgentId, "opencode");

    assert.throws(
        () => store.update({ agent: { terminalAgentId: "codex" } }),
        (error) => error.field === "agent.terminalAgentId",
    );
});

test("a terminal agent that is also a turn agent drives agent.agent", async (t) => {
    // A catalog where opencode can run turns too: the selector wins.
    const options = {
        ...OPTIONS,
        agents: [
            { id: "claude", label: "Claude Code", turnSupported: true },
            { id: "opencode", label: "OpenCode", turnSupported: true },
        ],
        providers: { claude: ["anthropic"], opencode: ["openai"] },
        models: {
            claude: ["claude-sonnet-5-5"],
            opencode: ["gpt-5"],
        },
    };
    const dir = await mkdtemp(join(tmpdir(), "idupi-app-settings-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const store = createAppSettingsStore({
        dataDir: dir,
        options,
        defaults: { agent: { model: "claude-sonnet-5-5" } },
        log: silentLog,
    });

    const updated = store.update({ agent: { terminalAgentId: "opencode" } });
    assert.equal(updated.agent.agent, "opencode");
    assert.equal(updated.agent.provider, "openai");
    assert.equal(updated.agent.model, "gpt-5");

    // A legacy PUT that disagrees with the derivation is ignored.
    const legacy = store.update({ agent: { agent: "claude" } });
    assert.equal(legacy.agent.agent, "opencode");
});

test("a partial theme update keeps the untouched fields", async (t) => {
    const { store } = await makeStore(t);

    const first = store.update({ theme: { mode: "LIGHT" } });
    assert.equal(first.theme.mode, "LIGHT");
    assert.equal(first.theme.preset, "INDIGO");
    assert.equal(first.theme.custom.accentArgb, 0xFF6366F1);

    const second = store.update({ theme: { custom: { accentArgb: 0xFF00FF00 } } });
    assert.equal(second.theme.mode, "LIGHT");
    assert.equal(second.theme.custom.accentArgb, 0xFF00FF00);
    assert.equal(second.theme.custom.backgroundArgb, 0xFF0B0F19);
});

test("a partial agent update keeps the untouched fields", async (t) => {
    const { store } = await makeStore(t);

    const updated = store.update({ agent: { model: "claude-opus-5-5" } });
    assert.equal(updated.agent.model, "claude-opus-5-5");
    assert.equal(updated.agent.agent, "claude");
    assert.equal(updated.agent.provider, "anthropic");
    assert.equal(updated.agent.effort, "medium");
    assert.equal(updated.agent.terminalAgentId, "claude");

    const effort = store.update({ agent: { effort: "max" } });
    assert.equal(effort.agent.effort, "max");
    assert.equal(effort.agent.model, "claude-opus-5-5");
});

test("every accepted PUT advances the revision and survives a reload", async (t) => {
    const { dir, store } = await makeStore(t);

    assert.equal(store.update({ theme: { mode: "LIGHT" } }).revision, 1);
    assert.equal(store.update({ agent: { effort: "high" } }).revision, 2);

    const file = JSON.parse(await readFile(join(dir, APP_SETTINGS_FILE), "utf8"));
    assert.equal(file.version, 1);
    assert.equal(file.revision, 2);
    assert.equal(file.theme.mode, "LIGHT");
    assert.equal(file.agent.effort, "high");

    const reloaded = createAppSettingsStore({
        dataDir: dir,
        options: OPTIONS,
        defaults: { agent: { model: "claude-sonnet-5-5" } },
        log: silentLog,
    });
    assert.equal(reloaded.getRevision(), 2);
    assert.equal(reloaded.snapshot().theme.mode, "LIGHT");
    assert.equal(reloaded.snapshot().agent.effort, "high");
});

test("baseRevision guards concurrent writers", async (t) => {
    const { store } = await makeStore(t);
    store.update({ theme: { mode: "LIGHT" } });

    assert.throws(
        () => store.update({ baseRevision: 0, theme: { mode: "DARK" } }),
        (error) => error instanceof AppSettingsConflictError &&
            error.code === "STALE_REVISION" &&
            error.revision === 1,
    );

    const accepted = store.update({ baseRevision: 1, theme: { mode: "DARK" } });
    assert.equal(accepted.revision, 2);
});

test("the write is atomic and leaves no temp file behind", async (t) => {
    const { dir, store } = await makeStore(t);

    store.update({ theme: { mode: "LIGHT" }, agent: { effort: "low" } });

    const entries = await readdir(dir);
    assert.deepEqual(entries.sort(), [APP_SETTINGS_FILE]);
    const raw = await readFile(join(dir, APP_SETTINGS_FILE), "utf8");
    assert.ok(raw.endsWith("\n"));
    assert.doesNotThrow(() => JSON.parse(raw));
});

test("a corrupt file falls back to defaults instead of crashing", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-app-settings-corrupt-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    await writeFile(join(dir, APP_SETTINGS_FILE), "{ not json", "utf8");

    const store = createAppSettingsStore({
        dataDir: dir,
        options: OPTIONS,
        defaults: { agent: { model: "claude-sonnet-5-5" } },
        log: silentLog,
    });
    assert.equal(store.getRevision(), 0);
    assert.equal(store.getAgent().agent, "claude");
    // The next accepted update rewrites a valid file.
    store.update({ theme: { mode: "CUSTOM" } });
    const file = JSON.parse(await readFile(join(dir, APP_SETTINGS_FILE), "utf8"));
    assert.equal(file.version, 1);
});

test("subscribers receive the full body once per accepted update", async (t) => {
    const { store } = await makeStore(t);
    const seen = [];
    const unsubscribe = store.subscribe((body) => seen.push(body));

    store.update({ theme: { mode: "LIGHT" } });
    store.update({ agent: { effort: "low" } });
    unsubscribe();
    store.update({ theme: { mode: "DARK" } });

    assert.equal(seen.length, 2);
    assert.equal(seen[0].revision, 1);
    assert.equal(seen[1].revision, 2);
    assert.equal(seen[1].agent.effort, "low");
});

test("a stored model that no longer exists does not erase the theme", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-app-settings-stale-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    await writeFile(join(dir, APP_SETTINGS_FILE), JSON.stringify({
        version: 1,
        revision: 4,
        theme: { mode: "CUSTOM", preset: "CORAL", custom: { accentArgb: 1, backgroundArgb: 2, cardArgb: 3, textArgb: 4 } },
        agent: { agent: "claude", provider: "anthropic", model: "retired-model", effort: "max", terminalAgentId: "claude" },
    }), "utf8");

    const store = createAppSettingsStore({
        dataDir: dir,
        options: OPTIONS,
        defaults: { agent: { model: "claude-sonnet-5-5" } },
        log: silentLog,
    });
    const body = store.snapshot();
    assert.equal(body.revision, 4);
    assert.equal(body.theme.mode, "CUSTOM");
    assert.equal(body.theme.preset, "CORAL");
    assert.equal(body.agent.model, "claude-opus-5-5");
    assert.equal(body.agent.effort, "max");
});
