// ============================================================================
// idupi-server/lib/agent-catalog/claude.mjs
//
// Claude Code catalog adapter.
//
// Probes (read-only, no auth files):
//   claude auth status   -> JSON; only `loggedIn` is read, nothing is kept.
//   claude --help        -> the `--effort <level>` value list.
//   ~/.claude/settings.json -> the explicitly configured model (not auth).
//
// Models are the shared app-settings static contract list plus the model the
// owner configured on this PC. The alias resolution mirrors what the CLI does
// with `"model": "sonnet"` in settings.json.
//
// Privacy: the status output can contain an email/org id; this module parses
// the JSON and returns only booleans and the provider label. It never logs or
// returns the raw output.
// ============================================================================

import { CLAUDE_MODELS } from "../app-settings-store.mjs";
import { PROBE_TIMEOUT_MS } from "./probe.mjs";

/** Fallback when `claude --help` cannot be read; kept in sync with the CLI. */
export const CLAUDE_EFFORT_FALLBACK = Object.freeze(["low", "medium", "high", "xhigh", "max"]);

const CLAUDE_MODEL_ALIASES = Object.freeze({
    opus: "claude-opus-5-5",
    sonnet: "claude-sonnet-5-5",
    haiku: "claude-haiku-5-5",
});

function extractJson(text) {
    const raw = String(text ?? "").trim();
    if (raw.length === 0) return null;
    const start = raw.indexOf("{");
    const end = raw.lastIndexOf("}");
    if (start < 0 || end <= start) return null;
    try {
        return JSON.parse(raw.slice(start, end + 1));
    } catch {
        return null;
    }
}

/** Parses the `--effort <level>` enum out of `claude --help`. */
export function parseClaudeEfforts(helpText) {
    const text = String(helpText ?? "");
    const match = text.match(/--effort\s+<level>[\s\S]{0,300}?\(([^)]+)\)/);
    if (!match) return [];
    const values = match[1]
        .split(/[,|]/)
        .map((value) => value.trim())
        .filter((value) => /^[a-z][a-z0-9_-]*$/i.test(value));
    return [...new Set(values)];
}

function modelIdFromSettings(configured) {
    if (typeof configured !== "string") return "";
    const value = configured.trim();
    if (value.length === 0) return "";
    return CLAUDE_MODEL_ALIASES[value] || value;
}

/**
 * @param {{
 *   run: (args: string[], options?: object) => Promise<{ code?: number, stdout?: string, spawnError?: boolean }>,
 *   readText: (path: string) => Promise<string>,
 *   settingsPath: string,
 *   credentialsPath?: string,
 *   staticModels?: string[],
 *   log?: object,
 * }} options
 */
export function createClaudeAdapter({
    run,
    readText,
    settingsPath,
    credentialsPath = "",
    staticModels = CLAUDE_MODELS,
    log = console,
} = {}) {
    if (typeof run !== "function") throw new Error("claude run is required");
    if (typeof readText !== "function") throw new Error("claude readText is required");

    async function readModels() {
        const models = [];
        const seen = new Set();
        for (const id of Array.isArray(staticModels) ? staticModels : []) {
            if (typeof id !== "string" || id.length === 0 || seen.has(id)) continue;
            seen.add(id);
            models.push({ id, provider: "anthropic", label: id, efforts: [] });
        }

        try {
            const raw = await readText(settingsPath);
            const parsed = JSON.parse(raw);
            const configured = modelIdFromSettings(parsed?.model);
            if (configured.length > 0 && !seen.has(configured)) {
                seen.add(configured);
                models.unshift({
                    id: configured,
                    provider: "anthropic",
                    label: configured,
                    efforts: [],
                });
            }
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] claude settings read failed kind=" + (err.code || "unknown"));
            }
        }

        return { models };
    }

    async function readAuth() {
        const status = await run(["auth", "status"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (status?.spawnError) {
            const err = new Error("claude CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        if (status?.code !== 0) {
            const err = new Error("claude auth status failed");
            err.code = "AUTH_PROBE_FAILED";
            throw err;
        }
        const parsed = extractJson(status.stdout);
        if (!parsed) {
            const err = new Error("claude auth status returned no JSON");
            err.code = "AUTH_PROBE_MALFORMED";
            throw err;
        }

        let defaultEfforts = [...CLAUDE_EFFORT_FALLBACK];
        try {
            const help = await run(["--help"], { timeoutMs: PROBE_TIMEOUT_MS });
            if (help?.code === 0) {
                const parsedEfforts = parseClaudeEfforts(help.stdout);
                if (parsedEfforts.length > 0) defaultEfforts = parsedEfforts;
            }
        } catch {
            // The fallback enum is the documented CLI contract.
        }

        return {
            providers: [{
                id: "anthropic",
                label: "Anthropic",
                keyActive: parsed.loggedIn === true,
            }],
            defaultEfforts,
        };
    }

    return {
        id: "claude",
        label: "Claude Code",
        watchPaths: [
            { path: settingsPath, kind: "models" },
            ...(credentialsPath ? [{ path: credentialsPath, kind: "auth" }] : []),
        ],
        readModels,
        readAuth,
    };
}
