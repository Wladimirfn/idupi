// ============================================================================
// idupi-server/lib/agent-catalog/codex.mjs
//
// Codex catalog adapter.
//
// Codex has no model-list command, so the catalog is CONFIGURED-ONLY:
//   ~/.codex/config.toml
//     model = "gpt-..."
//     model_reasoning_effort = "high"
//   codex login status
//     -> "Logged in using ChatGPT" / "Not logged in".
//
// Only the configured model is exposed, and its effort list is exactly the
// configured effort (no invented enum). Auth files are watched by mtime only;
// this module never opens ~/.codex/auth.json.
// ============================================================================
import { PROBE_TIMEOUT_MS } from "./probe.mjs";

function tomlString(text, key) {
    const pattern = new RegExp(`^${key}\\s*=\\s*["']([^"']+)["']`, "m");
    const match = String(text ?? "").match(pattern);
    if (!match) return "";
    return match[1].trim();
}

/**
 * @param {{
 *   run: (args: string[], options?: object) => Promise<{ code?: number, stdout?: string, spawnError?: boolean }>,
 *   readText: (path: string) => Promise<string>,
 *   configPath: string,
 *   authPath: string,
 *   log?: object,
 * }} options
 */
export function createCodexAdapter({
    run,
    readText,
    configPath,
    authPath,
    log = console,
} = {}) {
    if (typeof run !== "function") throw new Error("codex run is required");
    if (typeof readText !== "function") throw new Error("codex readText is required");

    async function readModels() {
        let config = "";
        try {
            config = await readText(configPath);
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] codex config read failed kind=" + (err.code || "unknown"));
            }
            return { models: [] };
        }

        const model = tomlString(config, "model");
        if (model.length === 0) return { models: [] };
        const effort = tomlString(config, "model_reasoning_effort");
        return {
            models: [{
                id: model,
                provider: "openai",
                label: model,
                efforts: effort.length > 0 ? [effort] : [],
            }],
        };
    }

    async function readAuth() {
        const result = await run(["login", "status"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (result?.spawnError) {
            const err = new Error("codex CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        // codex prints the login state on stderr.
        const output = `${result?.stdout ?? ""}
${result?.stderr ?? ""}`;
        if (result?.code !== 0 && output.trim().length === 0) {
            const err = new Error("codex login status failed");
            err.code = "AUTH_PROBE_FAILED";
            throw err;
        }
        const keyActive = /logged in/i.test(output) && !/not logged in/i.test(output);
        return {
            providers: [{ id: "openai", label: "OpenAI", keyActive }],
        };
    }

    return {
        id: "codex",
        label: "Codex",
        watchPaths: [
            { path: configPath, kind: "models" },
            { path: authPath, kind: "auth" },
        ],
        readModels,
        readAuth,
    };
}
