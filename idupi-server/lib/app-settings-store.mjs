// Shared app settings (phone + desk): one JSON file, one revision, one source
// of truth.
//
// Storage: `data/app-settings.json` (gitignored), shape
//   { version: 1, revision, theme: {...}, agent: {...} }
// Writes are atomic (temp file + rename) using the same pattern as
// lib/inbox-store.mjs, so a crash never leaves a half-written settings file.
//
// The store is synchronous on purpose: every read is served from memory and a
// PUT is a bounded merge plus one file write. The routes layer adds HTTP.
//
// Round 8 (agent catalog): the agent section also carries
//   agent.bindings[agentId] = { provider, model, effort }
// for every terminal agent. `agent.agent` remains the actual turn runner
// (claude or opencode, both support phone and desk turns); the legacy
// provider/model/effort fields mirror the runner's binding for older clients.
// When the catalog reports that a binding's model disappeared, the binding
// falls back to the first active model and the change is persisted/notified.
//
// Privacy: log lines here carry section counts and revisions only. Settings
// values (models, colors, agent ids) never reach the log.
//
// @ts-check

import { mkdirSync, readFileSync, unlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";

import { renameWithRetry } from "./atomic-rename.mjs";

export const APP_SETTINGS_VERSION = 1;
export const APP_SETTINGS_FILE = "app-settings.json";

export const THEME_MODES = ["DARK", "LIGHT", "CUSTOM"];
export const THEME_PRESETS = ["INDIGO", "COBALT", "EMERALD", "AMBER", "CORAL"];
export const EFFORTS = ["low", "medium", "high", "max"];

export const CLAUDE_PROVIDERS = ["anthropic"];
export const CLAUDE_MODELS = [
    "claude-opus-5-5",
    "claude-sonnet-5-5",
    "claude-haiku-5-5",
    "claude-fable-5-2",
];

export const DEFAULT_THEME = Object.freeze({
    mode: "DARK",
    preset: "INDIGO",
    custom: Object.freeze({
        accentArgb: 0xFF6366F1,
        backgroundArgb: 0xFF0B0F19,
        cardArgb: 0xFF161E2E,
        textArgb: 0xFFF8FAFC,
    }),
});

export const DEFAULT_AGENT = "claude";
export const DEFAULT_PROVIDER = "anthropic";
export const DEFAULT_EFFORT = "medium";
export const DEFAULT_TERMINAL_AGENT = "claude";
export const DEFAULT_MODEL = "claude-sonnet-5-5";

/** ARGB values are unsigned 32-bit integers (Kotlin's Color.toArgb()). */
const MAX_ARGB = 0xFFFFFFFF;

const THEME_KEYS = ["mode", "preset", "custom"];
const CUSTOM_KEYS = ["accentArgb", "backgroundArgb", "cardArgb", "textArgb"];
const BINDING_KEYS = ["provider", "model", "effort"];
const AGENT_KEYS = ["agent", "provider", "model", "effort", "terminalAgentId", "bindings"];
const TOP_LEVEL_KEYS = ["theme", "agent", "baseRevision"];

/** Preference order when a catalog model does not offer the default effort. */
const EFFORT_PREFERENCE = ["medium", "high", "low", "max", "minimal", "xhigh", "off"];

const FALLBACK_OPTIONS = Object.freeze({
    agents: [{ id: DEFAULT_AGENT, label: "Claude Code", turnSupported: true }],
    terminalAgents: [{ id: DEFAULT_TERMINAL_AGENT, label: "Claude Code", available: true }],
    providers: { [DEFAULT_AGENT]: [...CLAUDE_PROVIDERS] },
    models: { [DEFAULT_AGENT]: [...CLAUDE_MODELS] },
    efforts: [...EFFORTS],
    modes: [...THEME_MODES],
    presets: [...THEME_PRESETS],
});

/** A rejected setting. `field` is the dotted path; the value is never echoed. */
export class AppSettingsError extends Error {
    constructor(field) {
        super(`invalid settings: ${field}`);
        this.name = "AppSettingsError";
        this.code = "INVALID_SETTINGS";
        this.field = field;
    }
}

/** The client sent `baseRevision` that no longer matches the stored revision. */
export class AppSettingsConflictError extends Error {
    constructor(revision) {
        super("settings revision is stale");
        this.name = "AppSettingsConflictError";
        this.code = "STALE_REVISION";
        this.revision = revision;
    }
}

function isPlainObject(value) {
    return value !== null && typeof value === "object" && !Array.isArray(value);
}

function clone(value) {
    return JSON.parse(JSON.stringify(value));
}

function argb(value) {
    return Number.isInteger(value) && value >= 0 && value <= MAX_ARGB;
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

function nonEmptyString(value) {
    return typeof value === "string" && value.trim().length > 0;
}

/**
 * The visible selector is the terminal agent; the turn agent is derived from
 * it. `agent.agent` stays the actual runner, so with claude as the only
 * turn-capable harness the catalog can show OpenCode while claude runs turns.
 *
 * @param {string} terminalAgentId
 * @param {object} opts catalog options ({ agents: [{id, turnSupported}] })
 * @returns {string}
 */
export function deriveTurnAgent(terminalAgentId, opts = {}) {
    const agents = Array.isArray(opts.agents) ? opts.agents : [];
    const wanted = typeof terminalAgentId === "string" ? terminalAgentId : "";
    const match = agents.find(
        (entry) => entry && entry.id === wanted && entry.turnSupported === true,
    );
    if (match) return match.id;
    const fallback = agents.find(
        (entry) => entry && entry.id === DEFAULT_AGENT && entry.turnSupported === true,
    );
    if (fallback) return fallback.id;
    const anyTurn = agents.find((entry) => entry && entry.turnSupported === true);
    return anyTurn ? anyTurn.id : DEFAULT_AGENT;
}

function defaultModelFromEnv() {
    const desk = process.env.IDUPI_DESK_AGENT_MODEL?.trim();
    const phone = process.env.IDUPI_PHONE_AGENT_MODEL?.trim();
    return desk || phone || DEFAULT_MODEL;
}

/** Every agent id the settings contract can carry a binding for. */
function safeAgentIds(opts) {
    const ids = [];
    const push = (id) => {
        if (typeof id !== "string" || id.length === 0 || ids.includes(id)) return;
        ids.push(id);
    };
    for (const entry of Array.isArray(opts.terminalAgents) ? opts.terminalAgents : []) push(entry?.id);
    for (const entry of Array.isArray(opts.agents) ? opts.agents : []) push(entry?.id);
    for (const id of Object.keys(isPlainObject(opts.agentCatalogs) ? opts.agentCatalogs : {})) push(id);
    for (const id of Object.keys(isPlainObject(opts.models) ? opts.models : {})) push(id);
    for (const id of Object.keys(isPlainObject(opts.providers) ? opts.providers : {})) push(id);
    return ids;
}

function agentCatalog(opts, agentId) {
    const catalog = opts.agentCatalogs?.[agentId];
    return isPlainObject(catalog) ? catalog : null;
}

function activeProviderIds(opts, agentId) {
    const catalog = agentCatalog(opts, agentId);
    if (catalog && Array.isArray(catalog.providers)) {
        return uniqueStrings(
            catalog.providers
                .filter((provider) => isPlainObject(provider) && provider.keyActive !== false)
                .map((provider) => provider.id),
        );
    }
    return uniqueStrings(opts.providers?.[agentId]);
}

function modelEntries(opts, agentId) {
    const catalog = agentCatalog(opts, agentId);
    if (catalog && Array.isArray(catalog.models)) {
        const entries = [];
        for (const model of catalog.models) {
            if (!isPlainObject(model) || !nonEmptyString(model.id)) continue;
            entries.push({
                id: model.id,
                provider: nonEmptyString(model.provider) ? model.provider : "",
                efforts: uniqueStrings(model.efforts),
            });
        }
        return entries;
    }
    return uniqueStrings(opts.models?.[agentId]).map((id) => ({
        id,
        provider: "",
        efforts: [],
    }));
}

function findModel(opts, agentId, modelId) {
    if (!nonEmptyString(modelId)) return null;
    return modelEntries(opts, agentId).find((model) => model.id === modelId) ?? null;
}

function effortChoices(opts, agentId, modelId) {
    const model = findModel(opts, agentId, modelId);
    if (model && model.efforts.length > 0) return model.efforts;
    const global = uniqueStrings(opts.efforts);
    return global.length > 0 ? global : [...EFFORTS];
}

function preferredEffort(choices) {
    for (const effort of EFFORT_PREFERENCE) {
        if (choices.includes(effort)) return effort;
    }
    return choices[0] ?? DEFAULT_EFFORT;
}

function defaultBinding(opts, agentId, preferredModel = "") {
    const models = modelEntries(opts, agentId);
    const providers = activeProviderIds(opts, agentId);
    let model = "";
    const preferred = nonEmptyString(preferredModel) ? preferredModel : "";
    if (preferred.length > 0 && models.some((entry) => entry.id === preferred)) {
        model = preferred;
    } else if (models.length > 0) {
        model = models[0].id;
    } else if (agentId === DEFAULT_AGENT) {
        model = DEFAULT_MODEL;
    }

    let provider = "";
    const modelEntry = models.find((entry) => entry.id === model);
    if (modelEntry && modelEntry.provider.length > 0) provider = modelEntry.provider;
    else if (providers.length > 0) provider = providers[0];
    else if (agentId === DEFAULT_AGENT) provider = DEFAULT_PROVIDER;

    const choices = effortChoices(opts, agentId, model);
    return {
        provider,
        model,
        effort: preferredEffort(choices),
    };
}

/**
 * Normalizes one binding against the current catalog. It never throws: it is
 * the load/reconcile path. PUT input is validated separately.
 */
function sanitizeBinding(opts, agentId, raw, fallback) {
    const base = fallback ?? defaultBinding(opts, agentId);
    const source = isPlainObject(raw) ? raw : {};
    const models = modelEntries(opts, agentId);
    const providers = activeProviderIds(opts, agentId);

    let model = nonEmptyString(source.model) ? source.model.trim() : base.model;
    if (models.length > 0 && !models.some((entry) => entry.id === model)) {
        // Model disappearance: fall back to the first active model, exactly
        // like a fresh catalog selection.
        model = models[0].id;
    }

    const modelEntry = models.find((entry) => entry.id === model);
    let provider = nonEmptyString(source.provider) ? source.provider.trim() : base.provider;
    if (providers.length > 0 && !providers.includes(provider)) {
        provider = base.provider && providers.includes(base.provider)
            ? base.provider
            : providers[0];
    }
    if (modelEntry && modelEntry.provider.length > 0
        && (providers.length === 0 || providers.includes(modelEntry.provider))) {
        provider = modelEntry.provider;
    }

    const choices = effortChoices(opts, agentId, model);
    let effort = nonEmptyString(source.effort) ? source.effort.trim() : base.effort;
    if (!choices.includes(effort)) effort = preferredEffort(choices);

    return { provider, model, effort };
}

/**
 * @param {{
 *   dataDir: string,
 *   fileName?: string,
 *   defaults?: { theme?: object, agent?: object },
 *   options?: object | (() => object),
 *   isTerminalAgentAvailable?: (id: string) => boolean,
 *   catalog?: { subscribe?: Function, getRevision?: Function } | null,
 *   catalogRevision?: (() => number) | null,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createAppSettingsStore({
    dataDir,
    fileName = APP_SETTINGS_FILE,
    defaults = {},
    options = FALLBACK_OPTIONS,
    isTerminalAgentAvailable = null,
    catalog = null,
    catalogRevision = null,
    log = console,
} = {}) {
    if (typeof dataDir !== "string" || dataDir.length === 0) {
        throw new Error("dataDir is required");
    }

    const filePath = join(dataDir, fileName);

    function currentOptions() {
        const raw = typeof options === "function" ? options() : options;
        return { ...FALLBACK_OPTIONS, ...(isPlainObject(raw) ? raw : {}) };
    }

    function readCatalogRevision() {
        try {
            if (typeof catalogRevision === "function") {
                const value = Number(catalogRevision());
                return Number.isFinite(value) && value >= 0 ? value : 0;
            }
            if (catalog && typeof catalog.getRevision === "function") {
                const value = Number(catalog.getRevision());
                return Number.isFinite(value) && value >= 0 ? value : 0;
            }
        } catch {
            // A broken catalog never breaks a settings read.
        }
        return 0;
    }

    function buildBindings(opts, agentDefaults, turnAgent) {
        const bindings = {};
        const ids = safeAgentIds(opts);
        const preferred = turnAgent === DEFAULT_AGENT
            ? (nonEmptyString(agentDefaults.model) ? agentDefaults.model : defaultModelFromEnv())
            : "";
        for (const id of ids) {
            bindings[id] = defaultBinding(opts, id, id === turnAgent ? preferred : "");
        }

        if (isPlainObject(agentDefaults.bindings)) {
            for (const [id, binding] of Object.entries(agentDefaults.bindings)) {
                if (!ids.includes(id) || !isPlainObject(binding)) continue;
                bindings[id] = sanitizeBinding(opts, id, binding, bindings[id]);
            }
        }

        if (ids.includes(turnAgent)) {
            const legacy = {
                provider: agentDefaults.provider,
                model: agentDefaults.model,
                effort: agentDefaults.effort,
            };
            if (nonEmptyString(legacy.provider) || nonEmptyString(legacy.model) || nonEmptyString(legacy.effort)) {
                bindings[turnAgent] = sanitizeBinding(opts, turnAgent, legacy, bindings[turnAgent]);
            }
        }
        return bindings;
    }

    function buildDefaults(opts = currentOptions()) {
        const theme = {
            ...DEFAULT_THEME,
            custom: { ...DEFAULT_THEME.custom },
            ...(isPlainObject(defaults.theme) ? defaults.theme : {}),
        };
        const agentDefaults = isPlainObject(defaults.agent) ? defaults.agent : {};
        const terminals = Array.isArray(opts.terminalAgents) ? opts.terminalAgents : [];
        const terminalAgentId = terminals.some((entry) => entry?.id === agentDefaults.terminalAgentId)
            ? agentDefaults.terminalAgentId
            : (terminals[0]?.id ?? DEFAULT_TERMINAL_AGENT);
        const turnAgent = deriveTurnAgent(terminalAgentId, opts);
        const bindings = buildBindings(opts, agentDefaults, turnAgent);
        const runner = bindings[turnAgent] ?? defaultBinding(opts, turnAgent);
        return {
            revision: 0,
            theme,
            agent: {
                agent: turnAgent,
                provider: runner.provider,
                model: runner.model,
                effort: runner.effort,
                terminalAgentId,
                bindings,
            },
        };
    }

    let state = buildDefaults();

    let tempCounter = 0;

    function atomicWrite(payload) {
        mkdirSync(dataDir, { recursive: true });
        tempCounter += 1;
        const tempPath = `${filePath}.${process.pid}-${tempCounter}.tmp`;
        writeFileSync(tempPath, payload, "utf8");
        try {
            renameWithRetry(tempPath, filePath);
        } catch (err) {
            try {
                unlinkSync(tempPath);
            } catch {
                // The rename already failed; a missing temp file is fine.
            }
            throw err;
        }
    }

    function persist(snapshotState) {
        atomicWrite(JSON.stringify({
            version: APP_SETTINGS_VERSION,
            revision: snapshotState.revision,
            theme: snapshotState.theme,
            agent: snapshotState.agent,
        }, null, 2) + "\n");
    }

    function readJsonFile() {
        let raw;
        try {
            raw = readFileSync(filePath, "utf8");
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.(`[app-settings] read failed kind=${err.code ?? "unknown"}`);
            }
            return null;
        }
        try {
            return JSON.parse(raw);
        } catch {
            log?.warn?.("[app-settings] corrupt file ignored");
            return null;
        }
    }

    /**
     * Field-by-field repair instead of dropping the whole file: a model that
     * no longer exists must not erase the owner's theme.
     */
    function sanitizeLoaded(parsed) {
        const opts = currentOptions();
        const base = buildDefaults(opts);
        const next = {
            revision: Number.isInteger(parsed?.revision) && parsed.revision >= 0
                ? parsed.revision
                : 0,
            theme: {
                mode: (opts.modes ?? THEME_MODES).includes(parsed?.theme?.mode)
                    ? parsed.theme.mode
                    : base.theme.mode,
                preset: (opts.presets ?? THEME_PRESETS).includes(parsed?.theme?.preset)
                    ? parsed.theme.preset
                    : base.theme.preset,
                custom: {},
            },
            agent: { ...base.agent },
        };
        for (const key of CUSTOM_KEYS) {
            const value = parsed?.theme?.custom?.[key];
            next.theme.custom[key] = argb(value) ? value : base.theme.custom[key];
        }

        const storedAgent = parsed?.agent;
        const terminals = opts.terminalAgents ?? [];
        if (
            typeof storedAgent?.terminalAgentId === "string" &&
            terminals.some((entry) => entry.id === storedAgent.terminalAgentId)
        ) {
            next.agent.terminalAgentId = storedAgent.terminalAgentId;
        } else if (terminals.length > 0) {
            next.agent.terminalAgentId = terminals[0].id;
        }
        // The turn agent is derived from the terminal agent; a stored value
        // that disagrees with the derivation is ignored (round 2).
        next.agent.agent = deriveTurnAgent(next.agent.terminalAgentId, opts);

        const ids = safeAgentIds(opts);
        const storedBindings = isPlainObject(storedAgent?.bindings) ? storedAgent.bindings : {};
        const bindings = {};
        for (const id of ids) {
            let raw = storedBindings[id];
            if (!isPlainObject(raw) && id === next.agent.agent && isPlainObject(storedAgent)) {
                raw = {
                    provider: storedAgent.provider,
                    model: storedAgent.model,
                    effort: storedAgent.effort,
                };
            }
            bindings[id] = sanitizeBinding(
                opts,
                id,
                isPlainObject(raw) ? raw : {},
                base.agent.bindings[id] ?? defaultBinding(opts, id),
            );
        }
        next.agent.bindings = bindings;

        const runner = bindings[next.agent.agent] ?? defaultBinding(opts, next.agent.agent);
        next.agent.provider = runner.provider;
        next.agent.model = runner.model;
        next.agent.effort = runner.effort;
        return next;
    }

    function load() {
        const parsed = readJsonFile();
        if (!parsed || !isPlainObject(parsed)) return;
        state = sanitizeLoaded(parsed);
    }

    function validateTheme(theme, opts) {
        if (!(opts.modes ?? THEME_MODES).includes(theme.mode)) {
            throw new AppSettingsError("theme.mode");
        }
        if (!(opts.presets ?? THEME_PRESETS).includes(theme.preset)) {
            throw new AppSettingsError("theme.preset");
        }
        for (const key of CUSTOM_KEYS) {
            if (!argb(theme.custom?.[key])) {
                throw new AppSettingsError(`theme.custom.${key}`);
            }
        }
    }

    function validateBinding(opts, agentId, binding) {
        const providers = activeProviderIds(opts, agentId);
        const models = modelEntries(opts, agentId);

        // An agent with no catalog data yet keeps an empty placeholder; such a
        // binding is allowed to stay empty so a theme PUT never fails while a
        // CLI probe is still running.
        if (!nonEmptyString(binding.provider) && !nonEmptyString(binding.model)) return;

        if (!nonEmptyString(binding.provider)) {
            throw new AppSettingsError(`agent.bindings.${agentId}.provider`);
        }
        if (!nonEmptyString(binding.model)) {
            throw new AppSettingsError(`agent.bindings.${agentId}.model`);
        }
        if (providers.length > 0 && !providers.includes(binding.provider)) {
            throw new AppSettingsError(`agent.bindings.${agentId}.provider`);
        }
        if (models.length > 0 && !models.some((model) => model.id === binding.model)) {
            throw new AppSettingsError(`agent.bindings.${agentId}.model`);
        }
        const model = models.find((entry) => entry.id === binding.model);
        if (model && model.provider.length > 0
            && (providers.length === 0 || providers.includes(model.provider))
            && model.provider !== binding.provider) {
            throw new AppSettingsError(`agent.bindings.${agentId}.provider`);
        }
        const choices = effortChoices(opts, agentId, binding.model);
        if (!choices.includes(binding.effort)) {
            throw new AppSettingsError(`agent.bindings.${agentId}.effort`);
        }
    }

    function validateBindings(agent, opts) {
        const ids = safeAgentIds(opts);
        for (const [agentId, binding] of Object.entries(agent.bindings ?? {})) {
            if (!ids.includes(agentId) || !isPlainObject(binding)) {
                throw new AppSettingsError(`agent.bindings.${agentId}`);
            }
            validateBinding(opts, agentId, binding);
        }
    }

    function validateAgent(agent, opts, { checkTerminalAvailability = true } = {}) {
        const turnAgent = (opts.agents ?? []).find(
            (entry) => entry.id === agent.agent && entry.turnSupported === true,
        );
        if (!turnAgent) throw new AppSettingsError("agent.agent");

        const terminal = (opts.terminalAgents ?? []).find(
            (entry) => entry.id === agent.terminalAgentId,
        );
        if (!terminal) throw new AppSettingsError("agent.terminalAgentId");
        if (checkTerminalAvailability) {
            let available;
            if (typeof isTerminalAgentAvailable === "function") {
                try {
                    available = isTerminalAgentAvailable(agent.terminalAgentId) === true;
                } catch {
                    available = false;
                }
            } else {
                available = terminal.available === true;
            }
            if (!available) throw new AppSettingsError("agent.terminalAgentId");
        }

        validateBindings(agent, opts);

        const runner = agent.bindings?.[agent.agent];
        if (runner && (
            agent.provider !== runner.provider ||
            agent.model !== runner.model ||
            agent.effort !== runner.effort
        )) {
            throw new AppSettingsError("agent");
        }
    }

    function assertPatchShape(patch) {
        if (!isPlainObject(patch)) throw new AppSettingsError("body");
        for (const key of Object.keys(patch)) {
            if (!TOP_LEVEL_KEYS.includes(key)) throw new AppSettingsError(key);
        }
        if (patch.theme !== undefined) {
            if (!isPlainObject(patch.theme)) throw new AppSettingsError("theme");
            for (const key of Object.keys(patch.theme)) {
                if (!THEME_KEYS.includes(key)) throw new AppSettingsError(`theme.${key}`);
            }
            if (patch.theme.custom !== undefined) {
                if (!isPlainObject(patch.theme.custom)) {
                    throw new AppSettingsError("theme.custom");
                }
                for (const key of Object.keys(patch.theme.custom)) {
                    if (!CUSTOM_KEYS.includes(key)) {
                        throw new AppSettingsError(`theme.custom.${key}`);
                    }
                    if (!argb(patch.theme.custom[key])) {
                        throw new AppSettingsError(`theme.custom.${key}`);
                    }
                }
            }
            for (const key of ["mode", "preset"]) {
                if (patch.theme[key] !== undefined && typeof patch.theme[key] !== "string") {
                    throw new AppSettingsError(`theme.${key}`);
                }
            }
        }
        if (patch.agent !== undefined) {
            if (!isPlainObject(patch.agent)) throw new AppSettingsError("agent");
            for (const key of Object.keys(patch.agent)) {
                if (!AGENT_KEYS.includes(key)) throw new AppSettingsError(`agent.${key}`);
            }
            for (const key of AGENT_KEYS) {
                if (key === "bindings") continue;
                const value = patch.agent[key];
                if (value === undefined) continue;
                if (typeof value !== "string" || value.trim().length === 0) {
                    throw new AppSettingsError(`agent.${key}`);
                }
            }
            if (patch.agent.bindings !== undefined) {
                if (!isPlainObject(patch.agent.bindings)) {
                    throw new AppSettingsError("agent.bindings");
                }
                for (const [agentId, binding] of Object.entries(patch.agent.bindings)) {
                    if (agentId.trim().length === 0) {
                        throw new AppSettingsError("agent.bindings");
                    }
                    if (!isPlainObject(binding)) {
                        throw new AppSettingsError(`agent.bindings.${agentId}`);
                    }
                    for (const key of Object.keys(binding)) {
                        if (!BINDING_KEYS.includes(key)) {
                            throw new AppSettingsError(`agent.bindings.${agentId}.${key}`);
                        }
                    }
                    for (const key of BINDING_KEYS) {
                        const value = binding[key];
                        if (value === undefined) continue;
                        if (typeof value !== "string" || value.trim().length === 0) {
                            throw new AppSettingsError(`agent.bindings.${agentId}.${key}`);
                        }
                    }
                }
            }
        }
    }

    function mergeTheme(base, patch) {
        const next = { ...base, custom: { ...base.custom } };
        if (patch.mode !== undefined) next.mode = patch.mode;
        if (patch.preset !== undefined) next.preset = patch.preset;
        if (patch.custom !== undefined) next.custom = { ...next.custom, ...patch.custom };
        return next;
    }

    /** Fills an empty placeholder once the catalog knows about the agent. */
    function repairEmptyBinding(opts, agentId, binding) {
        if (nonEmptyString(binding.model) && nonEmptyString(binding.provider)) return binding;
        const fallback = defaultBinding(opts, agentId);
        return sanitizeBinding(opts, agentId, binding, fallback);
    }

    function snapshot() {
        const opts = currentOptions();
        return {
            revision: state.revision,
            catalogRevision: readCatalogRevision(),
            theme: clone(state.theme),
            agent: clone(state.agent),
            options: {
                agents: (opts.agents ?? []).map((entry) => ({ ...entry })),
                terminalAgents: (opts.terminalAgents ?? []).map((entry) => ({ ...entry })),
                providers: Object.fromEntries(
                    Object.entries(opts.providers ?? {}).map(([key, list]) => [key, [...list]]),
                ),
                models: Object.fromEntries(
                    Object.entries(opts.models ?? {}).map(([key, list]) => [key, [...list]]),
                ),
                agentCatalogs: clone(isPlainObject(opts.agentCatalogs) ? opts.agentCatalogs : {}),
                efforts: [...(opts.efforts ?? EFFORTS)],
                modes: [...(opts.modes ?? THEME_MODES)],
                presets: [...(opts.presets ?? THEME_PRESETS)],
            },
        };
    }

    // --- change notification -------------------------------------------------
    const listeners = new Set();

    function subscribe(listener) {
        if (typeof listener !== "function") return () => {};
        listeners.add(listener);
        return () => listeners.delete(listener);
    }

    function notify() {
        if (listeners.size === 0) return;
        const body = snapshot();
        for (const listener of [...listeners]) {
            try {
                listener(body);
            } catch {
                // A dead subscriber never breaks a saved setting.
            }
        }
    }

    /**
     * Catalog -> bindings. A model that disappeared falls back to the first
     * active model (and its provider/effort) and is persisted; a catalog that
     * changed without touching settings still emits one frame so clients
     * refetch `options.agentCatalogs`.
     */
    function reconcileCatalog() {
        const opts = currentOptions();
        const ids = safeAgentIds(opts);
        const bindings = {};
        let changed = false;

        for (const agentId of ids) {
            const current = state.agent.bindings?.[agentId] ?? defaultBinding(opts, agentId);
            const next = sanitizeBinding(opts, agentId, current, defaultBinding(opts, agentId));
            bindings[agentId] = next;
            if (next.provider !== current.provider
                || next.model !== current.model
                || next.effort !== current.effort) {
                changed = true;
            }
        }
        for (const agentId of Object.keys(state.agent.bindings ?? {})) {
            if (!ids.includes(agentId)) changed = true;
        }

        const runner = bindings[state.agent.agent] ?? defaultBinding(opts, state.agent.agent);
        if (state.agent.provider !== runner.provider
            || state.agent.model !== runner.model
            || state.agent.effort !== runner.effort) {
            changed = true;
        }
        if (!changed) return false;

        state = {
            revision: state.revision + 1,
            theme: state.theme,
            agent: {
                ...state.agent,
                provider: runner.provider,
                model: runner.model,
                effort: runner.effort,
                bindings,
            },
        };
        persist(state);
        notify();
        log?.info?.(`[app-settings] catalog reconcile rev=${state.revision} agents=${ids.length}`);
        return true;
    }

    function onCatalogChanged() {
        try {
            if (reconcileCatalog()) return;
        } catch (err) {
            log?.warn?.(`[app-settings] catalog reconcile failed kind=${err?.code ?? "internal"}`);
        }
        // Catalog data changed even if no stored binding had to change.
        notify();
    }

    let unsubscribeCatalog = null;
    if (catalog && typeof catalog.subscribe === "function") {
        unsubscribeCatalog = catalog.subscribe(onCatalogChanged);
    }

    /**
     * Validates and merges one partial update, persists it atomically and
     * returns the full GET body. Throws AppSettingsError (400) or
     * AppSettingsConflictError (409).
     */
    function update(patch = {}) {
        assertPatchShape(patch);

        if (patch.baseRevision !== undefined) {
            if (!Number.isInteger(patch.baseRevision) || patch.baseRevision < 0) {
                throw new AppSettingsError("baseRevision");
            }
            if (patch.baseRevision !== state.revision) {
                throw new AppSettingsConflictError(state.revision);
            }
        }

        const opts = currentOptions();
        const sections = ["theme", "agent"].filter((key) => patch[key] !== undefined).length;

        const nextTheme = mergeTheme(state.theme, patch.theme ?? {});
        const nextAgent = { ...state.agent, ...(patch.agent ?? {}) };
        for (const key of AGENT_KEYS) {
            if (key === "bindings") continue;
            nextAgent[key] = String(nextAgent[key]).trim();
        }

        const ids = safeAgentIds(opts);
        const bindings = {};
        for (const agentId of ids) {
            bindings[agentId] = {
                ...(state.agent.bindings?.[agentId] ?? defaultBinding(opts, agentId)),
            };
        }
        if (isPlainObject(patch.agent?.bindings)) {
            for (const [agentId, binding] of Object.entries(patch.agent.bindings)) {
                if (!bindings[agentId]) throw new AppSettingsError(`agent.bindings.${agentId}`);
                bindings[agentId] = { ...bindings[agentId], ...binding };
            }
        }

        // Round 2: the terminal agent drives the turn agent. A PUT that also
        // carries agent.agent is accepted for compatibility but ignored when it
        // disagrees with this derivation.
        nextAgent.agent = deriveTurnAgent(nextAgent.terminalAgentId, opts);

        // Legacy provider/model/effort are edits to the runner's binding.
        for (const key of BINDING_KEYS) {
            if (patch.agent?.[key] === undefined) continue;
            bindings[nextAgent.agent] = {
                ...bindings[nextAgent.agent],
                [key]: String(patch.agent[key]).trim(),
            };
        }

        for (const agentId of ids) {
            bindings[agentId] = repairEmptyBinding(opts, agentId, bindings[agentId]);
        }
        nextAgent.bindings = bindings;

        const runner = bindings[nextAgent.agent] ?? defaultBinding(opts, nextAgent.agent);
        nextAgent.provider = runner.provider;
        nextAgent.model = runner.model;
        nextAgent.effort = runner.effort;

        validateTheme(nextTheme, opts);
        validateAgent(nextAgent, opts, {
            checkTerminalAvailability: patch.agent?.terminalAgentId !== undefined,
        });

        const next = {
            revision: state.revision + 1,
            theme: nextTheme,
            agent: nextAgent,
        };
        persist(next);

        state = next;
        notify();
        log?.info?.(`[app-settings] updated sections=${sections} rev=${state.revision}`);
        return snapshot();
    }

    function getAgent() {
        return clone(state.agent);
    }

    function getTheme() {
        return clone(state.theme);
    }

    function getRevision() {
        return state.revision;
    }

    function stop() {
        if (typeof unsubscribeCatalog === "function") unsubscribeCatalog();
        unsubscribeCatalog = null;
    }

    load();

    return {
        snapshot,
        update,
        subscribe,
        getAgent,
        getTheme,
        getRevision,
        stop,
    };
}
