// Presentation templates (presentations F1).
//
// The owner drops .pptx files in idupi-server/data/presentation-templates and
// names one on the phone ("usa la plantilla <nombre>"). Lookup is
// case/accent/space insensitive so "Corporativa 2026", "corporativa-2026" and
// "CORPORATIVA 2026" all resolve to the same file, and the neutral built-in
// "idupi" template is generated in code when the folder has none yet.

import { existsSync, mkdirSync, readdirSync, statSync } from "node:fs";
import { basename, join } from "node:path";

export const BUILTIN_TEMPLATE_NAME = "idupi";
export const TEMPLATE_EXTENSION = ".pptx";

/** Normalized identity used for lookup: accents, case and punctuation dropped. */
export function normalizeTemplateName(value) {
    return String(value ?? "")
        .normalize("NFD")
        .replace(/\p{M}/gu, "")
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, "");
}

/**
 * Available template names (file stem), sorted. Folders and temp files are
 * ignored; a template named only by punctuation keeps its raw stem.
 */
export function listPresentationTemplates(templatesDir) {
    let names;
    try {
        names = readdirSync(templatesDir);
    } catch {
        return [];
    }
    const templates = [];
    for (const name of names) {
        if (!name.toLowerCase().endsWith(TEMPLATE_EXTENSION)) continue;
        if (name.startsWith(".") || name.endsWith(".tmp")) continue;
        const stem = name.slice(0, -TEMPLATE_EXTENSION.length);
        if (stem.trim().length === 0) continue;
        try {
            if (!statSync(join(templatesDir, name)).isFile()) continue;
        } catch {
            continue;
        }
        templates.push(stem);
    }
    return templates.sort((a, b) => a.localeCompare(b));
}

/**
 * Resolves a requested name against the folder.
 *
 * @param {string} templatesDir
 * @param {string} requested
 * @returns {{ name: string, path: string } | null}
 */
export function resolvePresentationTemplate(templatesDir, requested) {
    const wanted = normalizeTemplateName(requested);
    if (wanted.length === 0) return null;
    for (const name of listPresentationTemplates(templatesDir)) {
        if (normalizeTemplateName(name) !== wanted) continue;
        const path = join(templatesDir, name + TEMPLATE_EXTENSION);
        if (!existsSync(path)) continue;
        return { name, path };
    }
    return null;
}

/**
 * Makes sure the built-in template exists, generating it through the builder
 * script when the folder does not have it. Returns the template path.
 *
 * @param {string} templatesDir
 * @param {{ ensureBuiltinFile: (path: string) => Promise<void> }} options
 */
export async function ensureBuiltinTemplate(templatesDir, { ensureBuiltinFile }) {
    if (typeof ensureBuiltinFile !== "function") {
        throw new Error("ensureBuiltinFile is required");
    }
    mkdirSync(templatesDir, { recursive: true });
    const existing = resolvePresentationTemplate(templatesDir, BUILTIN_TEMPLATE_NAME);
    if (existing) return existing.path;
    const path = join(templatesDir, BUILTIN_TEMPLATE_NAME + TEMPLATE_EXTENSION);
    await ensureBuiltinFile(path);
    if (!existsSync(path)) {
        throw new Error("the built-in template could not be generated");
    }
    return path;
}

/** Display name without extension, used for the delivered file name. */
export function templateDisplayName(name) {
    return basename(String(name ?? "")).replace(/\.pptx$/i, "");
}
