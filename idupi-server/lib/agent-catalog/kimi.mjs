// ============================================================================
// idupi-server/lib/agent-catalog/kimi.mjs
//
// Kimi Code CLI (kimi) catalog adapter.
//
// Probes (read-only, no credential files):
//   ~/.kimi-code/config.toml
//     default_model = "<alias>"            -> the model the owner configured.
//     [models."<alias>"]                   -> provider, model, display_name,
//                                             support_efforts, capabilities.
//     [providers."<id>"]                   -> type, base_url, api_key.
//     [providers."<id>".oauth]             -> storage, key.
//
// The alias is exactly the value `kimi --model` accepts, so model ids stay the
// CLI's own aliases ("kimi-code/k3", "nan/deepseek-v4-flash").
//
// Auth is presence only: a provider is active when its config carries an
// api_key or an oauth key. Neither value is ever read out of this module:
// parseKimiConfig() returns booleans, and the raw text never leaves it.
//
// Efforts: models that declare `support_efforts` report that list; the rest
// report none. The CLI has no global effort flag.
// ============================================================================

const MODEL_ID = /^[A-Za-z0-9][A-Za-z0-9._/@:-]*$/;
const MAX_CONFIG_BYTES = 4 * 1024 * 1024;

function usableModelId(value) {
    if (typeof value !== "string") return "";
    const id = value.trim();
    if (id.length === 0 || id.length > 200) return "";
    return MODEL_ID.test(id) ? id : "";
}

/** YAML/TOML key guard: never let a config key mutate an object prototype. */
function safeKey(key) {
    return key !== "__proto__" && key !== "constructor" && key !== "prototype";
}

/**
 * Splits a TOML dotted key (`models."kimi-code/k3"`, `providers.nan`) on dots
 * that are outside quoted segments.
 *
 * @returns {string[]}
 */
function splitDottedPath(text) {
    const parts = [];
    let current = "";
    let quote = "";
    for (const ch of String(text ?? "")) {
        if (quote) {
            if (ch === quote) quote = "";
            else current += ch;
            continue;
        }
        if (ch === '"' || ch === "'") {
            quote = ch;
            continue;
        }
        if (ch === ".") {
            parts.push(current.trim());
            current = "";
            continue;
        }
        current += ch;
    }
    parts.push(current.trim());
    return parts.filter((part) => part.length > 0);
}

/** Splits `key = value` at the first `=` outside quotes. */
function splitAssignment(text) {
    let quote = "";
    for (let i = 0; i < text.length; i += 1) {
        const ch = text[i];
        if (quote) {
            if (ch === quote) quote = "";
            continue;
        }
        if (ch === '"' || ch === "'") {
            quote = ch;
            continue;
        }
        if (ch === "=") {
            let key = text.slice(0, i).trim();
            if ((key.startsWith('"') && key.endsWith('"')) || (key.startsWith("'") && key.endsWith("'"))) {
                key = key.slice(1, -1);
            }
            return { key, value: text.slice(i + 1).trim() };
        }
    }
    return null;
}

function stripComment(line) {
    let quote = "";
    for (let i = 0; i < line.length; i += 1) {
        const ch = line[i];
        if (quote) {
            if (ch === quote) quote = "";
            continue;
        }
        if (ch === '"' || ch === "'") {
            quote = ch;
            continue;
        }
        if (ch === "#") return line.slice(0, i);
    }
    return line;
}

function parseScalar(raw) {
    const text = String(raw ?? "").trim();
    if (text.length === 0) return "";
    if (text === "true") return true;
    if (text === "false") return false;
    if (text.startsWith('"')) {
        const end = text.lastIndexOf('"');
        return end > 0 ? text.slice(1, end) : text;
    }
    if (text.startsWith("'")) {
        const end = text.lastIndexOf("'");
        return end > 0 ? text.slice(1, end) : text;
    }
    if (/^-?\d+(?:\.\d+)?$/.test(text)) return Number(text);
    return text;
}

function parseList(raw) {
    const body = raw.trim().replace(/^\[/, "").replace(/\]$/, "");
    const values = [];
    let current = "";
    let quote = "";
    for (const ch of body) {
        if (quote) {
            if (ch === quote) quote = "";
            else current += ch;
            continue;
        }
        if (ch === '"' || ch === "'") {
            quote = ch;
            continue;
        }
        if (ch === ",") {
            values.push(parseScalar(current));
            current = "";
            continue;
        }
        current += ch;
    }
    if (current.trim().length > 0) values.push(parseScalar(current));
    return values.filter((value) => typeof value === "string" && value.trim().length > 0)
        .map((value) => value.trim());
}

/**
 * Minimal TOML reader for the Kimi Code config: tables, quoted dotted keys,
 * quoted/scalar values, inline arrays and comments. It never evaluates
 * anything, and it is bounded by MAX_CONFIG_BYTES. Exported for the tests.
 *
 * @returns {Record<string, any>}
 */
export function parseKimiToml(source) {
    const text = String(source ?? "").slice(0, MAX_CONFIG_BYTES);
    const root = {};
    let current = root;

    for (const rawLine of text.split(/\r?\n/)) {
        const line = stripComment(rawLine).trim();
        if (line.length === 0) continue;

        if (line.startsWith("[") && line.endsWith("]")) {
            const inner = line.replace(/^\[/, "").replace(/\]$/, "").trim();
            current = root;
            for (const part of splitDottedPath(inner)) {
                if (!safeKey(part)) {
                    current = null;
                    break;
                }
                if (!current[part] || typeof current[part] !== "object") current[part] = {};
                current = current[part];
            }
            continue;
        }
        if (current === null) continue;

        const assignment = splitAssignment(line);
        if (!assignment || !safeKey(assignment.key)) continue;
        if (assignment.value.startsWith("[")) {
            current[assignment.key] = parseList(assignment.value);
        } else {
            current[assignment.key] = parseScalar(assignment.value);
        }
    }
    return root;
}

/** Plain-object guard that also rejects arrays. */
function asObject(value) {
    return value && typeof value === "object" && !Array.isArray(value) ? value : {};
}

function stringList(value) {
    if (!Array.isArray(value)) return [];
    const out = [];
    for (const entry of value) {
        if (typeof entry !== "string") continue;
        const text = entry.trim();
        if (text.length > 0 && !out.includes(text)) out.push(text);
    }
    return out;
}

/**
 * Normalises the Kimi Code config into the catalog shape. Exported for tests.
 *
 * @returns {{
 *   defaultModel: string,
 *   providers: Array<{ id: string, label: string, hasApiKey: boolean }>,
 *   models: Array<{ id: string, provider: string, label: string, efforts: string[] }>,
 * }}
 */
export function parseKimiConfig(source) {
    const root = parseKimiToml(source);
    const providers = [];
    const providerConfig = asObject(root.providers);

    for (const [rawId, config] of Object.entries(providerConfig)) {
        const id = usableModelId(rawId);
        if (id.length === 0) continue;
        const table = asObject(config);
        const oauth = asObject(table.oauth);
        const hasApiKey = typeof table.api_key === "string" && table.api_key.trim().length > 0;
        const hasOAuthKey = typeof oauth.key === "string" && oauth.key.trim().length > 0;
        const label = table.type === "kimi" ? "Kimi" : id;
        providers.push({ id, label, hasApiKey: hasApiKey || hasOAuthKey });
    }

    const models = [];
    for (const [alias, config] of Object.entries(asObject(root.models))) {
        const id = usableModelId(alias);
        if (id.length === 0) continue;
        const table = asObject(config);
        const provider = usableModelId(table.provider);
        if (provider.length === 0) continue;
        const label = typeof table.display_name === "string" && table.display_name.trim().length > 0
            ? table.display_name.trim()
            : (typeof table.model === "string" && table.model.trim().length > 0
                ? table.model.trim()
                : id);
        models.push({
            id,
            provider,
            label,
            efforts: stringList(table.support_efforts),
        });
    }

    const defaultModel = usableModelId(root.default_model);
    return { defaultModel, providers, models };
}

/**
 * @param {{
 *   readText: (path: string) => Promise<string>,
 *   configPath: string,
 *   log?: object,
 * }} options
 */
export function createKimiAdapter({ readText, configPath, log = console } = {}) {
    if (typeof readText !== "function") throw new Error("kimi readText is required");
    if (typeof configPath !== "string" || configPath.length === 0) throw new Error("kimi configPath is required");

    /** Parsed config cached against the exact file text. */
    let cache = { text: null, parsed: null };

    const EMPTY = { defaultModel: "", providers: [], models: [] };

    async function readConfig() {
        let text = "";
        try {
            text = await readText(configPath);
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] kimi config read failed kind=" + (err.code || "unknown"));
            }
            return EMPTY;
        }
        if (typeof text !== "string" || text.length === 0) return EMPTY;
        if (cache.text === text && cache.parsed) return cache.parsed;
        const parsed = parseKimiConfig(text);
        cache = { text, parsed };
        return parsed;
    }

    async function readModels() {
        const parsed = await readConfig();
        return {
            models: parsed.models.map((model) => ({
                id: model.id,
                provider: model.provider,
                label: model.label,
                efforts: [...model.efforts],
            })),
        };
    }

    async function readAuth() {
        const parsed = await readConfig();
        return {
            providers: parsed.providers.map((provider) => ({
                id: provider.id,
                label: provider.label,
                keyActive: provider.hasApiKey === true,
            })),
        };
    }

    return {
        id: "kimi",
        label: "Kimi Code",
        watchPaths: [
            { path: configPath, kind: "models" },
            { path: configPath, kind: "auth" },
        ],
        readModels,
        readAuth,
    };
}
