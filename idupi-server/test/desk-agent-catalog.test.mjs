import test from "node:test";
import assert from "node:assert/strict";

import {
    filterModels,
    modelEffort,
    modelsForProvider,
    providersWithActiveKeys,
    shouldRefetchCatalog,
} from "../web/desk/agent-catalog.mjs";
import { mergeAppSettings, normalizeAppSettings } from "../web/desk/theme.mjs";

const CATALOG = {
    id: "opencode",
    label: "OpenCode",
    status: "ok",
    providers: [
        { id: "openai", label: "OpenAI", keyActive: true },
        { id: "disabled", label: "Disabled", keyActive: false },
        { id: "google", label: "Google", keyActive: true },
        { id: "missing-key", label: "Missing key" },
    ],
    models: [
        { id: "openai/gpt-5.4", provider: "openai", label: "GPT 5.4", efforts: ["low", "medium", "high"] },
        { id: "openai/gpt-5.4-mini", provider: "openai", label: "GPT 5.4 Mini", efforts: [] },
        { id: "google/gemini-4-pro", provider: "google", label: "Gemini 4 Pro", efforts: ["minimal", "low", "max"] },
        { id: "disabled/model", provider: "disabled", label: "Disabled model", efforts: ["high"] },
    ],
};

test("providers keep catalog order and include only active keys", () => {
    assert.deepEqual(providersWithActiveKeys(CATALOG).map((provider) => provider.id), ["openai", "google"]);
    assert.deepEqual(providersWithActiveKeys(null), []);
});

test("provider models and text filtering preserve catalog order", () => {
    const models = modelsForProvider(CATALOG, "openai");
    assert.deepEqual(models.map((model) => model.id), ["openai/gpt-5.4", "openai/gpt-5.4-mini"]);
    assert.deepEqual(filterModels(models, "mini").map((model) => model.id), ["openai/gpt-5.4-mini"]);
    assert.deepEqual(filterModels(models, "GPT 5.4").length, 2);
    assert.deepEqual(filterModels(models, "  OPENAI/GPT-5.4-MINI  ").map((model) => model.id), ["openai/gpt-5.4-mini"]);
    assert.deepEqual(filterModels(models, "not-found"), []);
    assert.deepEqual(modelsForProvider(CATALOG, "disabled"), []);
});

test("effort follows the selected model and falls back to high or the middle entry", () => {
    const reasoning = CATALOG.models[0];
    assert.equal(modelEffort(reasoning, "medium"), "medium");
    assert.equal(modelEffort(reasoning, "max"), "high");
    assert.equal(modelEffort(CATALOG.models[2], "high"), "low");
    assert.equal(modelEffort(CATALOG.models[1], "high"), "");
    assert.equal(modelEffort({ efforts: ["minimal"] }, "high"), "minimal");
    assert.equal(modelEffort({ efforts: [" low ", "low", "high"] }, "high"), "high");
    assert.equal(modelEffort(null, "high"), "");
});

test("catalog refetch triggers only for a newer revision", () => {
    assert.equal(shouldRefetchCatalog(3, 4), true);
    assert.equal(shouldRefetchCatalog(0, 1), true);
    assert.equal(shouldRefetchCatalog(4, 4), false);
    assert.equal(shouldRefetchCatalog(4, 3), false);
    assert.equal(shouldRefetchCatalog(undefined, 3), false);
    assert.equal(shouldRefetchCatalog(3, "4"), false);
});

test("settings normalization preserves per-agent bindings and catalogs", () => {
    const settings = normalizeAppSettings({
        catalogRevision: 7,
        agent: {
            agent: "claude",
            terminalAgentId: "opencode",
            provider: "anthropic",
            model: "claude-sonnet-5-5",
            effort: "medium",
            bindings: {
                claude: { provider: "anthropic", model: "claude-sonnet-5-5", effort: "medium" },
                opencode: { provider: "openai", model: "openai/gpt-5.4", effort: "high" },
            },
        },
        options: { agentCatalogs: { opencode: CATALOG } },
    });
    assert.equal(settings.catalogRevision, 7);
    assert.deepEqual(settings.agent.bindings.opencode, {
        provider: "openai",
        model: "openai/gpt-5.4",
        effort: "high",
    });
    assert.equal(settings.options.agentCatalogs.opencode.models.length, 4);
});

test("a binding update merges only its own agent and preserves sibling fields", () => {
    const settings = normalizeAppSettings({
        agent: {
            agent: "claude",
            terminalAgentId: "opencode",
            bindings: {
                claude: { provider: "anthropic", model: "claude-sonnet-5-5", effort: "medium" },
                opencode: { provider: "openai", model: "openai/gpt-5.4", effort: "high" },
            },
        },
    });
    const next = mergeAppSettings(settings, "agent", {
        bindings: { opencode: { model: "openai/gpt-5.4-mini" } },
    });
    assert.deepEqual(next.agent.bindings.opencode, {
        provider: "openai",
        model: "openai/gpt-5.4-mini",
        effort: "high",
    });
    assert.deepEqual(next.agent.bindings.claude, settings.agent.bindings.claude);
    assert.equal(next.agent.terminalAgentId, "opencode");
});
