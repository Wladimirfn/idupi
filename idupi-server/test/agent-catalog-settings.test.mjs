// App settings + agent catalog: bindings, terminal selector, legacy mirror and
// model-disappearance reconciliation, all with a fake catalog.
//
// Run (from repo root):
//   node --test idupi-server/test/agent-catalog-settings.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import { createAppSettingsStore, APP_SETTINGS_FILE } from "../lib/app-settings-store.mjs";
import { createAppSettingsOptions } from "../lib/app-settings-routes.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

function fakeCatalog({ claudeModels = [], openCodeModels = [], revision = 1 } = {}) {
    const listeners = new Set();
    const catalog = {
        revision,
        snapshot: null,
        getSnapshot() {
            return this.snapshot;
        },
        getRevision() {
            return this.revision;
        },
        subscribe(listener) {
            listeners.add(listener);
            return () => listeners.delete(listener);
        },
        publish({ claudeModels: nextClaude, openCodeModels: nextOpenCode }) {
            this.revision += 1;
            this.snapshot = {
                catalogRevision: this.revision,
                agents: [
                    {
                        id: "claude",
                        label: "Claude Code",
                        available: true,
                        status: "ok",
                        stale: false,
                        refreshedAt: "2026-12-06T00:00:00.000Z",
                        providers: [{ id: "anthropic", label: "Anthropic", keyActive: true }],
                        models: (nextClaude ?? claudeModels).map((id) => ({
                            id, provider: "anthropic", label: id, efforts: ["low", "medium", "high", "max"],
                        })),
                    },
                    {
                        id: "opencode",
                        label: "OpenCode",
                        available: true,
                        status: "ok",
                        stale: false,
                        refreshedAt: "2026-12-06T00:00:00.000Z",
                        providers: [{ id: "openai", label: "OpenAI", keyActive: true }],
                        models: (nextOpenCode ?? openCodeModels).map((id) => ({
                            id, provider: "openai", label: id, efforts: ["low", "high"],
                        })),
                    },
                ],
            };
            for (const listener of [...listeners]) listener(this.snapshot);
        },
    };
    catalog.snapshot = {
        catalogRevision: revision,
        agents: [
            {
                id: "claude",
                label: "Claude Code",
                available: true,
                status: "ok",
                stale: false,
                refreshedAt: "2026-12-06T00:00:00.000Z",
                providers: [{ id: "anthropic", label: "Anthropic", keyActive: true }],
                models: claudeModels.map((id) => ({
                    id, provider: "anthropic", label: id, efforts: ["low", "medium", "high", "max"],
                })),
            },
            {
                id: "opencode",
                label: "OpenCode",
                available: true,
                status: "ok",
                stale: false,
                refreshedAt: "2026-12-06T00:00:00.000Z",
                providers: [{ id: "openai", label: "OpenAI", keyActive: true }],
                models: openCodeModels.map((id) => ({
                    id, provider: "openai", label: id, efforts: ["low", "high"],
                })),
            },
        ],
    };
    return catalog;
}

async function makeStore(t, catalog, defaults = {}) {
    const dir = await mkdtemp(join(tmpdir(), "idupi-catalog-settings-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const store = createAppSettingsStore({
        dataDir: dir,
        options: () => createAppSettingsOptions({ catalog }),
        defaults,
        catalog,
        log: silentLog,
    });
    t.after(() => store.stop());
    return { dir, store };
}

test("bindings default per agent; the terminal selector does not change the runner", async (t) => {
    const catalog = fakeCatalog({
        claudeModels: ["claude-opus-5-5", "claude-sonnet-5-5"],
        openCodeModels: ["openai/gpt-5.4", "openai/gpt-5.5"],
    });
    const { store } = await makeStore(t, catalog, {
        agent: { model: "claude-sonnet-5-5" },
    });

    const initial = store.snapshot();
    assert.equal(initial.agent.agent, "claude");
    assert.deepEqual(initial.agent.bindings.claude, {
        provider: "anthropic",
        model: "claude-sonnet-5-5",
        effort: "medium",
    });
    assert.deepEqual(initial.agent.bindings.opencode, {
        provider: "openai",
        model: "openai/gpt-5.4",
        effort: "high",
    });
    // Legacy options are derived from the active catalog.
    assert.deepEqual(initial.options.providers.opencode, ["openai"]);
    assert.deepEqual(initial.options.models.opencode, ["openai/gpt-5.4", "openai/gpt-5.5"]);
    assert.deepEqual(
        initial.options.agents.find((entry) => entry.id === "opencode").turnSupportedBySurface,
        { phone: true, desk: true },
    );
    assert.equal(initial.catalogRevision, 1);

    const selected = store.update({ agent: { terminalAgentId: "opencode" } });
    assert.equal(selected.agent.terminalAgentId, "opencode");
    // OpenCode is a turn runner now, so the terminal selection also moves the
    // turn agent and the legacy fields mirror its binding.
    assert.equal(selected.agent.agent, "opencode");
    assert.equal(selected.agent.model, "openai/gpt-5.4");
    assert.deepEqual(selected.agent.bindings.opencode, {
        provider: "openai",
        model: "openai/gpt-5.4",
        effort: "high",
    });
});

test("PUT agent.bindings persists without touching the runner binding", async (t) => {
    const catalog = fakeCatalog({
        claudeModels: ["claude-sonnet-5-5"],
        openCodeModels: ["openai/gpt-5.4", "openai/gpt-5.5"],
    });
    const { dir, store } = await makeStore(t, catalog, {
        agent: { model: "claude-sonnet-5-5" },
    });

    const updated = store.update({
        agent: {
            bindings: {
                opencode: { provider: "openai", model: "openai/gpt-5.5", effort: "low" },
            },
        },
    });
    assert.equal(updated.agent.model, "claude-sonnet-5-5");
    assert.deepEqual(updated.agent.bindings.opencode, {
        provider: "openai",
        model: "openai/gpt-5.5",
        effort: "low",
    });

    const file = JSON.parse(await readFile(join(dir, APP_SETTINGS_FILE), "utf8"));
    assert.deepEqual(file.agent.bindings.opencode, updated.agent.bindings.opencode);

    // A bad model for an existing agent is rejected by name.
    assert.throws(
        () => store.update({
            agent: { bindings: { opencode: { model: "openai/nope" } } },
        }),
        (error) => error.field === "agent.bindings.opencode.model",
    );
});

test("a model that disappeared falls back to the first active model and notifies", async (t) => {
    const catalog = fakeCatalog({
        claudeModels: ["claude-opus-5-5", "claude-sonnet-5-5"],
        openCodeModels: ["openai/gpt-5.4"],
    });
    const { dir, store } = await makeStore(t, catalog, {
        agent: { model: "claude-opus-5-5" },
    });

    const frames = [];
    store.subscribe((body) => frames.push(body));

    catalog.publish({ claudeModels: ["claude-sonnet-5-5", "claude-haiku-5-5"] });

    assert.equal(store.getRevision(), 1, "the fallback is a settings change");
    assert.equal(store.getAgent().model, "claude-sonnet-5-5");
    assert.equal(store.getAgent().bindings.claude.model, "claude-sonnet-5-5");

    const file = JSON.parse(await readFile(join(dir, APP_SETTINGS_FILE), "utf8"));
    assert.equal(file.agent.bindings.claude.model, "claude-sonnet-5-5");

    assert.equal(frames.length, 1);
    assert.equal(frames[0].catalogRevision, 2);
    assert.equal(frames[0].agent.model, "claude-sonnet-5-5");
});

test("a catalog-only change emits a frame without bumping the settings revision", async (t) => {
    const catalog = fakeCatalog({
        claudeModels: ["claude-sonnet-5-5"],
        openCodeModels: ["openai/gpt-5.4"],
    });
    const { store } = await makeStore(t, catalog, {
        agent: { model: "claude-sonnet-5-5" },
    });

    const frames = [];
    store.subscribe((body) => frames.push(body));

    catalog.publish({ openCodeModels: ["openai/gpt-5.4", "openai/gpt-5.5"] });

    assert.equal(store.getRevision(), 0);
    assert.equal(frames.length, 1);
    assert.equal(frames[0].catalogRevision, 2);
    assert.deepEqual(frames[0].options.models.opencode, ["openai/gpt-5.4", "openai/gpt-5.5"]);
});
