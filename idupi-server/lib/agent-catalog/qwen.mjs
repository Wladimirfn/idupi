// ============================================================================
// idupi-server/lib/agent-catalog/qwen.mjs
//
// Qwen Code (@qwen-code/qwen-code) catalog adapter.
//
// Probes (no CLI run, no credential files):
//   ~/.qwen/settings.json
//     security.auth.selectedType -> qwen-oauth | openai | anthropic | gemini |
//                                   vertex-ai (written by `qwen auth`).
//     model.name                 -> the configured model.
//     modelProviders[<authType>] -> the model configs `qwen auth` / the Coding
//                                   Plan template wrote (id, name, envKey, ...).
//     security.auth.apiKey       -> only its PRESENCE is read, never the value.
//   <package>/cli.js
//     The bundled CLI declares its managed OAuth model
//     (QWEN_OAUTH_MODELS -> "coder-model") and per-auth defaults
//     (DEFAULT_MODELS). Read at runtime, cached per package version so a
//     refresh reads the package.json, not the 23 MB bundle. When the package
//     is missing the documented fallback below (taken from 0.14.5) is used.
//
// Providers are the auth types the CLI accepts. A provider is active when its
// credential is actually available: the selected qwen-oauth login, a configured
// modelProvider envKey that is set, the auth type's default key variable
// (OPENAI_API_KEY / ANTHROPIC_API_KEY / GEMINI_API_KEY / GOOGLE_API_KEY), or a
// settings-stored API key for the selected type. Alibaba Coding Plan keys land
// in the modelProvider envKey (BAILIAN_CODING_PLAN_API_KEY / DASHSCOPE_API_KEY),
// so they are covered by the same rule. Only presence is ever inspected.
//
// Efforts: the CLI has no effort flag, so every model reports none.
// ============================================================================

/** Fallback declarations, taken from @qwen-code/qwen-code 0.14.5. */
export const QWEN_STATIC_MODELS = Object.freeze({
    oauth: Object.freeze(["coder-model"]),
    defaults: Object.freeze({ "qwen-oauth": "coder-model", openai: "qwen3.5-plus" }),
});

/** Auth types the CLI accepts, in the order the picker shows them. */
export const QWEN_AUTH_PROVIDERS = Object.freeze([
    { authType: "qwen-oauth", id: "qwen", label: "Qwen" },
    { authType: "openai", id: "openai", label: "OpenAI" },
    { authType: "anthropic", id: "anthropic", label: "Anthropic" },
    { authType: "gemini", id: "gemini", label: "Google Gemini" },
    { authType: "vertex-ai", id: "vertex-ai", label: "Vertex AI" },
]);

/** Default credential env var per auth type, as the CLI resolves it. */
export const QWEN_DEFAULT_ENV_KEYS = Object.freeze({
    openai: "OPENAI_API_KEY",
    anthropic: "ANTHROPIC_API_KEY",
    gemini: "GEMINI_API_KEY",
    "vertex-ai": "GOOGLE_API_KEY",
});

const MODEL_ID = /^[A-Za-z0-9][A-Za-z0-9._/@:-]*$/;

function usableModelId(value) {
    if (typeof value !== "string") return "";
    const id = value.trim();
    if (id.length === 0 || id.length > 200) return "";
    return MODEL_ID.test(id) ? id : "";
}

function providerForAuthType(authType) {
    const entry = QWEN_AUTH_PROVIDERS.find((provider) => provider.authType === authType);
    return entry ? entry.id : authType;
}

/**
 * Reads the CLI's declared managed models and per-auth defaults out of the
 * bundled cli.js. Exported for the adapter tests.
 *
 * @returns {{ oauth: string[], defaults: Record<string, string> }}
 */
export function parseQwenBundleModels(source) {
    const text = String(source ?? "");
    const constants = new Map();
    for (const match of text.matchAll(/\b(DEFAULT_QWEN_MODEL|DEFAULT_QWEN_FLASH_MODEL|MAINLINE_CODER_MODEL)\s*=\s*"([^"]+)"/g)) {
        constants.set(match[1], match[2]);
    }

    const oauth = [];
    const oauthBlock = text.match(/QWEN_OAUTH_MODELS\s*=\s*\[([\s\S]{0,4000}?)\];/);
    if (oauthBlock) {
        for (const match of oauthBlock[1].matchAll(/\bid:\s*"([^"]+)"/g)) {
            const id = usableModelId(match[1]);
            if (id.length > 0 && !oauth.includes(id)) oauth.push(id);
        }
    }

    const defaults = {};
    const defaultsBlock = text.match(/DEFAULT_MODELS\s*=\s*\{([\s\S]{0,1000}?)\};/);
    if (defaultsBlock) {
        for (const match of defaultsBlock[1].matchAll(/([A-Za-z0-9_-]+|"[^"]+")\s*:\s*([A-Z0-9_]+|"[^"]+")/g)) {
            const key = match[1].replace(/^"|"$/g, "");
            const token = match[2].replace(/^"|"$/g, "");
            const value = usableModelId(constants.get(token) ?? token);
            if (key.length > 0 && value.length > 0) defaults[key] = value;
        }
    }
    return { oauth, defaults };
}

/**
 * Reads the non-secret settings: auth type, configured model, model provider
 * configs and whether a settings-stored API key exists. The key value itself
 * never leaves this function.
 *
 * @returns {{
 *   authType: string,
 *   model: string,
 *   hasApiKey: boolean,
 *   modelProviders: Record<string, Array<{ id: string, label: string, envKey: string }>>,
 * }}
 */
export function parseQwenSettings(text) {
    const empty = { authType: "", model: "", hasApiKey: false, modelProviders: {} };
    let parsed = null;
    try {
        parsed = JSON.parse(String(text ?? ""));
    } catch {
        return empty;
    }
    const authType = typeof parsed?.security?.auth?.selectedType === "string"
        ? parsed.security.auth.selectedType.trim()
        : "";
    const model = usableModelId(parsed?.model?.name);
    const hasApiKey = Boolean(parsed?.security?.auth?.apiKey);

    const modelProviders = {};
    const rawProviders = parsed?.modelProviders;
    if (rawProviders && typeof rawProviders === "object" && !Array.isArray(rawProviders)) {
        for (const [authTypeKey, entries] of Object.entries(rawProviders)) {
            if (!Array.isArray(entries)) continue;
            const rows = [];
            for (const entry of entries) {
                if (!entry || typeof entry !== "object") continue;
                const id = usableModelId(entry.id ?? entry.model);
                if (id.length === 0) continue;
                const label = typeof entry.name === "string" && entry.name.trim().length > 0
                    ? entry.name.trim()
                    : id;
                const envKey = typeof entry.envKey === "string" ? entry.envKey.trim() : "";
                rows.push({ id, label, envKey });
            }
            if (rows.length > 0) modelProviders[authTypeKey] = rows;
        }
    }
    return { authType, model, hasApiKey, modelProviders };
}

function hasEnv(env, name) {
    if (typeof name !== "string" || name.length === 0) return false;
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
 *   packageDir: string,
 *   staticModels?: { oauth: string[], defaults: Record<string, string> },
 *   env?: Record<string, string | undefined>,
 *   log?: object,
 * }} options
 */
export function createQwenAdapter({
    readText,
    settingsPath,
    packageDir,
    staticModels = QWEN_STATIC_MODELS,
    env = process.env,
    log = console,
} = {}) {
    if (typeof readText !== "function") throw new Error("qwen readText is required");
    if (typeof packageDir !== "string" || packageDir.length === 0) throw new Error("qwen packageDir is required");

    /** Declared models cached against the installed package version. */
    let bundleCache = { version: "", models: null };

    async function readSettings() {
        try {
            return parseQwenSettings(await readText(settingsPath));
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] qwen settings read failed kind=" + (err.code || "unknown"));
            }
            return parseQwenSettings("");
        }
    }

    async function readDeclaredModels() {
        let version = "";
        try {
            const raw = await readText(pathIn(packageDir, "package.json"));
            version = String(JSON.parse(raw)?.version ?? "");
        } catch {
            return null;
        }
        if (version.length === 0) return null;
        if (bundleCache.version === version && bundleCache.models) return bundleCache.models;
        try {
            const parsed = parseQwenBundleModels(await readText(pathIn(packageDir, "cli.js")));
            if (parsed.oauth.length > 0 || Object.keys(parsed.defaults).length > 0) {
                bundleCache = { version, models: parsed };
                return parsed;
            }
        } catch {
            // Fall through to the documented static declaration.
        }
        return null;
    }

    async function readModels() {
        const settings = await readSettings();
        const declared = await readDeclaredModels()
            ?? { oauth: [...staticModels.oauth], defaults: { ...staticModels.defaults } };

        const models = [];
        const seen = new Set();
        const add = (id, authType, label) => {
            const value = usableModelId(id);
            if (value.length === 0 || seen.has(value)) return;
            seen.add(value);
            models.push({
                id: value,
                provider: providerForAuthType(authType),
                label: typeof label === "string" && label.trim().length > 0 ? label.trim() : value,
                efforts: [],
            });
        };

        if (settings.model.length > 0) {
            add(settings.model, settings.authType || "qwen-oauth", settings.model);
        }
        for (const [authType, rows] of Object.entries(settings.modelProviders)) {
            for (const row of rows) add(row.id, authType, row.label);
        }
        for (const id of declared.oauth) add(id, "qwen-oauth", id);
        for (const [authType, id] of Object.entries(declared.defaults)) add(id, authType, id);

        return { models };
    }

    async function readAuth() {
        const settings = await readSettings();

        function keyActiveFor(authType) {
            if (authType === "qwen-oauth") return settings.authType === "qwen-oauth";
            const rows = settings.modelProviders[authType] ?? [];
            for (const row of rows) {
                if (hasEnv(env, row.envKey)) return true;
            }
            if (hasEnv(env, QWEN_DEFAULT_ENV_KEYS[authType])) return true;
            return settings.authType === authType && settings.hasApiKey;
        }

        return {
            providers: QWEN_AUTH_PROVIDERS.map((provider) => ({
                id: provider.id,
                label: provider.label,
                keyActive: keyActiveFor(provider.authType),
            })),
        };
    }

    return {
        id: "qwen",
        label: "Qwen",
        watchPaths: [
            { path: settingsPath, kind: "models" },
            { path: settingsPath, kind: "auth" },
        ],
        readModels,
        readAuth,
    };
}
