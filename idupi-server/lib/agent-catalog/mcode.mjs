// ============================================================================
// idupi-server/lib/agent-catalog/mcode.mjs
//
// MiniMax Code CLI (mcode, @minimax-ai/code) catalog adapter.
//
// Probes (read-only, no credential files):
//   ~/.minimax/config.yaml
//     provider.<name>                 -> built-in providers (the MiniMax one),
//                                        with models.<id>.name and
//                                        models.<id>.thinking.effortOptions.
//     provider.<name>.options.apiKey  -> presence only.
//     custom_provider.<name>          -> providers added with
//                                        `mcode provider add`; `enabled:
//                                        false` hides one, options.apiKey is
//                                        presence only.
//     custom_provider.<name>.models   -> model ids and their effort options.
//   ~/.minimax/auth/prod/<region>/mcode-public/auth.json
//     Written by `mcode login`; only its presence is checked.
//
// Model selectors are the CLI's own `-m <provider/model>` values:
//   built-in:  "minimax/MiniMax-M4"
//   custom:    "custom_provider:nan/glm5.3-flash"
// so the model id already names its provider, and the catalog provider id is
// the prefix ("minimax", "custom_provider:nan").
//
// The config is YAML. Only mappings, scalar sequences and block scalars are
// needed; parseYamlSubset() implements that bounded subset and ignores the
// rest of the file (mcp servers, prompts, ...). Key values never leave this
// module: only presence booleans are returned.
// ============================================================================

const MODEL_ID = /^[A-Za-z0-9][A-Za-z0-9._/@:-]*$/;
const MAX_CONFIG_BYTES = 4 * 1024 * 1024;
const MAX_CONFIG_LINES = 40_000;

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
        if (ch === "#" && (i === 0 || /\s/.test(line[i - 1]))) return line.slice(0, i);
    }
    return line;
}

function parseScalar(raw) {
    const text = String(raw ?? "").trim();
    if (text.length === 0) return "";
    if (text === "true") return true;
    if (text === "false") return false;
    if (text === "null" || text === "~") return null;
    if (/^-?\d+(?:\.\d+)?$/.test(text)) return Number(text);
    if (text.startsWith('"')) {
        try {
            return JSON.parse(text);
        } catch {
            return text.replace(/^"|"$/g, "");
        }
    }
    if (text.startsWith("'")) {
        return text.replace(/^'|'$/g, "").replace(/''/g, "'");
    }
    if (text.startsWith("[") && text.endsWith("]")) {
        return text.slice(1, -1).split(",")
            .map((entry) => parseScalar(entry))
            .filter((entry) => entry !== "");
    }
    return text;
}

/**
 * Splits `key: value` at the first colon that is followed by a space or ends
 * the line, outside quotes. A URL value ("baseURL: https://x") keeps its
 * colons because they are not followed by a space.
 *
 * @returns {{ key: string, value: string } | null}
 */
function splitKeyValue(text) {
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
        if (ch !== ":") continue;
        const next = text[i + 1];
        if (next !== undefined && next !== " ") continue;
        let key = text.slice(0, i).trim();
        if ((key.startsWith('"') && key.endsWith('"')) || (key.startsWith("'") && key.endsWith("'"))) {
            key = key.slice(1, -1);
        }
        return { key, value: text.slice(i + 1).trim() };
    }
    return null;
}

/**
 * Bounded YAML subset reader: nested mappings, scalar sequences, sequences of
 * mappings and block scalars (`|` / `>`), with `#` comments. Anything outside
 * that subset is skipped, never evaluated. Exported for the tests.
 *
 * @returns {Record<string, any>}
 */
export function parseYamlSubset(source) {
    const text = String(source ?? "").slice(0, MAX_CONFIG_BYTES);
    const lines = text.split(/\r?\n/).slice(0, MAX_CONFIG_LINES);
    const root = {};
    const stack = [{ indent: -1, container: root }];

    const indentOf = (line) => {
        const match = line.match(/^ */);
        return match ? match[0].length : 0;
    };
    const nextMeaningful = (from) => {
        for (let i = from + 1; i < lines.length; i += 1) {
            const trimmed = stripComment(lines[i]).trim();
            if (trimmed.length > 0) return trimmed;
        }
        return "";
    };

    for (let i = 0; i < lines.length; i += 1) {
        if (/^\t/.test(lines[i])) continue; // tabs are not valid YAML indentation
        const withoutComment = stripComment(lines[i]).replace(/\s+$/, "");
        if (withoutComment.trim().length === 0) continue;
        const indent = indentOf(withoutComment);
        const content = withoutComment.slice(indent);

        while (stack.length > 1 && indent <= stack[stack.length - 1].indent) stack.pop();
        const parent = stack[stack.length - 1].container;

        if (content === "-" || content.startsWith("- ")) {
            if (!Array.isArray(parent)) continue;
            const item = content.slice(1).trim();
            if (item.length === 0) {
                const child = {};
                parent.push(child);
                stack.push({ indent, container: child });
                continue;
            }
            const pair = splitKeyValue(item);
            if (pair && safeKey(pair.key)) {
                const child = {};
                parent.push(child);
                if (pair.value.length > 0) {
                    child[pair.key] = parseScalar(pair.value);
                } else {
                    const nested = nextMeaningful(i).startsWith("-") ? [] : {};
                    child[pair.key] = nested;
                    stack.push({ indent, container: child });
                    stack.push({ indent: indent + 1, container: nested });
                    continue;
                }
                stack.push({ indent, container: child });
                continue;
            }
            parent.push(parseScalar(item));
            continue;
        }

        const pair = splitKeyValue(content);
        if (!pair || !safeKey(pair.key) || !parent || typeof parent !== "object") continue;

        if (pair.value.length === 0) {
            const child = nextMeaningful(i).startsWith("-") ? [] : {};
            parent[pair.key] = child;
            stack.push({ indent, container: child });
            continue;
        }
        if (/^[|>][+-]?$/.test(pair.value)) {
            // Block scalar: consume every following line indented deeper.
            const parts = [];
            let j = i + 1;
            for (; j < lines.length; j += 1) {
                const lineIndent = indentOf(lines[j]);
                if (lines[j].trim().length > 0 && lineIndent <= indent) break;
                parts.push(lines[j].slice(Math.min(lineIndent, indent + 2)));
            }
            parent[pair.key] = parts.join("\n").trim();
            i = j - 1;
            continue;
        }
        parent[pair.key] = parseScalar(pair.value);
    }
    return root;
}

function hasText(value) {
    return typeof value === "string" && value.trim().length > 0;
}

/**
 * Normalises the MiniMax Code config into the catalog shape. Exported for
 * tests. `hasApiKey` is a presence boolean; the key value is dropped here.
 *
 * @returns {{
 *   providers: Array<{
 *     id: string,
 *     label: string,
 *     accountAuth: boolean,
 *     hasApiKey: boolean,
 *     models: Array<{ id: string, label: string, efforts: string[] }>,
 *   }>,
 * }}
 */
export function parseMcConfig(source) {
    const root = parseYamlSubset(source);
    const providers = [];

    const pushProvider = (id, config, { builtin }) => {
        const table = asObject(config);
        const models = [];
        for (const [modelId, modelConfig] of Object.entries(asObject(table.models))) {
            const usable = usableModelId(modelId);
            if (usable.length === 0) continue;
            const model = asObject(modelConfig);
            const thinking = asObject(model.thinking);
            const label = hasText(model.name) ? model.name.trim() : usable;
            models.push({
                id: `${id}/${usable}`,
                label,
                efforts: stringList(thinking.effortOptions),
            });
        }
        if (models.length === 0) return;
        providers.push({
            id,
            label: hasText(table.name) ? table.name.trim() : id,
            accountAuth: builtin,
            hasApiKey: hasText(asObject(table.options).apiKey),
            models,
        });
    };

    for (const [rawId, config] of Object.entries(asObject(root.provider))) {
        const id = usableModelId(rawId);
        if (id.length === 0) continue;
        pushProvider(id, config, { builtin: true });
    }

    for (const [rawName, config] of Object.entries(asObject(root.custom_provider))) {
        const name = usableModelId(rawName);
        if (name.length === 0) continue;
        const table = asObject(config);
        if (table.enabled === false) continue;
        pushProvider(`custom_provider:${name}`, table, { builtin: false });
    }

    return { providers };
}

/**
 * @param {{
 *   readText: (path: string) => Promise<string>,
 *   configPath: string,
 *   authPaths?: string[],
 *   exists?: (path: string) => boolean | Promise<boolean>,
 *   log?: object,
 * }} options
 */
export function createMcAdapter({
    readText,
    configPath,
    authPaths = [],
    exists = null,
    log = console,
} = {}) {
    if (typeof readText !== "function") throw new Error("mcode readText is required");
    if (typeof configPath !== "string" || configPath.length === 0) throw new Error("mcode configPath is required");

    /** Parsed config cached against the exact file text. */
    let cache = { text: null, parsed: null };
    const EMPTY = { providers: [] };

    async function readConfig() {
        let text = "";
        try {
            text = await readText(configPath);
        } catch (err) {
            if (err && err.code !== "ENOENT") {
                log?.warn?.("[agent-catalog] mcode config read failed kind=" + (err.code || "unknown"));
            }
            return EMPTY;
        }
        if (typeof text !== "string" || text.length === 0) return EMPTY;
        if (cache.text === text && cache.parsed) return cache.parsed;
        const parsed = parseMcConfig(text);
        cache = { text, parsed };
        return parsed;
    }

    /** `mcode login` writes its session under auth/prod; presence only. */
    async function accountConfigured() {
        if (typeof exists !== "function") return false;
        for (const path of Array.isArray(authPaths) ? authPaths : []) {
            if (typeof path !== "string" || path.length === 0) continue;
            try {
                if (await exists(path) === true) return true;
            } catch {
                // An unreadable auth path is simply not a configured credential.
            }
        }
        return false;
    }

    async function readModels() {
        const parsed = await readConfig();
        const models = [];
        for (const provider of parsed.providers) {
            for (const model of provider.models) {
                models.push({
                    id: model.id,
                    provider: provider.id,
                    label: model.label,
                    efforts: [...model.efforts],
                });
            }
        }
        return { models };
    }

    async function readAuth() {
        const parsed = await readConfig();
        const account = await accountConfigured();
        return {
            providers: parsed.providers.map((provider) => ({
                id: provider.id,
                label: provider.label,
                keyActive: provider.hasApiKey === true || (provider.accountAuth && account),
            })),
        };
    }

    return {
        id: "mcode",
        label: "MiniMax Code",
        watchPaths: [
            { path: configPath, kind: "models" },
            { path: configPath, kind: "auth" },
        ],
        readModels,
        readAuth,
    };
}
