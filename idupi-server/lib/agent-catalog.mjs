// ============================================================================
// idupi-server/lib/agent-catalog.mjs
//
// Per-agent provider/model/effort catalog for the shared app settings.
//
// Every terminal agent (claude, opencode, pi, codex, gemini, qwen, cmdc, kimi,
// mcode) has a small adapter under lib/agent-catalog/ that answers two
// questions with CLI probes and plain config files:
//
//   readModels(ctx) -> { models: [{ id, provider, label, efforts[] }] }
//   readAuth(ctx)   -> { providers: [{ id, label, keyActive }], defaultEfforts? }
//
// This service merges them, filters models to providers whose key is active,
// caches the result with stale-while-revalidate TTLs, watches the backing
// files by MTIME ONLY (never their contents for auth), and publishes a
// monotonically increasing `catalogRevision` to subscribers.
//
// Privacy contract:
//   - adapter output never carries credentials, emails, org ids or raw auth
//     file content; only provider ids, labels and booleans reach this layer;
//   - log lines carry counts/kinds only, never provider or model names.
//
// The service is fully injectable: tests pass fake adapters, fake clocks and
// fake watchers. No real CLI or file is touched by the unit tests.
// ============================================================================

import {
    watchFile as nodeWatchFile,
    unwatchFile as nodeUnwatchFile,
    existsSync as nodeExistsSync,
} from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

import { createClaudeAdapter } from "./agent-catalog/claude.mjs";
import { createOpenCodeAdapter } from "./agent-catalog/opencode.mjs";
import { createPiAdapter } from "./agent-catalog/pi.mjs";
import { createCodexAdapter } from "./agent-catalog/codex.mjs";
import { createGeminiAdapter } from "./agent-catalog/gemini.mjs";
import { createQwenAdapter } from "./agent-catalog/qwen.mjs";
import { createCmdcAdapter } from "./agent-catalog/cmdc.mjs";
import { createKimiAdapter } from "./agent-catalog/kimi.mjs";
import { createMcAdapter } from "./agent-catalog/mcode.mjs";

/** Models are cheap to list (cached CLI call); auth flips far less often. */
export const AGENT_CATALOG_TTL_MS = Object.freeze({
    models: 60_000,
    auth: 300_000,
});

/** Debounce for file-change invalidations: editors write in bursts. */
export const AGENT_CATALOG_WATCH_DEBOUNCE_MS = 250;

/** Poll interval for the mtime watchers (fs.watchFile). */
export const AGENT_CATALOG_WATCH_INTERVAL_MS = 2_000;

/**
 * Catalog order is the catalog contract: the settings UI and the tests both
 * read entries in this order. Every adapter is optional; an unknown id is
 * rejected by the routes.
 */
export const AGENT_CATALOG_ORDER = Object.freeze([
    "claude",
    "opencode",
    "pi",
    "codex",
    "gemini",
    "qwen",
    "cmdc",
    "kimi",
    "mcode",
]);

function positiveNumber(value, fallback) {
    return Number.isFinite(value) && value > 0 ? value : fallback;
}

function uniqueStrings(values) {
    const out = [];
    for (const value of Array.isArray(values) ? values : []) {
        if (typeof value !== "string") continue;
        const text = value.trim();
        if (text.length === 0 || out.includes(text)) continue;
        out.push(text);
    }
    return out;
}

function copyProvider(provider) {
    return {
        id: provider.id,
        label: provider.label,
        keyActive: provider.keyActive === true,
    };
}

function copyModel(model) {
    return {
        id: model.id,
        provider: model.provider,
        label: model.label,
        efforts: [...model.efforts],
    };
}

function sanitizeProviders(raw) {
    const out = [];
    const seen = new Map();
    for (const provider of Array.isArray(raw) ? raw : []) {
        if (!provider || typeof provider.id !== "string") continue;
        const id = provider.id.trim();
        if (id.length === 0) continue;
        const entry = {
            id,
            label: typeof provider.label === "string" && provider.label.trim().length > 0
                ? provider.label.trim()
                : id,
            keyActive: provider.keyActive === true,
        };
        if (seen.has(id)) {
            // Duplicate provider rows from a CLI must not lose an active key.
            const existing = seen.get(id);
            existing.keyActive = existing.keyActive || entry.keyActive;
            continue;
        }
        seen.set(id, entry);
        out.push(entry);
    }
    return out;
}

function sanitizeModels(raw) {
    const out = [];
    const seen = new Set();
    for (const model of Array.isArray(raw) ? raw : []) {
        if (!model || typeof model.id !== "string") continue;
        const id = model.id.trim();
        const provider = typeof model.provider === "string" ? model.provider.trim() : "";
        if (id.length === 0 || provider.length === 0 || seen.has(id)) continue;
        seen.add(id);
        out.push({
            id,
            provider,
            label: typeof model.label === "string" && model.label.trim().length > 0
                ? model.label.trim()
                : id,
            efforts: uniqueStrings(model.efforts),
        });
    }
    return out;
}

/**
 * @param {{
 *   adapters: Array<{
 *     id: string,
 *     label?: string,
 *     readModels: Function,
 *     readAuth: Function,
 *     watchPaths?: Array<{ path: string, kind: "models"|"auth" }>,
 *   }>,
 *   now?: () => number,
 *   log?: { info?: Function, warn?: Function },
 *   ttlMs?: { models?: number, auth?: number },
 *   watch?: boolean,
 *   watchFile?: Function,
 *   unwatchFile?: Function,
 *   debounceMs?: number,
 *   watchIntervalMs?: number,
 *   isAgentAvailable?: (id: string) => boolean,
 * }} [options]
 */
export function createAgentCatalog({
    adapters = [],
    now = () => Date.now(),
    log = console,
    ttlMs = {},
    watch = true,
    watchFile = nodeWatchFile,
    unwatchFile = nodeUnwatchFile,
    debounceMs = AGENT_CATALOG_WATCH_DEBOUNCE_MS,
    watchIntervalMs = AGENT_CATALOG_WATCH_INTERVAL_MS,
    isAgentAvailable = () => true,
} = {}) {
    const modelsTtlMs = positiveNumber(ttlMs.models, AGENT_CATALOG_TTL_MS.models);
    const authTtlMs = positiveNumber(ttlMs.auth, AGENT_CATALOG_TTL_MS.auth);

    /** @type {Map<string, object>} */
    const entries = new Map();
    for (const adapter of Array.isArray(adapters) ? adapters : []) {
        if (!adapter || typeof adapter.id !== "string" || adapter.id.length === 0) continue;
        entries.set(adapter.id, {
            adapter,
            id: adapter.id,
            label: typeof adapter.label === "string" && adapter.label.length > 0
                ? adapter.label
                : adapter.id,
            models: [],
            providers: [],
            modelsAt: 0,
            authAt: 0,
            modelsOk: false,
            authOk: false,
            modelsAttempted: false,
            authAttempted: false,
            modelsDirty: false,
            authDirty: false,
            modelsDefaultEfforts: [],
            authDefaultEfforts: [],
        });
    }

    let revision = 0;
    let lastFingerprint = "";
    let stopped = false;
    const listeners = new Set();
    const inflight = new Map();
    const debounceTimers = new Map();
    const watchHandles = [];

    function emit() {
        if (listeners.size === 0) return;
        const body = buildSnapshot();
        for (const listener of [...listeners]) {
            try {
                listener(body);
            } catch {
                // A dead subscriber never breaks a catalog refresh.
            }
        }
    }

    function effectiveModels(entry) {
        const active = new Set(
            entry.providers.filter((provider) => provider.keyActive).map((provider) => provider.id),
        );
        const fallbackEfforts = entry.authDefaultEfforts.length > 0
            ? entry.authDefaultEfforts
            : entry.modelsDefaultEfforts;
        return entry.models
            .filter((model) => active.has(model.provider))
            .map((model) => ({
                ...model,
                efforts: model.efforts.length > 0 ? [...model.efforts] : [...fallbackEfforts],
            }));
    }

    function fingerprint() {
        return JSON.stringify([...entries.values()].map((entry) => ({
            id: entry.id,
            providers: entry.providers
                .map((provider) => [provider.id, provider.keyActive === true])
                .sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0)),
            models: effectiveModels(entry)
                .map((model) => [model.id, model.provider, model.efforts])
                .sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0)),
        })));
    }

    function publishIfChanged() {
        if (stopped) return;
        // The models and auth probes finish in either order. Publishing the
        // half-finished state would bump the revision twice on the first load
        // (providers before models, then models). Wait until both resources of
        // every entry have completed at least one attempt.
        for (const entry of entries.values()) {
            if (entry.modelsAttempted !== entry.authAttempted) return;
            if (inflight.has(`${entry.id}:models`) || inflight.has(`${entry.id}:auth`)) return;
        }
        const next = fingerprint();
        if (next === lastFingerprint) return;
        lastFingerprint = next;
        revision += 1;
        let providerCount = 0;
        let modelCount = 0;
        for (const entry of entries.values()) {
            providerCount += entry.providers.length;
            modelCount += effectiveModels(entry).length;
        }
        log?.info?.(
            `[agent-catalog] refreshed revision=${revision} agents=${entries.size}` +
            ` providers=${providerCount} models=${modelCount}`,
        );
        emit();
    }

    function isStale(at, ttlMs) {
        return at <= 0 || now() - at >= ttlMs;
    }

    /** Live install state, false when the registry probe failed or threw. */
    function agentAvailable(agentId) {
        try {
            return isAgentAvailable(agentId) === true;
        } catch {
            return false;
        }
    }

    function statusFor(entry) {
        // An agent whose CLI is not on this PC reports that instead of a
        // probe error: there is nothing to probe until it is installed.
        if (!agentAvailable(entry.id)) return "not_installed";
        if (entry.modelsOk && entry.authOk) return "ok";
        // A probe failed but the last good data is still being served.
        if (entry.models.length > 0 || entry.providers.length > 0) return "degraded";
        const loading = inflight.has(`${entry.id}:models`) || inflight.has(`${entry.id}:auth`);
        if (loading) return "loading";
        if (entry.modelsAttempted && entry.authAttempted) return "error";
        return "loading";
    }

    function entryBody(entry) {
        const latest = Math.max(entry.modelsAt, entry.authAt);
        return {
            id: entry.id,
            label: entry.label,
            available: agentAvailable(entry.id),
            status: statusFor(entry),
            stale: !entry.modelsOk || !entry.authOk
                || isStale(entry.modelsAt, modelsTtlMs)
                || isStale(entry.authAt, authTtlMs),
            refreshedAt: latest > 0 ? new Date(latest).toISOString() : null,
            providers: entry.providers.map(copyProvider),
            models: effectiveModels(entry).map(copyModel),
        };
    }

    function buildSnapshot() {
        return {
            catalogRevision: revision,
            agents: [...entries.values()].map(entryBody),
        };
    }

    function reportFailure(entry, kind, err) {
        const code = err && (err.code || err.name) ? (err.code || err.name) : "unknown";
        log?.warn?.(`[agent-catalog] ${entry.id} ${kind} probe failed kind=${String(code)}`);
    }

    function scheduleResource(entry, kind) {
        if (stopped) return;
        const key = `${entry.id}:${kind}`;
        if (inflight.has(key)) return;
        void refreshResource(entry, kind);
    }

    /**
     * One probe per (agent, resource) at a time. A watcher event that arrives
     * while a probe is running marks the resource dirty; when the probe ends,
     * one follow-up run observes the new files.
     */
    function refreshResource(entry, kind) {
        const key = `${entry.id}:${kind}`;
        const current = inflight.get(key);
        if (current) return current;

        const isModels = kind === "models";
        if (isModels) entry.modelsAttempted = true;
        else entry.authAttempted = true;

        const promise = (async () => {
            try {
                if (isModels) {
                    const result = await entry.adapter.readModels({
                        models: entry.models,
                        providers: entry.providers,
                    });
                    entry.models = sanitizeModels(result?.models);
                    entry.modelsDefaultEfforts = uniqueStrings(result?.defaultEfforts);
                    entry.modelsOk = true;
                    entry.modelsAt = now();
                    if (entry.adapter.authNeedsModels && !stopped) {
                        // The auth probe enumerates providers from the model
                        // list; re-check it against the fresh models.
                        entry.authAt = 0;
                        queueMicrotask(() => scheduleResource(entry, "auth"));
                    }
                } else {
                    if (entry.adapter.authNeedsModels) {
                        // Wait for a running models probe so auth sees the
                        // provider list instead of an empty one.
                        const pendingModels = inflight.get(`${entry.id}:models`);
                        if (pendingModels) await pendingModels;
                    }
                    const result = await entry.adapter.readAuth({
                        models: entry.models,
                        providers: entry.providers,
                    });
                    entry.providers = sanitizeProviders(result?.providers);
                    entry.authDefaultEfforts = uniqueStrings(result?.defaultEfforts);
                    entry.authOk = true;
                    entry.authAt = now();
                }
            } catch (err) {
                if (isModels) entry.modelsOk = false;
                else entry.authOk = false;
                reportFailure(entry, kind, err);
            } finally {
                inflight.delete(key);
            }

            const dirty = isModels ? entry.modelsDirty : entry.authDirty;
            if (isModels) entry.modelsDirty = false;
            else entry.authDirty = false;
            if (dirty && !stopped) {
                // The probe may have read the file before the change landed.
                queueMicrotask(() => scheduleResource(entry, kind));
            }
            publishIfChanged();
        })();

        inflight.set(key, promise);
        return promise;
    }

    function maybeRefresh(entry) {
        if (stopped) return;
        // No CLI on the PC means no probe: keep the entry cheap and honest.
        if (!agentAvailable(entry.id)) return;
        if (!entry.modelsOk || isStale(entry.modelsAt, modelsTtlMs)) scheduleResource(entry, "models");
        if (!entry.authOk || isStale(entry.authAt, authTtlMs)) scheduleResource(entry, "auth");
    }

    function getAgent(agentId) {
        const entry = entries.get(String(agentId ?? ""));
        if (!entry) return null;
        maybeRefresh(entry);
        return entryBody(entry);
    }

    function getSnapshot() {
        for (const entry of entries.values()) maybeRefresh(entry);
        return buildSnapshot();
    }

    function getRevision() {
        return revision;
    }

    async function refresh({ agentId } = {}) {
        const selected = agentId === undefined
            ? [...entries.values()]
            : [...entries.values()].filter((entry) => entry.id === agentId);
        await Promise.all(selected.flatMap((entry) => [
            refreshResource(entry, "models"),
            refreshResource(entry, "auth"),
        ]));
        return buildSnapshot();
    }

    // --- file watchers (mtime only) --------------------------------------
    function markChanged(entry, kind) {
        if (stopped) return;
        const key = `${entry.id}:${kind}`;
        if (debounceTimers.has(key)) clearTimeout(debounceTimers.get(key));
        const timer = setTimeout(() => {
            debounceTimers.delete(key);
            if (stopped) return;
            const inFlight = inflight.has(key);
            if (kind === "models") {
                entry.modelsAt = 0;
                entry.modelsDirty = inFlight;
            } else {
                entry.authAt = 0;
                entry.authDirty = inFlight;
            }
            scheduleResource(entry, kind);
        }, debounceMs);
        timer.unref?.();
        debounceTimers.set(key, timer);
    }

    function armWatcher(entry, kind, path) {
        if (typeof path !== "string" || path.length === 0 || typeof watchFile !== "function") return;
        let lastMtime = null;
        const listener = (current) => {
            const mtime = Number(current?.mtimeMs);
            const value = Number.isFinite(mtime) ? mtime : 0;
            if (lastMtime !== null && value === lastMtime) return;
            lastMtime = value;
            markChanged(entry, kind);
        };
        try {
            watchFile(path, { persistent: false, interval: watchIntervalMs }, listener);
            watchHandles.push({ path, listener });
        } catch {
            // A file that cannot be watched never takes the catalog down.
        }
    }

    if (watch === true) {
        for (const entry of entries.values()) {
            for (const target of Array.isArray(entry.adapter.watchPaths) ? entry.adapter.watchPaths : []) {
                if (!target || !target.path) continue;
                const kind = target.kind === "auth" ? "auth" : "models";
                armWatcher(entry, kind, target.path);
            }
        }
    }

    // --- lifecycle --------------------------------------------------------
    function subscribe(listener) {
        if (typeof listener !== "function") return () => {};
        listeners.add(listener);
        return () => listeners.delete(listener);
    }

    function stop() {
        if (stopped) return;
        stopped = true;
        for (const timer of debounceTimers.values()) clearTimeout(timer);
        debounceTimers.clear();
        for (const handle of watchHandles) {
            try {
                if (typeof unwatchFile === "function") unwatchFile(handle.path, handle.listener);
            } catch {
                // Already gone.
            }
        }
        watchHandles.length = 0;
        listeners.clear();
    }

    return {
        getAgent,
        getSnapshot,
        getRevision,
        refresh,
        subscribe,
        stop,
    };
}

/**
 * Production wiring: builds every adapter with real HOME paths and the same
 * ordered ids the settings UI knows. `runFor(agentId)` returns the async probe
 * for that CLI; `readText(path)` reads a non-auth config file.
 *
 * @param {{
 *   runFor: (agentId: string) => ((args: string[], options?: object) => Promise<{
 *     code?: number, stdout?: string, stderr?: string, spawnError?: boolean
 *   }>),
 *   readText: (path: string) => Promise<string>,
 *   home?: string,
 *   paths?: object,
 *   exists?: (path: string) => boolean,
 *   log?: object,
 *   now?: Function,
 *   ttlMs?: object,
 *   watch?: boolean,
 *   watchFile?: Function,
 *   unwatchFile?: Function,
 *   debounceMs?: number,
 *   isAgentAvailable?: Function,
 * }} options
 */
export function createDefaultAgentCatalog({
    runFor,
    readText,
    home = homedir(),
    paths = {},
    exists = nodeExistsSync,
    ...rest
} = {}) {
    if (typeof runFor !== "function") throw new Error("runFor is required");
    if (typeof readText !== "function") throw new Error("readText is required");

    const run = (agentId) => runFor(agentId);
    // Global npm root: where the CLI packages the server probes are installed.
    const npmGlobalRoot = paths.npmGlobalRoot ?? (process.env.APPDATA
        ? join(process.env.APPDATA, "npm", "node_modules")
        : join(home, ".npm-global", "lib", "node_modules"));
    const adapters = [
        createClaudeAdapter({
            run: run("claude"),
            readText,
            settingsPath: paths.claudeSettings ?? join(home, ".claude", "settings.json"),
            credentialsPath: paths.claudeCredentials ?? join(home, ".claude", ".credentials.json"),
            log: rest.log,
        }),
        createOpenCodeAdapter({
            run: run("opencode"),
            readText,
            authCachePath: paths.openCodeAuth ?? join(home, ".local", "share", "opencode", "auth.json"),
            modelsCachePath: paths.openCodeModels ?? join(home, ".cache", "opencode", "models.json"),
            log: rest.log,
        }),
        createPiAdapter({
            run: run("pi"),
            modelsStorePath: paths.piModelsStore ?? join(home, ".pi", "agent", "models-store.json"),
            modelsJsonPath: paths.piModels ?? join(home, ".pi", "agent", "models.json"),
            authPath: paths.piAuth ?? join(home, ".pi", "agent", "auth.json"),
            log: rest.log,
        }),
        createCodexAdapter({
            run: run("codex"),
            readText,
            configPath: paths.codexConfig ?? join(home, ".codex", "config.toml"),
            authPath: paths.codexAuth ?? join(home, ".codex", "auth.json"),
            log: rest.log,
        }),
        createGeminiAdapter({
            readText,
            settingsPath: paths.geminiSettings ?? join(home, ".gemini", "settings.json"),
            bundleDir: paths.geminiBundleDir
                ?? join(npmGlobalRoot, "@google", "gemini-cli", "bundle"),
            log: rest.log,
        }),
        createQwenAdapter({
            readText,
            settingsPath: paths.qwenSettings ?? join(home, ".qwen", "settings.json"),
            packageDir: paths.qwenPackageDir
                ?? join(npmGlobalRoot, "@qwen-code", "qwen-code"),
            log: rest.log,
        }),
        createCmdcAdapter({
            run: run("cmdc"),
        }),
        createKimiAdapter({
            readText,
            configPath: paths.kimiConfig ?? join(home, ".kimi-code", "config.toml"),
            log: rest.log,
        }),
        createMcAdapter({
            readText,
            configPath: paths.mcodeConfig ?? join(home, ".minimax", "config.yaml"),
            authPaths: paths.mcodeAuth ?? [
                join(home, ".minimax", "auth", "prod", "en", "mcode-public", "auth.json"),
                join(home, ".minimax", "auth", "prod", "cn", "mcode-public", "auth.json"),
            ],
            exists,
            log: rest.log,
        }),
    ];

    return createAgentCatalog({ adapters, ...rest });
}
