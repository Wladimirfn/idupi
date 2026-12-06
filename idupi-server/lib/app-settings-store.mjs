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
// Privacy: log lines here carry section counts and revisions only. Settings
// values (models, colors, agent ids) never reach the log.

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
const AGENT_KEYS = ["agent", "provider", "model", "effort", "terminalAgentId"];
const TOP_LEVEL_KEYS = ["theme", "agent", "baseRevision"];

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

/**
 * Round 2: the visible selector is the terminal agent, so the turn agent is
 * derived from it. `agent.agent` follows `terminalAgentId` when that id is a
 * turn agent; otherwise it falls back to "claude" (DEFAULT_AGENT).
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

/**
 * @param {{
 *   dataDir: string,
 *   fileName?: string,
 *   defaults?: { theme?: object, agent?: object },
 *   options?: object | (() => object),
 *   isTerminalAgentAvailable?: (id: string) => boolean,
 *   log?: { info?: Function, warn?: Function },
 * }} options
 */
export function createAppSettingsStore({
    dataDir,
    fileName = APP_SETTINGS_FILE,
    defaults = {},
    options = FALLBACK_OPTIONS,
    isTerminalAgentAvailable = null,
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

    function buildDefaults() {
        const theme = {
            ...DEFAULT_THEME,
            custom: { ...DEFAULT_THEME.custom },
            ...(isPlainObject(defaults.theme) ? defaults.theme : {}),
        };
        const agent = {
            agent: DEFAULT_AGENT,
            provider: DEFAULT_PROVIDER,
            model: defaultModelFromEnv(),
            effort: DEFAULT_EFFORT,
            terminalAgentId: DEFAULT_TERMINAL_AGENT,
            ...(isPlainObject(defaults.agent) ? defaults.agent : {}),
        };
        return { revision: 0, theme, agent };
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
        const base = buildDefaults();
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

        const providers = opts.providers?.[next.agent.agent];
        if (Array.isArray(providers) && providers.includes(storedAgent?.provider)) {
            next.agent.provider = storedAgent.provider;
        } else if (Array.isArray(providers) && providers.length > 0) {
            next.agent.provider = providers[0];
        }
        const models = opts.models?.[next.agent.agent];
        if (Array.isArray(models) && models.includes(storedAgent?.model)) {
            next.agent.model = storedAgent.model;
        } else if (Array.isArray(models) && models.length > 0) {
            next.agent.model = models[0];
        }
        if ((opts.efforts ?? EFFORTS).includes(storedAgent?.effort)) {
            next.agent.effort = storedAgent.effort;
        }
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

    function validateAgent(agent, opts, { checkTerminalAvailability = true } = {}) {
        const turnAgent = (opts.agents ?? []).find(
            (entry) => entry.id === agent.agent && entry.turnSupported === true,
        );
        if (!turnAgent) throw new AppSettingsError("agent.agent");

        const providers = opts.providers?.[agent.agent];
        if (!Array.isArray(providers) || !providers.includes(agent.provider)) {
            throw new AppSettingsError("agent.provider");
        }
        const models = opts.models?.[agent.agent];
        if (!Array.isArray(models) || !models.includes(agent.model)) {
            throw new AppSettingsError("agent.model");
        }
        if (!(opts.efforts ?? EFFORTS).includes(agent.effort)) {
            throw new AppSettingsError("agent.effort");
        }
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
                const value = patch.agent[key];
                if (value === undefined) continue;
                if (typeof value !== "string" || value.trim().length === 0) {
                    throw new AppSettingsError(`agent.${key}`);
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

    function snapshot() {
        const opts = currentOptions();
        return {
            revision: state.revision,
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
        for (const key of AGENT_KEYS) nextAgent[key] = String(nextAgent[key]).trim();

        // Round 2: the terminal agent drives the turn agent. A PUT that also
        // carries agent.agent is accepted for compatibility but ignored when it
        // disagrees with this derivation.
        nextAgent.agent = deriveTurnAgent(nextAgent.terminalAgentId, opts);
        if (nextAgent.agent !== state.agent.agent) {
            const providers = opts.providers?.[nextAgent.agent];
            if (Array.isArray(providers) && providers.length > 0 && !providers.includes(nextAgent.provider)) {
                nextAgent.provider = providers[0];
            }
            const models = opts.models?.[nextAgent.agent];
            if (Array.isArray(models) && models.length > 0 && !models.includes(nextAgent.model)) {
                nextAgent.model = models[0];
            }
        }

        validateTheme(nextTheme, opts);
        validateAgent(nextAgent, opts, {
            checkTerminalAvailability: patch.agent?.terminalAgentId !== undefined,
        });

        const next = {
            revision: state.revision + 1,
            theme: nextTheme,
            agent: nextAgent,
        };
        atomicWrite(JSON.stringify({
            version: APP_SETTINGS_VERSION,
            revision: next.revision,
            theme: next.theme,
            agent: next.agent,
        }, null, 2) + "\n");

        state = next;
        notify();
        log?.info?.(`[app-settings] updated sections=${sections} rev=${state.revision}`);
        return snapshot();
    }

    function getAgent() {
        return { ...state.agent };
    }

    function getTheme() {
        return clone(state.theme);
    }

    function getRevision() {
        return state.revision;
    }

    load();

    return {
        snapshot,
        update,
        subscribe,
        getAgent,
        getTheme,
        getRevision,
    };
}
