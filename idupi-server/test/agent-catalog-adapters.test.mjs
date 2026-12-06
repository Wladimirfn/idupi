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
