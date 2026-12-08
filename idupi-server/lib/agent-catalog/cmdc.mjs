// ============================================================================
// idupi-server/lib/agent-catalog/cmdc.mjs
//
// Command Code (`cmdc`) catalog adapter.
//
// Probes (read-only, no credential files):
//   cmdc status --json
//     -> { authenticated, provider, model, user, ... }. Only the
//        `authenticated` boolean is copied; the identity is never read out.
//   cmdc providers --json
//     -> { providers: [{ provider, name, authenticated, ... }], errors: [] }.
//        Only `provider`, `name` and `authenticated` are used.
//   cmdc --list-models
//     -> one section per routing vendor ("Open Source", "Anthropic", ...),
//        each row `model-id   description`, plus trailing help text and a
//        "Decision models (headless only)" block.
//
// Provider model: every section is a provider, labelled with the exact heading
// the CLI prints. A section that needs its own login (heading ending in
// "(byok)") is active only when `cmdc providers` reports that provider as
// authenticated; every other section is served by the Command Code account and
// is active only when `cmdc status` reports it authenticated. Sections are
// stable per CLI release, so they are derived from the same `--list-models`
// output the models come from (authNeedsModels).
//
// Efforts: the CLI documents `--effort <level>` as "depends on the model" and
// never enumerates a per-model list, so the catalog exposes no effort values
// instead of inventing an enum.
// ============================================================================
import { PROBE_TIMEOUT_MS } from "./probe.mjs";

/** Id safe to use as a provider key: lowercase, dash-separated. */
export function providerIdFromHeading(heading) {
    return String(heading ?? "")
        .trim()
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, "-")
        .replace(/^-+|-+$/g, "");
}

function extractJson(text) {
    const raw = String(text ?? "").trim();
    if (raw.length === 0) return null;
    const start = raw.indexOf("{");
    const end = raw.lastIndexOf("}");
    if (start < 0 || end <= start) return null;
    try {
        return JSON.parse(raw.slice(start, end + 1));
    } catch {
        return null;
    }
}

/** stdout + stderr: the CLI writes progress lines to stderr. */
function probeOutput(result) {
    return `${result?.stdout ?? ""}\n${result?.stderr ?? ""}`;
}

const MODEL_ROW = /^([A-Za-z0-9][A-Za-z0-9._/@:-]*)(?:\s{2,})(\S.*)?$/;

/**
 * Model ids may carry a ":free" tag; a trailing ":" is the footer's "Docs:"
 * line, which is prose, not a model.
 */
function modelIdFromRow(line) {
    const match = line.match(MODEL_ROW);
    if (!match) return "";
    const id = match[1];
    if (/[:./]$/.test(id)) return "";
    return id;
}

/**
 * Parses `cmdc --list-models` keeping every row tied to the section above it.
 * Exported for the adapter tests.
 *
 * @returns {{ sections: Array<{ id: string, label: string, byok: boolean, models: string[] }> }}
 */
export function parseCmdcModelList(text) {
    const sections = [];
    const byHeading = new Map();
    let current = null;
    for (const rawLine of String(text ?? "").split(/\r?\n/)) {
        if (rawLine.trim().length === 0) continue;
        // The header line and the trailing prose are not model data.
        if (/^\s*Available models\b/i.test(rawLine)) continue;
        if (/^\s*Decision models\b/i.test(rawLine)) break;
        // Rows are flush-left; an indented line is layout, not a model.
        if (/^\s/.test(rawLine)) continue;

        const modelId = modelIdFromRow(rawLine);
        if (modelId.length > 0) {
            if (current && !current.models.includes(modelId)) current.models.push(modelId);
            // A model-looking line before any heading has no provider: drop it.
            continue;
        }

        const label = rawLine.trim();
        // Footer prose ("Pass the full id...", "cmdc --model ...", "Docs: ...").
        if (label.length > 60 || /[,:]|\/\//.test(label) || /^cmdc\s/i.test(label)) continue;
        const byok = /\(byok\)\s*$/i.test(label);
        const base = byok ? label.replace(/\s*\(byok\)\s*$/i, "") : label;
        const baseId = providerIdFromHeading(base);
        if (baseId.length === 0) continue;
        const id = byok ? `${baseId}-byok` : baseId;
        if (byHeading.has(id)) {
            current = byHeading.get(id);
            continue;
        }
        current = { id, label, byok, models: [] };
        byHeading.set(id, current);
        sections.push(current);
    }
    return { sections };
}

/**
 * @param {{
 *   run: (args: string[], options?: object) => Promise<{ code?: number, stdout?: string, stderr?: string, spawnError?: boolean }>,
 * }} options
 */
export function createCmdcAdapter({ run } = {}) {
    if (typeof run !== "function") throw new Error("cmdc run is required");

    /** Sections from the last successful models probe; readAuth reuses them. */
    let sections = [];

    async function readModels() {
        const result = await run(["--list-models"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (result?.spawnError) {
            const err = new Error("cmdc CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        const parsed = parseCmdcModelList(probeOutput(result));
        if (result?.code !== 0 && parsed.sections.length === 0) {
            const err = new Error("cmdc --list-models failed");
            err.code = "MODELS_PROBE_FAILED";
            throw err;
        }
        sections = parsed.sections;
        const models = [];
        for (const section of sections) {
            for (const id of section.models) {
                models.push({
                    id,
                    provider: section.id,
                    label: id,
                    // The CLI states model efforts per run, never per model.
                    efforts: [],
                });
            }
        }
        return { models };
    }

    async function readAuth() {
        const status = await run(["status", "--json"], { timeoutMs: PROBE_TIMEOUT_MS });
        if (status?.spawnError) {
            const err = new Error("cmdc CLI not found");
            err.code = "ENOENT";
            throw err;
        }
        let accountActive = false;
        const statusJson = extractJson(status?.stdout) ?? extractJson(status?.stderr);
        if (statusJson && typeof statusJson.authenticated === "boolean") {
            accountActive = statusJson.authenticated;
        } else {
            // Older CLIs without --json print the same state as text.
            const out = probeOutput(status);
            accountActive = /\bauthenticated\b/i.test(out) && !/not authenticated/i.test(out);
        }

        const byokAuth = new Map();
        const providersResult = await run(["providers", "--json"], { timeoutMs: PROBE_TIMEOUT_MS });
        const providersJson = extractJson(providersResult?.stdout)
            ?? extractJson(providersResult?.stderr);
        for (const row of Array.isArray(providersJson?.providers) ? providersJson.providers : []) {
            if (!row || typeof row.provider !== "string") continue;
            const id = row.provider.trim();
            if (id.length === 0) continue;
            byokAuth.set(id, row.authenticated === true);
        }

        // Sections with no rows are prose from the model-list footer, not
        // providers (e.g. the "Docs:" line).
        const providers = sections
            .filter((section) => section.models.length > 0)
            .map((section) => ({
                id: section.id,
                label: section.label,
                keyActive: section.byok
                    ? byokAuth.get(providerIdFromHeading(section.label.replace(/\s*\(byok\)\s*$/i, ""))) === true
                    : accountActive,
            }));
        return { providers };
    }

    return {
        id: "cmdc",
        label: "Command Code",
        // readAuth derives sections from the model list.
        authNeedsModels: true,
        watchPaths: [],
        readModels,
        readAuth,
    };
}
