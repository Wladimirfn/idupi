// ============================================================================
// idupi-server/lib/agent-catalog/gemini.mjs
//
// Gemini CLI (@google/gemini-cli) catalog adapter.
//
// Gemini has no model-list command, so the catalog is CONFIGURED + DECLARED:
//   ~/.gemini/settings.json
//     security.auth.selectedType -> the configured auth method (no secret).
//     model.name                 -> the model the owner configured, if any.
//   <package>/bundle/gemini.js
//     The bundled CLI declares its chat models next to
//     "// packages/core/dist/src/config/models.js" (VALID_GEMINI_MODELS).
//     The adapter follows the bundle's own imports and reads that list at
//     runtime, cached per bundle entry text so a refresh re-reads 5 KB, not
//     16 MB. When the package is not installed the documented fallback below
//     (taken from 0.58.0) is used.
//
// Auth is presence only: a configured auth type, or any of GEMINI_API_KEY,
// GOOGLE_API_KEY, GOOGLE_GENAI_USE_VERTEXAI being set. No value is read,
// returned or logged. The settings file is watched by mtime for model and
// auth changes; this module never opens keychain or oauth files.
//
// Efforts: the CLI has no effort flag, so every model reports none.
// ============================================================================
/** Fallback chat models, taken from @google/gemini-cli 0.58.0. */
export const GEMINI_STATIC_MODELS = Object.freeze([
    "gemini-3-pro-preview",
    "gemini-3.1-pro-preview",
    "gemini-3.1-pro-preview-customtools",
    "gemini-3-flash-preview",
    "gemini-2.5-pro",
    "gemini-2.5-flash",
    "gemini-3.5-flash",
    "gemini-3-flash",
    "gemini-3.1-flash-lite",
    "gemma-4-31b-it",
    "gemma-4-26b-a4b-it",
]);

/** The bundled module that declares the chat models. */
export const GEMINI_MODEL_MARKER = "// packages/core/dist/src/config/models.js";

const ENV_AUTH_HINTS = Object.freeze([
    "GEMINI_API_KEY",
    "GOOGLE_API_KEY",
    "GOOGLE_GENAI_USE_VERTEXAI",
]);

const MODEL_ID = /^[a-z0-9][a-z0-9._-]*$/i;
const MAX_BUNDLE_FILES = 25;
const MAX_BUNDLE_BYTES = 64 * 1024 * 1024;

function usableModelId(value) {
    if (typeof value !== "string") return "";
    const id = value.trim();
    if (id.length === 0 || id.length > 80) return "";
    if (id.toLowerCase() === "none") return "";
    return MODEL_ID.test(id) ? id : "";
}

/**
 * Extracts the CLI's declared chat models from a bundled chunk that carries
 * the models.js marker. Exported for the adapter tests.
 *
 * @returns {string[]}
 */
export function parseGeminiBundleModels(source) {
    const text = String(source ?? "");
    const at = text.indexOf(GEMINI_MODEL_MARKER);
    // The marker starts a small constants block; bound what follows it so a
    // 15 MB chunk is never scanned twice.
    const slice = at >= 0 ? text.slice(at, at + 12_000) : text;

    const constants = new Map();
    for (const match of slice.matchAll(/\bvar\s+([A-Z0-9_]+)\s*=\s*"([^"]+)";/g)) {
        constants.set(match[1], match[2]);
    }
    const resolve = (token) => {
        const raw = token.trim();
        const quoted = raw.match(/^"([^"]+)"$/);
        if (quoted) return quoted[1];
        return constants.get(raw) ?? "";
    };

    const models = [];
    const push = (value) => {
        const id = usableModelId(value);
        if (id.length > 0 && !models.includes(id)) models.push(id);
    };

    const setMatch = slice.match(/VALID_GEMINI_MODELS\s*=[^=]*?new Set\(\[([\s\S]*?)\]\)/);
    if (setMatch) {
        for (const token of setMatch[1].split(",")) {
            if (token.trim().length > 0) push(resolve(token));
        }
        return models;
    }

    // Fallback: every MODEL constant that looks like a chat model id.
    for (const [name, value] of constants) {
        if (!/MODEL/.test(name)) continue;
        if (/EMBEDDING/i.test(name)) continue;
        push(value);
    }
    return models;
}

/** Reads the configured model and auth type out of settings.json. */
export function parseGeminiSettings(text) {
    let parsed = null;
    try {
        parsed = JSON.parse(String(text ?? ""));
    } catch {
        return { authType: "", model: "" };
    }
    const authType = typeof parsed?.security?.auth?.selectedType === "string"
        ? parsed.security.auth.selectedType.trim()
        : "";
    const configured = typeof parsed?.model?.name === "string"
        ? parsed.model.name
        : typeof parsed?.model === "string" ? parsed.model : "";
    return { authType, model: usableModelId(configured) };
}

function hasEnv(env, name) {
    const value = env?.[name];
    return typeof value === "string" && value.length > 0;
}

/** Forward-slash child path: fs accepts it on Windows and fixtures stay portable. */
function pathIn(dir, name) {
    return `${String(dir).replace(/[\\/]+$/, "")}/${name}`;
}

/**
 * @param {{
 *   readText: (path: string) => Promise<string>,
 *   settingsPath: string,
 *   bundleDir: string,
 *   staticModels?: string[],
 *   env?: Record<string, string | undefined>,
 *   log?: object,
 * }} options
 */
export function createGeminiAdapter({
    readText,
    settingsPath,
    bundleDir,
    staticModels = GEMINI_STATIC_MODELS,
    env = process.env,
    log = console,
} = {}) {
    if (typeof readText !== "function") throw new Error("gemini readText is required");
    if (typeof bundleDir !== "string" || bundleDir.length === 0) throw new Error("gemini bundleDir is required");

    /** Declared models cached against the bundle entry text. */
    let bundleCache = { key: "", models: [] };

    async function readSettings() {
        try {
            return parseGeminiSettings(await readText(settingsPath));
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] gemini settings read failed kind=" + (err.code || "unknown"));
            }
            return { authType: "", model: "" };
        }
    }

    async function readDeclaredModels() {
        let entry = "";
        try {
            entry = await readText(pathIn(bundleDir, "gemini.js"));
        } catch {
            return [];
        }
        if (bundleCache.key === entry && bundleCache.models.length > 0) return bundleCache.models;

        const queue = [];
        for (const match of entry.matchAll(/["']\.\/([^"']+\.js)["']/g)) queue.push(match[1]);
        const visited = new Set();
        let bytes = 0;
        let found = [];
        while (queue.length > 0 && visited.size < MAX_BUNDLE_FILES && bytes < MAX_BUNDLE_BYTES) {
            const file = queue.shift();
            if (visited.has(file)) continue;
            visited.add(file);
            let text = "";
            try {
                text = await readText(pathIn(bundleDir, file));
            } catch {
                continue;
            }
            bytes += text.length;
            if (text.includes(GEMINI_MODEL_MARKER)) {
                found = parseGeminiBundleModels(text);
                if (found.length > 0) break;
                continue;
            }
            for (const match of text.matchAll(/["']\.\/([^"']+\.js)["']/g)) {
                if (!visited.has(match[1])) queue.push(match[1]);
            }
        }
        if (found.length > 0) bundleCache = { key: entry, models: found };
        return found;
    }

    async function readModels() {
        const settings = await readSettings();
        const declared = await readDeclaredModels();
        const source = declared.length > 0 ? declared : staticModels;
        const models = [];
        const seen = new Set();
        if (settings.model.length > 0) {
            seen.add(settings.model);
            models.push({ id: settings.model, provider: "google", label: settings.model, efforts: [] });
        }
        for (const id of Array.isArray(source) ? source : []) {
            const value = usableModelId(id);
            if (value.length === 0 || seen.has(value)) continue;
            seen.add(value);
            models.push({ id: value, provider: "google", label: value, efforts: [] });
        }
        return { models };
    }

    async function readAuth() {
        const settings = await readSettings();
        const keyActive = settings.authType.length > 0
            || ENV_AUTH_HINTS.some((name) => hasEnv(env, name));
        return {
            providers: [{ id: "google", label: "Google", keyActive }],
        };
    }

    return {
        id: "gemini",
        label: "Gemini",
        watchPaths: [
            { path: settingsPath, kind: "models" },
            { path: settingsPath, kind: "auth" },
        ],
        readModels,
        readAuth,
    };
}
