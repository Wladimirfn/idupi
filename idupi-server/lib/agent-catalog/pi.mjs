// ============================================================================
// idupi-server/lib/agent-catalog/pi.mjs
//
// Pi CLI catalog adapter.
//
// Probes:
//   pi --list-models
//     -> fixed columns: provider, model, context, max-out, thinking, images.
//        `thinking` is the per-model capability that decides whether the
//        `--thinking` levels are offered.
//   pi auth check --provider <id> --json
//     -> `{ status: "ready" | "not_ready", provider, authType? }`. Only the
//        boolean `status === "ready"` is used; authType and any credential
//        material are ignored.
//
// The `--thinking` enum is the CLI contract:
//   off, minimal, low, medium, high, xhigh, max
// A model with `thinking: no` reports an empty effort list.
//
// Pi credentials live in ~/.pi/agent/auth.json; this module only watches that
// path by mtime and never opens it.
// ============================================================================
import { PROBE_TIMEOUT_MS } from "./probe.mjs";

export const PI_THINKING_LEVELS = Object.freeze([
    "off",
    "minimal",
    "low",
    "medium",
    "high",
    "xhigh",
    "max",
]);

const ROW = /^(\S+)\s+(.+?)\s+(\S+)\s+(\S+)\s+(yes|no)\s+(yes|no)\s*$/;
const AUTH_CONCURRENCY = 4;

function parseRows(text) {
    const rows = [];
    for (const raw of String(text ?? "").split(/\r?\n/)) {
        const line = raw.trim();
        if (line.length === 0) continue;
        if (/^provider\s+model\b/i.test(line)) continue;
        const match = line.match(ROW);
        if (!match) continue;
        rows.push({
            provider: match[1],
            model: match[2].trim(),
            thinking: match[5] === "yes",
        });
    }
    return rows;
}

function selector(provider, model) {
    if (model.startsWith(provider + "/")) return model;
    return provider + "/" + model;
}

function tryJson(text) {
    const raw = String(text ?? "").trim();
    if (raw.length === 0) return null;
    try {
        return JSON.parse(raw);
    } catch {
        return null;
    }
}

async function mapWithLimit(values, limit, worker) {
    const results = new Array(values.length);
    let index = 0;
    async function runOne() {
        for (;;) {
            const current = index;
            index += 1;
            if (current >= values.length) return;
            results[current] = await worker(values[current]);
        }
    }
    const runners = Array.from({ length: Math.min(limit, values.length) }, () => runOne());
    await Promise.all(runners);
    return results;
}

/**
 * @param {{
 *   run: (args: string[], options?: object) => Promise<{ code?: number, stdout?: string, spawnError?: boolean }>,
 *   modelsStorePath: string,
 *   modelsJsonPath: string,
 *   authPath: string,
 *   log?: object,
 * }} options
 */
export function createPiAdapter({
    run,
    modelsStorePath,
    modelsJsonPath,
    authPath,
    log = console,
} = {}) {
    if (typeof run !== "function") throw new Error("pi run is required");

    async function readModels() {
        const result = await run(["--list-models"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (result?.spawnError) {
            const err = new Error("pi CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        if (result?.code !== 0) {
            const err = new Error("pi --list-models failed");
            err.code = "MODELS_PROBE_FAILED";
            throw err;
        }

        const models = [];
        const seen = new Set();
        for (const row of parseRows(result.stdout)) {
            const id = selector(row.provider, row.model);
            if (seen.has(id)) continue;
            seen.add(id);
            models.push({
                id,
                provider: row.provider,
                label: row.model,
                efforts: row.thinking ? [...PI_THINKING_LEVELS] : [],
            });
        }
        return { models };
    }

    async function readAuth({ models = [] } = {}) {
        const providers = [];
        const seen = new Set();
        for (const model of Array.isArray(models) ? models : []) {
            if (!model || typeof model.provider !== "string") continue;
            if (model.provider.length === 0 || seen.has(model.provider)) continue;
            seen.add(model.provider);
            providers.push(model.provider);
        }
        if (providers.length === 0) return { providers: [] };

        const results = await mapWithLimit(providers, AUTH_CONCURRENCY, async (provider) => {
            const result = await run(
                ["auth", "check", "--provider", provider, "--json"],
                { timeoutMs: PROBE_TIMEOUT_MS },
            );
            if (result?.spawnError) {
                const err = new Error("pi CLI not found");
                err.code = "ENOENT";
                throw err;
            }
            const parsed = tryJson(result?.stdout);
            return {
                id: provider,
                label: provider,
                keyActive: parsed?.status === "ready",
            };
        });

        return { providers: results };
    }

    return {
        id: "pi",
        label: "Pi",
        // readAuth enumerates providers from the model list.
        authNeedsModels: true,
        watchPaths: [
            { path: modelsStorePath, kind: "models" },
            { path: modelsJsonPath, kind: "models" },
            { path: authPath, kind: "auth" },
        ],
        readModels,
        readAuth,
    };
}
