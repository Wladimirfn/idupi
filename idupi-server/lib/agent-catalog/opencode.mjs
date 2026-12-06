// ============================================================================
// idupi-server/lib/agent-catalog/opencode.mjs
//
// OpenCode v2 catalog adapter.
//
// Probes:
//   opencode auth list --format json
//     -> `[{ id, name, connections: [...] }]`. Only `id` and `name` are read;
//        connection labels/ids and any credential material are discarded and
//        never logged.
//   opencode models
//     -> one `provider/model` line per model.
//   ~/.cache/opencode/models.json
//     -> `reasoning_options` per model; an entry of type "effort" carries the
//        exact per-model effort values (`values: [...]`).
//
// Auth files are only ever watched by mtime; this module never opens
// ~/.local/share/opencode/auth.json.
// ============================================================================
import { PROBE_TIMEOUT_MS } from "./probe.mjs";

function lineModels(text) {
    return String(text ?? "")
        .split(/\r?\n/)
        .map((line) => line.trim())
        .filter((line) => line.length > 0
            && !line.startsWith("Notice:")
            && !line.startsWith("Error")
            && !line.startsWith("opencode models"));
}

function effortValues(modelEntry) {
    const options = modelEntry?.reasoning_options;
    if (!Array.isArray(options)) return [];
    const values = [];
    for (const option of options) {
        if (!option || option.type !== "effort" || !Array.isArray(option.values)) continue;
        for (const value of option.values) {
            if (typeof value !== "string") continue;
            const text = value.trim();
            if (text.length > 0 && !values.includes(text)) values.push(text);
        }
    }
    return values;
}

function extractJson(text) {
    const raw = String(text ?? "").trim();
    if (raw.length === 0) return null;
    try {
        return JSON.parse(raw);
    } catch {
        const start = raw.indexOf("[");
        const end = raw.lastIndexOf("]");
        if (start < 0 || end <= start) return null;
        try {
            return JSON.parse(raw.slice(start, end + 1));
        } catch {
            return null;
        }
    }
}

/**
 * @param {{
 *   run: (args: string[], options?: object) => Promise<{ code?: number, stdout?: string, spawnError?: boolean }>,
 *   readText: (path: string) => Promise<string>,
 *   authCachePath: string,
 *   modelsCachePath: string,
 *   log?: object,
 * }} options
 */
export function createOpenCodeAdapter({
    run,
    readText,
    authCachePath,
    modelsCachePath,
    log = console,
} = {}) {
    if (typeof run !== "function") throw new Error("opencode run is required");
    if (typeof readText !== "function") throw new Error("opencode readText is required");

    async function readModels() {
        const result = await run(["models"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (result?.spawnError) {
            const err = new Error("opencode CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        if (result?.code !== 0) {
            const err = new Error("opencode models failed");
            err.code = "MODELS_PROBE_FAILED";
            throw err;
        }

        let modelsCache = null;
        try {
            modelsCache = JSON.parse(await readText(modelsCachePath));
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] opencode models cache read failed kind=" + (err.code || "unknown"));
            }
        }

        const models = [];
        const seen = new Set();
        for (const line of lineModels(result.stdout)) {
            const slash = line.indexOf("/");
            if (slash <= 0 || slash === line.length - 1) continue;
            if (seen.has(line)) continue;
            seen.add(line);
            const provider = line.slice(0, slash);
            const label = line.slice(slash + 1);
            const entry = modelsCache?.[provider]?.models?.[line]
                ?? modelsCache?.[provider]?.models?.[label];
            models.push({
                id: line,
                provider,
                label,
                efforts: effortValues(entry),
            });
        }

        return { models };
    }

    async function readAuth() {
        const result = await run(["auth", "list", "--format", "json"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (result?.spawnError) {
            const err = new Error("opencode CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        if (result?.code !== 0) {
            const err = new Error("opencode auth list failed");
            err.code = "AUTH_PROBE_FAILED";
            throw err;
        }
        const parsed = extractJson(result.stdout);
        if (!Array.isArray(parsed)) {
            const err = new Error("opencode auth list returned no JSON array");
            err.code = "AUTH_PROBE_MALFORMED";
            throw err;
        }

        const providers = [];
        const seen = new Set();
        for (const entry of parsed) {
            if (!entry || typeof entry.id !== "string") continue;
            const id = entry.id.trim();
            if (id.length === 0 || seen.has(id)) continue;
            seen.add(id);
            providers.push({
                id,
                label: typeof entry.name === "string" && entry.name.trim().length > 0
                    ? entry.name.trim()
                    : id,
                keyActive: true,
            });
        }
        return { providers };
    }

    return {
        id: "opencode",
        label: "OpenCode",
        watchPaths: [
            { path: authCachePath, kind: "auth" },
            { path: modelsCachePath, kind: "models" },
        ],
        readModels,
        readAuth,
    };
}
