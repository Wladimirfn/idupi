// Per-agent catalog adapters: every probe is a fixture, no real CLI runs.
//
// Run (from repo root):
//   node --test idupi-server/test/agent-catalog-adapters.test.mjs

import test from "node:test";
import assert from "node:assert/strict";

import {
    CLAUDE_EFFORT_FALLBACK,
    createClaudeAdapter,
    parseClaudeEfforts,
} from "../lib/agent-catalog/claude.mjs";
import { createOpenCodeAdapter } from "../lib/agent-catalog/opencode.mjs";
import { createPiAdapter, PI_THINKING_LEVELS } from "../lib/agent-catalog/pi.mjs";
import { createCodexAdapter } from "../lib/agent-catalog/codex.mjs";
import { createCmdcAdapter, parseCmdcModelList } from "../lib/agent-catalog/cmdc.mjs";
import {
    GEMINI_STATIC_MODELS,
    createGeminiAdapter,
    parseGeminiBundleModels,
} from "../lib/agent-catalog/gemini.mjs";
import {
    QWEN_STATIC_MODELS,
    createQwenAdapter,
    parseQwenBundleModels,
    parseQwenSettings,
} from "../lib/agent-catalog/qwen.mjs";
import { createKimiAdapter, parseKimiConfig } from "../lib/agent-catalog/kimi.mjs";
import { createMcAdapter, parseMcConfig } from "../lib/agent-catalog/mcode.mjs";
import {
    AGENT_CATALOG_ORDER,
    createDefaultAgentCatalog,
} from "../lib/agent-catalog.mjs";

const silentLog = { info() {}, warn() {}, error() {} };

/**
 * Builds a fake CLI runner. `handlers` is keyed by the exact joined argv;
 * a handler receives the argv and returns { code, stdout, spawnError? }.
 */
function fakeRun(handlers) {
    const calls = [];
    const run = async (args) => {
        calls.push([...args]);
        const key = args.join(" ");
        const handler = handlers[key] ?? handlers[args[0]];
        if (!handler) return { code: 1, stdout: "", stderr: "" };
        return typeof handler === "function" ? handler(args) : handler;
    };
    run.calls = calls;
    return run;
}

function fakeReadText(files) {
    const reads = [];
    const read = async (path) => {
        reads.push(path);
        if (!(path in files)) {
            const err = new Error("not found");
            err.code = "ENOENT";
            throw err;
        }
        return files[path];
    };
    read.reads = reads;
    return read;
}

test("claude parses the auth boolean and the --effort enum, nothing else", async () => {
    const run = fakeRun({
        "auth status": {
            code: 0,
            stdout: JSON.stringify({
                loggedIn: true,
                email: "owner@example.com",
                orgId: "secret-org",
                subscriptionType: "pro",
            }),
        },
        "--help": {
            code: 0,
            stdout: [
                "  --effort <level>                      Effort level for the current session",
                "                                        (low, medium, high, xhigh, max)",
            ].join("\n"),
        },
    });
    const readText = fakeReadText({
        "C:/home/.claude/settings.json": JSON.stringify({ model: "sonnet" }),
    });
    const adapter = createClaudeAdapter({
        run,
        readText,
        settingsPath: "C:/home/.claude/settings.json",
        staticModels: ["claude-opus-5-5"],
        log: silentLog,
    });

    const models = await adapter.readModels();
    assert.deepEqual(models.models.map((model) => model.id), [
        "claude-sonnet-5-5",
        "claude-opus-5-5",
    ]);

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [{ id: "anthropic", label: "Anthropic", keyActive: true }]);
    assert.deepEqual(auth.defaultEfforts, ["low", "medium", "high", "xhigh", "max"]);
    // The status output contained an email and an org id; none of it survives.
    const serialized = JSON.stringify({ models, auth });
    assert.ok(!serialized.includes("owner@example.com"));
    assert.ok(!serialized.includes("secret-org"));
});

test("claude falls back to the documented effort enum when --help is unreadable", async () => {
    assert.deepEqual(parseClaudeEfforts("no effort line here"), []);
    const run = fakeRun({
        "auth status": { code: 0, stdout: '{"loggedIn":false}' },
        "--help": { code: 1, stdout: "" },
    });
    const adapter = createClaudeAdapter({
        run,
        readText: fakeReadText({}),
        settingsPath: "missing.json",
        staticModels: [],
        log: silentLog,
    });
    const auth = await adapter.readAuth();
    assert.deepEqual(auth.defaultEfforts, [...CLAUDE_EFFORT_FALLBACK]);
    assert.equal(auth.providers[0].keyActive, false);
});

test("opencode auth list keeps only provider ids/names and models carry reasoning efforts", async () => {
    const authJson = JSON.stringify([
        {
            id: "opencode-go",
            name: "OpenCode Go",
            connections: [
                { type: "credential", id: "cred_SECRET", label: "API key", method: "key" },
            ],
        },
        { id: "openai", name: "OpenAI", connections: [] },
    ]);
    const modelsJson = JSON.stringify({
        "opencode-go": {
            models: {
                "opencode-go/gpt-5.6-luna": {
                    reasoning_options: [{ type: "effort", values: ["low", "high", "max"] }],
                },
            },
        },
    });
    const run = fakeRun({
        "models": {
            code: 0,
            stdout: [
                "Notice: cached",
                "opencode-go/gpt-5.6-luna",
                "openai/gpt-5.4",
                "openai/gpt-5.4",
                "not-a-provider-model",
            ].join("\n"),
        },
        "auth list --format json": { code: 0, stdout: authJson },
    });
    const readText = fakeReadText({ "C:/cache/models.json": modelsJson });
    const adapter = createOpenCodeAdapter({
        run,
        readText,
        authCachePath: "C:/auth.json",
        modelsCachePath: "C:/cache/models.json",
        log: silentLog,
    });

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [
        { id: "opencode-go", label: "OpenCode Go", keyActive: true },
        { id: "openai", label: "OpenAI", keyActive: true },
    ]);
    assert.ok(!JSON.stringify(auth).includes("cred_SECRET"));

    const models = await adapter.readModels();
    assert.deepEqual(models.models.map((model) => model.id), [
        "opencode-go/gpt-5.6-luna",
        "openai/gpt-5.4",
    ]);
    assert.deepEqual(models.models[0].efforts, ["low", "high", "max"]);
    assert.deepEqual(models.models[1].efforts, []);
    assert.equal(models.models[0].provider, "opencode-go");
    assert.equal(models.models[0].label, "gpt-5.6-luna");
});

test("pi parses --list-models and checks each provider's key", async () => {
    const list = [
        "provider       model                          context  max-out  thinking  images",
        "opencode-go    deepseek/deepseek-v4-pro      128K     32K      yes       no",
        "local          ornith                        128K     32K      no        no",
    ].join("\n");
    const run = fakeRun({
        "--list-models": { code: 0, stdout: list },
        "auth check --provider opencode-go --json": {
            code: 0,
            stdout: '{"status":"ready","provider":"opencode-go","authType":"api_key"}',
        },
        "auth check --provider local --json": {
            code: 1,
            stdout: '{"status":"not_ready","provider":"local","reason":"provider_not_found"}',
        },
    });
    const adapter = createPiAdapter({
        run,
        modelsStorePath: "C:/pi/models-store.json",
        modelsJsonPath: "C:/pi/models.json",
        authPath: "C:/pi/auth.json",
        log: silentLog,
    });

    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => model.id), [
        "opencode-go/deepseek/deepseek-v4-pro",
        "local/ornith",
    ]);
    assert.deepEqual(models[0].efforts, [...PI_THINKING_LEVELS]);
    assert.deepEqual(models[1].efforts, []);

    const auth = await adapter.readAuth({ models });
    assert.deepEqual(auth.providers, [
        { id: "opencode-go", label: "opencode-go", keyActive: true },
        { id: "local", label: "local", keyActive: false },
    ]);
});

test("codex is configured-only: one model and exactly its configured effort", async () => {
    const config = [
        'model = "gpt-6.2-sol"',
        'model_reasoning_effort = "high"',
        'model_instructions_file = "C:/instructions.md"',
    ].join("\n");
    const run = fakeRun({
        "login status": { code: 0, stdout: "Logged in using ChatGPT" },
    });
    const adapter = createCodexAdapter({
        run,
        readText: fakeReadText({ "C:/codex/config.toml": config }),
        configPath: "C:/codex/config.toml",
        authPath: "C:/codex/auth.json",
        log: silentLog,
    });

    const { models } = await adapter.readModels();
    assert.deepEqual(models, [{
        id: "gpt-6.2-sol",
        provider: "openai",
        label: "gpt-6.2-sol",
        efforts: ["high"],
    }]);

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [{ id: "openai", label: "OpenAI", keyActive: true }]);
});

test("a logged-out codex reports keyActive false without inventing models", async () => {
    const run = fakeRun({
        "login status": { code: 1, stdout: "Not logged in. Run codex login." },
    });
    const adapter = createCodexAdapter({
        run,
        readText: fakeReadText({ "C:/codex/config.toml": 'model = "gpt-6.2-sol"\n' }),
        configPath: "C:/codex/config.toml",
        authPath: "C:/codex/auth.json",
        log: silentLog,
    });
    assert.equal((await adapter.readAuth()).providers[0].keyActive, false);
    const { models } = await adapter.readModels();
    assert.equal(models[0].efforts.length, 0);
});

test("codex reads the login state from stderr, where the CLI prints it", async () => {
    const run = fakeRun({
        "login status": { code: 0, stdout: "", stderr: "Logged in using ChatGPT" },
    });
    const adapter = createCodexAdapter({
        run,
        readText: fakeReadText({ "C:/codex/config.toml": 'model = "gpt-6.2-sol"\n' }),
        configPath: "C:/codex/config.toml",
        authPath: "C:/codex/auth.json",
        log: silentLog,
    });
    assert.equal((await adapter.readAuth()).providers[0].keyActive, true);
});

test("catalog probes allow a cold CLI well past 5 s (OpenCode after a reboot took ~12 s)", async () => {
    const { PROBE_TIMEOUT_MS } = await import("../lib/agent-catalog/probe.mjs");
    assert.ok(PROBE_TIMEOUT_MS >= 20_000);
    const seen = [];
    const run = async (args, options = {}) => {
        seen.push(options.timeoutMs);
        return { code: 0, stdout: args[0] === "auth" ? "[]" : "", stderr: "" };
    };
    const adapter = createOpenCodeAdapter({
        run,
        readText: async () => "{}",
        authCachePath: "C:/auth.json",
        modelsCachePath: "C:/cache/models.json",
        log: silentLog,
    });
    await adapter.readAuth().catch(() => {});
    await adapter.readModels().catch(() => {});
    assert.ok(seen.length >= 2);
    for (const value of seen) assert.equal(value, PROBE_TIMEOUT_MS);
});

// --- cmdc ---------------------------------------------------------------

const CMDC_MODELS = [
    "Available models  ·  4 models",
    "",
    "Open Source",
    "",
    "deepseek/deepseek-v4-pro                    hybrid-attention long-context reasoning",
    "recursive/flint-v1.1:free                   FREE open-weight MoE coding model",
    "",
    "Anthropic",
    "",
    "claude-sonnet-5-5                           best combo of speed & intelligence",
    "",
    "nan (byok)",
    "",
    "nan/qwen3.8-flash                           Qwen3.8 Flash",
    "",
    'Pass the full id, or just the short name after the last "/":',
    "cmdc --model moonshotai/kimi-k2.5",
    "",
    "Docs:  https://commandcode.ai/docs/reference/cli/models",
    "",
    "Decision models (headless only)",
    "typesafe/jev  typed questions in, probabilities out",
].join("\n");

function cmdcRun({ authenticated = true, byok = { nan: true } } = {}) {
    return fakeRun({
        "status --json": {
            code: 0,
            stdout: JSON.stringify({
                authenticated,
                provider: "Command Code",
                user: "owner@example.com",
                model: "deepseek/deepseek-v4.1-flash",
            }),
        },
        "providers --json": {
            code: 0,
            stdout: JSON.stringify({
                providers: Object.entries(byok).map(([provider, loggedIn]) => ({
                    provider,
                    name: provider,
                    authenticated: loggedIn,
                })),
                errors: [],
            }),
        },
        "--list-models": { code: 0, stdout: CMDC_MODELS },
    });
}

test("cmdc groups models by the CLI's own sections and never invents efforts", async () => {
    const run = cmdcRun();
    const adapter = createCmdcAdapter({ run });

    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => [model.id, model.provider]), [
        ["deepseek/deepseek-v4-pro", "open-source"],
        ["recursive/flint-v1.1:free", "open-source"],
        ["claude-sonnet-5-5", "anthropic"],
        ["nan/qwen3.8-flash", "nan-byok"],
    ]);
    assert.ok(models.every((model) => model.efforts.length === 0));
    // Footer prose ("Docs:", the --model hint) is not a section or a model.
    assert.ok(!models.some((model) => /docs|pass|cmdc/i.test(model.id)));

    const auth = await adapter.readAuth({ models });
    assert.deepEqual(auth.providers, [
        { id: "open-source", label: "Open Source", keyActive: true },
        { id: "anthropic", label: "Anthropic", keyActive: true },
        { id: "nan-byok", label: "nan (byok)", keyActive: true },
    ]);
    // The account identity never reaches the catalog.
    const serialized = JSON.stringify({ models, auth });
    assert.ok(!serialized.includes("owner@example.com"));
    assert.ok(!serialized.includes("Command Code"), "the status provider is not copied");
});

test("cmdc keeps byok sections tied to their own login when the account is logged out", async () => {
    const adapter = createCmdcAdapter({
        run: cmdcRun({ authenticated: false, byok: { nan: true } }),
    });
    const { models } = await adapter.readModels();
    const auth = await adapter.readAuth({ models });
    assert.deepEqual(auth.providers, [
        { id: "open-source", label: "Open Source", keyActive: false },
        { id: "anthropic", label: "Anthropic", keyActive: false },
        { id: "nan-byok", label: "nan (byok)", keyActive: true },
    ]);
});

test("cmdc parser tolerates a heading-free list and drops footer prose", () => {
    const parsed = parseCmdcModelList([
        "stray/row   before any heading",
        "Open Source",
        "deepseek/deepseek-v4-pro                    reasoning",
        "Docs:  https://example.test",
        "Pass the full id, or just the short name after the last \"/\":",
    ].join("\n"));
    assert.deepEqual(parsed.sections.map((section) => section.id), ["open-source"]);
    assert.deepEqual(parsed.sections[0].models, ["deepseek/deepseek-v4-pro"]);
});

// --- gemini -------------------------------------------------------------

const GEMINI_CHUNK = [
    "// packages/core/dist/src/config/models.js",
    'var PREVIEW_GEMINI_MODEL = "gemini-3-pro-preview";',
    'var DEFAULT_GEMINI_MODEL = "gemini-2.5-pro";',
    'var DEFAULT_GEMINI_FLASH_MODEL = "gemini-2.5-flash";',
    'var PREVIEW_GEMINI_FLASH_LITE_MODEL = "none";',
    "var VALID_GEMINI_MODELS = /* @__PURE__ */ new Set([",
    "  PREVIEW_GEMINI_MODEL,",
    "  DEFAULT_GEMINI_MODEL,",
    "  DEFAULT_GEMINI_FLASH_MODEL,",
    "  PREVIEW_GEMINI_FLASH_LITE_MODEL",
    "]);",
].join("\n");

test("gemini reads the configured model plus the models the installed CLI declares", async () => {
    const readText = fakeReadText({
        "C:/home/.gemini/settings.json": JSON.stringify({
            security: { auth: { selectedType: "oauth-personal" } },
            model: { name: "gemini-2.5-pro" },
        }),
        "C:/gemini/bundle/gemini.js": 'import { a } from "./chunk-A.js";',
        "C:/gemini/bundle/chunk-A.js": 'import "./chunk-B.js";',
        "C:/gemini/bundle/chunk-B.js": GEMINI_CHUNK,
    });
    const adapter = createGeminiAdapter({
        readText,
        settingsPath: "C:/home/.gemini/settings.json",
        bundleDir: "C:/gemini/bundle",
        env: {},
        log: silentLog,
    });

    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => model.id), [
        "gemini-2.5-pro",
        "gemini-3-pro-preview",
        "gemini-2.5-flash",
    ]);
    assert.ok(models.every((model) => model.provider === "google" && model.efforts.length === 0));

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [{ id: "google", label: "Google", keyActive: true }]);
});

test("gemini falls back to the documented list and detects key presence without reading it", async () => {
    const adapter = createGeminiAdapter({
        readText: fakeReadText({}),
        settingsPath: "C:/home/.gemini/settings.json",
        bundleDir: "C:/gemini/bundle",
        env: { GEMINI_API_KEY: "SECRET-gemini-value" },
        log: silentLog,
    });
    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => model.id), [...GEMINI_STATIC_MODELS]);
    const auth = await adapter.readAuth();
    assert.equal(auth.providers[0].keyActive, true);
    assert.ok(!JSON.stringify({ models, auth }).includes("SECRET-gemini-value"));
});

test("gemini parser skips the CLI's placeholder model id", () => {
    assert.deepEqual(parseGeminiBundleModels(GEMINI_CHUNK), [
        "gemini-3-pro-preview",
        "gemini-2.5-pro",
        "gemini-2.5-flash",
    ]);
});

// --- qwen ---------------------------------------------------------------

const QWEN_CLI = [
    'var DEFAULT_QWEN_MODEL = "coder-model";',
    'var MAINLINE_CODER_MODEL = "qwen3.5-plus";',
    "QWEN_OAUTH_MODELS = [",
    '  { id: "coder-model", name: "coder-model" }',
    "];",
    "DEFAULT_MODELS = {",
    "  openai: MAINLINE_CODER_MODEL,",
    '  "qwen-oauth": DEFAULT_QWEN_MODEL',
    "};",
].join("\n");

test("qwen reads managed and configured models and gates each provider by its credential", async () => {
    const settings = {
        security: { auth: { selectedType: "openai", apiKey: "SECRET-qwen-settings-key" } },
        model: { name: "qwen3.5-plus" },
        modelProviders: {
            openai: [
                {
                    id: "qwen3.5-plus",
                    name: "[ModelStudio Coding Plan] qwen3.5-plus",
                    envKey: "BAILIAN_CODING_PLAN_API_KEY",
                },
                { id: "qwen3.5-max", name: "Coding Max", envKey: "BAILIAN_CODING_PLAN_API_KEY" },
            ],
        },
    };
    const adapter = createQwenAdapter({
        readText: fakeReadText({
            "C:/home/.qwen/settings.json": JSON.stringify(settings),
            "C:/qwen/package.json": JSON.stringify({ version: "0.14.5" }),
            "C:/qwen/cli.js": QWEN_CLI,
        }),
        settingsPath: "C:/home/.qwen/settings.json",
        packageDir: "C:/qwen",
        env: { BAILIAN_CODING_PLAN_API_KEY: "SECRET-plan-value" },
        log: silentLog,
    });

    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => [model.id, model.provider]), [
        ["qwen3.5-plus", "openai"],
        ["qwen3.5-max", "openai"],
        ["coder-model", "qwen"],
    ]);
    assert.ok(models.every((model) => model.efforts.length === 0));

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [
        { id: "qwen", label: "Qwen", keyActive: false },
        { id: "openai", label: "OpenAI", keyActive: true },
        { id: "anthropic", label: "Anthropic", keyActive: false },
        { id: "gemini", label: "Google Gemini", keyActive: false },
        { id: "vertex-ai", label: "Vertex AI", keyActive: false },
    ]);
    const serialized = JSON.stringify({ models, auth });
    assert.ok(!serialized.includes("SECRET-qwen-settings-key"));
    assert.ok(!serialized.includes("SECRET-plan-value"));
});

test("qwen uses the static declarations when the package is not installed", async () => {
    const adapter = createQwenAdapter({
        readText: fakeReadText({
            "C:/home/.qwen/settings.json": JSON.stringify({
                security: { auth: { selectedType: "qwen-oauth" } },
                model: { name: "coder-model" },
            }),
        }),
        settingsPath: "C:/home/.qwen/settings.json",
        packageDir: "C:/qwen",
        env: {},
        log: silentLog,
    });
    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => model.id), ["coder-model", "qwen3.5-plus"]);
    assert.deepEqual(models.map((model) => model.provider), ["qwen", "openai"]);
    const auth = await adapter.readAuth();
    assert.equal(auth.providers.find((provider) => provider.id === "qwen").keyActive, true);
    assert.equal(auth.providers.find((provider) => provider.id === "openai").keyActive, false);
});

test("qwen parsers read declarations and settings without exposing the stored key", () => {
    assert.deepEqual(parseQwenBundleModels(QWEN_CLI), {
        oauth: ["coder-model"],
        defaults: { openai: "qwen3.5-plus", "qwen-oauth": "coder-model" },
    });
    assert.deepEqual(QWEN_STATIC_MODELS.oauth, ["coder-model"]);
    const parsed = parseQwenSettings(JSON.stringify({
        security: { auth: { selectedType: "openai", apiKey: "SECRET" } },
        modelProviders: { openai: [{ id: "m1", name: "M1", envKey: "X_KEY" }] },
    }));
    assert.equal(parsed.authType, "openai");
    assert.equal(parsed.hasApiKey, true);
    assert.deepEqual(parsed.modelProviders, { openai: [{ id: "m1", label: "M1", envKey: "X_KEY" }] });
    assert.ok(!JSON.stringify(parsed).includes("SECRET"));
});

test("the default catalog wires the three new adapters in catalog order", async (t) => {
    const catalog = createDefaultAgentCatalog({
        runFor: () => async () => ({ code: 1, stdout: "", stderr: "" }),
        readText: async () => {
            const err = new Error("not found");
            err.code = "ENOENT";
            throw err;
        },
        home: "C:/nohome",
        paths: { npmGlobalRoot: "C:/npm" },
        watch: false,
        log: silentLog,
    });
    t.after(() => catalog.stop());
    await catalog.refresh();
    const ids = catalog.getSnapshot().agents.map((agent) => agent.id);
    assert.deepEqual(ids, [...AGENT_CATALOG_ORDER]);
});

// --- kimi -------------------------------------------------------------------

/** Shape of ~/.kimi-code/config.toml, with two providers and one key only. */
const KIMI_CONFIG = `
default_model = "kimi-code/k3" # the configured model
default_thinking = true

[providers."managed:kimi-code"]
type = "kimi"
base_url = "https://api.kimi.com/coding/v1"
api_key = "SECRET-kimi-api-key"

[providers."managed:kimi-code".oauth]
storage = "file"
key = "SECRET-kimi-oauth-key"

[providers.nan]
type = "openai"
base_url = "https://api.nan.builders/v1"

[models."kimi-code/k3"]
provider = "managed:kimi-code"
model = "k3"
display_name = "K3"
support_efforts = [ "low", "high", "max" ]

[models."kimi-code/kimi-for-coding"]
provider = "managed:kimi-code"
model = "kimi-for-coding"
display_name = "K2.7 Coding"

[models."nan/deepseek-v4-flash"]
provider = "nan"
model = "deepseek-v4-flash"
display_name = "DeepSeek V4.1 Flash (nan)"
`.trim();

test("kimi reads its configured providers, models and efforts without exposing keys", async () => {
    const readText = fakeReadText({ "C:/home/.kimi-code/config.toml": KIMI_CONFIG });
    const adapter = createKimiAdapter({
        readText,
        configPath: "C:/home/.kimi-code/config.toml",
        log: silentLog,
    });

    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => [model.id, model.provider, model.label]), [
        ["kimi-code/k3", "managed:kimi-code", "K3"],
        ["kimi-code/kimi-for-coding", "managed:kimi-code", "K2.7 Coding"],
        ["nan/deepseek-v4-flash", "nan", "DeepSeek V4.1 Flash (nan)"],
    ]);
    assert.deepEqual(models.map((model) => model.efforts), [
        ["low", "high", "max"],
        [],
        [],
    ]);

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [
        { id: "managed:kimi-code", label: "Kimi", keyActive: true },
        { id: "nan", label: "nan", keyActive: false },
    ]);

    const serialized = JSON.stringify({ models, auth });
    assert.ok(!serialized.includes("SECRET"));
    // The configured default is available to callers without inventing models.
    assert.equal(parseKimiConfig(KIMI_CONFIG).defaultModel, "kimi-code/k3");
});

test("kimi answers empty data when the config file is absent", async () => {
    const adapter = createKimiAdapter({
        readText: fakeReadText({}),
        configPath: "C:/nohome/.kimi-code/config.toml",
        log: silentLog,
    });
    assert.deepEqual((await adapter.readModels()).models, []);
    assert.deepEqual((await adapter.readAuth()).providers, []);
});

// --- mcode ------------------------------------------------------------------

/** Shape of ~/.minimax/config.yaml, including a disabled custom provider. */
const MCODE_CONFIG = `
logLevel: info
provider:
  minimax:
    name: MiniMax
    models:
      MiniMax-M3.1-Flash:
        name: M3.1-Flash
        limit:
          context: 512000
        thinking:
          effortOptions:
            - low
            - medium
            - high
          defaultEffort: high
      MiniMax-M4:
        name: M4
    options:
      apiKey: "SECRET-mc-key"
      baseURL: https://agent.minimax.io/mavis/api/v1/llm/v1
defaultModel: custom_provider:nan/glm5.3
custom_provider:
  nan:
    name: nan
    kind: custom
    enabled: true
    options:
      apiKey: SECRET-mc-custom-key
      authMode: api-key
    models:
      glm5.3:
        reasoning: true
        thinking:
          effortOptions:
            - default
            - max
      glm5.3-flash:
        reasoning: true
  off:
    name: off
    enabled: false
    options:
      apiKey: SECRET-off-key
    models:
      dead-model:
        reasoning: true
notes: |
  block scalars are ignored by the reader
  even when they contain "key: value" text
`.trim();

test("mcode reads built-in and custom providers from config.yaml without exposing keys", async () => {
    const readText = fakeReadText({ "C:/home/.minimax/config.yaml": MCODE_CONFIG });
    const adapter = createMcAdapter({
        readText,
        configPath: "C:/home/.minimax/config.yaml",
        authPaths: ["C:/home/.minimax/auth/prod/en/mcode-public/auth.json"],
        exists: async (path) => path.endsWith("auth.json"),
        log: silentLog,
    });

    const { models } = await adapter.readModels();
    assert.deepEqual(models.map((model) => [model.id, model.provider, model.label]), [
        ["minimax/MiniMax-M3.1-Flash", "minimax", "M3.1-Flash"],
        ["minimax/MiniMax-M4", "minimax", "M4"],
        ["custom_provider:nan/glm5.3", "custom_provider:nan", "glm5.3"],
        ["custom_provider:nan/glm5.3-flash", "custom_provider:nan", "glm5.3-flash"],
    ]);
    assert.deepEqual(models.map((model) => model.efforts), [
        ["low", "medium", "high"],
        [],
        ["default", "max"],
        [],
    ]);

    const auth = await adapter.readAuth();
    assert.deepEqual(auth.providers, [
        { id: "minimax", label: "MiniMax", keyActive: true },
        { id: "custom_provider:nan", label: "nan", keyActive: true },
    ]);
    // A disabled custom provider contributes neither a provider nor models.
    assert.ok(!models.some((model) => model.provider === "custom_provider:off"));

    const serialized = JSON.stringify({ models, auth });
    assert.ok(!serialized.includes("SECRET"));
    assert.deepEqual(parseMcConfig(MCODE_CONFIG).providers.map((provider) => provider.id), [
        "minimax",
        "custom_provider:nan",
    ]);
});

test("mcode treats the login store as the built-in provider credential", async () => {
    const config = MCODE_CONFIG.replace('    apiKey: "SECRET-mc-key"\n', "");
    const readText = fakeReadText({ "C:/home/.minimax/config.yaml": config });
    const loggedIn = createMcAdapter({
        readText,
        configPath: "C:/home/.minimax/config.yaml",
        authPaths: ["C:/home/.minimax/auth/prod/en/mcode-public/auth.json"],
        exists: async () => true,
        log: silentLog,
    });
    const loggedOut = createMcAdapter({
        readText,
        configPath: "C:/home/.minimax/config.yaml",
        authPaths: ["C:/home/.minimax/auth/prod/en/mcode-public/auth.json"],
        exists: async () => false,
        log: silentLog,
    });

    const on = await loggedIn.readAuth();
    assert.equal(on.providers.find((provider) => provider.id === "minimax").keyActive, true);
    const off = await loggedOut.readAuth();
    assert.equal(off.providers.find((provider) => provider.id === "minimax").keyActive, false);
});

test("mcode answers empty data when the config file is absent", async () => {
    const adapter = createMcAdapter({
        readText: fakeReadText({}),
        configPath: "C:/nohome/.minimax/config.yaml",
        log: silentLog,
    });
    assert.deepEqual((await adapter.readModels()).models, []);
    assert.deepEqual((await adapter.readAuth()).providers, []);
});
